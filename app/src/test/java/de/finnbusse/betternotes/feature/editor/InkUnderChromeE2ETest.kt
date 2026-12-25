package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.canvas.WindowFrames
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.differentPixels
import de.finnbusse.betternotes.feature.editor.canvas.saveForInspection
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Wet ink in the real editor: on its own in the middle of the page, below the pills and beside the divider as ever. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class InkUnderChromeE2ETest : SplitViewTestBase() {
    /** Its views are asked for here, not through the rule: that lets the looper run, and time pass between two frames. */
    private lateinit var frames: WindowFrames
    private lateinit var window: View
    private val area = Rect()
    private var down = 0L

    @Before
    fun open() {
        setUp()
        configure(app, tools = { it.withPen(PenConfig(0xFFB3261E.toInt(), 4f)).copy(holdToShape = false) })
        frames = WindowFrames(compose.activity)
        window = compose.activity.window.decorView
    }

    /** One event of the pen at a place of the window. */
    private fun pen(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) down = now
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f; size = 0.05f; touchMajor = 4f; touchMinor = 4f })
        val e = MotionEvent.obtain(down, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN, 0)
        if (action in MotionEvent.ACTION_HOVER_MOVE..MotionEvent.ACTION_HOVER_EXIT && action != MotionEvent.ACTION_SCROLL) window.dispatchGenericMotionEvent(e) else window.dispatchTouchEvent(e)
        e.recycle()
        SystemClock.setCurrentTimeMillis(now + 8)
    }

    private fun rest() {
        repeat(200) {
            compose.waitForIdle()
            waitUntil(message = "tiles") { frames.canvases().all { it.controller.isRenderIdle } }
            compose.waitForIdle()
            frames.skip()
            if (!frames.isDue && frames.canvases().all { it.controller.isRenderIdle }) return
        }
        throw AssertionError("the window does not come to rest")
    }

    private fun wetIn(view: CanvasHostView) = view.controller.input.inkArea(area)

    /** The picture of the window is the one it has when the canvases draw all of their ink themselves; [few] pixels may differ by more than [limit]. */
    private fun assertAsInTheCanvas(what: String, shown: Bitmap = frames.next(), limit: Int = 0, few: Int = 0) {
        val views = frames.canvases()
        val covers = views[0].ink.covers!!
        views.forEach { it.ink.covers = null }
        val below = frames.next()
        views.forEach { it.ink.covers = covers }
        val d = differentPixels(shown, below, limit)
        frames.skip()
        if (d <= few) return
        saveForInspection(shown, "ink_shown")
        saveForInspection(below, "ink_below")
        throw AssertionError("$what: $d pixels are different")
    }

    /** Draws a line through the window; returns in how many frames the ink was apart, and in how many below. */
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 24, what: String, limit: Int = 0, few: Int = 0): Pair<Int, Int> {
        pen(MotionEvent.ACTION_DOWN, x0, y0)
        frames.skip()
        var apart = 0
        var below = 0
        for (i in 1..steps) {
            pen(MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps)
            val shown = frames.next()
            if (frames.overlayDrawn) below++ else if (frames.inkViewDrawn) apart++
            assertAsInTheCanvas("$what, step $i", shown, limit, few)
        }
        assertTrue("$what is wet", frames.canvases().any(::wetIn))
        pen(MotionEvent.ACTION_UP, x1, y1)
        assertAsInTheCanvas("$what, finished", limit = limit, few = few)
        rest()
        return apart to below
    }

    @Test
    fun theMiddleOfThePageIsFreeAndThePillsLieAboveTheInk() {
        show(SplitViewState())
        rest()
        val (apart, below) = line(420f, 300f, 700f, 420f, what = "in the middle")
        assertEquals("nothing but the ink is drawn", 24 to 0, apart to below)
        // under the tool pill at the bottom, out of its shadow on the other side of the page
        val (before, under) = line(640f, 560f, 660f, 798f, what = "under the tools")
        assertTrue("$before apart, $under below", before > 5 && under > 5)
        val (_, top) = line(430f, 130f, 200f, 40f, what = "under the title")
        assertTrue("$top below", top > 10)
        assertEquals(3, count(frames.canvases()[0]))
    }

    @Test
    fun whatOpensAboveWetInkLiesAboveIt() {
        show(SplitViewState())
        rest()
        // the pen is down where the menu will be
        pen(MotionEvent.ACTION_DOWN, 900f, 120f)
        for (i in 1..20) pen(MotionEvent.ACTION_MOVE, 900f + 15f * i, 120f + 6f * i)
        frames.skip()
        assertFalse(frames.overlayDrawn)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(text(R.string.action_more)).performSemanticsAction(SemanticsActions.OnClick)
        var below = 0
        repeat(20) {
            compose.mainClock.advanceTimeByFrame()
            val shown = frames.next()
            if (frames.overlayDrawn) below++
            // the ripple of the button goes on from picture to picture
            assertAsInTheCanvas("frame $it of the menu", shown, limit = 4)
        }
        assertTrue("the ink went below the menu", below > 0)
        assertTrue("wet all the time", wetIn(frames.canvases()[0]))
        compose.mainClock.autoAdvance = true
        pen(MotionEvent.ACTION_UP, 1200f, 240f)
        rest()
    }

    @Test
    fun theSplitViewKeepsTheInkInItsPane() {
        val split = SplitViewState(b.id, 0.5f)
        show(split)
        rest()
        assertEquals(2, frames.inkViews().size)
        val gap = frames.place(frames.canvases()[1]).left
        assertEquals("free in the left pane", 24 to 0, line(200f, 300f, 420f, 380f, limit = SHADE, what = "left"))
        assertEquals("free in the right pane", 24 to 0, line(gap + 100f, 300f, gap + 320f, 380f, limit = SHADE, what = "right"))
        // out of the pane, over the gap and into the other one; past the handle
        val (_, over) = line(gap - 120f, 250f, gap + 120f, 260f, limit = SHADE, what = "over the gap")
        assertTrue("$over", over > 5)
        line(gap - 60f, 400f, gap + 60f, 402f, limit = SHADE, what = "over the handle")
        assertEquals(3, count(frames.canvases()[0]))
        assertEquals(1, count(frames.canvases()[1]))
        // the divider is moved: the panes take their ink with them
        split.settleAt(2f / 3f)
        rest()
        val moved = frames.place(frames.canvases()[1]).left
        assertTrue("$gap -> $moved", moved > gap + 100)
        assertEquals("free where the other pane was", 24 to 0, line(gap - 40f, 500f, gap + 60f, 560f, limit = SHADE, what = "left, wider"))
        assertEquals("free in the narrow pane", 24 to 0, line(moved + 60f, 300f, moved + 260f, 380f, limit = SHADE, what = "right, narrower"))
    }

    @Test
    fun onTheSetSquareTheInkIsOnItsOwnAndUnderTheGlass() {
        show(SplitViewState())
        rest()
        val c = frames.canvases()[0].controller
        compose.runOnUiThread { c.setSquare.set(true) }
        waitUntil(message = "the set square") { c.setSquare.square != null }
        rest()
        // the pose is where the zero mark lies; from there the long edge goes to both sides and the tip is above
        val square = c.setSquare.square!!
        val x = c.toScreenX(square.ps, square.pose[0])
        val y = c.toScreenY(square.ps, square.pose[1])
        val half = SetSquareShape.HALF_MM * SetSquareShape.PT_PER_MM * c.viewport.scale
        // the glass is drawn once more where there is ink: that is rounded once more, and an edge is cut elsewhere
        fun draw(x0: Float, y0: Float, x1: Float, y1: Float, what: String) =
            assertEquals(what, 24 to 0, line(x + half * x0, y + half * y0, x + half * x1, y + half * y1, what = what, limit = 2, few = 8))
        draw(-0.95f, -0.8f, -0.6f, -0.6f, "beside its left edge")
        draw(0.6f, -0.8f, 0.95f, -0.6f, "beside its right edge")
        draw(-0.3f, -0.3f, 0.3f, -0.35f, "on the glass")
        draw(-0.9f, -0.5f, -0.1f, -0.5f, "from beside it onto it")
        // along the edge it is caught, and lies where the shadow of the glass is
        draw(-0.3f, 0.006f, 0.3f, 0.012f, "along the edge")
        assertEquals(5, count(frames.canvases()[0]))
        // put away it covers nothing any more
        compose.runOnUiThread { c.setSquare.putAway() }
        rest()
        assertEquals("where it was", 24 to 0, line(x - half * 0.3f, y - half * 0.4f, x + half * 0.3f, y - half * 0.45f, what = "without it"))
    }

    @Test
    fun thePenReachesThePageThroughItsInk() {
        show(SplitViewState())
        rest()
        repeat(3) { line(500f, 300f + it, 600f, 320f + it, what = "over and over") }
        assertEquals(3, count(frames.canvases()[0]))
        // the dot of the hovering pen is on the way as well, and lets the pen through
        pen(MotionEvent.ACTION_HOVER_ENTER, 500f, 300f)
        for (i in 0..5) {
            pen(MotionEvent.ACTION_HOVER_MOVE, 500f + 10f * i, 300f)
            val shown = frames.next()
            assertTrue("the dot at $i", wetIn(frames.canvases()[0]) && area.contains(500 + 10 * i, 300))
            assertAsInTheCanvas("the dot at $i", shown)
        }
        frames.skip()
        pen(MotionEvent.ACTION_HOVER_MOVE, 580f, 300f)
        frames.skip()
        assertTrue("only the dot is drawn", frames.inkViewDrawn && !frames.overlayDrawn)
        pen(MotionEvent.ACTION_HOVER_EXIT, 580f, 300f)
        rest()
        assertFalse("and it goes", wetIn(frames.canvases()[0]))
        line(560f, 290f, 640f, 330f, what = "where the dot was")
        assertEquals(4, count(frames.canvases()[0]))
    }

    private companion object {
        /**
         * What a half of the split view draws is cut by round corners. Without a GPU that takes another
         * way through the edges of a line, which come out a shade lighter or darker.
         */
        const val SHADE = 8
    }
}
