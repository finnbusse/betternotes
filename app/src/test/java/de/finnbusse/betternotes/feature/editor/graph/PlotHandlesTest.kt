package de.finnbusse.betternotes.feature.editor.graph

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The handles as a screen reader finds them. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
class PlotHandlesTest {
    private val page = TestPlotCanvas()
    private val guests = PageGuests({ false }, { page.requestFrame() })
    private val session = testSession().press("x² − 3")
    private val guest = PlotGuest(session, page, MeasurePillState(), PlotGrid.PLAIN, background = AtOnce, main = AtOnce)

    @Before
    fun setUp() = warmUpNativeGraphics()

    @Test
    fun theyAreAdjustedTickByTickAndLieOnTheHandles() = runAndroidComposeUiTest<ComponentActivity> {
        guests.add(guest)
        guest.sync()
        page.frames(guests)
        setContent { Box(Modifier.fillMaxSize()) { PlotHandles(guest) } }

        val right = onNodeWithContentDescription("Rechtes Ende der x-Achse, 5")
        assertEquals("no percentage beside the number", "", right.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals(guest.nodes[AxisEnd.RIGHT.ordinal], right.fetchSemanticsNode().boundsInRoot.center.rounded(guest.nodes[AxisEnd.RIGHT.ordinal]))
        // one step of a screen reader is one tick
        val info = right.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(1f, (info.range.endInclusive - info.range.start) / (info.steps + 1), 0f)
        right.performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
        waitForIdle()
        page.frames(guests)
        assertEquals(6, session.range.right)
        val farther = onNodeWithContentDescription("Rechtes Ende der x-Achse, 6").fetchSemanticsNode()
        assertEquals(guest.nodes[AxisEnd.RIGHT.ordinal], farther.boundsInRoot.center.rounded(guest.nodes[AxisEnd.RIGHT.ordinal]))

        onNodeWithContentDescription("Linkes Ende der x-Achse, −5").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        waitForIdle()
        assertEquals("the axis can begin at 0", 0, session.range.left)
        onNodeWithContentDescription("Unteres Ende der y-Achse, −4").performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        waitForIdle()
        assertEquals(-3, session.range.bottom)
        onNodeWithContentDescription("Oberes Ende der y-Achse, 4").assertExists()

        // while a hand holds one, a screen reader has none of them
        val at = guest.nodes[AxisEnd.TOP.ordinal]
        guest.claim(at.x, at.y, PointerKind.FINGER)
        onNodeWithContentDescription("Oberes Ende der y-Achse, 4").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        assertEquals(4, session.range.top)
        guest.end(at.x, at.y, 0f, 0f, tap = false, cancelled = true)

        guest.leave()
        page.frames(guests)
        waitForIdle()
        onAllNodes(hasContentDescription("Achse", substring = true)).assertCountEquals(0)
    }

    /** [near] when this is less than a px from it: they are placed on whole ones. */
    private fun Offset.rounded(near: Offset) = if ((this - near).getDistance() < 1.5f) near else this
}
