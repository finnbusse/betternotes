package de.finnbusse.betternotes.feature.editor.graph

import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid

/** The keys of the keyboard by what they show; `|` is a held "(". */
internal val KEYS = mapOf(
    "x" to GraphKey.X, "x²" to GraphKey.SQUARE, "xⁿ" to GraphKey.POWER, "√" to GraphKey.ROOT,
    "(" to GraphKey.OPEN, ")" to GraphKey.CLOSE, "|" to GraphKey.BAR,
    "sin" to GraphKey.SIN, "cos" to GraphKey.COS, "tan" to GraphKey.TAN, "ln" to GraphKey.LN,
    "e" to GraphKey.E, "π" to GraphKey.PI, "," to GraphKey.COMMA, "⌫" to GraphKey.DELETE,
    "+" to GraphKey.PLUS, "−" to GraphKey.MINUS, "·" to GraphKey.TIMES, "/" to GraphKey.OVER,
    "0" to GraphKey.D0, "1" to GraphKey.D1, "2" to GraphKey.D2, "3" to GraphKey.D3, "4" to GraphKey.D4,
    "5" to GraphKey.D5, "6" to GraphKey.D6, "7" to GraphKey.D7, "8" to GraphKey.D8, "9" to GraphKey.D9,
) + Formula.LETTERS.associate { it.toString() to GraphKey.of(it) }

internal fun keys(text: String): List<GraphKey> = text.split(' ').filter { it.isNotEmpty() }.map { KEYS.getValue(it) }

/** Rows of keys and the formula they write, with exponents in `{ }` and the brackets that are added. */
internal val KEY_TABLE = listOf(
    "2 x²" to "2x{2}",
    "x x²" to "x{2}",
    "( x + 1 ) x²" to "(x+1){2}",
    "2 xⁿ x" to "2{x}",
    "e xⁿ − x" to "e{−x}",
    "e xⁿ − 0 , 5 x" to "e{−0,5x}",
    "e xⁿ − x ( x + 1 )" to "e{−x}(x+1)",
    "x² − 3" to "x{2}−3",
    "x xⁿ 3 ( x − 1 )" to "x{3}(x−1)",
    "2 xⁿ ( x + 1 )" to "2{(x+1)}",
    "e xⁿ − x x²" to "e{−x{2}}",
    "sin 2 ( x − 1" to "sin(2(x−1))",
    "3 ( 2 ( x + 1 ) − 4" to "3(2(x+1)−4)",
    "2 xⁿ ( x + 1 ) − 3" to "2{(x+1)}−3",
    "| x ) − 1" to "|x|−1",
)

/** The formula as it is seen, with exponents in `{ }` and the brackets and the · nobody has typed. */
internal fun seen(formula: Formula) = buildString {
    fun close(open: List<Sign.Open>) = open.forEach { append(if (it.name == Formula.BAR) "|" else ")") }
    formula.signs.forEachIndexed { i, sign ->
        if (formula.isTimesBefore(i)) append('·')
        when (sign) {
            is Sign.Plain -> append(sign.char)
            is Sign.Open -> append(if (sign.name == Formula.BAR) "|" else "${sign.name}(")
            is Sign.Close -> append(if (sign.bar) "|" else ")")
            Sign.Up -> append('{')
            Sign.Down -> {
                close(formula.openAt(i))
                append('}')
            }
        }
    }
    close(formula.openAt(formula.signs.size))
}

/** Nothing is printed on this paper. */
internal val PLAIN = PrintedGrid.of(PaperTemplate.BLANK, 0f, 595f, 842f)

internal const val BLACK = 0xFF1F1F1F.toInt()
internal const val BLUE = 0xFF1B4FD8.toInt()
internal const val RED = 0xFFD9483B.toInt()
internal const val GREEN = 0xFF1E8E5A.toInt()
internal const val VIOLET = 0xFF8A4FD3.toInt()

/** A session as the editor makes it with a black pen. */
internal fun testSession(
    paper: Int = PaperColors.WHITE,
    decimal: Char = ',',
    drawn: Int? = null,
    unitX: TickUnit? = TickUnit.ONE,
    unitY: TickUnit? = TickUnit.ONE,
    range: GraphRange = GraphRange(),
) = GraphSession(
    NativePlotEngine, BLACK, 1.4f, ToolState().penPalette, paper, decimal,
    drawn = drawn, originX = 200f, originY = 300f, range = range, unitX = unitX, unitY = unitY,
)

internal fun GraphSession.press(text: String): GraphSession = apply { keys(text).forEach { type(it) } }

/** The first function. */
internal val GraphSession.f: GraphLine.Function get() = lines.first() as GraphLine.Function

/** The values of the letters that have a slider: "a=1.5 b=-2". */
internal val GraphSession.values: String get() = sliders.joinToString(" ") { "${it.letter}=${it.value.term}" }
