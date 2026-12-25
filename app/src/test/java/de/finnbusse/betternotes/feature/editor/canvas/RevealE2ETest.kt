package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.feature.pdf.PdfLink
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.Collections

/** What is asked for comes to the reader, into the part of the window that is free, and lights up when it is there. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class RevealE2ETest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness
    private val c get() = h.controller
    private val vp get() = h.controller.viewport

    @After
    fun tearDown() {
        h.close()
        app.db.close()
    }

    private fun open(pages: Int, mode: ScrollMode = ScrollMode.VERTICAL) {
        app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Reveal", spec = PageSpec(595f, 842f, PaperTemplate.RULED, 0xFFFFFFFF.toInt()), scrollMode = mode)
                .also { d -> repeat(pages - 1) { app.pages.addPage(d.id) } }
        }
        h = CanvasHarness(app, doc.id)
        waitUntil(message = "laid out") { h.idle(); vp.layout.count == pages && vp.layout.mode == mode }
        // from here on frames come with the clock only, one every 16 ms
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        c.setContentPadding(0f, 76f, 0f, 84f)
        h.advance(200)
    }

    private fun rest(): Int {
        var frames = 0
        while (c.animator.isRunning) { h.advance(16); check(++frames < 400) }
        return frames
    }

    private fun onScreen(page: Int, r: RectF) = RectF(h.sx(r.left, page), h.sy(r.top, page), h.sx(r.right, page), h.sy(r.bottom, page))

    private fun free() = FloatArray(4).also { vp.freeArea(it) }.let { RectF(it[0], it[1], it[2], it[3]) }

    /** What the find panel does with a hit. */
    private fun find(page: Int, vararg at: RectF) {
        c.scrollToPage(page)
        c.flashRegions(h.slot(page).id, at.toList())
    }

    // ------------------------------------------------------------------ far away

    @Test
    fun onlyPagesThatAreSeenAreOpenedOnTheWayToAFarOne() {
        open(60)
        val opened = Collections.synchronizedSet(LinkedHashSet<String>())
        for (mode in listOf(ScrollMode.VERTICAL, ScrollMode.HORIZONTAL)) {
            if (mode != ScrollMode.VERTICAL) {
                runBlocking { app.library.setScrollMode(h.docId, mode) }
                waitUntil(message = "sideways") { h.advance(1); vp.layout.mode == mode }
            }
            for ((from, to) in listOf(2 to 54, 54 to 1)) {
                c.scrollToPage(from, animate = false)
                h.advance(200)
                c.scrollToPage(to, animate = false)
                val end = floatArrayOf(vp.tx, vp.ty)
                h.advance(200)
                c.scrollToPage(from, animate = false)
                waitUntil(message = "only the pages here are open") {
                    h.advance(1)
                    c.scrollToPage(from, animate = false) // pages that were still being opened are let go of with the next move
                    h.slot(from).engine != null && c.slots.none { it.loading || it.engine != null && it.index in to - 7..to + 7 }
                }
                opened.clear()
                c.beforeAcquire = { opened += it }
                c.scrollToPage(to)
                assertTrue("$mode: one sees it come", c.animator.isSeenMoving)
                val way = if (mode == ScrollMode.VERTICAL) end[1] - vp.ty else end[0] - vp.tx
                assertEquals("$mode: from the side it lies on", (to < from), (way > 0f))
                val frames = rest()
                assertTrue("$mode: $frames frames", frames in 8..60)
                assertEquals(end[0], vp.tx, 0.5f)
                assertEquals(end[1], vp.ty, 0.5f)
                assertEquals(to, c.currentPageIndex.value)
                h.advance(200)
                // those that were seen, and two on either side of them; several stand side by side in the window
                val most = if (mode == ScrollMode.VERTICAL) 6 else 10
                assertTrue("$mode, $from to $to: ${opened.size} pages opened", opened.size in 1..most)
                c.beforeAcquire = null
            }
        }
    }

    // ------------------------------------------------------------------ a hit

    @Test
    fun aHitEndsInTheFreePartOfTheWindow() {
        open(4)
        // the window alone; with a panel at the side; and with the keyboard up as well
        for ((right, keyboard) in listOf(0f to 0f, 420f to 0f, 420f to 330f)) {
            c.setContentPadding(0f, 76f, right, 84f + keyboard, keyboard)
            h.advance(400)
            for (zoom in listOf(1f, 2.5f)) for (y in listOf(4f, 120f, 400f, 818f)) for (x in listOf(20f, 480f)) {
                c.scrollToPage(0, animate = false)
                c.setZoom(zoom, animate = false)
                h.advance(50)
                val hit = RectF(x, y, x + 90f, y + 20f)
                find(2, hit)
                rest()
                val at = onScreen(2, hit)
                assertTrue("panel $right, keyboard $keyboard, zoom $zoom, ($x, $y): $at in ${free()}", free().apply { inset(-1f, -1f) }.contains(at))
                assertEquals("as large as before", zoom, vp.zoom, 0.01f)
                assertFalse(vp.isOutOfBounds())
            }
        }
    }

    @Test
    fun aHitDoesNotEndUnderAPanel() {
        open(4)
        val covers = CanvasCovers().also { h.view.ink.covers = it }
        val panel = CanvasCovers.Cover()
        val window = IntArray(2).also { h.view.getLocationInWindow(it) }
        /** Lays the panel for searching over the canvas. */
        fun cover(l: Float, t: Float, r: Float, b: Float) = covers.put(panel, window[0] + l, window[1] + t, window[0] + r, window[1] + b, 0f)
        c.setContentPadding(0f, 76f, 0f, 84f)
        h.advance(400)
        val w = h.view.width.toFloat()
        val out = RectF(w - 392f, 84f, w - 12f, 500f)
        cover(out.left, out.top, out.right, out.bottom)
        for (zoom in listOf(1f, 2.5f)) for (page in listOf(0, 2)) for (y in listOf(4f, 120f, 400f, 818f)) for (x in listOf(20f, 480f)) {
            if (page == 0 && y < 400f) continue // the beginning of a notebook cannot come further down
            c.scrollToPage(0, animate = false)
            c.setZoom(zoom, animate = false)
            h.advance(50)
            val hit = RectF(x, y, x + 90f, y + 20f)
            find(page, hit)
            rest()
            val at = onScreen(page, hit)
            assertTrue("zoom $zoom, page $page, ($x, $y): $at in ${free()}", free().apply { inset(-1f, -1f) }.contains(at))
            assertFalse("zoom $zoom, page $page, ($x, $y): $at beside $out", RectF.intersects(out, at))
            assertFalse(vp.isOutOfBounds())
        }
        // in the window, but under the panel: that is not in sight
        c.setZoom(2.5f, animate = false)
        c.scrollToPage(1, animate = false)
        h.advance(50)
        val under = RectF(c.toPageX(h.slot(1), out.centerX()), c.toPageY(h.slot(1), 300f), c.toPageX(h.slot(1), out.centerX() + 60f), c.toPageY(h.slot(1), 330f))
        find(1, under)
        rest()
        assertFalse(RectF.intersects(out, onScreen(1, under)))
        // a panel as wide as the window folds up when a hit is chosen: nothing makes room for it
        cover(12f, 84f, w - 12f, 500f)
        val was = vp.ty
        val here = RectF(c.toPageX(h.slot(1), 300f), c.toPageY(h.slot(1), 300f), c.toPageX(h.slot(1), 360f), c.toPageY(h.slot(1), 330f))
        c.flashRegions(h.slot(1).id, listOf(here))
        assertFalse(c.animator.isRunning)
        assertEquals(was, vp.ty, 0f)
    }

    @Test
    fun pagesThatAreTurnedStayInTheirPlaceForAHit() {
        open(5, ScrollMode.HORIZONTAL)
        find(3, RectF(20f, 700f, 110f, 720f))
        rest()
        assertEquals("in the middle", vp.focusX, h.sx(595f / 2f, 3), 1f)
    }

    @Test
    fun aHitThatIsInSightMovesNothing() {
        open(4)
        c.setZoom(2f, animate = false)
        h.advance(100)
        val was = floatArrayOf(vp.tx, vp.ty)
        val at = RectF(c.toPageX(h.slot(0), 500f), c.toPageY(h.slot(0), 400f), c.toPageX(h.slot(0), 600f), c.toPageY(h.slot(0), 430f))
        c.flashRegions(h.slot(0).id, listOf(at))
        assertFalse(c.animator.isRunning)
        assertEquals(was[0], vp.tx, 0f)
        assertEquals(was[1], vp.ty, 0f)
        assertTrue("it lights up at once", c.flashes.single().startMs > 0L)
    }

    @Test
    fun ofHitsTooFarApartTheFirstIsShown() {
        open(4)
        c.setZoom(2.5f, animate = false)
        h.advance(100)
        val first = RectF(60f, 300f, 160f, 320f)
        find(1, RectF(60f, 800f, 160f, 820f), first)
        rest()
        assertTrue(free().contains(onScreen(1, first)))
    }

    @Test
    fun aHitLightsUpWhenThePageHasArrived() {
        open(12)
        find(9, RectF(60f, 700f, 160f, 720f))
        val flash = c.flashes.single()
        var frames = 0
        while (c.animator.isSeenMoving) {
            assertEquals("still on the way", 0L, flash.startMs)
            h.advance(16)
            check(++frames < 200)
        }
        assertTrue("$frames frames", frames > 8)
        h.advance(16)
        assertTrue("arrived", flash.startMs > 0L)
        h.advance(CanvasInput.FLASH_MS - 100)
        assertEquals(1, c.flashes.size)
        h.advance(200)
        assertTrue("and goes", c.flashes.isEmpty())
    }

    @Test
    fun aPenStopsTheWayToAHit() {
        open(12)
        find(9, RectF(60f, 700f, 160f, 720f))
        h.advance(64)
        assertTrue(c.animator.isSeenMoving)
        h.press(500f, 400f, PointerKind.STYLUS)
        assertFalse(c.animator.isRunning)
        val ty = vp.ty
        for (i in 1..20) { h.advance(8); h.slide(500f + i * 5f, 400f) }
        assertEquals("nothing moves under the pen", ty, vp.ty, 0f)
        // a hit that is asked for now does not take the page from under the pen either
        find(2, RectF(60f, 700f, 160f, 720f))
        h.advance(100)
        assertEquals(ty, vp.ty, 0f)
        h.lift()
        h.advance(3_000)
        assertTrue(c.flashes.isEmpty())
    }

    // ------------------------------------------------------------------ a link in the document

    /** Page 1 has a link to page 9, which is tapped with [tool]; the page sets off when the tap is over. */
    private fun follow(tool: Tool, kind: PointerKind, fingerDraws: Boolean = false) {
        h.configure(settings = { it.copy(fingerDrawing = fingerDraws) }, tools = { it.copy(active = tool) })
        c.scrollToPage(1, animate = false)
        h.advance(1_000)
        waitUntil(message = "open") { h.advance(1); h.slot(1).engine != null }
        h.slot(1).links = listOf(PdfLink(RectF(60f, 60f, 260f, 90f), uri = null, targetPage = 9))
        h.press(h.sx(100f, 1), h.sy(75f, 1), kind)
        assertFalse(c.animator.isRunning)
        h.advance(40)
        h.lift()
        val case = "$tool with $kind"
        assertTrue("$case: on its way", c.animator.isRunning)
        rest()
        assertEquals("$case: there", 9, c.currentPageIndex.value)
        h.advance(1_000)
        assertEquals("$case: and there it stays", 9, c.currentPageIndex.value)
        assertFalse("$case: no dot", c.canUndo.value)
        assertFalse(vp.isOutOfBounds())
    }

    @Test
    fun aLinkThatIsTappedIsFollowed() {
        open(12)
        for (tool in listOf(Tool.PEN, Tool.LASSO, Tool.TEXT)) follow(tool, PointerKind.STYLUS)
        follow(Tool.PEN, PointerKind.FINGER, fingerDraws = true)
        follow(Tool.PEN, PointerKind.FINGER)
        follow(Tool.PAN, PointerKind.FINGER)
    }

    // ------------------------------------------------------------------ undo

    private fun write(x: Float, y: Float) {
        h.stroke(listOf(Pt(x, y), Pt(x + 150f, y + 60f)), screen = true)
        h.advance(200)
    }

    @Test
    fun undoShowsWhatItTakesBackWhenThatIsOutOfSight() {
        open(12)
        write(500f, 300f)
        val line = onScreen(0, RectF(0f, 0f, 1f, 1f)).let { RectF(c.toPageX(h.slot(0), 500f), c.toPageY(h.slot(0), 300f), c.toPageX(h.slot(0), 650f), c.toPageY(h.slot(0), 360f)) }
        // on the same page, but far down on it; and ten pages on
        for (away in listOf({ c.setZoom(3f, animate = false); c.scrollToPage(0, animate = false); vp.ty -= 1500f; c.onViewportChanged() }, { c.scrollToPage(10, animate = false) })) {
            away()
            h.advance(200)
            assertFalse(c.isNoticed(h.slot(0), line))
            for (step in listOf(c::undo, c::redo)) {
                step()
                val pulse = c.flashes.single()
                assertTrue(pulse.quiet)
                rest()
                assertTrue("in sight", free().contains(onScreen(0, line)))
                assertTrue("lit", pulse.startMs > 0L)
                h.advance(CanvasInput.PULSE_MS + 32)
                assertTrue("one quiet pulse", c.flashes.isEmpty())
                away()
                h.advance(200)
            }
        }
    }

    @Test
    fun whoeverWritesHasSeenItAndNothingRunsBesideThePen() {
        open(12)
        write(500f, 300f)
        for (quiet in listOf(true, false)) {
            c.scrollToPage(10, animate = false)
            h.advance(200)
            if (quiet) c.undo() else find(2, RectF(60f, 700f, 160f, 720f))
            rest()
            h.advance(32)
            assertTrue("lit", c.flashes.single().startMs > 0L)
            h.press(500f, 500f, PointerKind.STYLUS)
            for (i in 1..20) {
                h.slide(500f + i * 5f, 500f)
                assertFalse("no frames are asked for", c.input.overlayAnimating())
                assertFalse("the ink goes its quick way", c.input.drawsAboveInk)
                h.advance(8)
            }
            h.lift()
            h.advance(200)
            assertTrue(c.flashes.isEmpty())
        }
    }

    @Test
    fun undoDoesNotTakeThePageOutOfTheHand() {
        open(12)
        write(500f, 300f)
        c.scrollToPage(8, animate = false)
        h.advance(500)
        h.press(500f, 300f)
        for (i in 1..6) { h.advance(16); h.slide(500f, 300f + i * 10f) }
        val way = vp.ty
        c.undo()
        assertEquals("done", 0, h.count(NativeEngine.KIND_STROKE))
        for (i in 7..20) { h.advance(16); h.slide(500f, 300f + i * 10f) }
        assertEquals("the page follows the finger and nothing else", way + 140f, vp.ty, 0.5f)
        h.lift()
        h.settle()
        assertEquals(8, c.currentPageIndex.value)
        assertTrue(c.flashes.isEmpty())
    }

    @Test
    fun undoInSightIsStill() {
        open(3)
        write(500f, 300f)
        val was = floatArrayOf(vp.scale, vp.tx, vp.ty)
        for (step in listOf(c::undo, c::redo, c::undo)) {
            step()
            assertFalse(c.animator.isRunning)
            assertTrue(c.flashes.isEmpty())
            h.advance(100)
        }
        assertTrue(was.contentEquals(floatArrayOf(vp.scale, vp.tx, vp.ty)))
    }

    // ------------------------------------------------------------------ animations switched off

    @Test
    fun withoutMotionItIsThereAtOnceAndLitSteadily() {
        open(12)
        c.motionAllowed = { false }
        val hit = RectF(60f, 700f, 160f, 720f)
        find(9, hit)
        assertFalse(c.animator.isRunning)
        assertTrue(free().contains(onScreen(9, hit)))
        assertTrue(c.flashes.single().startMs > 0L)
        val x = onScreen(9, hit).centerX().toInt()
        val y = (onScreen(9, hit).top + 6f).toInt()
        val looks = HashSet<Int>()
        repeat(10) { h.advance(100); looks += h.renderOverlay().getPixel(x, y) }
        assertEquals("steadily", 1, looks.size)
        assertTrue("lit", looks.single() ushr 24 > 0)
        h.advance(300)
        assertTrue(c.flashes.isEmpty())
    }
}
