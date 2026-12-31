package io.github.atiohaidar.rekamcut

import android.Manifest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import io.github.atiohaidar.rekamcut.media.TakeMuxer
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** Lewat shell, karena Android 8 belum punya cara lain. Hasilnya dibaca supaya izinnya pasti sudah berlaku. */
fun grant(permission: String) {
    val inst = InstrumentationRegistry.getInstrumentation()
    val out = inst.uiAutomation.executeShellCommand("pm grant ${inst.targetContext.packageName} $permission")
    ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes() }
}

/** Hanya Android 8 dan 9 yang butuh izin untuk menulis ke galeri. */
fun grantStorage() {
    if (Build.VERSION.SDK_INT > 28) return
    grant(Manifest.permission.READ_EXTERNAL_STORAGE)
    grant(Manifest.permission.WRITE_EXTERNAL_STORAGE)
}

/**
 * Membuat klip uji lewat [TakeMuxer], penulis yang sama dengan perekam kamera.
 * Gambar: empat bidang terang berbeda (untuk arah) dan garis hitam yang bergerak (untuk waktu).
 * Suara: hening, kecuali bunyi 100 ms di awal tiap detik.
 */
object TestClips {
    fun make(file: File, width: Int, height: Int, rotation: Int, seconds: Int, chroma: Int = 128, finish: Boolean = true) {
        val muxer = TakeMuxer()
        muxer.setOutput(file.path, 0)
        muxer.setOrientationDegrees(rotation)
        val video = Encoder(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 1_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        })
        val audio = Encoder(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
        })
        val frames = seconds * 30
        video.run(frames) { codec, slot, i ->
            // Pengode emulator Android 8 mengabaikan jarak gambar kunci, jadi diminta satu tiap detik.
            if (i % 30 == 0) codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            val image = codec.getInputImage(slot)!!
            val bar = (i % 60) * width / 60
            for ((p, plane) in image.planes.withIndex()) {
                val w = if (p == 0) width else width / 2
                val h = if (p == 0) height else height / 2
                val b = plane.buffer
                for (y in 0 until h) for (x in 0 until w) {
                    val v = when {
                        p == 1 -> chroma
                        p == 2 -> 128
                        x in bar until bar + width / 12 -> 16
                        else -> 70 + (if (x * 2 >= w) 40 else 0) + (if (y * 2 >= h) 80 else 0)
                    }
                    b.put(y * plane.rowStride + x * plane.pixelStride, v.toByte())
                }
            }
            width * height * 3 / 2 to i * 1_000_000L / 30
        }
        val blocks = seconds * 48_000 / 1024
        audio.run(blocks) { codec, slot, i ->
            val s = codec.getInputBuffer(slot)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
            for (k in 0 until 1024) {
                val n = i * 1024 + k
                s.put(if (n % 48_000 < 4_800) (sin(2 * PI * 1000 * n / 48_000) * 16_000).toInt().toShort() else 0)
            }
            2048 to i * 1024 * 1_000_000L / 48_000
        }
        val v = muxer.addTrack(video.format!!)
        val a = muxer.addTrack(audio.format!!)
        val all = video.out.map { v to it } + audio.out.map { a to it }
        for ((track, s) in all.sortedBy { it.second.second.presentationTimeUs }) {
            muxer.writeSampleData(track, java.nio.ByteBuffer.wrap(s.first), s.second)
        }
        if (finish) muxer.stop()
    }

    private class Encoder(format: MediaFormat) {
        val out = mutableListOf<Pair<ByteArray, MediaCodec.BufferInfo>>()
        var format: MediaFormat? = null
        private val codec = MediaCodec.createEncoderByType(format.getString(MediaFormat.KEY_MIME)!!)

        init {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        }

        fun run(count: Int, fill: (MediaCodec, Int, Int) -> Pair<Int, Long>) {
            var i = 0
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (i <= count) {
                    val slot = codec.dequeueInputBuffer(0)
                    if (slot >= 0) {
                        if (i == count) codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else fill(codec, slot, i).let { (size, time) -> codec.queueInputBuffer(slot, 0, size, time, 0) }
                        i++
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.outputFormat
                if (o < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val b = codec.getOutputBuffer(o)!!
                    b.position(info.offset).limit(info.offset + info.size)
                    val bytes = ByteArray(info.size).also(b::get)
                    out += bytes to MediaCodec.BufferInfo().apply { set(0, bytes.size, info.presentationTimeUs, info.flags) }
                }
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                codec.releaseOutputBuffer(o, false)
                if (end) break
            }
            codec.stop()
            codec.release()
        }
    }
}
