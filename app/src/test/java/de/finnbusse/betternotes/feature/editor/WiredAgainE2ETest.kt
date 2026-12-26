package de.finnbusse.betternotes.feature.editor

import android.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.EarlierState
import de.finnbusse.betternotes.core.data.StateRestored
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.graph.KnobSpot
import de.finnbusse.betternotes.feature.editor.graph.PlotArea
import de.finnbusse.betternotes.feature.editor.graph.PlotSheet
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.feature.editor.graph.seen
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A graph that is ink is tapped: the formula keyboard comes for it as it does for a new one, and the page makes way and goes back. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredAgainE2ETest : WiredEditorBase() {
    private val keyboard get() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Formeltastatur"))

    private fun CanvasEditorController.where() = viewport.run { listOf(scale, tx, ty) }

    private fun assertBack(what: String, was: List<Float>, c: CanvasEditorController) {
        val now = c.where()
        for (i in was.indices) assertEquals("$what: $was and $now", was[i], now[i], if (i == 0) 0.001f else 1f)
    }

    /** The graph of [term] with its origin at ([x], [y]) pt becomes ink. */
    private fun put(c: CanvasEditorController, term: String, x: Float, y: Float) {
        openGraph(c)
        compose.runOnUiThread { c.graphs.session!!.run { press(term); moveOrigin(x, y) } }
        rest()
        tapKey("Fertig")
        rest()
        pause()
        assertNull(c.graphs.session)
    }

    /** No second tap has come. */
    private fun wait(message: String, isTrue: () -> Boolean) {
        pause(400)
        waitUntil(message = message, condition = isTrue)
        rest()
    }

    /** A finger taps the page at ([x], [y]) pt. */
    private fun tap(c: CanvasEditorController, x: Float, y: Float) {
        val px = c.toScreenX(c.slots[0], x)
        val py = c.toScreenY(c.slots[0], y)
        contact(px, py, 0f, FINGER)
        rest()
    }

    private fun assertSeen(c: CanvasEditorController) {
        val s = c.graphs.session!!
        val a = PlotArea.of(s.originX, s.originY, s.tickX, s.tickY, s.range)
        val slot = c.slots[0]
        val (bars, below) = c.graphDesk.taken!!
        assertTrue("its upper end", c.toScreenY(slot, a.top) > bars.bottom)
        assertTrue("its lower end", c.toScreenY(slot, a.bottom) < below.top)
    }

    private fun first(c: CanvasEditorController) = seen((c.graphs.session!!.lines[0] as GraphLine.Function).formula)

    @Test
    fun aTapOnItsCurveBringsTheKeyboardAndLeavingItWritesNothing() {
        val c = open()
        put(c, "a x² − 3", 200f, 420f)
        c.view(0, 200f)
        val was = c.where()
        val ink = picture(page(c).handle)
        tap(c, 200f + CENTIMETRE, 420f + 2 * CENTIMETRE)
        wait("it is open") { c.graphs.session != null }
        keyboard.assertExists()
        assertTrue(c.graphs.session!!.isReopened)
        assertEquals("a·x{2}−3", first(c))
        compose.onNodeWithContentDescription("Formen").assertDoesNotExist()
        assertFalse("the page has made way", was == c.where())
        assertSeen(c)
        tapKey("Abbrechen")
        rest()
        keyboard.assertDoesNotExist()
        compose.onNodeWithText("Änderung verworfen").assertDoesNotExist()
        assertBack("closed", was, c)
        assertEquals("nothing was written", ink, picture(page(c).handle))
    }

    /** What was done to it is one step, or is gone with a word, and then the ink is what it was. */
    @Test
    fun whatIsChangedIsOneStepAndCanBeBroughtBack() {
        val c = open()
        put(c, "x² − 3", 200f, 420f)
        c.view(0, 200f)
        val ink = picture(page(c).handle)
        fun change() {
            tap(c, 200f + CENTIMETRE, 420f + 2 * CENTIMETRE)
            wait("it is open") { c.graphs.session != null }
            compose.runOnUiThread { c.graphs.session!!.press("⌫ 1 + 0 , 5 x") }
            rest()
        }
        change()
        tapKey("Abbrechen")
        awaitNode(hasText("Änderung verworfen"))
        assertEquals(ink, picture(page(c).handle))
        click("Rückgängig")
        waitUntil(message = "it is back") { c.graphs.session != null }
        rest()
        assertEquals("x{2}−1+0,5x", first(c))
        tapKey("Fertig")
        rest()
        assertNull(c.graphs.session)
        assertFalse(ink == picture(page(c).handle))
        tapKey("Rückgängig")
        rest()
        assertEquals("one step back", ink, picture(page(c).handle))
    }

    /** A tap on its letter in the line brings the knob back, and "Fertig" makes it ink. */
    @Test
    fun aKnobThatWasRubbedOutComesBackWithATapOnItsLetter() {
        val c = open()
        put(c, "a x² − 3", 200f, 420f)
        val handle = page(c).handle
        fun knob() = KnobSpot.read(NativeEngine.plotKnobs(handle)).single()
        val was = knob()
        val rub = NativeEngine.eraseBegin(handle, NativeEngine.ERASE_PIXEL, 6f, NativeEngine.KIND_ALL)
        NativeEngine.eraseMove(rub, FloatArray(2 * 20) { if (it % 2 == 0) was.x - 8f + it / 2 * .85f else was.y }, 20, FloatArray(4))
        NativeEngine.eraseEnd(rub)
        assertFalse(knob().isPullable)
        c.view(0, 200f)
        tap(c, 200f + CENTIMETRE, 420f + 2 * CENTIMETRE)
        wait("it is open") { c.graphs.session != null }
        val session = c.graphs.session!!
        assertFalse(PlotSheet.of(session)!!.letters.single().parts.isEmpty())
        awaitNode(hasContentDescription("a gleich 1", substring = true) and hasContentDescription("in f(x)", substring = true)).performClick()
        rest()
        assertTrue("it is whole", PlotSheet.of(session)!!.letters.single().parts.isEmpty())
        assertEquals("the cursor goes where he has tapped", session.lines.first(), session.current)
        tapKey("Fertig")
        rest()
        pause()
        assertTrue(knob().isPullable)
        assertEquals(was.x, knob().x, .01f)
        tapKey("Rückgängig")
        rest()
        assertFalse("one step back", knob().isPullable)
    }

    /**
     * The page becomes what it was some time ago while the graph is open, and has the same graph there, made of other
     * strokes: they are not seen below the open one, and are what "Fertig" changes.
     */
    @Test
    fun anEarlierStateBelowAnOpenGraphIsNotSeenBesideIt() {
        val c = open()
        put(c, "x² − 3", 200f, 420f)
        val pageId = c.slots[0].id
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        val old = app.files.pageFile(a.id, pageId).copyTo(File(app.context.cacheDir, "old-${System.nanoTime()}.bnp"))
        // a finger taps it at (1 | [y])
        fun change(y: Int, typed: String) {
            c.view(0, 200f)
            tap(c, 200f + CENTIMETRE, 420f - y * CENTIMETRE)
            wait("it is open") { c.graphs.session != null }
            compose.runOnUiThread { c.graphs.session!!.press(typed) }
            rest()
        }
        fun fertig() {
            tapKey("Fertig")
            rest()
            pause()
            assertNull(c.graphs.session)
        }
        // there and back: it says the same, and its strokes are new ones
        change(-2, "⌫ 2")
        fertig()
        change(-1, "⌫ 3")
        fertig()
        val strokes = strokes(c)
        change(-2, "⌫ 1")
        val session = c.graphs.session
        val done = runBlocking { app.pageHistory.restore(EarlierState(a.id, pageId, 0L, 0L, old)) }
        assertTrue("$done", done is StateRestored.Done)
        rest()
        capture("earlier_state_below_a_graph")
        assertSame("what was typed is still there", session, c.graphs.session)
        assertEquals("x{2}−1", first(c))
        // the old curve crosses the y axis at -3, and a little beside that there is nothing of the new one
        val (x, y) = c.toScreenX(c.slots[0], 200f + .35f * CENTIMETRE) to c.toScreenY(c.slots[0], 420f + 2.88f * CENTIMETRE)
        val here = seen(left(), Rect(x - 14, y - 14, x + 14, y + 14))
        val coloured = (0 until here.width).sumOf { i -> (0 until here.height).count { j -> here.getPixel(i, j).let { abs(Color.blue(it) - Color.red(it)) > 60 || Color.green(it) < 100 } } }
        assertEquals("the old curve is not seen", 0, coloured)
        fertig()
        assertEquals("and it is not there twice", strokes, strokes(c))
        c.view(0, 200f)
        tap(c, 200f + 2 * CENTIMETRE, 420f - 3 * CENTIMETRE)
        wait("it is open once more") { c.graphs.session != null }
        assertEquals("x{2}−1", first(c))
    }

    /** The keyboard stays where it is, the page goes to the other one, and in the end back to where it was. */
    @Test
    fun aTapOnAnotherGraphShowsThatOneInstead() {
        val c = open()
        put(c, "x² − 3", 200f, 230f)
        put(c, "− x² + 3", 200f, 620f)
        c.view(0, 40f, scale = 0.86f)
        val was = c.where()
        tap(c, 200f + CENTIMETRE, 230f + 2 * CENTIMETRE)
        wait("the first one") { c.graphs.session != null }
        val first = c.graphs.session
        assertSeen(c)
        // the other one is pushed into view by hand
        repeat(3) {
            val (bars, below) = c.graphDesk.taken!!
            val way = (bars.bottom + below.top) / 2 - c.toScreenY(c.slots[0], 620f)
            val from = if (way < 0) below.top - 150f else bars.bottom + 150f
            if (abs(way) > 60f) finger(left(), 40f, from, 40f, from + way.coerceIn(-500f, 500f))
            rest()
            pause()
        }
        val pushed = c.where()
        tap(c, 200f + CENTIMETRE, 620f - 2 * CENTIMETRE)
        wait("the second one") { c.graphs.session.let { it != null && it !== first } }
        assertNotSame(first, c.graphs.session)
        assertEquals("−x{2}+3", first(c))
        assertSeen(c)
        tapKey("Abbrechen")
        rest()
        assertFalse("he has moved the page himself", was == c.where())
        assertEquals("it goes back to where he had it", pushed[0], c.where()[0], 0.001f)
    }
}
