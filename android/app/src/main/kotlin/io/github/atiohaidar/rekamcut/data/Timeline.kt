package io.github.atiohaidar.rekamcut.data

import java.util.Locale

/** Potongan dari satu klip, dalam mikrodetik. Videonya sendiri tidak pernah diubah. */
data class Segment(val clip: String, val start: Long, val end: Long) {
    val length get() = end - start
}

/** Rentang yang ditandai pada garis waktu. */
data class Mark(val a: Long, val b: Long)

data class Spot(val index: Int, val segmentStart: Long, val source: Long)

const val SECOND = 1_000_000L

/** Potongan yang lebih pendek dari ini dibuang. */
private const val MIN = 40_000L

fun List<Segment>.total() = sumOf { it.length }

/** Isi garis waktu antara a dan b. */
fun List<Segment>.slice(a: Long, b: Long): List<Segment> {
    val out = mutableListOf<Segment>()
    var at = 0L
    for (s in this) {
        val from = maxOf(a, at)
        val to = minOf(b, at + s.length)
        if (to - from >= MIN) out += Segment(s.clip, s.start + from - at, s.start + to - at)
        at += s.length
    }
    return out
}

fun List<Segment>.keepBefore(t: Long) = slice(0, t)

fun List<Segment>.keepAfter(t: Long) = slice(t, Long.MAX_VALUE)

fun List<Segment>.remove(a: Long, b: Long) = slice(0, a) + slice(b, Long.MAX_VALUE)

/** Mengganti a..b. Kalau a sama dengan b, berarti menyisipkan tanpa membuang apa pun. */
fun List<Segment>.replace(a: Long, b: Long, new: Segment) = keepBefore(a) + new + keepAfter(b)

/** Potongan dan waktu sumber untuk posisi t. */
fun List<Segment>.locate(t: Long): Spot? {
    var at = 0L
    forEachIndexed { i, s ->
        val end = at + s.length
        if (t < end || i == lastIndex) {
            return Spot(i, at, minOf(s.start + maxOf(0, t - at), s.end - 1000))
        }
        at = end
    }
    return null
}

fun clock(t: Long, tenths: Boolean = false): String {
    val n = maxOf(0, t / 100_000)
    val s = n / 10
    val base = String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
    return if (tenths) "$base,${n % 10}" else base
}
