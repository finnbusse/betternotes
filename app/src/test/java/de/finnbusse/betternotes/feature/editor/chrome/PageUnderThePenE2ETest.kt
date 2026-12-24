package de.finnbusse.betternotes.feature.editor.chrome

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.editor.SplitViewTestBase
import de.finnbusse.betternotes.testing.Devices
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Whatever opens or lands beside the page of the real editor: under the pen it stands still. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class PageUnderThePenE2ETest : SplitViewTestBase() {
    /** Where the first page is in its window, and how large. */
    private data class Place(val x: Float, val y: Float, val width: Float)

    private var down = 0L

    @Before
    fun open() {
        setUp()
        show(SplitViewState())
        compose.mainClock.autoAdvance = false
    }

    private fun place(): Place = canvases()[0].controller.run {
        val page = slots[0]
        Place(toScreenX(page, 0f), toScreenY(page, 0f), toScreenX(page, page.entity.width) - toScreenX(page, 0f))
    }

    private fun frame(count: Int = 1) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
    }

    private fun rest() {
        compose.mainClock.autoAdvance = true
        repeat(3) {
            compose.waitForIdle()
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun touch(action: Int, tool: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) down = now
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f; size = 0.05f; touchMajor = 4f; touchMinor = 4f })
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
        val e = MotionEvent.obtain(down, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
        compose.activity.window.decorView.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun pen(action: Int, x: Float, y: Float) = touch(action, MotionEvent.TOOL_TYPE_STYLUS, x, y)

    /** A level line of the pen, a sample in every frame; the page must not move by a hair. */
    private fun levelLine(what: String) {
        pen(MotionEvent.ACTION_DOWN, 420f, 400f)
        val before = place()
        for (i in 1..24) {
            frame()
            assertEquals("$what, frame $i under the pen", before, place())
            pen(MotionEvent.ACTION_MOVE, 420f + 10f * i, 400f)
        }
        pen(MotionEvent.ACTION_UP, 660f, 400f)
        assertEquals(what, before, place())
    }

    private fun press(label: Int) {
        compose.onAllNodesWithContentDescription(text(label)).onFirst().performSemanticsAction(SemanticsActions.OnClick)
    }

    /** Takes the toolbar with a finger and lets it go at [x], [y]. */
    private fun drop(x: Float, y: Float) {
        val grip = compose.onAllNodesWithContentDescription(text(R.string.editor_toolbar_collapse)).onFirst().fetchSemanticsNode().boundsInRoot.center
        touch(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, grip.x, grip.y)
        for (i in 1..12) {
            frame()
            touch(MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_FINGER, grip.x + (x - grip.x) * i / 12, grip.y + (y - grip.y) * i / 12)
        }
        frame()
        touch(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, x, y)
    }

    /** From [change] on the pen comes down after [lag] frames, and a page that has rested is where it is without a pen. */
    private fun check(what: String, change: () -> Unit, undo: () -> Unit) {
        rest()
        val home = place()
        change()
        rest()
        val there = place()
        assertTrue("$what moves the page: $home", there != home)
        for (lag in intArrayOf(0, 3, 6, 30)) {
            undo()
            rest()
            val from = place()
            change()
            frame(lag)
            levelLine("$what $lag frames before")
            val held = place()
            // The pen may come back at once: only when it rests the page goes the rest of its way, once and softly.
            frame(20)
            assertEquals("$what: too early for the page", held, place())
            val way = (1..60).map { frame(); place().width }
            assertTrue("$what glides on: $way", lag == 30 || way.distinct().size > 6)
            rest()
            assertEquals("$what $lag: from $from", there.width, place().width, 0.5f)
        }
    }

    @Test
    fun aPanelThatOpensLeavesThePageUnderThePenAlone() = check(
        "the panel of pages",
        change = { press(R.string.editor_pages) },
        undo = { press(R.string.editor_pages) },
    )

    @Test
    fun aToolbarThatIsDroppedAtASideLeavesThePageUnderThePenAlone() = check(
        "the toolbar at the end",
        change = { drop(1255f, 400f) },
        undo = { drop(640f, 780f) },
    )
}
