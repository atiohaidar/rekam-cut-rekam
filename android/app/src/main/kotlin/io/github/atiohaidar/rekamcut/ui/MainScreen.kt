package io.github.atiohaidar.rekamcut.ui

import android.net.Uri
import android.view.TextureView
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.viewfinder.core.FocusState
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.atiohaidar.rekamcut.EditorModel
import io.github.atiohaidar.rekamcut.Mode
import io.github.atiohaidar.rekamcut.data.SECOND
import io.github.atiohaidar.rekamcut.data.clock
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private enum class Sheet { Simpan, Baru, Kualitas }

@Composable
fun MainScreen(
    m: EditorModel, allowed: Boolean, onAllow: () -> Unit, onImport: () -> Unit,
    onOpen: (Uri) -> Unit, onSave: (String) -> Unit,
) {
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(m.saving != null) { if (m.saving == null && sheet == Sheet.Simpan) sheet = null }

    RekamCutTheme(night = m.mode == Mode.Merekam) {
        val c = colors
        Column(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding().padding(horizontal = 16.dp)) {
            if (m.mode != Mode.Merekam) Header(m, allowed, onImport) { sheet = it } else Box(Modifier.height(12.dp))
            m.notice?.let { n ->
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(Corner)
                        .background(if (n.video == null) c.recBg else c.surface).border(1.dp, if (n.video == null) c.recBg else c.border, Corner)
                        .semantics { liveRegion = LiveRegionMode.Polite }.padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Label(n.text, Type.body, if (n.video == null) c.recInk else c.text, Modifier.weight(1f).padding(vertical = 10.dp))
                    n.video?.let { uri ->
                        Box(Modifier.height(48.dp).clickable(role = Role.Button) { onOpen(uri) }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                            Label("Buka", Type.button, c.text)
                        }
                    }
                    Box(
                        Modifier.size(48.dp).clickable(role = Role.Button) { m.notice = null }.semantics { contentDescription = "Tutup pesan" },
                        contentAlignment = Alignment.Center,
                    ) { Glyph(Icons.close, if (n.video == null) c.recInk else c.text) }
                }
            }
            Stage(m, allowed, Modifier.weight(1f).fillMaxWidth())
            when (m.mode) {
                Mode.Merekam -> RecordBar(m)
                Mode.Jeda -> Box(Modifier.padding(top = 10.dp)) {
                    Strip(m.segments, m.peaks, m.head, m.mark, m::seek, m::setMark)
                }
                else -> Unit
            }
            if (m.mode == Mode.Jeda && m.mark == null) EditBar(m, allowed, onAllow)
            Footer(m, allowed, onAllow, onImport)
        }

        when (sheet) {
            Sheet.Simpan -> SaveSheet(m, name, { name = it }, { onSave(name) }) {
                m.cancelSave()
                sheet = null
            }
            Sheet.Baru -> Sheet("Mulai video baru?", { sheet = null }) {
                Label(
                    if (m.project.broken.isEmpty()) "Rekaman ini dihapus dan tidak bisa dikembalikan."
                    else "Rekaman ini dihapus dan tidak bisa dikembalikan, termasuk yang belum bisa dibuka.",
                    Type.body, colors.body,
                )
                Actions {
                    Btn("Batal", Modifier.weight(1f)) { sheet = null }
                    Btn("Hapus", Modifier.weight(1f), danger = true) {
                        sheet = null
                        name = ""
                        m.reset()
                    }
                }
            }
            Sheet.Kualitas -> QualitySheet(m) { sheet = null }
            null -> Unit
        }
        m.importing?.let { p ->
            Sheet("Mengambil video", {}) {
                Progress(p, "Mengambil video")
                Actions { Btn("Batal", Modifier.weight(1f)) { m.cancelImport() } }
            }
        }
    }
}

@Composable
private fun Header(m: EditorModel, allowed: Boolean, onImport: () -> Unit, open: (Sheet) -> Unit) {
    val c = colors
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Label("RekamCut", Type.logo, c.text, lines = 1)
            m.minutesLeft?.takeIf { m.mode != Mode.Memuat }?.let { n ->
                val low = n < 10
                Label(
                    "Cukup ±$n menit", Type.small, if (low) c.warnInk else c.muted,
                    if (low) Modifier.background(c.warnBg, Corner).padding(horizontal = 6.dp, vertical = 1.dp) else Modifier, lines = 1,
                )
            }
        }
        if (m.mode == Mode.Jeda) {
            IconBtn(Icons.import, "Tambah video dari galeri", enabled = !m.busy && m.mark == null, onClick = onImport)
            Btn("Baru", enabled = !m.busy) { open(Sheet.Baru) }
            Btn("Simpan", enabled = !m.busy && m.mark == null) {
                m.player.pause()
                open(Sheet.Simpan)
            }
        } else if (m.mode == Mode.Siap && allowed && m.camera.bound && m.camera.sizes.isNotEmpty()) {
            Box(
                Modifier.height(48.dp).clip(Corner).background(c.surface).border(1.dp, c.border, Corner)
                    .clickable(role = Role.Button) { open(Sheet.Kualitas) }.padding(horizontal = 14.dp)
                    .clearAndSetSemantics { contentDescription = "Kualitas, ${m.camera.size.label} ${m.camera.fps} fps" },
                contentAlignment = Alignment.Center,
            ) { Label("${m.camera.size.label} · ${m.camera.fps}", Type.mono, c.text) }
        }
    }
}

@Composable
private fun Stage(m: EditorModel, allowed: Boolean, modifier: Modifier) {
    val c = colors
    Box(modifier, contentAlignment = Alignment.Center) {
        if (m.mode != Mode.Jeda) {
            Box(Modifier.aspectRatio(9f / 16f, matchHeightConstraintsFirst = true).clip(BigCorner).background(c.bg2), contentAlignment = Alignment.Center) {
                if (!allowed) Label("Butuh izin kamera dan mic.", Type.body, c.body, Modifier.padding(20.dp))
            }
        }
        // Pratinjau tetap dipasang di belakang selama jeda, supaya Lanjut tidak perlu menyalakan ulang kamera.
        if (allowed) CameraLayer(m)
        if (m.mode == Mode.Jeda) {
            Box(Modifier.fillMaxSize().background(c.bg), contentAlignment = Alignment.Center) { PlayerLayer(m) }
        }
    }
}

@Composable
private fun BoxScope.CameraLayer(m: EditorModel) {
    val request = m.camera.request ?: return
    val c = colors
    var focusAt by remember(request) { mutableStateOf<Offset?>(null) }
    var focus by remember(request) { mutableIntStateOf(FocusState.INACTIVE) }
    var touched by remember(request) { mutableIntStateOf(0) }
    LaunchedEffect(focusAt, touched, m.camera.exposure) {
        if (focusAt != null) {
            delay(5_000)
            focusAt = null
        }
    }
    Box(Modifier.align(Alignment.Center).aspectRatio(9f / 16f, matchHeightConstraintsFirst = true).clip(BigCorner)) {
        CameraXViewfinder(
            surfaceRequest = request,
            modifier = Modifier.fillMaxSize().semantics { contentDescription = "Pratinjau kamera. Ketuk untuk fokus" },
            // Sedikit lebih boros, tapi sudut dan tumpukannya benar di semua ponsel.
            implementationMode = ImplementationMode.EMBEDDED,
            contentScale = ContentScale.Crop,
            isTapToFocusEnabled = true,
            onTapToFocus = { at, state ->
                if (state == FocusState.STARTED) {
                    focusAt = at
                    touched++
                }
                focus = state
            },
            isPinchToZoomEnabled = true,
            onZoomRatioChanged = { m.camera.zoom = it },
        )
        focusAt?.let { at ->
            val half = with(LocalDensity.current) { 32.dp.toPx() }
            Box(
                Modifier.offset { IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt()) }.size(64.dp)
                    .border(if (focus == FocusState.FOCUSED) 2.5.dp else 1.5.dp, Color(0xFFF4F4F0), BigCorner),
            )
        }
        if (m.mode == Mode.Jeda) return@Box

        if (m.mode == Mode.Merekam) {
            Row(
                Modifier.padding(12.dp).background(c.recBg, Corner).padding(horizontal = 12.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Dot(c.rec, 9)
                Label(clock(m.base + m.elapsed), Type.mono, c.recInk, Modifier.semantics { contentDescription = "Merekam" })
            }
            val left = m.minutesLeft
            val warn = if (m.quiet) "Mic tidak terdengar" else if (left != null && left < 5) "Ruang tinggal ±$left menit" else null
            if (warn != null) {
                Label(
                    warn, Type.label, c.warnInk,
                    Modifier.padding(start = 12.dp, top = 54.dp).background(c.warnBg, Corner).padding(horizontal = 12.dp, vertical = 5.dp)
                        .semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        }
        if (m.camera.hasTorch) {
            OverBtn("Senter", Modifier.align(Alignment.TopEnd).padding(6.dp), m.camera.torch, m.camera::toggleTorch) {
                Glyph(if (m.camera.torch) Icons.torchOn else Icons.torch, it)
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (focusAt != null && m.camera.exposureRange.last > m.camera.exposureRange.first) {
                Row(
                    Modifier.widthIn(max = 260.dp).background(Color(0xA61C1D1B), Corner).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Glyph(Icons.sun, Color(0xFFF4F4F0))
                    Slider("Terang", m.camera.exposure, m.camera.exposureRange, Color(0xFFF4F4F0), onChange = m.camera::expose)
                }
            }
            val lenses = m.camera.lenses.filter { m.mode != Mode.Merekam || m.camera.sameCamera(it) }
            if (lenses.size > 1) {
                val near = lenses.lastOrNull { it.shown <= m.camera.shownZoom + 0.05f } ?: lenses.first()
                Row {
                    lenses.forEach { lens ->
                        OverBtn("Lensa ${lens.label}", on = lens === near, onClick = { m.lens(lens) }) {
                            val exact = "%.1f×".format(m.camera.shownZoom).replace('.', ',').replace(",0×", "×")
                            Label(if (lens === near) exact else lens.label, Type.small, it, Modifier.padding(horizontal = 4.dp), lines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerLayer(m: EditorModel) {
    val c = colors
    val playing = m.player.playing
    Box(
        Modifier.aspectRatio(m.player.aspect, matchHeightConstraintsFirst = m.player.aspect < 1f).clip(BigCorner).background(c.bg2)
            .clickable(remember { MutableInteractionSource() }, null, role = Role.Button) { m.toggle() }
            .semantics { contentDescription = if (playing) "Berhenti" else "Putar" },
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { TextureView(it).also(m.player::show) }, onRelease = m.player::hide, modifier = Modifier.fillMaxSize(),
        )
        if (!playing) {
            Box(Modifier.size(56.dp).background(Color(0xF0FCFCFA), CircleShape), contentAlignment = Alignment.Center) {
                Glyph(Icons.play, Color(0xFF292925))
            }
        }
    }
}

@Composable
private fun RecordBar(m: EditorModel) {
    val c = colors
    Canvas(Modifier.fillMaxWidth().padding(top = 14.dp).height(6.dp).clearAndSetSemantics {}) {
        val all = m.base + m.elapsed + m.behind
        val span = maxOf(all * 1.25f, all + 10f * SECOND)
        val r = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx())
        val before = size.width * m.base / span
        val gap = if (m.base > 0) 4.dp.toPx() else 0f
        if (m.base > 0) drawRoundRect(c.border, size = size.copy(width = before), cornerRadius = r)
        drawRoundRect(Color(0xFFC97A6A), Offset(before + gap, 0f), size.copy(width = size.width * m.elapsed / span), r)
        if (m.behind > 0) {
            val from = before + gap + size.width * m.elapsed / span + 4.dp.toPx()
            drawRoundRect(c.border, Offset(from, 0f), size.copy(width = size.width * m.behind / span), r)
        }
    }
}

/** Selalu tampil selama jeda, supaya garis waktu tidak bergeser saat digeser jari. */
@Composable
private fun EditBar(m: EditorModel, allowed: Boolean, onAllow: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn(
            "Sisipkan", Modifier.weight(1f), enabled = !m.busy && !m.atEnd, leading = { Dot(colors.recDot) },
            onClick = { if (allowed) m.record(insert = true) else onAllow() },
        )
        Btn("Tandai", Modifier.weight(1f), enabled = !m.busy, onClick = m::startMark)
    }
}

@Composable
private fun Footer(m: EditorModel, allowed: Boolean, onAllow: () -> Unit, onImport: () -> Unit) {
    val c = colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 88.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        val mark = m.mark
        when {
            m.mode == Mode.Memuat -> Unit
            m.mode == Mode.Merekam -> {
                Btn(if (m.busy) "Menyiapkan…" else "Jeda", Modifier.weight(1f), main = true, enabled = !m.busy, leading = { Glyph(Icons.pause, c.onDark) }, onClick = m::pause)
                if (m.camera.canFlip) IconBtn(Icons.flip, "Ganti kamera", enabled = !m.busy, onClick = m::flip)
            }
            m.mode == Mode.Jeda && mark != null -> {
                Btn("Batal", onClick = m::cancelMark)
                val tenths = (mark.b - mark.a) / 100_000
                Btn("Buang ${tenths / 10},${tenths % 10} dtk", Modifier.weight(1f), main = true, enabled = !m.busy, onClick = m::cut)
            }
            m.mode == Mode.Jeda -> {
                IconBtn(Icons.undo, "Urungkan", enabled = !m.busy && m.canUndo, onClick = m::undo)
                Btn(
                    "Lanjut" + if (m.atEnd) "" else " dari ${clock(m.head)}", Modifier.weight(1f), main = true, enabled = !m.busy,
                    leading = { Dot(c.recDot) }, onClick = { if (allowed) m.record() else onAllow() },
                )
            }
            else -> {
                IconBtn(Icons.import, "Tambah video dari galeri", enabled = !m.busy, onClick = onImport)
                if (!allowed) Btn("Izinkan kamera", Modifier.weight(1f), main = true, onClick = onAllow)
                else if (m.camera.bound) Btn("Rekam", Modifier.weight(1f), main = true, enabled = !m.busy, leading = { Dot(c.recDot) }, onClick = { m.record() })
                else Btn("Nyalakan kamera", Modifier.weight(1f), main = true, enabled = !m.busy, onClick = m::wakeCamera)
                if (m.camera.canFlip) IconBtn(Icons.flip, "Ganti kamera", enabled = !m.busy, onClick = m::flip)
            }
        }
    }
}

@Composable
private fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = colors
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(
            Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClick = onClose).safeDrawingPadding().imePadding().padding(16.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(BigCorner).background(c.surface).border(1.dp, c.border, BigCorner)
                    .clickable(remember { MutableInteractionSource() }, null) {}.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Label(title, Type.title, c.text)
                content()
            }
        }
    }
}

@Composable
private fun Actions(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

@Composable
private fun SaveSheet(m: EditorModel, name: String, onName: (String) -> Unit, onSave: () -> Unit, onClose: () -> Unit) {
    val c = colors
    val saving = m.saving
    // Selama menyimpan, hanya tombol Batal yang membatalkan, bukan sentuhan tak sengaja di luar.
    Sheet("Simpan video", { if (saving == null) onClose() }) {
        if (saving != null) {
            Progress(saving, "Menyimpan")
            Label("${(saving * 100).toInt()}%", Type.mono, c.body)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label("Nama", Type.label, c.text)
                BasicTextField(
                    name, { onName(it.take(80)) }, Modifier.fillMaxWidth().semantics { contentDescription = "Nama" }, singleLine = true,
                    textStyle = Type.body.copy(color = c.text), cursorBrush = SolidColor(c.text),
                    decorationBox = { inner ->
                        Box(Modifier.height(48.dp).clip(Corner).background(c.surface).border(1.dp, c.border, Corner).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                            if (name.isEmpty()) Label("Rekaman", Type.body, c.muted)
                            inner()
                        }
                    },
                )
            }
            Label(clock(m.total), Type.mono, c.body)
        }
        Actions {
            Btn("Batal", Modifier.weight(1f), onClick = onClose)
            if (saving == null) Btn("Simpan", Modifier.weight(1f), main = true, enabled = !m.busy, onClick = onSave)
        }
    }
}

@Composable
private fun QualitySheet(m: EditorModel, onClose: () -> Unit) {
    val cam = m.camera
    Sheet("Kualitas", onClose) {
        Options(cam.sizes.map { it.label }, cam.sizes.indexOf(cam.size)) { m.quality(cam.sizes[it], cam.fps) }
        if (cam.can60) Options(listOf("30 fps", "60 fps"), if (cam.fps == 60) 1 else 0) { m.quality(cam.size, if (it == 1) 60 else 30) }
        Actions { Btn("Selesai", Modifier.weight(1f), main = true, onClick = onClose) }
    }
}

@Composable
private fun Options(names: List<String>, chosen: Int, onChoose: (Int) -> Unit) {
    val c = colors
    Row(Modifier.fillMaxWidth().clip(Corner).border(1.dp, c.border, Corner)) {
        names.forEachIndexed { i, n ->
            Box(
                Modifier.weight(1f).height(48.dp).background(if (i == chosen) c.dark else c.surface)
                    .selectable(i == chosen, role = Role.RadioButton) { if (i != chosen) onChoose(i) },
                contentAlignment = Alignment.Center,
            ) { Label(n, Type.button, if (i == chosen) c.onDark else c.text, lines = 1) }
        }
    }
}
