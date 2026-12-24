package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.chrome.rows.MakeRoomRow
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The grip of making room as a layer: what TalkBack reads and does there, and that it takes no touches; where the pill beside it stands. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w800dp-h600dp-land-mdpi")
class MakeRoomGripTest {
    @get:Rule
    val compose = createComposeRule()

    private val grip = RoomGripState().apply {
        x = 600f
        y = 300f
        alpha = 1f
        isShown = true
        stepsUp = 1
        stepsDown = 4
    }

    @Test
    fun talkBackMovesItByLinesAndIsDone() {
        val steps = ArrayList<Int>()
        var done = 0
        grip.onStep = { steps += it }
        grip.onDone = { done++ }
        compose.setContent { TestApp(testContainer()) { MakeRoomGrip(grip) } }
        val node = compose.onNodeWithContentDescription("Platz schaffen").fetchSemanticsNode()
        val range = node.config[SemanticsProperties.ProgressBarRangeInfo]
        // one adjustment is a step of the range, and there are as many between its ends as lines
        assertEquals(ProgressBarRangeInfo(0f, -1f..4f, 4), range)
        assertEquals("no share of a way is read", "", node.config[SemanticsProperties.StateDescription])
        assertEquals(LiveRegionMode.Polite, node.config[SemanticsProperties.LiveRegion])
        node.config[SemanticsActions.SetProgress].action!!.invoke(1f)
        node.config[SemanticsActions.SetProgress].action!!.invoke(9f)
        assertEquals(listOf(1, 4), steps)
        val action = node.config[SemanticsActions.CustomActions].single()
        assertEquals("Fertig", action.label)
        assertTrue(action.action())
        assertEquals(1, done)
        grip.value = "+2 Zeilen"
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Platz schaffen, +2 Zeilen").assertExists()
        grip.isShown = false
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Platz schaffen, +2 Zeilen").assertDoesNotExist()
    }

    @Test
    fun whatLiesUnderItGetsTheTouches() {
        val taps = ArrayList<Offset>()
        compose.setContent {
            TestApp(testContainer()) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().testTag("canvas").pointerInput(Unit) { detectTapGestures { taps += it } })
                    MakeRoomGrip(grip)
                }
            }
        }
        compose.onNodeWithTag("canvas").performTouchInput { click(Offset(600f, 300f)) }
        assertEquals(listOf(Offset(600f, 300f)), taps)
        val bounds = compose.onNodeWithContentDescription("Platz schaffen").fetchSemanticsNode().boundsInRoot
        assertEquals("its middle is on the end of the line", Offset(600f, 300f), bounds.center)
    }

    @Test
    fun thePillStandsBetweenTheLineAndTheGrip() {
        var moves = 0
        val place = PlaceOnLine { moves++ }
        place.gripX = 600f
        place.y = 300f
        place.start = 100f
        val room = PillRoom(Rect(0f, 0f, 800f, 600f), listOf(Rect(0f, 520f, 800f, 600f)), Density(1f))
        assertEquals(Offset(458f, 278f), place.at(IntSize(110, 44), room))
        assertEquals("the line ends 8 dp before it", 458f, place.edge, 0f)
        // it grows to the left
        assertEquals(Offset(308f, 278f), place.at(IntSize(260, 44), room))
        assertEquals(308f, place.edge, 0f)
        assertEquals(2, moves)
        // the toolbar keeps its 12 dp
        place.y = 500f
        assertEquals(Offset(458f, 464f), place.at(IntSize(110, 44), room))
        // a short column: the pill lies above the line, 12 dp away
        place.y = 300f
        place.start = 455f
        assertEquals(Offset(458f, 244f), place.at(IntSize(110, 44), room))
        assertTrue(place.edge.isNaN())
        // and so it does where words that are pulled begin close below the line
        place.start = 100f
        place.firstBelow = 10f
        place.firstLeft = 120f
        place.firstRight = 470f
        assertEquals(Offset(458f, 244f), place.at(IntSize(110, 44), room))
        place.firstRight = 450f
        assertEquals("they end before it", Offset(458f, 278f), place.at(IntSize(110, 44), room))
        place.firstRight = 470f
        place.firstBelow = 24f
        assertEquals("they begin below it", Offset(458f, 278f), place.at(IntSize(110, 44), room))
        place.start = 455f
        // at the top it cannot go up any further
        place.y = 20f
        assertEquals(Offset(458f, 12f), place.at(IntSize(110, 44), room))
    }

    @Test
    fun theRowSaysWhatItDoes() {
        var clicks = 0
        compose.setContent { TestApp(testContainer()) { MakeRoomRow({ clicks++ }) } }
        compose.onNodeWithText("Platz schaffen").performClick()
        assertEquals(1, clicks)
    }
}
