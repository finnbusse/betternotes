package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.canvas.differentPixels
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** A graph that is ink is opened again on the running canvas, changed, and is ink again; or it is left as it was. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class GraphAgainTest : KnobPage() {
    private val graphs get() = h.controller.graphs
    private val session get() = graphs.session!!
    private var other: CanvasHarness? = null
    private val events = ArrayList<EditorEvent>()

    @After
    fun closeOther() {
        other?.close()
    }

    private fun openPage(spec: String = spec()) {
        open(spec = spec)
        h.controller.scope.launch { h.controller.events.collect { events += it } }
        h.idle()
        // a hand is no finger as long as the pen may still be near
        frame(1000)
    }

    /** Where the graph f of [spec] is at [at]. */
    private fun onF(at: Float, x: Float = 200f, y: Float = 300f, a: Float = 1.5f) = Pair(x + at * TICK, y - (a * at * at - 2) * TICK)

    private fun tap(at: Pair<Float, Float>, on: CanvasHarness = h) {
        on.press(on.sx(at.first), on.sy(at.second))
        h.advance(40)
        on.lift()
        h.idle()
    }

    /** Lets time go by and every picture be made. */
    private fun pass(ms: Long) {
        frame(ms)
        waitUntil(message = "the picture of the graph") {
            h.advance(16)
            h.renderPages()
            graphs.guest == null || !graphs.graph!!.run { ink != null && !ink.isOut }
        }
        rest()
    }

    private fun openGraph(at: Pair<Float, Float> = onF(1f)) {
        tap(at)
        pass(400)
        assertNotNull("open", graphs.session)
    }

    /** How many graphs are above the page: 1 or none. */
    private fun shown(): Int = if (h.controller.guests.find(PlotGuest::class.java) == null) 0 else 1

    private fun texts(): List<String> = listOf(onF(1f)).map { (x, y) -> NativeEngine.plotAt(h.handle, x, y, 6f, FloatArray(11)) ?: "" }

    // -------------------------------------------------------------------------- the tap

    @Test
    fun aTapOnACurveShowsTheHandlesAtOnceAndOpensTheGraphWhenNoSecondOneComes() {
        openPage()
        keepSomethingToRedo()
        tap(onF(1f))
        assertNull("not yet", graphs.session)
        assertEquals("its handles are on their way", 1, shown())
        frame(200)
        assertNull("a second tap can still come", graphs.session)
        pass(200)
        assertTrue(session.isReopened)
        assertEquals("a·x²−2", (session.lines.first() as GraphLine.Function).formula.let(::seen).replace("{2}", "²"))
        assertSame("the cursor is behind the last line", session.lines.last(), session.current)
        assertUntouched("open")
    }

    @Test
    fun twoTapsMeanThePageAndNothingOpens() {
        openPage()
        val scale = h.controller.viewport.scale
        tap(onF(1f))
        h.advance(80)
        tap(onF(1f))
        pass(600)
        assertNull(graphs.session)
        assertTrue("zoomed", h.controller.viewport.scale > scale * 1.2f)
        assertEquals("the handles are gone", 0, shown())
    }

    @Test
    fun aTapAnswersOnlyWhereACurveIs() {
        openPage()
        tap(200f - 2.5f * TICK to 300f + 2.5f * TICK)
        pass(500)
        assertNull("beside it", graphs.session)
        tap(200f to 300f - 2.5f * TICK)
        pass(500)
        assertNull("an axis of a graph that has curves", graphs.session)
    }

    @Test
    fun whoeverReadsTypesOrDrawsWithTheFingerOpensNothing() {
        openPage()
        fun nothing(message: String) {
            tap(onF(1f))
            pass(500)
            assertNull(message, graphs.session)
        }
        h.controller.readOnly = true
        nothing("reading")
        h.controller.readOnly = false
        h.configure(settings = { it.copy(fingerDrawing = true, stylusSeen = false) }) { it.copy(active = Tool.HIGHLIGHTER) }
        nothing("a finger that draws")
        h.configure(settings = { it.copy(fingerDrawing = false, stylusSeen = true) }) { it.copy(active = Tool.TEXT) }
        nothing("text")
        h.controller.textEditor.finish()
        h.configure { it.copy(active = Tool.PEN) }
        h.hover(h.sx(400f), h.sy(500f))
        tap(onF(1f))
        assertEquals("the pen is near", 0, shown())
    }

    // -------------------------------------------------------------------------- closing

    @Test
    fun leftAsItWasNothingIsWritten() {
        openPage()
        keepSomethingToRedo()
        val before = h.renderPages()
        for ((name, end) in listOf<Pair<String, () -> Unit>>(
            "Fertig" to { assertTrue(graphs.insert()) },
            "Abbrechen" to { graphs.cancel() },
            "a tap beside" to { tap(420f to 600f); assertNotNull("only when no second tap comes", graphs.session); pass(400) },
        )) {
            openGraph()
            end()
            assertNull(name, graphs.session)
            pass(400)
            assertUntouched(name)
            assertEquals("$name: the picture", 0, differentPixels(before, h.renderPages(), 8))
            assertEquals(name, 0, shown())
        }
        assertTrue(events.none { it is EditorEvent.GraphDiscarded })
    }

    @Test
    fun whatIsChangedIsOneStepOfUndo() {
        openPage()
        val old = texts()
        val page = h.renderPages()
        openGraph()
        session.press("+ 1")
        pass(300)
        assertEquals("the ink is as it was", old, texts())
        assertTrue(graphs.insert())
        assertNull(graphs.session)
        pass(300)
        val new = texts()
        assertTrue(new.single(), "b*x+1" in new.single())
        assertTrue(differentPixels(page, h.renderPages(), 40) > 100)
        undo()
        assertEquals(old, texts())
        assertEquals("the picture of before", 0, differentPixels(page, h.renderPages(), 8))
        redo()
        assertEquals(new, texts())
        // days later it is changed once more
        openGraph()
        assertEquals("b·x+1", seen(session.lines.last().typed!!))
    }

    @Test
    fun changedItStaysOpenWhereverAFingerTaps() {
        openPage()
        put(spec(x = 200f, y = 620f))
        openGraph()
        session.press("+ 1")
        pass(100)
        val open = session
        tap(420f to 760f)
        pass(500)
        assertSame(open, graphs.session)
        tap(onF(1f, y = 620f))
        pass(500)
        assertSame(open, graphs.session)
    }

    @Test
    fun aTapOnAnotherGraphOpensThatOneInstead() {
        openPage()
        put(spec(x = 200f, y = 620f))
        frame(1000)
        val before = h.renderPages()
        openGraph()
        val first = session
        tap(onF(1f, y = 620f))
        assertSame("not yet", first, graphs.session)
        pass(400)
        assertNotSame(first, session)
        assertEquals(620f, session.originY, 0.05f)
        graphs.cancel()
        pass(300)
        assertEquals(0, differentPixels(before, h.renderPages(), 8))
    }

    @Test
    fun whatIsThrownAwayCanBeBroughtBack() {
        openPage()
        val old = texts()
        openGraph()
        session.press("+ 1 2 3")
        repeat(4) { session.pullEnd() }
        pass(200)
        assertTrue(session.isWorthKeeping)
        graphs.cancel()
        pass(300)
        val discarded = events.filterIsInstance<EditorEvent.GraphDiscarded>().single().graph
        assertNotNull("only the change", discarded.ink)
        assertEquals(old, texts())
        graphs.bringBack(discarded)
        pass(300)
        assertEquals(old, texts())
        assertTrue(graphs.insert())
        pass(300)
        assertTrue("b*x+123" in texts().single())
        undo()
        assertEquals(old, texts())
    }

    /** Another step of its own: an axis is longer. */
    private fun GraphSession.pullEnd() = setRange(AxisEnd.RIGHT, range.right + 1)

    // -------------------------------------------------------------------------- one row of undo

    @Test
    fun ownStepsAndInkAreTakenBackInTheirTurn() {
        openPage()
        h.stroke(trace(60f, 700f, 160f, 710f))
        rest()
        frame(1000)
        val n = h.count()
        openGraph()
        assertTrue("the ink from before", h.controller.canUndo.value)
        session.pullEnd()
        rest()
        h.stroke(trace(60f, 740f, 160f, 750f))
        rest()
        frame(1000)
        session.pullEnd()
        rest()
        assertEquals(n + 1, h.count())
        h.controller.undo(); rest()
        assertEquals("the second step", 4, session.range.right)
        assertEquals(n + 1, h.count())
        h.controller.undo(); rest()
        assertEquals("the ink", n, h.count())
        assertEquals(4, session.range.right)
        h.controller.undo(); rest()
        assertEquals("the first step", 3, session.range.right)
        assertFalse(session.isChanged)
        h.controller.redo(); rest()
        assertEquals(4, session.range.right)
        h.controller.redo(); rest()
        assertEquals(n + 1, h.count())
        h.controller.redo(); rest()
        assertEquals(5, session.range.right)
        repeat(3) { h.controller.undo(); rest() }
        h.controller.undo(); rest()
        assertEquals("the ink from before", n - 1, h.count())
        assertNotNull("the graph stays", graphs.session)
        assertFalse(session.isChanged)
    }

    @Test
    fun aStepBackThatChangesTheOpenGraphItselfClosesIt() {
        openPage()
        val old = texts()
        openGraph()
        session.press("+ 1")
        assertTrue(graphs.insert())
        pass(300)
        openGraph()
        h.controller.undo()
        h.idle()
        assertNull(graphs.session)
        pass(300)
        assertEquals(old, texts())
        assertTrue(events.none { it is EditorEvent.GraphDiscarded })
        assertTrue(h.controller.canRedo.value)
    }

    // -------------------------------------------------------------------------- eraser and lasso

    @Test
    fun anEraserOnTheOpenGraphClosesItFirstAndThenErases() {
        openPage()
        val old = texts()
        openGraph()
        session.press("+ 1")
        pass(200)
        h.configure { it.copy(active = Tool.ERASER, eraserMode = EraserMode.PIXEL, eraserRadius = 6f) }
        h.stroke(trace(420f, 700f, 440f, 720f))
        rest()
        assertNotNull("beside it nothing happens", graphs.session)
        val (x, y) = onF(-1f)
        h.stroke(trace(x - 20f, y + 60f, x, y, x + 1f, y - 5f))
        assertNull(graphs.session)
        rest()
        val now = NativeEngine.plotAt(h.handle, onF(1f).first, onF(1f).second, 6f, FloatArray(11))!!
        assertTrue(now, "b*x+1" in now && "gap" in now)
        undo()
        assertTrue("the graph without the gap", texts().single().let { "b*x+1" in it && "gap" !in it })
        undo()
        assertEquals(old, texts())
    }

    @Test
    fun aLassoAroundTheOpenGraphSelectsWhatItHasBecome() {
        openPage()
        openGraph()
        session.press("+ 1")
        pass(200)
        h.configure { it.copy(active = Tool.LASSO, lassoMode = LassoMode.FREEFORM) }
        h.stroke(trace(90f, 180f, 320f, 180f, 320f, 410f, 90f, 410f, 90f, 180f))
        assertNull(graphs.session)
        rest()
        assertEquals("both axes, both curves and more", h.controller.selectionState.slot, h.slot())
        val graph = h.controller.graphDesk.finished.selected()
        assertNotNull("all of it is known", graph)
        assertTrue(h.controller.graphDesk.finished.change(graph!!))
        pass(400)
        assertNull("the selection is gone", h.controller.selectionState.slot)
        assertEquals("b·x+1", seen(session.lines.last().typed!!))
    }

    // -------------------------------------------------------------------------- the value of a slider

    @Test
    fun aTapOnTheValueOfASliderOpensTheGraphWithThatLine() {
        openPage()
        val box = knob('a').box!!
        tap(box.center.x to box.center.y)
        pass(500)
        val line = session.current as GraphLine.Value
        assertEquals('a', line.slider.letter)
        assertEquals("1,5", seen(line.typed!!))
    }

    // -------------------------------------------------------------------------- others

    @Test
    fun anotherDeviceEndsItAndThePageIsWhatThatHasMade() {
        openPage()
        openGraph()
        session.press("+ 1")
        assertTrue(graphs.insert())
        pass(300)
        bytes()
        val there = app.earlierStates.keepPresent(docId, h.slot().id)!!
        val new = texts()
        undo()
        frame(1000)
        openGraph()
        session.pullEnd()
        assertTrue(kotlinx.coroutines.runBlocking { app.pageHistory.restore(there) } is de.finnbusse.betternotes.core.data.StateRestored.Done)
        h.idle()
        assertNull(graphs.session)
        pass(300)
        assertEquals(new, texts())
    }

    @Test
    fun inTheOtherHalfThePageShowsTheOldInkUntilItIsDone() {
        openPage()
        val other = openAgain().also { this.other = it }
        val before = other.renderPages()
        openGraph()
        session.press("+ 1")
        pass(300)
        assertEquals("still the old ink", 0, differentPixels(before, other.renderPages(), 8))
        assertNotNull(SharedPages.graphOn(docId, h.slot().id))
        assertTrue(graphs.insert())
        pass(300)
        waitUntil(message = "the tiles there") { h.advance(16); other.renderPages(); other.controller.isRenderIdle }
        assertTrue(differentPixels(before, other.renderPages(), 40) > 100)
    }

    @Test
    fun whateverIsWrittenToTheDiskMeanwhileIsTheOldInk() {
        openPage()
        val old = texts()
        val file = bytes()
        openGraph()
        session.press("+ 1")
        pass(200)
        val done = CoroutineScope(Dispatchers.Main).async { h.controller.flush() }
        waitUntil(message = "written") { done.isCompleted }
        assertNotNull("it stays open", graphs.session)
        assertArrayEquals(file, bytes())
        assertEquals(old, texts())
    }

    @Test
    fun aPenWritesBesideTheOpenGraph() {
        openPage()
        val n = h.count()
        openGraph()
        h.stroke(trace(60f, 700f, 160f, 710f), kind = PointerKind.STYLUS)
        rest()
        assertEquals(n + 1, h.count())
        assertNotNull(graphs.session)
        // it was no change of the graph
        assertFalse(session.isChanged)
    }

    // -------------------------------------------------------------------------- the end of the app

    @Test
    fun whenTheSystemEndsTheAppTheGraphIsThereAgainAsItWas() {
        openPage()
        val old = texts()
        openGraph()
        session.press("+ 1 0 +")
        val signs = seen(session.current.typed!!)
        val saved = h.controller.graphDesk.finished.saved()!!
        assertTrue("${saved.length} characters", saved.length < 4_000)
        ShadowChoreographer.setPaused(false)
        val page = h.slot().id
        h.close()
        waitUntil(message = "the page is closed") { h.advance(16); !app.pageStore.isOpen(page) }
        harness = null
        harness = CanvasHarness(app, docId, waitForPage = false)
        ShadowChoreographer.setPaused(true)
        waitUntil(message = "the page") { h.advance(16); h.slot().engine != null }
        assertNull(graphs.session)
        val done = CoroutineScope(Dispatchers.Main).async { h.controller.graphDesk.finished.resume(saved) }
        waitUntil(message = "resumed") { done.isCompleted }
        pass(300)
        assertEquals(signs, seen(session.current.typed!!))
        assertTrue(session.isReopened)
        assertTrue(session.isChanged)
        assertEquals("the page has the old ink", old, texts())
        session.press("⌫")
        assertTrue(graphs.insert())
        pass(300)
        assertTrue("b*x+10" in texts().single())
        undo()
        assertEquals("one step", old, texts())
    }

    private companion object {
        const val TICK = GraphSession.CENTIMETRE
    }
}
