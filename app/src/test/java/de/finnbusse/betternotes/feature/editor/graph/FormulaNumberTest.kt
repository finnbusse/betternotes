package de.finnbusse.betternotes.feature.editor.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormulaNumberTest {
    private fun formula(text: String) = keys(text).fold(Formula.EMPTY) { formula, key -> formula.typed(key) }

    /** The number [which] of what [text] types. */
    private fun number(text: String, which: Int = 0) = FormulaNumber.allIn(formula(text))[which]
    private fun moved(text: String, steps: Int, which: Int = 0) = seen(number(text, which).moved(steps))

    @Test
    fun aStepIsAsFineAsWhatWasWritten() {
        val steps = listOf(
            "3" to "4", "2 5" to "26", "1 0" to "11", "1 0 0" to "110", "4 0 0 0" to "4100", "1 2 0" to "130", "1 0 5" to "106",
            "0 , 5" to "0,6", "2 , 5 0" to "2,51", "0 , 9" to "1,0", "0" to "1", "1 2 , 5" to "12,6",
        )
        for ((typed, next) in steps) assertEquals(typed, next, moved(typed, 1))
        assertEquals("decimals stay", "1,1", moved("0 , 9", 2))
        assertEquals("the step does not change on the way", "90", moved("1 0 0", -1))
        assertEquals("80", moved("1 0 0", -2))
        assertEquals("0,05", moved("0 , 0 7", -2))
    }

    @Test
    fun throughZeroTheSignTurns() {
        assertEquals(listOf("x{2}−2", "x{2}−1", "x{2}+0", "x{2}+1"), (-1..2).map { moved("x² − 1", it, which = 1) })
        assertEquals("at the beginning a + is not written", listOf("−1x", "0x", "1x"), (0..2).map { moved("− 1 x", it) })
        assertEquals(listOf("2x", "1x", "0x", "−1x"), (0 downTo -3).map { moved("2 x", it) })
        assertEquals("behind a bracket too", "(−1+x)", moved("( 1 + x )", -2))
        assertEquals("sin(−1x)", moved("sin 1 x", -2))
        assertEquals("e{0,1x}", moved("e xⁿ − 0 , 5 x", 6))
    }

    @Test
    fun whereItStandsSaysHowFarItGoes() {
        fun ends(text: String, which: Int = 0) = listOf(-1_000_000, 1_000_000).map { steps -> seen(number(text, which).moved(steps)) }
        assertEquals("in a sum", listOf("x−9999", "x+9999"), ends("x + 3"))
        assertEquals("in front of a factor", listOf("−9999,0x", "9999,0x"), ends("0 , 5 x"))
        assertEquals("above an x", listOf("x{−9}", "x{9}"), ends("x xⁿ 3"))
        assertEquals("above a bracket", listOf("(x+a){−9}", "(x+a){9}"), ends("( x + a ) xⁿ 3"))
        assertEquals("above a number", listOf("2{0}", "2{9999}"), ends("2 xⁿ 3", which = 1))
        assertEquals("a part of an exponent is a number of a sum", listOf("e{−9999x}", "e{9999x}"), ends("e xⁿ 2 x"))
        assertEquals("behind a ·", listOf("x·0", "x·9999"), ends("x · 3"))
        assertEquals("also behind one nobody has typed", listOf("a·0", "a·9999"), ends("a 3"))
        assertEquals("below a line it is never 0", listOf("x/1", "x/9999"), ends("x / 3"))
        assertEquals(listOf("x/0,1", "x/9999,0"), ends("x / 2 , 5"))
        assertEquals("whoever has typed more keeps it", listOf("−9999", "12000"), ends("1 2 0 0 0"))
        assertEquals(listOf("x{−9}", "x{15}"), ends("x xⁿ 1 5"))
    }

    @Test
    fun itIsFoundByEachOfItsSigns() {
        val formula = formula("x² − 1 2 , 5 a")
        assertNull("x", FormulaNumber.at(formula, 0))
        assertEquals("2", FormulaNumber.at(formula, 2).toString())
        for (sign in 4..8) assertEquals("sign $sign", 4..8, FormulaNumber.at(formula, sign)!!.signs)
        assertNull("a letter is none", FormulaNumber.at(formula, 9))
        assertEquals(listOf("2", "12,5"), FormulaNumber.allIn(formula).map { it.toString() })
        for (none in listOf("π", "e", "x + ,", "1 ,", "1 , 2 , 3", "x − a", "1 2 3 4 5 6 7 8 9 0 1 2 3")) assertEquals(none, emptyList<FormulaNumber>(), FormulaNumber.allIn(formula(none)))
    }

    @Test
    fun theCursorStandsBehindIt() {
        val formula = number("2 x + 9 9").moved(-3)
        assertEquals("−1x+99", seen(formula))
        assertEquals("behind the 1", 2, formula.cursor)
        assertEquals(1, number("2 x + 9 9").moved(0).cursor)
        assertEquals("still inside of the exponent", 3, number("x xⁿ 8 + 1").moved(1).cursor)
    }

    @Test
    fun whatPullingHasLeftIsTidied() {
        val cases = listOf(
            "1 x²" to "x{2}", "1 x² + 0" to "x{2}", "x² − 0" to "x{2}", "x² + 0 , 0 + 3" to "x{2}+3", "x − 1 x²" to "x−x{2}", "1 sin x" to "sin(x)",
            "1 a x" to "a·x", "a · 1 x" to "a·x", "( x + 0 ) x²" to "(x){2}", "1 ( x + 1 )" to "(x+1)",
            // these mean something
            "1" to "1", "0" to "0", "x + 1" to "x+1", "1 + x" to "1+x", "1 xⁿ x" to "1{x}", "x / 1 x" to "x/1x", "0 x" to "0x", "x + 0 , 5" to "x+0,5",
            "1 0 x" to "10x", "1 , 0 x" to "1,0x", "x + 0 x" to "x+0x", "x xⁿ 0" to "x{0}", "x / 1" to "x/1",
        )
        for ((typed, tidy) in cases) assertEquals(typed, tidy, seen(FormulaNumber.tidied(formula(typed))))
    }
}
