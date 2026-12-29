package io.github.atiohaidar.rekamcut.media

import android.annotation.SuppressLint
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import androidx.camera.video.internal.muxer.Muxer
import androidx.camera.video.internal.muxer.MuxerException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Menyambungkan perekam CameraX ke [TakeWriter]. Titik sambung ini belum API resmi CameraX,
 * jadi versi CameraX dikunci; periksa kelas ini saat menaikkannya.
 */
@SuppressLint("RestrictedApi")
class TakeMuxer : Muxer {
    private var writer: TakeWriter? = null
    private var syncedAt = Long.MIN_VALUE
    private val syncer = Executors.newSingleThreadExecutor()

    override fun setOutput(path: String, format: Int) {
        if (format != Muxer.MUXER_FORMAT_MPEG_4) throw IOException("Format rekaman tidak didukung")
        writer = TakeWriter(File(path), File(path.removeSuffix(".mp4") + ".jurnal"))
    }

    override fun setOutput(parcelFileDescriptor: ParcelFileDescriptor, format: Int) =
        throw IOException("Hanya bisa merekam ke berkas")

    override fun setOrientationDegrees(degrees: Int) = open { setRotation(degrees) }
    override fun setLocation(latitude: Double, longitude: Double) = Unit
    override fun setCaptureFps(captureFps: Int) = Unit

    override fun addTrack(format: MediaFormat): Int = open {
        when (val mime = format.getString(MediaFormat.KEY_MIME)) {
            MediaFormat.MIMETYPE_VIDEO_AVC -> addTrack(
                TrackInfo(
                    video = true,
                    width = format.getInteger(MediaFormat.KEY_WIDTH),
                    height = format.getInteger(MediaFormat.KEY_HEIGHT),
                    config = format.bytes("csd-0") + format.bytes("csd-1"),
                    color = colorOf(format),
                ),
            )
            MediaFormat.MIMETYPE_AUDIO_AAC -> addTrack(
                TrackInfo(
                    video = false,
                    sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    config = format.bytes("csd-0"),
                ),
            )
            else -> throw IOException("Codec tidak didukung: $mime")
        }
    }

    override fun start() = Unit

    override fun writeSampleData(trackIndex: Int, byteBuffer: ByteBuffer, bufferInfo: MediaCodec.BufferInfo) {
        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        val data = byteBuffer.duplicate()
        data.position(bufferInfo.offset).limit(bufferInfo.offset + bufferInfo.size)
        open {
            write(trackIndex, data, bufferInfo.presentationTimeUs, bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
            if (syncedAt == Long.MIN_VALUE || bufferInfo.presentationTimeUs - syncedAt > 2_000_000) {
                syncedAt = bufferInfo.presentationTimeUs
                try {
                    // Di utas lain supaya penyimpanan yang lambat tidak menahan kamera.
                    syncer.execute { runCatching { sync() } }
                } catch (_: RejectedExecutionException) {
                }
            }
        }
    }

    /** Hanya menutup. Indeksnya disusun oleh [finishTake], jalur yang sama dengan pemulihan. */
    override fun stop() = release()

    override fun release() {
        syncer.shutdown()
        val w = writer ?: return
        writer = null
        try {
            w.close()
        } catch (e: IOException) {
            throw MuxerException(e)
        }
    }

    override fun isInterruptionResilient() = true

    private inline fun <T> open(block: TakeWriter.() -> T): T {
        val w = writer ?: throw MuxerException("Berkas sudah ditutup")
        try {
            return w.block()
        } catch (e: IOException) {
            throw MuxerException(e)
        }
    }

    private fun MediaFormat.bytes(key: String): ByteArray {
        val b = getByteBuffer(key)?.duplicate() ?: return ByteArray(0)
        b.rewind()
        return ByteArray(b.remaining()).also(b::get)
    }

    private fun colorOf(f: MediaFormat): IntArray {
        fun int(key: String) = if (f.containsKey(key)) f.getInteger(key) else -1
        val primaries = when (int(MediaFormat.KEY_COLOR_STANDARD)) {
            MediaFormat.COLOR_STANDARD_BT709 -> 1 to 1
            MediaFormat.COLOR_STANDARD_BT601_PAL -> 5 to 6
            MediaFormat.COLOR_STANDARD_BT601_NTSC -> 6 to 6
            MediaFormat.COLOR_STANDARD_BT2020 -> 9 to 9
            else -> return IntArray(0)
        }
        val transfer = when (int(MediaFormat.KEY_COLOR_TRANSFER)) {
            MediaFormat.COLOR_TRANSFER_LINEAR -> 8
            MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> 1
            MediaFormat.COLOR_TRANSFER_ST2084 -> 16
            MediaFormat.COLOR_TRANSFER_HLG -> 18
            else -> return IntArray(0)
        }
        val full = int(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
        return intArrayOf(primaries.first, transfer, primaries.second, if (full) 1 else 0)
    }
}
