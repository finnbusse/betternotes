package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What stands between the lines and the keys, and in which order one thing takes the place of another. */
@RunWith(AndroidJUnit4::class)
class KeyboardSlotTest {
    private fun GraphSession.slot(isRoomy: Boolean = true, isRested: Boolean = true) = slotOf(this, isRoomy, isRested)

    @Test
    fun nothingStandsThereBeforeTheFirstCompleteTerm() {
        val session = testSession()
        assertEquals(SlotContent.Nothing, session.slot())
        session.press("(")
        assertEquals("unfinished is no mistake", SlotContent.Nothing, session.slot())
        session.press("x +")
        assertEquals("what is drawn can have a derivative", SlotContent.Chips(session.f, null, derivative = true), session.slot())
    }

    @Test
    fun theNextFunctionIsAChipOnlyWhereItHasNoLine() {
        val session = testSession().press("x")
        assertEquals(SlotContent.Chips(session.f, null, derivative = true), session.slot())
        assertEquals(SlotContent.Chips(session.f, 'g', derivative = true), session.slot(isRoomy = false))
        session.addDerivative(session.f, goesThere = false)
        assertEquals(SlotContent.Chips(session.f, 'g', derivative = false), session.slot(isRoomy = false))
        session.addFunction()
        session.press("1")
        session.addFunction()
        session.press("2")
        assertEquals("three are all", null, (session.slot(isRoomy = false) as SlotContent.Chips).next)
    }

    @Test
    fun whereAllLinesAreTakenTheNextFunctionIsAChipToo() {
        val session = testSession().press("x")
        assertEquals(SlotContent.Chips(session.f, 'g', derivative = true), slotOf(session, isRoomy = true, isRested = true, showsNext = false))
        session.openUnits()
        assertEquals("the units keep their row", SlotContent.Nothing, slotOf(session, isRoomy = true, isRested = true, showsNext = false))
    }

    @Test
    fun whatIsWrongHasTheRoomOfEinpassen() {
        val session = testSession().press("x² + 2 0")
        session.answered(session.answerTo(session.fitQuestion!!))
        assertEquals(FitChip.ON, fitChipOf(session, isRoomy = true))
        session.press("+ · 2")
        assertTrue(session.current.state is LineState.Mistake)
        assertEquals(FitChip.GONE, fitChipOf(session, isRoomy = true))
        session.press("⌫ ⌫ 2")
        assertEquals("it comes back with the mistake gone", true, fitChipOf(session, isRoomy = true) != FitChip.GONE)
    }

    @Test
    fun aMistakeTakesThePlaceOfTheChipsAndTheColoursThatOfAMistake() {
        val session = testSession().press("x + · 2")
        val said = session.slot() as SlotContent.Sentence
        assertEquals(R.string.graph_mistake_between to listOf("+", "·"), said.text to said.words)
        session.openColors(session.f)
        assertEquals(SlotContent.Colors(session.f), session.slot())
        session.setColor(session.f, RED)
        assertEquals(said, session.slot())
        session.openColors(session.f)
        session.press("⌫ ⌫")
        assertEquals("any key ends the colours", SlotContent.Chips(session.f, null, derivative = true), session.slot())
    }

    @Test
    fun aTangentShowsItsEquationWithTheValuesOfNow() {
        val session = testSession().press("a x²")
        session.addTangent(session.f)
        assertEquals(SlotContent.Equation(4.0, -4.0), session.slot())
        session.countSlider('a', 10)
        assertEquals(SlotContent.Equation(8.0, -8.0), session.slot())
        session.press("⌫")
        assertEquals(SlotContent.Nothing, session.slot())
        val root = testSession().press("√ x")
        root.addTangent(root.f)
        root.press("⌫ 0")
        assertEquals(SlotContent.Sentence(R.string.graph_no_tangent), root.slot())
    }

    @Test
    fun aValueLeavesItEmpty() {
        val session = testSession().press("a x")
        session.openValue('a')
        assertEquals(SlotContent.Nothing, session.slot())
        session.type('b')
        assertTrue(session.slot() is SlotContent.Sentence)
    }

    @Test
    fun theChoicesOfUnitsStandThereWhereTheyHaveNoRow() {
        val session = testSession().press("x")
        session.openUnits()
        val line = session.current as GraphLine.Axis
        assertEquals(SlotContent.Nothing, session.slot())
        assertEquals(SlotContent.Units(line, TickUnit.CHOICES_Y), session.slot(isRoomy = false))
        assertEquals(listOf("0.5", "1", "2", "5", "10", "20"), line.choices.map { it.term })
        session.selectNext(-1)
        assertEquals(TickUnit.PI_UNIT, (session.current as GraphLine.Axis).choices.last())
    }

    @Test
    fun thatThereIsNoValueIsOnlySaidWhenNothingMoves() {
        val session = testSession().press("ln a x")
        session.countSlider('a', -10)
        assertTrue(session.slot(isRested = false) is SlotContent.Chips)
        assertEquals(SlotContent.Sentence(R.string.graph_no_values), session.slot())
        val high = testSession().press("x² + 9")
        assertEquals(SlotContent.Sentence(R.string.graph_outside), high.slot(isRested = false))
    }

    @Test
    fun unitsThatCannotBeReadAreAskedForFirst() {
        val session = testSession(drawn = 1, unitY = null).press("x")
        assertEquals(SlotContent.Sentence(R.string.graph_units_unreadable), session.slot())
        session.openUnits()
        assertTrue(session.slot(isRoomy = false) is SlotContent.Units)
        session.press("2")
        session.closeUnits()
        assertTrue(session.slot() is SlotContent.Chips)
    }

    @Test
    fun einpassenStaysBesideTheUnitsWhereThereIsRoom() {
        val session = testSession().press("x² + 2 0")
        assertEquals(FitChip.GONE, fitChipOf(session, isRoomy = true))
        session.answered(session.answerTo(session.fitQuestion!!))
        assertEquals(FitChip.ON, fitChipOf(session, isRoomy = true))
        session.openUnits()
        assertEquals(FitChip.ON to FitChip.GONE, fitChipOf(session, isRoomy = true) to fitChipOf(session, isRoomy = false))
        session.fitAll()
        assertEquals("it would do nothing now", FitChip.OFF, fitChipOf(session, isRoomy = true))
    }
}
