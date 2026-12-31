package io.github.atiohaidar.rekamcut.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioRecord
import android.media.MediaFormat
import android.util.Log
import android.util.Range
import android.view.OrientationEventListener
import android.view.Surface
import androidx.annotation.OptIn
import androidx.annotation.RequiresPermission
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.ExperimentalMimeTypeApi
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.LifecycleOwner
import io.github.atiohaidar.rekamcut.data.AUDIO_BITRATE
import io.github.atiohaidar.rekamcut.data.videoBitrate
import io.github.atiohaidar.rekamcut.media.TakeMuxer
import io.github.atiohaidar.rekamcut.screen.ScreenTake
import java.io.File
import kotlin.math.abs

enum class Size(val label: String, val quality: Quality, val width: Int, val height: Int) {
    SD("480p", Quality.SD, 720, 480),
    HD("720p", Quality.HD, 1280, 720),
    FHD("1080p", Quality.FHD, 1920, 1080),
    UHD("4K", Quality.UHD, 3840, 2160),
}

/** Satu pilihan lensa: kamera tertentu pada perbesaran tertentu. */
class Lens(val info: CameraInfo, val ratio: Float, val shown: Float) {
    val label = (if (shown % 1f < 0.05f || shown >= 10f) "%.0f".format(shown) else "%.1f".format(shown).replace('.', ',')) + "×"
}

class NoCamera : Exception()

/** Kamera depan-belakang, lensa, fokus, senter, dan perekamnya. Semua dipanggil dari utas utama. */
class CameraController(private val context: Context, private val mic: () -> AudioDeviceInfo?) {
    private val prefs = context.getSharedPreferences("kamera", Context.MODE_PRIVATE)
    private var provider: ProcessCameraProvider? = null
    private var owner: LifecycleOwner? = null
    private var camera: Camera? = null
    private var capture: VideoCapture<Recorder>? = null
    private var infos: List<CameraInfo> = emptyList()

    /** Perekam suara yang terakhir dibuka, untuk memastikan mic pilihan benar-benar terpakai. */
    var hearing: AudioRecord? = null; private set

    var request by mutableStateOf<SurfaceRequest?>(null); private set
    var bound by mutableStateOf(false); private set
    var front by mutableStateOf(prefs.getBoolean("depan", true)); private set
    var canFlip by mutableStateOf(false); private set
    var lenses by mutableStateOf<List<Lens>>(emptyList()); private set
    var zoom by mutableFloatStateOf(1f)
    private var intrinsic by mutableFloatStateOf(1f)
    /** Perbesaran seperti yang dilihat pengguna, dihitung dari lensa utama. */
    val shownZoom get() = zoom * intrinsic
    var torch by mutableStateOf(false); private set
    var hasTorch by mutableStateOf(false); private set
    var exposure by mutableIntStateOf(0); private set
    var exposureRange by mutableStateOf(0..0); private set
    var sizes by mutableStateOf<List<Size>>(emptyList()); private set
    var size by mutableStateOf(Size.FHD); private set
    var can60 by mutableStateOf(false); private set
    var fps by mutableIntStateOf(30); private set

    val bytesPerSecond get() = (videoBitrate(size.width, size.height, fps) + AUDIO_BITRATE).toLong() / 8

    /** Arah video mengikuti ponsel walau layarnya terkunci tegak. */
    private val tilt = object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return
            val now = capture?.targetRotation ?: return
            val held = when (now) {
                Surface.ROTATION_90 -> 270
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 90
                else -> 0
            }
            val off = abs(degrees - held).let { minOf(it, 360 - it) }
            // Baru berganti kalau jelas-jelas miring, supaya tidak bolak-balik di sudut tanggung.
            if (off < 60) return
            capture?.targetRotation = when (degrees) {
                in 45 until 135 -> Surface.ROTATION_270
                in 135 until 225 -> Surface.ROTATION_180
                in 225 until 315 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
        }
    }

    fun attach(owner: LifecycleOwner) {
        if (this.owner !== owner) unbind()
        this.owner = owner
    }

    suspend fun bind() {
        val p = provider ?: ProcessCameraProvider.awaitInstance(context).also { provider = it }
        infos = p.availableCameraInfos.filter { it.lensFacing == CameraSelector.LENS_FACING_BACK || it.lensFacing == CameraSelector.LENS_FACING_FRONT }
            .ifEmpty { p.availableCameraInfos } // Kamera USB pada tablet dan emulator.
        if (infos.isEmpty()) throw NoCamera()
        val hasFront = infos.any { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
        val hasBack = infos.any { it.lensFacing != CameraSelector.LENS_FACING_FRONT }
        canFlip = hasFront && hasBack
        if (!canFlip) front = hasFront
        bind(main(), 1f)
    }

    private fun facing() = infos.filter { (it.lensFacing == CameraSelector.LENS_FACING_FRONT) == front }

    /** Kamera utama = yang tidak lebar dan tidak tele. */
    private fun main() = facing().minBy { abs(it.intrinsicZoomRatio - 1f) }

    @OptIn(ExperimentalMimeTypeApi::class)
    private fun sizesOf(info: CameraInfo): List<Size> {
        val caps = Recorder.getVideoCapabilities(info, MediaFormat.MIMETYPE_VIDEO_AVC) ?: Recorder.getVideoCapabilities(info)
        val found = caps.getSupportedQualities(DynamicRange.SDR)
        return Size.entries.filter { it.quality in found }
    }

    private fun bind(info: CameraInfo, ratio: Float) {
        val p = provider ?: return
        val life = owner ?: return
        sizes = sizesOf(info)
        val wanted = prefs.getString("ukuran", null)?.let { n -> sizes.find { it.name == n } }
        size = wanted ?: sizes.find { it == Size.FHD } ?: sizes.lastOrNull() ?: Size.HD
        val rotation = capture?.targetRotation ?: Surface.ROTATION_0

        var failure: Exception? = null
        // Beberapa ponsel menolak kombinasi yang katanya didukung. Turunkan sampai ada yang jalan.
        val tries = (listOf(size) + sizes.filter { it < size }.reversed()).distinct()
        for (s in tries) {
            for (rate in listOf(prefs.getInt("fps", 30), 30).distinct()) {
                try {
                    p.unbindAll()
                    connect(p, life, info, s, rate, rotation)
                    size = s
                    failure = null
                    break
                } catch (e: IllegalArgumentException) {
                    failure = e
                } catch (e: IllegalStateException) {
                    failure = e
                }
                Log.w("RekamCut", "Kamera menolak ${s.label} $rate", failure)
            }
            if (failure == null) break
        }
        failure?.let {
            unbind()
            throw it
        }
        bound = true
        tilt.enable()
        zoomTo(ratio)
    }

    @SuppressLint("RestrictedApi") // setMuxerFactory, lihat TakeMuxer.
    @OptIn(ExperimentalMimeTypeApi::class)
    private fun connect(p: ProcessCameraProvider, life: LifecycleOwner, info: CameraInfo, s: Size, rate: Int, rotation: Int) {
        val wide = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()
        val preview = Preview.Builder().setResolutionSelector(wide).build()
        preview.setSurfaceProvider { request = it }

        fun build(f: Int): VideoCapture<Recorder> {
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(s.quality, FallbackStrategy.lowerQualityOrHigherThan(s.quality)))
                .setAspectRatio(AspectRatio.RATIO_16_9)
                .setVideoMimeType(MediaFormat.MIMETYPE_VIDEO_AVC)
                .setAudioMimeType(MediaFormat.MIMETYPE_AUDIO_AAC)
                .setTargetVideoEncodingBitRate(videoBitrate(s.width, s.height, f))
                .setMuxerFactory { TakeMuxer() }
                .build()
            recorder.useMic(mic) { hearing = it }
            return VideoCapture.Builder(recorder).setTargetRotation(rotation).build()
        }

        var video = build(30)
        val fast = info.getSupportedFrameRateRanges(SessionConfig(preview, video)).filter { it.upper == 60 }.maxByOrNull { it.lower }
        can60 = fast != null
        val config = if (rate == 60 && fast != null) {
            video = build(60)
            SessionConfig.Builder(preview, video).setFrameRateRange(Range(fast.lower, 60)).build()
        } else {
            SessionConfig(preview, video)
        }
        val c = p.bindToLifecycle(life, info.cameraSelector, config)
        fps = if (rate == 60 && fast != null) 60 else 30
        camera = c
        capture = video
        intrinsic = info.intrinsicZoomRatio.takeIf { it > 0 } ?: 1f
        hasTorch = c.cameraInfo.hasFlashUnit()
        torch = false
        val e = c.cameraInfo.exposureState
        exposureRange = if (e.isExposureCompensationSupported) e.exposureCompensationRange.lower..e.exposureCompensationRange.upper else 0..0
        exposure = 0
        lenses = lensesOf(info, c)
    }

    /** Lensa dari kamera terpisah, ditambah perbesaran yang dipindah sendiri oleh kamera gabungan. */
    private fun lensesOf(now: CameraInfo, c: Camera): List<Lens> {
        val out = mutableListOf<Lens>()
        val main = main()
        if (now == main) {
            val z = c.cameraInfo.zoomState.value
            val low = z?.minZoomRatio ?: 1f
            val high = z?.maxZoomRatio ?: 1f
            if (low < 0.95f) out += Lens(main, low, low)
            out += Lens(main, 1f, 1f)
            if (high >= 2f) out += Lens(main, 2f, 2f)
        } else {
            out += Lens(main, 1f, 1f)
        }
        for (i in facing()) {
            val r = i.intrinsicZoomRatio
            if (i != main && abs(r - 1f) > 0.05f && out.none { abs(it.shown - r) < 0.15f }) out += Lens(i, 1f, r)
        }
        return out.sortedBy { it.shown }.let { if (it.size > 1) it else emptyList() }
    }

    fun use(lens: Lens) {
        if (camera?.cameraInfo?.cameraSelector == lens.info.cameraSelector) zoomTo(lens.ratio) else bind(lens.info, lens.ratio)
    }

    /** Pindah lensa saat merekam hanya boleh kalau kameranya sama, supaya rekaman tidak terputus. */
    fun sameCamera(lens: Lens) = camera?.cameraInfo?.cameraSelector == lens.info.cameraSelector

    private fun zoomTo(ratio: Float) {
        val c = camera ?: return
        val z = c.cameraInfo.zoomState.value
        val r = if (z == null) ratio else ratio.coerceIn(z.minZoomRatio, z.maxZoomRatio)
        c.cameraControl.setZoomRatio(r)
        zoom = r
    }

    fun flip() {
        if (!canFlip) return
        front = !front
        prefs.edit { putBoolean("depan", front) }
        bind(main(), 1f)
    }

    fun choose(size: Size, fps: Int) {
        prefs.edit { putString("ukuran", size.name).putInt("fps", fps) }
        val c = camera ?: return
        val info = facing().find { it.cameraSelector == c.cameraInfo.cameraSelector } ?: main()
        bind(info, zoom)
    }

    fun toggleTorch() {
        val c = camera ?: return
        torch = c.cameraInfo.torchState.value != TorchState.ON
        c.cameraControl.enableTorch(torch)
    }

    fun expose(index: Int) {
        exposure = index.coerceIn(exposureRange)
        camera?.cameraControl?.setExposureCompensationIndex(exposure)
    }

    /** Merekam ke `file`. Jurnalnya ditulis di sampingnya oleh [TakeMuxer]. */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun record(file: File, onEvent: (VideoRecordEvent) -> Unit): Recording {
        val c = capture ?: throw NoCamera()
        return c.output.prepareRecording(context, FileOutputOptions.Builder(file).build())
            .withAudioEnabled()
            .start(ContextCompat.getMainExecutor(context), onEvent)
    }

    fun unbind() {
        // Selama presentasi, kameranya dipakai gelembung muka dan yang di sini sudah dilepas.
        if (!ScreenTake.active) provider?.unbindAll()
        tilt.disable()
        camera = null
        request = null
        bound = false
        torch = false
    }
}
