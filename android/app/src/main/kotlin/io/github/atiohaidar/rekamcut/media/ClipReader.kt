package io.github.atiohaidar.rekamcut.media

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import io.github.atiohaidar.rekamcut.data.Clip
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.sqrt

const val PEAK_RATE = 20

/** Waktu mulai dan selesai satu jalur, dibaca dari kedua ujungnya saja. */
private fun Source.range(): LongRange {
    seekBack(0)
    if (done) throw IOException("Jalur kosong")
    val first = time
    val length = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
    seekBack(first + maxOf(0, length - 1_000_000))
    var last = first
    var before = first
    while (!done) {
        if (time > last) {
            before = last
            last = time
        }
        next()
    }
    val step = when {
        last > before -> minOf(last - before, 100_000)
        else -> 33_333
    }
    return first..last + step
}

/**
 * Mengukur klip. null = terlalu pendek. Melempar kalau tidak terbaca, supaya berkasnya tidak dihapus.
 * Hanya kedua ujungnya yang dibaca, jadi cepat berapa pun panjangnya.
 */
@Throws(IOException::class)
fun measure(context: Context, file: File, id: String, trimSilence: Boolean, created: Long = file.lastModified()): Clip? {
    val uri = Uri.fromFile(file)
    val video = Source.open(context, uri, video = true) ?: throw IOException("Tidak ada gambar")
    return video.use {
        val v = video.range()
        val audio = Source.open(context, uri, video = false)
        // Suara yang rusak tidak boleh membuat gambarnya ikut dianggap hilang.
        val a = audio?.use { s -> runCatching { s.range() }.getOrNull() }
        val start = maxOf(0, v.first, a?.first ?: 0)
        val end = minOf(v.last, a?.last ?: Long.MAX_VALUE)
        if (end - start < 200_000) return null
        val voice = if (trimSilence && a != null) runCatching { findVoice(context, uri, start, end) }.getOrNull() else null
        val voiceStart = voice?.first?.let { t ->
            // Mundur ke gambar kunci terdekat supaya sambungan ini bisa disalin tanpa kode ulang.
            video.seekBack(t)
            maxOf(start, video.time)
        } ?: start
        Clip(id, start, end, voiceStart, voice?.last ?: end, file.length(), created)
    }
}

/** Mencari kapan bicara dimulai dan selesai di dekat kedua ujung. */
private fun findVoice(context: Context, uri: Uri, start: Long, end: Long): LongRange {
    val look = 2_000_000L
    val step = 20_000L
    val keep = 120_000L // Sisakan sedikit napas supaya kata pertama dan terakhir tidak terpotong.
    val reader = PcmReader(Source.open(context, uri, video = false)!!)
    return reader.use {
        fun loudness(from: Long, to: Long): DoubleArray {
            val sum = DoubleArray(((to - from + step - 1) / step).toInt())
            val count = IntArray(sum.size)
            reader.seek(from)
            while (true) {
                val p = reader.next() ?: break
                if (p.time >= to) break
                for (i in 0 until p.frames) {
                    val k = Math.floorDiv(p.time + i * 1_000_000L / p.rate - from, step).toInt()
                    if (k !in sum.indices) continue
                    val x = p.data[i * 2] / 32768.0
                    sum[k] += x * x
                    count[k]++
                }
            }
            return DoubleArray(sum.size) { sqrt(sum[it] / maxOf(1, count[it])) }
        }
        val tailFrom = maxOf(start, end - look)
        val head = loudness(start, minOf(end, start + look))
        val tail = loudness(tailFrom, end)
        voiceRange(head, tail, start, tailFrom, end, step, keep)
    }
}

internal fun voiceRange(
    head: DoubleArray, tail: DoubleArray, start: Long, tailFrom: Long, end: Long, step: Long, keep: Long,
): LongRange {
    val loud = (head + tail).sortedArray().let { if (it.isEmpty()) 0.0 else it[(it.size * 0.9).toInt()] }
    // Tidak ada yang bicara di sini, jadi heningnya mungkin disengaja.
    if (loud <= 0.01) return start..end
    val first = head.indexOfFirst { it > loud * 0.12 }
    val last = tail.indexOfLast { it > loud * 0.12 }
    return (if (first < 0) start else maxOf(start, start + first * step - keep))..
        (if (last < 0) end else minOf(end, tailFrom + (last + 1) * step + keep))
}

/** Tinggi gelombang suara, PEAK_RATE titik per detik. Lama untuk rekaman panjang, jadi jalan di belakang. */
fun readPeaks(context: Context, file: File, end: Long, active: () -> Boolean): ByteArray? {
    val peaks = ByteArray((end * PEAK_RATE / 1_000_000).toInt() + 1)
    val source = Source.open(context, Uri.fromFile(file), video = false) ?: return peaks
    PcmReader(source).use { r ->
        while (true) {
            if (!active()) return null
            val p = r.next() ?: break
            for (i in 0 until p.frames step 4) {
                val k = ((p.time + i * 1_000_000L / p.rate) * PEAK_RATE / 1_000_000).toInt()
                if (k !in peaks.indices) continue
                val n = minOf(255, abs(p.data[i * 2].toInt()) shr 7)
                if (n > peaks[k].toInt() and 0xff) peaks[k] = n.toByte()
            }
        }
    }
    return peaks
}
