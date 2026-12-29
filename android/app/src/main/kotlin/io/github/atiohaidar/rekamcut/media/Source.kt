@file:androidx.annotation.OptIn(UnstableApi::class)

package io.github.atiohaidar.rekamcut.media

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import java.io.IOException
import java.nio.ByteBuffer

fun MediaFormat.int(key: String, default: Int = 0) =
    if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(default) else default

/** Pembaca satu jalur. Memakai pembaca Media3 supaya hasilnya sama di semua versi Android. */
class Source private constructor(private val ex: MediaExtractorCompat, val format: MediaFormat) : AutoCloseable {
    val time get() = ex.sampleTime
    val isKey get() = ex.sampleFlags and C.BUFFER_FLAG_KEY_FRAME != 0
    val done get() = ex.sampleTrackIndex < 0
    private var buffer: ByteBuffer = ByteBuffer.allocateDirect(1 shl 18)

    fun next() = ex.advance()

    /** Isi sampel sekarang. Hanya berlaku sampai pembacaan berikutnya. */
    fun read(): ByteBuffer {
        val need = ex.sampleSize.toInt()
        if (buffer.capacity() < need) buffer = ByteBuffer.allocateDirect(need + need / 2)
        buffer.clear()
        val n = ex.readSampleData(buffer, 0)
        buffer.position(0).limit(maxOf(0, n))
        return buffer
    }

    fun readInto(target: ByteBuffer) = ex.readSampleData(target, 0)

    /** Ke gambar kunci tepat pada atau sebelum t. */
    fun seekBack(t: Long) = ex.seekTo(maxOf(0, t), MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)

    /** Ke gambar kunci sesudah t. false kalau tidak ada lagi. */
    fun seekKeyAfter(t: Long): Boolean {
        seekBack(t)
        while (!done && (time <= t || !isKey)) next()
        return !done
    }

    override fun close() = ex.release()

    companion object {
        /** null kalau jalurnya tidak ada. Melempar kalau berkasnya tidak bisa dibaca. */
        @Throws(IOException::class)
        fun open(context: Context, uri: Uri, video: Boolean): Source? {
            val ex = MediaExtractorCompat(context)
            try {
                ex.setDataSource(context, uri, null)
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    if (f.getString(MediaFormat.KEY_MIME)?.startsWith(if (video) "video/" else "audio/") == true) {
                        ex.selectTrack(i)
                        return Source(ex, f)
                    }
                }
                ex.release()
                return null
            } catch (e: Exception) {
                ex.release()
                throw e as? IOException ?: IOException(e)
            }
        }
    }
}
