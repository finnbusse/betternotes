package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The graph as text for `NativeEngine.plotPreview` and `plotCommit`; the format is described at
// `bn-core/src/plot/mod.rs`. Everything here is immutable and knows neither the canvas nor Compose:
// PlotSheet.of reads a session on the main thread, and what comes of it can go to any thread.

/** What a line of the graph draws, with the word the engine has for it. */
internal enum class CurveKind(val word: String, val style: String) {
    FUNCTION("graph", "solid"),
    DERIVATIVE("derivative", "dashed"),
    TANGENT("tangent", "dashed"),
}

/**
 * A line of the graph as it is drawn.
 *
 * @property line the line itself, only to know it again
 * @property argb its colour as it is stored
 * @property term the function it belongs to, never the derivative or the tangent itself, with the values of its letters in front
 * @property place where a tangent touches, null for the others
 * @property x0 the same as a number
 * @property exists false for a tangent where there is none: only its point is shown
 * @property isPale something typed is wrong, and this is what was there before
 */
@Immutable
internal data class PlotCurve(
    val line: GraphLine,
    val kind: CurveKind,
    val argb: Int,
    val term: String,
    val place: String? = null,
    val x0: Double = Double.NaN,
    val exists: Boolean = true,
    val isPale: Boolean = false,
)

/** The name of [function], to be written at the end of the graph of [term]. */
@Immutable
internal data class CurveName(val function: GraphLine.Function, val argb: Int, val term: String)

/** The ends of both axes on the page, arrows included, in pt. */
@Immutable
internal data class PlotArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun moved(dx: Float, dy: Float) = if (dx == 0f && dy == 0f) this else PlotArea(left + dx, top + dy, right + dx, bottom + dy)

    companion object {
        /** So far an axis goes on beyond its last tick, to its tip. */
        const val HEAD_PT = 14f

        /** So far it goes on beyond its first one. */
        const val TAIL_PT = 5f

        fun of(originX: Float, originY: Float, tickX: Float, tickY: Float, range: GraphRange) = PlotArea(
            left = originX + range.left * tickX - TAIL_PT,
            top = originY - range.top * tickY - HEAD_PT,
            right = originX + range.right * tickX + HEAD_PT,
            bottom = originY - range.bottom * tickY + TAIL_PT,
        )
    }
}

/**
 * A letter of the graph as it is drawn: what it stands for, and its slider.
 *
 * @property x and
 * @property y the 0 mark of the slider in pt from the origin; null when it has no place yet
 */
@Immutable
internal data class PlotLetter(val letter: Char, val value: Exact, val line: SliderLine, val x: Float?, val y: Float?)

/** What a graph looks like at one moment. Two that are equal look the same. */
@Immutable
internal data class PlotSheet(
    val originX: Float,
    val originY: Float,
    val tickX: Float,
    val tickY: Float,
    val unitX: TickUnit,
    val unitY: TickUnit,
    val area: PlotArea,
    /** Colour and width of the pen; null when the axes are ink already. */
    val axes: Int?,
    val penWidth: Float,
    val decimal: Char,
    /** The ink keeps its colour on every ground. */
    val exact: Boolean,
    val curves: List<PlotCurve>,
    val names: List<CurveName>,
    val letters: List<PlotLetter> = emptyList(),
    /** Colour of the sliders: the one of the axes. */
    val pen: Int = 0,
) {
    /**
     * The axes with their numbers and the names of the graphs. Both keep away from all graphs, which
     * are not drawn. The colours say which strokes belong to which name ([nameOf]).
     *
     * @param numbersOf the area for which the numbers were placed: while an axis is pulled they stay
     *   where they are, whatever the graphs do in the part that is new
     */
    fun axesText(numbersOf: PlotArea? = null): String = buildString {
        frame()
        values(curves.map { it.term } + names.map { it.term })
        for (c in curves) if (c.exists) avoid(c)
        if (numbersOf != null && numbersOf != area) line("within", numbersOf.left, numbersOf.top, numbersOf.right, numbersOf.bottom)
        if (axes != null) append("axes ").colour(axes).append(' ').append(axesWidth(penWidth)).append('\n')
        names.forEachIndexed { i, n -> name(n, (n.argb and RGB) or (OPAQUE - 1 - i shl 24)) }
    }

    /**
     * One curve alone, with [term] in place of its function and [place] in place of where it
     * touches: what it looks like on its way.
     */
    fun curveText(curve: PlotCurve, term: String = curve.term, place: String? = curve.place): String = buildString {
        frame()
        values(listOf(term))
        curve(curve, term, place)
    }

    /** All of it, to be added to the page. */
    fun inkText(): String = buildString {
        frame()
        if (axes != null) append("axes ").colour(axes).append(' ').append(axesWidth(penWidth)).append('\n')
        for (l in letters) append("let ").append(l.letter).append(' ').append(l.value.term).append('\n')
        for (c in curves) if (c.exists) curve(c, c.term, c.place)
        for (n in names) name(n, n.argb)
        for (l in letters) slider(l)
    }

    private fun StringBuilder.frame() {
        line("origin", originX, originY)
        line("ticks", tickX, tickY)
        append("units ").append(unitX.term).append(' ').append(unitY.term).append('\n')
        line("area", area.left, area.top, area.right, area.bottom)
        append("decimal ").append(decimal).append('\n')
        if (exact) append("exact\n")
    }

    /** What the letters in [terms] stand for. In this text they have lines of their own, and the ink remembers each once. */
    private fun StringBuilder.values(terms: List<String>) {
        for (value in terms.flatMap(PlotTerms::values).distinct()) append("let ").append(value.replace('=', ' ')).append('\n')
    }

    private fun StringBuilder.curve(c: PlotCurve, term: String, place: String?) {
        append(c.kind.word).append(' ').colour(c.argb).append(' ').append(penWidth).append(' ').append(c.kind.style).append(' ')
        if (place != null) append(place).append("; ")
        append(PlotTerms.bare(term)).append('\n')
    }

    private fun StringBuilder.avoid(c: PlotCurve) {
        append(if (c.kind == CurveKind.FUNCTION) "avoid" else "avoid-${c.kind.word}").append(' ').append(penWidth).append(' ')
        if (c.place != null) append(c.place).append("; ")
        append(PlotTerms.bare(c.term)).append('\n')
    }

    private fun StringBuilder.slider(l: PlotLetter) {
        if (l.x == null || l.y == null) return
        append("slider ").colour(pen).append(' ').append(penWidth).append(' ').append(l.letter).append(' ').append(l.line.from).append(' ').append(l.line.to)
        append(' ').append(l.line.tick.term).append(' ').append(originX + l.x).append(' ').append(originY + l.y).append('\n')
    }

    private fun StringBuilder.name(n: CurveName, argb: Int) {
        append("name ").colour(argb).append(' ').append(n.function.letter).append(' ').append(PlotTerms.bare(n.term)).append('\n')
    }

    private fun StringBuilder.line(word: String, vararg numbers: Float) {
        append(word)
        for (n in numbers) append(' ').append(n)
        append('\n')
    }

    private fun StringBuilder.colour(argb: Int) = append(Integer.toHexString(argb).padStart(8, '0'))

    companion object {
        /** Axes, ticks and digits are drawn with half the width of the pen, within these limits. */
        private const val THINNEST_PT = 0.6f
        private const val THICKEST_PT = 1f

        /**
         * Ink is opaque. That leaves the byte that would say so free to tell the strokes of the names
         * from each other, and from the axes, in what the engine makes of [axesText].
         */
        private const val OPAQUE = 0xFF
        private const val RGB = 0xFFFFFF

        /** Which of the [names] a stroke of colour [argb] belongs to; -1 for the axes. */
        fun nameOf(argb: Int): Int = OPAQUE - 1 - (argb ushr 24)

        fun axesWidth(penWidth: Float): Float = (penWidth / 2).coerceIn(THINNEST_PT, THICKEST_PT)

        /**
         * What [session] looks like now; null as long as nobody knows what a tick of axes that are
         * ink already stands for. Main thread. Reads all state it depends on, so `snapshotFlow`
         * around it tells when there is something new.
         *
         * @param drawn the area of the axes when they are ink already
         * @param exact the pen writes ink that keeps its colour on every ground
         */
        fun of(session: GraphSession, drawn: PlotArea? = null, exact: Boolean = false): PlotSheet? {
            val unitX = session.unitX ?: return null
            val unitY = session.unitY ?: return null
            val curves = ArrayList<PlotCurve>(session.lines.size)
            val names = ArrayList<CurveName>(3)
            val named = session.named
            for (line in session.lines) {
                val function = line.function
                val term = session.termOf(function) ?: continue
                val pale = line.state is LineState.Mistake || function.state is LineState.Mistake
                when (line) {
                    is GraphLine.Function -> {
                        curves += PlotCurve(line, CurveKind.FUNCTION, line.argb, term, isPale = pale)
                        if (named) names += CurveName(line, line.argb, term)
                    }
                    is GraphLine.Derivative -> curves += PlotCurve(line, CurveKind.DERIVATIVE, function.argb, term, isPale = pale)
                    is GraphLine.Tangent -> {
                        val place = line.term ?: continue
                        if (line.x0.isNaN()) continue
                        curves += PlotCurve(line, CurveKind.TANGENT, function.argb, term, place, line.x0, line.isDrawn, pale)
                    }
                    is GraphLine.Value, is GraphLine.Axis -> Unit
                }
            }
            return PlotSheet(
                session.originX, session.originY, session.tickX, session.tickY, unitX, unitY,
                drawn ?: PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range),
                axes = if (session.adding) null else session.pen,
                session.penWidth, session.decimal, exact, curves, names,
                session.sliders.map { PlotLetter(it.letter, it.value, it.line, it.place?.x, it.place?.y) }, session.pen,
            )
        }
    }
}

/** Terms made of other terms, for a curve on its way. */
internal object PlotTerms {
    /** A mixed term longer than this is not mixed again. */
    const val LONGEST = 160

    /** How exactly it is said how far a curve has come: a thousandth of its way. */
    const val PARTS = 1000

    /** The function [parts] thousandths of the way from [from] to [to]. */
    fun mixed(from: String, to: String, parts: Int): String = when {
        parts <= 0 -> from
        parts >= PARTS -> to
        else -> "0.${parts.toString().padStart(3, '0')}".let { "(1-$it)*(${filled(from)})+$it*(${filled(to)})" }
    }

    /** [term] without the values of its letters in front of it. */
    fun bare(term: String): String = term.substringAfterLast('|')

    /** The values in front of [term]: "a=1.5", one for each letter. */
    fun values(term: String): List<String> = term.split('|').dropLast(1)

    /** [term] with its values in the place of its letters. Only so it can stand inside of another one. */
    fun filled(term: String): String {
        val bare = bare(term)
        if (bare.length == term.length) return term
        val values = values(term).associate { it[0] to it.substring(2) }
        return buildString {
            var i = 0
            while (i < bare.length) {
                val name = Formula.FUNCTIONS.firstOrNull { bare.startsWith("$it(", i) }
                val value = values[bare[i]]
                append(name ?: value?.let { "($it)" } ?: bare[i])
                i += name?.length ?: 1
            }
        }
    }

    /**
     * [term] on axes that have changed: `stretch * term(squeeze * x) + shift`. This way a curve can
     * begin where it is seen when the units change or the x axis lies elsewhere.
     */
    fun onAxes(term: String, squeeze: Double, stretch: Double, shift: Double): String {
        val inner = if (isOne(squeeze)) filled(term) else substituted(filled(term), "(${number(squeeze)}*x)")
        val outer = if (isOne(stretch)) inner else "${number(stretch)}*($inner)"
        return if (abs(shift) < SAME) outer else "$outer${if (shift < 0) "-" else "+"}${number(abs(shift))}"
    }

    /** Every x of [term] replaced, but not the one in `exp`. */
    private fun substituted(term: String, by: String): String = buildString {
        for (i in term.indices) {
            val isName = term[i] == 'x' && term.getOrNull(i - 1) == 'e' && term.getOrNull(i + 1) == 'p'
            if (term[i] == 'x' && !isName) append(by) else append(term[i])
        }
    }

    /** [value] as a number of a term. */
    fun number(value: Double): String = BigDecimal(value).round(DIGITS).stripTrailingZeros().toPlainString()

    private fun isOne(v: Double) = abs(v - 1) < SAME

    private const val SAME = 1e-9
    private val DIGITS = MathContext(9)
}

/** What the pill and TalkBack say about axes and tangents. */
internal object PlotWords {
    private const val MINUS = '−'

    /** The number at a tick: "−5", "0,5", "2π". */
    fun atTick(ticks: Int, unit: TickUnit, decimal: Char): String = when {
        ticks == 0 -> "0"
        unit.isPi -> TickUnit.ofPi(ticks * unit.twelfths, 12).replace('-', MINUS)
        else -> written(BigDecimal(ticks).multiply(BigDecimal.valueOf(unit.value)).stripTrailingZeros().toPlainString(), decimal)
    }

    /** "−5 ≤ x ≤ 6" for the axis [end] belongs to. */
    fun range(range: GraphRange, end: AxisEnd, unit: TickUnit, decimal: Char): String {
        val from = atTick(if (end.horizontal) range.left else range.bottom, unit, decimal)
        val to = atTick(if (end.horizontal) range.right else range.top, unit, decimal)
        return "$from ≤ ${if (end.horizontal) 'x' else 'y'} ≤ $to"
    }

    /** "m = 2", "m ≈ 0,54" */
    fun slope(slope: Double, decimal: Char): String {
        val said = Said.of(slope)
        return "m ${if (said.exact) '=' else '≈'} ${written(said.text, decimal)}"
    }

    private fun written(term: String, decimal: Char) = term.replace('-', MINUS).replace('.', decimal)
}

/** The ticks an axis can end at while it is pulled. */
internal object PlotTicks {
    /** Ticks closer than this on the screen are pulled by two, five, ten … at once. */
    private const val CLOSEST_DP = 12f

    /** A tick is left only when the finger is this far on the way to the next one. */
    private const val HOLDS = 0.6f

    /** From here on it is not a coordinate system any more. The engine draws at most 500. */
    const val MOST = 200

    /** So many ticks go by at once when one of them is [tickDp] dp long. */
    fun step(tickDp: Float): Int {
        var ten = 1
        while (true) {
            for (s in STEPS) if (s * ten * tickDp >= CLOSEST_DP || s * ten >= MOST) return s * ten
            ten *= 10
        }
    }

    /**
     * Where an axis that ends at the tick [now] ends when the finger is at [at] ticks from the
     * origin, both counted outwards, going by [step]: at the nearest one it can end at.
     */
    fun next(now: Int, at: Float, step: Int, least: Int, most: Int): Int {
        if (abs(at - now) <= HOLDS * step) return now
        return ((at / step).roundToInt() * step).coerceIn(least, max(least, most))
    }

    /** The last tick an axis can have when there are [room] pt from the origin to where its tip or tail must end, [beyond] of them after the tick. */
    fun last(room: Float, beyond: Float, tick: Float): Int = min(MOST, ((room - beyond) / tick + ROUNDING).toInt())

    private const val ROUNDING = 1e-3f
    private val STEPS = intArrayOf(1, 2, 5)
}
