package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormulaTest {
    private fun type(text: String, start: Formula = Formula.EMPTY): Formula = keys(text).fold(start) { formula, key -> formula.typed(key) }

    private fun write(text: String): Formula = text.fold(Formula.EMPTY) { formula, char -> formula.typed(char) ?: formula }

    @Test
    fun keysWriteWhatAMathsBookShows() {
        for ((keys, shown) in KEY_TABLE) assertEquals(keys, shown, seen(type(keys)))
        val terms = KEY_TABLE.map { (keys, _) -> type(keys).term }
        assertEquals(
            listOf(
                "2x^(2)", "x^(2)", "(x+1)^(2)", "2^(x)", "e^(-x)", "e^(-0,5x)", "e^(-x)(x+1)", "x^(2)-3", "x^(3)(x-1)",
                "2^((x+1))", "e^(-x^(2))", "sin(2(x-1))", "3(2(x+1)-4)", "2^((x+1))-3", "abs(x)-1",
            ),
            terms,
        )
        for (term in terms) assertEquals(term, NativeEngine.PLOT_OK, NativeEngine.plotCheck(term))
        val cases = listOf(
            Triple("( e xⁿ − x ) x²", "(e{−x}){2}", "(e^(-x))^(2)"),
            Triple("x x² x²", "x{2}x{2}", "x^(2)x^(2)"),
            Triple("+ x²", "+x{2}", "+x^(2)"),
            Triple("( x²", "(x{2})", "(x^(2))"),
            Triple("0 , x²", "0,", "0,"),
            Triple("0 , xⁿ", "0,", "0,"),
            Triple("1 2 xⁿ x", "12{x}", "12^(x)"),
            Triple("e x²", "e{2}", "e^(2)"),
            Triple("| x ) x²", "|x|{2}", "abs(x)^(2)"),
            Triple("e xⁿ x + 1", "e{x}+1", "e^(x)+1"),
            Triple("e xⁿ x · 2", "e{x}·2", "e^(x)*2"),
            Triple("e xⁿ x / 2", "e{x}/2", "e^(x)/2"),
            Triple("e xⁿ x xⁿ x", "e{x}x", "e^(x)x"),
            Triple("e xⁿ · 2", "e·2", "e*2"),
            Triple("e xⁿ xⁿ 2", "e2", "e2"),
            Triple("e xⁿ sin x ) + 1", "e{sin(x)}+1", "e^(sin(x))+1"),
            Triple("e xⁿ ( x + 1 ) x", "e{(x+1)}x", "e^((x+1))x"),
            Triple("e xⁿ 2 ( x", "e{2}(x)", "e^(2)(x)"),
            Triple("( 2 xⁿ x )", "(2{x})", "(2^(x))"),
            Triple("2 xⁿ ( x + sin x", "2{(x+sin(x))}", "2^((x+sin(x)))"),
            Triple("√ x + 1 ) + 2", "√(x+1)+2", "sqrt(x+1)+2"),
            Triple("ln x", "ln(x)", "ln(x)"),
            Triple("x )", "x", "x"),
            Triple("π x", "πx", "πx"),
        )
        for ((keys, shown, term) in cases) {
            val formula = type(keys)
            assertEquals(keys, shown, seen(formula))
            assertEquals(keys, term, formula.term)
        }
    }

    @Test
    fun keysThatCanDoNothingAreOff() {
        val off = GraphKey.entries.filterNot { Formula.EMPTY.can(it) }
        assertEquals(setOf(GraphKey.POWER, GraphKey.CLOSE, GraphKey.DELETE, GraphKey.CLEAR), off.toSet())
        for ((typed, key) in listOf("0 ," to GraphKey.SQUARE, "0 ," to GraphKey.POWER, "x +" to GraphKey.POWER, "x x²" to GraphKey.POWER, "( x )" to GraphKey.CLOSE)) {
            assertFalse("$key behind $typed", type(typed).can(key))
            type(typed).let { assertSame(it, it.typed(key)) }
        }
        for ((typed, key) in listOf("2" to GraphKey.POWER, "( x" to GraphKey.CLOSE, "2 xⁿ x" to GraphKey.POWER, "x² −" to GraphKey.SQUARE)) {
            assertTrue("$key behind $typed", type(typed).can(key))
        }
    }

    @Test
    fun deletingTakesOneSignAndGoesBackIntoAnExponent() {
        val steps = listOf("x{2}−sin(0,5)", "x{2}−sin(0,)", "x{2}−sin(0)", "x{2}−sin()", "x{2}−", "x{2}", "x", "")
        var formula = type("x² − sin 0 , 5")
        for (step in steps) {
            assertEquals(step, seen(formula))
            formula = formula.typed(GraphKey.DELETE)
        }
        formula = type("e xⁿ − x + 1 ⌫ ⌫")
        assertEquals("e{−x}", seen(formula))
        assertEquals(-1, formula.exponentAt(formula.cursor))
        formula = formula.typed(GraphKey.DELETE)
        assertEquals("e{−}", seen(formula))
        assertEquals("inside again", 1, formula.exponentAt(formula.cursor))
        assertEquals("e{−2x}", seen(type("2 x", formula)))
        assertEquals("e{}", seen(formula.typed(GraphKey.DELETE)))
        assertEquals("e", seen(type("⌫ ⌫", formula)))
        assertEquals("", seen(type("3 ( x + 1").typed(GraphKey.CLEAR)))
    }

    @Test
    fun theCursorCanStandInEveryGap() {
        val formula = type("e xⁿ − x x² + 3")
        for (gap in 0..formula.signs.size) assertEquals(gap, formula.at(gap).cursor)
        assertEquals("e{−4x{2}}+3", seen(formula.at(3).typed(GraphKey.D4)))
        assertEquals("in the middle an exponent takes every sign", "e{−+x{2}}+3", seen(formula.at(3).typed(GraphKey.PLUS)))
        assertEquals("at its end it is left", "e{−x{2}}·+3", seen(formula.at(7).typed(GraphKey.TIMES)))
        // an exponent that was opened and left empty goes
        val opened = type("x + 2 xⁿ")
        assertEquals("x+2{}", seen(opened))
        assertEquals("x+2", seen(opened.at(0)))
        assertEquals(0, opened.at(0).cursor)
        assertEquals(3, opened.at(5).cursor)
    }

    @Test
    fun openBracketsAreClosedWhereTheyEnd() {
        val formula = type("2 xⁿ ( x + 1")
        assertEquals("2^((x+1))", formula.term)
        assertEquals(1, formula.openAt(formula.signs.lastIndex).size)
        assertEquals(0, formula.openAt(formula.signs.size).size)
        val outer = type("3 ( 2 | x + 1")
        assertEquals("3(2abs(x+1))", outer.term)
        assertEquals(listOf(Sign.Open(Formula.BAR), Sign.Open("")), outer.openAt(outer.signs.size))
    }

    @Test
    fun placesInTheTermBelongToSigns() {
        val formula = type("sin x ) + √ 2") // sin(x)+sqrt(2)
        assertEquals("sin(x)+sqrt(2)", formula.term)
        val signs = formula.term.indices.map { formula.signAt(it) }
        assertEquals(listOf(0, 0, 0, 0, 1, 2, 3, 4, 4, 4, 4, 4, 5, 6), signs)
        for (gap in 0..formula.signs.size) assertEquals(gap, formula.signAt(formula.placeOf(gap)))
    }

    @Test
    fun aRealKeyboardWritesTheSame() {
        val cases = mapOf(
            "0,5x^2" to "0,5x{2}", // the exponent is left by the next sign
            "x^2 - 3" to "x{2}−3",
            "x**3+1" to "x{3}+1",
            "2*x" to "2·x",
            "sin(x)" to "sin(x)",
            "2sinx" to "2sin(x)",
            "cos2x" to "cos(2x)",
            "arctan(x)" to "arctan(x)",
            "wurzel(x)" to "√(x)",
            "sqrt(x)+1" to "√(x)+1",
            "|x-1|+2" to "|x−1|+2",
            "abs(x)" to "|x|",
            "2pi" to "2π",
            "e^-x" to "e{−x}",
            "exp(2x)" to "exp(2x)",
            "log2(8)" to "log2(8)",
            "SIN(X)" to "sin(x)",
            "1.5x" to "1,5x",
            "x²" to "x{2}",
        )
        for ((typed, shown) in cases) assertEquals(typed, shown, seen(write(typed)))
        assertNull(Formula.EMPTY.typed('?'))
        assertNull(Formula.EMPTY.typed('='))
    }

    @Test
    fun aTermOfTheEngineBecomesTheSameFormula() {
        for (typed in listOf("x² − 3", "e xⁿ − 0 , 5 x", "2 xⁿ ( x + 1 )", "| x ) − 1", "√ x ) sin x ) x²", "( x + 1 ) x²")) {
            val formula = type(typed)
            assertEquals(typed, seen(formula), seen(Formula.of(formula.term)))
        }
        assertEquals("−0,5", seen(Formula.of("-0,5")))
        assertEquals("0,5", seen(Formula.of("0.5")))
    }

    /** Whatever is typed: no key throws, the engine takes the text or says what is missing, and it can all be deleted. */
    @Test
    fun anySequenceOfKeysIsATerm() {
        val random = Random(13)
        val all = GraphKey.entries - GraphKey.CLEAR
        // what comes often in a term comes often here, so that long ones that are right appear too
        val likely = keys("x x x² xⁿ ( ) 2 3 5 + − · sin √") + all
        var complete = 0
        repeat(3_000) { round ->
            val jumps = round % 2 == 1
            var formula = Formula.EMPTY
            var typed = 0
            val pressed = ArrayList<GraphKey>()
            fun check(what: String, holds: Boolean) {
                if (!holds) throw AssertionError("$what: round $round, $pressed, ${formula.term}")
            }
            repeat(40) {
                var key = (if (random.nextInt(3) == 0) all else likely).random(random)
                if (key == GraphKey.DELETE && random.nextBoolean()) key = GraphKey.X
                pressed += key
                val next = formula.typed(key)
                check("off means nothing happens", formula.can(key) == (next !== formula))
                // x² writes the x too where there is none
                if (next !== formula) typed += maxOf(1, next.length - formula.length)
                formula = next
                check("every exponent ends", formula.signs.count { it == Sign.Up } == formula.signs.count { it == Sign.Down })
                if (jumps && random.nextInt(8) == 0) formula = formula.at(random.nextInt(formula.signs.size + 1))
                val found = NativeEngine.plotCheck(formula.term)
                if (found == NativeEngine.PLOT_OK) complete++ else check("the engine points into the term", found ushr 8 <= formula.term.length)
            }
            formula = formula.at(formula.signs.size)
            // an exponent that was entered by a tap is one more thing to go back out of
            if (jumps) typed += formula.signs.count { it == Sign.Up }
            repeat(typed) { formula = formula.typed(GraphKey.DELETE) }
            check("deleting as often as typed leaves nothing", formula.isEmpty)
        }
        assertTrue("only $complete complete terms", complete > 5_000)
    }
}
