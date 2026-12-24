package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Pull for a new page" through the real view: what adds a page, what never does, and the indicator. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PagePullE2ETest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
    }

    @After
    fun tearDown() {
        if (::h.isInitialized) h.close()
        app.db.close()
    }

    private val c get() = h.controller
    private val d get() = c.density

    private fun open(pages: Int, mode: ScrollMode = ScrollMode.VERTICAL, type: DocumentType = DocumentType.NOTEBOOK, paper: Int = 0xFFFFFFFF.toInt()): DocumentEntity {
        val doc = runBlocking {
            val doc = app.library.createDocument(type, "Pull", spec = PageSpec(595f, 842f, PaperTemplate.RULED, paper), scrollMode = mode)
            if (type == DocumentType.PDF) {
                // imported pages carry their PDF page as background
                repeat(pages) { app.pages.addPage(doc.id, spec = PageSpec(612f, 792f, PaperTemplate.BLANK, paper), pdf = PdfBackground("worksheet.pdf", it)) }
            } else {
                repeat(pages - 1) { app.pages.addPage(doc.id) }
            }
            doc
        }
        h = CanvasHarness(app, doc.id)
        waitUntil(message = "$pages pages") {
            h.idle()
            c.slots.size == pages && c.viewport.layout.count == pages && (type == DocumentType.WHITEBOARD || c.viewport.layout.mode == mode)
        }
        return doc
    }

    private fun pageCount() = runBlocking { app.pages.getPages(h.docId).size }

    /** Puts the view at rest at the end (or the start) of the document. */
    private fun rest(atEnd: Boolean = true) {
        val vp = c.viewport
        val r = FloatArray(2)
        if (vp.layout.mode == ScrollMode.VERTICAL) {
            vp.tyRange(vp.scale, r)
            vp.ty = if (atEnd) r[0] else r[1]
        } else {
            c.scrollToPage(if (atEnd) vp.layout.count - 1 else 0, animate = false)
            vp.txRange(vp.scale, r)
            vp.tx = if (atEnd) r[0] else r[1]
        }
        c.onViewportChanged()
        c.onViewportSettled()
        h.idle()
        assertFalse(c.animator.isRunning)
    }

    /**
     * A held drag of [dp] towards the next page (up, or left when paging sideways) through the
     * middle of the view, in slow steps. [during] runs before the pointer lifts.
     */
    private fun pull(dp: Float, kind: PointerKind = PointerKind.FINGER, stepMs: Long = 16, reverse: Boolean = false, x: Float = 0.5f, during: (() -> Unit)? = null) {
        val vertical = c.viewport.layout.mode == ScrollMode.VERTICAL
        val cx = c.viewport.width * x
        val cy = c.viewport.height / 2f
        val dist = dp * d * if (reverse) -1f else 1f
        val n = 40
        val pts = (0..n).map { i ->
            val t = dist * i / n
            if (vertical) Pt(cx, cy + dist / 2 - t) else Pt(cx + dist / 2 - t, cy)
        }
        h.stroke(pts, kind = kind, screen = true, batch = 1, stepMs = stepMs, holdMs = 120, during = during)
    }

    private fun added(expected: Int) {
        waitUntil(message = "$expected pages") { h.idle(); pageCount() == expected && c.slots.size == expected }
        waitUntil(message = "pull finished") { h.idle(); !c.input.pull.isActive }
        h.settle()
    }

    private fun nothingAdded(expected: Int) {
        repeat(10) { h.advance(30) }
        h.settle()
        assertEquals(expected, pageCount())
        assertFalse(c.input.pull.isActive)
        assertFalse("back in range", c.viewport.isOutOfBounds())
    }

    // ------------------------------------------------------------------ adds a page

    @Test
    fun aPullPastTheThresholdAddsOnePageAndGoesThereVertically() {
        open(2)
        rest()
        var phase: PagePull.Phase? = null
        pull(150f) { phase = c.input.pull.phase }
        assertEquals(PagePull.Phase.ARMED, phase)
        added(3)
        assertEquals(2, c.currentPageIndex.value)
        // the new page has the paper of the page before it (the document's default for that position)
        val pages = runBlocking { app.pages.getPages(h.docId) }
        assertEquals(pages[1].template, pages[2].template)
        assertEquals(pages[1].width, pages[2].width, 0.01f)
        // its top is in view
        assertTrue(h.sy(0f, 2) >= -1f && h.sy(0f, 2) < c.viewport.height / 2f)
        // a second pull from the new end adds exactly one more
        rest()
        pull(150f)
        added(4)
        assertEquals(3, c.currentPageIndex.value)
    }

    @Test
    fun aPullToTheLeftAddsAPageWhenPagingSideways() {
        // three pages: wider than the view (two would both fit side by side on a landscape tablet)
        open(3, ScrollMode.HORIZONTAL)
        rest()
        assertEquals(2, c.currentPageIndex.value)
        pull(150f)
        added(4)
        assertEquals(3, c.currentPageIndex.value)
        assertEquals(c.viewport.focusX, h.sx(h.slot(3).entity.width / 2f, 3), 2f)
    }

    @Test
    fun aPdfNotebookGetsAPageToo() {
        open(1, type = DocumentType.PDF)
        rest()
        pull(150f)
        added(2)
        // a writing page after the PDF page: the document's default paper, at the PDF page's size
        val pages = runBlocking { app.pages.getPages(h.docId) }
        assertEquals(null, pages[1].pdfAsset)
        assertEquals(PaperTemplate.RULED, pages[1].template)
        assertEquals(612f, pages[1].width, 0.01f)
    }

    // ------------------------------------------------------------------ adds nothing

    @Test
    fun aShortPullSnapsBack() {
        open(2)
        rest()
        var phase: PagePull.Phase? = null
        pull(60f) { phase = c.input.pull.phase }
        assertEquals(PagePull.Phase.PULLING, phase)
        nothingAdded(2)
    }

    @Test
    fun pullingPastAndBackCancels() {
        open(2)
        rest()
        val cx = c.viewport.width / 2f
        val cy = c.viewport.height / 2f
        val up = (0..30).map { Pt(cx, cy + 75f * d - it * 5f * d) }
        val back = (1..20).map { Pt(cx, up.last().y + it * 5f * d) }
        h.stroke(up + back, kind = PointerKind.FINGER, screen = true, batch = 1, stepMs = 16, holdMs = 120)
        nothingAdded(2)
    }

    @Test
    fun theStylusNeverPulls() {
        open(2)
        // the pan tool lets the stylus scroll; it must still not add pages
        c.updateTools { it.copy(active = de.finnbusse.betternotes.core.model.Tool.PAN) }
        h.idle()
        rest()
        pull(150f, kind = PointerKind.STYLUS)
        nothingAdded(2)
    }

    @Test
    fun aFlingIntoTheEndAddsNothing() {
        open(2)
        rest()
        // a fling runs towards the end (started directly: Robolectric's velocity tracker is
        // unreliable); a finger lands while it still moves and pulls on past the end
        val vp = c.viewport
        vp.ty += 200f * d
        c.onViewportChanged()
        c.animator.fling(0f, -6000f)
        c.requestFrame()
        assertTrue("fling running", c.animator.isRunning)
        pull(150f)
        nothingAdded(2)
    }

    @Test
    fun theStartOfTheDocumentAddsNothing() {
        open(2)
        rest(atEnd = false)
        pull(150f, reverse = true)
        nothingAdded(2)
    }

    @Test
    fun aPinchAddsNothing() {
        open(2)
        rest()
        h.pinch(c.viewport.width / 2f, c.viewport.height / 2f, 300f, 200f)
        nothingAdded(2)
    }

    @Test
    fun readModeAddsNothing() {
        open(2)
        c.readOnly = true
        rest()
        pull(150f)
        nothingAdded(2)
    }

    @Test
    fun aWhiteboardAddsNothing() {
        open(1, type = DocumentType.WHITEBOARD)
        pull(150f)
        repeat(10) { h.advance(30) }
        assertEquals(1, pageCount())
        assertFalse(c.input.pull.isActive)
    }

    @Test
    fun editingTextAddsNothing() {
        open(2)
        rest()
        c.insertText()
        waitUntil(message = "the page may still be opening") { c.textEditor.isEditing }
        // beside the text box (in the middle of the view)
        pull(150f, x = 0.2f)
        nothingAdded(2)
    }

    // ------------------------------------------------------------------ indicator

    /** Pixels matching [predicate] in the lower middle of the view, where the indicator sits at the end of a vertical document. */
    private fun indicatorPixels(bmp: Bitmap, predicate: (Int) -> Boolean): Int {
        var n = 0
        val cx = bmp.width / 2
        for (y in bmp.height / 2 until bmp.height) for (x in (cx - 60 * d).toInt()..(cx + 60 * d).toInt()) {
            if (x in 0 until bmp.width && predicate(bmp.getPixel(x, y))) n++
        }
        return n
    }

    @Test
    fun theIndicatorIsDrawnWhilePullingAndWhenArmed() {
        open(2)
        rest()
        var pulling: Bitmap? = null
        var armed: Bitmap? = null
        var pullingPhase: PagePull.Phase? = null
        pull(60f) {
            pullingPhase = c.input.pull.phase
            pulling = h.renderScreen()
        }
        assertEquals(PagePull.Phase.PULLING, pullingPhase)
        nothingAdded(2)
        rest()
        pull(150f) {
            // let it settle into the release look
            repeat(20) { h.advance(16) }
            armed = h.renderScreen()
        }
        added(3)
        saveForInspection(pulling!!, "page_pull_pulling")
        saveForInspection(armed!!, "page_pull_armed")
        // pulling: a light disc with a dark plus/ring; armed: an ink disc
        assertTrue("plus while pulling", indicatorPixels(pulling!!) { isDark(it) } > 20)
        assertTrue("ink disc when armed", indicatorPixels(armed!!) { isDark(it) } > 600)
    }
}
