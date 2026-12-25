package de.finnbusse.betternotes.feature.editor.canvas

import android.view.View.MeasureSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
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

/** A room for the page that changes frame by frame (a panel sliding in, the divider of the split view) on the real canvas. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ContentPaddingE2ETest {
    private var harness: CanvasHarness? = null

    @After
    fun tearDown() {
        harness?.controller?.dispose()
    }

    @Test
    fun thePageFollowsEachFrameAndSettlesOnceThePaddingRests() {
        val app = testContainer()
        resetSettings(app)
        val h = CanvasHarness(app, newNotebook(app).id).also { harness = it }
        val c = h.controller
        waitUntil(message = "restored") { h.idle(); c.viewport.hasSize && c.slots[0].engine != null }
        val width = c.viewport.width.toFloat()
        val pageWidth = c.slots[0].entity.width
        fun centre() = (h.sx(0f) + h.sx(pageWidth)) / 2f
        assertEquals(width / 2f, centre(), 1f)

        var last = centre()
        for (frame in 1..20) {
            val room = frame * 20f
            c.setContentPadding(0f, 0f, room, 0f)
            // the page moves at once, every frame
            assertTrue("frame $frame moved the page", centre() < last)
            last = centre()
            assertTrue("still moving at frame $frame", c.paddingMoving)
            h.advance(16)
        }
        // resting: the deferred work runs once, and the page stays centred beside the room
        h.advance(CanvasEditorController.PADDING_SETTLE_MS + 50)
        assertFalse(c.paddingMoving)
        assertEquals((width - 400f) / 2f, centre(), 1f)
    }

    @Test
    fun aPageThatRestsStaysWithItsBeginningUnderWhatComesAtTheTop() {
        val app = testContainer()
        resetSettings(app)
        val h = CanvasHarness(app, newNotebook(app).id).also { harness = it }
        val c = h.controller
        waitUntil(message = "restored") { h.idle(); c.viewport.hasSize && c.slots[0].engine != null }
        val gap = h.sy(0f)

        // a toolbar takes its room at the top, and gives it back
        for (top in listOf(8f, 30f, 64f, 64f, 40f, 0f)) {
            c.setContentPadding(0f, top, 0f, 0f)
            assertEquals("the page begins below what takes $top px", top + gap, h.sy(0f), 1f)
            h.advance(16)
        }
        // a panel beside the page does not move it up or down
        for (side in 1..20) {
            c.setContentPadding(side * 20f, 0f, 0f, 0f)
            assertEquals("beside ${side * 20} px", gap, h.sy(0f), 1f)
            h.advance(16)
        }
    }

    @Test
    fun aPageThatIsReadFurtherDownDoesNotJumpToItsBeginning() {
        val app = testContainer()
        resetSettings(app)
        val h = CanvasHarness(app, newNotebook(app).id).also { harness = it }
        val c = h.controller
        waitUntil(message = "restored") { h.idle(); c.viewport.hasSize && c.slots[0].engine != null }
        c.viewport.ty -= 300f
        assertFalse(c.viewport.isAtTop())
        val middle = c.viewport.docY(c.viewport.height / 2f)

        c.setContentPadding(0f, 64f, 0f, 0f)

        assertEquals("what is in the middle stays there", middle, c.viewport.docY(c.viewport.height / 2f), 0.5f)
    }

    /** The divider of the split view takes the canvas along, as wide as the finger wants it. */
    @Test
    fun aCanvasThatChangesItsSizeKeepsWhatIsInItsMiddle() {
        val app = testContainer()
        resetSettings(app)
        val docId = newNotebook(app).id
        runBlocking { repeat(3) { app.pages.addPage(docId) } }
        val h = CanvasHarness(app, docId).also { harness = it }
        val c = h.controller
        val vp = c.viewport
        waitUntil(message = "restored") { h.idle(); vp.hasSize && c.slots[0].engine != null }
        val (width, height) = h.view.width to h.view.height
        fun room(w: Int) {
            h.view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            h.view.layout(0, 0, w, height)
        }
        vp.ty -= 500f
        c.onViewportChanged()
        waitUntil(message = "tiles") { h.idle(); c.isRenderIdle }
        h.advance(500)
        val before = Triple(vp.scale, vp.tx, vp.ty)
        val zoom = vp.zoom
        val (x, y) = vp.docX(width / 2f) to vp.docY(height / 2f)
        val open = c.slots.map { it.engine != null }
        for (frame in 1..40) {
            val w = width - frame * 16
            room(w)
            assertEquals("frame $frame", w, vp.width)
            assertEquals("frame $frame: as wide in its room as before", zoom, vp.zoom, 0.001f)
            assertEquals("frame $frame: across", x, vp.docX(w / 2f), 0.5f)
            assertEquals("frame $frame: down", y, vp.docY(height / 2f), 0.5f)
            assertTrue(c.paddingMoving)
            assertEquals("frame $frame: pages are opened later", open, c.slots.map { it.engine != null })
            h.advance(16)
        }
        // back again without a rest: nothing has added up
        for (frame in 39 downTo 0) {
            room(width - frame * 16)
            h.advance(16)
        }
        assertEquals("the page is exactly where it was", before, Triple(vp.scale, vp.tx, vp.ty))
        room(width / 2)
        h.advance(CanvasEditorController.PADDING_SETTLE_MS + 50)
        assertFalse(c.paddingMoving)
        // twice as many pages fit into the height now
        waitUntil(message = "the pages that are seen are open") { h.idle(); c.slots.filterIndexed { i, _ -> h.sy(0f, i) < height && h.sy(842f, i) > 0 }.all { it.engine != null } }
    }

    /** A page that somebody has moved meanwhile counts from there. */
    @Test
    fun aPageThatIsMovedWhileItsRoomChangesIsNotTakenBack() {
        val app = testContainer()
        resetSettings(app)
        val h = CanvasHarness(app, newNotebook(app).id).also { harness = it }
        val c = h.controller
        val vp = c.viewport
        waitUntil(message = "restored") { h.idle(); vp.hasSize && c.slots[0].engine != null }
        c.setContentPadding(0f, 0f, 200f, 0f)
        vp.ty -= 200f
        c.onViewportChanged()
        val y = vp.docY(vp.height / 2f)
        c.setContentPadding(0f, 0f, 100f, 0f)
        assertEquals(y, vp.docY(vp.height / 2f), 0.5f)
        c.setContentPadding(0f, 0f, 0f, 0f)
        assertEquals(y, vp.docY(vp.height / 2f), 0.5f)
    }

    /** One of two notebooks one above the other: the page is covered from below, it does not move. */
    @Test
    fun aCanvasThatOnlyGetsLowerCoversThePage() {
        val app = testContainer()
        resetSettings(app)
        val h = CanvasHarness(app, newNotebook(app).id).also { harness = it }
        val c = h.controller
        val vp = c.viewport
        waitUntil(message = "restored") { h.idle(); vp.hasSize && c.slots[0].engine != null }
        val (width, height) = h.view.width to h.view.height
        for (scrolled in listOf(0f, 200f)) {
            vp.ty -= scrolled
            c.onViewportChanged()
            val (y, scale) = vp.docY(0f) to vp.scale
            for (part in listOf(0.8f, 0.5f, 0.3f, 0.6f, 1f)) {
                h.view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((height * part).toInt(), MeasureSpec.EXACTLY))
                h.view.layout(0, 0, width, (height * part).toInt())
                assertEquals("$part of the height", (height * part).toInt(), vp.height)
                assertEquals("scrolled by $scrolled, $part of the height", y, vp.docY(0f), 0.5f)
                assertEquals(scale, vp.scale, 0f)
                h.advance(16)
            }
            h.advance(200)
        }
    }
}
