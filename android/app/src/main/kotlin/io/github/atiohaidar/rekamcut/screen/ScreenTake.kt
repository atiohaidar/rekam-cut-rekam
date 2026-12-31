package io.github.atiohaidar.rekamcut.screen

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import io.github.atiohaidar.rekamcut.MainActivity
import io.github.atiohaidar.rekamcut.R
import io.github.atiohaidar.rekamcut.media.Exporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "RekamCut"

/**
 * Rekaman layar yang sedang disiapkan atau berjalan. Hidupnya mengikuti proses, bukan layar RekamCut,
 * karena selama presentasi yang terbuka memang aplikasi lain.
 */
object ScreenTake {
    enum class Stage { Kosong, Siap, Merekam }

    class Request(val consent: Intent, val file: File, val wide: Boolean, val mic: AudioDeviceInfo?)
    /** `message` kosong kalau diakhiri sendiri. */
    class Ended(val message: String)

    var stage by mutableStateOf(Stage.Kosong); internal set
    val active get() = stage != Stage.Kosong
    var quiet by mutableStateOf(false); internal set
    /** Kabar bahwa rekaman sudah ditutup dan filenya boleh disusun. */
    val ended = MutableStateFlow<Ended?>(null)
    internal var request: Request? = null
    internal var recorder: ScreenRecorder? = null
    internal var service: ScreenService? = null
    val elapsed get() = recorder?.elapsed ?: 0L

    /** Dipanggil selagi aplikasi terlihat, sesudah pemakai mengizinkan layarnya direkam. */
    fun prepare(context: Context, r: Request) {
        ended.value = null
        quiet = false
        request = r
        stage = Stage.Siap
        try {
            ContextCompat.startForegroundService(context, Intent(context, ScreenService::class.java))
        } catch (e: RuntimeException) {
            request = null
            stage = Stage.Kosong
            throw e
        }
    }

    /** Menutup rekaman dan menunggu filenya selesai ditulis. */
    suspend fun finish() {
        if (!active) return
        service?.finish("") ?: run { request = null; stage = Stage.Kosong; ended.value = Ended("") }
        ended.first { it != null }
    }
}

/** Memegang izin layar, tampilan melayang, dan perekamnya. */
class ScreenService : Service(), LifecycleOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val scope = MainScope()
    private var projection: MediaProjection? = null
    private var overlay: Overlay? = null
    private var finishing = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == FINISH) {
            if (ScreenTake.service == null) stopSelf() else finish("", open = true)
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY
        val r = ScreenTake.request
        ScreenTake.request = null
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Merekam layar", NotificationManager.IMPORTANCE_LOW))
        val type = when {
            Build.VERSION.SDK_INT >= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            Build.VERSION.SDK_INT == 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            else -> 0
        }
        ScreenTake.service = this
        try {
            ServiceCompat.startForeground(this, ID, note(), type)
            if (r == null) {
                finish("")
                return START_NOT_STICKY
            }
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, r.consent)
                ?: throw IllegalStateException("Izin layar tidak berlaku")
            projection = p
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() = finish("Rekam layar dihentikan Android. Rekaman sampai sini aman.")
            }, Handler(Looper.getMainLooper()))
            lifecycle.currentState = Lifecycle.State.RESUMED
            overlay = Overlay(this, this, scope, onStart = { begin(p, r) }, onFinish = { finish("", open = true) }).also { it.show() }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Rekam layar", e)
            finish("Layar tidak bisa direkam. Coba lagi.")
        }
        return START_NOT_STICKY
    }

    private fun begin(p: MediaProjection, r: ScreenTake.Request) {
        if (finishing || ScreenTake.stage != ScreenTake.Stage.Siap) return
        ScreenTake.stage = ScreenTake.Stage.Merekam
        val metrics = resources.displayMetrics
        val short = if (minOf(metrics.widthPixels, metrics.heightPixels) >= 1000) 1080 else 720
        var heard = System.nanoTime()
        fun make(side: Int) = ScreenRecorder(r.file, p, r.wide, side, metrics.densityDpi, r.mic, { if (it > .003f) heard = System.nanoTime() }) { e ->
            Log.e(TAG, "Rekam layar", e)
            scope.launch { finish(if (Exporter.full(e)) "Penyimpanan penuh. Rekaman sampai sini aman." else "Rekaman layar berhenti sendiri. Yang sampai sini aman.") }
        }
        val rec = make(short)
        ScreenTake.recorder = rec
        scope.launch {
            try {
                withContext(Dispatchers.IO) { rec.start() }
            } catch (e: Throwable) {
                if (!isActive) return@launch
                Log.e(TAG, "Rekam layar", e)
                finish("Layar tidak bisa direkam. Coba lagi.")
                return@launch
            }
            val since = System.nanoTime()
            while (rec.elapsed == 0L) {
                if (System.nanoTime() - since > 10_000_000_000) {
                    finish("Android tidak mengirim gambar layar. Coba lagi.")
                    return@launch
                }
                overlay?.nudge()
                delay(200)
            }
            Log.i(TAG, "Gambar layar pertama sesudah ${(System.nanoTime() - since) / 1_000_000} ms")
            while (true) {
                delay(500)
                ScreenTake.quiet = System.nanoTime() - heard > 4_000_000_000
            }
        }
    }

    /** `open` membuka RekamCut lagi, supaya hasilnya langsung terlihat. */
    fun finish(message: String, open: Boolean = false) {
        if (finishing) return
        finishing = true
        overlay?.close()
        overlay = null
        lifecycle.currentState = if (lifecycle.currentState == Lifecycle.State.INITIALIZED) Lifecycle.State.CREATED else Lifecycle.State.DESTROYED
        val rec = ScreenTake.recorder
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { rec?.stop() }.onFailure { Log.e(TAG, "Menutup rekaman layar", it) } }
            projection?.stop()
            ScreenTake.recorder = null
            ScreenTake.service = null
            ScreenTake.quiet = false
            ScreenTake.stage = ScreenTake.Stage.Kosong
            ScreenTake.ended.value = ScreenTake.Ended(message)
            if (open) startActivity(Intent(this@ScreenService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ServiceCompat.stopForeground(this@ScreenService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.apply()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @SuppressLint("LaunchActivityFromNotification") // Tombolnya menutup rekaman dulu, lalu membuka aplikasi.
    private fun note(): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher_mono).setContentTitle("Presentasi").setContentText("Ketuk mukamu untuk mengatur atau selesai.")
        .setOngoing(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
        .addAction(0, "Selesai", PendingIntent.getService(this, 3, Intent(this, ScreenService::class.java).setAction(FINISH), PendingIntent.FLAG_IMMUTABLE))
        .build()

    private companion object {
        const val CHANNEL = "layar"
        const val FINISH = "selesai"
        const val ID = 3
    }
}
