package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bar of a recording finds its place where the toolbar and the page leave one: they stay where they are, to the pixel. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class RecordingPlaceTest : EditorMotionBase() {
    private fun Int.px(): Float = with(compose.density) { this@px.dp.toPx() }

    /** The bar while recording: its row is as high as a pill needs, with the last button 12 dp from its end. */
    private fun recordingBar(): Rect {
        val time = placeOf("2:14")
        val stop = placeOf(R.string.audio_stop_recording)
        return Rect(time.left - 44.px(), stop.center.y - 32.px(), stop.right + 12.px(), stop.center.y + 32.px())
    }

    private fun playerBar(): Rect {
        val close = placeOf(R.string.audio_close_player)
        val time = placeOf("10:12")
        return Rect(time.left - 20.px(), minOf(time.center.y - 32.px(), close.center.y - 32.px()), close.right + 12.px(), close.center.y + 32.px())
    }

    /** The button that stays when the toolbar is folded. */
    private val tool: Int get() = if (chrome.toolbarCollapsed) R.string.editor_toolbar_expand else R.string.editor_tool_pen

    /** What must not move: the toolbar, its first button and the room of the page. */
    private fun still(): List<Float> = listOf(
        chrome.dockBounds.left, chrome.dockBounds.top, chrome.dockBounds.right, chrome.dockBounds.bottom,
        placeOf(tool).left, placeOf(tool).top,
        padding.calculateTopPadding().value, padding.calculateBottomPadding().value,
        padding.calculateLeftPadding(LayoutDirection.Ltr).value, padding.calculateRightPadding(LayoutDirection.Ltr).value,
    )

    /** A recording begins, is played, begins again and ends: with the toolbar at each edge, open and folded. */
    private fun nothingMoves() {
        show()
        for (folded in listOf(false, true)) for (edge in ToolbarAnchor.entries) {
            compose.runOnUiThread {
                dock.anchor = edge
                chrome.toolbarCollapsed = folded
            }
            settle()
            val home = still()
            for ((what, state) in listOf("recording" to recording(), "playing" to playing(), "recording again" to recording(), "nothing" to AudioState.Idle)) {
                audio(state)
                repeat(45) {
                    frame()
                    assertEquals("$edge, folded: $folded, $what, frame $it", home, still())
                }
            }
        }
    }

    @Test
    fun neitherTheToolbarNorThePageMoves() = nothingMoves()

    @Test
    @Config(qualifiers = Devices.TABLET_PORTRAIT)
    fun norUpright() = nothingMoves()

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun norOnThePhone() = nothingMoves()

    @Test
    fun itLiesUnderTheToolbarInItsMiddle() {
        show(anchor = ToolbarAnchor.TOP)
        audio(recording())
        settle()
        val dock = chrome.dockBounds
        assertEquals("the gap", 8.px(), recordingBar().top - dock.bottom, 0.5f)
        assertEquals("the middle", dock.center.x, recordingBar().center.x, 1f)
        audio(playing())
        settle()
        assertEquals("the gap of the player", 8.px(), playerBar().top - dock.bottom, 0.5f)
        // A tool that is folded away or chosen moves nothing.
        audio(recording())
        settle()
        val there = recordingBar()
        controller.selectTool(Tool.LASSO)
        settle()
        assertEquals("with a tool that has no settings", there, recordingBar())
        compose.runOnUiThread { chrome.toolbarCollapsed = true }
        settle()
        assertEquals("under the folded toolbar", there, recordingBar())
    }

    /** Where the settings of the pen have a pill of their own it lies under that one, whatever tool is active. */
    @Test
    @Config(qualifiers = Devices.PHONE)
    fun itLiesUnderBothRows() {
        show(anchor = ToolbarAnchor.TOP)
        audio(recording())
        settle()
        // The room of the second pill is 4 dp wider than the pill.
        assertEquals("the gap", 8.px(), recordingBar().top - (chrome.dockBounds.bottom - 4.px()), 0.5f)
        val there = recordingBar()
        controller.selectTool(Tool.LASSO)
        settle()
        assertEquals(there, recordingBar())
        audio(playing())
        settle()
        assertEquals("the player", there.top, placeOf("10:12").center.y - 32.px(), 1f)
    }

    @Test
    fun elsewhereItLiesUnderTheFirstRow() {
        show()
        audio(recording())
        for (edge in listOf(ToolbarAnchor.BOTTOM, ToolbarAnchor.START, ToolbarAnchor.END)) {
            compose.runOnUiThread { dock.anchor = edge }
            settle()
            assertEquals("$edge", (16 + 56 + 8).px(), recordingBar().top, 0.5f)
            assertEquals("$edge", compose.activity.window.decorView.width / 2f, recordingBar().center.x, 1f)
        }
    }

    /** It goes with the toolbar that gets another edge, and is never over it. */
    @Test
    fun itMakesRoomForAToolbarThatComesToTheTop() {
        show()
        audio(recording())
        settle()
        val high = recordingBar().top
        compose.runOnUiThread { dock.anchor = ToolbarAnchor.TOP }
        val tops = (1..60).map {
            frame()
            recordingBar().top
        }
        val steps = (listOf(high) + tops).zipWithNext { a, b -> b - a }
        assertEquals(high + 64.px(), tops.last(), 0.5f)
        assertTrue("in one go: $tops", steps.max() < 64.px() / 2)
        compose.runOnUiThread { dock.anchor = ToolbarAnchor.START }
        settle()
        assertEquals(high, recordingBar().top, 0.5f)
    }

    /** A toolbar at the side of a narrow window can reach up to it: then it moves aside, and all its buttons stay. */
    private fun leavesASideFree() {
        show()
        for (edge in listOf(ToolbarAnchor.START, ToolbarAnchor.END)) {
            compose.runOnUiThread { dock.anchor = edge }
            for (state in listOf(recording(), playing())) {
                audio(state)
                settle()
                val bar = if (state is AudioState.Recording) recordingBar() else playerBar()
                assertFalse("$edge: $bar over ${chrome.dockBounds}", bar.overlaps(chrome.dockBounds.inflate(7.px())))
                assertTrue("$edge: $bar in the window", bar.left >= 7.px() && bar.right <= compose.activity.window.decorView.width - 7.px())
                if (state is AudioState.Recording) assertEquals("the last button", 44.px(), placeOf(R.string.audio_stop_recording).width, 0.5f)
            }
        }
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun besideAToolbarOnThePhone() = leavesASideFree()

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    fun besideAToolbarOnASmallPhone() = leavesASideFree()

    /** What stands at a selection keeps clear of it, too. */
    @Test
    fun theBarOfASelectionKeepsClearOfIt() {
        show(tool = Tool.LASSO)
        audio(recording())
        controller.select(SelectionInfo("p", 3, NativeEngine.KIND_STROKE, Rect(500f, 220f, 760f, 300f)))
        settle()
        val bar = placeOf(R.string.action_duplicate)
        assertTrue("$bar over ${recordingBar()}", bar.top >= recordingBar().bottom + 8.px())
        assertTrue("it is below the selection: $bar", bar.top > 300f)
        audio(AudioState.Idle)
        settle()
        assertTrue("and above it again", placeOf(R.string.action_duplicate).bottom < 220f)
    }
}
