package io.github.atiohaidar.rekamcut

import io.github.atiohaidar.rekamcut.data.*
import org.junit.Assert.*
import org.junit.Test

class TimelineTest {
    private fun seg(clip: String, a: Double, b: Double) = Segment(clip, us(a), us(b))
    private fun us(s: Double) = Math.round(s * SECOND)
    private val segs = listOf(seg("a", 0.0, 10.0), seg("b", 2.0, 7.0))

    @Test fun `lanjut dari tengah membuang semua sesudahnya`() {
        assertEquals(listOf(seg("a", 0.0, 4.0)), segs.keepBefore(us(4.0)))
        assertEquals(listOf(segs[0], seg("b", 2.0, 4.0)), segs.keepBefore(us(12.0)))
        assertEquals(emptyList<Segment>(), segs.keepBefore(0))
        assertEquals(segs, segs.keepBefore(us(15.0)))
    }

    @Test fun `buang bagian tengah, termasuk yang melintasi sambungan`() {
        assertEquals(listOf(seg("a", 0.0, 3.0), seg("a", 5.0, 10.0), segs[1]), segs.remove(us(3.0), us(5.0)))
        val cross = segs.remove(us(8.0), us(12.0))
        assertEquals(listOf(seg("a", 0.0, 8.0), seg("b", 4.0, 7.0)), cross)
        assertEquals(us(11.0), cross.total())
        assertEquals(emptyList<Segment>(), segs.remove(0, us(15.0)))
    }

    @Test fun `posisi dipetakan ke waktu sumber`() {
        assertEquals(Spot(1, us(10.0), us(3.0)), segs.locate(us(11.0)))
        assertEquals(1, segs.locate(us(10.0))!!.index)
        assertTrue(segs.locate(us(99.0))!!.source < us(7.0))
        assertNull(emptyList<Segment>().locate(1))
    }

    @Test fun `format waktu`() {
        assertEquals("00:58", clock(us(58.0)))
        assertEquals("01:12,3", clock(us(72.34), true))
        assertEquals("00:00", clock(us(-1.0)))
        assertEquals("75:00", clock(us(4500.0)))
    }

    @Test fun `impor disisipkan tanpa membuang apa pun`() {
        val new = seg("c", 1.0, 3.0)
        assertEquals(segs + new, segs.replace(us(15.0), us(15.0), new))
        assertEquals(listOf(new) + segs, segs.replace(0, 0, new))
        val mid = segs.replace(us(4.0), us(4.0), new)
        assertEquals(listOf(seg("a", 0.0, 4.0), new, seg("a", 4.0, 10.0), segs[1]), mid)
        assertEquals(segs.total() + new.length, mid.total())
    }

    @Test fun `bagian yang ditandai diganti, sisanya tetap`() {
        val new = seg("c", 1.0, 3.0)
        assertEquals(listOf(seg("a", 0.0, 8.0), new, seg("b", 4.0, 7.0)), segs.replace(us(8.0), us(12.0), new))
        assertEquals(listOf(new), segs.replace(0, segs.total(), new))
    }

    @Test fun `rekaman sisipan masuk di tengah dan sisanya tetap utuh`() {
        val a = Clip("a", 0, us(10.0), 0, us(9.5), 1, 0)
        val b = Clip("b", 0, us(5.0), us(1.0), us(4.0), 1, 0)
        val clips = mapOf("a" to a)
        val line = listOf(seg("a", 0.0, 10.0))
        val mid = Pending("b", line.keepBefore(us(6.0)), line.keepAfter(us(6.0)))
        assertEquals(listOf(seg("a", 0.0, 6.0), seg("b", 1.0, 4.0), seg("a", 6.0, 10.0)), mid.finish(clips, b))
        val front = Pending("b", line.keepBefore(0), line.keepAfter(0))
        assertEquals(listOf(seg("b", 0.0, 4.0), line[0]), front.finish(clips, b))
        // Tanpa sisa sama dengan menyambung biasa.
        assertEquals(join(line, clips, b), Pending("b", line).finish(clips, b))
    }

    @Test fun `hening di sambungan dirapatkan, ujung pilihan sendiri tidak`() {
        val a = Clip("a", 0, us(10.0), 0, us(9.2), 1, 0)
        val b = Clip("b", us(0.05), us(5.0), us(1.0), us(5.0), 1, 0)
        val clips = mapOf("a" to a, "b" to b)
        assertEquals(listOf(seg("b", 0.05, 5.0)), join(emptyList(), clips, b))
        assertEquals(listOf(seg("a", 0.0, 9.2), seg("b", 1.0, 5.0)), join(listOf(seg("a", 0.0, 10.0)), clips, b))
        assertEquals(listOf(seg("a", 0.0, 6.0), seg("b", 1.0, 5.0)), join(listOf(seg("a", 0.0, 6.0)), clips, b))
    }
}
