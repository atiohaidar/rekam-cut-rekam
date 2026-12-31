package io.github.atiohaidar.rekamcut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.atiohaidar.rekamcut.data.SECOND
import io.github.atiohaidar.rekamcut.data.Segment
import io.github.atiohaidar.rekamcut.data.total
import io.github.atiohaidar.rekamcut.media.Exporter
import io.github.atiohaidar.rekamcut.media.PcmReader
import io.github.atiohaidar.rekamcut.media.Source
import io.github.atiohaidar.rekamcut.media.finishTake
import io.github.atiohaidar.rekamcut.media.measure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ExportTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "uji")
    private val made = mutableListOf<Uri>()
    private val exporter = Exporter(context) { Uri.fromFile(File(dir, "$it.mp4")) }

    /**
     * Pembuka video bawaan emulator Android 8 mengabaikan putaran saat menggambar ke layar atau pengode,
     * juga di pemutar biasa. Berkasnya sendiri benar. Jadi di sana gambar yang diputar tidak bisa dipakai menilai.
     */
    private val ignoresTurn = Build.VERSION.SDK_INT == 26 && Build.HARDWARE in setOf("ranchu", "goldfish")
    private val turnsDecoded = if (ignoresTurn) listOf(0) else listOf(0, 90, 180, 270)

    @Before fun setUp() {
        grantStorage()
        dir.deleteRecursively()
        dir.mkdirs()
    }

    @After fun tearDown() {
        made.forEach { context.contentResolver.delete(it, null, null) }
        dir.deleteRecursively()
    }

    private fun clip(id: String, w: Int = 320, h: Int = 240, rotation: Int = 0, seconds: Int = 4, chroma: Int = 128) {
        val f = File(dir, "$id.mp4")
        TestClips.make(f, w, h, rotation, seconds, chroma)
        assertTrue(finishTake(f, File(dir, "$id.jurnal")))
    }

    private fun export(segments: List<Segment>) = runBlocking {
        exporter.export(segments, "Uji") {}.also {
            made += it.uri
            Log.i("UJI", "cara=${it.method}")
        }
    }

    private fun frame(uri: Uri, t: Long): Bitmap = MediaMetadataRetriever().let { r ->
        try {
            r.setDataSource(context, uri)
            Bitmap.createScaledBitmap(r.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST)!!, 32, 32, true)
        } finally {
            r.release()
        }
    }

    private fun gap(a: Bitmap, b: Bitmap): Double {
        var n = 0L
        for (y in 0 until 32) for (x in 0 until 32) n += abs(Color.green(a.getPixel(x, y)) - Color.green(b.getPixel(x, y)))
        return n / 1024.0
    }

    /** Gambar hasil harus sama dengan gambar sumbernya, termasuk arah dan waktunya. */
    private fun assertMatches(result: Uri, segments: List<Segment>, vararg points: Long) {
        for (t in points) {
            var at = 0L
            val s = segments.first { seg -> (t < at + seg.length).also { if (!it) at += seg.length } }
            val source = Uri.fromFile(File(dir, "${s.clip}.mp4"))
            val shown = frame(result, t)
            val right = gap(shown, frame(source, s.start + t - at))
            val wrong = gap(shown, frame(source, (s.start + t - at + SECOND / 2) % (3 * SECOND)))
            assertTrue("Gambar di $t berbeda: $right (salah: $wrong)", right < 14 && right < wrong)
        }
    }

    private fun length(uri: Uri) = MediaMetadataRetriever().let { r ->
        r.setDataSource(context, uri)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() * 1000
    }

    /** Gambar kunci pertama sesudah t. Jaraknya terserah pengode perangkat. */
    private fun key(id: String, t: Long) = Source.open(context, Uri.fromFile(File(dir, "$id.mp4")), video = true)!!.use {
        assertTrue(it.seekKeyAfter(t))
        it.time
    }

    /** Waktu mulai tiap bunyi. */
    private fun beeps(uri: Uri): List<Long> {
        val out = mutableListOf<Long>()
        PcmReader(Source.open(context, uri, video = false)!!).use { r ->
            var silent = 0L
            while (true) {
                val p = r.next() ?: break
                for (i in 0 until p.frames) {
                    if (abs(p.data[i * 2].toInt()) > 4000) {
                        val t = p.time + i * SECOND / p.rate
                        if (out.isEmpty() || silent > p.rate / 5) out += t
                        silent = 0
                    } else silent++
                }
            }
        }
        return out
    }

    private fun rows(): Int {
        val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val uri = if (Build.VERSION.SDK_INT == 29) @Suppress("DEPRECATION") MediaStore.setIncludePending(base) else base
        val args = android.os.Bundle()
        if (Build.VERSION.SDK_INT >= 30) args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        return context.contentResolver.query(uri, arrayOf("_id"), args, null)!!.use { it.count }
    }

    @Test fun rekamanTerbacaPembacaBawaanAndroid() {
        clip("a", rotation = 90)
        val ex = MediaExtractor()
        ex.setDataSource(File(dir, "a.mp4").path)
        assertEquals(2, ex.trackCount)
        ex.release()
        assertEquals(4.0, length(Uri.fromFile(File(dir, "a.mp4"))) / 1e6, 0.1)
        val c = measure(context, File(dir, "a.mp4"), "a", trimSilence = false)!!
        assertEquals(4.0, (c.end - c.start) / 1e6, 0.1)
    }

    @Test fun rekamanTerputusBisaDipulihkan() {
        val f = File(dir, "a.mp4")
        TestClips.make(f, 320, 240, 0, 3, finish = false)
        assertTrue(finishTake(f, File(dir, "a.jurnal")))
        assertEquals(3.0, measure(context, f, "a", false)!!.let { it.end - it.start } / 1e6, 0.15)
    }

    @Test fun formatSamaDisalinTanpaKodeUlang() {
        clip("a")
        clip("b", chroma = 128)
        val segs = listOf(Segment("a", 0, 2_500_000), Segment("b", key("b", 500_000), 4_000_000))
        val r = export(segs)
        assertEquals(Exporter.Method.COPIED, r.method)
        assertEquals(segs.total() / 1e6, length(r.uri) / 1e6, 0.1)
        assertMatches(r.uri, segs, 200_000, 2_300_000, 2_700_000, 5_000_000)
        val start = segs[1].start
        // Bunyi pertama sesudah sambungan ikut bergeser kalau gambar kuncinya tidak tepat di detik bulat.
        checkBeeps(r.uri, listOf(0L, 1_000_000, 2_000_000) + (1..3).map { 2_500_000 + it * SECOND - start }.filter { it >= 2_500_000 })
    }

    @Test fun potonganDiTengahTetapTepat() {
        for (rotation in turnsDecoded) {
            clip("a", rotation = rotation)
            val segs = listOf(Segment("a", 0, 1_200_000), Segment("a", 2_400_000, 3_900_000))
            val r = export(segs)
            assertEquals("arah $rotation", 2.7, length(r.uri) / 1e6, 0.1)
            checkOrientation(r, rotation)
            assertMatches(r.uri, segs, 300_000, 1_100_000, 1_300_000, 1_600_000, 2_000_000, 2_500_000)
            checkBeeps(r.uri, listOf(0, 1_000_000, 1_800_000))
        }
    }

    @Test fun arahTetapSaatDisalin() {
        for (rotation in listOf(0, 90, 180, 270)) {
            clip("a", rotation = rotation)
            val cut = key("a", 1_500_000)
            val segs = listOf(Segment("a", 0, 1_500_000), Segment("a", cut, cut + SECOND))
            val r = export(segs)
            assertEquals(Exporter.Method.COPIED, r.method)
            checkOrientation(r, rotation)
            assertMatches(r.uri, segs, 300_000, 2_000_000)
        }
    }

    @Test fun arahTetapSaatDikodekanUlang() {
        clip("b", 480, 270)
        for (rotation in turnsDecoded) {
            clip("a", rotation = rotation)
            val segs = listOf(Segment("a", 0, 1_500_000), Segment("b", 0, 1_000_000))
            val r = export(segs)
            assertEquals(Exporter.Method.ENCODED, r.method)
            checkOrientation(r, rotation)
            assertMatches(r.uri, segs, 300_000, 1_200_000)
        }
    }

    /** Dibaca dengan alat bawaan Android, sama seperti galeri. */
    private fun checkOrientation(result: Exporter.Result, source: Int) = MediaMetadataRetriever().let { r ->
        r.setDataSource(context, result.uri)
        fun int(key: Int) = r.extractMetadata(key)!!.toInt()
        val found = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
        val w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        r.release()
        Log.i("UJI", "arah sumber=$source hasil=$found ${w}x$h cara=${result.method}")
        // Kode ulang boleh memutar gambarnya langsung. Yang penting tampilnya: sumber 320x240 yang diputar jadi tegak.
        if (result.method != Exporter.Method.ENCODED) assertEquals(source, found)
        assertEquals("tegak", source % 180 != 0, if (found % 180 == 0) h > w else w > h)
    }

    @Test fun banyakPotonganTidakMembuatSuaraHanyut() {
        clip("a", seconds = 6)
        clip("b", 240, 320, seconds = 6)
        val segs = List(24) { Segment(if (it % 2 == 0) "a" else "b", 900_000L + it % 4 * 1_000_000, 1_633_333L + it % 4 * 1_000_000) }
        val r = export(segs)
        assertEquals(segs.total() / 1e6, length(r.uri) / 1e6, 0.1)
        checkBeeps(r.uri, List(24) { it * 733_333L + 100_000 })
    }

    @Test fun formatBerbedaDikodekanUlang() {
        clip("a", 320, 240)
        if (ignoresTurn) clip("b", 480, 360) else clip("b", 240, 320, rotation = 90)
        clip("c", 480, 270)
        val segs = listOf(Segment("a", 0, 2_000_000), Segment("b", 500_000, 2_500_000), Segment("c", 300_000, 1_300_000))
        val r = export(segs)
        assertEquals(Exporter.Method.ENCODED, r.method)
        assertEquals(5.0, length(r.uri) / 1e6, 0.12)
        assertMatches(r.uri, segs, 300_000, 1_800_000, 2_300_000, 3_500_000)
        checkBeeps(r.uri, listOf(0, 1_000_000, 2_500_000, 3_500_000, 4_700_000))
    }

    @Test fun batalTidakMeninggalkanApaPunDiGaleri() {
        clip("a")
        clip("b", 240, 320)
        val before = rows()
        runBlocking(Dispatchers.Default) {
            lateinit var job: kotlinx.coroutines.Deferred<Any>
            var seen = false
            job = async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                exporter.export(List(6) { Segment(if (it % 2 == 0) "a" else "b", 100_000, 3_900_000) }, "Batal") {
                    seen = true
                    job.cancel()
                }
            }
            try {
                job.await()
                fail("Seharusnya batal")
            } catch (_: CancellationException) {
            }
            assertTrue(seen)
        }
        assertEquals(before, rows())
    }

    /** Klip uji sendiri sudah telat sedikit karena pengode AAC. Yang diperiksa: menyimpan tidak menambah telat. */
    private fun checkBeeps(uri: Uri, ideal: List<Long>) {
        val late = beeps(Uri.fromFile(File(dir, "a.mp4")))[0]
        Log.i("UJI", "klip asli telat ${late / 1000} ms")
        val expected = ideal.map { it + late }
        val found = beeps(uri)
        Log.i("UJI", "bunyi=$found harapan=$expected selisih=${found.zip(expected) { a, b -> (a - b) / 1000 }} ms")
        assertEquals("bunyi $found", expected.size, found.size)
        found.zip(expected).forEach { (a, b) -> assertTrue("Suara bergeser: $found, harapan $expected", abs(a - b) < 15_000) }
    }
}
