package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import kotlin.math.PI
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GraphSessionTest {
    private fun state(typed: String) = testSession().press(typed).let { it.f.state to it.canInsert }

    private fun mistake(typed: String): LineState.Mistake = state(typed).let { (state, insert) ->
        assertFalse(typed, insert)
        state as? LineState.Mistake ?: throw AssertionError("$typed is $state")
    }

    @Test
    fun aLineSaysWhatItIs() {
        assertEquals(LineState.Empty to true, state(""))
        assertEquals(LineState.Valid to true, state("x² − 3"))
        for (typed in listOf("x² −", "sin", "2 ( x +", "0 ,", "( 0 ,", ",", "x + ,", "e xⁿ", "e xⁿ −", "( x + 1", "−", "(", "2 ( x + sin")) {
            val (state, insert) = state(typed)
            // brackets that are still open count as closed
            if (typed == "( x + 1") assertEquals(LineState.Valid, state) else assertEquals(typed, LineState.Unfinished to false, state to insert)
        }
        assertEquals(LineState.OutOfRange to true, state("x² + 9"))
        assertEquals(LineState.NoValues to true, state("ln ( 0 − 1 )"))
        assertEquals(LineState.Valid to true, state("ln x"))
    }

    @Test
    fun aMistakeHasASentenceAndItsPlace() {
        assertEquals(LineState.Mistake(R.string.graph_mistake_between, listOf("−", "·"), 5..5), mistake("x² − · 3"))
        assertEquals(LineState.Mistake(R.string.graph_mistake_start, listOf("·"), 0..0), mistake("· 3"))
        assertEquals(LineState.Mistake(R.string.graph_mistake_sign, listOf("2"), 1..1), mistake("x 2"))
        assertEquals(LineState.Mistake(R.string.graph_mistake_empty, emptyList(), 1..1), mistake("( ) + 3"))
        assertEquals(LineState.Mistake(R.string.graph_mistake_empty, emptyList(), 3..3), mistake("( x + ) · 2"))
        assertEquals(LineState.Mistake(R.string.graph_mistake_exponent, emptyList(), 3..3), mistake("e xⁿ − − 2"))
        assertEquals(LineState.Mistake(R.string.graph_mistake_number, emptyList(), 3..3), mistake("1 , 2 , 3"))
        // the bracket in front of the x was deleted
        testSession().apply {
            press("( x ) + 1")
            setCursor(f, 1)
            press("⌫")
            setCursor(f, 4)
            assertEquals(LineState.Mistake(R.string.graph_mistake_bracket, emptyList(), 1..1), f.state)
        }
        testSession().apply {
            "2su(x)".forEach { type(it) }
            assertEquals(LineState.Mistake(R.string.graph_mistake_name, listOf("su"), 1..2), f.state)
        }
        // a name on its way is none
        testSession().apply {
            "2si".forEach { type(it) }
            assertEquals(LineState.Unfinished, f.state)
        }
        testSession().apply {
            "yx²".forEach { type(it) }
            assertEquals(LineState.Mistake(R.string.graph_mistake_name, listOf("y"), 0..0), f.state)
        }
        testSession().apply {
            press("x")
            repeat(70) { type(GraphKey.OPEN) }
            press("x")
            assertEquals(R.string.graph_mistake_long, (f.state as LineState.Mistake).sentence)
        }
        assertEquals("the sign of the app is said", listOf("."), (testSession(decimal = '.').press("x , + 1").f.state as LineState.Mistake).words)
    }

    /** Where the cursor is something has to follow; in a line nobody writes in any more it is missing. */
    @Test
    fun aLineThatWasLeftUnfinishedSaysSo() {
        val session = testSession().press("x² −")
        val f = session.f
        val ends = LineState.Mistake(R.string.graph_mistake_end, emptyList(), 4..4)
        session.addFunction()
        assertEquals(ends, f.state)
        session.press("0 , 5 x")
        assertEquals(LineState.Valid, session.current.state)
        assertEquals(ends to false, f.state to session.canInsert)
        session.setCursor(f, f.formula.signs.size)
        assertEquals(LineState.Unfinished, f.state)
        session.select(session.lines[1])
        assertEquals(ends, f.state)
        // the tangent of a function, and the other way round
        session.setCursor(f, f.formula.signs.size)
        session.press("3")
        session.addTangent(f)
        session.press("⌫ −")
        val tangent = session.current
        assertEquals(LineState.Unfinished, tangent.state)
        session.select(f)
        assertEquals(LineState.Mistake(R.string.graph_mistake_end, emptyList(), 0..0), tangent.state)
        session.press("·")
        session.select(tangent)
        assertEquals(LineState.Unfinished, tangent.state)
        assertEquals(LineState.Mistake(R.string.graph_mistake_end, emptyList(), 6..6), f.state)
        // the line that is written in goes: it goes on in the one above it
        session.setCursor(f, f.formula.signs.size)
        session.press("⌫ ⌫ ⌫ ⌫ ⌫ x +")
        session.select(session.lines.last())
        assertTrue(f.state is LineState.Mistake)
        session.removeLine(session.current)
        session.removeLine(tangent)
        assertSame(f, session.current)
        assertEquals(LineState.Unfinished, f.state)
    }

    @Test
    fun theLastCompleteTermStaysUntilTheNext() {
        val session = testSession()
        val terms = ArrayList<String?>()
        for (key in keys("x² − 3 · · 2")) {
            session.type(key)
            terms += session.f.term
        }
        assertEquals(listOf("x^(2)", "x^(2)", "x^(2)-3", "x^(2)-3", "x^(2)-3", "x^(2)-3"), terms)
        session.type(GraphKey.CLEAR)
        assertNull(session.f.term)
        assertTrue(session.canInsert)
    }

    @Test
    fun functionsGetLettersAndColoursThatCanBeSeen() {
        val session = testSession().press("x²")
        assertEquals('g', session.nextLetter)
        assertFalse(session.named)
        session.addFunction()
        session.press("0 , 5 x + 1")
        session.addFunction()
        assertNull("f, g and h are taken", session.nextLetter)
        assertEquals(listOf('f' to BLACK, 'g' to BLUE, 'h' to RED), session.lines.map { (it as GraphLine.Function).letter to it.argb })
        assertTrue(session.named)
        session.addFunction()
        assertEquals(3, session.lines.size)
        assertTrue("an empty line is left out", session.canInsert)

        assertEquals(listOf(BLACK, BLUE, RED, GREEN, VIOLET), session.colors)
        assertEquals("blue cannot be read on black paper", listOf(BLACK, RED, GREEN, VIOLET), testSession(PaperColors.INK).colors)
        assertEquals("nor violet on slate", listOf(BLACK, RED, GREEN), testSession(PaperColors.SLATE).colors)
        val dark = testSession(PaperColors.INK).press("x").apply { addFunction() }
        assertEquals("a warm red comes last there", GREEN, dark.current.function.argb)
        assertEquals(0xFFF1EFEA.toInt(), dark.shown(BLACK))
    }

    @Test
    fun deletingAnEmptyLineRemovesItButNeverTheLast() {
        val session = testSession().press("x²")
        session.addFunction()
        val g = session.current
        assertTrue(session.can(GraphKey.DELETE))
        session.type(GraphKey.DELETE)
        assertEquals(1, session.lines.size)
        assertSame(session.f, session.current)
        session.press("⌫ ⌫")
        assertFalse(session.can(GraphKey.DELETE))
        assertFalse(session.type(GraphKey.DELETE))
        assertEquals(1, session.lines.size)
        assertFalse(g in session.lines)
        // f goes with all that belongs to it, and its letter is free again
        session.press("x²")
        session.addTangent(session.f)
        session.addDerivative(session.f)
        session.addFunction()
        session.press("x")
        val f = session.f
        session.setCursor(f, f.formula.signs.size)
        session.press("⌫ ⌫ ⌫")
        assertEquals(listOf('g'), session.lines.map { (it as GraphLine.Function).letter })
        assertEquals('f', session.nextLetter)
    }

    @Test
    fun aDerivativeIsShownAndFollows() {
        val session = testSession().press("x² − 3")
        session.addDerivative(session.f)
        val line = session.current as GraphLine.Derivative
        assertEquals("2x", line.formula?.term)
        assertTrue(session.hasDerivative(session.f))
        session.addDerivative(session.f)
        assertEquals(2, session.lines.size)
        // nothing can be typed in it, and it does not lead anywhere else
        assertFalse(session.can(GraphKey.PLUS))
        assertFalse(session.type(GraphKey.PLUS))
        assertFalse(session.type('+'))
        assertSame(line, session.current)
        session.select(session.f)
        session.press("+")
        assertEquals("x^(2)-3+", session.f.formula.term)
        assertEquals("the derivative of the last complete term", "2x", line.formula?.term)
        session.press("e xⁿ x · sin x · cos x · tan x")
        assertEquals(LineState.Valid, session.f.state)
        assertNull("the engine finds it too long", line.formula)
        assertTrue(line.isDrawn)
        session.select(line)
        session.type(GraphKey.DELETE)
        assertEquals(listOf<GraphLine>(session.f), session.lines)
        assertEquals("the function stays", LineState.Valid, session.f.state)
    }

    @Test
    fun aTangentStartsInTheRightHalfAndCountsAlong() {
        val session = testSession().press("x² − 3")
        session.addTangent(session.f)
        val line = session.current as GraphLine.Tangent
        assertEquals("2", line.formula.term)
        assertEquals(LineState.Valid, line.state)
        assertEquals(4.0, line.slope, 1e-9)
        assertEquals(-7.0, line.intercept, 1e-9)
        assertEquals(1.0, line.y0, 1e-9)
        for (key in keys("x x² xⁿ sin cos tan ln")) assertFalse("$key", session.can(key))
        for (key in keys("√ ( e π 1 , ⌫ − + · /")) assertTrue("$key", session.can(key))
        assertFalse(session.type('x'))
        assertFalse(session.type('^'))
        session.press("⌫ 1")
        assertEquals(2.0, line.slope, 1e-9)
        assertTrue(session.setTangent(line, 1.234))
        assertEquals("1,23", line.formula.term)
        assertEquals(1.23, line.x0, 1e-9)
        assertFalse("the same place", session.setTangent(line, 1.2301))
        session.setTangent(line, -0.5)
        assertEquals("-0,5", line.formula.term)
        session.press("⌫ ⌫ ⌫ ⌫")
        assertEquals(LineState.Empty, line.state)
        assertFalse(line.isDrawn)
        assertTrue(session.canInsert)
        session.press("⌫")
        assertEquals(1, session.lines.size)
        // a second one does not lie on the first, and (3 | 6) is above the axes
        session.addTangent(session.f)
        session.addTangent(session.f)
        assertEquals(listOf("2", "1"), session.lines.filterIsInstance<GraphLine.Tangent>().map { it.formula.term })
    }

    /** The point is where one can see it and take hold of it; where the function has no such place, it begins as before. */
    @Test
    fun aNewTangentTouchesInsideTheAxes() {
        fun begins(formula: String, range: GraphRange = GraphRange()): List<String> {
            val session = testSession(range = range).press(formula)
            repeat(2) { session.addTangent(session.f) }
            return session.lines.filterIsInstance<GraphLine.Tangent>().map { it.formula.term }
        }
        assertEquals("(2 | 7) is above them", listOf("1", "0"), begins("x x + 1 + x"))
        assertEquals("on the left when that is the only side", listOf("-2", "-3"), begins("x + 5 , 5"))
        assertEquals("nowhere", listOf("2", "3"), begins("x² + 9"))
        assertEquals("(2 | -8) is below them", listOf("1", "0"), begins("− 2 x²", GraphRange(-5, 5, -3, 3)))
    }

    @Test
    fun whereThereIsNoTangentThereIsNone() {
        val session = testSession().press("ln x")
        session.addTangent(session.f)
        val line = session.current as GraphLine.Tangent
        session.press("⌫ − 1")
        assertEquals(LineState.NoTangent, line.state)
        assertFalse(line.isDrawn)
        assertTrue(session.canInsert)
        val root = testSession().press("√ 0 − x")
        root.addTangent(root.f)
        assertEquals("on the left when there is none on the right", "-1", (root.current as GraphLine.Tangent).formula.term)
        val waves = testSession(unitX = TickUnit.PI_UNIT).press("sin x")
        waves.addTangent(waves.f)
        val tangent = waves.current as GraphLine.Tangent
        for ((x, text) in listOf(PI to "π", 1.5 * PI to "3π/2", -PI / 2 to "-π/2", 2 * PI to "2π", 1.0 to "1")) {
            waves.setTangent(tangent, x)
            assertEquals(text, tangent.formula.term)
            assertEquals(x, tangent.x0, 1e-9)
        }
    }

    @Test
    fun rangeUnitsAndFit() {
        val session = testSession().press("x² − 3")
        assertTrue(session.setRange(AxisEnd.RIGHT, 6))
        assertFalse(session.setRange(AxisEnd.RIGHT, 6))
        session.setRange(AxisEnd.LEFT, 3)
        session.setRange(AxisEnd.TOP, -2)
        assertEquals(GraphRange(0, 6, -4, 1), session.range)
        for (end in AxisEnd.entries) session.setRange(end, GraphRange()[end])
        session.fit()
        // -3 to 22, of which nine tenths end below 20
        assertEquals(TickUnit(5.0), session.unitY)
        assertEquals(GraphRange(-5, 5, -2, 6), session.range)
        assertEquals("the area stays where it is", 300f + 2 * GraphSession.CENTIMETRE, session.originY, 0.01f)
        val high = testSession().press("x² + 9")
        assertEquals(LineState.OutOfRange, high.f.state)
        high.fit()
        assertEquals(LineState.Valid, high.f.state)
        assertEquals(0, high.range.bottom)
        assertFalse(testSession().canFit)
        assertEquals(listOf(0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0), (0..7).map { GraphSession.unitOf(it) })
        assertEquals(listOf("0.5", "1", "pi", "100"), listOf(TickUnit(0.5), TickUnit.ONE, TickUnit.PI_UNIT, TickUnit(100.0)).map { it.term })
        assertEquals(listOf(null, TickUnit.PI_UNIT, TickUnit(0.1)), listOf(Float.NaN, PI.toFloat(), 0.1f).map { TickUnit.read(it) })
    }

    /** Every unit it can choose is one the engine writes at the axes, however high the curve goes. */
    @Test
    fun fittedAxesCanBeInserted() {
        for (typed in listOf("e xⁿ x", "x xⁿ 9 9", "0 − e xⁿ x", "x xⁿ 7")) for (unit in listOf(TickUnit.ONE, TickUnit(5.0), TickUnit(1000.0))) {
            val session = testSession().press(typed)
            session.setUnits(unit, session.unitY)
            session.fit()
            val sheet = PlotSheet.of(session, null, exact = false)!!
            assertTrue("$typed, $unit: ${session.unitY}", NativeEngine.plotPreview(sheet.inkText()).isNotEmpty())
            assertTrue(session.canInsert)
            assertEquals(8, session.range.top - session.range.bottom)
        }
    }

    @Test
    fun functionsCanBeAddedToAxesOfInk() {
        val session = testSession(drawn = 1, unitY = null)
        assertEquals('g', session.f.letter)
        assertFalse("nothing to add", session.canInsert)
        session.press("x²")
        assertFalse("its unit is not known", session.canInsert)
        assertTrue(session.asksForY)
        assertFalse(session.asksForX)
        session.setUnits(session.unitX, TickUnit(2.0))
        assertTrue(session.canInsert)
        assertTrue(session.named)
        assertFalse(session.setRange(AxisEnd.RIGHT, 9))
        session.moveOrigin(0f, 0f)
        assertEquals(200f, session.originX, 0f)
        assertFalse(session.canFit)
        assertEquals('h', session.nextLetter)
    }

    @Test
    fun numbersAreSaidRounded() {
        assertEquals(Said("2", true), Said.of(2.0))
        assertEquals(Said("0.54", false), Said.of(0.5403023058681398))
        assertEquals(Said("-1.5", true), Said.of(-1.5))
        assertEquals(Said("0", false), Said.of(-0.001))
        assertEquals(Said("1000000", true), Said.of(1e6))
    }

    /** Whatever is typed, the state fits what the engine says about the text. */
    @Test
    fun theStateFitsTheTerm() {
        val random = Random(7)
        val all = (GraphKey.entries - GraphKey.CLEAR) + keys("x x² 2 3 + − ( ) x 1")
        repeat(300) {
            val session = testSession()
            repeat(40) {
                session.type(all.random(random))
                val line = session.f
                val found = if (line.formula.isEmpty) null else NativeEngine.plotCheck(line.formula.term)
                when (line.state) {
                    LineState.Empty -> assertNull(found)
                    LineState.Valid, LineState.OutOfRange, LineState.NoValues -> {
                        assertEquals(line.formula.term, NativeEngine.PLOT_OK, found)
                        assertEquals(line.formula.term, line.term)
                    }
                    is LineState.Mistake -> {
                        assertTrue(found != NativeEngine.PLOT_OK)
                        assertTrue((line.state as LineState.Mistake).signs.last < line.formula.signs.size)
                    }
                    else -> assertTrue(found != NativeEngine.PLOT_OK)
                }
                line.term?.let { assertEquals("only complete terms are drawn", NativeEngine.PLOT_OK, NativeEngine.plotCheck(it)) }
            }
        }
    }
}
