package io.github.atiohaidar.rekamcut.media

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Keterangan satu jalur. Hanya H.264 dan AAC, karena hanya itu yang direkam aplikasi ini. */
class TrackInfo(
    val video: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    /** Video: SPS dan PPS dengan kode awal. Audio: AudioSpecificConfig. */
    val config: ByteArray,
    /** Primaries, transfer, matrix (kode H.273) dan rentang penuh. Kosong kalau tidak diketahui. */
    val color: IntArray = IntArray(0),
) {
    val timescale get() = if (video) 90_000 else sampleRate
}

/**
 * Menulis rekaman supaya selamat walau aplikasi mati mendadak.
 *
 * Isi video langsung ditulis ke MP4, sedangkan letak tiap sampel dicatat di jurnal kecil di sampingnya.
 * Indeks MP4 baru dibuat saat selesai, atau saat pemulihan, dari jurnal yang sama. Penulis bawaan
 * Media3 juga tahan mati, tapi indeksnya makin jarang ditulis ketika berkas membesar, sehingga
 * rekaman satu jam bisa kehilangan belasan menit.
 */
class TakeWriter(file: File, private val journal: File) {
    private val out = RandomAccessFile(file, "rw")
    private val log = RandomAccessFile(journal, "rw")
    private val tracks = mutableListOf<TrackInfo>()
    private var end = MDAT_START + 16

    init {
        out.setLength(0)
        log.setLength(0)
        out.write(ftyp())
        // Panjang mdat diisi saat selesai.
        out.write(ByteBuffer.allocate(16).putInt(1).put("mdat".toByteArray()).putLong(16).array())
        log.write(MAGIC)
    }

    fun setRotation(degrees: Int) = record { writeByte('R'.code); writeInt(degrees) }

    fun addTrack(t: TrackInfo): Int {
        record {
            writeByte('T'.code)
            writeBoolean(t.video)
            writeInt(t.width); writeInt(t.height); writeInt(t.sampleRate); writeInt(t.channels)
            writeInt(t.config.size); write(t.config)
            writeInt(t.color.size); t.color.forEach(::writeInt)
        }
        tracks += t
        return tracks.lastIndex
    }

    fun write(track: Int, data: ByteBuffer, ptsUs: Long, key: Boolean) {
        val sample = if (tracks[track].video) lengthPrefixed(data) else data.slice()
        val size = sample.remaining()
        if (size == 0) return
        var at = end
        while (sample.hasRemaining()) at += out.channel.write(sample, at)
        // Jurnal ditulis belakangan, jadi ia tidak pernah menunjuk isi yang belum ada.
        record {
            writeByte('S'.code)
            writeByte(track or if (key) KEY else 0)
            writeLong(ptsUs); writeLong(end); writeInt(size)
        }
        end = at
    }

    /** Memaksa isi sampai ke penyimpanan. Boleh dipanggil dari utas lain. */
    fun sync() {
        out.channel.force(false)
        log.channel.force(false)
    }

    /** Menutup berkas tanpa menyusun indeks. Lanjutkan dengan [finishTake]. */
    fun close() {
        try {
            out.close()
        } finally {
            log.close()
        }
    }

    private inline fun record(block: DataOutputStream.() -> Unit) {
        val bytes = ByteArrayOutputStream(32)
        DataOutputStream(bytes).block()
        log.write(bytes.toByteArray())
    }
}

/**
 * Menyusun indeks dari jurnal, untuk rekaman yang selesai wajar maupun yang terputus.
 * Aman diulang: jurnal baru dihapus setelah indeks sampai di penyimpanan.
 *
 * @return false kalau tidak ada gambar sama sekali di dalamnya.
 */
@Throws(IOException::class)
fun finishTake(file: File, journal: File): Boolean {
    if (!journal.exists()) return file.length() > 0
    RandomAccessFile(file, "rw").use { out ->
        val take = readJournal(journal, out)
        val filled = take.tracks.filter { it.count > 0 }
        if (filled.none { it.info.video }) return false
        val end = filled.maxOf { it.end }
        val moov = moov(filled, take.rotation)
        out.seek(end)
        out.write(moov)
        out.setLength(end + moov.size)
        out.channel.force(true)
        // Selama ini panjang mdat masih 16, jadi berkas baru sah setelah baris ini.
        out.seek(MDAT_START + 8)
        out.writeLong(end - MDAT_START)
        out.channel.force(true)
    }
    journal.delete()
    return true
}

private const val KEY = 0x80
private val MAGIC = "RCJ1".toByteArray()

private fun ftyp() = box("ftyp") {
    put("isom".toByteArray()); int(0x200); put("isomiso2avc1mp41".toByteArray())
}

private val MDAT_START = ftyp().size.toLong()

/** Tabel sampel satu jalur, dalam larik primitif supaya rekaman panjang tetap ringan. */
private class Samples(val info: TrackInfo) {
    var count = 0
    var pts = LongArray(1024)
    var offset = LongArray(1024)
    var size = IntArray(1024)
    var key = BooleanArray(1024)
    val end get() = if (count == 0) 0 else offset[count - 1] + size[count - 1]

    fun add(p: Long, o: Long, s: Int, k: Boolean) {
        if (count == pts.size) {
            pts = pts.copyOf(count * 2); offset = offset.copyOf(count * 2)
            size = size.copyOf(count * 2); key = key.copyOf(count * 2)
        }
        pts[count] = p; offset[count] = o; size[count] = s; key[count] = k
        count++
    }
}

private class Take(val tracks: List<Samples>, val rotation: Int)

private fun readJournal(journal: File, media: RandomAccessFile): Take {
    val tracks = mutableListOf<Samples>()
    var rotation = 0
    val length = media.length()
    DataInputStream(journal.inputStream().buffered(1 shl 16)).use { log ->
        val magic = ByteArray(4)
        try {
            log.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw IOException("Jurnal tidak dikenal")
            while (true) {
                when (log.read()) {
                    'R'.code -> rotation = log.readInt()
                    'T'.code -> {
                        val video = log.readBoolean()
                        val n = List(4) { log.readInt() }
                        val config = ByteArray(log.readInt().coerceIn(0, 1 shl 16)).also(log::readFully)
                        val color = IntArray(log.readInt().coerceIn(0, 8)) { log.readInt() }
                        tracks += Samples(TrackInfo(video, n[0], n[1], n[2], n[3], config, color))
                    }
                    'S'.code -> {
                        val head = log.readUnsignedByte()
                        val pts = log.readLong()
                        val at = log.readLong()
                        val size = log.readInt()
                        val t = tracks.getOrNull(head and 0x7f)
                        // Jurnal bisa lebih maju dari isi kalau ponsel mati total.
                        if (t == null || size <= 0 || at < MDAT_START || at + size > length) break
                        if (t.info.video && t.count == 0 && head and KEY == 0) continue
                        t.add(pts, at, size, head and KEY != 0)
                    }
                    else -> break
                }
            }
        } catch (_: EOFException) {
            // Catatan terakhir terpotong. Yang sebelumnya tetap utuh.
        }
    }
    tracks.filter { it.info.video }.forEach { dropTornTail(it, media.channel) }
    return Take(tracks, rotation)
}

/** Membuang gambar terakhir yang isinya belum sampai ke penyimpanan. */
private fun dropTornTail(t: Samples, media: FileChannel) {
    val from = maxOf(0, t.count - 300)
    for (i in from until t.count) {
        if (!whole(media, t.offset[i], t.size[i])) {
            t.count = i
            return
        }
    }
}

private fun whole(media: FileChannel, offset: Long, size: Int): Boolean {
    var at = 0L
    val head = ByteBuffer.allocate(4)
    while (at < size) {
        head.clear()
        if (media.read(head, offset + at) < 4) return false
        val n = head.getInt(0)
        if (n <= 0) return false
        at += 4L + n
    }
    return at == size.toLong()
}

/** Letak tiap NAL di antara kode awal 00 00 01. */
private inline fun eachNal(b: ByteBuffer, block: (from: Int, to: Int) -> Unit) {
    var start = -1
    var i = b.position()
    val end = b.limit()
    while (i + 2 < end) {
        val third = b.get(i + 2).toInt()
        if (third == 1 && b.get(i).toInt() == 0 && b.get(i + 1).toInt() == 0) {
            if (start >= 0) {
                val to = if (b.get(i - 1).toInt() == 0) i - 1 else i
                if (to > start) block(start, to)
            }
            start = i + 3
            i += 3
        } else {
            i += if (third > 1 || third < 0) 3 else 1
        }
    }
    if (start in 0 until end) block(start, end)
}

/** Mengganti kode awal dengan panjang NAL, seperti yang diminta MP4. */
internal fun lengthPrefixed(data: ByteBuffer): ByteBuffer {
    val out = ByteBuffer.allocate(data.remaining() + data.remaining() / 3 + 8)
    eachNal(data) { from, to ->
        out.putInt(to - from)
        val part = data.duplicate()
        part.position(from).limit(to)
        out.put(part)
    }
    out.flip()
    return out
}

private class Bytes : ByteArrayOutputStream() {
    fun u8(n: Int) = write(n)
    fun short(n: Int) { write(n shr 8); write(n) }
    fun int(n: Int) { short(n ushr 16); short(n) }
    fun long(n: Long) { int((n ushr 32).toInt()); int(n.toInt()) }
    fun put(b: ByteArray) = write(b, 0, b.size)
    fun zeros(n: Int) = repeat(n) { write(0) }
}

private inline fun box(type: String, fill: Bytes.() -> Unit): ByteArray {
    val body = Bytes().apply(fill)
    return Bytes().apply { int(body.size() + 8); put(type.toByteArray()); put(body.toByteArray()) }.toByteArray()
}

private inline fun full(type: String, version: Int, flags: Int, fill: Bytes.() -> Unit) =
    box(type) { int(version shl 24 or flags); fill() }

private const val MOVIE_SCALE = 90_000

private fun scale(us: Long, timescale: Int) = Math.floorDiv(us * timescale + 500_000, 1_000_000L)

private fun moov(tracks: List<Samples>, rotation: Int): ByteArray {
    val origin = tracks.minOf { it.pts[0] }
    val lengths = tracks.map { t -> durations(t).let { d -> LongArray(d.size) { d[it].toLong() } }.sum() }
    val movie = tracks.indices.maxOf { i ->
        val t = tracks[i]
        scale(t.pts[0] - origin, MOVIE_SCALE) + lengths[i] * MOVIE_SCALE / t.info.timescale
    }
    return box("moov") {
        put(full("mvhd", 1, 0) {
            long(0); long(0); int(MOVIE_SCALE); long(movie)
            int(0x10000); short(0x100); zeros(10); matrix(0, 0, 0); zeros(24); int(tracks.size + 1)
        })
        tracks.forEachIndexed { i, t -> put(trak(t, i + 1, origin, lengths[i], rotation)) }
    }
}

private fun Bytes.matrix(rotation: Int, width: Int, height: Int) {
    val one = 0x10000
    val m = when (rotation) {
        90 -> intArrayOf(0, one, 0, -one, 0, 0, height shl 16, 0)
        180 -> intArrayOf(-one, 0, 0, 0, -one, 0, width shl 16, height shl 16)
        270 -> intArrayOf(0, -one, 0, one, 0, 0, 0, width shl 16)
        else -> intArrayOf(one, 0, 0, 0, one, 0, 0, 0)
    }
    m.forEach(::int)
    int(0x40000000)
}

private fun durations(t: Samples): IntArray {
    val scale = t.info.timescale
    val d = IntArray(t.count)
    for (i in 0 until t.count - 1) {
        // Dihitung dari titik nol yang sama supaya pembulatan tidak menumpuk.
        d[i] = (scale(t.pts[i + 1] - t.pts[0], scale) - scale(t.pts[i] - t.pts[0], scale)).toInt().coerceAtLeast(1)
    }
    d[t.count - 1] = if (t.info.video) (if (t.count > 1) d[t.count - 2] else scale / 30) else 1024
    return d
}

private fun trak(t: Samples, id: Int, origin: Long, length: Long, rotation: Int): ByteArray {
    val info = t.info
    val delay = scale(t.pts[0] - origin, MOVIE_SCALE)
    val shown = length * MOVIE_SCALE / info.timescale
    return box("trak") {
        put(full("tkhd", 1, 3) {
            long(0); long(0); int(id); int(0); long(delay + shown); zeros(8)
            short(0); short(0); short(if (info.video) 0 else 0x100); short(0)
            matrix(if (info.video) rotation else 0, info.width, info.height)
            int(info.width shl 16); int(info.height shl 16)
        })
        if (delay > 0) {
            put(box("edts") {
                put(full("elst", 1, 0) {
                    int(2)
                    long(delay); long(-1); int(0x10000)
                    long(shown); long(0); int(0x10000)
                })
            })
        }
        put(box("mdia") {
            put(full("mdhd", 1, 0) { long(0); long(0); int(info.timescale); long(length); short(0x55c4); short(0) })
            put(full("hdlr", 0, 0) {
                int(0); put((if (info.video) "vide" else "soun").toByteArray()); zeros(12); u8(0)
            })
            put(box("minf") {
                put(if (info.video) full("vmhd", 0, 1) { zeros(8) } else full("smhd", 0, 0) { zeros(4) })
                put(box("dinf") { put(full("dref", 0, 0) { int(1); put(full("url ", 0, 1) {}) }) })
                put(stbl(t))
            })
        })
    }
}

private fun stbl(t: Samples) = box("stbl") {
    put(full("stsd", 0, 0) { int(1); put(if (t.info.video) avc1(t.info) else mp4a(t.info)) })
    put(full("stts", 0, 0) {
        val runs = Bytes()
        var n = 0
        val d = durations(t)
        var i = 0
        while (i < d.size) {
            var j = i
            while (j < d.size && d[j] == d[i]) j++
            runs.int(j - i); runs.int(d[i])
            n++
            i = j
        }
        int(n); put(runs.toByteArray())
    })
    if (t.info.video) {
        put(full("stss", 0, 0) {
            val keys = (0 until t.count).filter { t.key[it] }
            int(keys.size); keys.forEach { int(it + 1) }
        })
    }
    // Satu sampel per bongkah: sederhana, dan ukurannya tetap kecil untuk rekaman berjam-jam.
    put(full("stsc", 0, 0) { int(1); int(1); int(1); int(1) })
    put(full("stsz", 0, 0) { int(0); int(t.count); for (i in 0 until t.count) int(t.size[i]) })
    put(full("co64", 0, 0) { int(t.count); for (i in 0 until t.count) long(t.offset[i]) })
}

private fun avc1(t: TrackInfo) = box("avc1") {
    zeros(6); short(1); zeros(16); short(t.width); short(t.height)
    int(0x480000); int(0x480000); int(0); short(1); zeros(32); short(24); short(0xffff)
    put(avcC(t.config))
    if (t.color.size == 4) {
        put(box("colr") {
            put("nclx".toByteArray())
            for (i in 0..2) short(t.color[i])
            u8(if (t.color[3] == 1) 0x80 else 0)
        })
    }
}

private fun avcC(config: ByteArray): ByteArray {
    val sps = mutableListOf<ByteArray>()
    val pps = mutableListOf<ByteArray>()
    eachNal(ByteBuffer.wrap(config)) { from, to ->
        when (config[from].toInt() and 0x1f) {
            7 -> sps += config.copyOfRange(from, to)
            8 -> pps += config.copyOfRange(from, to)
        }
    }
    if (sps.isEmpty() || pps.isEmpty()) throw IOException("Keterangan H.264 tidak lengkap")
    return box("avcC") {
        u8(1); write(sps[0], 1, 3); u8(0xff)
        u8(0xe0 or sps.size); sps.forEach { short(it.size); put(it) }
        u8(pps.size); pps.forEach { short(it.size); put(it) }
    }
}

private fun mp4a(t: TrackInfo) = box("mp4a") {
    zeros(6); short(1); zeros(8); short(t.channels); short(16); zeros(4); int(t.sampleRate shl 16)
    put(full("esds", 0, 0) {
        val n = t.config.size
        u8(3); u8(3 + 2 + 13 + 2 + n + 3); short(1); u8(0)
        u8(4); u8(13 + 2 + n); u8(0x40); u8(0x15); zeros(3); int(0); int(0)
        u8(5); u8(n); put(t.config)
        u8(6); u8(1); u8(2)
    })
}
