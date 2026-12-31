package io.github.atiohaidar.rekamcut.ui

import android.net.Uri
import android.os.SystemClock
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import io.github.atiohaidar.rekamcut.camera.Trial
import io.github.atiohaidar.rekamcut.data.Mark
import io.github.atiohaidar.rekamcut.data.SECOND
import io.github.atiohaidar.rekamcut.data.clock
import io.github.atiohaidar.rekamcut.seconds
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.math.sqrt

private enum class Sheet { Simpan, Baru, Kualitas, Isi, Mic, Layar }

/**
 * Menahan ketukan sesaat setelah susunan tombol berganti, supaya ketuk ganda tidak kena tombol
 * lain yang baru muncul di tempat yang sama.
 */
@Composable
private fun rememberCalm(vararg keys: Any?): (() -> Unit) -> (() -> Unit) {
    val since = remember(*keys) { SystemClock.uptimeMillis() }
    return { work -> { if (SystemClock.uptimeMillis() - since > 600) work() } }
}

@Composable
fun MainScreen(
    m: EditorModel, allowed: Boolean, onAllow: () -> Unit, onImport: () -> Unit,
    onOpen: (Uri) -> Unit, onShare: (Uri) -> Unit, onSave: (String) -> Unit, onPresent: (wide: Boolean) -> Unit,
) {
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    val zoom = remember { StripView() }
    LaunchedEffect(m.saving != null) { if (m.saving == null && sheet == Sheet.Simpan) sheet = null }

    RekamCutTheme(night = m.mode == Mode.Merekam) {
        val c = colors
        Column(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding().padding(horizontal = 16.dp)) {
            if (m.mode != Mode.Merekam) Header(m, allowed) { sheet = it } else Box(Modifier.height(12.dp))
            m.notice?.let { n ->
                val calm = n.video != null || n.undo || n.mic
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(Corner)
                        .background(if (calm) c.surface else c.recBg).border(1.dp, if (calm) c.border else c.recBg, Corner)
                        .semantics { liveRegion = LiveRegionMode.Polite }.padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Label(n.text, Type.body, if (calm) c.text else c.recInk, Modifier.weight(1f).padding(vertical = 10.dp))
                    n.video?.let { uri ->
                        TextBtn("Buka") { onOpen(uri) }
                        TextBtn("Bagikan") { onShare(uri) }
                    }
                    if (n.undo) TextBtn("Urungkan", m::undo)
                    if (n.mic && allowed) TextBtn("Cek suara") {
                        m.notice = null
                        sheet = Sheet.Mic
                    }
                    Box(
                        Modifier.size(48.dp).clickable(role = Role.Button) { m.notice = null }.semantics { contentDescription = "Tutup pesan" },
                        contentAlignment = Alignment.Center,
                    ) { Glyph(Icons.close, if (calm) c.text else c.recInk) }
                }
            }
            Stage(m, allowed, Modifier.weight(1f).fillMaxWidth())
            when (m.mode) {
                Mode.Merekam -> RecordBar(m)
                Mode.Jeda -> {
                    TimeBar(m, zoom)
                    Strip(m.segments, m.peaks, m.head, m.mark, m::seek, m::setMark, zoom)
                    EditBar(m) { sheet = Sheet.Isi }
                }
                else -> Unit
            }
            Footer(m, allowed, onAllow, onImport, sheet) { sheet = Sheet.Mic }
        }

        when (if (m.saving != null) Sheet.Simpan else sheet) {
            Sheet.Simpan -> SaveSheet(m, name, { name = it }, { onSave(name) }) {
                if (m.saving != null) m.cancelSave()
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
            Sheet.Layar -> ScreenSheet(m, { sheet = null }) {
                sheet = null
                if (allowed) onPresent(it) else onAllow()
            }
            Sheet.Isi -> FillSheet(m, { sheet = null }, { sheet = Sheet.Layar }, {
                sheet = null
                if (allowed) m.recordInto() else onAllow()
            }) {
                sheet = null
                onImport()
            }
            Sheet.Mic -> MicSheet(m) { sheet = null }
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
private fun Header(m: EditorModel, allowed: Boolean, open: (Sheet) -> Unit) {
    val c = colors
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val paused = m.mode == Mode.Jeda
        // Baru dan Simpan sengaja berjauhan, karena yang satu menghapus.
        if (paused) Btn("Baru", enabled = !m.busy) { open(Sheet.Baru) }
        Column(Modifier.weight(1f), horizontalAlignment = if (paused) Alignment.CenterHorizontally else Alignment.Start) {
            if (paused) Label("Total ${clock(m.total)}", Type.mono, c.text, lines = 1)
            else Label("RekamCut", Type.logo, c.text, lines = 1)
            m.minutesLeft?.takeIf { m.mode != Mode.Memuat }?.let { n ->
                val low = n < 10
                Label(
                    "Sisa ±$n menit", Type.small, if (low) c.warnInk else c.muted,
                    if (low) Modifier.background(c.warnBg, Corner).padding(horizontal = 6.dp, vertical = 1.dp) else Modifier, lines = 1,
                )
            }
        }
        if (paused) {
            Btn("Simpan", enabled = !m.busy && m.mark == null) {
                m.player.pause()
                open(Sheet.Simpan)
            }
        } else if (m.mode == Mode.Siap && allowed && m.camera.bound && m.camera.sizes.isNotEmpty()) {
            IconBtn(Icons.screen, "Presentasi") { open(Sheet.Layar) }
            IconBtn(Icons.mic, "Mikrofon") { open(Sheet.Mic) }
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
        if (allowed && !m.screen) CameraLayer(m)
        if (m.screen) ScreenLayer(m)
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
            m.filling?.let {
                Label(
                    it, Type.label, Color(0xFFF4F4F0),
                    Modifier.padding(start = 12.dp, top = 52.dp).background(Color(0xA61C1D1B), Corner).padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            val left = m.minutesLeft
            val warn = if (m.quiet) "Mic tidak terdengar" else if (left != null && left < 5) "Ruang tinggal ±$left menit" else null
            if (warn != null) {
                Label(
                    warn, Type.label, c.warnInk,
                    Modifier.padding(start = 12.dp, top = if (m.filling == null) 52.dp else 92.dp).background(c.warnBg, Corner).padding(horizontal = 12.dp, vertical = 5.dp)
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

/** Yang terlihat kalau RekamCut dibuka di tengah presentasi. */
@Composable
private fun ScreenLayer(m: EditorModel) {
    val c = colors
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Glyph(Icons.screen, c.text, Modifier.size(40.dp))
        if (m.elapsed > 0) Label(clock(m.base + m.elapsed), Type.mono, c.text, Modifier.semantics { contentDescription = "Merekam layar" })
        Label(
            if (m.elapsed > 0) "Layar sedang direkam, termasuk halaman ini. Kembali ke presentasimu." else "Buka presentasimu, lalu ketuk Mulai.",
            Type.body, c.body, align = androidx.compose.ui.text.style.TextAlign.Center,
        )
        if (m.quiet) Label("Mic tidak terdengar", Type.label, c.warnInk, Modifier.background(c.warnBg, Corner).padding(horizontal = 12.dp, vertical = 5.dp))
    }
}

/** Penjelasan singkat sebelum dialog izin dari Android. */
@Composable
private fun ScreenSheet(m: EditorModel, onClose: () -> Unit, onNext: (wide: Boolean) -> Unit) {
    val c = colors
    var wide by rememberSaveable { mutableStateOf(m.segments.isEmpty() || m.player.aspect >= 1f) }
    Sheet("Presentasi", onClose) {
        Label("Layar direkam bersama mukamu. Buka PowerPoint atau aplikasi lain, lalu ketuk Mulai.", Type.body, c.body)
        Actions {
            for ((name, on) in listOf("Rebah" to true, "Tegak" to false)) {
                Box(
                    Modifier.weight(1f).height(48.dp).clip(Corner).background(if (wide == on) c.bg2 else c.surface)
                        .border(if (wide == on) 2.dp else 1.dp, if (wide == on) c.text else c.border, Corner)
                        .selectable(wide == on, role = Role.RadioButton) { wide = on },
                    contentAlignment = Alignment.Center,
                ) { Label(name, Type.button, c.text) }
            }
        }
        Actions {
            Btn("Batal", Modifier.weight(1f), onClick = onClose)
            Btn("Lanjut", Modifier.weight(1f), main = true, enabled = !m.busy) { onNext(wide) }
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

@Composable
private fun TextBtn(text: String, onClick: () -> Unit) =
    Box(Modifier.height(48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Label(text, Type.button, colors.text, lines = 1)
    }

/** Posisi sekarang, di atas garis waktu supaya tidak tertutup jari, dengan tombol geser halus. */
@Composable
private fun TimeBar(m: EditorModel, zoom: StripView) {
    val c = colors
    val mark = m.mark
    val end = zoom.knob == Knob.B
    fun nudge(tenths: Int, holding: Boolean) {
        val d = tenths * 100_000L
        val now = m.mark
        val at = if (now == null) m.head else if (zoom.knob == Knob.B) now.b else now.a
        // Menggeser halus baru berguna kalau garis waktunya dekat.
        if (zoom.span == 0L) zoom.near(at, m.total)
        when {
            now == null -> m.seek(m.head + d, holding)
            zoom.knob == Knob.B -> m.setMark(Mark(now.a, (now.b + d).coerceIn(now.a + 100_000, m.total)), holding)
            else -> m.setMark(Mark((now.a + d).coerceIn(0, now.b - 100_000), now.b), holding)
        }
    }
    fun done() {
        val now = m.mark
        if (now == null) m.seek(m.head, false) else m.setMark(now, false)
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NudgeBtn(Icons.back, "Mundur sedikit", { n, h -> nudge(-n, h) }, ::done)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            if (mark == null) {
                Label(clock(m.head, true), Type.mono, c.text, lines = 1)
                // Semua suntingan di tengah berawal dari sini, jadi harus tertulis.
                if (m.atEnd) Label("Geser garis untuk mengubah", Type.label, c.muted, lines = 1)
            } else {
                Label("${clock(mark.a, true)} – ${clock(mark.b, true)}", Type.mono, c.text, lines = 1)
                Label(if (end) "Geser akhir" else "Geser awal", Type.label, c.danger, lines = 1)
            }
        }
        NudgeBtn(Icons.next, "Maju sedikit", ::nudge, ::done)
        if (m.total > StripView.NEAR) {
            val near = zoom.span != 0L
            IconBtn(if (near) Icons.zoomOut else Icons.zoomIn, if (near) "Lihat semua" else "Perbesar garis waktu") {
                if (near) zoom.span = 0 else zoom.near(if (mark == null) m.head else if (end) mark.b else mark.a, m.total)
            }
        }
    }
}

/** Tingginya sama saat memilih bagian, supaya garis waktu tidak berpindah. */
@Composable
private fun EditBar(m: EditorModel, onFill: () -> Unit) {
    val calm = rememberCalm(m.mode, m.mark == null)
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val each = Modifier.weight(1f)
        if (m.mark == null) {
            Btn("Urungkan", each, enabled = !m.busy && m.canUndo, tight = true, onClick = calm(m::undo))
            Btn("Sisipkan", each, enabled = !m.busy, tight = true, onClick = calm(onFill))
            Btn("Potong", each, enabled = !m.busy, tight = true, onClick = calm(m::startMark))
        } else {
            Btn("Batal", each, onClick = calm(m::cancelMark))
            Btn("Ganti", each, enabled = !m.busy, onClick = calm(onFill))
        }
    }
}

/** Mengisi titik atau bagian terpilih, dengan rekaman baru atau video dari galeri. */
@Composable
private fun FillSheet(m: EditorModel, onClose: () -> Unit, onScreen: () -> Unit, onRecord: () -> Unit, onGallery: () -> Unit) {
    val c = colors
    val mark = m.mark
    val title = if (mark != null) "Ganti bagian ini" else if (m.atEnd) "Tambah di akhir" else "Sisipkan di ${clock(m.head)}"
    Sheet(title, onClose) {
        Label(if (mark != null) "${clock(mark.a, true)} – ${clock(mark.b, true)} diganti, gambar dan suaranya. Penggantinya boleh lebih panjang atau pendek." else "Tidak ada yang dibuang.", Type.body, c.body)
        Btn("Rekam sekarang", Modifier.fillMaxWidth(), main = true, leading = { Dot(c.recDot) }, onClick = onRecord)
        Btn("Rekam layar", Modifier.fillMaxWidth(), leading = { Glyph(Icons.screen, c.text) }, onClick = onScreen)
        Btn("Ambil dari galeri", Modifier.fillMaxWidth(), onClick = onGallery)
        Btn("Batal", Modifier.fillMaxWidth(), onClick = onClose)
    }
}

@Composable
private fun Footer(m: EditorModel, allowed: Boolean, onAllow: () -> Unit, onImport: () -> Unit, sheet: Any?, onMic: () -> Unit) {
    val c = colors
    val calm = rememberCalm(m.mode, m.mark == null, sheet, m.busy)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 88.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        val mark = m.mark
        when {
            m.mode == Mode.Memuat -> Unit
            m.mode == Mode.Merekam -> {
                Btn(if (m.busy) "Menyiapkan…" else if (!m.screen) "Jeda" else if (m.elapsed > 0) "Selesai" else "Batal", Modifier.weight(1f), main = true, enabled = !m.busy, leading = { Glyph(Icons.pause, c.onDark) }, onClick = calm(m::pause))
                if (m.camera.canFlip && !m.screen) IconBtn(Icons.flip, "Ganti kamera", enabled = !m.busy, onClick = m::flip)
            }
            m.mode == Mode.Jeda && mark != null -> {
                Btn("Buang ${seconds(mark.b - mark.a)}", Modifier.weight(1f), danger = true, enabled = !m.busy, onClick = calm(m::cut))
            }
            m.mode == Mode.Jeda -> {
                Btn(
                    if (m.atEnd) "Lanjut" else "Rekam ulang dari ${clock(m.head)}", Modifier.weight(1f), main = true, enabled = !m.busy,
                    leading = { Dot(c.recDot) }, onClick = calm { if (allowed) m.record() else onAllow() },
                )
                if (allowed) IconBtn(Icons.mic, "Mikrofon", enabled = !m.busy, onClick = onMic)
            }
            else -> {
                Btn("Galeri", enabled = !m.busy, onClick = onImport)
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
            Label("Boleh buka aplikasi lain atau matikan layar. Video tetap disimpan.", Type.body, c.body)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label("Nama (boleh kosong)", Type.label, c.text)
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
            Label("Seluruh video, ${clock(m.total)}, masuk ke galeri.", Type.body, c.body)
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

/** Memilih mikrofon sambil melihat dan mendengar suaranya. */
@Composable
private fun MicSheet(m: EditorModel, onClose: () -> Unit) {
    val c = colors
    val mics = m.mics
    DisposableEffect(Unit) {
        m.player.pause()
        mics.listen()
        onDispose { mics.quiet() }
    }
    Sheet("Mikrofon", onClose) {
        Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            (listOf(null) + mics.list).forEach { mic ->
                val on = mic?.id == mics.chosen?.id
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(on, role = Role.RadioButton) { if (!on) mics.choose(mic) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(20.dp).border(2.dp, if (on) c.text else c.muted, CircleShape), contentAlignment = Alignment.Center) {
                        if (on) Dot(c.text, 10)
                    }
                    Label(mic?.name ?: "Otomatis", Type.button, c.text, Modifier.weight(1f))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).background(c.bg2)) {
            Box(Modifier.fillMaxWidth(sqrt(mics.level).coerceIn(0f, 1f)).height(12.dp).clip(CircleShape).background(c.text))
        }
        Label(
            when {
                mics.failed -> "Mic ini tidak bisa dipakai. Pilih yang lain."
                mics.trial == Trial.Merekam -> "Bicara sekarang…"
                mics.trial == Trial.Memutar -> "Ini suaramu."
                else -> "Coba bicara. Garisnya harus bergerak."
            },
            Type.body, if (mics.failed) c.danger else c.body, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Actions {
            Btn("Rekam 3 detik", Modifier.weight(1f), enabled = mics.trial == null, tight = true, onClick = mics::tryOut)
            Btn("Selesai", Modifier.weight(1f), main = true, onClick = onClose)
        }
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
