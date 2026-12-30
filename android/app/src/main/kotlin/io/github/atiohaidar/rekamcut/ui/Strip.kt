package io.github.atiohaidar.rekamcut.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.atiohaidar.rekamcut.data.Mark
import io.github.atiohaidar.rekamcut.data.SECOND
import io.github.atiohaidar.rekamcut.data.Segment
import io.github.atiohaidar.rekamcut.data.clock
import io.github.atiohaidar.rekamcut.data.locate
import io.github.atiohaidar.rekamcut.data.total
import io.github.atiohaidar.rekamcut.media.PEAK_RATE
import kotlin.math.abs
import kotlin.math.sqrt

private enum class Knob { Head, A, B }

/**
 * Garis waktu dengan gelombang suara. Satu jari menggeser posisi atau batas bagian,
 * dua jari memperbesar. Saat menandai rekaman panjang, tampilannya mendekat sendiri supaya
 * kesalahan kecil tetap mudah dipilih.
 */
@Composable
fun Strip(
    segments: List<Segment>, peaks: Map<String, ByteArray>, head: Long, mark: Mark?,
    onHead: (Long, Boolean) -> Unit, onMark: (Mark, Boolean) -> Unit,
) {
    val c = colors
    val all = remember(segments) { segments.total() }.coerceAtLeast(1)
    var span by remember { mutableLongStateOf(0L) } // 0 = semua terlihat
    var from by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    val shown = if (span in 1 until all) span else all
    val start = if (shown == all) 0 else from.coerceIn(0, all - shown)

    LaunchedEffect(mark != null) {
        if (mark != null && all > 40 * SECOND) {
            if (shown > 30 * SECOND) span = 20 * SECOND
            from = ((mark.a + mark.b) / 2 - 10 * SECOND).coerceIn(0, all - 20 * SECOND)
        }
    }
    LaunchedEffect(all) { if (span >= all) span = 0 }

    val now by rememberUpdatedState(Triple(head, mark, all))
    val view by rememberUpdatedState(start to shown)
    fun reveal(t: Long) {
        val (first, wide) = view
        val end = now.third
        if (wide >= end) return
        val edge = wide / 10
        if (t < first + edge) from = (t - edge).coerceIn(0, end - wide)
        else if (t > first + wide - edge) from = (t + edge - wide).coerceIn(0, end - wide)
    }
    LaunchedEffect(head) { if (!dragging && mark == null) reveal(head) }

    val moveHead by rememberUpdatedState(onHead)
    val moveMark by rememberUpdatedState(onMark)
    fun set(which: Knob, raw: Long, drag: Boolean) {
        val (_, m, end) = now
        val t = raw.coerceIn(0, end)
        when {
            which == Knob.Head || m == null -> moveHead(t, drag)
            which == Knob.A -> moveMark(Mark(minOf(t, m.b - 100_000).coerceAtLeast(0), m.b), drag)
            else -> moveMark(Mark(m.a, maxOf(t, m.a + 100_000).coerceAtMost(end)), drag)
        }
    }

    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().height(112.dp)) {
        val width = maxWidth
        Canvas(
            Modifier.fillMaxWidth().height(112.dp).pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    fun time(x: Float) = view.first + (x / size.width * view.second).toLong()
                    val t = time(down.position.x)
                    val m = now.second
                    val knob = if (m == null) Knob.Head else if (abs(t - m.a) < abs(t - m.b)) Knob.A else Knob.B
                    // Batas bagian digeser relatif supaya tidak tertutup jari; posisi biasa langsung meloncat.
                    val grab = when (knob) { Knob.A -> m!!.a - t; Knob.B -> m!!.b - t; else -> 0L }
                    val near = abs(grab) < view.second / 6
                    val shift = if (near) grab else 0L
                    dragging = true
                    var pinched = false
                    var moved = false
                    if (knob == Knob.Head) set(knob, t, true)
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.changes.count { it.pressed } >= 2) {
                            pinched = true
                            val end = now.third
                            val middle = e.calculateCentroid()
                            if (middle != Offset.Unspecified) {
                                val at = time(middle.x)
                                val next = (view.second / e.calculateZoom()).toLong().coerceIn(minOf(3 * SECOND, end), end)
                                span = if (next >= end) 0 else next
                                from = (at - (middle.x + e.calculatePan().x) / size.width * next).toLong().coerceIn(0, end - next)
                            }
                            e.changes.forEach { it.consume() }
                        } else {
                            val p = e.changes.firstOrNull { it.id == down.id }
                            if (p == null || !p.pressed) break
                            if (!pinched && p.positionChanged()) {
                                moved = true
                                p.consume()
                                val to = time(p.position.x) + shift
                                set(knob, to, true)
                                reveal(to.coerceIn(0, now.third))
                            }
                        }
                    }
                    dragging = false
                    // Ketukan tanpa geser di mode tandai memindahkan batas terdekat ke situ.
                    val (h, last, _) = now
                    when {
                        pinched -> set(Knob.Head.takeIf { last == null } ?: knob, if (last == null) h else if (knob == Knob.A) last.a else last.b, false)
                        !moved && knob != Knob.Head -> set(knob, t, false)
                        last == null -> set(Knob.Head, h, false)
                        else -> set(knob, if (knob == Knob.A) last.a else last.b, false)
                    }
                }
            },
        ) {
            val top = 40.dp.toPx()
            val high = 64.dp.toPx()
            val r = CornerRadius(8.dp.toPx())
            fun x(t: Long) = (t - start).toFloat() / shown * size.width
            drawRoundRect(c.surface, Offset(0f, top), Size(size.width, high), r)
            clipRect(0f, top, size.width, top + high) {
                val gap = 5.dp.toPx()
                var px = 6.dp.toPx()
                val points = maxOf(1, Math.round(shown / 1e6 / size.width * gap * PEAK_RATE).toInt())
                while (px < size.width - gap) {
                    val s = segments.locate(start + (px / size.width * shown).toLong()) ?: break
                    val p = peaks[segments[s.index].clip]
                    var peak = 0
                    if (p != null) {
                        val i = (s.source * PEAK_RATE / SECOND).toInt()
                        for (k in i until minOf(i + points, p.size)) peak = maxOf(peak, p[k].toInt() and 0xff)
                    }
                    val h = (4 + minOf(1f, sqrt(peak / 255f) * 1.15f) * 44).dp.toPx()
                    drawRect(c.wave, Offset(px, top + high / 2 - h / 2), Size(2.5.dp.toPx(), h))
                    px += gap
                }
                var at = 0L
                for (s in segments.dropLast(1)) {
                    at += s.length
                    drawRect(c.bg, Offset(x(at) - 1.5.dp.toPx(), top), Size(3.dp.toPx(), high))
                }
                if (mark != null) stripes(x(mark.a), x(mark.b), top, high, c.text.copy(alpha = .3f), null)
                else if (all - head > 50_000) stripes(x(head), size.width, top, high, c.border, c.bg.copy(alpha = .88f))
            }
            drawRoundRect(c.border, Offset(0f, top), Size(size.width, high), r, Stroke(1.dp.toPx()))

            fun line(t: Long, grip: Boolean) {
                val at = x(t)
                if (at < -4 || at > size.width + 4) return
                val px1 = at.coerceIn(1.5.dp.toPx(), size.width - 1.5.dp.toPx())
                drawRoundRect(c.text, Offset(px1 - 1.5.dp.toPx(), top - 8.dp.toPx()), Size(3.dp.toPx(), 80.dp.toPx()), CornerRadius(2.dp.toPx()))
                if (grip) drawRoundRect(c.text, Offset(px1 - 6.5.dp.toPx(), top + 22.dp.toPx()), Size(13.dp.toPx(), 20.dp.toPx()), CornerRadius(5.dp.toPx()))
            }
            fun flag(t: Long, text: String) {
                val at = x(t)
                if (at < 0 || at > size.width) return
                val laid = measurer.measure(text, Type.mono.copy(color = c.bg))
                val w = laid.size.width + 18.dp.toPx()
                val h = laid.size.height + 8.dp.toPx()
                val left = (at - w / 2).coerceIn(0f, size.width - w)
                drawRoundRect(c.text, Offset(left, 0f), Size(w, h), CornerRadius(8.dp.toPx()))
                drawText(laid, topLeft = Offset(left + 9.dp.toPx(), 4.dp.toPx()))
            }
            if (mark != null) {
                line(mark.a, true)
                line(mark.b, true)
                flag(head, clock(head, true))
            } else {
                if (all - head > 50_000 && size.width - x(head) > 160.dp.toPx()) {
                    val laid = measurer.measure("Diganti kalau Lanjut", Type.label.copy(color = c.text))
                    val w = laid.size.width + 16.dp.toPx()
                    val left = (maxOf(0f, x(head)) + size.width - w) / 2
                    val y = top + (high - laid.size.height) / 2
                    drawRoundRect(c.bg, Offset(left, y - 2.dp.toPx()), Size(w, laid.size.height + 4.dp.toPx()), CornerRadius(6.dp.toPx()))
                    drawText(laid, topLeft = Offset(left + 8.dp.toPx(), y))
                }
                line(head, false)
                flag(head, clock(head, shown < 60 * SECOND))
            }
            if (shown < all) {
                val y = size.height - 2.dp.toPx()
                drawRect(c.border, Offset(0f, y), Size(size.width, 2.dp.toPx()))
                drawRect(c.muted, Offset(size.width * start / all, y), Size(maxOf(4.dp.toPx(), size.width * shown / all), 2.dp.toPx()))
            }
        }

        // Pegangan untuk TalkBack.
        val density = LocalDensity.current
        @Composable
        fun handle(which: Knob, t: Long, name: String) {
            val x = with(density) { (width.toPx() * (t - start) / shown).coerceIn(0f, width.toPx()).toDp() }
            Box(Modifier.offset((x - 24.dp).coerceIn(0.dp, width - 48.dp), 48.dp).size(48.dp).semantics {
                contentDescription = name
                stateDescription = clock(t, true)
                progressBarRangeInfo = ProgressBarRangeInfo(t / 1e6f, 0f..all / 1e6f, (all / 100_000).toInt().coerceIn(0, 100_000))
                setProgress { set(which, (it * 1e6).toLong(), false); true }
            })
        }
        if (mark != null) {
            handle(Knob.A, mark.a, "Awal bagian")
            handle(Knob.B, mark.b, "Akhir bagian")
        } else {
            handle(Knob.Head, head, "Posisi")
        }
    }
}

private fun DrawScope.stripes(from: Float, to: Float, top: Float, high: Float, color: androidx.compose.ui.graphics.Color, under: androidx.compose.ui.graphics.Color?) {
    val a = from.coerceIn(0f, size.width)
    val b = to.coerceIn(0f, size.width)
    if (b <= a) return
    clipRect(a, top, b, top + high) {
        if (under != null) drawRect(under, Offset(a, top), Size(b - a, high))
        val step = 11.dp.toPx()
        var x = a - high
        while (x < b) {
            drawLine(color, Offset(x, top + high), Offset(x + high, top), 4.dp.toPx())
            x += step
        }
    }
}
