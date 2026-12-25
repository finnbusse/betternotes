package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import kotlin.math.min

/**
 * The keys of the keyboard. [BAR] is a held "(", [CLEAR] a held [DELETE]. The letters stand for numbers
 * whose value a slider holds; `x` and `e` are none of them.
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
    A('a'), B('b'), C('c'), D('d'), K('k'), M('m'), N('n'), P('p'), Q('q'), R('r'), S('s'), T('t');

    /** True for a key that writes a letter with a slider. */
    val isLetter: Boolean get() = char != null && char in Formula.LETTERS

    companion object {
        /** The key that writes the letter [char]. */
        fun of(char: Char): GraphKey = entries.first { it.isLetter && it.char == char }
    }
}

/**
 * One sign of a formula. A name with its bracket ("sin(") is one sign, brackets and exponents are
 * pairs of an opening and a closing one.
 */
@Immutable
internal sealed interface Sign {
    /**
     * A digit, a decimal comma, `x`, `e`, `π`, one of `+ − · /`, one of [Formula.LETTERS], or another
     * letter: of a name that is not complete yet, or of a word that means nothing.
     */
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
 *
 * Two factors that would be read wrongly side by side are shown with a · between them that nobody
 * has typed: *a* and *x*² are *a* · *x*². It is no sign of its own but belongs to the one behind it
 * ([isTimesBefore]), so it comes and goes with that, and the cursor stands behind it.
 *
 * @param run what was typed directly in front of the cursor letter by letter; null when the last
 *   thing that happened was something else
 */
@Immutable
internal class Formula private constructor(val signs: List<Sign>, cursor: Int, private val run: Run? = null) {
    /** The gap the cursor stands in, 0 to the number of [signs]. */
    val cursor: Int = cursor.coerceIn(0, signs.size)

    /** The other half of a bracket or an exponent, -1 without one and for all other signs. */
    private val partner = pairs(signs)

    /** Where each sign begins in [term]; the last one is the end without the brackets it adds. */
    private val starts = IntArray(signs.size + 1)

    /** Where the letters in front of the cursor begin that may become a name; the number of [signs] when there are none. */
    private val nameStart = run?.takeIf { it.name == null && !it.isRested }?.let { r ->
        val typed = text(this.cursor - r.letters, this.cursor)
        typed.indices.firstOrNull { from -> TYPED_NAMES.any { it.length > typed.length - from && it.startsWith(typed.substring(from)) } }
            ?.let { this.cursor - typed.length + it }
    } ?: signs.size

    /**
     * The term for the engine: `abs(…)`, `sqrt(…)`, every exponent in brackets of its own, and
     * brackets that are still open closed. Beside a letter and before a name there is always a `*`,
     * whether the line shows a · or not: `asin(` is another function than `a*sin(`.
     */
    val term: String = write()

    val isEmpty: Boolean get() = signs.isEmpty()

    /** How many signs are seen: an exponent is only the place where its signs stand. */
    val length: Int get() = signs.count { it != Sign.Up && it != Sign.Down }

    fun partner(sign: Int): Int = partner[sign]

    /** The letters in it that stand for numbers, in the order in which they appear; not those that may still become a name. */
    val letters: String = buildString {
        for (i in signs.indices) {
            val sign = signs[i]
            if ((i < nameStart || i >= this@Formula.cursor) && sign is Sign.Plain && sign.char in LETTERS && sign.char !in this) append(sign.char)
        }
    }

    /**
     * True while the letters in front of the cursor may become a name and none of them counts as a
     * letter with a value yet: a "t" typed on a real keyboard may be the beginning of "tan". The next
     * sign tells, or a rest ([rested]).
     */
    val isNaming: Boolean get() = (nameStart until cursor).any { isLetter(signs[it]) }

    /** The same with every letter being what it is alone, whatever comes next. */
    fun settled(): Formula = if (run == null) this else Formula(signs, cursor)

    /**
     * Nothing has come for a while: the letters count, but whoever types slowly can still go on with the
     * name. So the time between two signs never changes what they mean.
     */
    fun rested(): Formula = if (run == null || run.isRested) this else with(run.copy(isRested = true))

    /** Whether a · is shown in front of sign [sign] that is not typed but comes with it. */
    fun isTimesBefore(sign: Int): Boolean = when {
        sign == 0 || sign > nameStart || !isFactor(sign) -> false
        endsInLetter(sign) -> true
        // a number needs none in front of a letter: 2a, πa
        sign < nameStart && isLetter(signs[sign]) -> signs[sign - 1].let { it == X || it == E || it is Sign.Close || it == Sign.Down }
        else -> false
    }

    /** Whether a factor stands at [sign] directly behind another one. */
    private fun isFactor(sign: Int): Boolean = begins(signs[sign]) && signs[sign - 1].let { it is Sign.Plain && it !in OPERATORS || it is Sign.Close || it == Sign.Down }

    private fun begins(sign: Sign) = sign is Sign.Open || sign is Sign.Plain && sign !in OPERATORS

    /** Whether the factor in front of sign [sign] is a letter, alone or with an exponent. */
    private fun endsInLetter(sign: Int): Boolean = isLetter(signs.getOrNull(if (signs[sign - 1] == Sign.Down) partner[sign - 1] - 1 else sign - 1))

    /** Whether the engine is told of a product in front of sign [sign] that is not typed. */
    private fun isProductBefore(sign: Int): Boolean = sign > 0 && isFactor(sign) &&
        (endsInLetter(sign) || isLetter(signs[sign]) || (signs[sign] as? Sign.Open)?.name.isNullOrEmpty().not())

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
        if (to == cursor) return settled()
        val up = exponentAt(cursor)
        if (up < 0 || partner[up] != up + 1) return Formula(signs, to)
        return Formula(signs.without(up, up + 2), if (to > up) maxOf(up, to - 2) else to)
    }

    /** The same term with [new] in the place of the signs [old], the cursor behind it. */
    fun replaced(old: IntRange, new: List<Sign>): Formula =
        Formula(signs.without(old.first, old.last + 1).toMutableList().apply { addAll(old.first, new) }, old.first + new.size)

    /** False for a key that can do nothing where the cursor stands. */
    fun can(key: GraphKey): Boolean = when (key) {
        GraphKey.SQUARE, GraphKey.POWER, GraphKey.CLOSE, GraphKey.DELETE -> typed(key) !== this
        GraphKey.CLEAR -> !isEmpty
        else -> signs.size < MAX_SIGNS
    }

    fun typed(key: GraphKey): Formula = when {
        // of an exponent behind a name nothing is to be seen yet
        key == GraphKey.DELETE && run != null && run.behind.startsWith('^') -> with(run.copy(behind = ""))
        // a slip in the middle of a name does not end it
        key == GraphKey.DELETE -> deleted().let { if (run != null && run.letters > 1) it.with(Run(run.letters - 1)) else it }
        key == GraphKey.CLEAR -> if (isEmpty) this else EMPTY
        signs.size >= MAX_SIGNS -> this
        key == GraphKey.SQUARE -> squared()
        key == GraphKey.POWER -> raised()
        key == GraphKey.CLOSE -> closed()
        key.opens != null -> open(key.opens)
        key == GraphKey.PLUS || key == GraphKey.MINUS || key == GraphKey.TIMES || key == GraphKey.OVER -> operated(key.char!!)
        else -> put(Sign.Plain(key.char!!))
    }

    /**
     * A character of a real keyboard; null for one that means nothing here. Letters typed one after
     * the other are read together: as soon as they end in a name, the function stands in their place.
     * `asin` is a · sin there, as a pupil means it; the inverse is called `arcsin` or `sin^-1`, and
     * `sin^2(x)` is sin²(x).
     *
     * An exponent means what it means when it is written by hand: behind one that is not finished `^`
     * goes up once more, where the key xⁿ leaves it, and ² raises a letter or a digit too.
     */
    fun typed(char: Char): Formula? = if (char.lowercaseChar() in 'a'..'z') lettered(char.lowercaseChar()) else ofName(char) ?: when (char) {
        in '0'..'9' -> typed(DIGITS[char - '0'])
        ',', '.' -> typed(GraphKey.COMMA)
        '+' -> typed(GraphKey.PLUS)
        '-', '−', '–' -> typed(GraphKey.MINUS)
        '·', '×', '⋅' -> typed(GraphKey.TIMES)
        '*' -> if (cursor > 0 && signs[cursor - 1] == TIMES) raisedByTwo() else typed(GraphKey.TIMES)
        '/', ':', '÷' -> typed(GraphKey.OVER)
        '^' -> raisedMore()
        '²', '³' -> raisedBy(DIGITS[RAISED.indexOf(char)])
        '(', '[' -> typed(GraphKey.OPEN)
        ')', ']' -> typed(GraphKey.CLOSE)
        '|' -> typed(if (closesBar()) GraphKey.CLOSE else GraphKey.BAR)
        '√' -> typed(GraphKey.ROOT)
        'π' -> typed(GraphKey.PI)
        ' ' -> settled()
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

    /** Behind every exponent the cursor stands at the end of, as long as [leaves] says so and no bracket is open in it. */
    private inline fun leaving(leaves: Formula.(up: Int) -> Boolean): Formula {
        var formula = this
        while (true) {
            val up = formula.exponentAt(formula.cursor)
            if (up < 0 || formula.cursor != formula.partner[up] || formula.openBefore(up + 1) >= 0 || !formula.leaves(up)) return formula
            formula = formula.behind(up)
        }
    }

    /** An operator ends an exponent, unless it is the sign in front of it. */
    private fun operated(char: Char): Formula {
        val isSign = cursor == exponentAt(cursor) + 1 && (char == '+' || char == '−')
        return (if (isSign) this else leaving { true }).put(Sign.Plain(char))
    }

    /** What opens a bracket ends an exponent that has something finished in it. */
    private fun open(name: String): Formula = leaving { up -> !begins(up) }.put(Sign.Open(name))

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

    /** What x² raises: not a letter, behind which it means "times x²", as it does behind a number. */
    private fun Sign?.canBeSquared() = this is Sign.Close || this == X || this == E || this == PI

    private fun squared(): Formula {
        val up = exponentAt(cursor)
        if (before() == COMMA || signs.getOrNull(cursor) == Sign.Up) return this
        if (up >= 0 && exponentAt(up) >= 0) return this
        return if (before().canBeSquared()) put(Sign.Up, TWO, Sign.Down) else put(X, Sign.Up, TWO, Sign.Down)
    }

    private fun raised(): Formula {
        val up = exponentAt(cursor)
        if (up >= 0) return behind(up)
        if (!canBeRaised(before())) return this
        // a second exponent on the same base would be read as another term than it looks like
        if (signs.getOrNull(cursor) == Sign.Up) return Formula(signs, partner[cursor])
        return put(Sign.Up, Sign.Down, cursor = cursor + 1)
    }

    /** `^`: like [raised], but in an exponent it goes up once more, as e^-x^2 is meant. Higher than that nothing is set. */
    private fun raisedMore(): Formula {
        val up = exponentAt(cursor)
        if (up < 0) return raised()
        if (exponentAt(up) >= 0 || signs.getOrNull(cursor) != Sign.Up && !canBeRaised(before())) return this
        return if (signs[cursor] == Sign.Up) Formula(signs, partner[cursor]) else put(Sign.Up, Sign.Down, cursor = cursor + 1)
    }

    /** ² and ³ as signs of their own. */
    private fun raisedBy(digit: GraphKey): Formula {
        val up = if (signs.getOrNull(cursor) == Sign.Up) this else raisedMore()
        return if (up === this) this else up.typed(digit).let { it.behind(it.exponentAt(it.cursor)) }
    }

    /** The second `*` of `**`. The first one has left the exponent it was typed in. */
    private fun raisedByTwo(): Formula {
        val before = Formula(signs.without(cursor - 1, cursor), cursor - 1)
        val isInside = before.cursor > 0 && before.signs[before.cursor - 1] == Sign.Down
        return (if (isInside) Formula(before.signs, before.cursor - 1) else before).raisedMore()
    }

    private fun canBeRaised(base: Sign?) = base.canBeSquared() || isLetter(base) || base is Sign.Plain && base.char.isDigit()

    private fun deleted(): Formula {
        if (cursor == 0) return this
        if (signs[cursor - 1] == Sign.Up) return if (partner[cursor - 1] == cursor) behind(cursor - 1) else Formula(signs, cursor - 1)
        if (signs[cursor - 1] != Sign.Down) return Formula(signs.without(cursor - 1, cursor), cursor - 1)
        val up = partner[cursor - 1]
        // a ² is one sign, any other exponent is entered again; behind a letter one key has written the x and the ²
        if (cursor - up == 3 && signs[up + 1] == TWO) return (if (signs[up - 1] == X && isTimesBefore(up - 1)) up - 1 else up).let { Formula(signs.without(it, cursor), it) }
        return Formula(signs, cursor - 1).deleted()
    }

    /** Without the first sign behind the cursor, in an exponent or not. One that is empty then goes too. */
    fun withoutNext(): Formula {
        val next = (cursor until signs.size).firstOrNull { signs[it] != Sign.Up && signs[it] != Sign.Down } ?: return this
        val isAlone = next > 0 && signs[next - 1] == Sign.Up && signs[next + 1] == Sign.Down
        return if (isAlone) Formula(signs.without(next - 1, next + 2), min(cursor, next - 1)) else Formula(signs.without(next, next + 1), cursor)
    }

    // -------------------------------------------------------------------------- names in letters

    /**
     * What was typed letter by letter up to the cursor.
     *
     * @property letters how many signs in front of the cursor are letters typed one directly after the other
     * @property name the name that became a function with the last letter; its [Sign.Open] stands in front of the cursor
     * @property behind what was typed behind the name and may belong to it: the base of a logarithm, which stands
     *   in the bracket meanwhile, or the beginning of `^-1` and `^(2)`, of which nothing is to be seen until it is complete
     * @property isRested nothing has come for a while: the letters count
     */
    private data class Run(val letters: Int, val name: String? = null, val behind: String = "", val isRested: Boolean = false)

    private fun with(run: Run) = Formula(signs, cursor, run)

    private fun text(from: Int, to: Int) = buildString { for (i in from until to) append((signs[i] as Sign.Plain).char) }

    private fun lettered(char: Char): Formula {
        // between a name and its bracket there can only be a digit
        if (signs.size >= MAX_SIGNS || run != null && run.behind.startsWith('^')) return this
        // sinh begins with sin
        if (run?.name != null && run.behind.isEmpty() && run.name + char in TYPED_NAMES) return renamed(run.name + char)
        val before = run?.letters ?: 0
        val typed = text(cursor - before, cursor) + char
        val name = TYPED_NAMES.firstOrNull { typed.endsWith(it) } ?: return put(Sign.Plain(char)).with(Run(before + 1))
        val without = Formula(signs.without(cursor - name.length + 1, cursor), cursor - name.length + 1)
        return if (name == PI_NAME) without.put(PI) else without.open(shown(name)).with(Run(0, name))
    }

    /** The name in front of the cursor, with [behind] signs that stand behind it, becomes another one. */
    private fun renamed(name: String, behind: Int = 0): Formula {
        val at = cursor - 1 - behind
        return Formula(signs.without(at, cursor), at).put(Sign.Open(shown(name))).with(Run(0, name))
    }

    /** What [char] is as a part of the name typed just now: its bracket stands there already, and `log2(`, `sin^-1(` and `sin^2(` are names too. Null when it is none. */
    private fun ofName(char: Char): Formula? {
        val name = run?.name ?: return null
        val sign = when (char) {
            '−', '–' -> '-'
            '[' -> '('
            ']' -> ')'
            else -> char
        }
        return when {
            run.behind.startsWith('^') || sign == '^' && run.behind.isEmpty() && isWord(name) -> raisedName(name, run.behind + sign)
            sign == '(' -> if (run.behind.isEmpty()) settled() else renamed(name + run.behind, run.behind.length).settled()
            name == LOG && sign.isDigit() -> typed(DIGITS[sign - '0']).with(run.copy(behind = run.behind + sign))
            run.behind.isEmpty() && isWord(name) && (sign == '²' || sign == '³') -> renamed(name + sign)
            else -> null
        }
    }

    /**
     * The function [name] with the exponent [typed] behind it, in brackets or not: ^-1 makes the inverse,
     * and a digit stands at the name, as a book writes it. What can become neither is not taken: in the
     * bracket it would be another function than the one that is typed.
     */
    private fun raisedName(name: String, typed: String): Formula {
        val isIn = typed.startsWith("^(")
        val inside = typed.drop(if (isIn) 2 else 1)
        val number = inside.removeSuffix(")")
        val isInverse = name in WITH_INVERSE
        val isWhole = isInverse && number == "-1" || number.length == 1 && number[0] in '2'..'9'
        return when {
            isWhole && isIn == inside.endsWith(')') -> renamed(if (number == "-1") "arc$name" else name + RAISED[number[0] - '0'])
            isWhole && !inside.endsWith(')') || number.isEmpty() && inside.isEmpty() || isInverse && inside == "-" -> with(run!!.copy(behind = typed))
            else -> this
        }
    }

    /** A name that is written in letters and has nothing at it yet. */
    private fun isWord(name: String) = name != LOG && name.last().isLetter() && shown(name) == name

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
        return sign >= nameStart
    }

    /**
     * The word that is no function and has the unknown letter [sign] in it: with a bracket behind it
     * all letters before it, without one from that letter on. An x at an end of it is a factor of its own.
     */
    fun wordAround(sign: Int): IntRange {
        fun isLetterOfWord(at: Int) = (signs.getOrNull(at) as? Sign.Plain)?.char in 'a'..'z'
        var to = sign
        while (isLetterOfWord(to + 1)) to++
        if (signs.getOrNull(to + 1) != Sign.Open("")) return sign..if (to > sign && signs[to] == X) to - 1 else to
        var from = sign
        while (isLetterOfWord(from - 1) && signs[from - 1] != X) from--
        return from..to
    }

    fun text(signs: IntRange): String = text(signs.first, signs.last + 1)

    /** The last [count] things in front of the cursor: what is said after a key. A number is one, and so is anything with its exponent. */
    fun beforeCursor(count: Int = 2): Formula {
        var from = cursor
        repeat(count) {
            var at = from - 1
            if (at >= 0 && (signs[at] == Sign.Down || signs[at] == Sign.Up)) at = (if (signs[at] == Sign.Up) at else partner[at]) - 1
            if (isDigit(at)) while (isDigit(at - 1)) at--
            from = maxOf(at, 0)
        }
        return Formula(signs.subList(from, cursor).toList(), cursor - from)
    }

    private fun isDigit(at: Int) = (signs.getOrNull(at) as? Sign.Plain)?.char?.let { it.isDigit() || it == ',' } == true

    // ---------------------------------------------------------------------------------- the text

    /** Whether the typed · [sign] stands where the line would show none if nobody had typed it, though there is a product: 2 · a, x · sin(. */
    private fun isExtra(sign: Int): Boolean {
        val before = signs.getOrNull(sign - 1)
        val behind = signs.getOrNull(sign + 1)
        if (before == null || behind == null || isLetter(before)) return false
        return isLetter(behind) && (before == PI || before is Sign.Plain && before.char.isDigit()) || behind is Sign.Open && behind.name != ""
    }

    private fun write() = buildString {
        for (i in signs.indices) {
            if (isProductBefore(i)) append('*')
            starts[i] = length
            when (val sign = signs[i]) {
                is Sign.Plain -> append(
                    when (sign.char) {
                        '−' -> '-'
                        // it would be lost when the term is read again, so it is told from a * that nobody typed
                        '·' -> if (isExtra(i)) '·' else '*'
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

    /** The signs as a text that [restored] reads, complete or not. */
    fun saved(): String = buildString {
        for (sign in signs) when (sign) {
            is Sign.Plain -> append(sign.char)
            // capitals: "a" and "sin(" are not "asin("
            is Sign.Open -> append(sign.name.uppercase()).append('(')
            is Sign.Close -> append(if (sign.bar) "|)" else ")")
            Sign.Up -> append('{')
            Sign.Down -> append('}')
        }
    }

    override fun equals(other: Any?): Boolean = other is Formula && cursor == other.cursor && signs == other.signs && run == other.run
    override fun hashCode(): Int = signs.hashCode() * 31 + cursor
    override fun toString(): String = term

    companion object {
        /** Names of [Sign.Open] that are signs instead of words. */
        const val BAR = "|"
        const val ROOT = "√"

        /** The letters that stand for numbers. Not x and y, the axes; e, a number; f, g and h, functions. */
        const val LETTERS = "abcdkmnpqrst"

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

        private const val PI_NAME = "pi"
        private const val LOG = "log"

        /** The digits as exponents, each at its own place. */
        private const val RAISED = "⁰¹²³⁴⁵⁶⁷⁸⁹"

        /** Those whose inverse is called `sin^-1`. */
        private val WITH_INVERSE = setOf("sin", "cos", "tan")

        /** A name with what can stand at it: `sin`, `sin²`, `log2`. */
        private val NAME = Regex("(?:(?:${FUNCTIONS.joinToString("|")})[$RAISED]?|$LOG\\d+)\\(")

        /** The exponent at the name [name] as a digit, null without one: 2 in `sin²`. */
        fun raisedAt(name: String): Int? = RAISED.indexOf(name.lastOrNull() ?: ' ').takeIf { it >= 0 }

        /** The names that can be typed. Whoever types `asin(x)` means a · sin(x). */
        private val TYPED_NAMES = FUNCTIONS - setOf("asin", "acos", "atan") + PI_NAME

        val EMPTY = Formula(emptyList(), 0)

        fun isOperator(sign: Sign?): Boolean = sign in OPERATORS

        fun isLetter(sign: Sign?): Boolean = sign is Sign.Plain && sign.char in LETTERS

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
                val name = if (c in 'a'..'z') NAME.matchAt(term, i - 1)?.value?.dropLast(1) else null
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

        /** The formula that has written the [term], the cursor behind it: a `*` that comes with the sign behind it is none that was typed. */
        fun reopened(term: String): Formula {
            // no sign is written with a * but the ·, so the n-th one of them is the n-th one there
            var from = term.length
            var formula = of(term)
            for (i in formula.signs.indices.reversed()) {
                if (formula.signs[i] != TIMES) continue
                from = term.lastIndexOfAny(charArrayOf('*', '·'), from - 1)
                val without = Formula(formula.signs.without(i, i + 1), 0)
                if (term[from] == '*' && i < without.signs.size && without.isProductBefore(i)) formula = without
            }
            return Formula(formula.signs, formula.signs.size)
        }

        /** What [saved] has written, with the cursor in gap [cursor]. */
        fun restored(text: String, cursor: Int): Formula {
            val signs = ArrayList<Sign>()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                val bracket = text.indexOf('(', i)
                when {
                    c == '|' && text.getOrNull(i + 1) == ')' -> signs += Sign.Close(bar = true).also { i++ }
                    (c in 'A'..'Z' || c == '(' || c.toString() == BAR || c.toString() == ROOT) && bracket >= 0 -> {
                        signs += Sign.Open(text.substring(i, bracket).lowercase())
                        i = bracket
                    }
                    c == ')' -> signs += Sign.Close(bar = false)
                    c == '{' -> signs += Sign.Up
                    c == '}' -> signs += Sign.Down
                    else -> signs += Sign.Plain(c)
                }
                i++
            }
            return Formula(signs, cursor)
        }
    }
}
