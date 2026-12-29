@file:androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class)

package io.github.atiohaidar.rekamcut.media

import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4OrientationData
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import io.github.atiohaidar.rekamcut.data.Segment
import io.github.atiohaidar.rekamcut.data.total
import io.github.atiohaidar.rekamcut.data.videoBitrate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * Menggabungkan garis waktu jadi satu MP4 di galeri.
 *
 * Transformer milik Media3 hanya menyalin rangkaian klip kalau tiap potongan mulai di gambar kunci.
 * Karena itu gambar disalin di sini, dan Transformer dipakai untuk yang memang harus dikodekan ulang:
 * sepotong pendek dari titik potong ke gambar kunci berikutnya, atau semuanya kalau formatnya berbeda.
 * Suara selalu dikodekan ulang, supaya letaknya tepat dan sambungannya halus.
 */
class Exporter(private val context: Context, private val uriOf: (String) -> Uri) {
    /** Cara yang akhirnya dipakai, untuk tes dan laporan. */
    enum class Method { COPIED, EDGES, ENCODED }

    class Result(val uri: Uri, val method: Method)

    private val work = File(context.cacheDir, "simpan")

    /** Sederet gambar terkompresi yang disalin apa adanya ke garis waktu mulai `at`. */
    private class Piece(val uri: Uri, val from: Long, val start: Long, val end: Long, val at: Long)

    private class Look(val mime: String, val width: Int, val height: Int, val rotation: Int, val hdr: Boolean, val config: List<Byte>) {
        val shownWidth get() = if (rotation % 180 == 0) width else height
        val shownHeight get() = if (rotation % 180 == 0) height else width
        fun same(o: Look) = mime == o.mime && width == o.width && height == o.height && rotation == o.rotation &&
            hdr == o.hdr && config == o.config

        override fun toString() = "$mime ${width}x$height putar=$rotation hdr=$hdr " + config.joinToString("") { "%02x".format(it) }
    }

    class NotCopyable(message: String) : IOException(message)

    suspend fun export(segments: List<Segment>, name: String, onProgress: (Float) -> Unit): Result = withContext(Dispatchers.IO) {
        work.deleteRecursively()
        work.mkdirs()
        val item = Gallery.create(context, name)
        try {
            val method = write(segments, item, onProgress)
            item.fd.fileDescriptor.sync()
            verify(item.uri, segments, method)
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) { Result(item.publish(), method) }
        } catch (e: Throwable) {
            item.discard()
            throw e
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun write(segments: List<Segment>, item: GalleryItem, onProgress: (Float) -> Unit): Method {
        val looks = segments.map { it.clip }.distinct().associateWith { look(uriOf(it)) }
        try {
            val pieces = plan(segments, looks)
            val edges = pieces.any { it.uri.path?.startsWith(work.path) == true }
            mux(segments, pieces, item) { onProgress(it) }
            return if (edges) Method.EDGES else Method.COPIED
        } catch (e: NotCopyable) {
            Log.i(TAG, "Dikodekan ulang: ${e.message}")
        }
        val whole = File(work, "utuh.mp4")
        encodeAll(segments, looks, whole) { onProgress(it * 0.9f) }
        mux(segments, listOf(Piece(Uri.fromFile(whole), 0, 0, segments.total(), 0)), item) { onProgress(0.9f + it * 0.1f) }
        return Method.ENCODED
    }

    private fun video(uri: Uri) = Source.open(context, uri, video = true) ?: throw IOException("Klip tanpa gambar")

    private fun look(uri: Uri) = video(uri).use { s ->
        val f = s.format
        val config = (0..2).flatMap { i -> f.getByteBuffer("csd-$i")?.let { MediaFormatUtil.getArray(it.duplicate()).toList() }.orEmpty() }
        val transfer = f.int(MediaFormat.KEY_COLOR_TRANSFER)
        Look(
            f.getString(MediaFormat.KEY_MIME)!!, f.int(MediaFormat.KEY_WIDTH), f.int(MediaFormat.KEY_HEIGHT),
            f.int(MediaFormat.KEY_ROTATION), transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084,
            config,
        )
    }

    private suspend fun plan(segments: List<Segment>, looks: Map<String, Look>): List<Piece> {
        val first = looks.getValue(segments[0].clip)
        if (first.mime != MimeTypes.VIDEO_H264 && first.mime != MimeTypes.VIDEO_H265) throw NotCopyable(first.mime)
        looks.values.find { !it.same(first) }?.let { throw NotCopyable("format klip berbeda: $first dan $it") }
        looks.keys.forEach { if (reordered(uriOf(it))) throw NotCopyable("urutan gambar tidak lurus") }

        val pieces = mutableListOf<Piece>()
        var at = 0L
        segments.forEachIndexed { i, s ->
            currentCoroutineContext().ensureActive()
            val uri = uriOf(s.clip)
            val (before, after) = video(uri).use { v ->
                v.seekBack(s.start)
                val b = v.time
                b to if (v.seekKeyAfter(s.start)) v.time else Long.MAX_VALUE
            }
            if (before in 0..s.start && s.start - before <= SQUEEZE) {
                pieces += Piece(uri, before, s.start, s.end, at)
            } else {
                val until = minOf(after, s.end)
                val edge = File(work, "tepi-$i.mp4")
                encodeEdge(uri, s.start, until, first, edge)
                pieces += Piece(Uri.fromFile(edge), 0, 0, until - s.start, at)
                if (after < s.end) pieces += Piece(uri, after, after, s.end, at + after - s.start)
            }
            at += s.length
        }
        return pieces
    }

    /** Gambar yang urutan simpannya berbeda dari urutan tampil tidak bisa dipotong tanpa kode ulang. */
    private fun reordered(uri: Uri) = video(uri).use { v ->
        v.seekBack(0)
        var last = Long.MIN_VALUE
        repeat(90) {
            if (v.done) return@use false
            if (v.time < last) return@use true
            last = v.time
            v.next()
        }
        false
    }

    private fun packets(pieces: List<Piece>) = sequence {
        var last = -STEP
        for (p in pieces) {
            video(p.uri).use { v ->
                v.seekBack(p.from)
                while (!v.done && v.time < p.from) v.next()
                var first = true
                while (!v.done && v.time < p.end) {
                    // Gambar sebelum titik mulai (paling banyak sepersepuluh detik) dirapatkan ke sana.
                    val shown = if (first) p.at else p.at + maxOf(0, v.time - p.start)
                    last = maxOf(shown, last + STEP)
                    yield(Packet(last, v.isKey, v.read()))
                    first = false
                    v.next()
                }
                if (first) throw IOException("Potongan kosong")
            }
        }
    }

    private suspend fun mux(segments: List<Segment>, pieces: List<Piece>, item: GalleryItem, onProgress: (Float) -> Unit) {
        val scope = currentCoroutineContext()
        val total = segments.total()
        val format = video(uriOf(segments[0].clip)).use { original ->
            // Hasil kode ulang membawa formatnya sendiri. Potongan salinan memakai format aslinya.
            if (pieces.size == 1 && pieces[0].uri.path?.endsWith("utuh.mp4") == true) video(pieces[0].uri).use { it.format }
            else original.format
        }
        val file = FileOutputStream(item.fd.fileDescriptor)
        file.channel.truncate(0)
        file.channel.position(0)
        AudioMix(context, segments, uriOf).use { mix ->
            val images = packets(pieces).iterator()
            var sound = mix.next()
            var image: Packet? = images.next()
            // Berkasnya milik item galeri, jadi muxer tidak boleh menutupnya sendiri.
            val muxer = Mp4Muxer.Builder(KeepOpen(file)).setAttemptStreamableOutputEnabled(false).build()
            // Mp4Muxer mengabaikan arah di format jalur. Tanpa ini video tegak tersimpan rebah.
            muxer.addMetadataEntry(Mp4OrientationData(format.int(MediaFormat.KEY_ROTATION)))
            val v = muxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(format))
            val a = mix.format?.let { muxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(it)) }
            var shown = 0f
            while (image != null || sound != null) {
                scope.ensureActive()
                val i = image
                val s = sound
                if (i != null && (s == null || i.time <= s.time)) {
                    muxer.write(v, i)
                    image = if (images.hasNext()) images.next() else null
                    val done = i.time.toFloat() / total
                    if (done - shown > 0.005f) {
                        shown = done
                        onProgress(done)
                    }
                } else if (s != null) {
                    muxer.write(a!!, s)
                    sound = mix.next()
                }
            }
            muxer.close()
        }
    }

    private fun Mp4Muxer.write(track: Int, p: Packet) =
        writeSampleData(track, p.data, BufferInfo(p.time, p.data.remaining(), if (p.key) C.BUFFER_FLAG_KEY_FRAME else 0))

    /** Hasil yang tidak bisa dibaca lagi tidak boleh sampai ke galeri. */
    private fun verify(uri: Uri, segments: List<Segment>, method: Method) = video(uri).use { v ->
        val total = segments.total()
        val length = v.format.getLong(MediaFormat.KEY_DURATION)
        if (v.done || abs(length - total) > 500_000) throw IOException("Hasil simpan tidak utuh: $length dari $total")
        val made = look(uri)
        val wanted = look(uriOf(segments[0].clip))
        fun upright(l: Look) = l.shownHeight.compareTo(l.shownWidth)
        // Kode ulang memutar gambarnya sendiri, jadi angkanya boleh berbeda asal tegak atau rebahnya sama.
        if (upright(made) != upright(wanted) || method != Method.ENCODED && made.rotation != wanted.rotation) throw IOException("Arah hasil berbeda: ${made.rotation} dari ${wanted.rotation}")
    }

    private suspend fun encodeEdge(uri: Uri, from: Long, to: Long, look: Look, target: File) {
        val settings = VideoEncoderSettings.Builder()
            .setBitrate(videoBitrate(look.width, look.height, 30)).setiFrameIntervalSeconds(1f)
        avcProfile(look)?.let { (profile, level) -> settings.setEncodingProfileLevel(profile, level) }
        val encoder = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(settings.build()).setEnableFallback(false).build()
        // Transformer selalu memutar video tegak dengan arah yang sama. Diputar balik supaya cocok dengan aslinya.
        val turn = if (look.rotation >= 180) listOf<Effect>(ScaleAndRotateTransformation.Builder().setRotationDegrees(180f).build()) else emptyList()
        val composition = Composition.Builder(
            EditedMediaItemSequence.withVideoFrom(listOf(clipped(uri, from, to).setEffects(Effects(emptyList(), turn)).build())),
        ).build()
        try {
            transform(composition, target, look.mime, encoder) {}
        } catch (e: ExportException) {
            if (full(e)) throw e
            throw NotCopyable("tepi gagal dikodekan: ${e.errorCodeName}")
        }
        val made = look(Uri.fromFile(target))
        if (made.width != look.width || made.height != look.height || made.rotation != look.rotation % 180 || made.config != look.config) {
            throw NotCopyable("pengode menghasilkan format yang berbeda")
        }
    }

    private suspend fun encodeAll(segments: List<Segment>, looks: Map<String, Look>, target: File, onProgress: (Float) -> Unit) {
        val first = looks.getValue(segments[0].clip)
        val width = first.shownWidth and 1.inv()
        val height = first.shownHeight and 1.inv()
        val encoder = DefaultEncoderFactory.Builder(context).setRequestedVideoEncoderSettings(
            VideoEncoderSettings.Builder().setBitrate(videoBitrate(width, height, 30)).setiFrameIntervalSeconds(1f).build(),
        ).build()
        val items = segments.map { clipped(uriOf(it.clip), it.start, it.end).build() }
        val composition = Composition.Builder(EditedMediaItemSequence.withVideoFrom(items))
            .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))))
        if (looks.values.any { it.hdr }) {
            composition.setHdrMode(
                if (Build.VERSION.SDK_INT >= 29) Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
                else Composition.HDR_MODE_EXPERIMENTAL_FORCE_INTERPRET_HDR_AS_SDR,
            )
        }
        transform(composition.build(), target, MimeTypes.VIDEO_H264, encoder, onProgress)
    }

    private fun clipped(uri: Uri, from: Long, to: Long) = EditedMediaItem.Builder(
        MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionUs(from).setEndPositionUs(to).build(),
        ).build(),
    ).setRemoveAudio(true)

    /** Transformer harus dijalankan dari utas utama. */
    private suspend fun transform(
        composition: Composition, target: File, mime: String, encoder: DefaultEncoderFactory, onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.Main) {
        val transformer = Transformer.Builder(context).setVideoMimeType(mime).setEncoderFactory(encoder).build()
        val watch = launch {
            val holder = ProgressHolder()
            while (true) {
                delay(200)
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
            }
        }
        try {
            suspendCancellableCoroutine { c ->
                transformer.addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) = c.resume(Unit)
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) =
                        c.resumeWithException(exportException)
                })
                transformer.start(composition, target.path)
                c.invokeOnCancellation { transformer.cancel() }
            }
        } finally {
            watch.cancel()
        }
    }

    /** Profil dan level dari SPS asli, supaya tepi hasil kode ulang bisa menyatu dengannya. */
    private fun avcProfile(look: Look): Pair<Int, Int>? {
        if (look.mime != MimeTypes.VIDEO_H264 || look.config.size < 8) return null
        val at = if (look.config[2].toInt() == 1) 4 else 5
        val profile = when (look.config[at].toInt() and 0xff) {
            66 -> CodecProfileLevel.AVCProfileBaseline
            77 -> CodecProfileLevel.AVCProfileMain
            100 -> CodecProfileLevel.AVCProfileHigh
            else -> return null
        }
        val level = when (look.config[at + 2].toInt() and 0xff) {
            30 -> CodecProfileLevel.AVCLevel3
            31 -> CodecProfileLevel.AVCLevel31
            32 -> CodecProfileLevel.AVCLevel32
            40 -> CodecProfileLevel.AVCLevel4
            41 -> CodecProfileLevel.AVCLevel41
            42 -> CodecProfileLevel.AVCLevel42
            50 -> CodecProfileLevel.AVCLevel5
            51 -> CodecProfileLevel.AVCLevel51
            52 -> CodecProfileLevel.AVCLevel52
            else -> return null
        }
        return profile to level
    }

    companion object {
        private const val TAG = "RekamCut"
        private const val SQUEEZE = 100_000L
        private const val STEP = 500L

        /** Apakah kegagalan ini karena ruang habis. */
        fun full(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(10).any {
            it is ErrnoException && it.errno == OsConstants.ENOSPC || it.message?.contains("ENOSPC") == true
        }
    }
}
