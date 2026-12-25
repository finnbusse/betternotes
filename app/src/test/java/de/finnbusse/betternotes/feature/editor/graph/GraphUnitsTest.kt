package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What a tick stands for: typed like a formula, chosen, pulled, or found by the engine. */
@RunWith(AndroidJUnit4::class)
class GraphUnitsTest {
    private fun unit(text: String) = TickUnit.of(Formula.of(text))
    private val GraphSession.axis get() = current as GraphLine.Axis

    @Test
    fun aUnitIsADecimalNumberOrAPartOfPi() {
        for (text in listOf("0.5", "0.25", "2", "0.001", "5000000", "1234567.1234")) assertEquals(text, text, unit(text)?.term)
        assertEquals(TickUnit.PI_UNIT, unit("π"))
        assertEquals(PI / 2, unit("π/2")!!.value, 1e-12)
        assertEquals("3π/4", unit("3π/4")!!.written(','))
        assertEquals("2π", unit("2·π")!!.written(','))
        assertEquals("π/3", unit("4π/12")!!.written(','))
        assertEquals("0,25", unit("0.25")!!.written(','))
        for (text in listOf("0", "0.0001", "5000001", "0.12345", "13π", "π/13", "π/5", "1/2", "-1", "x", "")) assertNull(text, unit(text))
    }

    @Test
    fun aPulledUnitGoesAlongTheRow() {
        fun row(from: TickUnit, isLarger: Boolean) = generateSequence(from) { it.next(isLarger).takeIf { next -> next != it } }.drop(1).take(7).map { it.term }.toList()
        assertEquals(listOf("2", "5", "10", "20", "50", "100", "200"), row(TickUnit.ONE, isLarger = true))
        assertEquals(listOf("0.5", "0.2", "0.1", "0.05", "0.02", "0.01", "0.005"), row(TickUnit.ONE, isLarger = false))
        assertEquals("5", TickUnit.PI_UNIT.next(isLarger = true).term)
        assertEquals("2", unit("2.5")!!.next(isLarger = false).term)
        assertEquals("the row ends", "0.001", TickUnit(0.001).next(isLarger = false).term)
        assertEquals("5000000", TickUnit(5_000_000.0).next(isLarger = true).term)
    }

    @Test
    fun unitsAreTypedInTwoLinesInThePlaceOfTheFormulas() {
        val session = testSession().press("x²")
        session.openUnits()
        assertTrue(session.typesUnits)
        assertEquals(listOf(true, false), session.rows.map { (it as GraphLine.Axis).isX })
        assertFalse("the cursor stands in the line of y, behind the value", session.axis.isX)
        assertEquals(1, session.axis.formula.cursor)
        for (key in listOf("x", "a", "+", "−", "(", "sin", "e", "·")) assertFalse(key, session.can(KEYS.getValue(key)))
        session.press("⌫")
        assertEquals("an empty line stays as it was, but Fertig is off", TickUnit.ONE to false, session.unitY to session.canInsert)
        assertFalse("and it does not go away", session.can(GraphKey.DELETE))
        session.press("0")
        assertEquals(TickUnit.ONE, session.unitY)
        session.press(", 2 5")
        assertEquals("every step counts at once", TickUnit(0.25), session.unitY)
        assertTrue(session.canInsert)
        session.selectNext(-1)
        session.press("⌫ π / 2")
        assertEquals("π/2", session.unitX!!.written(','))
        assertEquals("the curve is judged with it", LineState.Valid, session.f.state)
        assertTrue(session.back())
        assertSame(session.f, session.current)
        assertEquals(session.lines.toList(), session.rows)
        assertFalse(session.back())
    }

    @Test
    fun halfAUnitIsForgottenWhenItsLinesClose() {
        val session = testSession().press("x²")
        session.openUnits()
        session.press("⌫ 0 ,")
        assertFalse(session.canInsert)
        session.openUnits()
        assertTrue(session.canInsert)
        session.openUnits()
        assertEquals("1", seen(session.axis.formula))
    }

    @Test
    fun aLetterIsNoUnit() {
        val session = testSession().press("x²")
        session.openUnits()
        session.press("⌫")
        session.type('p')
        assertEquals("it may still become π", LineState.Unfinished, session.axis.state)
        session.type('i')
        assertEquals(TickUnit.PI_UNIT, session.unitY)
        session.press("⌫")
        session.type('p')
        session.settle()
        val state = session.axis.state as LineState.Mistake
        assertEquals(R.string.graph_mistake_sign to listOf("p"), state.sentence to state.words)
        assertEquals("the axis stays as it was", TickUnit.PI_UNIT, session.unitY)
        assertFalse("no place for x at all", session.type('x'))
    }

    @Test
    fun aUnitCanBeChosenAndPulled() {
        val session = testSession().press("x²")
        session.openUnits()
        session.chooseUnit(isX = true, TickUnit.PI_UNIT)
        assertTrue("the cursor goes there", session.axis.isX)
        assertEquals("π", seen(session.axis.formula))
        assertEquals(TickUnit.PI_UNIT to TickUnit.ONE, session.unitX to session.unitY)
        session.selectNext(1)
        session.grab(session.gripAt(session.axis, 0)!!)
        assertTrue(session.pull(2))
        assertEquals("5" to TickUnit(5.0), session.pulledText to session.unitY)
        session.pull(-1)
        assertEquals("0,5", session.pulledText)
        assertFalse("the same step again", session.pull(-1))
        session.letGo()
        assertEquals(TickUnit(0.5), session.unitY)
        assertEquals("1" to Turn.GRAPH, session.undo().let { seen(session.axis.formula) to it })
        session.undo()
        assertEquals(TickUnit.ONE, session.unitX)
        assertEquals("1", seen((session.rows[0] as GraphLine.Axis).formula))
        assertTrue("the lines stay open", session.typesUnits)
    }

    @Test
    fun onlyWhatCannotBeReadIsAskedForWithAxesOfInk() {
        val session = testSession(drawn = 1, unitY = null).press("x²")
        session.openUnits()
        assertEquals(listOf(false), session.rows.map { (it as GraphLine.Axis).isX })
        assertEquals("nobody knows it", LineState.Unfinished to "", session.axis.state to seen(session.axis.formula))
        session.press("2")
        assertEquals(TickUnit(2.0), session.unitY)
        assertTrue(session.canInsert)
        val known = testSession(drawn = 1).press("x²")
        known.openUnits()
        assertFalse("nothing to set", known.typesUnits)
    }

    @Test
    fun aFormulaThatIsTappedClosesTheUnits() {
        val session = testSession().press("x²")
        session.openUnits()
        session.select(session.f)
        assertFalse(session.typesUnits)
        session.openUnits()
        session.openUnits()
        assertSame("a second tap", session.f, session.current)
    }

    private val GraphSession.area get() = PlotArea.of(originX, originY, tickX, tickY, range)
    private fun GraphSession.rest() = fitQuestion?.let { answered(answerTo(it)) }

    @Test
    fun fittingIsOfferedWhenItWouldShowMore() {
        val session = testSession().press("x² + 2 0")
        assertEquals(LineState.OutOfRange, session.f.state)
        session.rest()
        assertTrue(session.offersFit)
        val area = session.area
        session.fitAll()
        assertEquals(LineState.Valid, session.f.state)
        assertFalse(session.offersFit)
        val after = session.area
        assertEquals("the area stays on the page", listOf(area.left, area.top, area.right, area.bottom).map { it.toInt() }, listOf(after.left, after.top, after.right, after.bottom).map { it.toInt() })
        session.undo()
        assertEquals("one step", GraphRange() to TickUnit.ONE, session.range to session.unitY)
    }

    @Test
    fun whoSetsTheAxesWantsThemSo() {
        val session = testSession().press("2 0 x")
        session.setUnits(TickUnit.ONE, TickUnit(2.0))
        session.rest()
        assertTrue("it would do something", session.fitChanges)
        assertFalse("but is not offered as long as the curve is seen", session.offersFit)
        session.press("+ 1")
        session.rest()
        assertTrue("another term is another graph", session.offersFit)
    }

    @Test
    fun anOldAnswerIsNone() {
        val session = testSession().press("x² + 2 0")
        val question = session.fitQuestion!!
        session.press("0")
        session.answered(session.answerTo(question))
        assertFalse(session.offersFit)
        assertNull("nothing to fit", testSession().fitQuestion)
        assertNull("the axes are ink", testSession(drawn = 1).press("x").fitQuestion)
    }

    @Test
    fun aSliderStaysOnThePageWhenTheAxesMoveUnderIt() {
        val session = testSession().press("a x² + 2 0")
        session.placeSlider('a', 250f, -60f)
        session.rest()
        session.fitAll()
        val place = session.sliders.single().place!!
        assertEquals(200f + 250f, session.originX + place.x, 0.01f)
        assertEquals(300f - 60f, session.originY + place.y, 0.01f)
    }
}
