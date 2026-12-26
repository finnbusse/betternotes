package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ToolState
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A graph that is ink becomes a session, and the session describes the ink it came from. */
@RunWith(AndroidJUnit4::class)
class GraphInkTest {
    private val dir: File = Files.createTempDirectory("bn-ink").toFile()
    private val page = NativeEngine.pageOpen(File(dir, "p.bnp").path)

    @After
    fun tearDown() {
        NativeEngine.pageClose(page)
        dir.deleteRecursively()
    }

    private fun commit(spec: String): String {
        assertTrue(NativeEngine.plotCommit(page, spec, 1L, FloatArray(4)) > 0)
        return at()!!
    }

    private fun at(): String? = NativeEngine.plotAt(page, 200f, 300f, 500f, FloatArray(11))
    private fun ink(session: GraphSession, kept: String = "") = PlotSheet.of(session)!!.inkText(kept)

    private fun open(text: String): GraphSession = GraphInk.read(text)!!.session(NativePlotEngine, ToolState().penPalette, PaperColors.WHITE, adaptInk = true)

    private fun replace(spec: String): Int {
        NativeEngine.plotLift(page, 200f, 300f, 500f, FloatArray(4))
        return NativeEngine.plotReplace(page, spec, 2L, FloatArray(4)).also { NativeEngine.plotDrop(page, FloatArray(4)) }
    }

    private fun full() = testSession().press("a x² − 3").apply {
        val f = lines.first() as GraphLine.Function
        countSlider('a', 5)
        placeSlider('a', 260f, -60f)
        addDerivative(f)
        addTangent(f)
        press("⌫ 1")
        addFunction()
        press("0 , 5 x + 1")
        addCross(GraphCross(Any(), f, 0.0, "0", PlaceKind.LOW, null, 0))
        addCross(GraphCross(Any(), f, 1.2345678, "1.2345678"))
    }

    @Test
    fun openedAndClosedNothingIsDifferent() {
        val text = commit(ink(full()))
        val session = open(text)
        assertEquals(listOf("Function", "Derivative", "Tangent", "Function"), session.lines.map { it::class.simpleName })
        assertEquals(listOf("a*x^(2)-3", "0,5x+1"), session.lines.filterIsInstance<GraphLine.Function>().map { it.drawn!!.term })
        assertEquals(Exact.read("1.5"), session.sliders.first { it.letter == 'a' }.value)
        assertEquals(listOf(PlaceKind.LOW, null), session.crosses.map { it.kind })
        assertEquals(1.2345678, session.crosses[1].x, 1e-9)
        assertTrue(!session.isChanged && session.isReopened)
        assertEquals("not a stroke is new", 0, replace(ink(session)))
    }

    @Test
    fun aChangedLetterChangesOnlyWhatItMoves() {
        val text = commit(ink(full()))
        val session = open(text)
        session.countSlider('a', 1)
        assertTrue(session.isChanged)
        assertTrue(replace(ink(session)) > 0)
        val now = at()!!
        assertTrue(now, "let a 1.6" in now)
        val same = { t: String -> t.lines().filter { it.startsWith("graph ff1b4fd8") || it.startsWith("axes") || it.startsWith("name ff1b") || it.startsWith("origin") } }
        assertEquals(same(text), same(now))
    }

    /** Rubs along ([x], [y]) to ([toX], [toY]) with an eraser that takes away what it touches. */
    private fun rub(x: Float, y: Float, toX: Float, toY: Float, radius: Float = 4f) {
        val rub = NativeEngine.eraseBegin(page, NativeEngine.ERASE_PIXEL, radius, NativeEngine.KIND_ALL)
        val n = 20
        val way = FloatArray(2 * n) { i -> if (i % 2 == 0) x + (toX - x) * (i / 2) / (n - 1) else y + (toY - y) * (i / 2) / (n - 1) }
        NativeEngine.eraseMove(rub, way, n, FloatArray(4))
        assertTrue(NativeEngine.eraseEnd(rub))
    }

    @Test
    fun whatIsRubbedOutStaysAwayUntilTheCurveIsAnother() {
        commit(ink(testSession().press("x² − 3")))
        // a piece of the parabola, and a number below the x axis
        rub(222f, 350f, 234f, 362f)
        rub(280f, 309f, 290f, 309f, 5f)
        val text = at()!!
        assertTrue(text, "gap " in text && "without x 3" in text)
        val session = open(text)
        assertEquals("opening mends nothing", 0, replace(ink(session)))
        session.press("+ 1")
        assertEquals(emptyList<Gap>(), PlotSheet.of(session)!!.curves.single().gaps)
        assertTrue(replace(ink(session)) > 0)
        val now = at()!!
        assertFalse("another curve is whole", "gap " in now)
        assertTrue("the axis is the same one", "without x 3" in now)
        val wide = open(now).apply { setRange(AxisEnd.RIGHT, 6) }
        assertTrue(replace(ink(wide)) > 0)
        assertTrue("and on a longer one the number would stand where it stood", "without x 3" in ink(wide) && "without x 3" in at()!!)
        val other = open(at()!!).apply { setUnits(TickUnit(2.0), TickUnit.ONE) }
        assertTrue(replace(ink(other)) > 0)
        assertFalse("with another unit it is another number", "without" in ink(other) || "without" in at()!!)
    }

    /** A knob that was rubbed out has this way back: his finger on the letter in the line. Undo takes it away again. */
    @Test
    fun aSliderIsWholeAgainWhenItsLetterWasTappedAndThatIsAStep() {
        commit(ink(full()))
        fun spot() = KnobSpot.read(NativeEngine.plotKnobs(page)).single()
        val knob = spot()
        open(at()!!).run {
            makeWhole('a')
            assertFalse("nothing was missing yet", canUndo() || isChanged)
        }
        rub(knob.x - 8f, knob.y, knob.x + 8f, knob.y, 6f)
        val session = open(at()!!)
        session.makeWhole('a')
        session.makeWhole('a')
        assertTrue(session.isChanged)
        val text = session.saved()
        session.undo()
        assertFalse("one step, however often it is tapped", session.canUndo() || session.isChanged)
        assertEquals(0, replace(ink(session)))
        session.redo()
        assertTrue(session.isChanged)
        val later = open(at()!!)
        assertTrue(later.restore(text))
        assertTrue("the text for the system has it", later.isChanged)
        assertEquals(ink(session), ink(later))
        assertTrue(replace(ink(later)) > 0)
        assertTrue(spot().isPullable)
        assertEquals("its value is the old one", Exact.read("1.5"), open(at()!!).sliders.first { it.letter == 'a' }.value)
    }

    @Test
    fun aSliderThatWasRubbedOutWhollyIsThereAgainToo() {
        commit(ink(full()))
        fun spots() = KnobSpot.read(NativeEngine.plotKnobs(page))
        val knob = spots().single()
        // all of it, and nothing of the graph beside it
        rub(knob.x - 108f, knob.y, knob.x + 50f, knob.y, 30f)
        assertTrue(at()!!, "without a slider" in at()!! && spots().none { it.isPullable })
        val session = open(at()!!)
        session.makeWhole('a')
        assertTrue(session.isChanged)
        assertTrue(replace(ink(session)) > 0)
        assertEquals("where it was", knob.x, spots().single().x, .01f)
        assertTrue(spots().single().isPullable)
    }

    @Test
    fun aSliderIsWholeAgainWhenItsLetterWasPulledInTheLineAlsoWithItsOldValue() {
        commit(ink(full()))
        val knob = KnobSpot.read(NativeEngine.plotKnobs(page)).single { it.letter == 'a' }
        rub(knob.x - 8f, knob.y, knob.x + 8f, knob.y, 6f)
        fun spot() = KnobSpot.read(NativeEngine.plotKnobs(page)).single { it.letter == 'a' }
        assertFalse("the knob is gone", spot().isPullable)
        val session = open(at()!!)
        assertEquals("opening mends nothing", 0, replace(ink(session)))
        val f = session.lines.first()
        val grip = session.gripsIn(f).single { it.letter == 'a' }
        session.grab(grip)
        session.pull(1)
        session.drop()
        assertFalse("a pull that is taken back mends nothing", session.isChanged)
        assertEquals(0, replace(ink(session)))
        session.grab(grip)
        session.pull(1)
        session.pull(0)
        session.letGo()
        assertEquals(Exact.read("1.5"), session.sliders.first { it.letter == 'a' }.value)
        assertTrue("there is something to write", session.isChanged)
        assertTrue(replace(ink(session)) > 0)
        assertTrue("the slider is whole", spot().isPullable)
        assertEquals("where it was", knob.x, spot().x, .01f)
        assertEquals(knob.y, spot().y, .01f)
    }

    @Test
    fun aCaughtTangentKeepsAllItsDigits() {
        val session = testSession().press("x² − 3")
        val f = session.lines.first() as GraphLine.Function
        session.addTangent(f)
        val tangent = session.lines[1] as GraphLine.Tangent
        assertTrue(session.setTangent(tangent, 1.7320508075688772, "1.7320508075688772"))
        assertEquals("the line says it as short as always", "1.73", tangent.formula.term.replace(',', '.'))
        val spec = ink(session)
        assertTrue(spec, "solid 1.7320508075688772; x^(2)-3" in spec)
        val again = open(commit(spec))
        val opened = again.lines[1] as GraphLine.Tangent
        assertEquals(1.7320508075688772, opened.x0, 1e-9)
        assertEquals(0, replace(ink(again)))
        // the first key makes what is written the place
        again.select(opened)
        again.press("⌫")
        assertNull(opened.exact)
        assertNotEquals(1.7320508075688772, opened.x0, 1e-6)
    }

    @Test
    fun aSessionWithCrossesComesBackFromItsText() {
        val session = full()
        session.setTangent(session.lines[2] as GraphLine.Tangent, 0.123456789, "0.123456789")
        val text = session.saved()
        val again = testSession().apply { assertTrue(restore(text)) }
        assertEquals(ink(session), ink(again))
        assertEquals(session.crosses.size, again.crosses.size)
        assertEquals(text, again.saved())
    }

    @Test
    fun crossesAreSteps() {
        val session = testSession().press("x² − 3")
        val f = session.lines.first() as GraphLine.Function
        val cross = GraphCross(Any(), f, 0.0, "0", PlaceKind.LOW)
        session.addCross(cross)
        session.crossesAre(listOf(cross.copy(on = "x^(2)-3")))
        session.undo(false)
        assertEquals(emptyList<GraphCross>(), session.crosses)
        session.redo(false)
        assertEquals(1, session.crosses.size)
        session.removeCross(session.crosses.single().id)
        assertEquals(0, session.crosses.size)
        session.takeBackStep()
        assertEquals("the first half of a double tap was none", 1, session.crosses.size)
        for (i in 1..40) session.addCross(cross.copy(id = Any(), kind = null, x = i / 10.0))
        assertEquals(GraphCross.MOST, session.crosses.size)
        // a line that goes takes its crosses along
        session.addFunction()
        session.press("x")
        session.removeLine(f)
        assertEquals(0, session.crosses.size)
    }

    @Test
    fun wordsOfTheInkBringBackWhatIsNotDrawn() {
        val session = testSession().press("x² − a")
        session.placeSlider('a', 260f, -60f)
        val spec = ink(session, "n2@0")
        val text = commit(spec)
        assertTrue(text, "keep n2@0" in text)
        val there = open(text)
        assertEquals("its place is there and no cross on it: he has rubbed it out", 0, there.crosses.size)
        val away = open(text.replace("let a 1\n", "let a -1\n"))
        assertEquals(listOf(PlaceKind.ZERO to false), away.crosses.map { it.kind to it.isThere })
        assertEquals(1, away.crosses.single().number)
        assertFalse("nothing is drawn of it", "mark " in ink(away))
    }

    @Test
    fun aStretchedGraphKeepsItsSize() {
        commit(ink(full()))
        val dirty = FloatArray(4)
        NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty)
        // half as long again to the right, twice as high, around the origin
        NativeEngine.selectionTransform(page, floatArrayOf(1.5f, 0f, 0f, 2f, -100f, -300f), dirty)
        NativeEngine.selectionClear(page, dirty)
        val text = at()!!
        fun stretch() = at()!!.lines().first { it.startsWith("stretch ") }.split(' ').drop(1).map { it.toDouble() }
        val session = open(text)
        assertEquals(1.5f * GraphSession.CENTIMETRE, session.tickX, 0.01f)
        assertEquals(GraphRange(), session.range)
        assertEquals(1.5f, session.sliders.first { it.letter == 'a' }.stretch, 1e-4f)
        assertEquals("not a stroke is new", 0, replace(ink(session)))
        session.countSlider('a', 1)
        assertTrue(replace(ink(session)) > 0)
        assertEquals(1.5, stretch()[0], 1e-4)
        assertEquals(2.0, stretch()[1], 1e-4)
    }
}
