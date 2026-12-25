package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Density
import de.finnbusse.betternotes.R
import kotlin.math.abs

/** What stands in front of a formula: `f(x) =`, `f′(x) =`, `x₀ =`, `t(x) =`, `a =`. */
@Immutable
internal sealed interface Lead {
    /** [equals] is false for the bare name, as it stands on a button. */
    data class Function(val letter: Char, val equals: Boolean = true) : Lead

    /** [equals] is false for a derivative that is too long to be written. */
    data class Derivative(val letter: Char, val equals: Boolean) : Lead
    data object Place : Lead

    /** The equation of a tangent, with ≈ when its numbers are rounded. */
    data class Tangent(val exact: Boolean) : Lead

    /** The value of a letter. */
    data class Value(val letter: Char) : Lead

    /** Nothing: words say what it is. */
    data object None : Lead
}

/**
 * The type of formulas. Every sign is measured once per size and kept, so a key that is pressed costs
 * the arithmetic of a line and at most one new sign.
 *
 * Widths are taken as the font has them, in parts of a pixel and without hinting: rounded ones would
 * push the signs of a long line apart by several dp.
 *
 * @param weight of the letters; small type on a button is a little heavier than a line
 */
internal class FormulaType(private val measurer: TextMeasurer, val density: Density, weight: Int = REGULAR) {
    enum class Face { UPRIGHT, ITALIC, PI, ROOT }

    private data class Key(val text: String, val face: Face, val size: Float)

    /** A sign with the way to the next one. */
    class Glyph(val layout: TextLayoutResult, val advance: Float)

    private val glyphs = HashMap<Key, Glyph>()
    private val styles = styles(weight)

    /** The serif, for signs of a formula inside a sentence. */
    val upright: FontFamily get() = styles.getValue(Face.UPRIGHT).fontFamily!!

    fun glyph(text: String, face: Face, size: Float): Glyph = glyphs.getOrPut(Key(text, face, size)) {
        val style = styles.getValue(face).copy(fontSize = with(density) { size.toSp() })
        val layout = measurer.measure(text, style, softWrap = false, maxLines = 1, skipCache = true)
        Glyph(layout, layout.getHorizontalPosition(text.length, usePrimaryDirection = true))
    }

    companion object {
        const val REGULAR = 400

        /** Of the formulas on buttons and in the pill. */
        const val SMALL = 480

        /** Newsreader as it is drawn for a line of this size, with digits of one height. */
        private const val OPTICAL_SIZE = 28f

        @OptIn(ExperimentalTextApi::class)
        private fun styles(weight: Int): Map<Face, TextStyle> {
            val settings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", OPTICAL_SIZE))
            val of = FontWeight(weight)
            val newsreader = FontFamily(
                Font(R.font.newsreader, of, FontStyle.Normal, variationSettings = settings),
                Font(R.font.newsreader_italic, of, FontStyle.Italic, variationSettings = settings),
            )
            val flex = FontFamily(Font(R.font.google_sans_flex, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))))
            val upright = TextStyle(fontFamily = newsreader, fontWeight = of, fontFeatureSettings = "lnum", textMotion = TextMotion.Animated)
            return mapOf(
                Face.UPRIGHT to upright,
                Face.ITALIC to upright.copy(fontStyle = FontStyle.Italic),
                // Newsreader has neither of the two
                Face.PI to TextStyle(fontFamily = FontFamily.Serif, textMotion = TextMotion.Animated),
                Face.ROOT to TextStyle(fontFamily = flex, textMotion = TextMotion.Animated),
            )
        }
    }
}

@Composable
internal fun rememberFormulaType(weight: Int = FormulaType.REGULAR): FormulaType {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val fonts = LocalFontFamilyResolver.current
    return remember(measurer, density, fonts, weight) { FormulaType(measurer, density, weight) }
}

/**
 * A formula with every sign at its place, set as a maths book does it. All numbers are px, from the
 * beginning of the line and from the baseline.
 *
 * @param size size of the type
 * @param cursor leaves room for the cursor in front of brackets that nobody has closed yet
 * @param column where the "=" begins, in ems: lines below each other have the same one. 0 puts it behind the name
 * @param lift raises a sign that belongs to its number to the middle of the digits, where a number stands alone
 */
internal class SetFormula(
    private val type: FormulaType,
    val size: Float,
    lead: Lead,
    formula: Formula?,
    decimal: Char,
    private val cursor: Boolean,
    private val column: Float = 0f,
    private val lift: Boolean = false,
) {
    /** A sign, or without [layout] the bar of an absolute value in type of size [em]. */
    private class Placed(val layout: TextLayoutResult?, val x: Float, val raise: Float, val pale: Boolean, val em: Float)

    private val placed = ArrayList<Placed>()
    private val gaps = FloatArray((formula?.signs?.size ?: 0) + 1)
    private val levels = IntArray(gaps.size)

    /** Type, raise and room of the cursor in every gap. */
    private val ems = FloatArray(gaps.size)
    private val raises = FloatArray(gaps.size)
    private val rooms = FloatArray(gaps.size)

    /** From where to where a sign goes itself, and where the room behind it ends. */
    private val starts = FloatArray(gaps.size)
    private val ends = FloatArray(gaps.size)
    private val tails = FloatArray(gaps.size)

    private val signs = formula?.signs.orEmpty()
    private var x = 0f

    /** From the beginning to the end of the last sign, without the cursor. */
    val width: Float

    init {
        lead(lead)
        if (formula != null) signs(formula, decimal)
        width = x
    }

    /** Where gap [gap] is. */
    fun x(gap: Int): Float = gaps[gap]

    /** So far to the right of its gap the cursor stands, clear of the ink of an italic letter. */
    fun cursorRoom(gap: Int): Float = rooms[gap]

    /** The gap a tap means that is [x] from the beginning and [above] the baseline. */
    fun gapAt(x: Float, above: Float): Int {
        val raised = isRaised(above)
        var best = gaps.lastIndex
        var least = Float.MAX_VALUE
        for (gap in gaps.indices) {
            // where an exponent begins and ends two gaps share a place: the height tells them apart
            val away = abs(gaps[gap] - x) + if ((levels[gap] > 0) != raised) size * TAP_OTHER_LEVEL else 0f
            if (away < least) {
                least = away
                best = gap
            }
        }
        return best
    }

    /** A touch at this height above the baseline is meant for an exponent. */
    fun isRaised(above: Float): Boolean = above > size * TAP_RAISED

    /** Whether sign [sign] stands in an exponent. */
    fun isRaisedAt(sign: Int): Boolean = levels[sign] > 0

    /** The middle of [of], from the beginning of the line. */
    fun middle(of: IntRange): Float = (starts[of.first] + ends[of.last]) / 2

    /** How high the cursor of gap [gap] stands above its place in the line. */
    fun cursorRaise(gap: Int): Float = raises[gap]

    /** From where to where a line below [of] goes, for signs with a mistake. */
    fun markFrom(of: IntRange): Float = gaps[of.first] - MARK_OVER * ems[of.first]
    fun markTo(of: IntRange): Float = tails[of.last] + MARK_OVER * ems[of.first]
    fun markRaise(of: IntRange): Float = raises[of.first]

    /**
     * The ground behind the number or letter [of], seen from the baseline: under a finger that can pull
     * it, or because it is selected. It takes no room, so nothing moves when it comes: where a neighbour
     * is near it lies behind that, and then there is less of it on the other side too.
     */
    fun ground(of: IntRange): Rect {
        val em = ems[of.first]
        val raise = raises[of.first]
        val isIn = levels[of.first] > 0
        val isSigned = signs[of.first].let { it == PLUS || it == MINUS }
        val isNearLeft = !isSigned && isNear(of.first, before = true)
        val isNearRight = isNear(of.last + 1, before = false)
        val left = when {
            isIn -> .1f
            isNearLeft -> .025f
            isNearRight -> .07f
            isSigned -> .115f
            else -> .15f
        }
        val right = if (isIn) .195f else if (isNearRight) .03f else if (isNearLeft) .07f else .155f
        val above = if (isIn) .933f else .907f
        val below = if (isIn) .245f else .219f
        return Rect(starts[of.first] - left * em, -raise - above * em, ends[of.last] + right * em, -raise + below * em)
    }

    /** Corner of [ground]. */
    fun corner(of: IntRange): Float = GROUND_CORNER * ems[of.first]

    /** Whether something stands close to gap [gap] on its left or its right side. */
    private fun isNear(gap: Int, before: Boolean): Boolean {
        val sign = signs.getOrNull(if (before) gap - 1 else gap) ?: return false
        // the · that comes with a sign
        if (gap > 0 && gaps[gap] > tails[gap - 1]) return before
        return when (sign) {
            is Sign.Plain -> sign.char in 'a'..'z' || sign.char == 'π' || before && sign.char == '·'
            is Sign.Open -> sign.name != Formula.BAR
            is Sign.Close -> !sign.bar
            Sign.Up, Sign.Down -> false
        }
    }

    fun draw(scope: DrawScope, start: Float, baseline: Float, color: Color) {
        for (sign in placed) {
            val alpha = if (sign.pale) PALE else 1f
            val left = start + sign.x
            val base = baseline - sign.raise
            if (sign.layout != null) {
                scope.drawText(sign.layout, color, Offset(left, base - sign.layout.firstBaseline), alpha = alpha)
            } else {
                val thick = BAR_THICK * sign.em
                scope.drawRect(color, Offset(left - thick / 2, base - BAR_ABOVE * sign.em), Size(thick, (BAR_ABOVE + BAR_BELOW) * sign.em), alpha)
            }
        }
    }

    private fun put(text: String, face: FormulaType.Face, em: Float, raise: Float, pale: Boolean = false) {
        val glyph = type.glyph(text, face, if (face == FormulaType.Face.ROOT) em * ROOT_SIZE else em)
        placed += Placed(glyph.layout, x, raise, pale, em)
        x += glyph.advance
    }

    /**
     * A bar of an absolute value: a line as high as the brackets, with room on both sides. The one of the
     * font is higher, and so close to its neighbours that a cursor between them would look like another one.
     */
    private fun bar(em: Float, raise: Float, pale: Boolean = false) {
        placed += Placed(null, x + BAR_ROOM / 2 * em, raise, pale, em)
        x += BAR_ROOM * em
    }

    private fun close(isBar: Boolean, em: Float, raise: Float, pale: Boolean = false) {
        if (isBar) bar(em, raise, pale) else put(")", FormulaType.Face.UPRIGHT, em, raise, pale)
    }

    private fun lead(lead: Lead) {
        fun name(letter: Char, prime: Boolean = false) {
            put(letter.toString(), FormulaType.Face.ITALIC, size, 0f)
            if (prime) {
                x += size * when (letter) {
                    'f' -> .25f
                    'g' -> .08f
                    else -> .02f
                }
                put("′", FormulaType.Face.UPRIGHT, size, PRIME_RAISE * size)
                x += .01f * size
            } else {
                x += behind(letter) * size
            }
            put("(", FormulaType.Face.UPRIGHT, size, 0f)
            put("x", FormulaType.Face.ITALIC, size, 0f)
            put(")", FormulaType.Face.UPRIGHT, size, 0f)
        }
        fun relation(sign: String) {
            x = if (column > 0f) column * size else x + EQUALS_SPACE * size
            put(sign, FormulaType.Face.UPRIGHT, size, 0f)
            x += EQUALS_SPACE * size
        }
        when (lead) {
            is Lead.Function -> {
                name(lead.letter)
                if (lead.equals) relation("=")
            }
            is Lead.Derivative -> {
                name(lead.letter, prime = true)
                if (lead.equals) relation("=")
            }
            Lead.Place -> {
                put("x", FormulaType.Face.ITALIC, size, 0f)
                index("0", size, 0f)
                relation("=")
            }
            is Lead.Tangent -> {
                name('t')
                relation(if (lead.exact) "=" else "≈")
            }
            is Lead.Value -> {
                put(lead.letter.toString(), FormulaType.Face.ITALIC, size, 0f)
                relation("=")
            }
            Lead.None -> Unit
        }
    }

    private fun index(text: String, em: Float, raise: Float) {
        x += INDEX_SPACE * INDEX * em
        put(text, FormulaType.Face.UPRIGHT, INDEX * em, raise - LOWER * INDEX * em)
    }

    private fun signs(formula: Formula, decimal: Char) {
        val signs = formula.signs
        var level = 0
        var em = size
        var raise = 0f
        for (i in signs.indices) {
            // the · that comes with a sign stands in front of its gap
            if (formula.isTimesBefore(i)) times(em, raise)
            if (beginsGroup(signs, i)) x += em * GROUP
            gaps[i] = x
            levels[i] = level
            ems[i] = em
            raises[i] = raise
            rooms[i] = if (i == 0) 0f else cursorBehind(signs[i - 1]) * em
            starts[i] = x
            when (val sign = signs[i]) {
                is Sign.Plain -> when (val char = sign.char) {
                    'x', 'e', in Formula.LETTERS -> {
                        x += em * behindDigits(signs, i)
                        starts[i] = x
                        put(char.toString(), FormulaType.Face.ITALIC, em, raise)
                        ends[i] = x
                        if (signs.getOrNull(i + 1) == BRACKET && !formula.isTimesBefore(i + 1)) x += em * behind(char)
                    }
                    'π' -> put("π", FormulaType.Face.PI, em, raise)
                    ',' -> put(decimal.toString(), FormulaType.Face.UPRIGHT, em, raise)
                    '·' -> times(em, raise)
                    '+', '−' -> {
                        val before = signs.getOrNull(i - 1)
                        // the sign of a number or a term stands close to it
                        val alone = before == null || before == Sign.Up || before is Sign.Open || Formula.isOperator(before)
                        val space = em * if (alone) 0f else if (level > 0) SPACE_RAISED else SPACE
                        x += space
                        starts[i] = x
                        put(char.toString(), FormulaType.Face.UPRIGHT, em, raise + if (alone && lift) LIFT * em else 0f)
                        ends[i] = x
                        x += if (alone && char == '−') -CLOSE * em else space
                    }
                    else -> put(char.toString(), FormulaType.Face.UPRIGHT, em, raise)
                }
                is Sign.Open -> open(sign.name, em, raise)
                is Sign.Close -> close(sign.bar, em, raise)
                Sign.Up -> {
                    level++
                    em *= if (level == 1) EXPONENT else SECOND
                    raise += RAISE * em
                    x += EXPONENT_SPACE * em
                }
                Sign.Down -> {
                    missing(formula.openAt(i), em, raise)
                    raise -= RAISE * em
                    level--
                    em = if (level == 0) size else em / SECOND
                }
            }
            if (ends[i] == 0f) ends[i] = x
            tails[i] = x
        }
        val last = signs.size
        gaps[last] = x
        levels[last] = 0
        ems[last] = size
        rooms[last] = if (last == 0) 0f else cursorBehind(signs[last - 1]) * size
        missing(formula.openAt(last), em, raise)
    }

    /** Between a digit and a letter behind it; behind a fraction more, so that 1/2 x does not read as one over 2x. */
    private fun behindDigits(signs: List<Sign>, at: Int): Float {
        var from = at
        while (isDigit(signs.getOrNull(from - 1))) from--
        return if (from == at) 0f else if ((signs.getOrNull(from - 1) as? Sign.Plain)?.char == '/') .1f else .03f
    }

    /** From five digits in front of the comma on they stand in groups of three: nobody counts zeros at a glance. */
    private fun beginsGroup(signs: List<Sign>, at: Int): Boolean {
        if (at == 0 || !isDigit(signs[at]) || !isDigit(signs[at - 1])) return false
        var to = at
        while (isDigit(signs.getOrNull(to))) to++
        if ((to - at) % 3 != 0) return false
        var from = at
        while (isDigit(signs.getOrNull(from - 1))) from--
        return to - from >= GROUPED_FROM && (signs.getOrNull(from - 1) as? Sign.Plain)?.char != ','
    }

    private fun isDigit(sign: Sign?) = sign is Sign.Plain && sign.char.isDigit()

    private fun times(em: Float, raise: Float) {
        x += em * TIMES_SPACE
        put("·", FormulaType.Face.UPRIGHT, em, raise)
        x += em * TIMES_SPACE
    }

    private fun open(name: String, em: Float, raise: Float) {
        when {
            name == Formula.BAR -> {
                bar(em, raise)
                return
            }
            name == Formula.ROOT -> put(name, FormulaType.Face.ROOT, em, raise)
            name.isNotEmpty() -> {
                val letters = name.takeWhile { it in 'a'..'z' }
                val up = Formula.raisedAt(name)
                put(letters, FormulaType.Face.UPRIGHT, em, raise)
                if (up != null) {
                    x += EXPONENT_SPACE * EXPONENT * em
                    put(up.toString(), FormulaType.Face.UPRIGHT, EXPONENT * em, raise + RAISE * EXPONENT * em)
                } else if (letters != name) {
                    index(name.substring(letters.length), em, raise)
                }
                x += NAME_SPACE * em
            }
        }
        put("(", FormulaType.Face.UPRIGHT, em, raise)
    }

    /** The brackets nobody has closed yet, behind the cursor. */
    private fun missing(open: List<Sign.Open>, em: Float, raise: Float) {
        if (open.isEmpty()) return
        // a bar has its room already
        if (cursor && open.first().name != Formula.BAR) x += MISSING_SPACE * em
        for (sign in open) close(sign.name == Formula.BAR, em, raise, pale = true)
    }

    companion object {
        /** So wide is everything in front of the "=" of lines that stand below each other, in ems. */
        const val COLUMN = 1.726f

        /** The same when a derivative is among them. */
        const val COLUMN_WITH_DERIVATIVE = 1.993f

        private const val PALE = 0.38f
        private val PLUS: Sign = Sign.Plain('+')
        private val MINUS: Sign = Sign.Plain('−')
        private val BRACKET: Sign = Sign.Open("")

        /** Behind an italic letter, so that its ink stays clear of a bracket: measured in the font. */
        private fun behind(letter: Char): Float = when (letter) {
            'f' -> .19f
            'x' -> .05f
            'g' -> .11f
            'h' -> 0f
            't' -> .06f
            else -> .04f
        }

        /** The same between a letter and the cursor. */
        private fun cursorBehind(sign: Sign): Float = when (sign) {
            is Sign.Plain -> when (sign.char) {
                'x' -> .07f
                'e' -> .04f
                't' -> .08f
                else -> 0f
            }
            Sign.Down -> .025f
            else -> 0f
        }

        // Of the size of the type each belongs to, "raised" and "lowered" of its own size.
        private const val EXPONENT = 0.68f
        private const val SECOND = 0.8f
        private const val RAISE = 0.5f
        private const val INDEX = 0.66f
        private const val LOWER = 0.22f
        private const val SPACE = 0.2f
        private const val SPACE_RAISED = 0.04f
        private const val GROUP = 0.15f
        private const val GROUPED_FROM = 5
        private const val CLOSE = 0.02f
        private const val TIMES_SPACE = 0.14f
        private const val EQUALS_SPACE = 0.24f
        private const val NAME_SPACE = 0.02f
        private const val EXPONENT_SPACE = 0.08f
        private const val INDEX_SPACE = 0.07f
        private const val MISSING_SPACE = 0.24f
        private const val PRIME_RAISE = 0.04f
        private const val LIFT = 0.095f
        private const val MARK_OVER = 0.04f
        private const val BAR_ROOM = 0.45f
        private const val BAR_THICK = 0.062f
        private const val BAR_ABOVE = 0.69f
        private const val BAR_BELOW = 0.16f
        private const val GROUND_CORNER = 0.4f

        /** 22 sp beside the 24 sp of the serif: then the root is as heavy as its neighbours. */
        private const val ROOT_SIZE = 22f / 24f

        /** A tap higher than this above the baseline is meant for an exponent. */
        private const val TAP_RAISED = 0.55f
        private const val TAP_OTHER_LEVEL = 0.35f
    }
}

/** The equation of a tangent as a formula, its numbers rounded to two decimals; and whether they are exact. */
internal fun tangentEquation(slope: Double, intercept: Double): Pair<Formula, Boolean> {
    val m = Said.of(slope)
    val b = Said.of(intercept)
    val text = buildString {
        if (m.text != "0") append(if (m.text == "1") "" else if (m.text == "-1") "-" else m.text).append('x')
        if (b.text != "0" || isEmpty()) {
            if (isNotEmpty() && !b.text.startsWith('-')) append('+')
            append(b.text)
        }
    }
    return Formula.of(text) to (m.exact && b.exact)
}
