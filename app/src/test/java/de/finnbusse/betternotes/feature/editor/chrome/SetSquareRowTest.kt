package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareDesk
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.chrome.rows.SetSquareRow
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.screenshot
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The switch of the set square in the shapes popover, and what TalkBack finds on the page. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
class SetSquareRowTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun theRowInBothThemes() {
        for (dark in listOf(false, true)) screenshot("setsquare_zeile" + if (dark) "_dunkel" else "", dark = dark) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                BnFloatingSurface(Modifier.width(344.dp), shape = RoundedCornerShape(28.dp)) {
                    Column(Modifier.padding(20.dp)) {
                        SetSquareRow(isOn = false, onChange = {})
                        SetSquareRow(isOn = true, onChange = {}, modifier = Modifier.padding(top = 16.dp))
                    }
                }
            }
        }
    }

    @Test
    fun theWholeRowSwitches() = runAndroidComposeUiTest(ComponentActivity::class.java) {
        var on by mutableStateOf(false)
        val container = testContainer()
        setContent { TestApp(container) { Box { SetSquareRow(on, { on = it }, Modifier.width(304.dp)) } } }
        onNode(isToggleable()).assertIsOff().assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
        onNode(isToggleable()).assertIsOn()
        assertTrue(on)
        onNode(isToggleable()).performClick()
        assertFalse(on)
    }

    @Test
    fun talkBackFindsItWhereItLies() = SetSquareDesk.tablet(folder.root, 0.8f).use { d ->
        d.lay(1280f, 900f)
        runAndroidComposeUiTest(ComponentActivity::class.java) {
            val container = testContainer()
            setContent { TestApp(container) { SetSquareNode(d.squares) } }
            onNodeWithContentDescription("Geodreieck, 0 Grad").assertExists()
            action("1 Grad nach rechts drehen")
            onNodeWithContentDescription("Geodreieck, 1 Grad").assertExists()
            repeat(3) { action("15 Grad nach rechts drehen") }
            action("1 Grad nach links drehen")
            val node = onNodeWithContentDescription("Geodreieck, 45 Grad").fetchSemanticsNode()
            assertEquals(45f, d.square.pose[2], 0f)
            // over the glass, as far as it is in view
            val spoken = checkNotNull(d.square.spoken)
            assertEquals(spoken.area.left, node.boundsInRoot.left, 1f)
            assertEquals(spoken.area.bottom, node.boundsInRoot.bottom, 1f)
            assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, node.config.getOrNull(SemanticsProperties.LiveRegion))

            // after a line along it the sign is said as well
            d.settle()
            d.pill.hide()
            val p = d.square.pose
            fun at(x: Float, y: Float) = d.on(d.left + p[0] * d.scale, d.top + p[1] * d.scale, p[2], x, y)
            val a = at(-20f, -0.3f)
            val b = at(30f, -0.3f)
            d.stroke(a.first, a.second, b.first, b.second)
            d.turn(89f, -57f, 12f, 57f, 12f)
            onNodeWithContentDescription("Geodreieck, 45 Grad").assertExists("not said while it is turned")
            val f = at(-57f, 12f)
            d.letGo(f.first, f.second)
            waitForIdle()
            onNodeWithContentDescription("Geodreieck, 45 Grad, senkrecht zur letzten Linie").assertExists()

            val cross = onNodeWithContentDescription("Geodreieck weglegen")
            val c = at(0f, SetSquareShape.CROSS_MM)
            assertEquals(c.first, cross.fetchSemanticsNode().boundsInRoot.center.x, 1f)
            assertEquals(96f, cross.fetchSemanticsNode().boundsInRoot.width, 1f)
            assertEquals(c.second, cross.fetchSemanticsNode().boundsInRoot.center.y, 1f)
            cross.performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertFalse(d.squares.isOn)
            onNodeWithContentDescription("Geodreieck weglegen").assertDoesNotExist()
            assertFalse(d.guests.claim(c.first, c.second, PointerKind.FINGER))
        }
    }

    private fun AndroidComposeUiTest<ComponentActivity>.action(label: String) {
        waitForIdle()
        val node = onNodeWithContentDescription("Geodreieck,", substring = true).fetchSemanticsNode()
        val action = node.config[SemanticsActions.CustomActions].single { it.label == label }
        runOnUiThread { action.action() }
        waitForIdle()
    }
}
