package io.github.atiohaidar.rekamcut

import io.github.atiohaidar.rekamcut.data.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var store: ProjectStore
    private fun clip(id: String) = Clip(id, 10, 5 * SECOND, 20, 4 * SECOND, 1234, 99)
    private val a = listOf(Segment("a", 10, 2 * SECOND))
    private val b = a + Segment("b", 20, 3 * SECOND)
    private val project = Project(
        listOf(emptyList(), a, b), mapOf("a" to clip("a"), "b" to clip("b")), Pending("c", a), setOf("x"),
    )

    @Before fun setUp() { store = ProjectStore(folder.root) }

    @Test fun `tersimpan dan terbaca kembali utuh`() {
        assertNull(store.load())
        store.save(project)
        assertEquals(project, ProjectStore(folder.root).load())
    }

    @Test fun `sisa sesudah sisipan ikut tersimpan dan tidak dianggap sampah`() {
        val now = project.copy(history = listOf(emptyList(), a), pending = Pending("c", a, listOf(Segment("b", 20, SECOND))))
        store.save(now)
        assertEquals(now, store.load())
        assertEquals(emptySet<String>(), unusedClips(now, setOf("a", "b", "c")))
    }

    @Test fun `catatan dari versi sebelum ada sisipan tetap terbaca`() {
        store.save(project)
        val f = File(folder.root, "proyek.json")
        val o = org.json.JSONObject(f.readText())
        assertNotNull(o.getJSONObject("pending").remove("rest"))
        f.writeText(o.toString())
        assertEquals(project, store.load())
    }

    @Test fun `berkas utama rusak, cadangan dipakai`() {
        store.save(project.copy(history = listOf(emptyList(), a)))
        store.save(project)
        File(folder.root, "proyek.json").writeText("{\"history\":[[")
        assertEquals(listOf(emptyList(), a), store.load()!!.history)
        assertTrue(File(folder.root, "rusak-proyek.json").exists())
    }

    @Test fun `mati saat menulis tidak merusak proyek sebelumnya`() {
        store.save(project)
        File(folder.root, "proyek.json.baru").writeText("setengah")
        assertEquals(project, store.load())
    }

    @Test fun `semua catatan rusak dilaporkan, bukan dianggap kosong`() {
        store.save(project)
        File(folder.root, "proyek.json").writeText("")
        store.file("a").writeText("video")
        assertThrows(ProjectStore.Damaged::class.java) { store.load() }
        assertTrue(store.file("a").exists())
    }

    @Test fun `rekaman tanpa catatan proyek tidak dianggap sampah`() {
        store.file("a").writeText("video")
        assertThrows(ProjectStore.Damaged::class.java) { store.load() }
    }

    @Test fun `garis waktu dengan klip tak dikenal ditolak`() {
        store.save(project.copy(clips = mapOf("a" to clip("a"))))
        assertThrows(ProjectStore.Damaged::class.java) { store.load() }
    }

    @Test fun `yang masih dipakai urungkan, tertunda, atau rusak tidak pernah dihapus`() {
        val now = project.copy(history = listOf(emptyList(), b, a))
        assertEquals(setOf("z"), unusedClips(now, setOf("a", "b", "c", "x", "z")))
    }

    @Test fun `mulai baru mengosongkan semua, termasuk cadangan`() {
        store.save(project)
        store.file("a").writeText("video")
        store.clear()
        assertEquals(Project(), store.load())
        assertEquals(emptySet<String>(), store.takeIds())
        File(folder.root, "proyek.json").writeText("rusak")
        assertEquals(Project(), store.load())
    }
}
