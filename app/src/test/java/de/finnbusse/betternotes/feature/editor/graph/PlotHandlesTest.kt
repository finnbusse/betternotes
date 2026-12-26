package de.finnbusse.betternotes.feature.editor.graph

import android.view.accessibility.AccessibilityManager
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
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
    private val guest = PlotGuest(session, page, MeasurePillState(), PLAIN, background = AtOnce, main = AtOnce)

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

    @Test
    fun aCurveIsReadFromPlaceToPlaceAndHasCrossesThere() = runAndroidComposeUiTest<ComponentActivity> {
        val session = testSession().press("− 3 x + x xⁿ 3")
        val guest = PlotGuest(session, page, MeasurePillState(), PLAIN, background = AtOnce, main = AtOnce)
        guests.add(guest)
        guest.sync()
        page.frames(guests)
        setContent { Box(Modifier.fillMaxSize()) { PlotHandles(guest) } }
        waitForIdle()
        onAllNodes(hasContentDescription("Kurve", substring = true)).assertCountEquals(0)
        shadowOf(activity!!.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        waitForIdle()

        fun curve() = onNodeWithContentDescription("Kurve f, 5 Stellen")
        fun state() = curve().fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        fun turn(label: String) {
            val action = curve().fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
            assertEquals(label, action.label)
            runOnUiThread { action.action() }
            page.frames(guests)
            waitForIdle()
        }
        val said = ArrayList(listOf(state()))
        for (i in 1..4) {
            curve().performSemanticsAction(SemanticsActions.SetProgress) { it(i.toFloat()) }
            waitForIdle()
            said += state()
        }
        assertEquals(
            listOf("Nullstelle, ungefähr −1,73, 0", "Hochpunkt, −1, 2", "Wendepunkt, Nullstelle und Schnittpunkt mit der y-Achse, 0, 0", "Tiefpunkt, 1, −2", "Nullstelle, ungefähr 1,73, 0"), said,
        )
        curve().performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        waitForIdle()
        val at = guest.curves.single().at
        assertEquals("it lies on the place", at, curve().fetchSemanticsNode().boundsInRoot.center.rounded(at))
        turn("Kreuz setzen")
        assertEquals(1.0, session.crosses.single().x, 0.0)
        assertEquals("Tiefpunkt, 1, −2", state())
        turn("Kreuz entfernen")
        assertEquals(emptyList<GraphCross>(), session.crosses)
        turn("Kreuz setzen")
        session.undo()
        guest.sync()
        page.frames(guests)
        assertEquals("one step of undo", emptyList<GraphCross>(), session.crosses)
    }

    @Test
    fun theSliderOfAnOpenGraphIsCountedAndTyped() = runAndroidComposeUiTest<ComponentActivity> {
        val session = testSession().press("a x")
        val guest = PlotGuest(session, page, MeasurePillState(), PLAIN, background = AtOnce, main = AtOnce)
        guests.add(guest)
        guest.sync()
        page.frames(guests)
        setContent { Box(Modifier.fillMaxSize()) { PlotHandles(guest) } }
        shadowOf(activity!!.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        waitForIdle()
        onNodeWithContentDescription("Regler a, 1, von −3 bis 3").performSemanticsAction(SemanticsActions.SetProgress) { it(11f) }
        page.frames(guests)
        waitForIdle()
        val slider = onNodeWithContentDescription("Regler a, 1,1, von −3 bis 3").fetchSemanticsNode()
        assertEquals(guest.sliderNodes.single().at, slider.boundsInRoot.center.rounded(guest.sliderNodes.single().at))
        val enter = slider.config[SemanticsActions.CustomActions].single()
        assertEquals("Wert eingeben", enter.label)
        runOnUiThread { enter.action() }
        assertTrue(session.current is GraphLine.Value)
    }

    /** [near] when this is less than a px from it: they are placed on whole ones. */
    private fun Offset.rounded(near: Offset) = if ((this - near).getDistance() < 1.5f) near else this
}
