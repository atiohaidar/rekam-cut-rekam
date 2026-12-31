package io.github.atiohaidar.rekamcut.camera

import android.annotation.SuppressLint
import android.content.Context
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.camera.video.Recorder
import androidx.camera.video.internal.audio.AudioStreamFactory
import androidx.camera.video.internal.audio.AudioStreamImpl
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

private const val TAG = "RekamCut"

class Mic(val id: String, val name: String, val device: AudioDeviceInfo) {
    val external get() = device.type != AudioDeviceInfo.TYPE_BUILTIN_MIC
    /** Mic Bluetooth memakai jalur telepon, jadi harus dibuka dulu. */
    @get:SuppressLint("InlinedApi") // Cuma angka. Ponsel lama tidak pernah menyebutnya.
    val wireless get() = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
}

enum class Trial { Merekam, Memutar }

/** Daftar mikrofon, pilihannya, dan pemeriksaan suaranya. Dipanggil dari utas utama. */
class Mics(private val context: Context, private val scope: CoroutineScope) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = context.getSharedPreferences("mic", Context.MODE_PRIVATE)
    private var wanted by mutableStateOf(prefs.getString("pilihan", null))
    private var job: Job? = null

    var list by mutableStateOf<List<Mic>>(emptyList()); private set
    /** null = otomatis, diserahkan ke ponsel. Pilihan yang dicabut diingat, dan kembali saat dipasang lagi. */
    val chosen get() = list.find { it.id == wanted }
    /** Keras suara 0..1 selama diperiksa. */
    var level by mutableFloatStateOf(0f); private set
    var trial by mutableStateOf<Trial?>(null); private set
    var failed by mutableStateOf(false); private set
    var onPlugged: (Mic) -> Unit = {}
    var onUnplugged: (Mic) -> Unit = {}

    private val watcher = object : AudioDeviceCallback() {
        private var ready = false // Panggilan pertama hanya menyebut yang sudah terpasang.

        override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) {
            val before = list.map { it.id }
            refresh()
            if (ready) list.firstOrNull { it.external && it.id !in before }?.let(onPlugged)
            ready = true
        }

        override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) {
            val lost = chosen
            refresh()
            if (lost != null && chosen == null) onUnplugged(lost)
        }
    }

    init {
        refresh()
        audio.registerAudioDeviceCallback(watcher, Handler(Looper.getMainLooper()))
    }

    fun close() {
        audio.unregisterAudioDeviceCallback(watcher)
        rest()
    }

    private fun refresh() {
        val found = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull { d -> name(d)?.let { it to d } }
        val seen = mutableMapOf<String, Int>()
        list = found.map { (name, d) ->
            val n = seen.merge(name, 1, Int::plus)!!
            Mic("${d.type}|${d.productName}|$n", if (n > 1) "$name $n" else name, d)
        }
    }

    private fun name(d: AudioDeviceInfo): String? {
        val brand = d.productName?.toString()?.trim().orEmpty().takeIf { it.isNotEmpty() && it != Build.MODEL }
        return when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Mic ponsel"
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> "Mic kabel"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
                brand?.removePrefix("USB-Audio - ")?.let { "USB: $it" } ?: "Mic USB"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> brand?.let { "Bluetooth: $it" } ?: "Mic Bluetooth"
            else -> null // Jalur telepon dan radio, bukan mikrofon.
        }
    }

    fun choose(mic: Mic?) {
        wanted = mic?.id
        prefs.edit { putString("pilihan", wanted) }
        listen()
    }

    // ---- Jalur Bluetooth ----

    /** Menyiapkan mic pilihan sebelum merekam. false kalau tidak tersambung. */
    @Suppress("DEPRECATION")
    suspend fun open(): Boolean {
        val mic = chosen
        if (mic == null || !mic.wireless) {
            rest()
            return true
        }
        fun connected() = if (Build.VERSION.SDK_INT >= 31) {
            audio.communicationDevice?.type == mic.device.type
        } else {
            ContextCompat.registerReceiver(
                context, null, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED), ContextCompat.RECEIVER_EXPORTED,
            )?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED
        }
        if (connected()) return true
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val out = audio.availableCommunicationDevices.filter { it.type == mic.device.type }
                val same = out.find { it.productName == mic.device.productName } ?: out.firstOrNull() ?: return false
                if (!audio.setCommunicationDevice(same)) return false
            } else {
                audio.startBluetoothSco()
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Mic Bluetooth", e)
            return false
        }
        repeat(40) {
            if (connected()) return true
            delay(100)
        }
        return false
    }

    /** Melepas jalur Bluetooth, supaya putar ulang kembali bersuara penuh. */
    @Suppress("DEPRECATION")
    fun rest() {
        try {
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else audio.stopBluetoothSco()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Mic Bluetooth", e)
        }
    }

    // ---- Memeriksa suara ----

    /** Menunjukkan keras suara mic pilihan sampai [quiet] dipanggil. */
    fun listen() = check(null)

    /** Merekam tiga detik lalu memutarnya, tanpa menyimpan apa pun. */
    fun tryOut() = check(3)

    fun quiet() {
        job?.cancel()
        job = null
        level = 0f
        trial = null
        rest()
    }

    private fun check(seconds: Int?) {
        val before = job
        before?.cancel()
        level = 0f
        failed = false
        trial = if (seconds != null) Trial.Merekam else null
        job = scope.launch {
            before?.join()
            val ok = open()
            val sound = runCatching { withContext(Dispatchers.IO) { capture(seconds) } }.getOrElse {
                if (!isActive) return@launch
                Log.e(TAG, "Cek mic", it)
                null
            }
            level = 0f
            if (sound == null || !ok) failed = true
            if (seconds == null) return@launch
            if (sound != null) {
                trial = Trial.Memutar
                rest()
                runCatching { withContext(Dispatchers.IO) { play(sound) } }.onFailure { if (isActive) Log.e(TAG, "Putar cek mic", it) }
            }
            if (isActive) {
                trial = null
                if (sound != null) listen()
            }
        }
    }

    @SuppressLint("MissingPermission") // Lembar mikrofon hanya terbuka sesudah izin diberikan.
    private suspend fun capture(seconds: Int?): ShortArray? {
        val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (least <= 0) return null
        // Sumber yang sama dengan perekam video, supaya yang terdengar di sini sama dengan hasilnya.
        val record = AudioRecord(
            MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(least, RATE / 5),
        )
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) return null
            chosen?.let { record.preferredDevice = it.device }
            record.startRecording()
            val all = ShortArray((seconds ?: 0) * RATE)
            val part = ShortArray(RATE / 20)
            var got = 0
            var shown = 0f
            while (currentCoroutineContext().isActive && (seconds == null || got < all.size)) {
                val n = record.read(part, 0, part.size)
                if (n < 0) return null
                if (n == 0) {
                    delay(10)
                    continue
                }
                var peak = 0
                for (i in 0 until n) peak = max(peak, abs(part[i].toInt()))
                shown = max(peak / 32768f, shown * .8f)
                level = shown
                if (seconds != null) {
                    val take = minOf(n, all.size - got)
                    part.copyInto(all, got, 0, take)
                    got += take
                }
            }
            return all
        } finally {
            record.release()
        }
    }

    private suspend fun play(sound: ShortArray) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(sound.size * 2).build()
        try {
            track.write(sound, 0, sound.size)
            track.play()
            delay(sound.size * 1000L / RATE + 200)
        } finally {
            track.release()
        }
    }

    private companion object {
        const val RATE = 48_000
    }
}

/**
 * CameraX 1.7.0 belum punya pilihan mikrofon. Perekam suaranya dibuat lewat pabrik internal,
 * jadi pabrik itu diganti dengan yang menunjuk mic pilihan. Versi CameraX dikunci dan diperiksa tes emulator.
 * Kalau celahnya hilang, perekaman tetap jalan dengan mic bawaan.
 */
@SuppressLint("RestrictedApi", "MissingPermission") // Izinnya sudah diperiksa sebelum merekam.
fun Recorder.useMic(device: () -> AudioDeviceInfo?, onOpen: (AudioRecord) -> Unit) {
    try {
        val inner = AudioStreamImpl::class.java.getDeclaredField("mAudioRecord").apply { isAccessible = true }
        Recorder::class.java.getDeclaredField("mAudioStreamFactory").apply { isAccessible = true }.set(
            this,
            AudioStreamFactory { settings, context ->
                AudioStreamImpl(settings, context).also { stream ->
                    val record = inner.get(stream) as? AudioRecord ?: return@also
                    device()?.let { if (!record.setPreferredDevice(it)) Log.w(TAG, "Mic pilihan ditolak") }
                    onOpen(record)
                }
            },
        )
    } catch (e: ReflectiveOperationException) {
        Log.e(TAG, "Pilihan mic tidak tersedia", e)
    }
}
