package io.github.atiohaidar.rekamcut

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import io.github.atiohaidar.rekamcut.ui.MainScreen

class MainActivity : ComponentActivity() {
    val model: EditorModel by viewModels()
    private var allowed by mutableStateOf(false)
    private var saveName = ""
    private var asked = false

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh()
        // Sudah ditolak permanen, jadi dialog izin tidak akan muncul lagi.
        if (!allowed && NEEDED.none(::shouldShowRequestPermissionRationale)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }
    private val askGallery = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (STORAGE.all(::granted)) model.save(saveName) else model.notice = Notice("Izin penyimpanan dibutuhkan untuk menyimpan ke galeri.")
    }
    // Ditolak pun video tetap disimpan, hanya kemajuannya tidak tampil di luar aplikasi.
    private val askNotice = registerForActivityResult(ActivityResultContracts.RequestPermission()) { model.save(saveName) }
    private val pick = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(model::import) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        model.camera.attach(this)
        setContent {
            val awake = model.mode == Mode.Merekam || model.importing != null || model.player.playing
            LaunchedEffect(awake) {
                if (awake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            MainScreen(
                model, allowed, onAllow = { askCamera.launch(NEEDED) },
                onImport = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                onOpen = ::open, onShare = ::share, onSave = ::save,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStart() {
        super.onStart()
        Saving.visible = true
        getSystemService(NotificationManager::class.java).cancel(SaveService.DONE_ID)
    }

    override fun onStop() {
        Saving.visible = false
        model.left()
        super.onStop()
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        allowed = NEEDED.all(::granted)
        if (allowed) model.permitted()
    }

    private fun save(name: String) {
        saveName = name
        if (Build.VERSION.SDK_INT <= 28 && !STORAGE.all(::granted)) {
            askGallery.launch(STORAGE)
        } else if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS) && !asked) {
            asked = true
            askNotice.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            model.save(name)
        }
    }

    private fun open(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            model.notice = Notice("Tidak ada aplikasi untuk membuka video.")
        }
    }

    private fun share(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri("", uri)
        startActivity(Intent.createChooser(send, null))
    }

    /** Tombol volume jadi tombol rekam, seperti di aplikasi kamera bawaan. */
    private fun shutter(code: Int) = (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP) &&
        allowed && (model.mode == Mode.Siap || model.mode == Mode.Merekam)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!shutter(keyCode)) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0 && !model.busy) {
            if (model.mode == Mode.Siap) model.record() else model.pause()
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent) = shutter(keyCode) || super.onKeyUp(keyCode, event)

    private companion object {
        val NEEDED = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        val STORAGE = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
}
