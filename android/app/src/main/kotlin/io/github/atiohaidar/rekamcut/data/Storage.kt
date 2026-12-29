package io.github.atiohaidar.rekamcut.data

/** Ruang yang selalu disisakan supaya ponsel dan penutupan berkas tetap lancar. */
const val RESERVE_BYTES = 300L * 1024 * 1024

/**
 * Perkiraan detik yang masih bisa direkam.
 *
 * Hasil simpan butuh ruang seukuran videonya, jadi ruang untuk garis waktu yang sudah ada
 * dikurangkan dulu, lalu tiap detik baru dihitung dua kali: rekamannya dan salinannya di galeri.
 */
fun secondsLeft(freeBytes: Long, timelineBytes: Long, bytesPerSecond: Long): Long =
    maxOf(0, freeBytes - RESERVE_BYTES - timelineBytes) / 2 / maxOf(1, bytesPerSecond)

/** Perkiraan ukuran hasil simpan, dari bagian klip yang benar-benar dipakai. */
fun timelineBytes(segments: List<Segment>, clips: Map<String, Clip>): Long =
    segments.sumOf { s ->
        val c = clips[s.clip] ?: return@sumOf 0L
        if (c.end <= 0) 0L else (c.bytes.toDouble() * s.length / c.end).toLong()
    }

const val AUDIO_BITRATE = 160_000

/** Dipakai perekam dan penyimpan, karena sambungan hanya bisa disalin kalau pengaturannya sama. */
fun videoBitrate(width: Int, height: Int, fps: Int): Int {
    val perFrame = width.toLong() * height * 0.19
    return (perFrame * 30 * (if (fps > 30) 1.5 else 1.0)).toLong().coerceIn(2_000_000, 80_000_000).toInt()
}
