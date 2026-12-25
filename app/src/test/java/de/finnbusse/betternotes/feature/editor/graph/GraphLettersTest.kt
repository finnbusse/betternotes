package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Letters that stand for numbers: when they get a slider, which value it has, and how the value is typed. */
@RunWith(AndroidJUnit4::class)
class GraphLettersTest {
    private fun GraphSession.slider(letter: Char) = sliders.first { it.letter == letter }
    private val GraphSession.value get() = current as GraphLine.Value

    @Test
    fun aSliderComesWithTheKeyThatMakesTheTermComplete() {
        val session = testSession().press("a")
        assertEquals("a=1", session.values)
        assertEquals("a=1|a", session.termOf(session.f))
        session.press("x² −")
        assertEquals("the last complete term is drawn", "a=1|a*x^(2)", session.termOf(session.f))
        session.press("( b")
        assertEquals("a=1 b=1", session.values)
        assertEquals("a=1|b=1|a*x^(2)-(b)", session.termOf(session.f))
        val slider = session.slider('b')
        assertEquals(SliderLine(-3, 3), slider.line)
        assertNull("its place is found by the page", slider.place)
        // a letter in a term that is wrong has none
        session.press("+ · c")
        assertEquals("a=1 b=1", session.values)
    }

    @Test
    fun whereALetterStandsDecidesItsValueUntilItIsChosen() {
        val power = testSession().press("x xⁿ n")
        assertEquals("n=2", power.values)
        assertEquals(SliderLine(0, 6), power.slider('n').line)
        assertTrue(power.slider('n').isWhole)
        val base = testSession().press("k")
        assertEquals("k=1", base.values)
        base.press("xⁿ")
        assertEquals("nothing is complete yet", "k=1", base.values)
        base.press("x")
        assertEquals("k=2", base.values)
        base.countSlider('k', 3)
        assertEquals("k=2.3", base.values)
        base.press("⌫ ⌫")
        assertEquals("chosen is chosen", "k=2.3", base.values)
    }

    @Test
    fun aLetterThatIsTypedAgainHasItsOldValueAndPlace() {
        val session = testSession().press("a x²")
        session.placeSlider('a', 260f, -40f)
        session.countSlider('a', 5)
        session.press("⌫ ⌫")
        assertEquals("", session.usedLetters)
        assertEquals("the empty line draws nothing", "", session.values)
        session.press("x² + a")
        assertEquals("a=1.5", session.values)
        assertEquals(SliderPlace(260f, -40f), session.slider('a').place)
    }

    @Test
    fun oneLetterIsOneSliderInAllFunctions() {
        val session = testSession().press("a x²")
        session.addFunction()
        session.press("b + a")
        assertEquals("in the order in which they first appear", "ab", session.usedLetters)
        session.countSlider('a', -20)
        assertEquals(listOf("a=-1|a*x^(2)", "b=1|a=-1|b+a"), session.lines.map { session.termOf(it.function) })
        session.removeLine(session.f)
        assertEquals("b=1 a=-1", session.values)
    }

    @Test
    fun derivativeAndTangentFollowTheValue() {
        val session = testSession().press("a x²")
        session.addDerivative(session.f, goesThere = false)
        assertSame("typing goes on in the function", session.f, session.current)
        session.addTangent(session.f)
        val tangent = session.current as GraphLine.Tangent
        val derivative = session.lines[1] as GraphLine.Derivative
        assertEquals(4.0, tangent.slope, 1e-9)
        assertEquals("2ax", seen(derivative.formula!!).replace("·", ""))
        session.countSlider('a', 5)
        assertEquals(6.0, tangent.slope, 1e-9)
        assertEquals(-6.0, tangent.intercept, 1e-9)
        assertEquals("the letters stay letters", "2ax", seen(derivative.formula!!).replace("·", ""))
    }

    @Test
    fun aGraphHasFiveLettersAtMost() {
        val session = testSession().press("a + b + c + d")
        assertTrue(session.can(GraphKey.K))
        session.press("+ k +")
        assertEquals("abcdk", session.usedLetters)
        assertFalse(session.can(GraphKey.M))
        assertFalse(session.type(GraphKey.M))
        assertTrue("one of the five", session.can(GraphKey.B))
        assertTrue(session.canUse('k'))
        session.press("b")
        // only a real keyboard can write a sixth
        assertTrue(session.type('+'))
        session.type('m')
        session.settle()
        val state = session.f.state as LineState.Mistake
        assertEquals(R.string.graph_mistake_letters, state.sentence)
        assertEquals("m", session.f.formula.text(state.signs))
        assertFalse(session.canInsert)
        assertEquals("a=1 b=1 c=1 d=1 k=1", session.values)
        session.press("⌫ x")
        assertEquals(LineState.Valid, session.f.state)
    }

    @Test
    fun theSixthLetterIsAMistakeWhereItWasTyped() {
        val session = testSession().press("x")
        session.addFunction()
        session.press("a + b + c + d + k")
        session.select(session.f)
        session.type('m')
        session.settle()
        assertTrue(session.f.state is LineState.Mistake)
        assertFalse("the others were there first", session.lines[1].state is LineState.Mistake)
        session.press("⌫")
        assertEquals(LineState.Valid, session.f.state)
    }

    @Test
    fun aLetterDoesNotFitWhereANumberIsMeant() {
        val session = testSession().press("a x²")
        session.addTangent(session.f)
        for (key in listOf("a", "x", "x²", "xⁿ", "|", "sin", "ln")) assertFalse(key, session.can(KEYS.getValue(key)))
        assertTrue("the place can be √2", session.can(GraphKey.ROOT))
        session.press("⌫")
        session.type('a')
        session.settle()
        val state = session.current.state as LineState.Mistake
        assertEquals(R.string.graph_mistake_sign to listOf("a"), state.sentence to state.words)
    }

    @Test
    fun aValueIsTypedInALineBelowItsFunction() {
        val session = testSession().press("x²")
        session.addFunction()
        session.press("a x")
        session.countSlider('a', 5)
        session.select(session.f)
        session.openValue('a')
        val line = session.value
        assertEquals(listOf(session.lines[0], session.lines[1], line), session.rows)
        assertEquals('a', session.typesValueOf)
        assertEquals("1,5", seen(line.formula))
        assertTrue(line.isSelected)
        for (key in listOf("+", "x", "a", "π", "/", "(")) assertFalse(key, session.can(KEYS.getValue(key)))
        // the first digit takes the place of all, and every digit counts at once
        session.press("−")
        assertEquals(LineState.Unfinished to "a=1.5", line.state to session.values)
        assertFalse("Fertig is off", session.canInsert)
        session.press("2")
        assertEquals("a=-2", session.values)
        session.press(",")
        assertEquals(LineState.Unfinished to "a=-2", line.state to session.values)
        session.press("2 5 0 1")
        assertEquals("a=-2.2501", session.values)
        assertFalse("four decimals at most", session.type(GraphKey.D7))
        assertFalse("only one comma", session.type(GraphKey.COMMA))
        assertTrue(session.canInsert)
        session.closeValue()
        assertSame("the cursor goes to the function with the letter", session.lines[1], session.current)
        assertEquals(session.lines.toList(), session.rows)
    }

    @Test
    fun theLineOfAValueGoesWithItsCursor() {
        val session = testSession().press("a x")
        session.openValue('a')
        session.openValue('a')
        assertNull("a second tap", session.typesValueOf)
        session.openValue('a')
        session.setCursor(session.f, 0)
        assertNull("another line", session.typesValueOf)
        session.openValue('a')
        assertTrue(session.back())
        assertNull("Back", session.typesValueOf)
        assertFalse("then Back means the keyboard", session.back())
        session.openValue('a')
        session.press("⌫")
        assertTrue(session.value.formula.isEmpty)
        assertEquals("the value from before counts", "a=1", session.values)
        session.press("⌫")
        assertNull("⌫ in the empty line", session.typesValueOf)
        assertEquals(1, session.lines.size)
        session.openValue('b')
        assertNull("no such letter", session.typesValueOf)
    }

    @Test
    fun theLineOfTheSliderFitsWhatIsTyped() {
        val session = testSession().press("a x")
        session.openValue('a')
        session.press("5 0 , 5")
        // 5 alone would have made it 0 … 15: only what stands there now counts
        assertEquals(SliderLine(-3, 3, Exact(200_000)), session.slider('a').line)
        assertEquals("a=50.5", session.values)
        session.press("⌫ ⌫ ⌫")
        assertEquals("a=5", session.values)
        assertEquals(SliderLine(-3, 3, Exact(20_000)), session.slider('a').line)
        // with room beside it the line grows instead
        session.closeValue()
        val roomy = testSession().press("a x").apply { sliderRoom = { _, _, to -> to <= 7 } }
        roomy.openValue('a')
        roomy.press("7")
        assertEquals(SliderLine(-3, 7), roomy.slider('a').line)
    }

    @Test
    fun aLetterDoesNotFitIntoAValue() {
        val session = testSession().press("a x")
        session.openValue('a')
        assertTrue(session.type('b'))
        val state = session.value.state as LineState.Mistake
        assertEquals(R.string.graph_mistake_sign to listOf("b"), state.sentence to state.words)
        assertEquals("a=1", session.values)
        assertFalse(session.canInsert)
        assertTrue(session.goToMistake())
        session.press("⌫ 3")
        assertEquals("a=3", session.values)
    }

    @Test
    fun oneLetterInAValueIsEnoughToBeToldSo() {
        val session = testSession().press("a x²")
        session.openValue('a')
        assertEquals(1, "abcdkmnpqrst".count { session.type(it) })
        assertEquals("a", seen(session.current.typed!!))
        assertTrue(session.current.state is LineState.Mistake)
    }

    @Test
    fun aNameTypedSlowlyTakesThePlaceOfItsLetters() {
        val session = testSession()
        for ((char, sliders) in listOf('t' to "t=1", 'a' to "t=1 a=1", 'n' to "t=1 a=1", 'x' to "")) {
            session.type(char)
            session.settle()
            assertEquals("behind $char", sliders, session.values)
        }
        assertEquals("tan(x)", seen(session.f.formula))
    }

    @Test
    fun aKnobMovesTheCurveWithoutStepsAndEndsOnATenth() {
        val session = testSession().press("a x²")
        session.placeSlider('a', 260f, -40f)
        assertTrue(session.grabKnob('a', tickDp = 50f, ms = 0))
        session.moveKnob(9f, 1000)
        session.moveKnob(12f, 1010)
        val slider = session.slider('a')
        assertEquals("what is written goes in tenths", "1.2", slider.value.term)
        assertEquals("a=${slider.shown.term}|a*x^(2)", session.termOf(session.f))
        assertFalse("the curve is on its way", slider.shown == slider.value)
        assertTrue(session.isHeld)
        assertFalse("no key answers while something is held", session.type(GraphKey.PLUS))
        session.letKnobGo(2000)
        assertEquals(slider.value, slider.shown)
        assertEquals("a=1.2", session.values)
        assertFalse(session.isHeld)
        assertNotNull(slider.place)
    }

    @Test
    fun theZeroMarkMovesWhenTheNumbersMoveOn() {
        val session = testSession().press("a x²")
        session.placeSlider('a', 260f, -40f)
        session.grabKnob('a', tickDp = 50f, ms = 0)
        session.moveKnob(140f, 1000)
        assertEquals("a=3", session.values)
        assertEquals(KnobEvent.SNAP, session.waitKnob(1400).also { session.letKnobGo(1500) })
        val slider = session.slider('a')
        assertEquals(SliderLine(-2, 4), slider.line)
        // the line stays where it lies on the page, so its 0 mark goes to the left
        assertEquals(260f - GraphSession.CENTIMETRE, slider.place!!.x, 0.01f)
    }

    @Test
    fun aValueWithoutACurveIsNoMistake() {
        val session = testSession().press("ln a x")
        assertEquals(LineState.Valid, session.f.state)
        session.countSlider('a', -10)
        assertEquals("a=0", session.values)
        assertEquals(LineState.NoValues, session.f.state)
        assertTrue(session.canInsert)
        assertEquals("the slider stays", 1, session.sliders.size)
    }
}
