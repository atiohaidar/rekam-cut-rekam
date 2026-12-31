package io.github.atiohaidar.rekamcut.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Satu rekaman atau video impor. Rentang start..end = gambar dan suara sama-sama ada. */
data class Clip(
    val id: String,
    val start: Long,
    val end: Long,
    /** Tempat mulai yang rapat dengan bicara, jatuh tepat di gambar kunci. */
    val voiceStart: Long,
    val voiceEnd: Long,
    val bytes: Long,
    val created: Long,
)

/** Rekaman yang sedang berjalan. Dipakai untuk pemulihan kalau aplikasi mati. */
data class Pending(
    val clip: String,
    val base: List<Segment>,
    /** Yang menyusul sesudah rekaman ini. Kosong kalau tidak sedang menyisipkan. */
    val rest: List<Segment> = emptyList(),
)

data class Project(
    val history: List<List<Segment>> = listOf(emptyList()),
    val clips: Map<String, Clip> = emptyMap(),
    val pending: Pending? = null,
    /** Berkas yang tidak terbaca. Disimpan, tidak pernah dihapus diam-diam. */
    val broken: Set<String> = emptySet(),
) {
    val segments get() = history.last()
    val referenced: Set<String>
        get() = buildSet {
            history.forEach { h -> h.forEach { add(it.clip) } }
            pending?.let { p -> add(p.clip); (p.base + p.rest).forEach { add(it.clip) } }
        }
}

/**
 * Menyambung rekaman baru. Hening di ujung rekaman dirapatkan, tapi ujung yang dipilih sendiri
 * oleh pengguna tidak diubah.
 */
fun join(kept: List<Segment>, clips: Map<String, Clip>, clip: Clip): List<Segment> {
    val last = kept.lastOrNull() ?: return listOf(Segment(clip.id, clip.start, clip.end))
    val before = clips[last.clip]
    val natural = before != null && before.voiceEnd > last.start + 100_000 &&
        kotlin.math.abs(last.end - before.end) < 60_000
    val tail = if (natural) last.copy(end = minOf(last.end, before.voiceEnd)) else last
    return kept.dropLast(1) + tail + Segment(clip.id, clip.voiceStart, clip.end)
}

/** Garis waktu sesudah rekaman tertunda selesai: menyambung di ujung, atau menyisip di tengah. */
fun Pending.finish(clips: Map<String, Clip>, clip: Clip): List<Segment> {
    val joined = join(base, clips, clip)
    if (rest.isEmpty()) return joined
    // Sesudahnya langsung ada gambar lagi, jadi hening di ujung rekaman ikut dirapatkan.
    val new = joined.last()
    val end = if (clip.voiceEnd > new.start + 100_000) minOf(new.end, clip.voiceEnd) else new.end
    return joined.dropLast(1) + new.copy(end = end) + rest
}

/** Rekaman yang aman dihapus: tidak dipakai garis waktu, urungkan, maupun rekaman tertunda. */
fun unusedClips(project: Project, files: Set<String>): Set<String> =
    files - project.referenced - project.broken

object ProjectJson {
    fun write(p: Project): String = JSONObject()
        .put("versi", 1)
        .put("history", JSONArray(p.history.map(::segments)))
        .put("clips", JSONArray(p.clips.values.map { c ->
            JSONObject().put("id", c.id).put("start", c.start).put("end", c.end)
                .put("voiceStart", c.voiceStart).put("voiceEnd", c.voiceEnd)
                .put("bytes", c.bytes).put("created", c.created)
        }))
        .put("broken", JSONArray(p.broken))
        .apply { p.pending?.let { put("pending", JSONObject().put("clip", it.clip).put("base", segments(it.base)).put("rest", segments(it.rest))) } }
        .toString()

    @Throws(JSONException::class)
    fun read(text: String): Project {
        val o = JSONObject(text)
        val history = o.getJSONArray("history").let { h -> List(h.length()) { segments(h.getJSONArray(it)) } }
        if (history.isEmpty()) throw JSONException("Riwayat kosong")
        val clips = o.getJSONArray("clips").let { a -> List(a.length()) { a.getJSONObject(it) } }.map {
            Clip(
                it.getString("id"), it.getLong("start"), it.getLong("end"),
                it.getLong("voiceStart"), it.getLong("voiceEnd"), it.getLong("bytes"), it.getLong("created"),
            )
        }.associateBy { it.id }
        val broken = o.getJSONArray("broken").let { a -> List(a.length()) { a.getString(it) } }.toSet()
        val pending = o.optJSONObject("pending")?.let {
            Pending(it.getString("clip"), segments(it.getJSONArray("base")), it.optJSONArray("rest")?.let(::segments).orEmpty())
        }
        val project = Project(history, clips, pending, broken)
        val known = history.flatten() + pending?.let { it.base + it.rest }.orEmpty()
        if (known.any { it.clip !in clips }) throw JSONException("Klip tidak dikenal")
        return project
    }

    private fun segments(list: List<Segment>) =
        JSONArray(list.map { JSONArray(listOf(it.clip, it.start, it.end)) })

    private fun segments(a: JSONArray) = List(a.length()) {
        val s = a.getJSONArray(it)
        Segment(s.getString(0), s.getLong(1), s.getLong(2))
    }
}

/** Menyimpan proyek secara utuh atau tidak sama sekali, dengan satu cadangan sebelumnya. */
class ProjectStore(private val dir: File) {
    val takes = File(dir, "rekaman")
    private val main = File(dir, "proyek.json")
    private val backup = File(dir, "proyek.cadangan.json")

    init {
        takes.mkdirs()
    }

    fun file(id: String) = File(takes, "$id.mp4")
    fun journal(id: String) = File(takes, "$id.jurnal")
    fun peaks(id: String) = File(takes, "$id.suara")

    @Synchronized
    @Throws(IOException::class)
    fun save(project: Project) {
        val temp = File(dir, "proyek.json.baru")
        FileOutputStream(temp).use {
            it.write(ProjectJson.write(project).toByteArray())
            it.fd.sync()
        }
        if (main.exists()) Files.copy(main.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
        Files.move(temp.toPath(), main.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /**
     * null = belum pernah ada proyek. Melempar [Damaged] kalau kedua berkas rusak; berkasnya disimpan
     * dengan nama lain supaya tidak tertimpa.
     */
    @Synchronized
    fun load(): Project? {
        var found = false
        for (f in listOf(main, backup)) {
            if (!f.exists()) continue
            found = true
            try {
                return ProjectJson.read(f.readText())
            } catch (_: JSONException) {
                keep(f)
            } catch (_: IOException) {
                keep(f)
            }
        }
        // Rekaman tanpa catatan proyek juga harus dipulihkan, bukan dianggap sampah.
        if (found || takeIds().isNotEmpty()) throw Damaged()
        return null
    }

    private fun keep(f: File) {
        runCatching { f.copyTo(File(dir, "rusak-${f.name}"), overwrite = true) }
    }

    fun takeIds(): Set<String> = takes.listFiles().orEmpty()
        .filter { it.extension == "mp4" && it.length() > 0 }.map { it.nameWithoutExtension }.toSet()

    fun delete(id: String) {
        file(id).delete()
        journal(id).delete()
        peaks(id).delete()
    }

    @Synchronized
    fun clear() {
        // Catatan dulu, supaya tidak pernah ada garis waktu yang menunjuk berkas yang sudah hilang.
        save(Project())
        save(Project())
        takes.listFiles().orEmpty().forEach { it.delete() }
    }

    class Damaged : IOException("Catatan proyek rusak")
}
