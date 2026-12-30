package de.finnbusse.betternotes.feature.editor

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.PenHand
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.canvas.glassMmPerPt
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.testing.HandLettering
import org.junit.Assert.assertEquals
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

    /** A line around something is no step: whoever has read the message and wants the word back gets the word. */
    @Test
    fun whoSelectsSomethingSinceStillTakesTheWordBackFromThere() {
        val c = open()
        put(c)
        put(c, y = LOWER)
        scratch()
        assertEquals(letters, everything(c))
        pause()
        encircle(left(), t = LOWER - 32f, b = LOWER + 14f)
        assertEquals(letters, c.selection.value?.count)
        compose.onNode(hasText("Rückgängig")).performClick()
        rest()
        assertEquals("the word is back, and the scratch lies on it", 2 * letters + 1, everything(c))
        assertNull(c.selection.value)
        compose.runOnUiThread { c.undo() }
        rest()
        assertEquals("the line round the other one does not come any more", 2 * letters, everything(c))
    }

    @Test
    fun aStepOfAGraphIsNotTakenBackFromThere() {
        val c = open()
        put(c)
        scratch()
        openGraph(c)
        val graph = c.graphs.session!!
        assertEquals("it stands on the page and was not touched yet", 1, seen("Rückgängig"))
        val before = graph.steps
        type("2")
        assertEquals("the latest step is one of the graph", 0, seen("Rückgängig"))
        assertEquals("the rest can still be read", 1, seen(MESSAGE))
        compose.runOnUiThread { c.undo() }
        compose.waitForIdle()
        assertEquals(before, graph.steps)
        compose.onNode(hasText("Rückgängig")).performClick()
        rest()
        assertEquals("the word is back", letters + 1, everything(c))
        assertEquals("and the graph as it was", before, graph.steps)
    }

    @Test
    fun whatIsTypedIsNotTakenBackFromThere() {
        val c = open()
        put(c)
        scratch()
        assertEquals(1, seen("Rückgängig"))
        compose.runOnUiThread { c.textEditor.createAt(c.slots[0], page(c), 200f, 400f, TextPayload(""), centred = false) }
        compose.waitForIdle()
        assertEquals("undo would mean the text", 0, seen("Rückgängig"))
        assertEquals("the rest can still be read", 1, seen(MESSAGE))
        compose.runOnUiThread { c.textEditor.finish() }
        compose.waitForIdle()
        assertEquals("nothing was typed", 1, seen("Rückgängig"))
    }

    /** What has happened just now is said just now, and what is said only once has its time after that. */
    @Test
    fun whatHappensMeanwhileIsSaidFirst() {
        val c = open()
        put(c)
        scratch()
        assertEquals(1, seen(MESSAGE))
        c.emit(EditorEvent.Message("Kopie in Mathe LK"))
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(1, seen("Kopie in Mathe LK"))
        assertEquals(0, seen(MESSAGE))
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals(0, seen("Kopie in Mathe LK"))
        assertEquals(1, seen(MESSAGE))
        compose.onNode(hasText("Rückgängig")).performClick()
        rest()
        assertEquals("the word is back", letters + 1, everything(c))
        assertEquals("and there is nothing more to say", 0, seen(MESSAGE))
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

    /** The steps of a notebook are one row, and the line that has selected something is the last of them, wherever one asks for it. */
    @Test
    fun theLineThatHasSelectedSomethingComesBackFromEitherHalf() {
        setUp()
        show(SplitViewState(a.id))
        rest()
        val (one, two) = canvases().map { it.controller }
        put(one)
        pause()
        encircle(right())
        assertEquals(letters, everything(one))
        assertTrue(one.canUndo.value)
        compose.runOnUiThread { one.undo() }
        rest()
        assertEquals("the word stays, and the line is back", letters + 1, everything(two))
        assertNull(two.selection.value)
        // it has become a shape: what was drawn comes first, from either half as well
        compose.runOnUiThread { two.undo() }
        rest()
        assertEquals("the line as it was drawn", letters + 1, everything(one))
        compose.runOnUiThread { one.undo() }
        rest()
        assertEquals(letters, everything(two))
        // a stroke in the other half is the later step
        pause()
        encircle(right())
        write(left(), trace(300f, 300f, 360f, 300f))
        rest()
        compose.runOnUiThread { two.undo() }
        rest()
        assertEquals(letters, everything(one))
        compose.runOnUiThread { two.undo() }
        rest()
        assertTrue("and then the word goes: there is no line any more", everything(one) < letters)
    }

    @Test
    fun whatIsScribbledOutHereIsNoGhostThere() {
        setUp()
        show(SplitViewState(a.id))
        rest()
        val (one, two) = canvases().map { it.controller }
        put(one)
        pause()
        encircle(right())
        assertEquals(letters, two.selection.value?.count)
        pause()
        write(left(), one.scratch())
        // while it fades here, the other half goes back and forth
        compose.runOnUiThread { two.undo(); two.undo(); two.redo(); two.redo() }
        rest()
        assertEquals(0, everything(one))
        assertNull(two.selection.value)
        compose.runOnUiThread { one.undo() }
        rest()
        assertEquals(letters + 1, everything(two))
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

    /** Beside a graph that is being built its steps and the line round a word are taken back in their order. */
    @Test
    fun theLineRoundAWordAndTheStepsOfAGraphAreOneRow() {
        val c = open()
        put(c)
        openGraph(c, "0,5x")
        compose.runOnUiThread { c.graphs.session!!.moveOrigin(300f, 400f) }
        rest()
        val before = strokes(c)
        val graph = c.graphs.session!!
        val steps = graph.steps
        encircle(left())
        assertEquals(letters, c.selection.value?.count)
        compose.runOnUiThread { c.undo() }
        rest()
        assertEquals("the line is back", before + 1, strokes(c))
        assertEquals("and the graph is as it was", steps, graph.steps)
        compose.runOnUiThread { c.undo() }
        rest()
        assertEquals("as it was drawn", before + 1, strokes(c))
        compose.runOnUiThread { c.undo() }
        rest()
        assertEquals(before, strokes(c))
        assertEquals(steps, graph.steps)
        pause()

        encircle(left())
        type("2")
        rest()
        val typed = graph.steps
        assertTrue(typed > steps)
        compose.runOnUiThread { c.undo() }
        rest()
        assertEquals("what was typed since is the later step", typed - 1, graph.steps)
        assertEquals("no line comes", before, strokes(c))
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
        const val LOWER = 330f
        const val SIZE = 13f
        const val MESSAGE = "Durchgekritzelt und gelöscht. Abschalten kannst du das beim Radierer."
    }
}
