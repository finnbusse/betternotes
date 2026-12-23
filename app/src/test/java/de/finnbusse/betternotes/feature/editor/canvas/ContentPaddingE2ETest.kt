package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A content padding that changes frame by frame (the page panel sliding in) on the real canvas. */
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
}
