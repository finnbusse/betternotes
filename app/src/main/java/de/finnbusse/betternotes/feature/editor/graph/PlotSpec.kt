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
    TANGENT("tangent", "solid"),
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
 * @property width of its line, in pt
 * @property own the term of the curve itself, by which a finger finds it; null when it has no places a finger can find
 * @property gaps what has been rubbed out of its ink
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
    val width: Float = 1.4f,
    val own: String? = term.takeIf { kind == CurveKind.FUNCTION },
    val gaps: List<Gap> = emptyList(),
)

/** The name of the curve of [line], to be written at its end: f, or f′ when that is the derivative of the function [term]. */
@Immutable
internal data class CurveName(val line: GraphLine, val argb: Int, val term: String) {
    /** As the engine takes it. */
    val word: String get() = line.function.letter + if (line is GraphLine.Derivative) "'" else ""
}

/** A cross on the curve of [GraphCross.line], which has the function [term]. */
@Immutable
internal data class PlotMark(val cross: GraphCross, val argb: Int, val term: String) {
    val isOnDerivative: Boolean get() = cross.line is GraphLine.Derivative
}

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

        /** @param stretchX how much longer the axes lie on the page than they were drawn, and [stretchY] how much higher */
        fun of(originX: Float, originY: Float, tickX: Float, tickY: Float, range: GraphRange, stretchX: Float = 1f, stretchY: Float = 1f) = PlotArea(
            left = originX + range.left * tickX - TAIL_PT * stretchX,
            top = originY - range.top * tickY - HEAD_PT * stretchY,
            right = originX + range.right * tickX + HEAD_PT * stretchX,
            bottom = originY - range.bottom * tickY + TAIL_PT * stretchY,
        )
    }
}

/**
 * A letter of the graph as it is drawn: what it stands for, and its slider.
 *
 * @property x and
 * @property y the 0 mark of the slider in pt from the origin; null when it has no place yet
 * @property argb its colour as it is stored
 * @property width the width of its lines as the ink had it; null for that of the axes
 * @property parts the lines `gap` and `without` of what has been rubbed out of it
 */
@Immutable
internal data class PlotLetter(
    val letter: Char, val value: Exact, val line: SliderLine, val x: Float?, val y: Float?,
    val argb: Int = 0, val width: String? = null, val stretchX: Double = 1.0, val stretchY: Double = 1.0, val parts: List<String> = emptyList(),
) {
    /** All of it has been rubbed out: nobody sees it, and its line only says where it was. */
    val isAway: Boolean get() = "without $letter slider" in parts
}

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
    val marks: List<PlotMark> = emptyList(),
    /** Width of the axes and all that is written, and of a cross. */
    val axesWidth: Float = axesWidth(penWidth),
    val markWidth: Float = MARK_PT,
    /** How much longer and higher ink lies on the page than it was drawn, as the engine has written it. */
    val stretch: String? = null,
    /** The lines `without` of the axes and names. */
    val hidden: List<String> = emptyList(),
    val range: GraphRange = GraphRange(),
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
        for (m in marks) if (m.cross.isThere) append(if (m.isOnDerivative) "avoid-mark-derivative " else "avoid-mark ").append(m.cross.place).append("; ").append(PlotTerms.bare(m.term)).append('\n')
        if (numbersOf != null && numbersOf != area) line("within", numbersOf.left, numbersOf.top, numbersOf.right, numbersOf.bottom)
        if (axes != null) append("axes ").colour(axes).append(' ').append(axesWidth).append('\n')
        names.forEachIndexed { i, n -> name(n, coded(n.argb, i)) }
        for (line in hidden) append(line).append('\n')
    }

    /** The names of [curves] alone, where the curves are at this moment and whatever else is there. Their colours are those of [axesText]. */
    fun namesText(curves: List<GraphLine>): String? = if (names.none { it.line in curves }) null else buildString {
        frame()
        values(names.map { it.term })
        names.forEachIndexed { i, n -> if (n.line in curves) name(n, coded(n.argb, i)) }
        for (line in hidden) append(line).append('\n')
    }

    /**
     * One curve alone, with [term] in place of its function and [place] in place of where it
     * touches: what it looks like on its way.
     *
     * @param isWhole also what has been rubbed out of its ink
     */
    fun curveText(curve: PlotCurve, term: String = curve.term, place: String? = curve.place, isWhole: Boolean = false): String = buildString {
        frame()
        values(listOf(term))
        curve(curve, term, place, isWhole)
    }

    /** The crosses [marks] alone, each with the term and the place it has at the moment. The colours tell them apart as those of [names]. */
    fun marksText(marks: List<PlotMark>): String = buildString {
        frame()
        values(marks.map { it.term })
        marks.forEachIndexed { i, m -> mark(m, coded(m.argb, i)) }
    }

    /**
     * The slider of [letter] alone, with its 0 mark [x] pt beside the origin of the page: it looks the same
     * wherever it lies.
     *
     * @param isWhole also what has been rubbed out of it
     * @param hasKnob with its knob and "a = 1,5"
     */
    fun sliderText(letter: PlotLetter, x: Double, hasKnob: Boolean, isWhole: Boolean = false): String = buildString {
        frame()
        append("let ").append(letter.letter).append(' ').append(letter.value.term).append('\n')
        // without axes beside it its lines are half as wide as it says
        append(ink(letter, x, 0.0, (2 * axesWidth).toString()).words()).append('\n')
        if (!isWhole) for (part in letter.parts) append(part).append('\n')
        if (!hasKnob) append("without ").append(letter.letter).append(" ring\nwithout ").append(letter.letter).append(" name\n")
    }

    /** All of it, as it becomes ink. [kept]: see [KeptWords]. */
    fun inkText(kept: String = ""): String = buildString {
        frame()
        if (axes != null) append("axes ").colour(axes).append(' ').append(axesWidth).append('\n')
        for (l in letters) append("let ").append(l.letter).append(' ').append(l.value.term).append('\n')
        for (c in curves) if (c.exists) curve(c, c.term, c.place)
        for (m in marks) if (m.cross.isThere) mark(m, m.argb)
        for (n in names) name(n, n.argb)
        for (l in letters) {
            if (l.x == null || l.y == null) continue
            append(ink(l, originX.toDouble() + l.x, originY.toDouble() + l.y, l.width ?: penWidth.toString()).words()).append('\n')
            for (part in l.parts) append(part).append('\n')
        }
        for (line in hidden) append(line).append('\n')
        if (kept.isNotEmpty()) append("keep ").append(kept).append('\n')
    }

    private fun ink(l: PlotLetter, x: Double, y: Double, width: String) = SliderInk(l.argb, width, l.letter, l.line, x, y, l.stretchX, l.stretchY)

    /**
     * What the places of [curve] are asked for; null when a finger finds none on it.
     *
     * @param steps how many dots of the screen the x axis is long
     */
    fun placesOf(curve: PlotCurve, steps: Int): PlacesQuestion? {
        val term = curve.own ?: return null
        return PlacesQuestion(
            term, crossedBy(curve.line).map { it.term }, range.left * unitX.value, range.right * unitX.value, steps, decimalsOf(unitX), decimalsOf(unitY), unitX.isPi,
        )
    }

    /** The functions that make a crossing with the curve of [line], in the order of [PlacesQuestion.others]. */
    fun crossedBy(line: GraphLine): List<PlotCurve> =
        if (line is GraphLine.Function) curves.filter { it.kind == CurveKind.FUNCTION && it.line !== line } else emptyList()

    /**
     * What of it cannot be drawn at the values of now and comes back with others, for [inkText]: a cross
     * whose place is gone, a tangent where the curve has none, a gap where it has no values. All else the
     * ink says itself.
     *
     * @param hasValues whether a term has any between two x
     */
    fun kept(hasValues: (String, Double, Double) -> Boolean): String {
        val functions = curves.filter { it.kind == CurveKind.FUNCTION }
        fun numberOf(line: GraphLine?) = functions.indexOfFirst { it.line === line }
        val words = ArrayList<KeptWord>()
        for (m in marks) {
            if (!m.cross.isThere) words += m.cross.word(::numberOf) ?: continue
        }
        for (c in curves) {
            if (c.kind == CurveKind.TANGENT && !c.exists && c.place != null) words += KeptWord.Tangent(c.place, numberOf(c.line.function))
            if (c.kind == CurveKind.FUNCTION) for (gap in c.gaps) if (!hasValues(c.term, gap.from, gap.to)) words += KeptWord.Gap(gap.from, gap.to, numberOf(c.line))
        }
        return KeptWords.write(words.filter { it.function >= 0 })
    }

    private fun StringBuilder.frame() {
        line("origin", originX, originY)
        line("ticks", tickX, tickY)
        append("units ").append(unitX.term).append(' ').append(unitY.term).append('\n')
        line("area", area.left, area.top, area.right, area.bottom)
        if (stretch != null) append("stretch ").append(stretch).append('\n')
        append("decimal ").append(decimal).append('\n')
        if (exact) append("exact\n")
    }

    /** What the letters in [terms] stand for. In this text they have lines of their own, and the ink remembers each once. */
    private fun StringBuilder.values(terms: List<String>) {
        for (value in terms.flatMap(PlotTerms::values).distinct()) append("let ").append(value.replace('=', ' ')).append('\n')
    }

    private fun StringBuilder.curve(c: PlotCurve, term: String, place: String?, isWhole: Boolean = false) {
        append(c.kind.word).append(' ').colour(c.argb).append(' ').append(c.width).append(' ').append(c.kind.style).append(' ')
        if (place != null) append(place).append("; ")
        append(PlotTerms.bare(term)).append('\n')
        if (!isWhole) for (gap in c.gaps) append("gap ").append(gap.from).append(' ').append(gap.to).append('\n')
    }

    private fun StringBuilder.mark(m: PlotMark, argb: Int) {
        append(if (m.isOnDerivative) "mark-derivative " else "mark ").colour(argb).append(' ').append(markWidth).append(' ').append(m.cross.place).append("; ")
        append(PlotTerms.bare(m.term)).append('\n')
    }

    /** Colour [argb], and in the byte that says how opaque it is which of its kind this is ([nameOf]). */
    private fun coded(argb: Int, index: Int) = (argb and RGB) or (OPAQUE - 1 - index shl 24)

    private fun StringBuilder.avoid(c: PlotCurve) {
        append(if (c.kind == CurveKind.FUNCTION) "avoid" else "avoid-${c.kind.word}").append(' ').append(c.width).append(' ')
        if (c.place != null) append(c.place).append("; ")
        append(PlotTerms.bare(c.term)).append('\n')
    }

    private fun StringBuilder.name(n: CurveName, argb: Int) {
        append("name ").colour(argb).append(' ').append(n.word).append(' ').append(PlotTerms.bare(n.term)).append('\n')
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

        /** The line of a tangent, and that of a cross. */
        const val TANGENT_PT = 0.9f
        const val MARK_PT = 1.1f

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
            val left = session.left
            val scale = left?.scale ?: 1f
            for (line in session.lines) {
                val function = line.function
                val term = session.termOf(function) ?: continue
                val pale = line.state is LineState.Mistake || function.state is LineState.Mistake
                val gaps = left?.gapsOf(line, term, unitX, unitY, session.range).orEmpty()
                val width = left?.widthOf(line) ?: session.penWidth
                when (line) {
                    is GraphLine.Function -> curves += PlotCurve(line, CurveKind.FUNCTION, line.argb, term, isPale = pale, width = width, own = term.takeIf { !pale }, gaps = gaps)
                    is GraphLine.Derivative -> {
                        val own = line.formula?.let { formula -> term.dropLast(PlotTerms.bare(term).length) + formula.term }
                        curves += PlotCurve(line, CurveKind.DERIVATIVE, function.argb, term, isPale = pale, width = width, own = own.takeIf { !pale }, gaps = gaps)
                    }
                    is GraphLine.Tangent -> {
                        val place = line.term ?: continue
                        if (line.x0.isNaN()) continue
                        curves += PlotCurve(
                            line, CurveKind.TANGENT, function.argb, term, place, line.x0, line.isDrawn, pale,
                            left?.widthOf(line) ?: (TANGENT_PT * scale), own = null, gaps,
                        )
                    }
                    is GraphLine.Value, is GraphLine.Axis -> Unit
                }
                if (named && line !is GraphLine.Tangent) names += CurveName(line, function.argb, term)
            }
            return PlotSheet(
                session.originX, session.originY, session.tickX, session.tickY, unitX, unitY,
                drawn ?: PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range, left?.stretchX ?: 1f, left?.stretchY ?: 1f),
                axes = if (session.adding) null else session.pen,
                session.penWidth, session.decimal, exact, curves, names,
                session.sliders.map { letter(it, session) },
                session.crosses.mapNotNull { cross -> curves.firstOrNull { it.line === cross.line }?.let { PlotMark(cross, it.argb, it.term) } },
                left?.axesWidth ?: axesWidth(session.penWidth), MARK_PT * scale, left?.stretch, left?.hidden(unitX, unitY, session.range).orEmpty(), session.range,
            )
        }

        private fun letter(slider: Slider, session: GraphSession): PlotLetter {
            val ink = session.left?.slider(slider.letter)
            // the numbers of its line have moved on: what is missing is where it was on the page
            val by = ink?.line?.takeIf { it.ticks == slider.line.ticks }?.let { it.from - slider.line.from } ?: 0
            return PlotLetter(
                slider.letter, slider.value, slider.line, slider.place?.x, slider.place?.y, ink?.argb ?: session.pen, ink?.width,
                ink?.stretchX ?: 1.0, ink?.stretchY ?: 1.0, ink?.parts?.takeUnless { slider.isWholeAgain }.orEmpty().map { SliderInk.partMoved(it, by) },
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
