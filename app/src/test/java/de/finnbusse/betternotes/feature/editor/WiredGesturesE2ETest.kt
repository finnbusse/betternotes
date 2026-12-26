package de.finnbusse.betternotes.feature.editor

import android.view.MotionEvent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.PenHand
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.canvas.glassMmPerPt
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.testing.HandLettering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the pen does by itself, in the whole editor: beside its messages, the other half, a graph and the set square. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredGesturesE2ETest : WiredEditorBase() {
    private val word = "Kraft"
    private val letters get() = HandLettering.strokes(word, X, Y, SIZE).size
    private val end = X + HandLettering.width(word, SIZE)

    private fun put(c: CanvasEditorController, x: Float = X, y: Float = Y) {
        PenHand.write(page(c).handle, word, x, y, SIZE)
        compose.runOnUiThread { c.applied(c.slots[0], floatArrayOf(x - 5, y - 40, x + 90, y + 20), 1) }
        rest()
    }

    private fun CanvasEditorController.scratch(x: Float = X, y: Float = Y) =
        PenHand.scratch(x - 4f, x - X + end, y - 25f, y + 1f, glassMmPerPt(viewport.scale, density))

    private fun scratch(view: CanvasHostView = left()) {
        write(view, view.controller.scratch())
        rest()
    }

    private fun seen(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    /** Around the word, and the pen rests there for [ms] before it is lifted. */
    private fun encircle(view: CanvasHostView, ms: Long = 1_100, l: Float = X - 12f, t: Float = Y - 32f, r: Float = end + 12f, b: Float = Y + 14f) {
        val c = view.controller
        val px = PenHand.ellipse(l, t, r, b).map { c.toScreenX(c.slots[0], it.x) to c.toScreenY(c.slots[0], it.y) }
        draw(view, px, lift = false)
        repeat((ms / FRAME).toInt()) { frame() }
        hand.lift(0)
        rest()
    }

    // ---------------------------------------------------------------- what is said about it

    @Test
    fun theFirstTimeItIsSaidAndCanBeTakenBack() {
        val c = open()
        put(c)
        scratch()
        assertEquals(0, everything(c))
        assertEquals(1, seen(MESSAGE))
        compose.onNode(hasText("Rückgängig")).performClick()
        rest()
        assertEquals("the word is back, and the scratch lies on it", letters + 1, everything(c))
        assertEquals("nothing more to say", 0, seen(MESSAGE))
        compose.runOnUiThread { c.undo() }
        assertEquals(letters, everything(c))
        pause()
        scratch()
        assertEquals(0, everything(c))
        assertEquals("it is said once", 0, seen(MESSAGE))
    }

    @Test
    fun whoWritesOnTakesNothingElseBackFromThere() {
        val c = open()
        put(c)
        scratch()
        assertEquals(1, seen("Rückgängig"))
        write(left(), trace(300f, 300f, 360f, 300f))
        compose.waitForIdle()
        assertEquals("the latest step is another one", 0, seen("Rückgängig"))
        assertEquals("the rest can still be read", 1, seen(MESSAGE))
        compose.runOnUiThread { c.undo() }
        compose.waitForIdle()
        assertEquals("now it is that again", 1, seen("Rückgängig"))
    }

    // ---------------------------------------------------------------- two halves

    @Test
    fun theOtherHalfWithTheSameNotebookLosesItToo() {
        setUp()
        show(SplitViewState(a.id))
        rest()
        val (one, two) = canvases().map { it.controller }
        put(one)
        // the word is selected in the other half
        tool(two, Tool.LASSO)
        write(right(), PenHand.ellipse(X - 12f, Y - 32f, end + 12f, Y + 14f))
        rest()
        assertEquals(letters, two.selection.value?.count)
        tool(two, Tool.PEN)
        pause()
        scratch(left())
        assertEquals(0, everything(one))
        assertNull("what is gone is not selected", two.selection.value)
        assertTrue(two.effects.isRunning.not())
        compose.runOnUiThread { two.undo() }
        rest()
        assertEquals("one history for both", letters + 1, everything(one))
    }

    @Test
    fun whatIsEncircledInAHalfIsSelectedThere() {
        setUp()
        show(SplitViewState(a.id))
        rest()
        val (one, two) = canvases().map { it.controller }
        put(one)
        pause()
        encircle(right())
        assertNull(one.selection.value)
        assertEquals(letters, two.selection.value?.count)
        assertEquals(letters, everything(one))
        assertEquals("the pen stays in the hand", Tool.PEN, two.tools.active)
    }

    // ---------------------------------------------------------------- a graph

    @Test
    fun overAnOpenGraphAScribbleStaysInk() {
        val c = open()
        put(c)
        openGraph(c, "0,5x")
        assertTrue(SharedPages.hasNewGraph(c.docId, c.slots[0].id, -Float.MAX_VALUE))
        val before = strokes(c)
        write(left(), c.scratch())
        rest()
        assertEquals("nothing goes", before + 1, strokes(c))
        assertNotNull("and the graph is still open", c.graphs.session)
        compose.runOnUiThread { c.undo() }
        rest()
        pause()
        tapKey("Fertig")
        rest()
        assertNull(c.graphs.session)
        pause()
        val ink = everything(c)
        scratch()
        assertEquals("beside a finished one it works as everywhere", ink - letters, everything(c))
    }

    @Test
    fun aCircleOnAGraphThatIsWorkedOnMarksSomethingThere() {
        val c = open()
        openGraph(c, "0,5x")
        compose.runOnUiThread { c.graphs.session!!.moveOrigin(200f, 300f) }
        rest()
        tapKey("Fertig")
        rest()
        pause()
        // a finger on the line opens it again: the ink is on the page and is worked on
        contact(c.toScreenX(c.slots[0], 200f + 2 * CENTIMETRE), c.toScreenY(c.slots[0], 300f - CENTIMETRE), 0f, FINGER)
        rest()
        pause(400)
        waitUntil(message = "it is open") { c.graphs.session != null }
        rest()
        assertNotNull(SharedPages.graphOn(c.docId, c.slots[0].id))
        val before = strokes(c)
        encircle(left(), l = 160f, t = 270f, r = 240f, b = 330f)
        assertNull("nothing of it is selected", c.selection.value)
        assertNotNull("and it stays open", c.graphs.session)
        assertEquals("a clean circle", before + 1, strokes(c))
    }

    // ---------------------------------------------------------------- the set square

    @Test
    fun alongTheSetSquareToAndFroIsALine() {
        val c = open()
        laySetSquare(c)
        val at = c.onGlass(-10f, -1f)
        val slot = c.slots[0]
        val x = c.toPageX(slot, at.first)
        val y = c.toPageY(slot, at.second)
        put(c, x, y)
        val ways = (0 until 8).flatMap { k -> c.along(Edge.LONG, if (k % 2 == 0) -14f else 25f, if (k % 2 == 0) 25f else -14f, steps = 12) }
        draw(left(), ways)
        rest()
        assertEquals("the word stays, and a line is there", letters + 1, everything(c))
    }

    private companion object {
        const val X = 100f
        const val Y = 220f
        const val SIZE = 13f
        const val MESSAGE = "Durchgekritzelt und gelöscht. Abschalten kannst du das beim Radierer."
    }
}
