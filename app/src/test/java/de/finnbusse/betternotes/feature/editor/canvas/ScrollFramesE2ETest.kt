package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sun.management.ThreadMXBean
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.lang.management.ManagementFactory
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What a frame of a scroll does besides drawing: nothing about pages and storage, as long as the same pages are in view. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ScrollFramesE2ETest {
    private lateinit var app: AppContainer
    private lateinit var docId: String
    private lateinit var h: CanvasHarness
    private val c get() = h.controller

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        docId = newNotebook(app).id
        runBlocking { repeat(PAGES - 1) { app.pages.addPage(docId) } }
        h = CanvasHarness(app, docId)
        waitUntil(message = "pages") { c.slots.size == PAGES }
    }

    @After
    fun tearDown() {
        h.close()
        app.db.close()
    }

    /** One frame of a scroll by [dy] px. */
    private fun scroll(dy: Float) {
        c.viewport.ty += dy
        c.onViewportChanged()
    }

    private fun goTo(page: Int) {
        c.scrollToPage(page, animate = false)
        waitUntil(message = "page $page") { c.slots[page].engine != null && c.slots.none { it.loading } }
        h.advance(2_000)
    }

    private fun jobs(): Set<Job> = Collections.newSetFromMap(IdentityHashMap<Job, Boolean>()).apply { addAll(c.scope.coroutineContext.job.children) }

    private fun storedView(): String? = runBlocking { app.library.getDocument(docId)!!.viewState }

    @Test
    fun aFrameOfAScrollInsideAPageLooksForNothingAndStartsNothing() {
        // the first page is far away and only kept for undo, with a long history
        goTo(0)
        repeat(400) { c.history.push(c.slots[0].id, 1) }
        goTo(30)
        assertNotNull("kept for undo", c.slots[0].engine)
        repeat(20) { scroll(-1f) } // whatever the first frames leave behind
        val before = jobs()
        val started = Collections.newSetFromMap(IdentityHashMap<Job, Boolean>())
        val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val me = Thread.currentThread().threadId()
        val start = threads.getThreadAllocatedBytes(me)
        repeat(FRAMES) { scroll(if (it % 2 == 0) -1f else 1f) }
        val bytes = (threads.getThreadAllocatedBytes(me) - start) / FRAMES
        repeat(FRAMES) {
            scroll(if (it % 2 == 0) -1f else 1f)
            started += jobs() - before
        }
        assertTrue("${started.size} coroutines", started.size <= 1)
        // the set of the undo steps alone would be 400 references
        assertTrue("$bytes bytes a frame", bytes < 1_000)
    }

    /** What lies around the view is prepared while there is room for it: not again and again when there is none. */
    @Test
    fun aCacheTooSmallForTheSurroundingsComesToRest() {
        goTo(0)
        for (y in 20..820 step 20) h.stroke(trace(20f, y.toFloat(), 575f, y + 5f, step = 20f))
        c.setZoom(2.6f, animate = false)
        h.renderPages()
        val all = c.tiles.usedBytes
        // room for what is in view, and for two of the tiles around it
        c.tiles.trim(all = false)
        val seen = TileGrid.TILE_PX * TileGrid.TILE_PX * 4L
        c.tiles.budgetBytes = all / 2 + 2 * seen
        val canvas = Canvas(h.blank())
        repeat(3) {
            scroll(-40f)
            var frames = 0
            do {
                c.renderer.drawPages(canvas)
                val asks = !c.isRenderIdle
                waitUntil(message = "tiles") { c.isRenderIdle }
                h.idle()
                frames++
                assertTrue("$frames frames, and tiles are drawn still", frames < 40)
            } while (asks)
        }
        assertTrue("${c.tiles.usedBytes} of $all bytes", c.tiles.usedBytes < all)
    }

    @Test
    fun theViewIsStoredOnceItIsLeftAlone() {
        goTo(3)
        waitUntil(message = "the page jumped to is stored") { storedView().orEmpty().contains("\"p\":3") }
        val before = storedView()
        repeat(20) {
            scroll(-2f)
            h.advance(100)
        }
        assertEquals("not while it moves", before, storedView())
        h.advance(CanvasEditorController.VIEW_QUIET_MS - 200)
        assertEquals("not yet", before, storedView())
        h.advance(200)
        waitUntil(message = "the view is stored") { storedView() != before }
        val first = storedView()
        // and again after the next change, however soon that comes
        scroll(-2f)
        h.advance(CanvasEditorController.VIEW_QUIET_MS)
        waitUntil(message = "the next view is stored") { storedView() != first }
        val ty = c.viewport.ty
        h.close()
        // at the fourth page: the first one need not be open
        h = CanvasHarness(app, docId, waitForPage = false)
        waitUntil(message = "opened again") { c.isOpened }
        assertEquals("the place it was left at", ty, c.viewport.ty, 0.5f)
    }

    @Test
    fun aPageThatCouldNotBeOpenedIsTriedAgainWithTheNextMove() {
        goTo(0)
        var tries = 0
        c.beforeAcquire = { id ->
            if (id == c.slots[20].id && tries++ == 0) throw IllegalStateException("busy")
        }
        c.scrollToPage(20, animate = false)
        waitUntil(message = "the first try") { tries == 1 && !c.slots[20].loading }
        assertNull(c.slots[20].engine)
        scroll(-1f)
        waitUntil(message = "the second try") { c.slots[20].engine != null }
        assertEquals(2, tries)
        c.beforeAcquire = null
    }

    @Test
    fun aPageThatIsNoLongerNeededIsClosedWithTheNextMove() {
        goTo(0)
        val far = c.slots[0]
        h.stroke(trace(100f, 100f, 300f, 200f))
        goTo(30)
        assertNotNull("kept for undo", far.engine)
        scroll(-1f)
        assertNotNull(far.engine)
        c.history.dropPage(far.id)
        scroll(-1f)
        assertNull("closed, although the same pages are in view", far.engine)
        // kept while something on it is selected
        goTo(0)
        c.updateTools { it.copy(active = Tool.LASSO, lassoMode = LassoMode.FREEFORM) }
        h.idle()
        h.stroke(trace(80f, 80f, 320f, 80f, 320f, 220f, 80f, 220f, 80f, 80f, step = 4f))
        assertEquals(1, c.selection.value?.count)
        goTo(30)
        scroll(-1f)
        assertNotNull("kept for its selection", far.engine)
        c.clearSelection()
        scroll(-1f)
        assertNull("closed after that", far.engine)
    }

    /** Its opening ends when nobody scrolls any more: the next save looks for pages to close. */
    @Test
    fun aPageThatOpensTooLateIsClosedWithTheNextSave() {
        goTo(0)
        h.stroke(trace(100f, 100f, 300f, 200f))
        val gate = CountDownLatch(1)
        val far = c.slots[20]
        c.beforeAcquire = { id -> if (id == far.id) gate.await(20, TimeUnit.SECONDS) }
        c.scrollToPage(20, animate = false)
        assertTrue(far.loading)
        c.scrollToPage(0, animate = false)
        gate.countDown()
        waitUntil(message = "the page nobody looks at") { far.engine != null }
        c.beforeAcquire = null
        val layout = c.viewport.layout
        runBlocking { assertTrue(app.pageStore.flush(c.slots[0].id)) }
        waitUntil(message = "closed") { far.engine == null }
        assertTrue("the save lays out nothing", c.viewport.layout === layout)
        assertNotNull(c.slots[0].engine)
    }

    private companion object {
        const val PAGES = 40
        const val FRAMES = 200
    }
}
