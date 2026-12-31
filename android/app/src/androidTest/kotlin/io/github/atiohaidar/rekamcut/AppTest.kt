package io.github.atiohaidar.rekamcut

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.atiohaidar.rekamcut.data.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Alur penuh dengan kamera tiruan emulator. */
@RunWith(AndroidJUnit4::class)
class AppTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context: Context = inst.targetContext
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var model: EditorModel

    @Before fun setUp() {
        listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).forEach(::grant)
        grantStorage()
        ProjectStore(context.filesDir).clear()
    }

    @After fun tearDown() {
        inst.runOnMainSync { io.github.atiohaidar.rekamcut.screen.ScreenTake.service?.finish("") }
        if (::scenario.isInitialized) scenario.close()
        inst.runOnMainSync { if (Saving.running) Saving.cancel() }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { model = it.model }
    }

    private fun wait(what: String, seconds: Int = 30, test: () -> Boolean) {
        val until = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < until) {
            if (test()) return
            // Di dalam tes, layar hanya digambar ulang kalau diminta. Tanpa ini pratinjau kamera tidak pernah muncul.
            ui.mainClock.advanceTimeByFrame()
            Thread.sleep(16)
        }
        shot("gagal")
        fail("Tidak tercapai: $what. mode=${model.mode} sibuk=${model.busy} pesan=${model.notice?.text} total=${model.total} head=${model.head}")
    }

    private fun pass(ms: Long) {
        val until = System.currentTimeMillis() + ms
        wait("jeda sebentar") { System.currentTimeMillis() >= until }
    }

    private fun shot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "gambar").apply { mkdirs() }
        ui.waitForIdle()
        Thread.sleep(500)
        inst.uiAutomation.takeScreenshot()?.let { b ->
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    private fun main(block: () -> Unit) = scenario.onActivity { block() }

    private fun recordFor(ms: Long) {
        wait("merekam") { model.mode == Mode.Merekam && model.elapsed > 0 }
        val goal = model.elapsed + ms * 1000
        wait("rekaman berjalan") { model.elapsed >= goal }
    }

    private fun pause() {
        ui.onNodeWithText("Jeda").performClick()
        wait("jeda") { model.mode == Mode.Jeda && !model.busy }
    }

    @Test fun rekamJedaLanjutBuangUrungkanSimpan() {
        launch()
        wait("kamera") { model.mode == Mode.Siap && model.camera.bound }
        pass(1500)
        shot("1-siap")
        ui.onNodeWithText("Rekam").performClick()
        recordFor(4000)
        shot("2-merekam")
        pause()
        val first = model.total
        Log.i("UJI", "rekaman pertama $first")
        assertTrue("$first", first in 2_500_000..25_000_000)
        pass(1000)
        shot("3-jeda")

        // Lanjut dari tengah mengganti yang sesudahnya.
        main { model.seek(2 * SECOND) }
        ui.waitForIdle()
        shot("4-lanjut-dari")
        pass(750)
        ui.onNodeWithText("Rekam ulang dari 00:02").assertIsDisplayed().performClick()
        recordFor(3000)
        pause()
        assertEquals(2, model.segments.size)
        assertEquals(2 * SECOND, model.segments[0].length)
        val joined = model.total

        // Tandai lalu buang.
        main { model.seek(SECOND) }
        pass(750)
        ui.onNodeWithText("Potong").performClick()
        main { model.setMark(Mark(SECOND, 2_500_000), false) }
        ui.waitForIdle()
        shot("5-tandai")
        pass(750)
        ui.onNodeWithText("Buang 1,5 dtk").performClick()
        wait("terbuang") { model.total == joined - 1_500_000 && !model.busy }
        pass(750)
        ui.onAllNodesWithText("Urungkan").onLast().performClick()
        wait("diurungkan") { model.total == joined && !model.busy }

        // Putar melintasi sambungan.
        main { model.seek(1_500_000); model.toggle() }
        wait("lewat sambungan") { model.head > 2_600_000 }
        main { model.player.pause() }

        // Tersimpan di berkas, bukan hanya di memori.
        assertEquals(model.project, ProjectStore(context.filesDir).load())

        ui.onNodeWithText("Simpan").performClick()
        ui.waitForIdle()
        shot("6-simpan")
        main { model.save("Uji kamera") }
        wait("tersimpan", 90) { model.saving == null && model.notice != null }
        assertNotNull(model.notice!!.text, model.notice!!.video)
        ui.waitForIdle()
        shot("7-tersimpan")
        pass(1500)
        shot("7b-tersimpan-nanti")
        // Disimpan bersama gambar layar supaya bisa diperiksa di luar emulator.
        val out = File(context.getExternalFilesDir(null), "gambar")
        ProjectStore(context.filesDir).file(model.segments[0].clip).copyTo(File(out, "rekaman.mp4"), overwrite = true)
        context.contentResolver.openInputStream(model.notice!!.video!!)!!.use { i -> File(out, "hasil.mp4").outputStream().use { i.copyTo(it) } }
        context.contentResolver.delete(model.notice!!.video!!, null, null)
    }

    @Test fun sisipkanDiTengah() {
        val store = ProjectStore(context.filesDir)
        TestClips.make(store.file("a"), 320, 240, 90, 4)
        io.github.atiohaidar.rekamcut.media.finishTake(store.file("a"), store.journal("a"))
        val old = listOf(Segment("a", 0, 4 * SECOND))
        store.save(Project(listOf(emptyList(), old), mapOf("a" to Clip("a", 0, 4 * SECOND, 0, 4 * SECOND, 1, 1))))
        launch()
        wait("terbuka") { model.mode == Mode.Jeda && !model.busy }
        main { model.seek(SECOND) }
        shot("9-sisipkan")
        pass(750)
        ui.onNodeWithText("Sisipkan").performClick()
        shot("9b-pilihan")
        ui.onNodeWithText("Rekam sekarang").performClick()
        recordFor(1500)
        assertEquals(3 * SECOND, model.behind)
        shot("10-menyisipkan")
        // Ganti kamera di tengah sisipan tidak boleh membuang sisanya.
        val flips = model.camera.canFlip
        if (flips) {
            val front = model.camera.front
            main { model.flip() }
            wait("kamera lain") { model.camera.front != front && model.mode == Mode.Merekam && !model.busy }
            recordFor(1000)
        }
        pause()
        val now = model.segments
        assertEquals(if (flips) 4 else 3, now.size)
        assertEquals(Segment("a", 0, SECOND), now.first())
        assertEquals(Segment("a", SECOND, 4 * SECOND), now.last())
        assertEquals(model.total - 3 * SECOND, model.head)
        shot("11-tersisip")
        repeat(now.size - 2) {
            pass(750)
            ui.onAllNodesWithText("Urungkan").onLast().performClick()
            wait("diurungkan") { !model.busy && model.segments.size == now.size - 1 - it || model.segments == old }
        }
        wait("kembali utuh") { !model.busy && model.segments == old }
    }

    @Test fun ditinggalSaatMerekamTetapAman() {
        launch()
        wait("kamera") { model.mode == Mode.Siap && model.camera.bound }
        main { model.record() }
        recordFor(2000)
        scenario.moveToState(Lifecycle.State.CREATED)
        wait("jeda") { model.mode == Mode.Jeda && !model.busy }
        assertTrue(model.total > 1_000_000)
        scenario.moveToState(Lifecycle.State.RESUMED)
        // Kamera harus bisa dipakai lagi sesudahnya.
        main { model.record() }
        recordFor(1000)
        main { model.pause() }
        wait("jeda lagi") { model.mode == Mode.Jeda && !model.busy }
        assertEquals(2, model.segments.size)
    }

    @Test fun gantiKameraSaatMerekam() {
        launch()
        wait("kamera") { model.mode == Mode.Siap && model.camera.bound }
        org.junit.Assume.assumeTrue("Emulator ini hanya punya satu kamera", model.camera.canFlip)
        val front = model.camera.front
        main { model.record() }
        recordFor(1500)
        main { model.flip() }
        wait("kamera lain") { model.camera.front != front && model.mode == Mode.Merekam }
        recordFor(1500)
        main { model.pause() }
        wait("jeda") { model.mode == Mode.Jeda && !model.busy }
        assertEquals(2, model.segments.size)
    }

    @Test fun rekamanTerputusPulihSaatDibukaLagi() {
        val store = ProjectStore(context.filesDir)
        TestClips.make(store.file("a"), 320, 240, 90, 3)
        TestClips.make(store.file("b"), 320, 240, 90, 3, finish = false)
        store.file("rusak").writeBytes(ByteArray(5000) { 7 })
        store.file("sampah").writeBytes(ByteArray(10))
        val a = Clip("a", 0, 3 * SECOND, 0, 3 * SECOND, 1, 1)
        io.github.atiohaidar.rekamcut.media.finishTake(store.file("a"), store.journal("a"))
        val one = listOf(Segment("a", 0, 2 * SECOND))
        store.save(Project(listOf(emptyList(), one), mapOf("a" to a), Pending("b", one), setOf("rusak")))
        launch()
        wait("pulih") { model.mode == Mode.Jeda && !model.busy }
        assertEquals(listOf("a", "b"), model.segments.map { it.clip })
        assertTrue(model.notice!!.text, model.notice!!.text.contains("belum bisa dibuka"))
        assertTrue(store.file("rusak").exists())
        assertFalse(store.file("sampah").exists())
        assertFalse(store.journal("b").exists())
    }

    @Test fun bagianDigantiDariGaleriLaluRekaman() {
        val store = ProjectStore(context.filesDir)
        TestClips.make(store.file("a"), 320, 240, 90, 20)
        io.github.atiohaidar.rekamcut.media.finishTake(store.file("a"), store.journal("a"))
        val old = listOf(Segment("a", 0, 20 * SECOND))
        store.save(Project(listOf(emptyList(), old), mapOf("a" to Clip("a", 0, 20 * SECOND, 0, 20 * SECOND, 1, 1))))
        val other = File(context.cacheDir, "lain.mp4")
        TestClips.make(other, 240, 320, 0, 2)
        io.github.atiohaidar.rekamcut.media.finishTake(other, File(context.cacheDir, "lain.jurnal"))
        launch()
        wait("terbuka") { model.mode == Mode.Jeda && !model.busy }
        main { model.seek(5 * SECOND) }
        shot("12-jeda-panjang")
        pass(750)
        ui.onNodeWithText("Potong").performClick()
        pass(750)
        assertEquals(Mark(5 * SECOND, 8 * SECOND), model.mark)
        // Geser halus menggerakkan batas yang aktif saja.
        ui.onNodeWithContentDescription("Maju sedikit").performClick()
        wait("geser") { model.mark == Mark(5_100_000, 8 * SECOND) }
        shot("13-pilih-bagian")
        pass(750)
        ui.onNodeWithText("Ganti").performClick()
        shot("14-ganti")
        ui.onNodeWithText("Ambil dari galeri").assertExists()
        ui.onAllNodesWithText("Batal").onLast().performClick()
        ui.waitForIdle()
        main { model.import(android.net.Uri.fromFile(other)) }
        wait("diganti") { model.segments.size == 3 && !model.busy }
        assertEquals(Segment("a", 0, 5_100_000), model.segments.first())
        assertEquals(Segment("a", 8 * SECOND, 20 * SECOND), model.segments.last())
        assertTrue(model.notice!!.undo)
        main { model.undo() }
        wait("kembali") { model.segments == old && !model.busy }

        main { model.seek(5 * SECOND) }
        pass(750)
        ui.onNodeWithText("Potong").performClick()
        pass(750)
        ui.onNodeWithText("Ganti").performClick()
        ui.onNodeWithText("Rekam sekarang").performClick()
        recordFor(1500)
        assertEquals("Mengganti 00:05–00:08", model.filling)
        shot("15-mengganti")
        main { model.pause() }
        wait("jeda") { model.mode == Mode.Jeda && !model.busy }
        assertEquals(Segment("a", 0, 5 * SECOND), model.segments.first())
        assertEquals(Segment("a", 8 * SECOND, 20 * SECOND), model.segments.last())
        assertTrue(model.head < model.total - 11 * SECOND)
        shot("16-diganti")
    }

    /** Tombol melayang bukan milik Compose, jadi dicari lewat jendela sistem seperti pembaca layar. */
    private fun tapFloating(name: String) {
        val ui = inst.uiAutomation
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        fun find(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.text?.toString() == name || n.contentDescription?.toString()?.startsWith(name) == true) return n
            return (0 until n.childCount).firstNotNullOfOrNull { find(n.getChild(it)) }
        }
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            val node = ui.windows.filter { it.title?.toString() == "RekamCut" || it.root?.packageName == context.packageName }.firstNotNullOfOrNull { find(it.root) }
            if (node != null && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return
            Thread.sleep(200)
        }
        photo("gagal-melayang")
        fail("Tidak ada tombol $name")
    }

    /** Seperti [shot], tapi tanpa menunggu layar RekamCut karena yang terbuka aplikasi lain. */
    private fun photo(name: String) {
        Thread.sleep(900)
        val dir = File(context.getExternalFilesDir(null), "gambar").apply { mkdirs() }
        inst.uiAutomation.takeScreenshot()?.let { b -> File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
    }

    @Test fun presentasiMerekamLayarDanMuka() {
        val stages = io.github.atiohaidar.rekamcut.screen.ScreenTake
        shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        shell("appops set ${context.packageName} PROJECT_MEDIA allow")
        context.getSharedPreferences("presentasi", 0).edit().clear().commit()
        launch()
        wait("kamera") { model.mode == Mode.Siap && model.camera.bound }
        pass(700)
        ui.onNodeWithContentDescription("Presentasi").performClick()
        pass(700)
        shot("20-presentasi")
        ui.onNodeWithText("Lanjut").performClick()
        wait("siap") { stages.service != null && model.mode == Mode.Merekam }
        // Bukan Pengaturan: sejak Android 12 aplikasi itu menyembunyikan semua tampilan melayang.
        shell("am start -a android.intent.action.VIEW -d content://com.android.contacts/contacts/")
        Thread.sleep(2500)
        photo("21-siap-mulai")
        try {
            tapFloating("Mulai")
            wait("merekam layar") { stages.elapsed > 1_500_000 }
            inst.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
            Thread.sleep(2000)
            photo("22-rebah")
            tapFloating("Mukamu")
            tapFloating("Muka di pinggir kiri")
            photo("23-atur")
            assertEquals("muka pindah ke kiri", 0f, context.getSharedPreferences("presentasi", 0).getFloat("x", 1f))
            assertEquals(.5f, context.getSharedPreferences("presentasi", 0).getFloat("y", 1f))
            assertEquals("tidak dijeda saat aplikasi ditinggal", Mode.Merekam, model.mode)
            tapFloating("Selesai")
            wait("selesai") { model.mode == Mode.Jeda && !model.busy }
        } finally {
            inst.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
        assertNull(model.notice?.text, model.notice)
        assertFalse(stages.active)
        val clip = model.segments.single().clip
        val file = ProjectStore(context.filesDir).file(clip)
        file.copyTo(File(context.getExternalFilesDir(null), "gambar/presentasi.mp4"), overwrite = true)
        android.media.MediaMetadataRetriever().use26 { r ->
            r.setDataSource(file.path)
            fun of(k: Int) = r.extractMetadata(k)
            val w = of(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
            val h = of(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
            val ms = of(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            Log.i("RekamCut", " UJI presentasi: ${w}x$h $ms ms, suara ${of(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)}")
            assertTrue("$w x $h", w * 9 == h * 16)
            assertTrue("$ms", ms > 3_500)
            assertEquals("yes", of(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
        }
        scenario.moveToState(Lifecycle.State.RESUMED)
        wait("bentuk video") { model.player.aspect > 1.7f }
        pass(3000)
        Log.i("RekamCut", " UJI presentasi: bentuk ${model.player.aspect}")
        shot("24-hasil")
        main { model.save("Uji presentasi") }
        wait("tersimpan", 90) { model.notice != null }
        assertEquals("Tersimpan di galeri.", model.notice!!.text)
        context.contentResolver.delete(model.notice!!.video!!, null, null)

        // Disisipkan di tengah, lalu dibatalkan sebelum mulai: garis waktunya tidak berubah.
        val before = model.total
        main { model.seek(before / 2) }
        wait("siap lagi") { !model.busy }
        pass(750)
        ui.onNodeWithText("Sisipkan").performClick()
        pass(700)
        ui.onNodeWithText("Rekam layar").performClick()
        pass(700)
        ui.onNodeWithText("Lanjut").performClick()
        wait("siap kedua") { stages.service != null && model.mode == Mode.Merekam }
        Thread.sleep(1500)
        tapFloating("Batal")
        wait("batal") { model.mode == Mode.Jeda && !model.busy && !stages.active }
        assertEquals(before, model.total)
    }

    /** Dua ukuran berbeda, supaya harus dikodekan ulang dan cukup lama untuk ditinggal. */
    private fun longProject() {
        val store = ProjectStore(context.filesDir)
        for ((id, w, h) in listOf(Triple("a", 1280, 720), Triple("b", 640, 480))) {
            TestClips.make(store.file(id), w, h, 0, 20)
            io.github.atiohaidar.rekamcut.media.finishTake(store.file(id), store.journal(id))
        }
        val segs = listOf("a", "b", "a", "b").map { Segment(it, 0, 20 * SECOND) }
        store.save(Project(listOf(emptyList(), segs), listOf("a", "b").associateWith { Clip(it, 0, 20 * SECOND, 0, 20 * SECOND, 1, 1) }))
    }

    private fun shell(command: String) =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }

    @Test fun simpanTetapJalanSaatAplikasiDitutup() {
        if (android.os.Build.VERSION.SDK_INT >= 33) grant(Manifest.permission.POST_NOTIFICATIONS)
        longProject()
        launch()
        wait("terbuka") { model.mode == Mode.Jeda && !model.busy }
        main { model.save("Uji latar") }
        wait("menyimpan") { (Saving.progress ?: 0f) > 0.02f }
        shot("18-menyimpan")

        // Pindah ke aplikasi lain, lalu layar RekamCut dibuang sama sekali.
        shell("am start -a android.settings.SETTINGS")
        scenario.moveToState(Lifecycle.State.CREATED)
        val at = Saving.progress
        assertNotNull("masih menyimpan sesudah ditinggal", at)
        assertTrue("layanan di depan", shell("dumpsys activity services ${context.packageName}").contains("isForeground=true"))
        scenario.close()
        Thread.sleep(1500)
        assertTrue("tetap maju sesudah ditutup", Saving.progress.let { it == null || it > at!! })
        Log.i("RekamCut", " UJI simpan di latar: $at lalu ${Saving.progress}")

        // Dibuka lagi selagi menyimpan: berkasnya tidak boleh dibersihkan.
        val still = Saving.running
        launch()
        assertTrue("masih menyimpan saat dibuka lagi", still)
        wait("terbuka lagi") { model.mode == Mode.Jeda }
        assertNull(model.notice)
        shot("19-dibuka-lagi")
        scenario.close()
        val until = System.currentTimeMillis() + 180_000
        while (Saving.running && System.currentTimeMillis() < until) Thread.sleep(200)
        assertFalse("selesai", Saving.running)
        Thread.sleep(500)
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        assertTrue("pemberitahuan selesai", manager.activeNotifications.any { it.id == SaveService.DONE_ID })

        launch()
        wait("hasil tampil") { model.notice != null }
        assertEquals("Tersimpan di galeri.", model.notice!!.text)
        val uri = model.notice!!.video!!
        android.media.MediaMetadataRetriever().use26 { r ->
            r.setDataSource(context, uri)
            val ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            assertEquals(80_000.0, ms.toDouble(), 300.0)
        }
        context.contentResolver.delete(uri, null, null)
    }

    private fun android.media.MediaMetadataRetriever.use26(work: (android.media.MediaMetadataRetriever) -> Unit) = try {
        work(this)
    } finally {
        release()
    }

    @Test fun simpanBisaDibatalkan() {
        longProject()
        launch()
        wait("terbuka") { model.mode == Mode.Jeda && !model.busy }
        main { model.save("Uji batal") }
        wait("menyimpan") { (Saving.progress ?: 0f) > 0.02f }
        main { model.cancelSave() }
        wait("berhenti") { !Saving.running && !model.busy }
        assertNull(model.notice)
        assertFalse("tidak ada sisa di galeri", io.github.atiohaidar.rekamcut.media.Gallery.cleanUp(context))
        assertEquals(4, model.segments.size)
    }

    @Test fun mikrofonDipilihDanDiperiksa() {
        launch()
        wait("kamera") { model.mode == Mode.Siap && model.camera.bound && !model.busy }
        assertTrue("ada mic", model.mics.list.isNotEmpty())
        ui.onNodeWithContentDescription("Mikrofon").performClick()
        val mic = model.mics.list.last()
        ui.onNodeWithText(mic.name).performClick()
        assertEquals(mic.id, model.mics.chosen!!.id)
        pass(500)
        shot("17-mikrofon")
        ui.onNodeWithText("Rekam 3 detik").performClick()
        wait("diputar") { model.mics.trial == io.github.atiohaidar.rekamcut.camera.Trial.Memutar }
        wait("selesai dicek") { model.mics.trial == null }
        assertFalse(model.mics.failed)
        ui.onNodeWithText("Selesai").performClick()
        ui.waitForIdle()

        // Pilihannya harus sampai ke perekam video, bukan hanya ke lembar ini.
        main { model.record() }
        recordFor(2000)
        assertEquals(mic.device.id, model.camera.hearing!!.preferredDevice!!.id)
        pause()
        assertEquals(1, model.segments.size)
        main { model.mics.choose(null); model.mics.quiet() }
        assertNull(model.mics.chosen)
    }

    @Test fun imporDisisipkan() {
        val store = ProjectStore(context.filesDir)
        TestClips.make(store.file("a"), 320, 240, 0, 3)
        io.github.atiohaidar.rekamcut.media.finishTake(store.file("a"), store.journal("a"))
        store.save(Project(listOf(emptyList(), listOf(Segment("a", 0, 3 * SECOND))), mapOf("a" to Clip("a", 0, 3 * SECOND, 0, 3 * SECOND, 1, 1))))
        val other = File(context.cacheDir, "lain.mp4")
        TestClips.make(other, 240, 320, 0, 2)
        io.github.atiohaidar.rekamcut.media.finishTake(other, File(context.cacheDir, "lain.jurnal"))
        launch()
        wait("terbuka") { model.mode == Mode.Jeda && !model.busy }
        main { model.seek(SECOND); model.import(android.net.Uri.fromFile(other)) }
        wait("impor") { model.segments.size == 3 && !model.busy }
        assertEquals(5.0, model.total / 1e6, 0.15)
        shot("8-impor")
        val broken = File(context.cacheDir, "bukan.mp4").apply { writeText("bukan video") }
        main { model.import(android.net.Uri.fromFile(broken)) }
        wait("ditolak") { !model.busy && model.notice != null }
        assertEquals("Video ini tidak bisa dibuka.", model.notice!!.text)
        assertEquals(3, model.segments.size)
    }
}
