package io.github.atiohaidar.rekamcut

import io.github.atiohaidar.rekamcut.media.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

class TakeFileTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var file: File
    private lateinit var journal: File
    private val csd = nal(0x67, 0x42, 0xC0, 0x1F, 0x11) + nal(0x68, 0xCE, 0x3C)

    private fun nal(vararg b: Int) = byteArrayOf(0, 0, 0, 1) + ByteArray(b.size) { b[it].toByte() }

    @Before fun setUp() {
        file = File(folder.root, "a.mp4")
        journal = File(folder.root, "a.jurnal")
    }

    /** `n` gambar 30 fps, satu gambar kunci tiap detik, suara mulai 40 ms belakangan. */
    private fun record(n: Int): TakeWriter {
        val w = TakeWriter(file, journal)
        w.setRotation(90)
        val v = w.addTrack(TrackInfo(true, 1280, 720, config = csd, color = intArrayOf(1, 1, 1, 0)))
        val a = w.addTrack(TrackInfo(false, sampleRate = 48000, channels = 1, config = byteArrayOf(0x11, 0x88.toByte())))
        repeat(n) { i ->
            val payload = IntArray(50) { (i + it) % 200 + 1 }
            w.write(v, ByteBuffer.wrap(nal(if (i % 30 == 0) 0x65 else 0x41, *payload)), 5_000_000L + i * 1_000_000L / 30, i % 30 == 0)
            w.write(a, ByteBuffer.wrap(ByteArray(20) { i.toByte() }), 5_040_000L + i * 1_000_000L / 30, true)
        }
        return w
    }

    @Test fun `selesai wajar`() {
        record(60).close()
        assertTrue(finishTake(file, journal))
        assertFalse(journal.exists())
        val mp4 = Mp4(file)
        assertEquals(listOf("ftyp", "mdat", "moov"), mp4.top)
        assertEquals(listOf(60, 60), mp4.sampleCounts())
        assertEquals(listOf(1, 31), mp4.keys())
        // Total durasi tidak boleh hanyut karena pembulatan.
        assertEquals(180_000L, mp4.durations(0))
        // Isi sampel pertama: panjang NAL lalu NAL-nya.
        val first = mp4.sample(0, 0)
        assertEquals(first.size - 4, ByteBuffer.wrap(first).int)
        assertEquals(0x65, first[4].toInt())
        assertArrayEquals(ByteArray(20) { 59 }, mp4.sample(1, 59))
    }

    @Test fun `aman diulang setelah selesai`() {
        record(30).close()
        finishTake(file, journal)
        val size = file.length()
        assertTrue(finishTake(file, journal))
        assertEquals(size, file.length())
    }

    @Test fun `aplikasi mati di tengah, sampel terakhir di jurnal terpotong`() {
        record(60) // Tidak pernah ditutup.
        RandomAccessFile(journal, "rw").use { it.setLength(it.length() - 7) }
        assertTrue(finishTake(file, journal))
        assertEquals(listOf(60, 59), Mp4(file).sampleCounts())
    }

    @Test fun `isi terpotong lebih awal dari jurnal`() {
        record(60)
        RandomAccessFile(file, "rw").use { it.setLength(it.length() / 2) }
        assertTrue(finishTake(file, journal))
        val counts = Mp4(file).sampleCounts()
        assertTrue(counts[0] in 28..31)
    }

    @Test fun `ekor berisi nol karena ponsel mati total ikut dibuang`() {
        record(60)
        RandomAccessFile(file, "rw").use {
            it.seek(it.length() - 200)
            it.write(ByteArray(200))
        }
        assertTrue(finishTake(file, journal))
        assertTrue(Mp4(file).sampleCounts()[0] in 56..58)
    }

    @Test fun `gagal menyusun tidak menghapus bahannya, lalu bisa diulang`() {
        record(30).close()
        val size = file.length()
        // Mati tepat setelah indeks ditulis tapi sebelum mdat ditutup.
        RandomAccessFile(file, "rw").use { it.seek(size); it.write(ByteArray(500)) }
        assertTrue(finishTake(file, journal))
        assertEquals(listOf("ftyp", "mdat", "moov"), Mp4(file).top)
        assertEquals(listOf(30, 30), Mp4(file).sampleCounts())
    }

    @Test fun `tanpa gambar sama sekali`() {
        TakeWriter(file, journal).close()
        assertFalse(finishTake(file, journal))
        assertTrue(journal.exists())
    }

    @Test fun `kode awal tiga dan empat bita`() {
        val data = byteArrayOf(0, 0, 0, 1, 9, 16, 0, 0, 1, 0x65, 1, 0, 0, 3, 1)
        val out = lengthPrefixed(ByteBuffer.wrap(data))
        assertArrayEquals(byteArrayOf(0, 0, 0, 2, 9, 16, 0, 0, 0, 6, 0x65, 1, 0, 0, 3, 1), ByteArray(out.remaining()).also(out::get))
    }

    @Test fun `rekaman satu jam tetap ringan`() {
        val w = TakeWriter(file, journal)
        val v = w.addTrack(TrackInfo(true, 1280, 720, config = csd))
        val data = nal(0x41, 1, 2, 3)
        repeat(108_000) { w.write(v, ByteBuffer.wrap(data), it * 1_000_000L / 30, it % 30 == 0) }
        w.close()
        assertTrue(finishTake(file, journal))
        assertEquals(3600L * 90_000, Mp4(file).durations(0))
    }

    /** Pembaca MP4 mini khusus tes. */
    private class Mp4(file: File) {
        val b: ByteBuffer = ByteBuffer.wrap(file.readBytes())
        val top = boxes(0, b.limit()).map { it.first }
        private fun boxes(from: Int, to: Int): List<Triple<String, Int, Int>> {
            val out = mutableListOf<Triple<String, Int, Int>>()
            var at = from
            while (at < to) {
                var size = b.getInt(at).toLong()
                var head = 8
                if (size == 1L) { size = b.getLong(at + 8); head = 16 }
                check(size >= head && at + size <= to) { "Kotak rusak di $at" }
                out += Triple(String(ByteArray(4) { b.get(at + 4 + it) }), at + head, (at + size).toInt())
                at += size.toInt()
            }
            return out
        }
        private fun find(from: Int, to: Int, vararg path: String): List<Pair<Int, Int>> {
            val hit = boxes(from, to).filter { it.first == path[0] }
            return if (path.size == 1) hit.map { it.second to it.third }
            else hit.flatMap { find(it.second, it.third, *path.drop(1).toTypedArray()) }
        }
        private fun table(name: String) = find(0, b.limit(), "moov", "trak", "mdia", "minf", "stbl", name).map { it.first }
        fun sampleCounts() = table("stsz").map { b.getInt(it + 8) }
        fun keys() = table("stss")[0].let { at -> List(b.getInt(at + 4)) { b.getInt(at + 8 + it * 4) } }
        fun durations(t: Int) = table("stts")[t].let { at ->
            (0 until b.getInt(at + 4)).sumOf { b.getInt(at + 8 + it * 8).toLong() * b.getInt(at + 12 + it * 8) }
        }
        fun sample(t: Int, i: Int): ByteArray {
            val at = b.getLong(table("co64")[t] + 8 + i * 8).toInt()
            return ByteArray(b.getInt(table("stsz")[t] + 12 + i * 4)) { b.get(at + it) }
        }
    }
}
