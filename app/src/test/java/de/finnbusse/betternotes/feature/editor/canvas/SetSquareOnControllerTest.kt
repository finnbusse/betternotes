package de.finnbusse.betternotes.feature.editor.canvas

import android.view.MotionEvent
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The set square on the real canvas: it finds the page, its ink and the pen there, and stays on its page. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class SetSquareOnControllerTest {
    @Test
    fun itLiesOnThePageOfTheEditor() {
        val app = testContainer()
        resetSettings(app)
        val h = CanvasHarness(app, newNotebook(app, template = PaperTemplate.GRID).id)
        h.configure({ it.copy(hapticFeedback = false) })
        val c = h.controller
        val guests = PageGuests({ false }) { h.view.invalidateOverlay() }
        val squares = SetSquares(SetSquareOnController(c), guests, MeasurePillState())
        fun settle() {
            var n = 0
            while (guests.step(1f / 60f)) check(++n < 500)
        }

        // the left half is written full
        for (y in 60..330 step 15) h.stroke((0..40).map { Pt(30f + 6f * it, y + if (it % 2 == 0) 0f else 9f) })
        val taken = listOf(Rect(0f, 0f, h.view.width.toFloat(), 80f))
        squares.set(true, taken)
        assertTrue(squares.isOn)
        waitUntil(message = "it has found a place") { squares.square != null }
        settle()
        val square = checkNotNull(squares.square)
        assertEquals(h.slot(), square.ps)
        val mm = SetSquareShape.PT_PER_MM
        assertTrue("beside what is written: ${square.pose.toList()}", square.pose[0] - 40 * mm > 200f)
        assertTrue("below the pills", h.sy(square.pose[1] - 80 * mm) > 80f)
        val first = 595f % h.slot().entity.spacing / 2
        val cells = (square.pose[0] - first) / h.slot().entity.spacing
        assertEquals("on a crossing of the grid", Math.round(cells).toFloat(), cells, 0.01f)

        // while the pen is there a finger is the hand that holds it
        val x = square.pose[0]
        val y = square.pose[1] - 20 * mm
        h.advance(60_000)
        assertTrue(guests.claim(h.sx(x), h.sy(y), PointerKind.FINGER))
        guests.end(h.sx(x), h.sy(y), 0f, 0f, tap = true, cancelled = false)
        h.pen(MotionEvent.ACTION_DOWN, Pt(300f, 600f))
        assertFalse(guests.claim(h.sx(x), h.sy(y), PointerKind.FINGER))
        h.pen(MotionEvent.ACTION_UP, Pt(300f, 600f))
        h.advance(5000)

        // the page is zoomed and moved: it stays where it is on the page
        val pose = square.pose.toList()
        h.pinch(300f, 600f, 200f, 300f)
        h.settle()
        guests.onViewSettled()
        settle()
        assertEquals(pose, square.pose.toList())
        val area = checkNotNull(square.spoken).area
        assertEquals(h.sx(pose[0] - 80 * mm), area.left, 0.5f)
        assertEquals(h.sy(pose[1]), area.bottom, 0.5f)

        // and it is on no page that is not there
        val on = SetSquareOnController(c)
        assertTrue(on.isThere(h.slot()))
        assertFalse(on.isThere(PageSlot(h.slot().entity, 1)))
        assertEquals("nothing was drawn by it", 19 + 1, NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL))
        squares.set(false)
        settle()
        assertTrue(guests.isEmpty)
        h.close()
    }
}
