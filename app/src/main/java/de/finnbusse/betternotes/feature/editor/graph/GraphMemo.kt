package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable

/**
 * What a graph is at one moment: enough to bring it back. The lines are the same objects, so whoever
 * knows them by identity (curves on their way, the point a finger holds) goes on knowing them.
 *
 * @property current the line with the cursor, never one that is there only while somebody types in it
 */
@Immutable
internal class GraphMemo(
    val lines: List<Line>,
    val current: GraphLine,
    val unitX: TickUnit?,
    val unitY: TickUnit?,
    val range: GraphRange,
    val originX: Float,
    val originY: Float,
    val letters: List<Letter>,
) {
    /** What stands in [line]: [formula] is what is typed, [drawn] what was complete last. */
    @Immutable
    class Line(val line: GraphLine, val formula: Formula?, val drawn: Formula?, val argb: Int)

    @Immutable
    class Letter(val letter: Char, val value: Exact, val line: SliderLine, val place: SliderPlace?, val isChosen: Boolean)

    /** Nobody would call going from here to [other] a step: only the cursor differs, or where the page has laid a slider. */
    fun isLike(other: GraphMemo): Boolean =
        unitX == other.unitX && unitY == other.unitY && range == other.range && originX == other.originX && originY == other.originY &&
            lines.size == other.lines.size &&
            lines.indices.all { i -> lines[i].line === other.lines[i].line && looksLike(lines[i], other.lines[i]) } &&
            letters.all { one -> other.letters.firstOrNull { it.letter == one.letter }?.let { isLike(one, it) } != false }

    /** Whether it would be the same ink as [other]: the lines are compared by what they draw, a 1 in front of a factor or a + 0 aside. */
    fun means(other: GraphMemo): Boolean =
        unitX == other.unitX && unitY == other.unitY && range == other.range && originX == other.originX && originY == other.originY &&
            drawing() == other.drawing()

    private fun drawing(): List<Any?> = lines.map { line ->
        val drawn = line.drawn?.let(FormulaNumber::tidied)
        val used = letters.filter { it.letter in drawn?.letters.orEmpty() }.associate { it.letter to listOf(it.value, it.line, it.place) }
        listOf(line.line::class, (line.line as? GraphLine.Function)?.letter, drawn?.signs, line.argb, used)
    }

    private fun looksLike(a: Line, b: Line) = a.argb == b.argb && a.formula?.signs == b.formula?.signs

    private fun isLike(a: Letter, b: Letter) = a.value == b.value && a.line == b.line && placeByHand(a) == placeByHand(b)
    private fun placeByHand(letter: Letter) = letter.place?.takeIf { it.isByHand }

    /**
     * The graph as a small text, for the state the system keeps when it ends the app. Unlike the text
     * in the ink of a graph it holds what is typed in every state, complete or not, and the cursor.
     *
     *     1 200 300 1 6p -5 5 -4 4        origin, units (p: twelfths of π, -: not known), range
     *     f ff1f1f1f a·x{2}−              a function with its colour, and what is typed
     *     > a·x{2}                        what was complete last, when that is something else or nothing
     *     c 5                             the cursor stands in the line above, in this gap
     *     d                               its derivative
     *     t 1,5                           a tangent
     *     l a 1.5 -3 3 1 280 -40 yh       value, line, tick and place of a letter; chosen, by hand
     */
    fun text(): String = buildString {
        append(VERSION)
        for (word in listOf(originX, originY, unit(unitX), unit(unitY), range.left, range.right, range.bottom, range.top)) append(' ').append(word)
        append('\n')
        for (line in lines) {
            append(
                when (line.line) {
                    is GraphLine.Function -> "${line.line.letter} ${Integer.toHexString(line.argb)} "
                    is GraphLine.Tangent -> "t "
                    else -> "d "
                },
            )
            append(line.formula?.saved().orEmpty()).append('\n')
            if (line.formula != null && line.formula.signs != line.drawn?.signs.orEmpty()) append("> ").append(line.drawn?.saved().orEmpty()).append('\n')
            if (line.line === current) append("c ").append(line.formula?.cursor ?: 0).append('\n')
        }
        for (l in letters) {
            append("l ").append(l.letter).append(' ').append(l.value.term).append(' ').append(l.line.from).append(' ').append(l.line.to).append(' ').append(l.line.tick.term)
            if (l.place != null) append(' ').append(l.place.x).append(' ').append(l.place.y)
            append(' ').append(if (l.isChosen) "y" else "n").append(if (l.place?.isByHand == true) "h" else "").append('\n')
        }
    }

    private fun unit(unit: TickUnit?) = if (unit == null) "-" else if (unit.isPi) "${unit.twelfths}p" else unit.term

    companion object {
        private const val VERSION = "1"
        private const val HEX = 16

        /** So many words describe a letter whose slider has no place. */
        private const val PLACELESS = 7

        /** What [text] has written; null when it is none of these texts. */
        fun read(text: String): GraphMemo? = runCatching {
            val rows = text.lines().filter { it.isNotEmpty() }
            val head = rows.first().split(' ')
            require(head[0] == VERSION)
            fun unit(word: String) = if (word == "-") null else if (word.endsWith('p')) TickUnit.pi(word.dropLast(1).toInt(), 12) else TickUnit(word.toDouble())
            val lines = ArrayList<Line>()
            val letters = ArrayList<Letter>()
            var current: GraphLine? = null
            for (row in rows.drop(1)) {
                val words = row.split(' ')
                val function = lines.lastOrNull { it.line is GraphLine.Function }?.line?.function
                fun formula() = Formula.restored(words.last(), Int.MAX_VALUE)
                fun add(line: GraphLine, argb: Int) {
                    val formula = formula()
                    lines += Line(line, formula, formula.takeIf { !it.isEmpty }, argb)
                }
                when (words[0]) {
                    "l" -> letters += letter(words)
                    "c" -> lines.last().let {
                        current = it.line
                        lines[lines.lastIndex] = Line(it.line, it.formula?.let { typed -> Formula.restored(typed.saved(), words[1].toInt()) }, it.drawn, it.argb)
                    }
                    ">" -> lines.last().let { lines[lines.lastIndex] = Line(it.line, it.formula, formula().takeIf { f -> !f.isEmpty }, it.argb) }
                    "d" -> lines += Line(GraphLine.Derivative(function!!), null, null, 0)
                    "t" -> add(GraphLine.Tangent(function!!), 0)
                    else -> words[1].toLong(HEX).toInt().let { argb -> add(GraphLine.Function(words[0].single(), argb), argb) }
                }
            }
            GraphMemo(
                lines, current ?: lines.first().line, unit(head[3]), unit(head[4]),
                GraphRange(head[5].toInt(), head[6].toInt(), head[7].toInt(), head[8].toInt()), head[1].toFloat(), head[2].toFloat(), letters,
            )
        }.getOrNull()

        private fun letter(words: List<String>): Letter {
            val flags = words.last()
            val place = if (words.size > PLACELESS) SliderPlace(words[6].toFloat(), words[7].toFloat(), 'h' in flags) else null
            val tick = Exact(words[5].toBigDecimal().movePointRight(Exact.DECIMALS).intValueExact())
            // one value that is too large must not cost the whole graph
            val most = Exact.MOST.value.toBigDecimal()
            val value = words[2].toBigDecimal().coerceIn(-most, most)
            return Letter(words[1].single(), Exact.read(value.toPlainString())!!, SliderLine(words[3].toInt(), words[4].toInt(), tick), place, 'y' in flags)
        }
    }
}
