package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareDesk
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What TalkBack finds of the set square on the page. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
class SetSquareNodeTest {
    @get:Rule
    val folder = TemporaryFolder()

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
