package io.github.atiohaidar.rekamcut.screen

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.core.content.edit
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.LifecycleOwner
import io.github.atiohaidar.rekamcut.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val DARK = 0xFF1C1D1B.toInt()
private const val LIGHT = 0xFFF4F4F0.toInt()
private const val RED = 0xFFD63E28.toInt()

/** Muka, penunjuk, dan pengaturnya yang melayang di atas aplikasi lain. Ikut terekam karena memang tampil di layar. */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n") // Ketukan tetap lewat performClick. Teksnya hanya bahasa Indonesia.
class Overlay(
    service: Context, private val owner: LifecycleOwner, private val scope: CoroutineScope,
    private val onStart: () -> Unit, private val onFinish: () -> Unit,
) {
    private val display = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val context = service.createDisplayContext(display).let {
        if (Build.VERSION.SDK_INT >= 30) it.createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null) else it
    }
    private val windows = context.getSystemService(WindowManager::class.java)
    private val prefs = service.getSharedPreferences("presentasi", Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).roundToInt()

    // Letak disimpan sebagai 0..1 dari ruang yang ada, jadi tetap di tepi saat ponsel diputar.
    private var x = prefs.getFloat("x", 1f)
    private var y = prefs.getFloat("y", 1f)
    private var size = prefs.getInt("ukuran", 1)
    private var round = prefs.getBoolean("bulat", true)
    private var withFace = prefs.getBoolean("muka", true)
    private var withPointer = prefs.getBoolean("penunjuk", true)
    private var px = .1f
    private var py = .6f
    private var started = false
    private var binding: Job? = null
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null

    private val camera = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }
    private val face = FrameLayout(context).apply {
        contentDescription = "Mukamu. Geser untuk memindahkan, ketuk untuk mengatur"
        setBackgroundColor(DARK)
        addView(camera, FrameLayout.LayoutParams(-1, -1))
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                if (round) outline.setOval(0, 0, view.width, view.height) else outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
        }
    }
    private val pointer = Pointer(context).apply { contentDescription = "Penunjuk. Geser untuk menunjuk" }
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = GradientDrawable().apply { setColor(DARK); cornerRadius = dp(16).toFloat() }
    }
    private val faceAt = params(0, 0)
    private val pointerAt = params(dp(56), dp(104))
    private val panelAt = params(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        y = dp(56)
    }

    private fun params(w: Int, h: Int) = LayoutParams(
        w, h, LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS or LayoutParams.FLAG_KEEP_SCREEN_ON,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "RekamCut"
        if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    private fun screen(): Point = if (Build.VERSION.SDK_INT >= 30) windows.maximumWindowMetrics.bounds.let { Point(it.width(), it.height()) }
    else Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }

    fun show() {
        arrange()
        // Sorotan fokus bawaan Android tampak seperti kotak abu-abu di rekaman.
        for (v in listOf(face, pointer)) v.defaultFocusHighlightEnabled = false
        windows.addView(face, faceAt)
        windows.addView(pointer, pointerAt)
        windows.addView(panel, panelAt)
        drag(face, { faceAt }, { panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }) { fx, fy ->
            x = fx
            y = fy
        }
        drag(pointer, { pointerAt }, {}) { fx, fy ->
            px = fx
            py = fy
        }
        fill()
        apply()
    }

    /** Dipanggil lagi saat ponsel diputar. */
    fun arrange() {
        val s = screen()
        val side = (minOf(s.x, s.y) * floatArrayOf(.24f, .32f, .42f)[size.coerceIn(0, 2)]).roundToInt()
        faceAt.width = side
        faceAt.height = if (round) side else side * 4 / 3
        place(faceAt, s, x, y)
        place(pointerAt, s, px, py)
    }

    private fun place(p: LayoutParams, s: Point, fx: Float, fy: Float) {
        val gap = dp(10)
        p.x = gap + ((s.x - p.width - 2 * gap) * fx).roundToInt()
        p.y = gap + ((s.y - p.height - 2 * gap) * fy).roundToInt()
    }

    fun apply() {
        arrange()
        face.visibility = if (withFace) View.VISIBLE else View.GONE
        pointer.visibility = if (withPointer) View.VISIBLE else View.GONE
        face.invalidateOutline()
        if (face.isAttachedToWindow) windows.updateViewLayout(face, faceAt)
        if (pointer.isAttachedToWindow) windows.updateViewLayout(pointer, pointerAt)
        if (withFace) openCamera() else closeCamera()
        prefs.edit {
            putFloat("x", x).putFloat("y", y).putInt("ukuran", size).putBoolean("bulat", round).putBoolean("muka", withFace).putBoolean("penunjuk", withPointer)
        }
    }

    /**
     * Android 14 baru menyalin layar sesudah ada jendela yang berubah. Kalau slide-nya diam, itu tidak pernah terjadi.
     * Jendela pengatur yang sedang tersembunyi digeser satu piksel, jadi tidak ada yang terlihat bergerak.
     */
    fun nudge() {
        panelAt.y = if (panelAt.y == dp(56)) dp(56) + 1 else dp(56)
        if (panel.isAttachedToWindow) windows.updateViewLayout(panel, panelAt)
    }

    private fun openCamera() {
        if (preview != null || binding?.isActive == true) return
        binding = scope.launch {
            try {
                val p = ProcessCameraProvider.awaitInstance(context)
                val which = listOf(CameraSelector.DEFAULT_FRONT_CAMERA, CameraSelector.DEFAULT_BACK_CAMERA).firstOrNull(p::hasCamera)
                    ?: p.availableCameraInfos.first().cameraSelector
                val use = Preview.Builder().build()
                use.surfaceProvider = camera.surfaceProvider
                p.bindToLifecycle(owner, which, use)
                provider = p
                preview = use
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("RekamCut", "Kamera presentasi", e)
                withFace = false
                fill()
                apply()
                panel.visibility = View.VISIBLE
            }
        }
    }

    private fun closeCamera() {
        binding?.cancel()
        preview?.let { provider?.unbind(it) }
        preview = null
    }

    fun close() {
        closeCamera()
        listOf(face, pointer, panel).filter { it.isAttachedToWindow }.forEach(windows::removeViewImmediate)
    }

    /** Menggeser jendela dengan jari. Sentuhan tanpa geseran dihitung ketukan. */
    private fun drag(view: View, at: () -> LayoutParams, onTap: () -> Unit, onMove: (Float, Float) -> Unit) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var fromX = 0f
        var fromY = 0f
        var baseX = 0
        var baseY = 0
        var moved = false
        view.setOnClickListener { onTap() }
        view.setOnTouchListener { v, e ->
            val p = at()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fromX = e.rawX; fromY = e.rawY; baseX = p.x; baseY = p.y; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - fromX
                    val dy = e.rawY - fromY
                    if (!moved && hypot(dx, dy) < slop) return@setOnTouchListener true
                    moved = true
                    val s = screen()
                    val gap = dp(10)
                    fun part(v: Float, room: Int) = if (room <= 0) 0f else (v / room).coerceIn(0f, 1f)
                    val fx = part(baseX + dx - gap, s.x - p.width - 2 * gap)
                    val fy = part(baseY + dy - gap, s.y - p.height - 2 * gap)
                    onMove(fx, fy)
                    place(p, s, fx, fy)
                    windows.updateViewLayout(v, p)
                }
                MotionEvent.ACTION_UP -> if (moved) apply() else v.performClick()
            }
            true
        }
    }

    // ---- Pengatur ----

    private fun fill() {
        panel.removeAllViews()
        row(
            word(if (started) "Selesai" else "Mulai", main = true, click = if (started) onFinish else ::begin),
            word(if (started) "Tutup" else "Batal") { if (started) panel.visibility = View.GONE else onFinish() },
        )
        row(*listOf(
            Triple(0f, 0f, "Muka kiri atas"), Triple(0f, .5f, "Muka di pinggir kiri"), Triple(0f, 1f, "Muka kiri bawah"),
            Triple(1f, 0f, "Muka kanan atas"), Triple(1f, .5f, "Muka di pinggir kanan"), Triple(1f, 1f, "Muka kanan bawah"),
        ).map { (fx, fy, name) ->
            Spot(context, fx, fy).apply {
                contentDescription = name
                defaultFocusHighlightEnabled = false
                setOnClickListener { move(fx, fy) }
            }
        }.toTypedArray())
        row(
            word(listOf("Kecil", "Sedang", "Besar")[size.coerceIn(0, 2)]) { change { size = (size + 1) % 3 } },
            word(if (round) "Bulat" else "Kotak") { change { round = !round } },
            word("Muka", on = withFace) { change { withFace = !withFace } },
            word("Penunjuk", on = withPointer) { change { withPointer = !withPointer } },
        )
    }

    /** Di luar `apply` milik View, karena di sana x dan y berarti letak tombolnya sendiri. */
    private fun move(fx: Float, fy: Float) = change {
        x = fx
        y = fy
        withFace = true
    }

    private fun change(work: () -> Unit) {
        work()
        fill()
        apply()
    }

    private fun begin() {
        started = true
        panel.visibility = View.GONE
        fill()
        // Pengatur harus sudah hilang dari layar sebelum gambar pertama.
        panel.postDelayed(onStart, 350)
    }

    private fun row(vararg views: View) = panel.addView(LinearLayout(context).apply {
        views.forEach { addView(it, LinearLayout.LayoutParams(if (it is Spot) dp(48) else -2, dp(48)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
    }, LinearLayout.LayoutParams(-2, -2))

    private fun word(text: String, main: Boolean = false, on: Boolean = false, click: () -> Unit) = TextView(context).apply {
        this.text = text
        defaultFocusHighlightEnabled = false
        textSize = if (main) 16f else 14f
        typeface = ResourcesCompat.getFont(context, R.font.nunito_bold)
        gravity = Gravity.CENTER
        setPadding(dp(if (main) 28 else 12), 0, dp(if (main) 28 else 12), 0)
        setTextColor(if (main || on) DARK else LIGHT)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            if (main || on) setColor(LIGHT) else setStroke(dp(1), 0xFF55564F.toInt())
        }
        setOnClickListener { click() }
    }

    /** Titik merah dengan pegangan di bawahnya, supaya jari tidak menutupi yang ditunjuk. */
    private class Pointer(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(c: Canvas) {
            val u = width / 56f
            for ((r, color) in listOf(18f to 0x47D63E28, 10f to LIGHT, 8f to RED)) {
                paint.color = color
                c.drawCircle(28 * u, 20 * u, r * u, paint)
            }
            paint.color = 0x551C1D1B
            c.drawCircle(28 * u, 78 * u, 22 * u, paint)
            paint.color = 0x99F4F4F0.toInt()
            for (i in -1..1) c.drawCircle((28 + i * 9) * u, 78 * u, 2.2f * u, paint)
        }
    }

    /** Gambar kecil layar dengan muka di salah satu tepinya. */
    private class Spot(context: Context, private val fx: Float, private val fy: Float) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LIGHT }

        override fun onDraw(c: Canvas) {
            val u = width / 48f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * u
            c.drawRoundRect(9 * u, 14 * u, 39 * u, 34 * u, 3 * u, 3 * u, paint)
            paint.style = Paint.Style.FILL
            c.drawCircle((15 + 18 * fx) * u, (19 + 10 * fy) * u, 3.4f * u, paint)
        }
    }
}
