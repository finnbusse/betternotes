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

    private fun paged(n: Int = 6): Viewport {
        val layout = PageLayout.build(FloatArray(n) { 600f }, FloatArray(n) { 800f }, ScrollMode.HORIZONTAL)
        return Viewport(1f).apply { setSize(700, 1000); setLayout(layout) }
    }

    private fun Viewport.show(page: Int) {
        val t = FloatArray(3)
        pageTarget(page, t)
        place(t[0], t[1], t[2], focusX, focusY)
    }

    private fun ViewportAnimator.run(seconds: Float = 8f) {
        var t = 0f
        while (step(1f / 120f) && t < seconds) t += 1f / 120f
        assertFalse("comes to rest", isRunning)
    }

    @Test
    fun aFlickTurnsOnePageAndLettingGoSlowlyGoesToTheNearest() {
        val vp = paged()
        val anim = ViewportAnimator(vp).apply { snapPages = true }
        fun turned(from: Int, drag: Float, speed: Float): Int {
            vp.show(from)
            anim.hold()
            vp.tx += drag
            anim.fling(speed, 0f)
            anim.run()
            assertFalse(anim.isBetweenPages())
            return vp.centerPage()
        }
        for (drag in listOf(-20f, -60f, -250f, -400f)) for (speed in listOf(-400f, -800f, -1500f, -9000f)) {
            assertEquals("$drag px at $speed", 3, turned(2, drag, speed))
            assertEquals("back: $drag px at $speed", 1, turned(2, -drag, -speed))
        }
        assertEquals("slow, less than half", 2, turned(2, -250f, -390f))
        assertEquals("slow, more than half", 3, turned(2, -400f, -390f))
        assertEquals("never two", 3, turned(2, -1200f, 0f))
        assertEquals("pulled and flicked back", 2, turned(2, -250f, 900f))
        assertEquals("the first page", 0, turned(0, 40f, 3000f))
        assertEquals("the last page", 5, turned(5, -40f, -3000f))
    }

    @Test
    fun aFlickDuringATurnCountsFromThePageItGoesTo() {
        val vp = paged()
        val anim = ViewportAnimator(vp).apply { snapPages = true }
        vp.show(1)
        anim.hold(); vp.tx -= 30f; anim.fling(-1200f, 0f)
        repeat(6) { anim.step(1f / 120f) }
        assertEquals("still nearer to the page it left", 1, vp.centerPage())
        assertTrue(anim.isBetweenPages())
        anim.hold(); vp.tx -= 30f; anim.fling(-1200f, 0f)
        anim.run()
        assertEquals(3, vp.centerPage())
        // held and let go without moving it: it goes on where it was going
        anim.hold(); vp.tx -= 30f; anim.fling(-1200f, 0f)
        repeat(3) { anim.step(1f / 120f) }
        anim.hold(); anim.fling(0f, 0f)
        anim.run()
        assertEquals(4, vp.centerPage())
    }

    @Test
    fun aGlideGoesOnWhenThePageMeetsItsSide() {
        val vp = viewport(vertical(50))
        vp.place(vp.baseScale * 2f, 0f, 20_000f, vp.focusX, vp.focusY)
        val r = FloatArray(2)
        vp.txRange(vp.scale, r)
        vp.tx = r[1] - 60f
        val alone = viewport(vertical(50)).apply { place(vp.scale, 0f, 20_000f, focusX, focusY) }
        val anim = ViewportAnimator(vp)
        val straight = ViewportAnimator(alone)
        val start = vp.ty
        alone.ty = vp.ty
        anim.fling(375f, -3000f)
        straight.fling(0f, -3000f)
        var out = 0f
        while (anim.isRunning || straight.isRunning) {
            anim.step(1f / 120f); straight.step(1f / 120f)
            assertEquals("the side changes nothing about the way down", alone.ty, vp.ty, 0.01f)
            out = maxOf(out, vp.tx - r[1])
        }
        assertEquals(3000f / ViewportAnimator.FRICTION, start - vp.ty, 40f)
        assertEquals("home at the side", r[1], vp.tx, 0.01f)
        assertTrue("it gives a little ($out px)", out in 0.5f..20f)
    }

    @Test
    fun aPageAsWideAsTheWindowNeverGlidesSideways() {
        val vp = viewport(vertical(50))
        val middle = vp.tx
        val anim = ViewportAnimator(vp)
        anim.fling(900f, 0f)
        var out = 0f
        while (anim.step(1f / 120f)) out = maxOf(out, abs(vp.tx - middle))
        assertTrue("$out px", out in 1f..20f)
        assertEquals(middle, vp.tx, 0.01f)
    }

    @Test
    fun aDragStaysOnItsAxisWhenThePageHasNowhereElseToGo() {
        val vp = viewport(vertical(50))
        val lock = DragLock(vp)
        // up, not quite straight
        lock.begin(3f, -11f)
        assertTrue(lock.holdsX); assertFalse(lock.holdsY)
        repeat(10) { lock.move(2f, -20f) }
        assertTrue("23 px across", lock.holdsX)
        lock.move(1f, 0f)
        assertFalse("24 px are meant", lock.holdsX)
        // slanted from the beginning
        lock.begin(8f, -11f)
        assertFalse(lock.holdsX)
        // a caught page: it is seen when the finger has gone a little
        lock.begin(0f, 0f)
        lock.move(1f, 1f)
        assertTrue(lock.holdsX)
        lock.move(4f, 1f)
        assertFalse(lock.holdsX)
        // zoomed in there is somewhere to go
        vp.place(vp.baseScale * 2f, 0f, 5_000f, vp.focusX, vp.focusY)
        lock.begin(1f, -11f)
        assertFalse(lock.holdsX)
        // sideways through pages that fit
        val pages = paged().apply { show(2) }
        DragLock(pages).run {
            begin(-11f, 2f)
            assertTrue(holdsY); assertFalse(holdsX)
        }
    }

    /** No move arrives somewhere and slides back: its end is known when it begins. */
    @Test
    fun aMoveEndsWhereThePageCanRest() {
        val layout = PageLayout.build(FloatArray(4) { 842f }, FloatArray(4) { 595f }, ScrollMode.VERTICAL)
        for (to in listOf(1f, 1f / 3f)) {
            val vp = Viewport(1f).apply { setSize(800, 1280); setLayout(layout); padTop = 76f; padBottom = 84f }
            val anim = ViewportAnimator(vp)
            // from the first page, or zoomed in at the end of the last one
            if (to < 1f) vp.place(vp.baseScale * 3f, 0f, layout.bottom(3), vp.focusX, vp.focusY) else vp.show(0)
            vp.clampNow()
            val t = FloatArray(3)
            vp.pageTarget(3, t)
            anim.animateTo(t[0], t[1], t[2], vp.focusX, vp.focusY)
            var last = Float.NaN
            var turnedBack = 0f
            while (anim.step(1f / 120f)) {
                if (!last.isNaN() && to == 1f) turnedBack = maxOf(turnedBack, vp.ty - last)
                last = vp.ty
            }
            assertFalse("at rest", vp.isOutOfBounds())
            assertTrue("goes there and stays ($turnedBack px back)", turnedBack < 1f)
            assertEquals(vp.baseScale, vp.scale, 1e-4f)
        }
    }

    @Test
    fun aMoveTakesOverTheSpeedOfTheOneBefore() {
        for (zoom in listOf(1f, 2f)) {
            val vp = viewport(vertical(50))
            val anim = ViewportAnimator(vp)
            anim.fling(0f, -3000f)
            repeat(12) { anim.step(1f / 120f) }
            var before = vp.docY(vp.focusY)
            anim.step(1f / 240f)
            val speed = (vp.docY(vp.focusY) - before) * 240f
            anim.animateTo(vp.scale * zoom, 0f, vp.docY(vp.focusY) + 60f, vp.focusX, vp.focusY)
            before = vp.docY(vp.focusY)
            anim.step(1f / 960f)
            var now = (vp.docY(vp.focusY) - before) * 960f
            assertEquals("a glide, then a move to zoom $zoom", speed, now, speed * 0.12f)
            // and again on the way, about another point
            repeat(8) { anim.step(1f / 120f) }
            before = vp.docY(300f)
            anim.step(1f / 960f)
            val here = (vp.docY(300f) - before) * 960f
            anim.animateTo(vp.scale * 1.2f, vp.docX(100f), vp.docY(300f) + 60f, 100f, 300f)
            before = vp.docY(300f)
            anim.step(1f / 960f)
            now = (vp.docY(300f) - before) * 960f
            assertEquals("a move, then another", here, now, abs(here) * 0.12f)
        }
    }

    @Test
    fun aMoveGoesOnToTheSamePlaceWhenTheWindowChanges() {
        for (zoom in listOf(1f, 2f)) {
            val vp = viewport(vertical(50))
            val anim = ViewportAnimator(vp)
            anim.animateTo(vp.baseScale * zoom, 0f, 9000f, vp.focusX, vp.focusY)
            repeat(10) { anim.step(1f / 120f) }
            // a panel takes 300 px at the side: the page is made to fit what is left
            val was = vp.zoom
            val x = vp.docX(vp.focusX)
            val y = vp.docY(vp.focusY)
            vp.padRight = 300f
            vp.place(vp.baseScale * was, x, y, vp.focusX, vp.focusY)
            anim.onPlaced()
            assertEquals("no jump", y, vp.docY(vp.focusY), 0.5f)
            anim.run()
            assertEquals(vp.baseScale * zoom, vp.scale, 1e-3f)
            assertEquals(9000f, vp.docY(vp.focusY), 1f)
            assertFalse(vp.isOutOfBounds())
        }
    }

    /** With animations switched off every way in ends at the same place, at once. */
    @Test
    fun withoutMotionEverythingIsAtItsEndAtOnce() {
        val ways = listOf<Pair<String, (Viewport, ViewportAnimator) -> Unit>>(
            "a jump" to { vp, a -> a.animateTo(vp.scale, 0f, 5000f, vp.focusX, vp.focusY) },
            "a zoom" to { _, a -> a.animateTo(3f, 40f, 700f, 320f, 210f) },
            "beyond the end" to { vp, a -> a.animateTo(vp.scale, 0f, 1e6f, vp.focusX, vp.focusY) },
            "back from beyond the top" to { vp, a -> vp.ty = 900f; a.springBack(vp.focusX, vp.focusY) },
            "back from too near" to { vp, a -> vp.zoomTo(vp.maxScale * 1.4f, 500f, 400f); a.springBack(500f, 400f) },
            "let go beyond the top" to { vp, a -> vp.ty = 900f; a.fling(0f, 0f) },
        )
        for ((name, way) in ways) {
            fun end(motion: Boolean): Viewport {
                val vp = viewport(vertical(20))
                val anim = ViewportAnimator(vp) { motion }
                way(vp, anim)
                if (motion) anim.run() else assertFalse("$name: nothing moves", anim.isRunning)
                return vp
            }
            val with = end(true)
            val without = end(false)
            assertEquals(name, with.scale, without.scale, with.scale * 1e-3f)
            assertEquals(name, with.docX(500f), without.docX(500f), 0.5f)
            assertEquals(name, with.docY(400f), without.docY(400f), 0.5f)
            assertFalse(name, without.isOutOfBounds())
        }
        // letting go while pages lie side by side
        for (speed in listOf(0f, -900f, 900f)) {
            fun end(motion: Boolean): Float {
                val vp = paged().apply { show(2) }
                val anim = ViewportAnimator(vp) { motion }.apply { snapPages = true }
                anim.hold(); vp.tx -= 40f; anim.fling(speed, 0f)
                if (motion) anim.run() else assertFalse(anim.isRunning)
                return vp.tx
            }
            assertEquals("$speed px/s", end(true), end(false), 0.5f)
        }
        // nothing glides on
        val vp = viewport(vertical(20))
        val at = vp.ty
        ViewportAnimator(vp) { false }.run { fling(0f, -4000f); assertFalse(isRunning) }
        assertEquals(at, vp.ty, 0f)
    }

    @Test
    fun theKeyboardCoversAPageAndMakesItNoSmaller() {
        for (mode in ScrollMode.entries) {
            val layout = PageLayout.build(FloatArray(3) { 595f }, FloatArray(3) { 842f }, mode)
            val vp = Viewport(1f).apply { setSize(800, 1280); setLayout(layout); padTop = 76f; padBottom = 84f }
            val anim = ViewportAnimator(vp)
            vp.show(1)
            val (scale, ty) = vp.scale to vp.ty
            vp.padBottom = 484f; vp.padKeyboard = 400f
            assertEquals("$mode", scale, vp.baseScale, 0f)
            assertFalse("$mode: it stays where it is", vp.isOutOfBounds())
            // what the keyboard covers can be pushed up
            val r = FloatArray(2)
            vp.tyRange(vp.scale, r)
            assertTrue("$mode: ${r[0]}", vp.screenY(layout.bottom(1)) - (ty - r[0]) <= 1280f - 484f)
            // turning the page brings the next one to the same height
            anim.snapPages = mode == ScrollMode.HORIZONTAL
            if (anim.snapPages) {
                anim.hold(); vp.tx -= 40f; anim.fling(-900f, 0f)
                anim.run()
                assertEquals(2, vp.centerPage())
                assertEquals(ty, vp.ty, 0.5f)
            }
            // a move towards text the keyboard is about to cover does not wait for it
            vp.padBottom = 84f; vp.padKeyboard = 0f; vp.keyboardDue = 400f
            val t = FloatArray(2)
            vp.clampTarget(vp.scale, 0f, layout.bottom(2), 0f, 1280f - 484f - 12f, t)
            assertEquals(layout.bottom(2), t[1], 0.5f)
        }
    }

    @Test
    fun aPageCanBePushedOutFromUnderWhatLiesOverIt() {
        val vp = viewport()
        val scale = vp.scale
        val x = FloatArray(2)
        val y = FloatArray(2)
        vp.txRange(scale, x)
        vp.tyRange(scale, y)
        assertEquals("as wide as the window it does not move sideways", x[0], x[1], 0f)
        val centred = x[0]
        val end = y[0]
        val top = y[1]
        vp.coverRight = 400f
        vp.coverBottom = 300f
        assertEquals("nothing gets smaller for it", scale, vp.baseScale, 0f)
        vp.txRange(scale, x)
        vp.tyRange(scale, y)
        assertEquals("its right edge ends beside it", 1000f - 400f - 12f, 300f * scale + x[0], 0.01f)
        assertEquals("and the last one ends above it", 800f - 300f - 12f, vp.layout.boundsBottom * scale + y[0], 0.01f)
        assertEquals("to the other sides there is no more room than before", listOf(centred, top), listOf(x[1], y[1]))
        vp.tx = x[0]
        vp.ty = y[0]
        assertFalse(vp.isOutOfBounds())
        // it is gone
        vp.coverRight = 0f
        vp.coverBottom = 0f
        assertTrue(vp.isOutOfBounds())
        vp.clampNow()
        assertEquals(listOf(centred, end), listOf(vp.tx, vp.ty))
    }

    /** As the page beside the formula keyboard does: smaller, and lower than its place at the upper edge. */
    @Test
    fun aPageMayStayWhereItWasLedUntilItIsHeldBack() {
        val vp = viewport()
        val middle = vp.tx
        val scale = vp.scale * 0.8f
        vp.letReach(scale, 40f, 90f)
        vp.scale = scale
        vp.tx = 40f
        vp.ty = 90f
        assertFalse("to the left and further down", vp.isOutOfBounds())
        vp.letReach(scale, 420f, -900f)
        vp.tx = 420f
        vp.ty = -900f
        assertFalse("to the right and further up", vp.isOutOfBounds())
        vp.ty = 200f
        assertTrue("no further than it was led", vp.isOutOfBounds())
        vp.holdBack()
        vp.scale = scale / 0.8f
        vp.clampNow()
        val reach = FloatArray(2).also { vp.tyRange(vp.scale, it) }
        assertEquals("and back to where a page lies", listOf(middle, reach[1]), listOf(vp.tx, vp.ty))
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
