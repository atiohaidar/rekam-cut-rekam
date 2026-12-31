package io.github.atiohaidar.rekamcut

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.atiohaidar.rekamcut.data.Segment
import io.github.atiohaidar.rekamcut.media.Exporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private const val TAG = "RekamCut"

/**
 * Penyimpanan yang sedang berjalan. Hidupnya mengikuti proses aplikasi, bukan layarnya, jadi tetap
 * jalan saat aplikasi lain dibuka, layar mati, atau RekamCut digeser dari daftar aplikasi terakhir.
 */
object Saving {
    /** `text` null berarti dibatalkan sendiri, jadi tidak perlu pesan. */
    class Outcome(val text: String?, val video: Uri? = null)

    private class Request(val app: Context, val segments: List<Segment>, val name: String, val uriOf: (String) -> Uri)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var request: Request? = null
    private var job: Job? = null

    /** Kemajuan 0..1, null kalau tidak sedang menyimpan. */
    var progress by mutableStateOf<Float?>(null); private set
    val running get() = progress != null
    /** Hasil yang belum ditampilkan di layar. */
    val outcome = MutableStateFlow<Outcome?>(null)
    /** Layar aplikasi sedang terlihat, jadi pemberitahuan selesai tidak diperlukan. */
    var visible = false

    /** Dipanggil selagi aplikasi terbuka, karena Android hanya mengizinkan layanan dimulai dari sana. */
    fun begin(app: Context, segments: List<Segment>, name: String, uriOf: (String) -> Uri) {
        if (running) return
        progress = 0f
        outcome.value = null
        request = Request(app.applicationContext, segments, name, uriOf)
        try {
            ContextCompat.startForegroundService(app, Intent(app, SaveService::class.java))
        } catch (e: IllegalStateException) {
            // Layanan ditolak. Tetap simpan, hanya saja tidak dijamin aman di latar.
            Log.e(TAG, "Layanan simpan", e)
            run({}, {})
        }
    }

    fun cancel() = stop(Outcome(null))

    /** Android membatasi layanan latar beberapa jam sehari. */
    fun timeUp() = stop(Outcome("Android menghentikan penyimpanan karena terlalu lama. Rekamanmu aman, coba lagi dengan aplikasi terbuka."))

    private fun stop(why: Outcome) {
        if (!running) return
        stopped = why
        // Kalau layanannya belum sempat mulai, `run` yang membereskan.
        job?.cancel()
    }

    private var stopped: Outcome? = null

    /** `onEnd` selalu dipanggil sekali, juga kalau tidak ada yang perlu dikerjakan. */
    fun run(onStep: (Float) -> Unit, onEnd: (Outcome?) -> Unit) {
        val r = request
        request = null
        if (r == null) return onEnd(null)
        job = scope.launch {
            var result = Outcome(null)
            try {
                stopped?.let { throw CancellationException() }
                val done = Exporter(r.app, r.uriOf).export(r.segments, r.name) {
                    progress = it
                    onStep(it)
                }
                Log.i(TAG, "Tersimpan: ${done.method}")
                result = Outcome("Tersimpan di galeri.", done.uri)
            } catch (_: CancellationException) {
                result = stopped ?: Outcome(null)
            } catch (e: Throwable) {
                Log.e(TAG, "Simpan", e)
                result = Outcome("Video gagal disimpan. Rekamanmu tetap aman, coba lagi." + if (Exporter.full(e)) " Penyimpanan penuh." else "")
            } finally {
                stopped = null
                job = null
                outcome.value = result
                progress = null
                onEnd(result)
            }
        }
    }
}

/** Menjaga proses tetap hidup dan tidak tertidur selama menyimpan, dan menampilkan kemajuannya. */
class SaveService : Service() {
    private lateinit var awake: PowerManager.WakeLock
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private var shown = -1
    private var working = false

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(PROGRESS, "Sedang menyimpan", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(DONE, "Selesai menyimpan", NotificationManager.IMPORTANCE_DEFAULT))
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RekamCut:simpan")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            Saving.cancel()
            if (!working) stopSelf()
            return START_NOT_STICKY
        }
        if (working) return START_NOT_STICKY
        working = true
        manager.cancel(DONE_ID)
        val type = when {
            Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        try {
            ServiceCompat.startForeground(this, PROGRESS_ID, progress(0), type)
        } catch (e: RuntimeException) {
            Log.e(TAG, "Layanan simpan tidak bisa di depan", e)
        }
        @SuppressLint("WakelockTimeout") // Dilepas di onDestroy, dan batas waktunya sudah dijaga Android.
        awake.acquire()
        Saving.run(::step, ::end)
        return START_NOT_STICKY
    }

    /** Bisa datang dari utas mana pun. */
    private fun step(at: Float) {
        val percent = (at * 100).toInt()
        if (percent == shown) return
        shown = percent
        manager.notify(PROGRESS_ID, progress(percent))
    }

    private fun end(result: Saving.Outcome?) {
        working = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        manager.cancel(PROGRESS_ID)
        if (result?.text != null && !Saving.visible) manager.notify(DONE_ID, done(result.text))
        stopSelf()
    }

    override fun onDestroy() {
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) = Saving.timeUp()

    private fun open() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun progress(percent: Int): Notification = NotificationCompat.Builder(this, PROGRESS)
        .setSmallIcon(R.drawable.ic_launcher_mono).setContentTitle("Menyimpan video").setContentText("$percent%")
        .setProgress(100, percent, false).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open())
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .addAction(0, "Batal", PendingIntent.getService(this, 1, Intent(this, SaveService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE))
        .build()

    private fun done(text: String) = NotificationCompat.Builder(this, DONE)
        .setSmallIcon(R.drawable.ic_launcher_mono).setContentTitle(text).setContentIntent(open()).setAutoCancel(true)
        .setStyle(NotificationCompat.BigTextStyle()).build()

    companion object {
        private const val PROGRESS = "menyimpan"
        private const val DONE = "selesai"
        private const val CANCEL = "batal"
        private const val PROGRESS_ID = 1
        const val DONE_ID = 2
    }
}
