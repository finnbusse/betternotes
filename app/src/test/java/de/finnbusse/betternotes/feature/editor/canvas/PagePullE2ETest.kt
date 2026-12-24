package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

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
        h.configure(settings = { it.copy(hapticFeedback = true) })
        rest()
        var phase: PagePull.Phase? = null
        var feel = 0
        pull(150f) {
            phase = c.input.pull.phase
            feel = shadowOf(h.view).lastHapticFeedbackPerformed()
        }
        assertEquals(PagePull.Phase.ARMED, phase)
        assertEquals("one feels from where on letting go adds a page", CanvasHaptic.THRESHOLD.constant, feel)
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

    // ------------------------------------------------------------------ the circle becomes the page

    /** Pulls at the end of two pages and lets go; from then on frames come with the clock, and the page has just been laid out. */
    private fun letGoOfAPage() {
        open(2)
        h.configure(settings = { it.copy(hapticFeedback = true) })
        rest()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        pull(150f)
        waitUntil(message = "the page") { h.advance(1); c.slots.size == 3 && c.input.pull.phase == PagePull.Phase.OPENING }
    }

    /** How many px of the row through the middle of the seen part of the new page show paper. */
    private fun paperAcross(bmp: Bitmap): Int {
        val y = (maxOf(h.sy(0f, 2), 0f) + c.viewport.height).toInt() / 2
        return (0 until bmp.width).count { bmp.getPixel(it, y) == 0xFFFFFFFF.toInt() }
    }

    @Test
    fun theCircleOpensIntoThePage() {
        letGoOfAPage()
        assertTrue("it begins as the circle that was let go", indicatorPixels(h.renderScreen()) { isDark(it) } > 600)
        val feel = shadowOf(h.view).lastHapticFeedbackPerformed()
        assertEquals("felt when the page is there", CanvasHaptic.CONFIRM.constant, feel)
        var last = 0
        var frames = 0
        val seen = ArrayList<Int>()
        while (c.input.pull.isActive) {
            h.advance(16)
            check(++frames < 60) { "it never ends" }
            val across = paperAcross(h.renderScreen())
            // the page moves up at the same time, so its lines pass through the row that is counted
            if (across > 0) { assertTrue("frame $frames: $across after $last", across >= last - 2); last = across; seen += across }
        }
        assertTrue("one sees it open: $seen", seen.distinct().size > 5)
        assertTrue("$frames frames", frames in 10..30)
        assertEquals("all of it", 595f * c.viewport.scale, last.toFloat(), 2f)
        h.settle()
        assertFalse(c.animator.isRunning)
        assertEquals(2, c.currentPageIndex.value)
    }

    @Test
    fun theCircleNeverTurnsIntoAGreyBox() {
        letGoOfAPage()
        var frames = 0
        while (c.input.pull.isActive) {
            val seen = h.renderScreen()
            // ink inside of the circle and its plus; around it paper with its lines, the desk and a soft shadow
            var grey = 0
            for (y in 0 until seen.height step 2) for (x in 0 until seen.width step 2) if (Color.red(seen.getPixel(x, y)) in 30..150) grey++
            assertTrue("frame $frames: ${grey * 4} px are neither ink nor paper", grey * 4 < 500)
            h.advance(16)
            check(++frames < 60)
        }
    }

    @Test
    fun aPenThatTouchesWhileThePageOpensWritesOnIt() {
        letGoOfAPage()
        while (h.sy(0f, 2) > c.viewport.height - 160f) h.advance(16)
        assertEquals(PagePull.Phase.OPENING, c.input.pull.phase)
        val x = c.viewport.width / 2f
        val y = c.viewport.height - 60f
        h.press(x, y, PointerKind.STYLUS)
        assertFalse("it is open at once", c.input.pull.isActive)
        assertEquals("all of it", 595f * c.viewport.scale, paperAcross(h.renderScreen()).toFloat(), 2f)
        val ty = c.viewport.ty
        val at = Pt(c.toPageX(h.slot(2), x), c.toPageY(h.slot(2), y))
        assertTrue("on the new page", at.y > 0f)
        for (i in 1..20) { h.advance(8); h.slide(x + i * 6f, y) }
        assertEquals("nothing moves under the pen", ty, c.viewport.ty, 0f)
        h.lift()
        waitUntil(message = "ink") { h.advance(1); h.slot(2).engine != null && h.count(NativeEngine.KIND_STROKE, 2) == 1 }
        val b = FloatArray(4)
        assertTrue(NativeEngine.pageContentBounds(h.slot(2).engine!!.handle, b))
        assertEquals(at.x, b[0], 2f)
        assertEquals(at.y, (b[1] + b[3]) / 2f, 2f)
    }

    @Test
    fun aFingerFindsThePageOpen() {
        letGoOfAPage()
        h.advance(32)
        h.press(300f, 300f)
        assertFalse(c.input.pull.isActive)
        h.lift()
        h.settle()
        assertFalse(c.viewport.isOutOfBounds())
    }

    @Test
    fun withoutMotionThePageIsThereAtOnce() {
        open(2)
        rest()
        c.motionAllowed = { false }
        pull(150f)
        waitUntil(message = "the page") { h.advance(1); c.slots.size == 3 && c.input.pull.phase != PagePull.Phase.ADDING }
        assertFalse(c.input.pull.isActive)
        assertFalse(c.animator.isRunning)
        assertEquals(2, c.currentPageIndex.value)
    }

    @Test
    fun whenNoPageCanBeAddedTheCircleGoes() {
        open(2)
        rest()
        app.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER refuse BEFORE INSERT ON pages BEGIN SELECT RAISE(ABORT, 'storage full'); END")
        pull(150f)
        waitUntil(message = "given up") { h.idle(); c.input.pull.phase != PagePull.Phase.ADDING }
        h.advance(1_000)
        assertFalse(c.input.pull.isActive)
        assertFalse("back in range", c.viewport.isOutOfBounds())
        assertEquals(2, c.slots.size)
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
