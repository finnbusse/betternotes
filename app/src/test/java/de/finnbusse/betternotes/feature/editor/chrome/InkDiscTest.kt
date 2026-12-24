package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The disc of ink behind the active tool, seen where it is dark in the toolbar. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class InkDiscTest : EditorMotionBase() {
    /** The middle of the disc, looked for above the icons, where it alone is dark. */
    private fun disc(): Float {
        val from = placeOf(R.string.editor_tool_pen)
        val to = placeOf(R.string.editor_tool_laser)
        val y = (from.center.y - 17f).toInt()
        val picture = picture()
        val dark = (from.left.toInt() - 24..to.right.toInt() + 24).filter { picture.light(it, y) < 90 }
        assertTrue("there is one disc: $dark", dark.isNotEmpty() && dark.last() - dark.first() < 48)
        return (dark.first() + dark.last() + 1) / 2f
    }

    private fun middleOf(label: Int) = placeOf(label).center.x

    @Test
    fun itGlidesToTheToolThatIsTapped() {
        show()
        val pen = middleOf(R.string.editor_tool_pen)
        val eraser = middleOf(R.string.editor_tool_eraser)
        assertEquals(pen, disc(), 1f)
        button(R.string.editor_tool_eraser).performClick()
        assertEquals("the tool is there before the disc", Tool.ERASER, controller.toolState.value.active)
        val way = (1..45).map {
            frame()
            disc() - (middleOf(R.string.editor_tool_pen) - pen)
        }
        assertTrue("on its way in several steps: $way", way.count { it > pen + 4f && it < eraser - 4f } >= 4)
        assertTrue("never against its way: $way", way.zipWithNext().take(12).all { (a, b) -> b >= a - 0.5f })
        assertTrue("it swings by no more than 4 dp: $way", way.all { it <= eraser + 5f })
        assertEquals(eraser, way.last(), 1f)
    }

    @Test
    fun anotherTapTurnsItRoundWhereItIs() {
        show()
        button(R.string.editor_tool_laser).performClick()
        frame(6)
        var at = disc()
        assertTrue("it is between the tools at $at", at > middleOf(R.string.editor_tool_highlighter) && at < middleOf(R.string.editor_tool_text))
        button(R.string.editor_tool_highlighter).performClick()
        assertEquals(Tool.HIGHLIGHTER, controller.toolState.value.active)
        repeat(60) {
            frame()
            val now = disc()
            // The laser is 276 dp away: it never leaps there and back.
            assertTrue("from $at to $now in one frame", abs(now - at) < 70f)
            at = now
        }
        assertEquals(middleOf(R.string.editor_tool_highlighter), at, 1f)
    }

    @Test
    fun aToolChosenInAnyOtherWayHasItAtOnce() {
        show()
        controller.selectTool(Tool.LASSO)
        frame(2)
        assertEquals(middleOf(R.string.editor_tool_lasso), disc(), 1f)
    }

    @Test
    fun everyToolIsSeenAgainAfterThePillWasFolded() {
        show()
        fun inked(label: Int): Boolean {
            val at = placeOf(label)
            val picture = picture()
            return (at.left.toInt()..at.right.toInt()).any { x -> (at.top.toInt()..at.bottom.toInt()).any { y -> picture.light(x, y) < 90 } }
        }
        val tools = ToolbarTools.map(::toolLabel).filter { it != R.string.editor_tool_pen }
        assertTrue(tools.all(::inked))
        button(R.string.editor_toolbar_collapse).performClick()
        frame(60)
        button(R.string.editor_toolbar_expand).performClick()
        // Looked at on its way: what was drawn when the disc still covered the tools must not stay.
        repeat(12) {
            frame()
            picture()
        }
        frame(48)
        assertEquals(tools, tools.filter(::inked))
    }

    @Test
    fun aChangeOfToolIsFeltOnceAndComposesNothingOnItsWay() {
        show()
        button(R.string.editor_tool_eraser).performClick()
        val busy = composedIn(60)
        assertEquals(listOf(HapticFeedbackType.SegmentTick), felt)
        assertTrue("composed in $busy of 60 frames", busy <= 10)
        // Coarser frames, as many compositions.
        button(R.string.editor_tool_shape).performClick()
        val before = changes()
        repeat(15) {
            compose.mainClock.advanceTimeBy(64)
            compose.waitForIdle()
        }
        assertTrue("composed ${changes() - before} times", changes() - before <= 10)
    }

    @Test
    fun theQuickSettingsOfOneToolAreGoneBeforeThoseOfTheNextAreSeen() {
        show()
        val y = placeOf(R.string.editor_tool_pen).center.y.toInt()
        // The second colour of the pen is blue, that of the highlighter green.
        val x = (placeOf(R.string.editor_tool_laser).right + 1 + 6 + 20 + 40).toInt()
        fun blue(p: EditorMotionBase.Picture) = p[x, y].let { (it and 255) - (it shr 8 and 255) > 6 }
        fun green(p: EditorMotionBase.Picture) = p[x, y].let { (it shr 8 and 255) - (it and 255) > 6 }
        assertTrue(blue(picture()))
        button(R.string.editor_tool_highlighter).performClick()
        val seen = (1..30).map {
            frame()
            picture().let { blue(it) to green(it) }
        }
        assertTrue(seen.none { it.first && it.second })
        assertEquals("the green comes when the blue is gone and stays", seen.lastIndexOf(seen.last { it.first }) + 1, seen.indexOfFirst { it.second })
        assertTrue(seen.last().second)
    }

    @Test
    fun theQuickSettingsAlwaysHaveTheRoomTheyNeed() {
        show()
        button(R.string.editor_tool_highlighter).performClick()
        settle()
        val home = placeOf(R.string.editor_insert).left
        button(R.string.editor_tool_pen).performClick()
        settle()
        button(R.string.editor_tool_highlighter).performClick()
        val way = (1..60).map {
            frame()
            placeOf(R.string.editor_insert).left
        }
        assertTrue("the last colour is cut: $way", way.all { it >= home - 1f })
        assertEquals(home, way.last(), 0.5f)
    }
}
