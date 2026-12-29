package io.github.atiohaidar.rekamcut

import io.github.atiohaidar.rekamcut.data.*
import org.junit.Assert.assertEquals
import org.junit.Test

class StorageTest {
    private val rate = 1_000_000L

    @Test fun `tiap detik baru butuh ruang dua kali, untuk rekaman dan salinan galeri`() {
        assertEquals(100, secondsLeft(RESERVE_BYTES + 200 * rate, 0, rate))
    }

    @Test fun `video yang sudah ada juga butuh ruang untuk disimpan`() {
        assertEquals(50, secondsLeft(RESERVE_BYTES + 200 * rate, 100 * rate, rate))
    }

    @Test fun `ruang habis tidak pernah negatif`() {
        assertEquals(0, secondsLeft(0, 0, rate))
        assertEquals(0, secondsLeft(RESERVE_BYTES + rate, 5 * rate, rate))
    }

    @Test fun `ukuran hasil hanya menghitung bagian yang dipakai`() {
        val clip = Clip("a", 0, 10 * SECOND, 0, 10 * SECOND, 1000, 0)
        val half = listOf(Segment("a", 0, 5 * SECOND))
        assertEquals(500, timelineBytes(half, mapOf("a" to clip)))
        assertEquals(1000, timelineBytes(half + half, mapOf("a" to clip)))
        assertEquals(0, timelineBytes(half, emptyMap()))
    }
}
