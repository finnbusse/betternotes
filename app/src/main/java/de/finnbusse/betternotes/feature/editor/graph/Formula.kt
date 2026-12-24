package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable

/**
 * The keys of the card. [BAR] is a held "(", [CLEAR] a held [DELETE].
 *
 * @property char the sign a key writes, as it stands in a [Sign.Plain]
 * @property opens the name of the bracket a key opens, as in [Sign.Open]
 */
internal enum class GraphKey(val char: Char? = null, val opens: String? = null) {
    X('x'), SQUARE, POWER,
    D7('7'), D8('8'), D9('9'), OVER('/'),
    ROOT(opens = Formula.ROOT), OPEN(opens = ""), CLOSE,
    D4('4'), D5('5'), D6('6'), TIMES('·'),
    SIN(opens = "sin"), COS(opens = "cos"), TAN(opens = "tan"),
    D1('1'), D2('2'), D3('3'), MINUS('−'),
    E('e'), LN(opens = "ln"), PI('π'),
    D0('0'), COMMA(','), DELETE, PLUS('+'),
    BAR(opens = Formula.BAR), CLEAR,
}

/**
 * One sign of a formula. A name with its bracket ("sin(") is one sign, brackets and exponents are
 * pairs of an opening and a closing one.
 */
@Immutable
internal sealed interface Sign {
    /** A digit, a decimal comma, `x`, `e`, `π`, one of `+ − · /`, or a letter of a name that is not complete yet. */
    data class Plain(val char: Char) : Sign

    /** A bracket, alone (""), as [Formula.BAR], as [Formula.ROOT] or behind the name of a function. */
    data class Open(val name: String) : Sign

    /** Closes whatever is open; [bar] is how it was meant, for one that has lost its partner. */
    data class Close(val bar: Boolean) : Sign

    /** The exponent of what stands in front of it begins. There is always a [Down] to it. */
    data object Up : Sign
    data object Down : Sign
}

/**
 * A term in x with a cursor. It never changes: every key makes a new one, or returns the same one
 * when it can do nothing here ([can]).
 *
 * The tree of the term (brackets, functions, exponents and what they hold) is written down as the
 * row of its signs, in which each knows its [partner]. So a place for the cursor is simply a gap: gap
 * `n` lies in front of sign `n`, the last one behind all of them. A bracket without a partner
 * reaches to the end of the exponent it stands in, or of the whole term: there it counts as closed
 * ([term]) and is shown as closed ([openAt]).
 */
@Immutable
internal class Formula private constructor(val signs: List<Sign>, cursor: Int) {
    /** The gap the cursor stands in, 0 to the number of [signs]. */
    val cursor: Int = cursor.coerceIn(0, signs.size)

    /** The other half of a bracket or an exponent, -1 without one and for all other signs. */
    private val partner = pairs(signs)

    /** Where each sign begins in [term]; the last one is the end without the brackets it adds. */
    private val starts = IntArray(signs.size + 1)

    /**
     * The term for the engine: `abs(…)`, `sqrt(…)`, every exponent in brackets of its own, and
     * brackets that are still open closed.
     */
    val term: String = write()

    val isEmpty: Boolean get() = signs.isEmpty()

    /** How many signs are seen: an exponent is only the place where its signs stand. */
    val length: Int get() = signs.count { it != Sign.Up && it != Sign.Down }

    fun partner(sign: Int): Int = partner[sign]

    /** The place of gap [gap] in [term]. */
    fun placeOf(gap: Int): Int = starts[gap]

    /** The sign the character [place] of [term] belongs to; the number of [signs] when it lies behind all of them. */
    fun signAt(place: Int): Int {
        var sign = signs.size
        while (sign > 0 && starts[sign] > place) sign--
        return sign
    }

    /** The exponent gap [gap] lies in, by its [Sign.Up]; -1 outside of one. */
    fun exponentAt(gap: Int): Int {
        for (i in gap - 1 downTo 0) if (signs[i] == Sign.Up && partner[i] >= gap) return i
        return -1
    }

    /**
     * The brackets that are still open where an exponent ends (its [Sign.Down] is [end]) or the term
     * does ([end] = number of [signs]), the innermost first.
     */
    fun openAt(end: Int): List<Sign.Open> {
        var open: ArrayList<Sign.Open>? = null
        var i = end - 1
        val from = if (end == signs.size) 0 else partner[end] + 1
        while (i >= from) {
            val sign = signs[i]
            if (sign == Sign.Down) {
                i = partner[i] - 1
                continue
            }
            if (sign is Sign.Open && partner[i] < 0) open = (open ?: ArrayList()).apply { add(sign) }
            i--
        }
        return open ?: emptyList()
    }

    /** The same term with the cursor in gap [gap]. An exponent it leaves empty goes. */
    fun at(gap: Int): Formula {
        val to = gap.coerceIn(0, signs.size)
        if (to == cursor) return this
        val up = exponentAt(cursor)
        if (up < 0 || partner[up] != up + 1) return Formula(signs, to)
        return Formula(signs.without(up, up + 2), if (to > up) maxOf(up, to - 2) else to)
    }

    /** False for a key that can do nothing where the cursor stands. */
    fun can(key: GraphKey): Boolean = when (key) {
        GraphKey.SQUARE, GraphKey.POWER, GraphKey.CLOSE, GraphKey.DELETE -> typed(key) !== this
        GraphKey.CLEAR -> !isEmpty
        else -> signs.size < MAX_SIGNS
    }

    fun typed(key: GraphKey): Formula = when {
        key == GraphKey.DELETE -> deleted()
        key == GraphKey.CLEAR -> if (isEmpty) this else EMPTY
        signs.size >= MAX_SIGNS -> this
        key == GraphKey.SQUARE -> squared()
        key == GraphKey.POWER -> raised()
        key == GraphKey.CLOSE -> closed()
        key.opens == "" -> opened()
        key.opens != null -> named().open(key.opens)
        key == GraphKey.PLUS || key == GraphKey.MINUS || key == GraphKey.TIMES || key == GraphKey.OVER -> operated(key.char!!)
        else -> named(key.char!!).put(Sign.Plain(key.char))
    }

    /**
     * A character of a real keyboard; null for one that means nothing here. Names are written
     * letter by letter and become a function with the bracket or the first sign behind them.
     */
    fun typed(char: Char): Formula? = when (char) {
        in '0'..'9' -> typed(DIGITS[char - '0'])
        ',', '.' -> typed(GraphKey.COMMA)
        '+' -> typed(GraphKey.PLUS)
        '-', '−', '–' -> typed(GraphKey.MINUS)
        '·', '×', '⋅' -> typed(GraphKey.TIMES)
        '*' -> if (cursor > 0 && signs[cursor - 1] == TIMES) Formula(signs.without(cursor - 1, cursor), cursor - 1).typed(GraphKey.POWER) else typed(GraphKey.TIMES)
        '/', ':', '÷' -> typed(GraphKey.OVER)
        '^' -> typed(GraphKey.POWER)
        '²' -> typed(GraphKey.SQUARE)
        '(', '[' -> typed(GraphKey.OPEN)
        ')', ']' -> typed(GraphKey.CLOSE)
        '|' -> typed(if (closesBar()) GraphKey.CLOSE else GraphKey.BAR)
        '√' -> typed(GraphKey.ROOT)
        'π' -> typed(GraphKey.PI)
        in 'a'..'z', in 'A'..'Z' -> if (signs.size >= MAX_SIGNS) this else lettered(char.lowercaseChar())
        else -> null
    }

    // ------------------------------------------------------------------------------ the rules

    /** The end of the exponent the cursor stands in, or of the term. */
    private fun end(up: Int) = if (up < 0) signs.size else partner[up]

    /** Behind the exponent [up], which goes when nothing stands in it. */
    private fun behind(up: Int): Formula =
        if (partner[up] == up + 1) Formula(signs.without(up, up + 2), up) else Formula(signs, partner[up] + 1)

    private fun put(vararg new: Sign, cursor: Int = this.cursor + new.size): Formula =
        Formula(ArrayList<Sign>(signs.size + new.size).apply { addAll(signs); addAll(this@Formula.cursor, new.asList()) }, cursor)

    /** True when a bracket that begins between [from] and the cursor is still open there. */
    private fun openBefore(from: Int): Int {
        var i = cursor - 1
        while (i >= from) {
            if (signs[i] == Sign.Down) i = partner[i] else if (signs[i] is Sign.Open && partner[i] < 0) return i
            i--
        }
        return -1
    }

    /** True when all that stands in the exponent [up] before the cursor is its sign, or nothing. */
    private fun begins(up: Int, at: Int = cursor) = at == up + 1 || (at == up + 2 && signs[up + 1].let { it == PLUS || it == MINUS })

    /** An operator ends an exponent, unless it is the sign in front of it or a bracket is open in it. */
    private fun operated(char: Char): Formula {
        val up = exponentAt(cursor)
        val signOfIt = cursor == up + 1 && (char == '+' || char == '−')
        val leaves = up >= 0 && cursor == partner[up] && !signOfIt && openBefore(up + 1) < 0
        return (if (leaves) behind(up) else this).put(Sign.Plain(char))
    }

    /** What opens a bracket ends an exponent that has something finished in it. */
    private fun open(name: String): Formula {
        val up = exponentAt(cursor)
        val leaves = up >= 0 && cursor == partner[up] && !begins(up) && openBefore(up + 1) < 0
        return (if (leaves) behind(up) else this).put(Sign.Open(name))
    }

    private fun closed(): Formula {
        val up = exponentAt(cursor)
        val open = openBefore(up + 1)
        if (open < 0) return if (up < 0) this else behind(up).let { outside -> outside.closed().let { if (it === outside) this else it } }
        val next = put(Sign.Close(signs[open] == Sign.Open(BAR)))
        // the bracket the exponent began with ends it
        val ends = up >= 0 && begins(up, open) && next.cursor == next.partner[up] && next.openBefore(up + 1) < 0
        return if (ends) next.behind(up) else next
    }

    /** The sign in front of the cursor in the same exponent, null when it stands at the beginning. */
    private fun before(): Sign? = if (cursor == 0) null else signs[cursor - 1].takeIf { it != Sign.Up }

    private fun Sign?.canBeRaised() = this is Sign.Close || this == X || this == E || this == PI

    private fun squared(): Formula {
        val up = exponentAt(cursor)
        if (before() == COMMA || signs.getOrNull(cursor) == Sign.Up) return this
        if (up >= 0 && exponentAt(up) >= 0) return this
        val here = named('x')
        return if (here.before().canBeRaised()) here.put(Sign.Up, TWO, Sign.Down) else here.put(X, Sign.Up, TWO, Sign.Down)
    }

    private fun raised(): Formula {
        val up = exponentAt(cursor)
        if (up >= 0) return behind(up)
        val base = before()
        if (!base.canBeRaised() && !(base is Sign.Plain && base.char.isDigit())) return this
        // a second exponent on the same base would be read as another term than it looks like
        if (signs.getOrNull(cursor) == Sign.Up) return Formula(signs, partner[cursor])
        return put(Sign.Up, Sign.Down, cursor = cursor + 1)
    }

    private fun deleted(): Formula {
        if (cursor == 0) return this
        if (signs[cursor - 1] == Sign.Up) return if (partner[cursor - 1] == cursor) behind(cursor - 1) else Formula(signs, cursor - 1)
        if (signs[cursor - 1] != Sign.Down) return Formula(signs.without(cursor - 1, cursor), cursor - 1)
        val up = partner[cursor - 1]
        // a ² is one sign, any other exponent is entered again
        if (cursor - up == 3 && signs[up + 1] == TWO) return Formula(signs.without(up, cursor), up)
        return Formula(signs, cursor - 1).deleted()
    }

    // -------------------------------------------------------------------------- names in letters

    /** Where the letters in front of the cursor begin. */
    private fun lettersBefore(): Int {
        var from = cursor
        while (from > 0 && (signs[from - 1] as? Sign.Plain)?.char in 'a'..'z') from--
        return from
    }

    private fun text(from: Int, to: Int) = buildString { for (i in from until to) append((signs[i] as Sign.Plain).char) }

    /** With a name in front of the cursor turned into the function it means, and its bracket opened. */
    private fun named(next: Char? = null): Formula {
        val letters = text(lettersBefore(), cursor)
        val name = FUNCTIONS.firstOrNull { letters.endsWith(it) } ?: return this
        // the base of a logarithm is part of its name
        if (name == "log" && next?.isDigit() == true) return this
        return Formula(signs.without(cursor - name.length, cursor), cursor - name.length).open(shown(name))
    }

    private fun opened(): Formula {
        val named = named()
        if (named !== this) return named
        var from = cursor
        while (from > 0 && (signs[from - 1] as? Sign.Plain)?.char?.isDigit() == true) from--
        val log = Formula(signs, from)
        val letters = log.text(log.lettersBefore(), from)
        if (from == cursor || !letters.endsWith("log")) return open("")
        return Formula(signs.without(from - 3, cursor), from - 3).open("log" + text(from, cursor))
    }

    private fun lettered(char: Char): Formula {
        val letters = text(lettersBefore(), cursor) + char
        if (letters.endsWith("pi")) return Formula(signs.without(cursor - 1, cursor), cursor - 1).put(PI)
        val goesOn = letters.indices.any { from -> FUNCTIONS.any { it.startsWith(letters.substring(from)) } && letters.length - from > 1 }
        return (if (goesOn) this else named()).put(Sign.Plain(char))
    }

    /** True when a `|` in front of the cursor is the innermost thing open and something stands behind it. */
    private fun closesBar(): Boolean {
        val open = openBefore(exponentAt(cursor) + 1)
        return open >= 0 && open < cursor - 1 && signs[open] == Sign.Open(BAR) && before().let { it !in OPERATORS && it !is Sign.Open }
    }

    /**
     * True when all that is wrong at sign [sign] is that something directly before the cursor is not
     * written to its end: a number behind its decimal comma, or the name of a function.
     */
    fun isWrittenAt(sign: Int): Boolean {
        if (sign >= cursor || before() == null) return false
        if (before() == COMMA) {
            var from = cursor - 1
            while (from > 0 && (signs[from - 1] as? Sign.Plain)?.char?.isDigit() == true) from--
            return sign >= from && signs.getOrNull(from - 1) != COMMA
        }
        if (sign < lettersBefore()) return false
        val name = text(sign until cursor)
        return name == "p" || FUNCTIONS.any { it.startsWith(name) }
    }

    /** The unknown name that begins at sign [sign]. An x behind it is a factor of its own, unless a bracket follows. */
    fun nameFrom(sign: Int): IntRange {
        var to = sign
        while (to + 1 < signs.size && (signs[to + 1] as? Sign.Plain)?.char in 'a'..'z') to++
        return sign..if (to > sign && signs[to] == X && signs.getOrNull(to + 1) !is Sign.Open) to - 1 else to
    }

    fun text(signs: IntRange): String = text(signs.first, signs.last + 1)

    // ---------------------------------------------------------------------------------- the text

    private fun write() = buildString {
        for (i in signs.indices) {
            starts[i] = length
            when (val sign = signs[i]) {
                is Sign.Plain -> append(
                    when (sign.char) {
                        '−' -> '-'
                        '·' -> '*'
                        else -> sign.char
                    },
                )
                is Sign.Open -> append(
                    when (sign.name) {
                        BAR -> "abs"
                        ROOT -> "sqrt"
                        else -> sign.name
                    },
                ).append('(')
                is Sign.Close -> append(')')
                Sign.Up -> append("^(")
                Sign.Down -> {
                    repeat(openAt(i).size) { append(')') }
                    append(')')
                }
            }
        }
        starts[signs.size] = length
        repeat(openAt(signs.size).size) { append(')') }
    }

    override fun equals(other: Any?): Boolean = other is Formula && cursor == other.cursor && signs == other.signs
    override fun hashCode(): Int = signs.hashCode() * 31 + cursor
    override fun toString(): String = term

    companion object {
        /** Names of [Sign.Open] that are signs instead of words. */
        const val BAR = "|"
        const val ROOT = "√"

        /** More signs than this are not taken: the line is there for what a pupil writes. */
        private const val MAX_SIGNS = 400

        private val X = Sign.Plain('x')
        private val E = Sign.Plain('e')
        private val PI = Sign.Plain('π')
        private val TWO = Sign.Plain('2')
        private val COMMA = Sign.Plain(',')
        private val PLUS = Sign.Plain('+')
        private val MINUS = Sign.Plain('−')
        private val TIMES = Sign.Plain('·')
        private val OVER = Sign.Plain('/')
        private val OPERATORS = setOf<Sign?>(PLUS, MINUS, TIMES, OVER)
        private val DIGITS = listOf(
            GraphKey.D0, GraphKey.D1, GraphKey.D2, GraphKey.D3, GraphKey.D4,
            GraphKey.D5, GraphKey.D6, GraphKey.D7, GraphKey.D8, GraphKey.D9,
        )

        /** All names with a bracket the engine knows. One stands before those it ends with. */
        val FUNCTIONS = listOf(
            "arcsin", "arccos", "arctan", "wurzel", "betrag", "sqrt", "cbrt", "asin", "acos", "atan",
            "sinh", "cosh", "tanh", "sin", "cos", "tan", "exp", "abs", "log", "ln", "lg", "ld", "lb",
        )

        val EMPTY = Formula(emptyList(), 0)

        fun isOperator(sign: Sign?): Boolean = sign in OPERATORS

        private fun shown(name: String) = when (name) {
            "sqrt", "wurzel" -> ROOT
            "abs", "betrag" -> BAR
            else -> name
        }

        private fun <T> List<T>.without(from: Int, to: Int): List<T> =
            ArrayList<T>(size - (to - from)).also { it.addAll(subList(0, from)); it.addAll(subList(to, size)) }

        private fun pairs(signs: List<Sign>): IntArray {
            val partner = IntArray(signs.size) { -1 }
            val open = ArrayList<Int>()
            for (i in signs.indices) when (signs[i]) {
                is Sign.Open, Sign.Up -> open += i
                is Sign.Close -> if (open.isNotEmpty() && signs[open.last()] is Sign.Open) {
                    val o = open.removeAt(open.lastIndex)
                    partner[o] = i
                    partner[i] = o
                }
                // what is still open in an exponent stays without a partner
                Sign.Down -> while (open.isNotEmpty()) {
                    val o = open.removeAt(open.lastIndex)
                    if (signs[o] == Sign.Up) {
                        partner[o] = i
                        partner[i] = o
                        break
                    }
                }
                is Sign.Plain -> Unit
            }
            return partner
        }

        /** The formula to a term in the signs of [term] (that is how the engine writes a derivative), the cursor behind it. */
        fun of(term: String): Formula {
            val signs = ArrayList<Sign>()
            val open = ArrayList<Sign>()
            var i = 0
            while (i < term.length) {
                val c = term[i++]
                val name = if (c in 'a'..'z') FUNCTIONS.firstOrNull { term.startsWith("$it(", i - 1) } else null
                when {
                    c == '^' && term.getOrNull(i) == '(' -> {
                        i++
                        signs += Sign.Up
                        open += Sign.Up
                    }
                    name != null -> {
                        i += name.length
                        signs += Sign.Open(shown(name)).also { open += it }
                    }
                    c == '(' -> signs += Sign.Open("").also { open += it }
                    c == ')' -> signs += when (val o = open.removeLastOrNull()) {
                        Sign.Up -> Sign.Down
                        else -> Sign.Close(o == Sign.Open(BAR))
                    }
                    c == '-' -> signs += MINUS
                    c == '*' -> signs += TIMES
                    c == '.' -> signs += COMMA
                    !c.isWhitespace() -> signs += Sign.Plain(c)
                }
            }
            return Formula(signs, signs.size)
        }
    }
}
