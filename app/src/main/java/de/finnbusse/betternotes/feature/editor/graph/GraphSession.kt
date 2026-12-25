package de.finnbusse.betternotes.feature.editor.graph

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** An end of an axis. */
internal enum class AxisEnd(val horizontal: Boolean) { LEFT(true), RIGHT(true), BOTTOM(false), TOP(false) }

/** What one tick of an axis stands for. */
@Immutable
internal data class TickUnit(val value: Double) {
    val isPi: Boolean get() = value == PI

    /** As the line `units` of a plot takes it. */
    val term: String get() = if (isPi) "pi" else BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    companion object {
        val ONE = TickUnit(1.0)
        val PI_UNIT = TickUnit(PI)

        /** The unit `plotReadAxes` found; null for NaN: its numbers cannot be read. */
        fun read(units: Float): TickUnit? = when {
            units.isNaN() -> null
            abs(units - PI) < 1e-5 -> PI_UNIT
            else -> TickUnit(units.toString().toDouble())
        }
    }
}

/** How far the axes reach, in whole ticks from the origin: [left] and [bottom] are 0 or less, [right] and [top] more than 0. */
@Immutable
internal data class GraphRange(val left: Int = -5, val right: Int = 5, val bottom: Int = -4, val top: Int = 4) {
    fun with(end: AxisEnd, ticks: Int) = when (end) {
        AxisEnd.LEFT -> copy(left = min(ticks, 0))
        AxisEnd.RIGHT -> copy(right = max(ticks, 1))
        AxisEnd.BOTTOM -> copy(bottom = min(ticks, 0))
        AxisEnd.TOP -> copy(top = max(ticks, 1))
    }

    operator fun get(end: AxisEnd) = when (end) {
        AxisEnd.LEFT -> left
        AxisEnd.RIGHT -> right
        AxisEnd.BOTTOM -> bottom
        AxisEnd.TOP -> top
    }
}

/** What is to be said about a line. */
@Immutable
internal sealed interface LineState {
    /** Nothing typed: no curve, and the line is left out when the graph is inserted. */
    data object Empty : LineState

    data object Valid : LineState

    /** Something has to follow where the cursor is. The last curve that was complete stays as it is. */
    data object Unfinished : LineState

    /**
     * Something is wrong. The last curve that was complete is shown pale.
     *
     * @property sentence one sentence about it, with [words] put in
     * @property signs the signs of the formula it is about
     */
    data class Mistake(@StringRes val sentence: Int, val words: List<String>, val signs: IntRange) : LineState {
        /** Where the cursor helps: in the gap in which something is missing, otherwise behind what is wrong. */
        val gap: Int get() = if (sentence in GAPS) signs.first else signs.last + 1

        private companion object {
            val GAPS = setOf(R.string.graph_mistake_empty, R.string.graph_mistake_exponent, R.string.graph_mistake_between)
        }
    }

    /** Complete, but the curve lies above or below the axes. */
    data object OutOfRange : LineState

    /** Complete, but the function has no value between the ends of the x axis. */
    data object NoValues : LineState

    /** There is no tangent at this place. */
    data object NoTangent : LineState
}

/** A line of the card, and what it draws. */
@Stable
internal sealed class GraphLine {
    var state: LineState by mutableStateOf(LineState.Empty)
        internal set

    /** The function it belongs to: itself, or the one it is the derivative or a tangent of. */
    abstract val function: Function

    /** False for a line of which nothing is drawn. */
    abstract val isDrawn: Boolean

    /** `f(x) = …` */
    @Stable
    class Function internal constructor(val letter: Char, argb: Int) : GraphLine() {
        override val function get() = this

        /** What stands in the line, with the cursor. */
        var formula by mutableStateOf(Formula.EMPTY)
            internal set

        /** The term to be drawn, for the engine: the last one that was complete. Null while the line is empty. */
        var term: String? by mutableStateOf(null)
            internal set

        /** Colour as it is stored; what the paper shows is [GraphSession.shown]. */
        var argb by mutableStateOf(argb)
            internal set

        override val isDrawn get() = term != null
    }

    /** `f′(x) = …`, dashed in the colour of its function. */
    @Stable
    class Derivative internal constructor(override val function: Function) : GraphLine() {
        /** The derivative as it is shown; null when it is too long, then the line is only called f′(x). */
        var formula: Formula? by mutableStateOf(null)
            internal set

        /** Drawn with the line `derivative … ` and the term of the function. */
        override val isDrawn get() = function.term != null
    }

    /** `x₀ = …`: a tangent, dashed in the colour of its function. */
    @Stable
    class Tangent internal constructor(override val function: Function) : GraphLine() {
        /** The place as it is typed or as the finger moves it, with the cursor. */
        var formula by mutableStateOf(Formula.EMPTY)
            internal set

        /** The place to be drawn, for the engine: the last one that was complete. */
        var term: String? by mutableStateOf(null)
            internal set

        /** The same as a number; NaN while there is none. */
        var x0 by mutableStateOf(Double.NaN)
            internal set

        /** `t(x) = slope · x + intercept`, NaN where there is no tangent. */
        var slope by mutableStateOf(Double.NaN)
            internal set
        var intercept by mutableStateOf(Double.NaN)
            internal set

        /** The height of the point it touches. */
        val y0: Double get() = slope * x0 + intercept

        override val isDrawn get() = function.term != null && term != null && !slope.isNaN()
    }
}

/** What a finger holds on the page. */
@Immutable
internal sealed interface Held {
    data class End(val end: AxisEnd) : Held
    data class Point(val tangent: GraphLine.Tangent) : Held

    /** The whole graph. */
    data object Graph : Held
}

/**
 * A graph while it is being built: axes and functions before they are ink. The card
 * (`GraphCard`) shows and edits it, the page draws it and answers touches on it; neither knows the
 * other. Everything is Compose state and lives on the main thread.
 *
 * **How it is used.** The editor makes one when "Koordinatensystem" is chosen, with the pen and
 * the paper of that moment, and gives the same one to the page and to the card. It is thrown away
 * by forgetting it; kept, it can be shown again exactly as it was ("Rückgängig" after "Abbrechen",
 * offered when [typedSigns] is more than [WORTH_KEEPING]). Nothing in it reaches the page file:
 * inserting is one `plotCommit` with the text the page side builds.
 *
 * **The page** reads [originX] … [range], [lines] and [held], and builds from it the text for
 * `plotPreview` and `plotCommit`, one line per [GraphLine.isDrawn]:
 *
 *     Function     graph      argb width solid   term
 *     Derivative   derivative argb width dashed  function.term
 *     Tangent      tangent    argb width dashed  term; function.term
 *
 * The terms change only when there is something new to draw, so a `snapshotFlow` over them (and
 * over units, range and origin) is enough to know when. A line whose state is [LineState.Mistake]
 * is drawn pale. While a finger holds something it says so in [held] and calls [setRange],
 * [moveOrigin] or [setTangent]; letting go is `held = null`.
 *
 * **The card** calls [type], [select], [addFunction] and so on. Every call judges the lines again
 * before it returns: [GraphLine.state] and [canInsert] always fit what is written.
 *
 * @param engine what is asked about terms
 * @param pen colour of the pen as it is stored; the first function and the axes have it
 * @param penWidth its width in pt
 * @param palette the colours of the pen in the toolbar, from which further functions take theirs
 * @param paper the paper below (`InkContrast.paperOf`)
 * @param decimal the decimal sign to be shown, `,` or `.`
 * @param adaptInk neutral ink is shown readable on the paper (settings and pen together)
 * @param drawn null for new axes. Otherwise functions are added to axes that are ink already, and
 *   this is the number of functions drawn in them: range, place and units are fixed then
 * @param unitX what one tick stands for; null when the numbers of drawn axes cannot be read. Then
 *   it has to be set before anything can be inserted.
 */
@Stable
internal class GraphSession(
    private val engine: PlotEngine,
    val pen: Int,
    val penWidth: Float,
    val palette: List<Int>,
    val paper: Int,
    val decimal: Char,
    val adaptInk: Boolean = true,
    private val drawn: Int? = null,
    originX: Float = 0f,
    originY: Float = 0f,
    val tickX: Float = CENTIMETRE,
    val tickY: Float = CENTIMETRE,
    range: GraphRange = GraphRange(),
    unitX: TickUnit? = TickUnit.ONE,
    unitY: TickUnit? = TickUnit.ONE,
) {
    /** True when functions are added to axes that are ink already: no handles, nothing moves. */
    val adding: Boolean get() = drawn != null

    val onDark: Boolean get() = PaperColors.isDark(paper)

    /** The origin in points of the page. [tickX] and [tickY] are the distance of two ticks. */
    var originX by mutableFloatStateOf(originX)
        private set
    var originY by mutableFloatStateOf(originY)
        private set

    var range by mutableStateOf(range)
        private set

    /** What a tick stands for; null when the numbers of drawn axes cannot be read. */
    var unitX: TickUnit? by mutableStateOf(unitX)
        private set
    var unitY: TickUnit? by mutableStateOf(unitY)
        private set

    /** True for an axis whose unit has to be told by hand, before and after it was. */
    val asksForX: Boolean = adding && unitX == null
    val asksForY: Boolean = adding && unitY == null

    /** What a finger holds at the moment; said by the page. */
    var held: Held? by mutableStateOf(null)

    private val mutableLines = mutableStateListOf<GraphLine>()

    /** From top to bottom; there is always a function, and what belongs to one stands below it. */
    val lines: List<GraphLine> get() = mutableLines

    /** The line that is typed in. */
    var current: GraphLine by mutableStateOf(GraphLine.Function(LETTERS[min(drawn ?: 0, LETTERS.lastIndex)], pen))
        private set

    private val pair = DoubleArray(2)
    private val four = DoubleArray(4)

    init {
        mutableLines += current
    }

    /** The colour stored ink [argb] is seen in on this paper. */
    fun shown(argb: Int): Int = InkContrast.preview(argb, paper, adaptInk)

    /** True when f, g and h are to be written at the curves: with more than one function, as long as there are letters. */
    val named: Boolean get() = functionCount() + (drawn ?: 0) in 2..LETTERS.length

    /** "Einfügen" is possible. */
    val canInsert: Boolean by derivedStateOf {
        this.unitX != null && this.unitY != null && lines.none { it.state is LineState.Unfinished || it.state is LineState.Mistake } &&
            (!adding || lines.any { it.isDrawn })
    }

    /** True when there is no function at all: only the axes would be inserted. */
    val axesOnly: Boolean get() = lines.all { it is GraphLine.Function && it.formula.isEmpty }

    /** How many signs stand in the lines that are typed. */
    val typedSigns: Int
        get() = lines.sumOf {
            when (it) {
                is GraphLine.Function -> it.formula.length
                is GraphLine.Derivative -> 0
                is GraphLine.Tangent -> it.formula.length
            }
        }

    // ------------------------------------------------------------------------------- typing

    /** Whether [key] can do something in the current line. */
    fun can(key: GraphKey): Boolean = when (val line = current) {
        is GraphLine.Function -> if (removes(key, line.formula)) functionCount() > 1 else line.formula.can(key)
        is GraphLine.Derivative -> key == GraphKey.DELETE || key == GraphKey.CLEAR || line.function.formula.can(key)
        is GraphLine.Tangent -> if (removes(key, line.formula)) true else key !in NOT_IN_A_PLACE && line.formula.can(key)
    }

    /**
     * A key of the card. Where a line is not typed in (a derivative) it goes on in its function;
     * deleting removes the line. False when the key did nothing.
     */
    fun type(key: GraphKey): Boolean {
        if (!can(key)) return false
        when (val line = current) {
            is GraphLine.Function -> if (removes(key, line.formula)) removeLine(line) else edit(line, line.formula.typed(key))
            is GraphLine.Derivative -> if (key == GraphKey.DELETE || key == GraphKey.CLEAR) {
                removeLine(line)
            } else {
                current = line.function
                edit(line.function, line.function.formula.typed(key))
            }
            is GraphLine.Tangent -> if (removes(key, line.formula)) removeLine(line) else edit(line, line.formula.typed(key))
        }
        return true
    }

    /** A character of a real keyboard. False when it means nothing here. */
    fun type(char: Char): Boolean {
        val line = current
        if (line is GraphLine.Tangent) {
            val next = line.formula.typed(char)
            if (next == null || next === line.formula || !isPlace(next)) return false
            edit(line, next)
            return true
        }
        val function = line.function
        val next = function.formula.typed(char)
        if (next == null || next === function.formula) return false
        current = function
        edit(function, next)
        return true
    }

    private fun removes(key: GraphKey, formula: Formula) = key == GraphKey.DELETE && formula.isEmpty

    /** A place on the x axis is a number: nothing in it may depend on x. */
    private fun isPlace(formula: Formula) = formula.signs.none { it == X || it == Sign.Up }

    private fun edit(line: GraphLine, formula: Formula) {
        when (line) {
            is GraphLine.Function -> line.formula = formula
            is GraphLine.Tangent -> line.formula = formula
            is GraphLine.Derivative -> return
        }
        judge(line.function)
    }

    /** Makes [line] the one that is typed in. An exponent that was opened and never filled goes, whatever else is missing in the line before is said now. */
    fun select(line: GraphLine) {
        val left = current
        if (line === left || line !in mutableLines) return
        current = line
        when (left) {
            is GraphLine.Function -> left.formula = left.formula.at(left.formula.signs.size)
            is GraphLine.Tangent -> left.formula = left.formula.at(left.formula.signs.size)
            is GraphLine.Derivative -> Unit
        }
        judge(left.function)
        if (line.function !== left.function) judge(line.function)
    }

    /** Puts the cursor into gap [gap] of [line] (see [Formula]) and makes it the current one. */
    fun setCursor(line: GraphLine, gap: Int) {
        select(line)
        when (line) {
            is GraphLine.Function -> edit(line, line.formula.at(gap))
            is GraphLine.Tangent -> edit(line, line.formula.at(gap))
            is GraphLine.Derivative -> Unit
        }
    }

    // -------------------------------------------------------------------------------- lines

    private fun functionCount() = lines.count { it is GraphLine.Function }

    /** The letter the next function gets; null when f, g and h are taken. */
    val nextLetter: Char?
        get() = LETTERS.drop(min(drawn ?: 0, LETTERS.length)).firstOrNull { letter -> lines.none { it is GraphLine.Function && it.letter == letter } }

    fun addFunction() {
        val function = GraphLine.Function(nextLetter ?: return, nextColor())
        select(function.also { mutableLines += it })
    }

    fun hasDerivative(function: GraphLine.Function): Boolean = lines.any { it is GraphLine.Derivative && it.function === function }

    fun addDerivative(function: GraphLine.Function) {
        if (function.term == null || hasDerivative(function)) return
        val derivative = GraphLine.Derivative(function)
        val at = mutableLines.indexOf(function) + 1
        mutableLines.add(at, derivative)
        judge(function)
        select(derivative)
    }

    /**
     * Adds a tangent at the whole number nearest to the middle of the right half of the x axis at
     * which there is one, and at which none was laid yet.
     */
    fun addTangent(function: GraphLine.Function) {
        val term = function.term ?: return
        val tangent = GraphLine.Tangent(function)
        mutableLines.add(mutableLines.indexOfLast { it.function === function } + 1, tangent)
        val unit = unitX?.value ?: 1.0
        val from = ceil(range.left * unit).toInt()
        val to = (range.right * unit).toInt()
        val middle = range.right * unit / 2
        val start = ceil(middle - 0.5).toInt()
        var best = start
        for (step in 0..(to - from)) {
            val found = (if (start > middle) intArrayOf(start - step, start + step) else intArrayOf(start + step, start - step)).firstOrNull { x ->
                x in from..to && engine.tangent(term, x.toDouble(), pair) &&
                    lines.none { it is GraphLine.Tangent && it !== tangent && it.function === function && it.x0 == x.toDouble() }
            }
            if (found != null) {
                best = found
                break
            }
        }
        tangent.formula = Formula.of(best.toString())
        judge(function)
        select(tangent)
    }

    /** Removes [line] and what belongs to it. The last function stays, only empty. */
    fun removeLine(line: GraphLine) {
        val at = mutableLines.indexOf(line)
        if (at < 0) return
        if (line is GraphLine.Function) {
            mutableLines.removeAll { it.function === line && it !== line }
            if (functionCount() == 1) {
                current = line
                edit(line, Formula.EMPTY)
                return
            }
        }
        mutableLines.remove(line)
        if (current !in mutableLines) {
            current = if (line is GraphLine.Function) mutableLines[(at - 1).coerceIn(0, mutableLines.lastIndex)] else line.function
            judge(current.function)
        }
    }

    // ------------------------------------------------------------------------------ colours

    /** The colours a function can have here, as they are stored: those of the pen that stand out from the paper. */
    val colors: List<Int> = palette.distinct().filter { standsOut(it) }

    private fun standsOut(argb: Int): Boolean = contrast(Color(shown(argb)), Color(paper)) >= MIN_CONTRAST

    private fun nextColor(): Int {
        val used = lines.filterIsInstance<GraphLine.Function>().map { shown(it.argb) }
        return colors.drop((drawn ?: 0).coerceAtMost(colors.size)).firstOrNull { shown(it) !in used }
            ?: colors.firstOrNull { shown(it) !in used } ?: pen
    }

    /** [line] and what belongs to its function get the colour [argb]. */
    fun setColor(line: GraphLine, argb: Int) {
        line.function.argb = argb
    }

    // --------------------------------------------------------------------------------- axes

    /** The ticks stay where they are, their numbers and the curves change. */
    fun setUnits(x: TickUnit?, y: TickUnit?) {
        if (x == unitX && y == unitY) return
        unitX = x
        unitY = y
        judgeAll()
    }

    /** Lets an axis end [ticks] from the origin (left and below are negative). False when it ends there already. */
    fun setRange(end: AxisEnd, ticks: Int): Boolean {
        if (adding) return false
        val next = range.with(end, ticks)
        if (next == range) return false
        range = next
        judgeAll()
        return true
    }

    /** Moves the origin to a place of the page, in pt. */
    fun moveOrigin(x: Float, y: Float) {
        if (adding) return
        originX = x
        originY = y
    }

    /** "Einpassen" can do something: some function has values. */
    val canFit: Boolean get() = !adding && lines.any { it is GraphLine.Function && it.term != null && it.state != LineState.NoValues }

    /**
     * Gives the y axis the smallest unit with which nine tenths of the values lie on an axis as
     * long as now, or the largest there is, and shares its ticks out anew above and below the x
     * axis. The area stays where it lies on the page, only the x axis moves in it.
     */
    fun fit() {
        if (!canFit) return
        val unit = unitX?.value ?: return
        var low = 0.0
        var high = 0.0
        for (line in lines) {
            val term = (line as? GraphLine.Function)?.term ?: continue
            if (!engine.reach(term, range.left * unit, range.right * unit, four)) continue
            low = min(low, four[2])
            high = max(high, four[3])
        }
        val ticks = range.top - range.bottom
        for (step in 0..LAST_UNIT) {
            val y = unitOf(step)
            val above = max(1.0, ceil(high / y - ROUNDING))
            val below = ceil(-low / y - ROUNDING)
            if (above + below > ticks && step < LAST_UNIT) continue
            // both sides get as much as they need in proportion
            val top = (ticks * (above / (above + below))).roundToInt().coerceAtLeast(1)
            val moved = top - range.top
            range = range.copy(bottom = top - ticks, top = top)
            originY += moved * tickY
            unitY = TickUnit(y)
            judgeAll()
            return
        }
    }

    // ----------------------------------------------------------------------------- tangents

    /**
     * Moves a tangent to [x0], as the finger on its point does. The place is written with as many
     * digits as the finger can mean, and drawn exactly there. False when that is where it is.
     */
    fun setTangent(line: GraphLine.Tangent, x0: Double): Boolean {
        if (!x0.isFinite() || line !in mutableLines) return false
        val halves = (x0 / (PI / 2)).roundToInt()
        val ofPi = unitX?.isPi == true && halves != 0 && abs(x0 - halves * PI / 2) < SAME
        // a hundredth of a tick is as fine as a finger points
        val decimals = (MOST_DECIMALS - floor(log10(unitX?.value ?: 1.0)).toInt()).coerceIn(0, MOST_DECIMALS)
        val place = if (ofPi) halves * PI / 2 else (x0 * TENS[decimals]).roundToLong() / TENS[decimals]
        if (abs(place - line.x0) < SAME && line.state !is LineState.Unfinished && line.state !is LineState.Mistake) return false
        select(line)
        edit(line, Formula.of(if (ofPi) halvesOfPi(halves) else decimals(place, decimals)))
        return true
    }

    private fun halvesOfPi(n: Int): String {
        val sign = if (n < 0) "-" else ""
        return if (n % 2 == 0) "$sign${factor(abs(n / 2))}π" else "$sign${factor(abs(n))}π/2"
    }

    private fun factor(n: Int) = if (n == 1) "" else n.toString()

    // ------------------------------------------------------------------------------ judging

    private fun judgeAll() {
        for (line in lines) if (line is GraphLine.Function) judge(line)
    }

    /** Finds out what is to be said about [function] and all that belongs to it. */
    private fun judge(function: GraphLine.Function) {
        function.state = if (function.formula.isEmpty) {
            function.term = null
            LineState.Empty
        } else {
            fault(function.formula, function === current) ?: run {
                function.term = function.formula.term
                seen(function.formula.term)
            }
        }
        for (line in lines) if (line.function === function) when (line) {
            is GraphLine.Function -> Unit
            is GraphLine.Derivative -> {
                line.formula = function.term?.let { engine.derivative(it) }?.let { Formula.of(it) }
                line.state = if (function.term == null) LineState.Empty else LineState.Valid
            }
            is GraphLine.Tangent -> judge(line)
        }
    }

    private fun seen(term: String): LineState {
        val x = unitX?.value ?: return LineState.Valid
        val y = unitY?.value ?: return LineState.Valid
        return when {
            !engine.reach(term, range.left * x, range.right * x, four) -> LineState.NoValues
            four[1] < range.bottom * y || four[0] > range.top * y -> LineState.OutOfRange
            else -> LineState.Valid
        }
    }

    private fun judge(tangent: GraphLine.Tangent) {
        val formula = tangent.formula
        if (formula.isEmpty) {
            tangent.term = null
            tangent.x0 = Double.NaN
            tangent.state = LineState.Empty
        } else {
            val fault = fault(formula, tangent === current)
            if (fault == null) {
                tangent.term = formula.term
                // a term without x has the same value everywhere
                tangent.x0 = if (engine.reach(formula.term, 0.0, 1.0, four)) four[0] else Double.NaN
            }
            tangent.state = fault ?: LineState.Valid
        }
        val term = tangent.function.term
        val there = term != null && !tangent.x0.isNaN() && engine.tangent(term, tangent.x0, pair)
        tangent.slope = if (there) pair[0] else Double.NaN
        tangent.intercept = if (there) pair[1] else Double.NaN
        if (!there && term != null && tangent.state == LineState.Valid) tangent.state = LineState.NoTangent
    }

    /** What is wrong with a formula that is not empty; null when nothing is. While it is [written] the place of the cursor is no mistake yet. */
    private fun fault(formula: Formula, written: Boolean): LineState? {
        val found = engine.check(formula.term)
        val code = found and 0xFF
        if (code == NativeEngine.PLOT_OK) return null
        val place = found ushr 8
        val signs = formula.signs
        val at = formula.signAt(place)
        if (written && (at >= signs.size || place == formula.placeOf(formula.cursor) || formula.isWrittenAt(at))) return LineState.Unfinished
        if (at >= signs.size) return LineState.Mistake(R.string.graph_mistake_end, emptyList(), signs.lastIndex..signs.lastIndex)
        val sign = signs[at]
        fun mistake(sentence: Int, vararg words: String, of: IntRange = at..at) = LineState.Mistake(sentence, words.asList(), of)
        return when (code) {
            NativeEngine.PLOT_INCOMPLETE -> mistake(if (sign == Sign.Down) R.string.graph_mistake_exponent else R.string.graph_mistake_empty)
            NativeEngine.PLOT_BRACKET -> {
                val alone = signs.indices.firstOrNull { signs[it] is Sign.Close && formula.partner(it) < 0 } ?: at
                mistake(R.string.graph_mistake_bracket, of = alone..alone)
            }
            NativeEngine.PLOT_NAME -> formula.nameFrom(at).let { mistake(R.string.graph_mistake_name, formula.text(it), of = it) }
            NativeEngine.PLOT_NUMBER -> mistake(R.string.graph_mistake_number)
            NativeEngine.PLOT_TOO_DEEP -> mistake(R.string.graph_mistake_long)
            else -> {
                val before = signs.getOrNull(at - 1)
                when {
                    at == 0 && Formula.isOperator(sign) -> mistake(R.string.graph_mistake_start, written(sign))
                    Formula.isOperator(sign) && Formula.isOperator(before) -> mistake(R.string.graph_mistake_between, written(before!!), written(sign))
                    // an exponent that has lost what it stood on: its first sign speaks for it
                    sign == Sign.Up -> mistake(R.string.graph_mistake_sign, written(signs[at + 1]), of = at + 1..at + 1)
                    else -> mistake(R.string.graph_mistake_sign, written(sign))
                }
            }
        }
    }

    private fun written(sign: Sign) = when (sign) {
        is Sign.Plain -> (if (sign.char == ',') decimal else sign.char).toString()
        is Sign.Open -> if (sign.name == "" || sign.name == Formula.ROOT || sign.name == Formula.BAR) sign.name.ifEmpty { "(" } else sign.name
        is Sign.Close -> if (sign.bar) Formula.BAR else ")"
        Sign.Up, Sign.Down -> ""
    }

    companion object {
        const val CENTIMETRE = 28.3465f

        /** With more signs than this a graph that was cancelled can be brought back. */
        const val WORTH_KEEPING = 3

        private const val LETTERS = "fgh"

        /** Contrast of a curve to the paper, as for all signs that carry a meaning. */
        private const val MIN_CONTRAST = 3f

        /** More decimals than this are never true for something that was pointed at. */
        private const val MOST_DECIMALS = 2

        private val TENS = doubleArrayOf(1.0, 10.0, 100.0)

        /** Two places that are not told apart. */
        private const val SAME = 1e-9
        private const val ROUNDING = 1e-9

        /** The last step of the row of units, a hundred million: no larger number is written at an axis. */
        const val LAST_UNIT = 25
        private val UNIT_STEPS = doubleArrayOf(0.5, 1.0, 2.0)

        /** The row of units 0.5 1 2 5 10 20 50 … */
        fun unitOf(step: Int): Double {
            var unit = UNIT_STEPS[step % 3]
            repeat(step / 3) { unit *= 10 }
            return unit
        }

        private val X = Sign.Plain('x')
        private val NOT_IN_A_PLACE = setOf(
            GraphKey.X, GraphKey.SQUARE, GraphKey.POWER, GraphKey.SIN, GraphKey.COS, GraphKey.TAN, GraphKey.LN,
        )

        /** [value] with at most [most] decimals, as a term. */
        fun decimals(value: Double, most: Int): String =
            BigDecimal(value).setScale(most, RoundingMode.HALF_EVEN).let { if (it.signum() == 0) BigDecimal.ZERO else it.stripTrailingZeros() }.toPlainString()
    }
}

/** How well two colours are told apart, from 1 to 21, as WCAG measures it. */
internal fun contrast(a: Color, b: Color): Float {
    val one = a.luminance()
    val other = b.luminance()
    return (max(one, other) + 0.05f) / (min(one, other) + 0.05f)
}

/**
 * A number to be said, rounded to two decimals: [text] as a term, [exact] false when it was rounded
 * and is said with ≈ ("m ≈ 0,54").
 */
@Immutable
internal data class Said(val text: String, val exact: Boolean) {
    companion object {
        fun of(value: Double): Said {
            val text = GraphSession.decimals(value, 2)
            return Said(text, abs(text.toDouble() - value) <= 1e-9 * max(1.0, abs(value)))
        }
    }
}
