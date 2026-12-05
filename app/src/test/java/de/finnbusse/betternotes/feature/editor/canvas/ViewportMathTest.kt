package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.core.model.ScrollMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ViewportMathTest {
    private fun vertical(n: Int = 5): PageLayout =
        PageLayout.build(FloatArray(n) { 600f }, FloatArray(n) { 800f }, ScrollMode.VERTICAL, gap = 20f)

    private fun viewport(layout: PageLayout = vertical()): Viewport = Viewport(density = 1f).apply {
        setSize(1000, 800)
        setLayout(layout)
        place(baseScale, 0f, 400f, width / 2f, height / 2f)
    }

    @Test
    fun verticalLayoutStacksPagesCentred() {
        val l = vertical(3)
        assertEquals(-300f, l.left(0), 0f)
        assertEquals(0f, l.top(0), 0f)
        assertEquals(820f, l.top(1), 0f)
        assertEquals(1640f, l.top(2), 0f)
        assertEquals(2440f, l.boundsBottom, 0f)
    }

    @Test
    fun nearestAndPageAtHandleGaps() {
        val l = vertical(3)
        assertEquals(0, l.pageAt(0f, 100f))
        assertEquals(-1, l.pageAt(0f, 805f)) // in the gap
        assertEquals(0, l.nearest(0f, 805f))
        assertEquals(1, l.nearest(0f, 815f))
        assertEquals(2, l.nearest(0f, 99999f))
        assertEquals(0, l.nearest(0f, -500f))
        assertEquals(-1, l.pageAt(400f, 100f)) // right of the page
    }

    @Test
    fun visibleRangeTrimsPagesOutside() {
        val l = vertical(10)
        val out = IntArray(2)
        l.visibleRange(-500f, 900f, 500f, 2500f, out)
        assertEquals(1, out[0])
        assertEquals(3, out[1])
        l.visibleRange(-500f, 805f, 500f, 815f, out) // only the gap
        assertTrue(out[0] > out[1])
    }

    @Test
    fun horizontalLayoutPlacesPagesSideBySide() {
        val l = PageLayout.build(floatArrayOf(600f, 800f), floatArrayOf(800f, 600f), ScrollMode.HORIZONTAL, gap = 10f)
        assertEquals(0f, l.left(0), 0f)
        assertEquals(610f, l.left(1), 0f)
        assertEquals(-400f, l.top(0), 0f)
        assertEquals(-300f, l.top(1), 0f)
        assertEquals(1, l.nearest(700f, 0f))
    }

    @Test
    fun baseScaleFitsPageWidth() {
        val vp = viewport()
        // 1000 px minus 2 * 12 px margin over 600 pt
        assertEquals(976f / 600f, vp.baseScale, 1e-4f)
        assertEquals(1f, vp.zoom, 1e-4f)
    }

    @Test
    fun zoomKeepsFocalPointFixed() {
        val vp = viewport()
        val dx = vp.docX(300f)
        val dy = vp.docY(200f)
        vp.zoomTo(vp.scale * 2.5f, 300f, 200f)
        assertEquals(300f, vp.screenX(dx), 1e-3f)
        assertEquals(200f, vp.screenY(dy), 1e-3f)
    }

    @Test
    fun narrowContentIsCentredHorizontally() {
        val vp = viewport()
        vp.zoomTo(vp.baseScale * 0.5f, 500f, 400f)
        val r = FloatArray(2)
        vp.txRange(vp.scale, r)
        assertEquals(r[0], r[1], 1e-3f)
        // centre of the column lands at the centre of the viewport
        assertEquals(500f, r[0], 1e-3f)
    }

    @Test
    fun panResistsOutsideRange() {
        val vp = viewport()
        val r = FloatArray(2)
        vp.tyRange(vp.scale, r)
        vp.ty = r[1]
        vp.panBy(0f, 100f)
        val moved = vp.ty - r[1]
        assertTrue("resisted move $moved", moved in 1f..60f)
        assertTrue(vp.isOutOfBounds())
    }

    @Test
    fun springBackReturnsIntoRange() {
        val vp = viewport()
        val r = FloatArray(2)
        vp.tyRange(vp.scale, r)
        vp.ty = r[1] + 300f
        val anim = ViewportAnimator(vp)
        anim.springBack(vp.focusX, vp.focusY)
        var t = 0f
        while (anim.step(1f / 120f) && t < 5f) t += 1f / 120f
        assertFalse(anim.isRunning)
        assertFalse(vp.isOutOfBounds())
        assertTrue("settles quickly ($t s)", t < 1.5f)
    }

    @Test
    fun springBackFromOverZoomClampsScale() {
        val vp = viewport()
        vp.zoomTo(vp.maxScale * 1.6f, 500f, 400f)
        val anim = ViewportAnimator(vp)
        anim.springBack(500f, 400f)
        repeat(600) { anim.step(1f / 120f) }
        assertEquals(vp.maxScale, vp.scale, vp.maxScale * 1e-3f)
    }

    @Test
    fun flingDecaysAndStops() {
        val vp = viewport(vertical(50))
        val anim = ViewportAnimator(vp)
        val start = vp.ty
        anim.fling(0f, -3000f)
        var steps = 0
        while (anim.step(1f / 120f) && steps < 2000) steps++
        assertFalse(anim.isRunning)
        val travelled = start - vp.ty
        // analytic distance of exponential decay: v / friction (minus the cut-off tail)
        assertEquals(3000f / ViewportAnimator.FRICTION, travelled, 40f)
    }

    @Test
    fun animateToReachesTarget() {
        val vp = viewport(vertical(20))
        val anim = ViewportAnimator(vp)
        anim.animateTo(vp.baseScale * 2f, 0f, 5000f, vp.focusX, vp.focusY)
        repeat(600) { anim.step(1f / 120f) }
        assertEquals(vp.baseScale * 2f, vp.scale, 1e-3f)
        assertEquals(5000f, vp.docY(vp.focusY), 0.5f)
    }

    @Test
    fun horizontalFlingSnapsToNeighbourPage() {
        val layout = PageLayout.build(FloatArray(5) { 600f }, FloatArray(5) { 800f }, ScrollMode.HORIZONTAL)
        val vp = Viewport(1f).apply { setSize(1000, 800); setLayout(layout) }
        val target = FloatArray(3)
        vp.pageTarget(2, target)
        vp.place(target[0], target[1], target[2], vp.focusX, vp.focusY)
        val anim = ViewportAnimator(vp).apply { snapPages = true }
        anim.fling(-2500f, 0f) // swipe left → next page
        repeat(900) { anim.step(1f / 120f) }
        assertEquals(3, vp.centerPage())
        assertEquals(layout.centerX(3), vp.docX(vp.focusX), 0.5f)
    }

    @Test
    fun horizontalPagingCanCentreTheFirstAndLastPage() {
        val layout = PageLayout.build(FloatArray(4) { 595f }, FloatArray(4) { 842f }, ScrollMode.HORIZONTAL)
        val vp = Viewport(1f).apply { setSize(1280, 800); setLayout(layout) }
        val target = FloatArray(3)
        for (i in listOf(0, 3)) {
            vp.pageTarget(i, target)
            vp.place(target[0], target[1], target[2], vp.focusX, vp.focusY)
            assertFalse("page $i centred is in range", vp.isOutOfBounds())
            vp.clampNow()
            assertEquals(layout.centerX(i), vp.docX(vp.focusX), 0.5f)
            assertEquals(i, vp.centerPage())
        }
    }

    @Test
    fun infiniteLayoutHasNoBounds() {
        val vp = Viewport(2f).apply { setSize(800, 600); setLayout(PageLayout.infinite()) }
        vp.place(vp.baseScale, 0f, 0f, 400f, 300f)
        vp.panBy(10000f, -5000f)
        assertFalse(vp.isOutOfBounds())
        assertEquals(2f, vp.baseScale, 0f)
    }

    @Test
    fun tileKeysRoundTripIncludingNegativeCoordinates() {
        for ((slot, layer, level, col, row) in listOf(
            listOf(1, 0, 0, 0, 0), listOf(65000, 2, -7, -1234, 98765), listOf(42, 1, 12, 500000, -500000),
        )) {
            val k = TileGrid.key(slot, layer, level, col, row)
            assertEquals(slot, TileGrid.slotOf(k))
            assertEquals(layer, TileGrid.layerOf(k))
            assertEquals(level, TileGrid.levelOf(k))
            assertEquals(col, TileGrid.colOf(k))
            assertEquals(row, TileGrid.rowOf(k))
        }
    }

    @Test
    fun levelNeverMagnifiesTiles() {
        for (s in listOf(0.1f, 0.5f, 1f, 1.3f, 1.42f, 2f, 3.7f, 8f, 20f)) {
            val level = TileGrid.levelFor(s)
            assertTrue("scale $s level ${TileGrid.levelScale(level)}", TileGrid.levelScale(level) >= s * 0.999f)
            assertTrue(TileGrid.levelScale(level) < s * 1.42f)
        }
        assertEquals(0, TileGrid.levelFor(1f))
        assertEquals(2, TileGrid.levelFor(2f))
    }

    @Test
    fun tileRangeClipsToPage() {
        val out = IntArray(4)
        // level 0: 512 pt tiles; page 600 x 800
        TileGrid.range(0, -100f, -100f, 2000f, 2000f, 600f, 800f, out)
        assertEquals(listOf(0, 0, 1, 1), out.toList())
        TileGrid.range(0, 0f, 0f, 512f, 512f, 600f, 800f, out)
        assertEquals(listOf(0, 0, 0, 0), out.toList())
        // infinite page: negative tiles
        TileGrid.range(0, -600f, -10f, -1f, 10f, 0f, 0f, out)
        assertEquals(listOf(-2, -1, -1, 0), out.toList())
        TileGrid.range(0, 700f, 0f, 900f, 100f, 600f, 800f, out)
        assertTrue(out[0] > out[2])
    }

    @Test
    fun dirtyRectMapsToIntersectingTiles() {
        val k = TileGrid.key(3, 0, 2, 1, 1) // level 2: scale 2, tiles of 256 pt
        assertTrue(TileGrid.intersects(k, 300f, 300f, 310f, 310f))
        assertFalse(TileGrid.intersects(k, 0f, 0f, 255f, 255f))
        assertFalse(TileGrid.intersects(k, 512f, 300f, 600f, 400f))
        assertEquals(256f, TileGrid.originX(k), 0f)
    }

    @Test
    fun affineConcatAndInvert() {
        val r = Affine.rotate(0.7f, 10f, 20f)
        val s = Affine.scale(2f, 3f, 5f, 5f)
        val m = Affine.concat(r, s)
        val inv = FloatArray(6)
        assertTrue(Affine.invert(m, inv))
        val x = Affine.mapX(m, 3f, 4f)
        val y = Affine.mapY(m, 3f, 4f)
        assertEquals(3f, Affine.mapX(inv, x, y), 1e-4f)
        assertEquals(4f, Affine.mapY(inv, x, y), 1e-4f)
        // rotation keeps its pivot
        assertEquals(10f, Affine.mapX(r, 10f, 20f), 1e-4f)
        assertEquals(0.7f, Affine.rotation(r), 1e-5f)
        assertTrue(abs(Affine.meanScale(s) - kotlin.math.sqrt(6f)) < 1e-5f)
    }
}
