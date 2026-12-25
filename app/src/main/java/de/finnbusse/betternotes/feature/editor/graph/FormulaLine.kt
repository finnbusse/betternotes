package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import kotlin.math.abs
import kotlin.math.roundToInt

/** What stands in front of a formula: `f(x) =`, `f′(x) =`, `x₀ =`, `t(x) =`. */
@Immutable
internal sealed interface Lead {
    data class Function(val letter: Char) : Lead

    /** [equals] is false for a derivative that is too long to be written. */
    data class Derivative(val letter: Char, val equals: Boolean) : Lead
    data object Place : Lead

    /** The equation of a tangent, with ≈ when its numbers are rounded. */
    data class Tangent(val exact: Boolean) : Lead
}

/**
 * The type of all formulas of a card. Every sign is measured once per size and kept, so a key that
 * is pressed costs the arithmetic of a line and at most one new sign.
 */
internal class FormulaType(private val measurer: TextMeasurer, val density: Density) {
    enum class Face { UPRIGHT, ITALIC, PI, ROOT }

    private data class Glyph(val text: String, val face: Face, val size: Float)

    private val glyphs = HashMap<Glyph, TextLayoutResult>()

    fun glyph(text: String, face: Face, size: Float): TextLayoutResult = glyphs.getOrPut(Glyph(text, face, size)) {
        measurer.measure(text, STYLES.getValue(face).copy(fontSize = with(density) { size.toSp() }), softWrap = false, maxLines = 1, skipCache = true)
    }

    @OptIn(ExperimentalTextApi::class)
    private companion object {
        /** Newsreader as it is drawn for a line of this size, with digits of one height. */
        const val OPTICAL_SIZE = 28f
        val SETTINGS = FontVariation.Settings(FontVariation.weight(400), FontVariation.Setting("opsz", OPTICAL_SIZE))
        val NEWSREADER = FontFamily(
            Font(R.font.newsreader, FontWeight.Normal, FontStyle.Normal, variationSettings = SETTINGS),
            Font(R.font.newsreader_italic, FontWeight.Normal, FontStyle.Italic, variationSettings = SETTINGS),
        )
        val FLEX = FontFamily(Font(R.font.google_sans_flex, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))))
        val UPRIGHT_STYLE = TextStyle(fontFamily = NEWSREADER, fontWeight = FontWeight.Normal, fontFeatureSettings = "lnum")
        val STYLES = mapOf(
            Face.UPRIGHT to UPRIGHT_STYLE,
            Face.ITALIC to UPRIGHT_STYLE.copy(fontStyle = FontStyle.Italic),
            // Newsreader has neither of the two
            Face.PI to TextStyle(fontFamily = FontFamily.Serif),
            Face.ROOT to TextStyle(fontFamily = FLEX),
        )
    }
}

@Composable
internal fun rememberFormulaType(): FormulaType {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val fonts = LocalFontFamilyResolver.current
    return remember(measurer, density, fonts) { FormulaType(measurer, density) }
}

/**
 * A formula with every sign at its place, set as a maths book does it. All numbers are px, from the
 * beginning of the line and from the baseline.
 *
 * @param size size of the type
 * @param cursor leaves room for the cursor in front of brackets that nobody has closed yet
 */
internal class SetFormula(
    private val type: FormulaType,
    private val size: Float,
    lead: Lead,
    formula: Formula?,
    decimal: Char,
    private val cursor: Boolean,
) {
    private class Placed(val glyph: TextLayoutResult, val x: Float, val raise: Float, val pale: Boolean)

    private val placed = ArrayList<Placed>()
    private val gaps = FloatArray((formula?.signs?.size ?: 0) + 1)
    private val levels = IntArray(gaps.size)
    private var x = 0f

    /** From the beginning to the end of the last sign, without the cursor. */
    val width: Float

    init {
        lead(lead)
        if (formula != null) signs(formula, decimal)
        width = x
    }

    /** Where the cursor of gap [gap] stands. */
    fun x(gap: Int): Float = gaps[gap]

    /** The gap a tap means that is [x] from the beginning and [above] the baseline. */
    fun gapAt(x: Float, above: Float): Int {
        val raised = above > size * TAP_RAISED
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

    /** How high the cursor of gap [gap] stands above its place in the line. */
    fun cursorRaise(gap: Int): Float = when (levels[gap]) {
        0 -> 0f
        1 -> size * CURSOR_RAISE
        else -> size * (CURSOR_RAISE + RAISE * SECOND * EXPONENT)
    }

    fun draw(scope: DrawScope, start: Float, baseline: Float, color: Color) {
        for (sign in placed) {
            scope.drawText(
                sign.glyph,
                color,
                Offset(start + sign.x, baseline - sign.raise - sign.glyph.firstBaseline),
                alpha = if (sign.pale) PALE else 1f,
            )
        }
    }

    private fun put(text: String, face: FormulaType.Face, em: Float, raise: Float, pale: Boolean = false) {
        val glyph = type.glyph(text, face, if (face == FormulaType.Face.ROOT) em * ROOT_SIZE else em)
        placed += Placed(glyph, x, raise, pale)
        x += glyph.size.width
    }

    private fun lead(lead: Lead) {
        fun name(letter: Char, prime: Boolean = false) {
            put(letter.toString(), FormulaType.Face.ITALIC, size, 0f)
            if (letter == 'f') x += F_SPACE * size
            put(if (prime) "′(" else "(", FormulaType.Face.UPRIGHT, size, 0f)
            put("x", FormulaType.Face.ITALIC, size, 0f)
            put(")", FormulaType.Face.UPRIGHT, size, 0f)
        }
        fun relation(sign: String) {
            x += EQUALS_SPACE * size
            put(sign, FormulaType.Face.UPRIGHT, size, 0f)
            x += EQUALS_SPACE * size
        }
        when (lead) {
            is Lead.Function -> {
                name(lead.letter)
                relation("=")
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
            gaps[i] = x
            levels[i] = level
            when (val sign = signs[i]) {
                is Sign.Plain -> when (val char = sign.char) {
                    'x', 'e', in Formula.LETTERS -> put(char.toString(), FormulaType.Face.ITALIC, em, raise)
                    'π' -> put("π", FormulaType.Face.PI, em, raise)
                    ',' -> put(decimal.toString(), FormulaType.Face.UPRIGHT, em, raise)
                    '·' -> times(em, raise)
                    '+', '−' -> {
                        val before = signs.getOrNull(i - 1)
                        // the sign of a number or a term stands close to it
                        val alone = before == null || before == Sign.Up || before is Sign.Open || Formula.isOperator(before)
                        val space = em * if (alone) 0f else if (level > 0) SPACE_RAISED else SPACE
                        x += space
                        put(char.toString(), FormulaType.Face.UPRIGHT, em, raise)
                        x += space
                    }
                    else -> put(char.toString(), FormulaType.Face.UPRIGHT, em, raise)
                }
                is Sign.Open -> open(sign.name, em, raise)
                is Sign.Close -> put(if (sign.bar) "|" else ")", FormulaType.Face.UPRIGHT, em, raise)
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
        }
        gaps[signs.size] = x
        levels[signs.size] = 0
        missing(formula.openAt(signs.size), em, raise)
    }

    private fun times(em: Float, raise: Float) {
        x += em * TIMES_SPACE
        put("·", FormulaType.Face.UPRIGHT, em, raise)
        x += em * TIMES_SPACE
    }

    private fun open(name: String, em: Float, raise: Float) {
        when {
            name == Formula.BAR -> {
                put("|", FormulaType.Face.UPRIGHT, em, raise)
                return
            }
            name == Formula.ROOT -> put(name, FormulaType.Face.ROOT, em, raise)
            name.isNotEmpty() -> {
                val base = name.indexOfFirst { it.isDigit() }
                put(if (base < 0) name else name.substring(0, base), FormulaType.Face.UPRIGHT, em, raise)
                if (base >= 0) index(name.substring(base), em, raise)
                x += NAME_SPACE * em
            }
        }
        put("(", FormulaType.Face.UPRIGHT, em, raise)
    }

    /** The brackets nobody has closed yet, behind the cursor. */
    private fun missing(open: List<Sign.Open>, em: Float, raise: Float) {
        if (open.isEmpty()) return
        if (cursor) x += MISSING_SPACE * em
        for (sign in open) put(if (sign.name == Formula.BAR) "|" else ")", FormulaType.Face.UPRIGHT, em, raise, pale = true)
    }

    private companion object {
        const val PALE = 0.38f

        // Of the size of the type each belongs to, "raised" and "lowered" of its own size.
        const val EXPONENT = 0.68f
        const val SECOND = 0.8f
        const val RAISE = 0.5f
        const val INDEX = 0.66f
        const val LOWER = 0.22f
        const val SPACE = 0.2f
        const val SPACE_RAISED = 0.04f
        const val TIMES_SPACE = 0.14f
        const val EQUALS_SPACE = 0.24f
        const val F_SPACE = 0.07f
        const val NAME_SPACE = 0.06f
        const val EXPONENT_SPACE = 0.04f
        const val INDEX_SPACE = 0.02f
        const val MISSING_SPACE = 0.16f

        /** 22 sp beside the 24 sp of the serif: then the root is as heavy as its neighbours. */
        const val ROOT_SIZE = 22f / 24f

        /** 12 dp in a line of 24 sp. */
        const val CURSOR_RAISE = 0.5f

        /** A tap higher than this above the baseline is meant for an exponent. */
        const val TAP_RAISED = 0.55f
        const val TAP_OTHER_LEVEL = 0.35f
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

/**
 * A line with a formula. It begins [FormulaBleed] before its first sign, for the hook of an f that
 * reaches out to the left. What does not fit into [width] behind that is set smaller, down to [least]; what does
 * not fit then either is pushed sideways, by the finger or so that the cursor stays in sight.
 *
 * It fills the height it is given and stands in its middle. It says nothing to a screen reader:
 * who shows it says what it is ([spoken]).
 *
 * @param size and
 * @param least sizes of the type in sp
 * @param cursor shows the cursor of the formula
 * @param marked signs with a line below them: something is wrong there. As long as they are pushed out of sight there is no line
 * @param ground what the line lies on; signs that are cut off fade into it
 * @param onTap the gap of the formula that was tapped
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FormulaLine(
    type: FormulaType,
    lead: Lead,
    formula: Formula?,
    decimal: Char,
    width: Dp,
    modifier: Modifier = Modifier,
    size: Int = 24,
    least: Int = 20,
    cursor: Boolean = false,
    marked: IntRange? = null,
    ground: Color = Color.Transparent,
    onTap: ((gap: Int) -> Unit)? = null,
) {
    val room = with(type.density) { width.toPx() }
    val set = remember(type, lead, formula?.signs, formula?.isNaming, decimal, room, size, least, cursor) {
        with(type.density) {
            var set = SetFormula(type, size.sp.toPx(), lead, formula, decimal, cursor)
            var sp = size
            while (set.width + CursorRoom.toPx() > room && sp > least) set = SetFormula(type, (--sp).sp.toPx(), lead, formula, decimal, cursor)
            set to sp.sp.toPx()
        }
    }
    val (line, em) = set
    val scroll = rememberScrollState()
    val gap = if (cursor) formula?.cursor else null
    val follow = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(line, gap, room) {
        if (gap == null) return@LaunchedEffect
        val edge = with(type.density) { CursorEdge.toPx() }
        val x = line.x(gap)
        val from = scroll.value.toFloat()
        val to = if (x - edge < from) x - edge else if (x + edge > from + room) x + edge - room else return@LaunchedEffect
        scroll.animateScrollTo(to.roundToInt().coerceAtLeast(0), follow)
    }
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.onSurface
    val bar = scheme.primary
    val mark = scheme.outline
    val tapped by rememberUpdatedState(onTap)
    Box(
        modifier.width(FormulaBleed + width).drawWithContent {
            drawContent()
            val fade = EdgeFade.toPx()
            if (scroll.value > 0) drawRect(Brush.horizontalGradient(listOf(ground, ground.copy(alpha = 0f)), 0f, fade), size = Size(fade, this.size.height))
            if (scroll.value < scroll.maxValue) {
                val from = this.size.width - fade
                drawRect(Brush.horizontalGradient(listOf(ground.copy(alpha = 0f), ground), from, this.size.width), Offset(from, 0f), Size(fade, this.size.height))
            }
        }.horizontalScroll(scroll, enabled = scroll.maxValue > 0),
    ) {
        val length = FormulaBleed + with(type.density) { maxOf(room, line.width + CursorRoom.toPx()).toDp() }
        Spacer(
            Modifier
                .fillMaxHeight()
                .width(length)
                .then(
                    if (onTap == null) Modifier else Modifier.pointerInput(line) {
                        detectTapGestures { at -> tapped?.invoke(line.gapAt(at.x - FormulaBleed.toPx(), this.size.height / 2f + em * BASELINE - at.y)) }
                    },
                )
                .drawBehind {
                    val start = FormulaBleed.toPx()
                    val baseline = this.size.height / 2 + em * BASELINE
                    val from = if (marked == null) 0f else start + line.x(marked.first)
                    val to = if (marked == null) 0f else start + line.x((marked.last + 1).coerceAtMost(formula?.signs?.size ?: 0))
                    val fade = EdgeFade.toPx()
                    val seenFrom = if (scroll.value > 0) scroll.value + fade else 0f
                    val seenTo = if (scroll.value < scroll.maxValue) scroll.value + start + room - fade else Float.MAX_VALUE
                    if (marked != null && from >= seenFrom && to <= seenTo) {
                        val over = em * MARK_OVER
                        val least = em * MARK_LEAST
                        val short = ((least - (to - from + 2 * over)) / 2).coerceAtLeast(0f)
                        val thick = MarkWidth.toPx()
                        val y = baseline + em * MARK_BELOW
                        drawLine(
                            mark,
                            Offset(from - over - short + thick / 2, y),
                            Offset(to + over + short - thick / 2, y),
                            thick,
                            StrokeCap.Round,
                        )
                    }
                    line.draw(this, start, baseline, ink)
                    if (gap != null) {
                        val thick = CursorWidth.toPx()
                        val bottom = baseline + em * CURSOR_BELOW - line.cursorRaise(gap)
                        drawRoundRect(
                            bar,
                            Offset(start + line.x(gap) + thick / 2, bottom - em * CURSOR_HEIGHT),
                            Size(thick, em * CURSOR_HEIGHT),
                            CornerRadius(thick / 2),
                        )
                    }
                },
        )
    }
}

/** So much of a [FormulaLine] lies before its first sign. */
internal val FormulaBleed = 6.dp

private val CursorWidth = 2.dp

/** The cursor takes no room in the line, but at its end it has to be seen. */
private val CursorRoom = 4.dp

/** So much of a line that is pushed sideways is seen on the other side of the cursor. */
private val CursorEdge = 24.dp
private val EdgeFade = 12.dp
private val MarkWidth = 2.dp

// In ems of the line. 27 dp high in a line of 24 sp, 5 dp of it below the baseline.
private const val CURSOR_HEIGHT = 1.12f
private const val CURSOR_BELOW = 0.22f

/** The baseline lies this much below the middle of the line, so that the signs stand in it. */
private const val BASELINE = 0.235f

/** The middle of the mark, 10 dp below the baseline; it reaches a little over its signs on both sides. */
private const val MARK_BELOW = 0.42f
private const val MARK_OVER = 0.04f
private const val MARK_LEAST = 0.3f
