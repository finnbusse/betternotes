package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What is one step for "Rückgängig", what a finger can pull in a line, and what is left of a graph that is closed or saved. */
@RunWith(AndroidJUnit4::class)
class GraphStepsTest {
    private val GraphSession.text get() = seen(f.formula)

    /** All there is, for comparing: lines with their cursor, letters, axes. */
    private fun GraphSession.all() = saved()

    private fun GraphSession.undoAll(): Int = generateSequence { undo().takeIf { it == Turn.GRAPH } }.count()

    @Test
    fun everyKeyIsAStepAndTypingAnewForgetsWhatWasTakenBack() {
        val session = testSession().press("x² − 3")
        session.undo()
        assertEquals("x{2}−", session.text)
        assertEquals(LineState.Unfinished, session.f.state)
        session.undo()
        session.undo()
        assertEquals("", session.text)
        assertFalse(session.canUndo())
        assertEquals(Turn.NOTHING, session.undo())
        repeat(3) { session.redo() }
        assertEquals("x{2}−3", session.text)
        assertEquals("the cursor comes back too", session.f.formula.signs.size, session.f.formula.cursor)
        assertFalse(session.canRedo())
        session.undo()
        session.press("4")
        assertFalse(session.canRedo())
        assertEquals("x{2}−4", session.text)
    }

    @Test
    fun aCursorThatMovesIsNoStep() {
        val session = testSession().press("x + 1")
        session.moveCursor(-2)
        session.press("⌫")
        session.moveCursor(1)
        session.undo()
        assertEquals("x+1", session.text)
        session.undo()
        assertEquals("x+", session.text)
    }

    @Test
    fun linesColoursAxesAndUnitsAreStepsToo() {
        val session = testSession().press("x")
        val f = session.f
        session.addFunction()
        val g = session.current
        session.addTangent(f)
        session.setColor(f, RED)
        session.setRange(AxisEnd.RIGHT, 7)
        session.setUnits(TickUnit(2.0), TickUnit.ONE)
        val full = session.all()
        assertEquals("the key x, and one for each of the others", 6, session.undoAll())
        assertEquals("", session.text)
        assertEquals(listOf<GraphLine>(f), session.lines)
        repeat(6) { assertEquals(Turn.GRAPH, session.redo()) }
        assertEquals(full, session.all())
        assertSame("the same line as before", g, session.lines.last())
        session.removeLine(f)
        assertEquals(listOf(g), session.lines)
        session.undo()
        assertEquals("what belongs to a function comes back with it", full, session.all())
    }

    @Test
    fun allOfAPullIsOneStep() {
        val session = testSession().press("a x²")
        session.press("+ 1")
        session.grabKnob('a', tickDp = 50f, ms = 0)
        for (i in 1..40) session.moveKnob(i * 1f, 100L * i)
        session.letKnobGo(4100)
        session.press("+ x")
        session.held = Held.End(AxisEnd.RIGHT)
        for (ticks in 6..9) session.setRange(AxisEnd.RIGHT, ticks)
        session.held = null
        assertEquals("a=1.9" to 9, session.values to session.range.right)
        // pulled, written, pulled
        session.undo()
        assertEquals("a=1.9" to 5, session.values to session.range.right)
        session.undo()
        session.undo()
        assertEquals("a·x{2}+1" to "a=1.9", session.text to session.values)
        session.undo()
        assertEquals("a·x{2}+1" to "a=1", session.text to session.values)
        session.redo()
        assertEquals("a=1.9", session.values)
        assertEquals("a=1.9|a*x^(2)+1", session.termOf(session.f))
    }

    @Test
    fun typedPulledWrittenPulledAreFourStepsBack() {
        val session = testSession().press("a")
        fun pull(dp: Float) {
            session.grabKnob('a', tickDp = 50f, ms = 0)
            session.moveKnob(dp, 1000)
            session.letKnobGo(2000)
        }
        pull(50f)
        session.inkWritten()
        pull(-100f)
        assertEquals("a=0", session.values)
        assertEquals(Turn.GRAPH to "a=2", session.undo(page = true) to session.values)
        assertEquals("the ink is taken back by the page", Turn.PAGE to "a=2", session.undo(page = true) to session.values)
        assertEquals(Turn.GRAPH to "a=1", session.undo(page = true) to session.values)
        assertEquals(Turn.GRAPH to "", session.undo(page = true) to session.values)
        assertEquals("then comes what was on the page before", Turn.PAGE, session.undo(page = true))
        // and all the way back
        assertEquals(listOf(Turn.PAGE, Turn.GRAPH, Turn.GRAPH, Turn.PAGE, Turn.GRAPH), List(5) { session.redo(page = true) })
        assertEquals("a=0", session.values)
    }

    @Test
    fun aPullThatEndsWhereItBeganIsNone() {
        val session = testSession().press("a x")
        session.grabKnob('a', tickDp = 50f, ms = 0)
        session.moveKnob(50f, 1000)
        session.moveKnob(0f, 2000)
        session.letKnobGo(3000)
        assertEquals("a=1", session.values)
        session.undo()
        assertEquals("the last step is the key", "a", session.text)
    }

    @Test
    fun whatIsHeldIsDroppedBeforeAStepBack() {
        val session = testSession().press("a x")
        session.grabKnob('a', tickDp = 50f, ms = 0)
        session.moveKnob(50f, 1000)
        assertEquals("a=2", session.values)
        session.undo()
        assertFalse(session.isHeld)
        assertEquals("a", session.text)
        assertEquals("a=1", session.values)
        // the same when another finger comes in between
        session.held = Held.Graph
        session.moveOrigin(1f, 2f)
        session.drop()
        assertEquals(200f to 300f, session.originX to session.originY)
        assertNull(session.held)
    }

    @Test
    fun noMoreThanAHundredStepsAreKept() {
        val session = testSession()
        repeat(120) { session.press(if (it % 2 == 0) "x" else "⌫") }
        assertEquals(100, session.undoAll())
    }

    @Test
    fun deletingWhileTheKeyIsHeldIsOneStep() {
        val session = testSession().press("x + 1 2 , 5")
        session.press("⌫")
        assertTrue(session.goOnDeleting())
        assertTrue(session.goOnDeleting())
        assertEquals("x+1", session.text)
        while (session.goOnDeleting()) Unit
        assertEquals("", session.text)
        assertFalse("an empty line goes with a new press only", session.goOnDeleting())
        session.undo()
        assertEquals("x+12,5", session.text)
        // a value too: "1," is as much as "1,5" until the comma goes
        session.press("⌫ ⌫ ⌫ ⌫ ⌫ ⌫ a x")
        session.countSlider('a', 5)
        session.openValue('a')
        session.setCursor(session.current, 3)
        session.press("⌫")
        session.goOnDeleting()
        assertEquals("a=1", session.values)
        session.undo()
        assertEquals("a=1.5", session.values)
    }

    @Test
    fun aHeldLetterBecomesTheChosenOne() {
        val session = testSession().press("x² + c")
        assertTrue(session.retype(GraphKey.K))
        assertEquals("x{2}+k" to "k=1", session.text to session.values)
        session.retype(GraphKey.M)
        assertEquals("x{2}+m" to "m=1", session.text to session.values)
        session.retype(null)
        assertEquals("taken back", "x{2}+" to "", session.text to session.values)
        session.retype(GraphKey.T)
        assertEquals("one step for all of it", "x{2}+t", session.text)
        session.undo()
        assertEquals("x{2}+", session.text)
        session.press("(")
        session.retype(GraphKey.BAR)
        session.press("x")
        assertEquals("x{2}+|x|", session.text)
    }

    @Test
    fun aHeldLetterThatIsTakenBackEndsNothing() {
        val session = testSession().press("x + 1")
        session.undo()
        session.press("c")
        session.retype(null)
        assertEquals("x+", seen(session.f.formula))
        assertTrue("it was no step, so what was taken back can still come again", session.canRedo())
        session.redo()
        assertEquals("x+1", seen(session.f.formula))
        assertFalse(session.canRedo())
    }

    @Test
    fun backDropsWhatIsHeldBeforeAnythingElse() {
        val session = testSession().press("x² − 3")
        session.grab(session.gripsIn(session.f).last())
        session.pull(5)
        assertEquals("x{2}+2", seen(session.f.formula))
        assertTrue(session.back())
        assertFalse(session.isHeld)
        assertEquals("x{2}−3", seen(session.f.formula))
        assertFalse("now it means Abbrechen", session.back())
    }

    @Test
    fun aHeldLetterKeyThatIsOffStillOffersTheFive() {
        val session = testSession().press("a + b + d + k + m +")
        assertFalse(session.type(GraphKey.C))
        assertTrue(session.retype(GraphKey.K))
        assertEquals("a+b+d+k+m+k", session.text)
        assertFalse("n is none of them", session.retype(GraphKey.N))
        assertEquals("a+b+d+k+m+", session.text)
    }

    @Test
    fun aNumberInALineIsPulled() {
        val session = testSession().press("x² − 3 + x")
        val f = session.f
        assertNull("no number", session.gripAt(f, 0))
        val grip = session.gripAt(f, 5)!!
        session.grab(grip)
        assertTrue(session.pull(-1))
        assertEquals("x{2}−4+x", session.text)
        assertEquals("−4", session.pulledText)
        session.pull(4)
        assertEquals("the sign turns with it", "x{2}+1+x", session.text)
        session.pull(3)
        assertEquals("x{2}+0+x", session.text)
        session.letGo()
        assertNull(session.pulled)
        assertEquals("the cursor stands behind the number", "+x", f.formula.text(f.formula.cursor until f.formula.signs.size))
        session.undo()
        assertEquals("x{2}−3+x", session.text)
    }

    @Test
    fun aLetterInALineIsPulledLikeItsKnob() {
        val session = testSession().press("a x² − 3")
        val grip = session.gripAt(session.f, 0)!!
        assertEquals('a', grip.letter)
        session.grab(grip)
        session.pull(5)
        assertEquals("a = 1,5" to "a=1.5", session.pulledText to session.values)
        session.pull(100)
        assertEquals("the ends of its slider hold", "a=3", session.values)
        session.letGo()
        assertEquals(1, session.f.formula.cursor)
        assertEquals("a·x{2}−3", session.text)
        session.undo()
        assertEquals("a=1", session.values)
    }

    @Test
    fun whatStandsAtTheCursorIsCounted() {
        val session = testSession().press("x² − 3")
        assertTrue(session.count(1))
        assertEquals("x{2}−2", session.text)
        session.press("+ a")
        session.count(-2)
        assertEquals("a=0.8", session.values)
        session.setCursor(session.f, 0)
        assertFalse("x is no number", session.count(1))
        assertEquals(listOf("2", "−2", "a"), session.gripsIn(session.f).map { session.f.formula.text(it.signs) })
        assertTrue(session.gripsIn(GraphLine.Derivative(session.f)).isEmpty())
        session.openValue('a')
        session.count(1)
        assertEquals("0,9" to "a=0.9", seen(session.current.typed!!) to session.values)
        assertFalse((session.current as GraphLine.Value).isSelected)
    }

    @Test
    fun aOneAndAZeroThatWerePulledAreTidiedAtTheEnd() {
        val session = testSession().press("2 x² + 3")
        session.grab(session.gripAt(session.f, 0)!!)
        session.pull(-1)
        session.letGo()
        session.grab(session.gripAt(session.f, session.f.formula.signs.lastIndex)!!)
        session.pull(-3)
        session.letGo()
        assertEquals("1x{2}+0", session.text)
        assertTrue(session.finish())
        assertEquals("x{2}", session.text)
    }

    @Test
    fun fertigGoesToTheMistakeInstead() {
        val session = testSession().press("x + · 2")
        assertFalse(session.finish())
        assertEquals("in the gap in which something is missing", 2, session.f.formula.cursor)
        val wrong = testSession().press("· x x")
        assertFalse(wrong.finish())
        assertEquals("behind the sign that is wrong", 1, wrong.f.formula.cursor)
        val half = testSession().press("x +")
        assertFalse("nothing is wrong, only missing", half.finish())
        assertEquals(2, half.f.formula.cursor)
        assertTrue("the axes alone", testSession().finish())
        val open = testSession().press("a x")
        open.openValue('a')
        assertTrue(open.finish())
        assertEquals(open.lines.toList(), open.rows)
    }

    /** The lines of a value and of the units come and go: the function they were opened from is still being written, and "Fertig" leads back into it. */
    @Test
    fun aLineThatComesAndGoesLeavesTheUnfinishedOneAsItIs() {
        val session = testSession().press("a x +")
        session.openValue('a')
        assertEquals(LineState.Unfinished, session.f.state)
        session.closeValue()
        assertEquals(session.f to LineState.Unfinished, session.current to session.f.state)
        session.openUnits()
        assertEquals(LineState.Unfinished, session.f.state)
        assertFalse(session.finish())
        assertFalse("the units are closed", session.typesUnits)
        assertEquals(session.f to 3, session.current to session.f.formula.cursor)
        // a second function takes over: the first one says what it lacks, also after a step back and forth
        session.press("1").addFunction()
        session.select(session.f)
        session.press("⌫")
        session.select(session.lines[1])
        assertTrue("${session.f.state}", session.f.state is LineState.Mistake)
        session.press("x")
        session.undo()
        assertTrue("${session.f.state}", session.f.state is LineState.Mistake)
        session.undo()
        assertEquals(LineState.Valid, session.f.state)
    }

    @Test
    fun aGraphThatWasCancelledIsKeptWhenItWasWorthIt() {
        assertFalse(testSession().press("x²").isWorthKeeping)
        assertTrue(testSession().press("a x² + 1").isWorthKeeping)
        val session = reopened()
        assertFalse(session.isChanged)
        assertFalse("four signs, but nothing done", session.isWorthKeeping)
        session.press("+ 1")
        assertTrue(session.isChanged)
        assertFalse(session.isWorthKeeping)
        session.press("+ x")
        assertTrue(session.isWorthKeeping)
    }

    @Test
    fun workWithoutManySignsIsWorthKeepingToo() {
        val session = testSession().press("x²")
        session.addDerivative(session.f)
        session.setRange(AxisEnd.RIGHT, 7)
        session.setRange(AxisEnd.TOP, 6)
        assertTrue(session.isWorthKeeping)
        repeat(8) { session.undo() }
        assertFalse("nothing of it is left", session.isWorthKeeping)
        repeat(8) { session.redo() }
        assertTrue(session.isWorthKeeping)
    }

    /** The pen writes on and on beside the keyboard, or the system ends the app: the steps cannot be taken back any more, but they were done. */
    @Test
    fun aChangeIsWorthKeepingHoweverLongAgoItWas() {
        val session = reopened().press("+ 1 2 3")
        repeat(150) { session.inkWritten() }
        assertTrue(session.isWorthKeeping)
        val again = reopened()
        assertTrue(again.restore(session.saved()))
        assertFalse(again.canUndo())
        assertTrue(again.isWorthKeeping)
    }

    /** a·x² − 3 with a = 1.5, as it is when somebody taps its ink. */
    private fun reopened(): GraphSession {
        val ink = testSession().press("a x² − 3").apply {
            countSlider('a', 5)
            placeSlider('a', 250f, -50f)
        }
        val memo = GraphMemo.read(ink.saved().substringAfter('\n'))!!
        return GraphSession(NativePlotEngine, BLACK, 1.4f, emptyList(), ink.paper, ',', isReopened = true).apply { startWith(memo) }
    }

    @Test
    fun aGraphOfInkIsUnchangedUntilItMeansSomethingElse() {
        val session = reopened()
        assertEquals("a·x{2}−3" to "a=1.5", session.text to session.values)
        assertFalse("there are no steps yet", session.canUndo())
        session.press("+ 0")
        assertFalse("x² − 3 + 0 is the same", session.isChanged)
        session.press("⌫ ⌫")
        session.countSlider('a', 1)
        assertTrue(session.isChanged)
        session.countSlider('a', -1)
        assertFalse(session.isChanged)
        session.placeSlider('a', 250f, 10f, isByHand = true)
        assertTrue("a slider somewhere else is other ink", session.isChanged)
    }

    @Test
    fun everythingComesBackFromTheSavedState() {
        val session = testSession(unitX = TickUnit.PI_UNIT).press("a xⁿ 2 x + b (")
        session.countSlider('a', -25)
        session.placeSlider('a', 250.5f, -40f, isByHand = true)
        session.addFunction()
        session.press("sin k x")
        session.addDerivative(session.lines[1] as GraphLine.Function)
        session.addTangent(session.f)
        session.press("⌫ 0 , 5")
        session.addFunction()
        session.press("√ x + · 2")
        session.setColor(session.current, RED)
        session.setRange(AxisEnd.LEFT, -7)
        session.setUnits(session.unitX, TickUnit(0.25))
        session.setCursor(session.f, 3)
        session.letterKey = 'k'
        val text = session.saved()
        assertTrue("${text.length} characters", text.length < 600)
        val again = testSession()
        assertTrue(again.restore(text))
        assertEquals(text, again.saved())
        assertEquals('k', again.letterKey)
        assertEquals(session.lines.map { it::class to it.state }, again.lines.map { it::class to it.state })
        assertEquals(session.lines.map { it.typed?.signs to it.typed?.cursor }, again.lines.map { it.typed?.signs to it.typed?.cursor })
        assertEquals(session.lines.map { session.termOf(it.function) }, again.lines.map { again.termOf(it.function) })
        assertEquals(session.values, again.values)
        assertEquals(session.sliders.map { listOf(it.line, it.place, it.isWhole) }, again.sliders.map { listOf(it.line, it.place, it.isWhole) })
        assertEquals(listOf(session.range, session.unitX, session.unitY, session.originX), listOf(again.range, again.unitX, again.unitY, again.originX))
        assertSame("the cursor stands in the same line", again.f, again.current)
        assertFalse(again.restore("something else"))
        assertEquals(text, again.saved())
    }

    @Test
    fun aValueAtItsEndIsStillReadWhenItIsSaved() {
        for (typed in listOf("9999", "-9999", "0,0001", "5000")) for (by in listOf(1, -1, 60, -60, 400, -400)) {
            val session = testSession().press("a x²")
            session.openValue('a')
            typed.forEach { session.type(it) }
            session.closeValue()
            session.grab(session.gripsIn(session.f).first { it.letter == 'a' })
            session.pull(by)
            session.letGo()
            val again = testSession()
            assertTrue("$typed, $by: ${session.saved()}", again.restore(session.saved()))
            assertEquals("$typed, $by", session.values, again.values)
        }
        val memo = testSession().press("a x").apply { countSlider('a', 1) }.saved().replace("l a 1.1 ", "l a 123456 ")
        val session = testSession()
        assertTrue("one value that is too large does not cost the graph", session.restore(memo))
        assertEquals("a=9999", session.values)
    }

    @Test
    fun aLetterThatIsGoneIsSavedToo() {
        val session = testSession().press("a")
        session.countSlider('a', 5)
        session.press("⌫")
        val again = testSession().apply { restore(session.saved()) }
        again.press("a")
        assertEquals("a=1.5", again.values)
    }

    @Test
    fun aReopenedGraphRemembersWhatItWas() {
        val session = reopened().press("+ 1")
        val again = GraphSession(NativePlotEngine, BLACK, 1.4f, emptyList(), session.paper, ',', isReopened = true)
        assertTrue(again.restore(session.saved()))
        assertTrue(again.isChanged)
        again.press("⌫ ⌫")
        assertFalse(again.isChanged)
    }

    @Test
    fun whatIsHeldIsNotSaved() {
        val session = testSession().press("a x")
        val before = session.all()
        session.grabKnob('a', tickDp = 50f, ms = 0)
        session.moveKnob(50f, 1000)
        assertNotNull(session.sliders.single { it.value.term == "2" })
        assertEquals(before, session.saved())
    }
}
