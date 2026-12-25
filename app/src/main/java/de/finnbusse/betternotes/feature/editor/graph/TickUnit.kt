package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** What one tick of an axis stands for: a decimal number, or some twelfths of π. */
@Immutable
internal data class TickUnit(val value: Double) {
    /** How many twelfths of π it is; 0 for a decimal number. */
    val twelfths: Int get() = (value * 12 / PI).let { n -> if (n >= 0.5 && n <= MOST_PI * 12 + 0.5 && abs(n - n.roundToInt()) < SAME) n.roundToInt() else 0 }

    val isPi: Boolean get() = twelfths != 0

    /** As the line `units` of a plot takes it. */
    val term: String get() = if (twelfths == 12) "pi" else BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    /** As it is read: "0,5", "π/2". */
    fun written(decimal: Char): String = if (isPi) ofPi(twelfths, 12) else term.replace('.', decimal)

    /** As somebody would type it: "0,5", "π/2", "3π/2". */
    val formula: Formula get() = Formula.of(if (isPi) ofPi(twelfths, 12) else term)

    /** The next unit of the row … 0,5 1 2 5 10 20 50 …, or the one before; itself where the row ends. */
    fun next(isLarger: Boolean): TickUnit {
        val near = 10.0.pow(floor(log10(value)))
        val row = listOf(0.5, 1.0, 2.0, 5.0, 10.0, 20.0).map { rounded(it * near) }
        val next = if (isLarger) row.first { it > value * (1 + SAME) } else row.last { it < value * (1 - SAME) }
        return if (next in LEAST..MOST) TickUnit(next) else this
    }

    companion object {
        val ONE = TickUnit(1.0)
        val PI_UNIT = TickUnit(PI)

        /** What can be typed as a decimal number, with [DECIMALS] at most. */
        private const val LEAST = 0.001
        private const val MOST = 5_000_000.0
        private const val DECIMALS = 4

        /** What can stand before π and below it. */
        private const val MOST_PI = 12
        private const val SAME = 1e-9

        /** What is offered to choose from. */
        val CHOICES_X = listOf(TickUnit(0.5), ONE, TickUnit(2.0), TickUnit(5.0), TickUnit(10.0), PI_UNIT)
        val CHOICES_Y = listOf(TickUnit(0.5), ONE, TickUnit(2.0), TickUnit(5.0), TickUnit(10.0), TickUnit(20.0))

        private val OF_PI = Regex("(?:(\\d{1,2})·?)?π(?:/(\\d{1,2}))?")
        private val DECIMAL = Regex("\\d{1,7}(?:,\\d{1,$DECIMALS})?")

        private fun rounded(value: Double) = BigDecimal(value).round(MathContext(3)).toDouble()

        /** [parts] of [of] parts of π. Whole ones are the same number as [PI] times it. */
        fun pi(parts: Int, of: Int): TickUnit? {
            if (of <= 0 || parts * 12 % of != 0) return null
            val twelfths = parts * 12 / of
            return TickUnit(if (twelfths % 12 == 0) PI * (twelfths / 12) else PI * twelfths / 12)
        }

        /** A number of parts of π as a term: "3π/2". */
        fun ofPi(parts: Int, of: Int): String {
            var a = abs(parts)
            var b = of
            while (b != 0) a = b.also { b = a % b }
            val above = abs(parts) / a
            return (if (parts < 0) "-" else "") + (if (above == 1) "" else above) + "π" + (if (of / a == 1) "" else "/${of / a}")
        }

        /**
         * The unit somebody has typed; null for what is none: 0, half a number, more than four
         * decimals, or a part of π the numbers of an axis cannot be written with.
         */
        fun of(formula: Formula): TickUnit? {
            val text = formula.signs.joinToString("") { (it as? Sign.Plain)?.char?.toString() ?: "?" }
            OF_PI.matchEntire(text)?.let { found ->
                val (above, below) = found.groupValues.drop(1).map { if (it.isEmpty()) 1 else it.toInt() }
                return if (above in 1..MOST_PI && below in 1..MOST_PI) pi(above, below) else null
            }
            if (!DECIMAL.matches(text)) return null
            return text.replace(',', '.').toDouble().takeIf { it in LEAST..MOST }?.let { TickUnit(it) }
        }

        /** The unit [value] stands for; a number that is as good as some twelfths of π is that. */
        fun near(value: Double): TickUnit {
            val n = value * 12 / PI
            return if (n >= 0.5 && n <= MOST_PI * 12 && abs(n - n.roundToInt()) < 1e-6 * n) pi(n.roundToInt(), 12)!! else TickUnit(value)
        }

        /** The unit `plotReadAxes` found; null for NaN: its numbers cannot be read. */
        fun read(units: Float): TickUnit? = when {
            units.isNaN() -> null
            // a number with few decimals is meant as it is
            units.toString().substringAfter('.').length <= DECIMALS -> TickUnit(units.toString().toDouble())
            else -> near(units.toString().toDouble())
        }
    }
}
