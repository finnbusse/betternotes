package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The real canvas and engine across pages, zoom levels, page release/reload, horizontal paging,
 * the infinite whiteboard and view size changes; and input on pages that are still loading.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class CanvasNavigationE2ETest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
        h = CanvasHarness(app, newNotebook(app).id)
    }

    @After
    fun tearDown() {
        h.close()
        app.db.close()
    }

    // ------------------------------------------------------------------ helpers

    private val black = 0xFF1F1F1F.toInt()

    private fun tools(t: (ToolState) -> ToolState) {
        h.controller.updateTools(t)
        h.idle()
    }

    /** Closes the default document and opens [doc] (pages and content prepared by [prepare] first). */
    private fun open(doc: DocumentEntity, prepare: (List<String>) -> Unit = {}) {
        h.close()
        val ids = runBlocking { app.pages.getPages(doc.id).map { it.id } }
        prepare(ids)
        h = CanvasHarness(app, doc.id)
    }

    private fun notebook(pages: Int, mode: ScrollMode = ScrollMode.VERTICAL): DocumentEntity = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Long", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, 0xFFFFFFFF.toInt()), scrollMode = mode)
        repeat(pages - 1) { app.pages.addPage(doc.id) }
        doc
    }

    private fun bounds(index: Int): FloatArray = FloatArray(4).also {
        assertTrue("page $index has content", NativeEngine.pageContentBounds(h.slot(index).engine!!.handle, it))
    }

    private fun selBounds(index: Int = 0): FloatArray =
        FloatArray(4).also { assertTrue(NativeEngine.selectionBounds(h.slot(index).engine!!.handle, it) != 0) }

    private fun boxes(): List<BoxItem> = BoxItem.parse(NativeEngine.elementsJson(h.handle, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT))

    private fun waitLoaded(index: Int) = waitUntil(message = "page $index loaded") { h.slot(index).engine != null }

    /** Page-local y range of page [index] currently on screen. */
    private fun visibleY(index: Int): Pair<Float, Float> {
        val ps = h.slot(index)
        val t = h.controller.toPageY(ps, 0f).coerceAtLeast(0f)
        val b = h.controller.toPageY(ps, h.view.height.toFloat()).coerceAtMost(ps.entity.height)
        return t to b
    }

    private fun notPaper(c: Int) = Color.alpha(c) > 200 && (Color.red(c) < 200 || Color.green(c) < 200 || Color.blue(c) < 200)

    private fun lassoRect(l: Float, t: Float, r: Float, b: Float, index: Int = 0) {
        tools { it.copy(active = Tool.LASSO, lassoMode = LassoMode.FREEFORM) }
        h.stroke(trace(l, t, r, t, r, b, l, b, l, t, step = 4f), index = index)
    }

    // ------------------------------------------------------------------ F4: input on a page that is still loading

    @Test
    fun inputOnAPageStillLoadingIsBufferedAndReplayedWhenItOpens() {
        val doc = notebook(8)
        open(doc) { ids ->
            // existing ink on page 7: a line to erase and a short one to lasso
            RealInk.fill(app, doc.id, ids[6]) {
                RealInk.line(it, NativeEngine.BRUSH_BALLPOINT, black, 2f, 100f, 300f, 400f, 300f)
                RealInk.line(it, NativeEngine.BRUSH_BALLPOINT, black, 2f, 100f, 100f, 200f, 100f)
            }
        }
        val gate = CountDownLatch(1)
        try {
            // storage is slow: pages opened from now on wait for the gate
            h.controller.beforeAcquire = { gate.await(20, TimeUnit.SECONDS) }
            h.controller.scrollToPage(6, animate = false)
            assertNull(h.slot(6).engine)
            assertTrue(h.slot(6).loading)
            assertTrue("written area on screen", visibleY(6).second > 330f)

            // the user writes at once: the stroke is shown while the pen is down and after it lifted
            var wet = 0
            h.stroke(trace(120f, 200f, 420f, 220f), index = 6) {
                wet = h.countPixels(h.renderOverlay(), 110f, 190f, 430f, 230f, index = 6) { isVisible(it) }
            }
            assertTrue("wet ink while the page loads ($wet px)", wet > 100)
            assertTrue("still shown after lifting", h.countPixels(h.renderOverlay(), 110f, 190f, 430f, 230f, index = 6) { isVisible(it) } > 100)
            // erase the existing long line and lasso the short one, all before the page is open
            tools { it.copy(active = Tool.ERASER, eraserMode = EraserMode.STROKE) }
            h.stroke(trace(250f, 280f, 250f, 320f), index = 6)
            lassoRect(80f, 80f, 220f, 125f, index = 6)
            assertNull("the page is still loading", h.slot(6).engine)

            gate.countDown()
            waitLoaded(6)
            h.idle()
            val handle = h.slot(6).engine!!.handle
            // the new stroke and the short line; the long line was erased
            assertEquals(2, NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE))
            val sel = h.controller.selection.value
            assertNotNull("the lasso selected the short line", sel)
            assertEquals(1, sel!!.count)
            val sb = selBounds(6)
            assertEquals(100f, sb[0], 3f)
            assertEquals(200f, sb[2], 3f)
            h.controller.clearSelection()
            val b = FloatArray(4)
            NativeEngine.pageContentBounds(handle, b)
            assertEquals(100f, b[0], 3f)
            assertEquals(420f, b[2], 3f)
            assertEquals(222f, b[3], 4f)
            // the replayed stroke is in the tiles where it was drawn
            val bmp = h.renderPages().also { saveForInspection(it, "loading_page") }
            assertTrue(h.countPixels(bmp, 130f, 195f, 410f, 225f, index = 6) { isDark(it) } > 100)
            assertEquals(0, h.countPixels(bmp, 110f, 295f, 240f, 305f, index = 6) { isDark(it) })

            // both actions are undo steps of the session
            h.controller.undo()
            assertEquals(3, NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE))
            h.controller.undo()
            assertEquals(2, NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE))
            assertFalse(h.controller.canUndo.value)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun aStrokeStillBeingWrittenContinuesLiveWhenThePageOpens() {
        val doc = notebook(8)
        open(doc)
        val gate = CountDownLatch(1)
        try {
            h.controller.beforeAcquire = { gate.await(20, TimeUnit.SECONDS) }
            h.controller.scrollToPage(5, animate = false)
            assertNull(h.slot(5).engine)
            // the page opens while the pen is still down
            h.stroke(trace(100f, 150f, 300f, 150f, 300f, 250f), index = 5, during = {
                gate.countDown()
                waitLoaded(5)
            })
            val handle = h.slot(5).engine!!.handle
            assertEquals(1, NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE))
            val b = bounds(5)
            assertEquals(100f, b[0], 3f)
            assertEquals(150f, b[1], 3f)
            assertEquals(300f, b[2], 3f)
            assertEquals(250f, b[3], 3f)
            assertTrue(h.countPixels(h.renderPages(), 120f, 145f, 290f, 155f, index = 5) { isDark(it) } > 100)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun aPageThatCannotBeOpenedTellsTheUserInsteadOfDroppingInputSilently() {
        val doc = notebook(8)
        open(doc)
        val events = mutableListOf<EditorEvent>()
        h.controller.scope.launch { h.controller.events.collect { events += it } }
        val gate = CountDownLatch(1)
        try {
            h.controller.beforeAcquire = { gate.await(20, TimeUnit.SECONDS); throw IllegalStateException("unreadable") }
            h.controller.scrollToPage(6, animate = false)
            h.stroke(trace(120f, 200f, 420f, 220f), index = 6)
            gate.countDown()
            waitUntil(message = "failure reported") { events.any { it is EditorEvent.Message } }
            assertNull(h.slot(6).engine)
            assertEquals(0, h.countPixels(h.renderOverlay(), 110f, 190f, 430f, 230f, index = 6) { isVisible(it) })
            // once the page opens again, writing works
            h.controller.beforeAcquire = null
            h.controller.scrollToPage(5, animate = false)
            h.controller.scrollToPage(6, animate = false)
            waitLoaded(6)
            h.stroke(trace(120f, 200f, 420f, 220f), index = 6)
            assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 6))
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun inkWaitingForItsPageIsWrittenWhenTheDocumentCloses() {
        val doc = notebook(8)
        open(doc)
        val gate = CountDownLatch(1)
        try {
            h.controller.beforeAcquire = { gate.await(20, TimeUnit.SECONDS) }
            h.controller.scrollToPage(6, animate = false)
            h.stroke(trace(120f, 200f, 420f, 220f), index = 6)
            val pageId = h.slot(6).id
            assertNull(h.slot(6).engine)
            h.close()
            gate.countDown()
            // the stroke reaches the file; the late page load of the closed window is given back
            waitUntil(message = "stroke saved") {
                val ep = app.pageStore.acquire(doc.id, pageId)
                try {
                    NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_STROKE) == 1
                } finally {
                    app.pageStore.release(ep)
                }
            }
            waitUntil(message = "page closed") { !app.pageStore.isOpen(pageId) }
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun quickToolSwitchesNeverFallBackToAnOlderTool() {
        val seen = mutableListOf<Tool>()
        h.controller.scope.launch { h.controller.effectiveTool.collect { seen += it } }
        h.idle()
        repeat(5) {
            h.controller.updateTools { it.copy(active = Tool.ERASER) }
            h.controller.updateTools { it.copy(active = Tool.LASSO) }
            waitUntil(message = "stored") { app.settings.toolState.value.active == Tool.LASSO }
            h.advance(50)
            assertEquals(Tool.LASSO, h.controller.tools.active)
            // after the switch to the lasso, the eraser never comes back
            assertFalse(seen.toString(), seen.dropWhile { it != Tool.LASSO }.any { it != Tool.LASSO })
            seen.clear()
            h.controller.updateTools { it.copy(active = Tool.PEN) }
            waitUntil(message = "stored") { app.settings.toolState.value.active == Tool.PEN }
            h.advance(50)
            assertFalse(seen.toString(), seen.dropWhile { it != Tool.PEN }.any { it != Tool.PEN })
            seen.clear()
        }
    }

    // ------------------------------------------------------------------ F5: many pages

    @Test
    fun writingOnPagesFourAndSixOfALongNotebookLandsThere() {
        val doc = notebook(7)
        open(doc)
        h.controller.scrollToPage(3, animate = false)
        waitLoaded(3)
        assertEquals(3, h.controller.currentPageIndex.value)
        h.stroke(trace(120f, 150f, 420f, 180f), index = 3)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 3))
        for (i in 0 until 7) if (i != 3 && h.slot(i).engine != null) assertEquals("page $i", 0, h.count(index = i))
        val b = bounds(3)
        assertEquals(120f, b[0], 3f)
        assertEquals(150f, b[1], 3f)
        assertEquals(420f, b[2], 3f)
        assertEquals(180f, b[3], 3f)
        // pixels at the screen position the layout gives for that page point
        val vp = h.controller.viewport
        val l = vp.layout
        val sx = vp.screenX(l.left(3) + 270f).toInt()
        val sy = vp.screenY(l.top(3) + 165f).toInt()
        val bmp = h.renderPages()
        var ink = 0
        for (y in sy - 6..sy + 6) for (x in sx - 6..sx + 6) if (isDark(bmp.getPixel(x, y))) ink++
        assertTrue("ink at ($sx, $sy): $ink", ink > 5)

        // scroll on to page 6 with the finger (slow drags, no fling)
        var guard = 0
        while (h.controller.viewport.centerPage() != 5) {
            val down = h.controller.viewport.centerPage() < 5
            val pts = (0..10).map { Pt(640f, if (down) 650f - it * 40f else 150f + it * 40f) }
            h.stroke(pts, kind = PointerKind.FINGER, screen = true, batch = 1, stepMs = 60)
            h.settle()
            assertTrue("reached page 6", ++guard < 40)
        }
        waitLoaded(5)
        val (top, bottom) = visibleY(5)
        val y = (top + bottom) / 2f
        assertTrue("page 6 visible ($top..$bottom)", bottom - top > 60f)
        h.stroke(trace(200f, y, 400f, y), index = 5)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 5))
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 3))
        val b5 = bounds(5)
        assertEquals(200f, b5[0], 3f)
        assertEquals(y, (b5[1] + b5[3]) / 2f, 2f)
        assertTrue(h.countPixels(h.renderPages(), 210f, y - 4f, 390f, y + 4f, index = 5) { isDark(it) } > 100)
    }

    // ------------------------------------------------------------------ F5: zoom

    @Test
    fun atZoomTwoAndAHalfWritingErasingAndLassoMoveWorkInPageSpace() {
        val vp = h.controller.viewport
        // a stroke across 400 screen px at zoom 1
        h.stroke(listOf(Pt(440f, 300f), Pt(540f, 300f), Pt(640f, 300f), Pt(740f, 300f), Pt(840f, 300f)), screen = true, batch = 1)
        val a = bounds(0)
        val lenA = a[2] - a[0]
        h.controller.undo()
        assertEquals(0, h.count())

        // pinch to 2.5x around (640, 400): the page point under the fingers stays put
        val fx = vp.docX(640f)
        val fy = vp.docY(400f)
        h.pinch(640f, 400f, 200f, 500f)
        h.settle()
        assertEquals(2.5f, vp.zoom, 0.05f)
        assertEquals(fx, vp.docX(640f), 1f)
        assertEquals(fy, vp.docY(400f), 1f)

        // the same screen distance is 2.5x shorter in page units
        h.stroke(listOf(Pt(440f, 300f), Pt(540f, 300f), Pt(640f, 300f), Pt(740f, 300f), Pt(840f, 300f)), screen = true, batch = 1)
        val b = bounds(0)
        val w = h.controller.tools.pen.width
        assertEquals((lenA - w) / 2.5f, b[2] - b[0] - w, 2f)
        assertEquals(h.controller.toPageX(h.slot(), 440f), b[0] + w / 2f, 1.5f)
        assertEquals(h.controller.toPageY(h.slot(), 300f), (b[1] + b[3]) / 2f, 1.5f)
        // the tiles at the new scale show it where it was drawn
        val bmp = h.renderPages().also { saveForInspection(it, "zoom25") }
        var ink = 0
        for (x in 460..820) for (y in 296..304) if (isDark(bmp.getPixel(x, y))) ink++
        assertTrue("ink under the pen ($ink)", ink > 300)
        assertEquals(0, h.countPixels(bmp, b[0], b[1] - 30f, b[2], b[1] - 10f) { isDark(it) })

        // stroke eraser across it
        tools { it.copy(active = Tool.ERASER, eraserMode = EraserMode.STROKE) }
        h.stroke(listOf(Pt(640f, 250f), Pt(640f, 300f), Pt(640f, 350f)), screen = true, batch = 1)
        assertEquals(0, h.count())
        h.controller.undo()
        assertEquals(1, h.count())

        // pixel eraser (radius in page pt) cuts a gap 2 * radius wide in page units
        tools { it.copy(active = Tool.ERASER, eraserMode = EraserMode.PIXEL, eraserRadius = 4f) }
        h.stroke(listOf(Pt(640f, 250f), Pt(640f, 275f), Pt(640f, 300f), Pt(640f, 325f), Pt(640f, 350f)), screen = true, batch = 1)
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))
        val cx = h.controller.toPageX(h.slot(), 640f)
        val cy = h.controller.toPageY(h.slot(), 300f)
        val cut = h.renderPages()
        assertEquals(0, h.countPixels(cut, cx - 2f, cy - 3f, cx + 2f, cy + 3f) { isDark(it) })
        assertTrue(h.countPixels(cut, cx - 20f, cy - 3f, cx - 8f, cy + 3f) { isDark(it) } > 30)
        h.controller.undo()
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))

        // lasso and move by 100 screen px = 100 / scale page pt
        lassoRect(b[0] - 8f, b[1] - 8f, b[2] + 8f, b[3] + 8f)
        assertEquals(1, h.controller.selection.value?.count)
        val s0 = selBounds()
        val sel = h.controller.selection.value!!.bounds
        val mx = (sel.left + sel.right) / 2f
        val my = (sel.top + sel.bottom) / 2f
        h.stroke(listOf(Pt(mx, my), Pt(mx + 30f, my), Pt(mx + 60f, my), Pt(mx + 100f, my)), screen = true, batch = 1)
        val s1 = selBounds()
        assertEquals(100f / vp.scale - h.penSlop, s1[0] - s0[0], 1f)
        assertEquals(s0[1], s1[1], 1f)
        h.tap(b[0], b[1] - 25f)
        assertNull(h.controller.selection.value)
        val moved = h.renderPages()
        assertTrue(h.countPixels(moved, s1[0] + 4f, s1[1], s1[2] - 4f, s1[3]) { isDark(it) } > 100)
    }

    // ------------------------------------------------------------------ F5: release and reload

    @Test
    fun farAwayPagesAreReleasedAndComeBackFromDisk() {
        val doc = notebook(12)
        lateinit var ids: List<String>
        open(doc) { pageIds ->
            ids = pageIds
            RealInk.fill(app, doc.id, pageIds[1]) { RealInk.line(it, NativeEngine.BRUSH_BALLPOINT, black, 2f, 100f, 200f, 450f, 200f) }
        }
        h.controller.scrollToPage(1, animate = false)
        waitLoaded(1)
        assertEquals(1, h.count(index = 1))
        // a stroke of this session on page 2 (index 1 has ink from disk; index 2 gets a session step)
        h.controller.scrollToPage(2, animate = false)
        waitLoaded(2)
        h.stroke(trace(100f, 150f, 300f, 150f), index = 2)
        h.controller.scrollToPage(1, animate = false)
        h.renderPages()
        val slot1 = h.slot(1)

        // jump away and back several times while tiles render: no crash, no released handle in use
        val canvas = Canvas(Bitmap.createBitmap(h.view.width, h.view.height, Bitmap.Config.ARGB_8888))
        repeat(4) {
            h.controller.scrollToPage(11, animate = false)
            h.controller.renderer.drawPages(canvas)
            h.controller.scrollToPage(1, animate = false)
            h.controller.renderer.drawPages(canvas)
            h.idle()
        }
        h.controller.scrollToPage(11, animate = false)
        h.renderPages()
        waitUntil(message = "page 2 released") { !app.pageStore.isOpen(ids[1]) }
        assertNull(slot1.engine)
        assertEquals("no handle for the released page", 0L, h.controller.engineHandle(slot1.slot))
        // the page with an undo step of this session stays open (its engine history is the undo stack)
        assertNotNull(h.slot(2).engine)
        assertTrue(app.pageStore.isOpen(ids[2]))

        // back: the ink is read from disk again
        h.controller.scrollToPage(1, animate = false)
        waitLoaded(1)
        assertTrue(app.pageStore.isOpen(ids[1]))
        assertEquals(1, h.count(index = 1))
        val bmp = h.renderPages()
        assertTrue(h.countPixels(bmp, 110f, 196f, 440f, 204f, index = 1) { isDark(it) } > 100)
        // the session's step still undoes and redoes
        h.controller.undo()
        assertEquals(0, h.count(index = 2))
        h.controller.redo()
        assertEquals(1, h.count(index = 2))
        assertEquals(1, h.count(index = 1))
    }

    // ------------------------------------------------------------------ F5: horizontal paging

    @Test
    fun horizontalPagingSnapsToTheNextPageAndWritingLandsThere() {
        open(notebook(4, ScrollMode.HORIZONTAL))
        val vp = h.controller.viewport
        assertEquals(ScrollMode.HORIZONTAL, vp.layout.mode)
        assertEquals(0, vp.centerPage())
        // drag the next page past the middle and let go: it snaps into place. (The fling velocity is
        // not used here: Robolectric's VelocityTracker reports stale samples depending on test order.)
        h.stroke((0..12).map { Pt(1000f - it * 50f, 400f) }, kind = PointerKind.FINGER, screen = true, batch = 1, stepMs = 60)
        h.settle()
        assertEquals(1, vp.centerPage())
        assertEquals("page 2 centred", vp.focusX, vp.screenX(vp.layout.centerX(1)), 2f)
        waitLoaded(1)
        h.stroke(trace(100f, 200f, 400f, 260f), index = 1)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 1))
        assertEquals(0, h.count(index = 0))
        val b = bounds(1)
        assertEquals(100f, b[0], 3f)
        assertEquals(200f, b[1], 3f)
        assertEquals(400f, b[2], 3f)
        assertEquals(260f, b[3], 3f)
        assertTrue(h.countPixels(h.renderPages(), 120f, 200f, 380f, 260f, index = 1) { isDark(it) } > 100)
    }

    // ------------------------------------------------------------------ F5: infinite whiteboard

    @Test
    fun whiteboardWritingAtNegativeCoordinatesZoomOutAndFit() {
        open(runBlocking { app.library.createDocument(DocumentType.WHITEBOARD, "Board") })
        val vp = h.controller.viewport
        assertTrue(vp.layout.infinite)
        // pan right and down (slowly) so negative coordinates come into view
        repeat(2) {
            h.stroke((0..10).map { Pt(300f + it * 30f, 200f + it * 20f) }, kind = PointerKind.FINGER, screen = true, batch = 1, stepMs = 60)
            h.settle()
        }
        val x0 = vp.docX(200f)
        val y0 = vp.docY(250f)
        assertTrue("negative area in view ($x0, $y0)", x0 < -200f && y0 < -100f)
        h.stroke(listOf(Pt(200f, 250f), Pt(300f, 270f), Pt(400f, 290f), Pt(500f, 300f)), screen = true, batch = 1)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        val b = bounds(0)
        assertEquals(x0, b[0], 2f)
        assertEquals(y0, b[1], 2f)
        assertEquals(vp.docX(500f), b[2], 2f)
        assertTrue(b[2] < 0f && b[3] < 0f)
        assertTrue(h.countPixels(h.renderPages(), b[0] + 5f, b[1], b[2] - 5f, b[3]) { isDark(it) } > 100)

        // zoom out to 0.3: still visible where it is
        h.controller.setZoom(0.3f, animate = false)
        assertEquals(0.3f, vp.zoom, 0.01f)
        val small = h.renderPages().also { saveForInspection(it, "board_zoomed_out") }
        assertTrue("stroke visible at 0.3x", h.countPixels(small, b[0], b[1], b[2], b[3]) { notPaper(it) } > 15)

        // fit: the content is centred and fills the view
        h.controller.zoomToFit(animate = false)
        assertEquals(vp.focusX, vp.screenX((b[0] + b[2]) / 2f), 2f)
        assertEquals(vp.focusY, vp.screenY((b[1] + b[3]) / 2f), 2f)
        assertTrue(vp.screenX(b[0]) >= 0f && vp.screenX(b[2]) <= vp.width)
        assertTrue(vp.screenY(b[1]) >= 0f && vp.screenY(b[3]) <= vp.height)
        assertTrue(vp.zoom > 1.5f)
        assertTrue(h.countPixels(h.renderPages(), b[0] + 5f, b[1], b[2] - 5f, b[3]) { isDark(it) } > 300)
    }

    // ------------------------------------------------------------------ F5: text box at zoom

    @Test
    fun textBoxMoveThenResizeAtZoomTwo() {
        h.controller.setZoom(2f, animate = false)
        val ps = h.slot()
        val fx = h.controller.toPageX(ps, h.controller.viewport.focusX)
        val fy = h.controller.toPageY(ps, h.controller.viewport.focusY)
        val x0 = fx - 100f
        val id = NativeEngine.elementAdd(h.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, x0, fy - 15f), 100f, 30f, ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "Zoom")), 0L)
        h.controller.refreshBoxes(ps, force = true)
        h.controller.selectById(ps, id)
        val sel = h.controller.selectionState
        val cy = (sel.frame[1] + sel.frame[3]) / 2f
        val cx = (sel.frame[0] + sel.frame[2]) / 2f
        // move it 60 pt to the right
        h.stroke(listOf(Pt(h.sx(cx), h.sy(cy)), Pt(h.sx(cx + 30f), h.sy(cy)), Pt(h.sx(cx + 60f), h.sy(cy))), screen = true, batch = 1)
        assertEquals(x0 + 60f - h.penSlop, boxes().single().bounds[0], 1f)
        // pull the right edge 25 pt outwards
        val rx = Affine.mapX(sel.frameM, sel.frame[2], cy)
        val ry = Affine.mapY(sel.frameM, sel.frame[2], cy)
        assertEquals(SelectionGeometry.RIGHT, sel.hit(h.sx(rx), h.sy(ry)))
        h.stroke(listOf(Pt(h.sx(rx), h.sy(ry)), Pt(h.sx(rx + 12f), h.sy(ry)), Pt(h.sx(rx + 25f), h.sy(ry))), screen = true, batch = 1)
        val box = boxes().single()
        assertEquals("width follows the finger at zoom 2 (${box.element.w})", 125f - h.penSlop, box.element.w, 1f)
        assertEquals(x0 + 60f - h.penSlop, box.bounds[0], 1f)
    }

    // ------------------------------------------------------------------ the way home

    @Test
    fun whereThePageLiesIsToldToTheCardItGoesHomeTo() {
        open(notebook(4))
        val c = h.controller
        val vp = c.viewport
        val first = c.pageInView()!!
        assertTrue("the card shows this page", first.isPictured)
        assertEquals(h.sx(0f), first.at.left, 0.5f)
        assertEquals(h.sy(0f), first.at.top, 0.5f)
        assertEquals(595f * vp.scale, first.at.width, 0.5f)
        // another page is where it lies, and not what the card shows
        c.scrollToPage(2, animate = false)
        val third = c.pageInView()!!
        assertFalse(third.isPictured)
        assertEquals(h.sy(0f, 2), third.at.top, 0.5f)
        // of a page whose edges are far outside, the part of the window it fills
        c.scrollToPage(0, animate = false)
        c.setZoom(4f, animate = false)
        vp.panBy(0f, -1_500f)
        c.onViewportChanged()
        val part = c.pageInView()!!
        assertFalse(part.isPictured)
        assertTrue("in the window: ${part.at}", part.at.left >= 0f && part.at.top >= 0f && part.at.right <= vp.width && part.at.bottom <= vp.height)
        assertTrue("and not nothing", part.at.width > vp.width / 2f && part.at.height > vp.height / 2f)
    }

    // ------------------------------------------------------------------ F5: rotation

    @Test
    fun rotatingAZoomedScrolledDocumentKeepsTheRegionAndWritingLands() {
        val doc = notebook(3)
        open(doc)
        h.controller.scrollToPage(1, animate = false)
        waitLoaded(1)
        h.controller.setZoom(2f, animate = false)
        val vp = h.controller.viewport
        val ps = h.slot(1)
        val fx = h.controller.toPageX(ps, vp.focusX)
        val fy = h.controller.toPageY(ps, vp.focusY)
        assertTrue("focus on page 2 ($fx, $fy)", fy in 20f..820f)
        h.stroke(trace(fx - 60f, fy, fx + 60f, fy), index = 1)
        h.renderPages()

        h.resize(800, 1280)
        assertEquals(2f, vp.zoom, 0.01f)
        assertEquals("same region in view", fx, h.controller.toPageX(ps, vp.focusX), 1f)
        assertEquals(fy, h.controller.toPageY(ps, vp.focusY), 1f)
        // tiles at the new scale show the stroke where it is
        val bmp = h.renderPages().also { saveForInspection(it, "rotated") }
        assertEquals(800, bmp.width)
        assertTrue(h.countPixels(bmp, fx - 50f, fy - 3f, fx + 50f, fy + 3f, index = 1) { isDark(it) } > 100)
        // writing lands under the pen
        h.stroke(trace(fx - 40f, fy + 40f, fx + 40f, fy + 40f), index = 1)
        assertEquals(2, h.count(NativeEngine.KIND_STROKE, index = 1))
        val b = bounds(1)
        assertEquals(fy + 40f, b[3], 2f)
        assertTrue(h.countPixels(h.renderPages(), fx - 30f, fy + 37f, fx + 30f, fy + 43f, index = 1) { isDark(it) } > 50)

        // and back
        h.resize(1280, 800)
        assertEquals(fx, h.controller.toPageX(ps, vp.focusX), 1f)
        assertEquals(fy, h.controller.toPageY(ps, vp.focusY), 1f)
        assertTrue(h.countPixels(h.renderPages(), fx - 30f, fy + 37f, fx + 30f, fy + 43f, index = 1) { isDark(it) } > 50)
        assertTrue(abs(vp.zoom - 2f) < 0.01f)
    }
}
