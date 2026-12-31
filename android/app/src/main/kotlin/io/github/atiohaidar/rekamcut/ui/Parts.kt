package io.github.atiohaidar.rekamcut.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun icon(name: String, fill: String = "", line: String = "") =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        if (fill.isNotEmpty()) addPath(addPathNodes(fill), fill = SolidColor(Color.Black))
        if (line.isNotEmpty()) addPath(
            addPathNodes(line), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

object Icons {
    val undo = icon("urungkan", line = "M8 5L4 9L8 13M4.5 9H14A5 5 0 0 1 14 19H10")
    val flip = icon("ganti", line = "M4 11A8 8 0 0 1 18.5 7.5M19 3.5V8H14.5M20 13A8 8 0 0 1 5.5 16.5M5 20.5V16H9.5")
    val import = icon("impor", line = "M4 6A2 2 0 0 1 6 4H18A2 2 0 0 1 20 6V18A2 2 0 0 1 18 20H6A2 2 0 0 1 4 18ZM12 8.5V15.5M8.5 12H15.5")
    val torch = icon("senter", line = "M13 3L6 13.5H11.5L10.5 21L18 10.5H12.5Z")
    val torchOn = icon("senter-nyala", fill = "M13 3L6 13.5H11.5L10.5 21L18 10.5H12.5Z", line = "M13 3L6 13.5H11.5L10.5 21L18 10.5H12.5Z")
    val play = icon("putar", fill = "M8 5L19 12L8 19Z")
    val pause = icon("jeda", fill = "M7 5H10.5V19H7ZM13.5 5H17V19H13.5Z")
    val sun = icon("terang", line = "M12 8A4 4 0 1 0 12 16A4 4 0 1 0 12 8M12 3V4.5M12 19.5V21M3 12H4.5M19.5 12H21M5.6 5.6L6.7 6.7M17.3 17.3L18.4 18.4M18.4 5.6L17.3 6.7M6.7 17.3L5.6 18.4")
    val mic = icon("mikrofon", line = "M12 3.5A2.8 2.8 0 0 0 9.2 6.3V11.2A2.8 2.8 0 0 0 14.8 11.2V6.3A2.8 2.8 0 0 0 12 3.5M6 11A6 6 0 0 0 18 11M12 17V20.5M9 20.5H15")
    val screen = icon("presentasi", line = "M3.5 5H20.5V16.5H3.5ZM9 20H15M12 16.5V20M10.3 8.3L14.3 10.8L10.3 13.3Z")
    val back = icon("mundur", line = "M14.5 6L8.5 12L14.5 18")
    val next = icon("maju", line = "M9.5 6L15.5 12L9.5 18")
    val zoomIn = icon("perbesar", line = "M10.5 4A6.5 6.5 0 1 0 10.5 17A6.5 6.5 0 1 0 10.5 4M15.3 15.3L20 20M10.5 7.5V13.5M7.5 10.5H13.5")
    val zoomOut = icon("perkecil", line = "M10.5 4A6.5 6.5 0 1 0 10.5 17A6.5 6.5 0 1 0 10.5 4M15.3 15.3L20 20M7.5 10.5H13.5")
    val close = icon("tutup", line = "M6.5 6.5L17.5 17.5M17.5 6.5L6.5 17.5")
}

@Composable
fun Label(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start) =
    BasicText(text, modifier, style.copy(color = color, textAlign = align), maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun Glyph(icon: ImageVector, color: Color, modifier: Modifier = Modifier) =
    Image(icon, null, modifier.size(22.dp), colorFilter = ColorFilter.tint(color))

@Composable
fun Dot(color: Color, size: Int = 11) = Box(Modifier.size(size.dp).background(color, CircleShape))

@Composable
fun Btn(
    text: String, modifier: Modifier = Modifier, main: Boolean = false, danger: Boolean = false,
    enabled: Boolean = true, tight: Boolean = false, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) {
    val c = colors
    Row(
        modifier.alpha(if (enabled) 1f else .45f).height(48.dp).clip(Corner)
            .background(if (main) c.dark else c.surface).border(1.dp, if (main) c.dark else c.border, Corner)
            .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = if (tight) 4.dp else 16.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Label(text, Type.button, if (danger) c.danger else if (main) c.onDark else c.text, lines = 1)
    }
}

@Composable
fun IconBtn(icon: ImageVector, name: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val c = colors
    Box(
        modifier.alpha(if (enabled) 1f else .45f).size(48.dp).clip(Corner).background(c.surface).border(1.dp, c.border, Corner)
            .clickable(enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, c.text) }
}

/** Menggeser sedikit demi sedikit. Ditahan berarti terus, makin lama makin cepat. */
@Composable
fun NudgeBtn(icon: ImageVector, name: String, onStep: (step: Int, holding: Boolean) -> Unit, onDone: () -> Unit) {
    val c = colors
    val step = rememberUpdatedState(onStep)
    val done = rememberUpdatedState(onDone)
    Box(
        Modifier.size(48.dp).clip(Corner).background(c.surface).border(1.dp, c.border, Corner)
            .semantics {
                contentDescription = name
                role = Role.Button
                onClick { step.value(1, false); done.value(); true }
            }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    coroutineScope {
                        val run = launch {
                            step.value(1, true)
                            delay(450)
                            var n = 0
                            while (true) {
                                step.value(if (n++ < 15) 1 else 5, true)
                                delay(90)
                            }
                        }
                        tryAwaitRelease()
                        run.cancel()
                    }
                    done.value()
                })
            },
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, c.text) }
}

/** Tombol di atas gambar kamera: latarnya gelap supaya terbaca di gambar apa pun. */
@Composable
fun OverBtn(name: String, modifier: Modifier = Modifier, on: Boolean = false, onClick: () -> Unit, content: @Composable (Color) -> Unit) {
    Box(
        modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.defaultMinSize(40.dp, 40.dp).background(if (on) Color(0xFFF4F4F0) else Color(0xA61C1D1B), Corner),
            contentAlignment = Alignment.Center,
        ) { content(if (on) Color(0xFF292925) else Color(0xFFF4F4F0)) }
    }
}

/** Penggeser mendatar sederhana dengan nilai bulat. */
@Composable
fun Slider(name: String, value: Int, range: IntRange, color: Color, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    val change = rememberUpdatedState(onChange)
    val span = (range.last - range.first).coerceAtLeast(1)
    Canvas(
        modifier.fillMaxWidth().height(48.dp)
            .semantics {
                contentDescription = name
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), range.first.toFloat()..range.last.toFloat(), span - 1)
                setProgress { change.value(Math.round(it)); true }
            }
            .pointerInput(range) {
                fun at(x: Float) = range.first + Math.round((x / size.width).coerceIn(0f, 1f) * span)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    change.value(at(down.position.x))
                    drag(down.id) {
                        it.consume()
                        change.value(at(it.position.x))
                    }
                }
            },
    ) {
        val x = size.width * (value - range.first) / span
        val y = size.height / 2
        drawRoundRect(color.copy(alpha = .4f), Offset(0f, y - 1.5.dp.toPx()), Size(size.width, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
        drawCircle(color, 9.dp.toPx(), Offset(x.coerceIn(9.dp.toPx(), size.width - 9.dp.toPx()), y))
    }
}

@Composable
fun Progress(value: Float, name: String) {
    val c = colors
    Canvas(Modifier.fillMaxWidth().height(6.dp).semantics {
        contentDescription = name
        progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
    }) {
        val r = CornerRadius(3.dp.toPx())
        drawRoundRect(c.bg2, cornerRadius = r)
        drawRoundRect(c.text, size = Size(size.width * value.coerceIn(0f, 1f), size.height), cornerRadius = r)
    }
}
