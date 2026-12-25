package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A number written with digits in a formula, which a finger can pull or a key can count. π, e and
 * letters are none.
 *
 * What it can become follows from where it stands: in a sum everything, above an x only what a pupil
 * writes there, behind a · or as an exponent on a number nothing below 0, below a line never 0.
 * How far one step goes was said by whoever wrote it: 2,50 goes by 0,01, 3 by 1 and 4000 by 100.
 *
 * @property signs its signs in the formula, a + or − that belongs to it included
 */
@Immutable
internal class FormulaNumber private constructor(val formula: Formula, val signs: IntRange, private val digits: IntRange) {
    private val text = formula.text(digits)
    private val decimals = text.indexOf(',').let { if (it < 0) 0 else text.length - 1 - it }

    /** All in units of the last digit that is written. */
    private val value = text.replace(",", "").toLong().let { if (signs.first < digits.first && formula.signs[signs.first] == MINUS) -it else it }
    private val step = if (decimals > 0) 1 else stepOf(abs(value))
    private val ends: LongRange

    /** Something it is added to stands in front of it, so its sign has to be there. */
    private val isAdded = signs.first < digits.first && signs.first > 0 && !opens(formula.signs[signs.first - 1])

    init {
        val one = pow(decimals)
        val before = formula.signs.getOrNull(digits.first - 1)
        val usual = when {
            before == OVER -> step.toLong()..MOST * one
            before != null && !opens(before) && before != PLUS && before != MINUS -> 0L..MOST * one
            else -> when (above()) {
                Above.NUMBER -> 0L..MOST * one
                Above.TERM -> -MOST_ABOVE * one..MOST_ABOVE * one
                Above.NOTHING -> -MOST * one..MOST * one
            }
        }
        // whoever has typed more than that keeps it
        ends = min(usual.first, value)..max(usual.last, value)
    }

    private enum class Above { NOTHING, NUMBER, TERM }

    /** What it stands above, when it is all of an exponent. */
    private fun above(): Above {
        val all = formula.signs
        val up = signs.first - 1
        if (all.getOrNull(up) != Sign.Up || all[signs.last + 1] != Sign.Down) return Above.NOTHING
        val base = all.getOrNull(up - 1)
        return if (base is Sign.Plain && isDigit(base)) Above.NUMBER else Above.TERM
    }

    /** The formula with this number [steps] steps larger, or smaller, and the cursor behind it. */
    fun moved(steps: Int): Formula {
        val next = (value + steps.toLong() * step).coerceIn(ends.first, ends.last)
        val written = ArrayList<Sign>()
        val hadPlus = signs.first < digits.first && formula.signs[signs.first] == PLUS
        if (next < 0) written += MINUS else if (isAdded || hadPlus) written += PLUS
        val figures = abs(next).toString().padStart(decimals + 1, '0')
        for (i in figures.indices) {
            if (decimals > 0 && i == figures.length - decimals) written += Sign.Plain(',')
            written += Sign.Plain(figures[i])
        }
        return if (next == value) formula.at(signs.last + 1) else formula.replaced(signs, written)
    }

    override fun toString(): String = formula.text(digits)

    companion object {
        private const val MOST = 9_999L
        private const val MOST_ABOVE = 9L

        /** A longer row of digits is no number a hand has written. */
        private const val LONGEST = 12

        private val PLUS = Sign.Plain('+')
        private val MINUS = Sign.Plain('−')
        private val OVER = Sign.Plain('/')

        private fun isDigit(sign: Sign?) = sign is Sign.Plain && (sign.char.isDigit() || sign.char == ',')
        private fun opens(sign: Sign) = sign is Sign.Open || sign == Sign.Up
        private fun pow(n: Int): Long = (1..n).fold(1L) { ten, _ -> ten * 10 }

        /** The place of the last figure that is not 0, at most a tenth of the first one. */
        private fun stepOf(whole: Long): Int {
            var place = 1L
            while (whole > 0 && whole % (place * 10) == 0L) place *= 10
            var tenth = 1L
            while (whole >= tenth * 100) tenth *= 10
            return min(place, tenth).toInt()
        }

        /** The number sign [sign] of [formula] belongs to, with the + or − in front of it; null when it is part of none. */
        fun at(formula: Formula, sign: Int): FormulaNumber? {
            val all = formula.signs
            var from = sign
            if ((all.getOrNull(from) == PLUS || all.getOrNull(from) == MINUS) && isDigit(all.getOrNull(from + 1))) from++
            if (!isDigit(all.getOrNull(from))) return null
            var to = from
            while (isDigit(all.getOrNull(from - 1))) from--
            while (isDigit(all.getOrNull(to + 1))) to++
            val text = formula.text(from..to)
            if (text.length > LONGEST || text.startsWith(',') || text.endsWith(',') || text.count { it == ',' } > 1) return null
            val before = all.getOrNull(from - 1)
            return FormulaNumber(formula, (if (before == PLUS || before == MINUS) from - 1 else from)..to, from..to)
        }

        /** All numbers of [formula], from left to right. */
        fun allIn(formula: Formula): List<FormulaNumber> {
            val found = ArrayList<FormulaNumber>()
            var i = 0
            while (i < formula.signs.size) {
                val number = if (isDigit(formula.signs[i])) at(formula, i) else null
                if (number != null) found += number
                i = if (number != null) number.signs.last + 1 else i + 1
            }
            return found
        }

        /** [formula] as one would write it: no 1 in front of a factor, and nothing is added that is 0. Pulling leaves both. */
        fun tidied(formula: Formula): Formula {
            var tidy = formula
            var i = 0
            while (i < tidy.signs.size) {
                val all = tidy.signs
                val number = if (isDigit(all[i])) at(tidy, i) else null
                if (number == null) {
                    i++
                    continue
                }
                val next = all.getOrNull(number.signs.last + 1)
                val before = all.getOrNull(number.digits.first - 1)
                val isFactor = next is Sign.Open || next is Sign.Plain && !Formula.isOperator(next)
                val ends = next == null || next is Sign.Close || next == Sign.Down || next == PLUS || next == MINUS
                val gone = when {
                    number.text == "1" && isFactor && before != OVER -> number.digits
                    number.value == 0L && ends && number.isAdded -> number.signs
                    else -> null
                }
                if (gone == null) i = number.signs.last + 1 else tidy = tidy.replaced(gone, emptyList())
                if (gone != null) i = gone.first
            }
            return tidy
        }
    }
}
