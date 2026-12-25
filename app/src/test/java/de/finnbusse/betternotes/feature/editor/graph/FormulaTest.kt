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

    /** What a line of the table of letters says: the line, the text for the engine, and the line after one ⌫. */
    private class Row(val keys: String, val shown: String, val term: String, val deleted: String)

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
            Triple("x sin x", "xsin(x)", "x*sin(x)"),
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
        assertEquals("3(2*abs(x+1))", outer.term)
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

    /** Whatever is typed on a real keyboard is the function it says, or it is not taken. */
    @Test
    fun exponentsThatAreTypedMeanWhatTheyMeanOnPaper() {
        val cases = mapOf(
            "x³" to "x{3}", "2x³-3x" to "2x{3}−3x", "a²" to "a{2}", "3²" to "3{2}", "(x+1)³" to "(x+1){3}",
            "e^(-x^2)" to "e{(−x{2})}", "e^-x^2" to "e{−x{2}}", "e^(-x^2)+1" to "e{(−x{2})}+1", "e^-x^2+1" to "e{−x{2}}+1",
            "e^(-x²/2)" to "e{(−x{2}/2)}", "2^x²" to "2{x{2}}", "x^2^3" to "x{2{3}}", "e**x**2" to "e{x{2}}", "e^x^2(x-1)" to "e{x{2}}(x−1)",
            "sin^2(x)" to "sin²(x)", "sin²(x)" to "sin²(x)", "cos^(2)(x)" to "cos²(x)", "sin³(x)+1" to "sin³(x)+1", "ln^2x" to "ln²(x)", "sin^2 x" to "sin²(x)",
            "sin^2(x)+cos^2(x)" to "sin²(x)+cos²(x)", "sin^(-1)(x)" to "arcsin(x)", "sin^-1x" to "arcsin(x)", "asin^2(x)" to "a·sin²(x)",
            "log2(8)" to "log2(8)", "sin(x)^2" to "sin(x){2}",
        )
        for ((typed, shown) in cases) {
            val formula = write(typed)
            assertEquals(typed, shown, seen(formula.settled()))
            assertEquals(typed, NativeEngine.PLOT_OK, NativeEngine.plotCheck(formula.term.replace("a*", "2*").replace("a^", "2^")))
            assertEquals("$typed comes back", shown, seen(Formula.reopened(formula.term)))
            assertEquals("$typed is kept", formula.settled(), Formula.restored(formula.saved(), formula.cursor))
        }
        val out = DoubleArray(4)
        assertTrue(NativePlotEngine.reach(write("sin²(x)").term, 1.0, 1.0 + 1e-9, out))
        assertEquals("the engine means the same", kotlin.math.sin(1.0) * kotlin.math.sin(1.0), out[0], 1e-6)
        // what can be nothing of that is not taken, and nothing changes
        for ((typed, next) in listOf("sin^" to 'x', "sin^" to '1', "sin^-" to '2', "ln^" to '-', "x+" to '^', "x+" to '²', "e^x^2" to '^', "" to '³')) {
            write(typed).let { assertEquals("$next behind $typed", it, it.typed(next)) }
        }
        assertEquals("nothing is seen of half an exponent, and ⌫ takes it back", "sin(x)", seen(write("sin^").typed(GraphKey.DELETE).typed('x')!!))
        assertEquals("the key xⁿ leaves an exponent as before", "e{−x}2", seen(type("e xⁿ − x xⁿ 2")))
    }

    @Test
    fun aTermOfTheEngineBecomesTheSameFormula() {
        for (typed in listOf("x² − 3", "e xⁿ − 0 , 5 x", "2 xⁿ ( x + 1 )", "| x ) − 1", "√ x ) sin x ) x²", "( x + 1 ) x²")) {
            val formula = type(typed)
            assertEquals(typed, seen(formula), seen(Formula.reopened(formula.term)))
        }
        assertEquals("−0,5", seen(Formula.of("-0,5")))
        assertEquals("0,5", seen(Formula.of("0.5")))
    }

    @Test
    fun theTimesBesideALetterIsWrittenAndDeletedWithTheSignBehindIt() {
        val rows = listOf(
            Row("a x²", "a·x{2}", "a*x^(2)", "a"),
            Row("b x", "b·x", "b*x", "b"),
            Row("a b", "a·b", "a*b", "a"),
            Row("2 a", "2a", "2*a", "2"),
            Row("a 2", "a·2", "a*2", "a"),
            Row("x a", "x·a", "x*a", "x"),
            Row("( x + 1 ) a", "(x+1)·a", "(x+1)*a", "(x+1)"),
            Row("a (", "a·()", "a*()", "a"),
            Row("a sin", "a·sin()", "a*sin()", "a"),
            Row("2 sin", "2sin()", "2*sin()", "2"),
            Row("a xⁿ 2", "a{2}", "a^(2)", "a{}"),
            Row("k xⁿ x", "k{x}", "k^(x)", "k{}"),
            Row("e xⁿ − k x", "e{−k·x}", "e^(-k*x)", "e{−k}"),
            // and what follows from the same rule
            Row("a xⁿ 2 + a xⁿ 2 xⁿ x", "a{2}+a{2}·x", "a^(2)+a^(2)*x", "a{2}+a{2}"),
            Row("a √", "a·√()", "a*sqrt()", "a"),
            Row("a |", "a·||", "a*abs()", "a"),
            Row("a π", "a·π", "a*π", "a"),
            Row("π a", "πa", "π*a", "π"),
            Row("e a", "e·a", "e*a", "e"),
            Row("a / b", "a/b", "a/b", "a/"),
            Row("a − b", "a−b", "a-b", "a−"),
        )
        for (row in rows) {
            val formula = type(row.keys)
            assertEquals(row.keys, row.shown, seen(formula))
            assertEquals(row.keys, row.term, formula.term)
            assertEquals("${row.keys} ⌫", row.deleted, seen(formula.typed(GraphKey.DELETE)))
        }
    }

    @Test
    fun theCursorStandsBehindTheTimesNobodyHasTyped() {
        val formula = type("a x")
        assertEquals("a·x is two signs with three gaps", 2, formula.signs.size)
        assertEquals("a·2x", seen(formula.at(1).typed(GraphKey.D2)))
        assertEquals("a+x", seen(formula.at(1).typed(GraphKey.PLUS)))
        assertEquals("the · goes with the letter in front of it too", "x", seen(formula.at(1).typed(GraphKey.DELETE)))
        assertEquals("a·x", seen(type("a · x")))
        assertEquals("a typed one is a sign", 3, type("a · x").signs.size)
    }

    @Test
    fun theLettersAreCountedInTheOrderInWhichTheyAppear() {
        assertEquals("", type("x² − e").letters)
        assertEquals("ba", type("b x + a b").letters)
        assertEquals("abcdkmnpqrst", type("a b c d k m n p q r s t").letters)
    }

    @Test
    fun lettersTypedOneAfterTheOtherAreReadTogether() {
        val cases = mapOf(
            "tan" to "tan()", "a tan" to "a·tan()", "atan(" to "a·tan()", "asin(" to "a·sin()", "acos(x" to "a·cos(x)",
            "arcsin" to "arcsin()", "arcsin(x)" to "arcsin(x)", "arccos(x)" to "arccos(x)", "arctan(" to "arctan()",
            "sin^-1(x)" to "arcsin(x)", "tan^-1(" to "arctan()", "2cos^-1(x)+1" to "2arccos(x)+1",
            "abs" to "||", "exp" to "exp()", "exp(" to "exp()", "sqrt" to "√()", "sqrt(2" to "√(2)",
            "pi" to "π", "2pi" to "2π", "p" to "p", "t" to "t", "pq" to "p·q", "tt" to "t·t",
            "sinhx" to "sinh(x)", "cosh(x)" to "cosh(x)", "tanh(x)" to "tanh(x)",
            "log(x)" to "log(x)", "log10(x)" to "log10(x)", "ln(x)" to "ln(x)",
            "ax^2+bx+c" to "a·x{2}+b·x+c", "a*x" to "a·x", "ab" to "a·b", "k^x" to "k{x}", "st" to "s·t",
            "sin x" to "sin(x)", "ASIN(" to "a·sin()", "xsinx" to "xsin(x)", "xtanx" to "xtan(x)",
        )
        for ((typed, shown) in cases) assertEquals(typed, shown, seen(write(typed).settled()))
        assertEquals("a and sin, not the inverse", "a*sin(x)", write("asin(x)").term)
    }

    @Test
    fun aLetterThatBeginsANameIsNoneYet() {
        for ((typed, isNaming) in listOf("t" to true, "ta" to true, "tan" to false, "tx" to false, "t+" to false, "t " to false, "a" to true, "ax" to false, "k" to false, "m" to false, "2s" to true, "kt" to true, "tk" to false)) {
            assertEquals(typed, isNaming, write(typed).isNaming)
        }
        assertFalse("after a rest it is a letter", write("t").rested().isNaming)
        fun slowly(text: String) = text.fold(Formula.EMPTY) { formula, char -> formula.typed(char)!!.rested() }
        for (typed in listOf("tan(x)", "atan(x)", "arcsin(x)", "sinh(x)", "2pi", "sin^2(x)", "sin^-1(x)", "log2(8)", "sqrt(x)", "abs(x)")) {
            assertEquals("$typed, typed slowly", seen(write(typed)), seen(slowly(typed)))
        }
        assertEquals("ta", write("ta").rested().letters)
        assertEquals("another place ends the name", "t·a·n", seen(write("ta").rested().at(0).at(2).typed('n')!!.settled()))
        assertEquals("nothing else changes", "k·t", seen(write("kt").settled()))
        assertEquals("the name shows no · in it", "k·ta", seen(write("kta")))
        assertEquals("t·a", seen(write("ta").settled()))
        assertFalse("from the row of letters it is one at once", type("t").isNaming)
        assertEquals("and never becomes a name", "t·a·n", seen(type("t a n")))
        assertEquals("a slip in the middle of a name", "tan()", seen(write("tb").typed(GraphKey.DELETE).typed('a')!!.typed('n')!!))
        assertFalse("what was typed after a tap elsewhere begins anew", write("ta").at(0).at(2).typed('n')!!.isNaming)
    }

    @Test
    fun aFormulaComesBackAsItWas() {
        for (typed in listOf("a x² + b x + c", "2 a sin b x", "2 · a", "x · sin x", "e xⁿ − k x ( x − 1", "| x ) + √ a", "π a / 2", "a xⁿ 2 xⁿ x")) {
            val formula = type(typed)
            assertEquals(typed, seen(formula), seen(Formula.reopened(formula.term)))
            assertEquals(typed, formula, Formula.restored(formula.saved(), formula.cursor))
        }
        assertEquals("a term from elsewhere may call the inverse asin", listOf<Sign>(Sign.Open("asin")), Formula.of("asin(").signs)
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
            check("it can be saved in any state", Formula.restored(formula.saved(), formula.cursor) == formula)
            if (NativeEngine.plotCheck(formula.term) == NativeEngine.PLOT_OK) {
                check("it is the same when it is opened again", seen(Formula.reopened(formula.term)) == seen(formula))
            }
            // an exponent that was entered by a tap is one more thing to go back out of
            if (jumps) typed += formula.signs.count { it == Sign.Up }
            repeat(typed) { formula = formula.typed(GraphKey.DELETE) }
            check("deleting as often as typed leaves nothing", formula.isEmpty)
        }
        assertTrue("only $complete complete terms", complete > 5_000)
    }
}
