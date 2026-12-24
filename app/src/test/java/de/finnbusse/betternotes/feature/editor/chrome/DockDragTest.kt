package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.testing.Devices
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The toolbar on the finger, and what the page does meanwhile. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class DockDragTest : EditorMotionBase() {
    private val grip = R.string.editor_toolbar_collapse
    private val pen = R.string.editor_tool_pen

    /** The one button that is left of the folded toolbar. */
    private val folded = R.string.editor_toolbar_expand

    private fun room(): List<Dp> = with(padding) {
        listOf(calculateLeftPadding(LayoutDirection.Ltr), calculateTopPadding(), calculateRightPadding(LayoutDirection.Ltr), calculateBottomPadding())
    }

    private var finger = Offset.Zero

    private fun take(at: Offset = placeOf(grip).center) {
        finger = at
        compose.onRoot().performTouchInput { down(at) }
        // Past the slop: from here on it is on the finger.
        moveBy(Offset(0f, -30f))
    }

    private fun moveBy(way: Offset) {
        finger += way
        val to = finger
        compose.onRoot().performTouchInput { moveTo(to) }
        frame()
    }

    private fun moveTo(point: Offset, steps: Int = 12) {
        val way = (point - finger) / steps.toFloat()
        repeat(steps) { moveBy(way) }
    }

    private fun letGo() = compose.onRoot().performTouchInput { up() }

    @Test
    fun foldedItHangsOnTheFingerWhereverThatGoes() {
        show()
        take()
        moveTo(Offset(700f, 400f), steps = 30)
        val held = placeOf(folded).center - finger
        assertTrue("it is under the finger: $held", held.getDistance() < 28f)
        for (point in listOf(Offset(1270f, 60f), Offset(8f, 790f), Offset(640f, 300f))) {
            moveTo(point)
            val now = placeOf(folded).center - finger
            // A pixel, and what floating point makes of it.
            assertEquals("at $point", held.x, now.x, 1.01f)
            assertEquals("at $point", held.y, now.y, 1.01f)
        }
        letGo()
    }

    @Test
    fun itComesToTheFingerWhileItFoldsAndStaysThere() {
        show()
        var last = placeOf(pen).left
        take()
        repeat(40) {
            moveBy(Offset(6f, -6f))
            val button = placeOf(if (shown(folded)) folded else pen)
            assertTrue("no leap from $last to ${button.left}", abs(button.left - last) < 24f)
            last = button.left
            assertTrue("$finger beside ${chrome.dockBounds}", chrome.dockBounds.inflate(1f).contains(finger))
        }
        letGo()
    }

    @Test
    fun thePageWaitsAndGlidesOnce() {
        show()
        val before = room()
        take()
        frame(60)
        val composed = changes()
        moveTo(Offset(800f, 600f), steps = 40)
        assertEquals("the finger composes nothing", composed, changes())
        moveTo(Offset(640f, 300f), steps = 40)
        assertEquals("the edge it is meant for", ToolbarAnchor.TOP, dock.dragAnchor)
        assertEquals("the page has not moved", before, room())
        letGo()
        assertEquals(ToolbarAnchor.TOP, dock.anchor)
        val tops = (1..60).map {
            frame()
            room()[1].value
        }
        assertEquals(before[1] + 64.dp, room()[1])
        assertEquals(before[3] - 64.dp, room()[3])
        assertTrue("it glides: $tops", tops.distinct().size > 8)
        assertTrue("and does not come back: $tops", tops.zipWithNext().take(12).all { (a, b) -> b >= a })
    }

    /** Where the capsule begins at the right, and where the toolbar is that lands there. */
    private fun landsAtTheEnd(tool: Tool) {
        show(tool = tool)
        take()
        moveTo(Offset(1235f, 420f), steps = 30)
        assertEquals(ToolbarAnchor.END, dock.dragAnchor)
        val picture = picture()
        val x = 1280 - 16 - 28
        val top = (96 until 380).first { picture[x, it] != picture[x, 95] }
        val bottom = (710 downTo 460).first { picture[x, it] != picture[x, 95] }
        letGo()
        assertTrue("it flies from where it was let go", placeOf(folded).center.y > 360f)
        val tops = (1..90).map {
            frame()
            chrome.dockBounds.top
        }
        assertTrue("one way, up: $tops", tops.zipWithNext().all { (a, b) -> b <= a + 8f })
        assertEquals(ToolbarAnchor.END, dock.anchor)
        assertFalse(shown(folded))
        assertEquals(top.toFloat(), chrome.dockBounds.top, 1.5f)
        assertEquals(bottom + 1f, chrome.dockBounds.bottom, 1.5f)
        assertEquals(1280f - 16f, chrome.dockBounds.right, 0.5f)
    }

    @Test
    fun itLandsWhereTheCapsuleWasAndUnfoldsThere() = landsAtTheEnd(Tool.PEN)

    @Test
    fun theCapsuleKnowsHowLongTheToolbarIsWithEveryTool() = landsAtTheEnd(Tool.TEXT)

    @Test
    fun everyEdgeIsFeltOnceAndTheLandingToo() {
        show()
        take()
        moveTo(Offset(640f, 300f), steps = 20)
        assertEquals(listOf(HapticFeedbackType.GestureThresholdActivate), felt)
        moveTo(Offset(1250f, 300f), steps = 20)
        assertEquals(2, felt.size)
        letGo()
        frame(60)
        assertEquals(3, felt.size)
        assertEquals(ToolbarAnchor.END, fixture.container.settings.settings.value.toolbarAnchor)
    }

    @Test
    fun takenAgainOnItsWayItStaysWhereItIs() {
        show()
        take()
        moveTo(Offset(640f, 300f), steps = 20)
        letGo()
        frame(4)
        val at = placeOf(if (shown(folded)) folded else pen).center
        take(at)
        assertTrue(dock.isDragging)
        repeat(20) {
            assertTrue("$finger beside ${chrome.dockBounds}", chrome.dockBounds.inflate(1f).contains(finger))
            val now = placeOf(folded).center
            assertTrue("from $at to $now", (now - at).getDistance() < 48f)
            frame()
        }
        moveTo(Offset(640f, 700f), steps = 20)
        letGo()
        frame(90)
        assertEquals(ToolbarAnchor.BOTTOM, dock.anchor)
        assertEquals(800f - 16f, chrome.dockBounds.bottom, 0.5f)
    }

    @Test
    fun fromEveryEdgeItGoesToTheNext() {
        show()
        for ((edge, point) in listOf(
            ToolbarAnchor.TOP to Offset(420f, 90f),
            ToolbarAnchor.START to Offset(30f, 300f),
            ToolbarAnchor.BOTTOM to Offset(500f, 700f),
            ToolbarAnchor.END to Offset(1250f, 300f),
        )) {
            take()
            moveTo(point)
            letGo()
            frame(90)
            assertEquals(edge, dock.anchor)
            // Also those who remember places know where it is now.
            for (label in listOf(grip, pen, R.string.editor_insert)) {
                assertEquals(placeOf(label).topLeft, button(label).fetchSemanticsNode().positionInRoot)
            }
        }
    }

    @Test
    fun aSecondTapHalfWayUnfoldsItAgain() {
        show()
        val before = chrome.dockBounds
        button(grip).performClick()
        frame(5)
        tap(placeOf(folded).center)
        frame()
        frame(60)
        assertFalse(chrome.toolbarCollapsed)
        assertEquals(before, chrome.dockBounds)
    }

    @Test
    fun aToolbarThatGoesAwayOnTheFingerIsAtItsEdgeWhenItComesAgain() {
        show()
        val home = chrome.dockBounds
        take()
        moveTo(Offset(640f, 300f), steps = 10)
        chrome.focusMode = true
        frame(40)
        assertFalse(dock.isDragging)
        letGo()
        chrome.focusMode = false
        frame(60)
        assertEquals(ToolbarAnchor.BOTTOM, dock.anchor)
        assertEquals(home, chrome.dockBounds)
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun onAPhoneItGoesStraightFromTheBottomToTheTop() {
        show()
        take()
        moveTo(Offset(finger.x, 300f), steps = 20)
        assertEquals(ToolbarAnchor.TOP, dock.dragAnchor)
        letGo()
        frame(60)
        assertEquals(ToolbarAnchor.TOP, dock.anchor)
        // Both rows are there again, the tools above.
        assertTrue(placeOf(pen).bottom < chrome.dockBounds.bottom - 50f)
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun theQuickSettingsAboveCastNoShadowOnTheTools() {
        show()
        val marker = placeOf(R.string.editor_tool_highlighter)
        val between = ((marker.right + placeOf(R.string.editor_tool_eraser).left) / 2).toInt()
        val picture = picture()
        val lights = (marker.top.toInt()..marker.center.y.toInt()).map { picture.light(between, it) }
        assertEquals("$lights", setOf(lights.last()), lights.toSet())
    }

    @Test
    fun foldingComposesNothingOnItsWay() {
        show()
        button(grip).performClick()
        val busy = composedIn(60)
        assertTrue("composed in $busy of 60 frames", busy <= 16)
        button(folded).performClick()
        val again = composedIn(60)
        assertTrue("composed in $again of 60 frames", again <= 16)
    }
}
