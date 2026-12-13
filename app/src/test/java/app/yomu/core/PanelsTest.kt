package app.yomu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelsTest {

    private val w = 180
    private val h = 270

    /** A white (or black) page with framed, textured panels. */
    private fun page(rects: List<IntArray>, bg: Int = 255, ink: Int = 20): IntArray {
        val a = IntArray(w * h) { bg }
        for (r in rects) for (y in r[1] until r[3]) for (x in r[0] until r[2]) {
            val edge = x == r[0] || x == r[2] - 1 || y == r[1] || y == r[3] - 1
            a[y * w + x] = if (edge || (x + y) % 7 == 0) ink else 200
        }
        return a
    }

    private val threePanels = page(listOf(intArrayOf(5, 5, 175, 120), intArrayOf(5, 130, 85, 265), intArrayOf(95, 130, 175, 265)))

    @Test fun findsPanelsLeftToRight() {
        val p = Panels.detect(threePanels, w, h, rtl = false)
        assertEquals(3, p.size)
        assertTrue(p[0].top < p[1].top)
        assertTrue(p[1].left < p[2].left)
    }

    @Test fun mangaOrderIsRightToLeft() {
        val p = Panels.detect(threePanels, w, h, rtl = true)
        assertEquals(3, p.size)
        assertTrue(p[1].left > p[2].left)
    }

    @Test fun splashPageHasNoPanels() {
        assertTrue(Panels.detect(page(listOf(intArrayOf(5, 5, 175, 265))), w, h, false).isEmpty())
        assertTrue(Panels.detect(IntArray(w * h) { 255 }, w, h, false).isEmpty())
    }

    @Test fun blackPagesWork() {
        val p = page(listOf(intArrayOf(5, 5, 175, 130), intArrayOf(5, 140, 175, 265)), bg = 0, ink = 230)
        assertEquals(2, Panels.detect(p, w, h, false).size)
    }

    @Test fun gridWithSpeckInGutter() {
        val g = page(listOf(intArrayOf(4, 4, 88, 130), intArrayOf(92, 4, 176, 130), intArrayOf(4, 140, 88, 266), intArrayOf(92, 140, 176, 266)))
        g[135 * w + 50] = 0
        val p = Panels.detect(g, w, h, false)
        assertEquals(4, p.size)
        assertTrue(p[0].left < p[1].left && p[0].top < p[2].top)
    }
}
