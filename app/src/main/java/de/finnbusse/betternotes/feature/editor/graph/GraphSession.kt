package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** An end of an axis. */
internal enum class AxisEnd(val horizontal: Boolean) { LEFT(true), RIGHT(true), BOTTOM(false), TOP(false) }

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

/** What a finger holds on the page. */
@Immutable
internal sealed interface Held {
    data class End(val end: AxisEnd) : Held
    data class Point(val tangent: GraphLine.Tangent) : Held

    /** A slider with all that belongs to it, not its knob. */
    data class Slider(val letter: Char) : Held

    /** The whole graph. */
    data object Graph : Held
}

/** What can be pulled in a line: its [signs], and the [letter] when it is one with a slider. */
@Immutable
internal data class Grip(val line: GraphLine, val signs: IntRange, val letter: Char? = null)

/**
 * A graph while it is being built: axes and functions before they are ink. The keyboard
 * ([FormulaKeyboard]) shows and edits it, the page draws it and answers touches on it; neither knows
 * the other. Everything is Compose state and lives on the main thread.
 *
 * **How it is used.** The editor makes one when "Koordinatensystem" is chosen, with the pen and
 * the paper of that moment, and gives the same one to the page and to the keyboard. It is thrown
 * away by forgetting it; kept, it can be shown again exactly as it was ("Rückgängig" after "Abbrechen",
 * offered when it [isWorthKeeping]). Nothing in it reaches the page file:
 * inserting is one `plotCommit` with the text the page side builds.
 *
 * **The page** reads [originX] … [range], [lines] and [held], and builds from it the text for
 * `plotPreview` and `plotCommit`, one line per [GraphLine.isDrawn]:
 *
 *     Function     graph      argb width solid   term
 *     Derivative   derivative argb width dashed  function.term
 *     Tangent      tangent    argb thin  solid   term; function.term
 *
 * The terms change only when there is something new to draw, so a `snapshotFlow` over them (and
 * over units, range and origin) is enough to know when. A line whose state is [LineState.Mistake]
 * is drawn pale. While a finger holds something it says so in [held] and calls [setRange],
 * [moveOrigin] or [setTangent]; letting go is `held = null`.
 *
 * **The keyboard** calls [type], [select], [addFunction] and so on. Every call judges the lines again
 * before it returns: [GraphLine.state] and [canInsert] always fit what is written.
 *
 * **Letters.** A letter that stands in something drawn has a [Slider], up to five in one graph
 * ([sliders]). The session knows its value and its number line; the page finds a place for it
 * ([placeSlider]) and lets its knob be pulled ([grabKnob]). [termOf] is a term with the values of now.
 *
 * **Steps.** Every key, pull, unit, colour and line is one step that [undo] takes back. What a
 * finger does between [held] being set and being null again is one step too, and so is a pull. Ink
 * written on the page meanwhile stands in the same row ([inkWritten]).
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
 * @param isReopened the graph was ink and is being changed: taking it back means "Änderung verworfen"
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
    val drawn: Int? = null,
    val isReopened: Boolean = false,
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

    /** The crosses on the curves, in the order in which they were set. */
    var crosses: List<GraphCross> by mutableStateOf(emptyList())
        private set

    /** What a tick stands for; null when the numbers of drawn axes cannot be read. */
    var unitX: TickUnit? by mutableStateOf(unitX)
        private set
    var unitY: TickUnit? by mutableStateOf(unitY)
        private set

    /** True for an axis whose unit has to be told by hand, before and after it was. */
    val asksForX: Boolean = adding && unitX == null
    val asksForY: Boolean = adding && unitY == null

    /** What a finger holds at the moment; said by the page. All it does until it lets go is one step. */
    var held: Held?
        get() = heldNow
        set(value) {
            val before = heldNow
            if (before == null && value != null) {
                drop()
                open()
            }
            heldNow = value
            if (before != null && value == null) close()
        }
    private var heldNow: Held? by mutableStateOf(null)

    private val mutableLines = mutableStateListOf<GraphLine>()

    /** From top to bottom; there is always a function, and what belongs to one stands below it. */
    val lines: List<GraphLine> get() = mutableLines

    /** The line that is typed in: one of [lines], or one of [rows] that is there only for that. */
    var current: GraphLine by mutableStateOf(GraphLine.Function(LETTERS[min(drawn ?: 0, LETTERS.lastIndex)], pen))
        private set

    /** The line of [lines] that is being written: [current], or the one before while the cursor is in a line that is there only for a value or a unit. */
    private var writing: GraphLine = current

    private val pair = DoubleArray(2)
    private val four = DoubleArray(4)

    init {
        mutableLines += current
    }

    /** The colour stored ink [argb] is seen in on this paper. */
    fun shown(argb: Int): Int = InkContrast.preview(argb, paper, adaptInk)

    /** True when f, g, h and their derivatives are to be written at the curves: with more than one curve, as long as there are letters. */
    val named: Boolean
        get() {
            val derivatives = lines.count { it is GraphLine.Derivative }
            val functions = functionCount() + (drawn ?: 0)
            return functions + derivatives >= 2 && functions <= LETTERS.length && (left?.namesCurves(functions + derivatives) ?: true)
        }

    /** What of the ink of this graph has been rubbed out, and how it was drawn; null for a graph that is not ink. */
    var left: InkLeft? = null
        private set

    /** "Fertig" is possible. */
    val canInsert: Boolean by derivedStateOf {
        this.unitX != null && this.unitY != null && (lines + rows).none { it.state is LineState.Unfinished || it.state is LineState.Mistake } &&
            (!adding || lines.any { it.isDrawn })
    }

    /** How many signs stand in the lines that are typed. */
    val typedSigns: Int
        get() = lines.sumOf { it.typed?.length ?: 0 }

    // ------------------------------------------------------------------------------- typing

    /** Whether [key] can do something in the current line. */
    fun can(key: GraphKey): Boolean = when (val line = current) {
        is GraphLine.Function -> when {
            removes(key, line.formula) -> functionCount() > 1
            key.isLetter -> canUse(key.char!!) && line.formula.can(key)
            else -> line.formula.can(key)
        }
        is GraphLine.Derivative -> key == GraphKey.DELETE || key == GraphKey.CLEAR
        is GraphLine.Tangent -> removes(key, line.formula) || key !in NOT_IN_A_PLACE && !key.isLetter && line.formula.can(key)
        is GraphLine.Value -> removes(key, line.formula) || written(line, key) != null
        is GraphLine.Axis -> key in IN_A_UNIT && line.formula.can(key) && (key == GraphKey.DELETE || key == GraphKey.CLEAR || line.formula.length < LONGEST_UNIT)
    }

    /** Whether the letter [char] can be written: with five in the graph only these. */
    fun canUse(char: Char): Boolean = usedLetters.let { char in it || it.length < MOST_LETTERS }

    /**
     * A key of the keyboard; deleting in an empty line removes the line. False when the key did nothing:
     * it cannot here, or something is held.
     */
    fun type(key: GraphKey): Boolean {
        if (isHeld || !can(key)) {
            beforeKey = null
            deletingIn = null
            return false
        }
        type(key, memo())
        return true
    }

    /** Deletes what stands behind the cursor. False when that is nothing. */
    fun deleteNext(): Boolean {
        val line = current
        val formula = line.typed
        if (isHeld) return false
        if (formula == null || line is GraphLine.Value && line.isSelected) return type(GraphKey.DELETE)
        val next = formula.withoutNext()
        if (next === formula) return false
        val before = memo()
        coloring = null
        step(before) { edit(line, next) }
        beforeKey = before
        deletingIn = line
        deletesNext = true
        return true
    }

    private fun type(key: GraphKey, before: GraphMemo) {
        val line = current
        val formula = line.typed
        coloring = null
        step(before) {
            when {
                formula == null -> removeLine(line)
                removes(key, formula) -> if (line is GraphLine.Value) closeValue() else removeLine(line)
                line is GraphLine.Value -> edit(line, written(line, key)!!)
                else -> edit(line, formula.typed(key))
            }
        }
        beforeKey = before
        deletingIn = line.takeIf { key == GraphKey.DELETE && it === current }
        deletesNext = false
    }

    /**
     * ⌫ is still held, or the key that deletes behind the cursor: it takes the next sign, and that belongs
     * to the same step. False when there is none; an empty line goes only when the key is pressed anew.
     */
    fun goOnDeleting(): Boolean {
        val line = current
        val before = beforeKey
        if (before == null || line !== deletingIn) return false
        val formula = line.typed!!
        val next = if (deletesNext) formula.withoutNext() else formula.typed(GraphKey.DELETE)
        if (next === formula) return false
        edit(line, next)
        // the first press may have changed nothing that counts: "1,5" and "1," have the same value
        if (history.last !== before && !before.isLike(memo())) history.add(before)
        return true
    }

    /**
     * The key that was typed last is held and becomes [key]: another letter from the row, or the bar a
     * held "(" stands for. With null it is taken back. It stays one step, and can be called again as
     * long as the finger is down. A key that could write nothing itself can be held all the same.
     */
    fun retype(key: GraphKey?): Boolean {
        val before = beforeKey ?: memo()
        if (beforeKey != null) {
            if (history.last === before) history.forget()
            show(before)
        }
        if (key == null) return true
        if (!can(key)) return false
        type(key, before)
        return true
    }

    /** A character of a real keyboard. False when it means nothing here. */
    fun type(char: Char): Boolean {
        val line = current
        val formula = line.typed
        if (isHeld || formula == null) return false
        val next = when (line) {
            is GraphLine.Value -> written(line, char)
            is GraphLine.Axis -> formula.typed(char)?.takeIf { it.length <= LONGEST_UNIT && it.signs.all(::isInUnit) }
            is GraphLine.Tangent -> formula.typed(char)?.takeIf { isPlace(it) }
            else -> formula.typed(char)
        }
        if (next == null || next == formula) return false
        coloring = null
        beforeKey = null
        deletingIn = null
        step { edit(line, next) }
        return true
    }

    /** Time has passed since the last sign: letters that could have become a name count as what they are now. */
    fun settle() {
        val formula = current.typed ?: return
        if (formula.isNaming) edit(current, formula.rested())
    }

    private fun removes(key: GraphKey, formula: Formula) = key == GraphKey.DELETE && formula.isEmpty

    /** A place on the x axis is a number: nothing in it may depend on x. */
    private fun isPlace(formula: Formula) = formula.signs.none { it == X || it == Sign.Up }

    /** A letter can be typed there too: then it is said that it does not fit. */
    private fun isInUnit(sign: Sign) = sign is Sign.Plain && (sign.char.isDigit() || sign.char in ",/π·" || Formula.isLetter(sign))

    private fun edit(line: GraphLine, formula: Formula) {
        when (line) {
            is GraphLine.Function -> {
                line.formula = formula
                judge(line)
            }
            is GraphLine.Tangent -> {
                if (formula.signs != line.formula.signs) line.exact = null
                line.formula = formula
                judge(line, termOf(line.function))
            }
            is GraphLine.Axis -> write(line, formula)
            is GraphLine.Value -> write(line, formula)
            is GraphLine.Derivative -> Unit
        }
    }

    /** Makes [line] the one that is typed in. An exponent that was opened and never filled goes, whatever else is missing in the line before is said now. */
    fun select(line: GraphLine) {
        if (line === current || line !in rows && line !in mutableLines) return
        if (line in mutableLines) closeUnits()
        val left = current
        left.typed?.let { edit(left, it.at(it.signs.size)) }
        beforeKey = null
        deletingIn = null
        goTo(line)
        // the line of a value is there as long as the cursor is in it
        if (left is GraphLine.Value) valueLine = null
    }

    /**
     * Puts the cursor into [line]. The line of a value and those of the units come and go: as long as
     * the cursor is in one of them, the line of the graph it came from is still the one that is written.
     */
    private fun goTo(line: GraphLine) {
        current = line
        val left = writing
        if (line === left || line !in mutableLines) return
        writing = line
        if (left in mutableLines) judge(left.function)
        if (left !in mutableLines || line.function !== left.function) judge(line.function)
    }

    /** Goes [by] lines down, or up. False at the end. */
    fun selectNext(by: Int): Boolean {
        val next = rows.getOrNull(rows.indexOf(current) + by) ?: return false
        select(next)
        return true
    }

    /** Puts the cursor into gap [gap] of [line] (see [Formula]) and makes it the current one. */
    fun setCursor(line: GraphLine, gap: Int) {
        select(line)
        val formula = line.typed?.takeIf { line === current } ?: return
        beforeKey = null
        deletingIn = null
        if (line is GraphLine.Value) line.isSelected = false
        edit(line, formula.at(gap))
    }

    /** Moves the cursor [by] places. False when it stands where it stood: a line ends there. */
    fun moveCursor(by: Int): Boolean {
        val formula = current.typed ?: return false
        val wasSelected = (current as? GraphLine.Value)?.isSelected == true
        val to = (formula.cursor.toLong() + by).coerceIn(0L, formula.signs.size.toLong()).toInt()
        // what is selected has its cursor at both ends: a step leads to the one it goes to
        setCursor(current, if (wasSelected) (if (by < 0) 0 else formula.signs.size) else to)
        return wasSelected || current.typed!!.cursor != formula.cursor
    }

    /** Puts the cursor where something is wrong or missing, for a tap on "Fertig" that cannot do anything. False when it stands there already, or nothing is. */
    fun goToMistake(): Boolean {
        val line = inTheWay ?: return false
        val mistake = line.state as? LineState.Mistake
        if (mistake != null) setCursor(line, mistake.gap) else select(line)
        return true
    }

    /** The line [goToMistake] leads to: the one with a mistake, or another one that is not written to its end. Null when there is none. */
    val inTheWay: GraphLine?
        get() {
            val all = listOf(current) + rows + lines
            return all.firstOrNull { it.state is LineState.Mistake } ?: all.firstOrNull { it.state is LineState.Unfinished }?.takeIf { it !== current }
        }

    // -------------------------------------------------------------------------------- lines

    private val functions: List<GraphLine.Function> get() = lines.filterIsInstance<GraphLine.Function>()

    private fun functionCount() = lines.count { it is GraphLine.Function }

    /**
     * What stands in the lines of the keyboard, from top to bottom: the functions with what belongs to
     * them, and the value that is typed below the first function that uses its letter. While units are
     * typed, the two lines of the units instead.
     */
    val rows: List<GraphLine> by derivedStateOf {
        val value = valueLine
        axisLines ?: if (value == null) lines.toList() else lines.flatMap { if (it === value.function) listOf(it, value) else listOf(it) }
    }

    /** The letter the next function gets; null when f, g and h are taken. */
    val nextLetter: Char?
        get() = LETTERS.drop(min(drawn ?: 0, LETTERS.length)).firstOrNull { letter -> lines.none { it is GraphLine.Function && it.letter == letter } }

    fun addFunction() {
        val function = GraphLine.Function(nextLetter ?: return, nextColor())
        step { select(function.also { mutableLines += it }) }
    }

    fun hasDerivative(function: GraphLine.Function): Boolean = lines.any { it is GraphLine.Derivative && it.function === function }

    /**
     * Adds the derivative of [function].
     *
     * @param goesThere the cursor goes to the new line. Nothing can be typed in it, so whoever wants to go
     *   on typing lets it stay
     */
    fun addDerivative(function: GraphLine.Function, goesThere: Boolean = true) {
        if (function.term == null || hasDerivative(function)) return
        val derivative = GraphLine.Derivative(function)
        step {
            mutableLines.add(mutableLines.indexOf(function) + 1, derivative)
            judge(function)
            if (goesThere) select(derivative)
        }
    }

    /**
     * Adds a tangent at the whole number nearest to the middle of the right half of the x axis at
     * which there is one, and at which none was laid yet: where it touches between the ends of the y axis, if there is such a place.
     */
    fun addTangent(function: GraphLine.Function) {
        val term = termOf(function) ?: return
        val before = memo()
        val tangent = GraphLine.Tangent(function)
        mutableLines.add(mutableLines.indexOfLast { it.function === function } + 1, tangent)
        val unit = unitX?.value ?: 1.0
        val from = ceil(range.left * unit).toInt()
        val to = (range.right * unit).toInt()
        val middle = range.right * unit / 2
        val start = ceil(middle - 0.5).toInt()
        val heights = (unitY?.value ?: 1.0).let { range.bottom * it..range.top * it }
        fun isFree(x: Int) = x in from..to && engine.tangent(term, x.toDouble(), pair) &&
            lines.none { it is GraphLine.Tangent && it !== tangent && it.function === function && it.x0 == x.toDouble() }
        var any: Int? = null
        val seen = (0..min(to - from, MOST_TRIES)).firstNotNullOfOrNull { step ->
            (if (start > middle) intArrayOf(start - step, start + step) else intArrayOf(start + step, start - step)).firstOrNull { x ->
                isFree(x) && run {
                    if (any == null) any = x
                    pair[0] * x + pair[1] in heights
                }
            }
        }
        tangent.formula = Formula.of((seen ?: any ?: start).toString())
        step(before) {
            judge(function)
            select(tangent)
        }
    }

    /** Removes [line] and what belongs to it. The last function stays, only empty. */
    fun removeLine(line: GraphLine) {
        if (line in mutableLines) step { remove(line) }
    }

    private fun remove(line: GraphLine) {
        closeValue()
        crosses = crosses.filter { it.line !== line && it.line.function !== line && it.other !== line }
        val at = mutableLines.indexOf(line)
        if (line is GraphLine.Function) {
            mutableLines.removeAll { it.function === line && it !== line }
            if (functionCount() == 1) {
                goTo(line)
                edit(line, Formula.EMPTY)
                return
            }
        }
        mutableLines.remove(line)
        if (current !in rows) {
            goTo(if (line is GraphLine.Function) mutableLines[(at - 1).coerceIn(0, mutableLines.lastIndex)] else line.function)
        }
        // letters may have gone with it
        if (line is GraphLine.Function) judgeAll()
    }

    // ------------------------------------------------------------------------------ colours

    /** The colours a function can have here, as they are stored: those of the pen that stand out from the paper. */
    val colors: List<Int> = palette.distinct().filter { standsOut(it) }

    private fun standsOut(argb: Int): Boolean = contrast(Color(shown(argb)), Color(paper)) >= MIN_CONTRAST

    private fun nextColor(): Int {
        val used = lines.filterIsInstance<GraphLine.Function>().map { shown(it.argb) }
        // on dark paper a warm red stands in front of everything, and it is the colour in which one corrects
        val inTurn = if (onDark) colors.sortedBy { isWarmRed(it) } else colors
        return inTurn.drop((drawn ?: 0).coerceAtMost(inTurn.size)).firstOrNull { shown(it) !in used }
            ?: inTurn.firstOrNull { shown(it) !in used } ?: pen
    }

    /** The line whose colours can be chosen at the moment, in the place of the chips. Any key ends that. */
    var coloring: GraphLine? by mutableStateOf(null)
        private set

    /** A tap on the sign of [line]: its colours are there, or gone again. */
    fun openColors(line: GraphLine) {
        coloring = if (coloring === line) null else line
    }

    /** [line] and what belongs to its function get the colour [argb]. */
    fun setColor(line: GraphLine, argb: Int) {
        coloring = null
        step { line.function.argb = argb }
    }

    // --------------------------------------------------------------------------------- axes

    /** The two lines in which units are typed, or one of them; null while they are closed. */
    private var axisLines: List<GraphLine.Axis>? by mutableStateOf(null)

    /** The line the cursor stood in before that. */
    private var lineBefore: GraphLine? = null

    /** What a tick stands for is typed at the moment. */
    val typesUnits: Boolean get() = axisLines != null

    /** Opens the lines of the units, the cursor behind the one of the y axis; or closes them again. */
    fun openUnits() {
        if (axisLines != null) return closeUnits()
        closeValue()
        coloring = null
        beforeKey = null
        deletingIn = null
        val function = current.function
        val axes = ArrayList<GraphLine.Axis>(2)
        if (!adding || asksForX) axes += GraphLine.Axis(isX = true, function)
        if (!adding || asksForY) axes += GraphLine.Axis(isX = false, function)
        if (axes.isEmpty()) return
        lineBefore = current
        axisLines = axes
        for (line in axes) show(line)
        current = axes.last()
    }

    fun closeUnits() {
        if (axisLines == null) return
        axisLines = null
        val before = lineBefore
        lineBefore = null
        goTo(before?.takeIf { it in mutableLines } ?: mutableLines.first())
    }

    /** Lets the line of an axis say what its unit is. */
    private fun show(line: GraphLine.Axis) {
        val unit = if (line.isX) unitX else unitY
        line.formula = unit?.formula ?: Formula.EMPTY
        line.state = if (unit == null) LineState.Unfinished else LineState.Valid
    }

    /** Something was typed for an axis. As long as it is no unit the axis stays as it was. */
    private fun write(line: GraphLine.Axis, formula: Formula) {
        val isSame = formula.signs == line.formula.signs && formula.isNaming == line.formula.isNaming
        line.formula = formula
        if (isSame) return
        val unit = TickUnit.of(formula)
        line.state = strange(formula) ?: if (unit == null) LineState.Unfinished else LineState.Valid
        if (unit != null) putUnits(if (line.isX) unit else unitX, if (line.isX) unitY else unit)
    }

    /** A letter where there can only be a number. One that may still become π is none yet. */
    private fun strange(formula: Formula): LineState.Mistake? {
        val at = if (formula.isNaming) -1 else formula.signs.indexOfFirst(Formula::isLetter)
        return if (at < 0) null else LineState.Mistake(R.string.graph_mistake_sign, listOf(written(formula.signs[at])), at..at)
    }

    /** A choice below the lines of the units; the cursor goes there. */
    fun chooseUnit(isX: Boolean, unit: TickUnit) {
        val line = axisLines?.firstOrNull { it.isX == isX } ?: return
        step {
            putUnits(if (isX) unit else unitX, if (isX) unitY else unit)
            show(line)
            current = line
        }
    }

    /** The ticks stay where they are, their numbers and the curves change. */
    fun setUnits(x: TickUnit?, y: TickUnit?) = step { putUnits(x, y) }

    private fun putUnits(x: TickUnit?, y: TickUnit?) {
        if (x == unitX && y == unitY) return
        unitX = x
        unitY = y
        hasSetAxes = true
        judgeAll()
    }

    /** Lets an axis end [ticks] from the origin (left and below are negative). False when it ends there already. */
    fun setRange(end: AxisEnd, ticks: Int): Boolean {
        if (adding) return false
        val next = range.with(end, ticks)
        if (next == range) return false
        step {
            range = next
            hasSetAxes = true
            judgeAll()
        }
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
    fun fit() = step { fitHeights() }

    private fun fitHeights() {
        if (!canFit) return
        val unit = unitX?.value ?: return
        var low = 0.0
        var high = 0.0
        for (line in lines) {
            val term = (line as? GraphLine.Function)?.let(::termOf) ?: continue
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
            moveAxes(0f, moved * tickY)
            unitY = TickUnit(y)
            judgeAll()
            return
        }
    }

    /** The origin moves inside of the area. What lies beside the axes stays where it is on the page. */
    private fun moveAxes(dx: Float, dy: Float) {
        originX += dx
        originY += dy
        for (slider in letters.values) slider.place = slider.place?.let { it.copy(x = it.x - dx, y = it.y - dy) }
    }

    /** Since the last change of a term an end was pulled or a unit chosen: whoever did that wants the axes so. */
    private var hasSetAxes = false

    /** What the engine is to be asked for "Einpassen", when nothing has changed for a moment; null when there is nothing to fit. */
    val fitQuestion: FitQuestion?
        get() {
            val x = unitX ?: return null
            val y = unitY ?: return null
            val terms = functions.mapNotNull(::termOf)
            return if (adding || terms.isEmpty()) null else FitQuestion(terms.joinToString("\n"), FitAxes(range, x, y))
        }

    private var fitAnswer: FitAnswer? by mutableStateOf(null)

    /** "Einpassen" is offered beside "Einheiten". It stays as it is until the next answer, so it does not flicker while somebody types. */
    var offersFit: Boolean by mutableStateOf(false)
        private set

    /** "Einpassen" would do something, whether it is offered or not. */
    val fitChanges: Boolean get() = fitAnswer?.let { it.changes && it.question == fitQuestion } == true

    /** The answer to [question]. It can take 40 ms, so it is asked for off the main thread. */
    fun answerTo(question: FitQuestion): FitAnswer = question.answer(engine)

    /** The engine has worked it out. An answer to a question that is old by now is none. */
    fun answered(answer: FitAnswer) {
        if (answer.question != fitQuestion) return
        fitAnswer = answer
        val isSeen = current.function.state.let { it != LineState.OutOfRange && it != LineState.NoValues }
        offersFit = answer.changes && !(isSeen && hasSetAxes)
    }

    /** The axes the engine has found. The area stays where it lies on the page, the axes move in it. */
    fun fitAll() {
        val axes = fitAnswer?.takeIf { it.question == fitQuestion }?.axes ?: return
        step {
            moveAxes((range.left - axes.range.left) * tickX, (axes.range.top - range.top) * tickY)
            range = axes.range
            unitX = axes.unitX
            unitY = axes.unitY
            judgeAll()
            axisLines?.forEach { show(it) }
        }
        offersFit = false
    }

    // ------------------------------------------------------------------------------ letters

    /** All that ever stood in this graph: a letter that is typed again has the value it had. */
    private val letters = mutableStateMapOf<Char, Slider>()

    /** The letters written in the functions, in the order in which they first appear. */
    val usedLetters: String by derivedStateOf { lettersOf(functions.map { it.formula }) }

    /** The sliders of the letters in what is drawn, in the order in which these first appear. */
    val sliders: List<Slider> by derivedStateOf { lettersOf(functions.mapNotNull { it.drawn }).mapNotNull { letters[it] } }

    /** The letter on the one key that has them all, where there is room for no more: the one taken last. */
    var letterKey: Char by mutableStateOf(Formula.LETTERS.first())

    /**
     * Whether the line of a slider may reach between two ticks from its 0 mark: said by the page, which
     * knows what else is there. Without a page there is no room.
     */
    var sliderRoom: (letter: Char, from: Int, to: Int) -> Boolean = { _, _, _ -> false }

    /** The term of [function] with the values its letters have now in front of it: `a=1.5|a*x^(2)`. Null while nothing is drawn. */
    fun termOf(function: GraphLine.Function): String? = function.drawn?.let { formula ->
        formula.letters.map { "$it=${letters.getValue(it).shown.term}|" }.joinToString("") + formula.term
    }

    private fun lettersOf(formulas: List<Formula>): String = formulas.flatMap { it.letters.toList() }.distinct().joinToString("")

    /** Every letter that is drawn gets its slider. Returns those with another value than before. */
    private fun findSliders(): String {
        // a term that is not complete gives up letters nobody has written any more when others need their place
        if (lettersOf(functions.mapNotNull { it.drawn }).length > MOST_LETTERS) {
            for (function in functions) if (function.fault != null && function.drawn?.letters.orEmpty().any { it !in usedLetters }) function.drawn = null
        }
        var moved = ""
        for (char in lettersOf(functions.mapNotNull { it.drawn })) {
            val role = LetterRole.of(functions.firstNotNullOf { f -> f.drawn?.takeIf { char in it.letters } }, char)
            val slider = letters.getOrPut(char) { Slider(char) }
            slider.isWhole = role.isWhole
            if (!slider.isChosen && (slider.value != role.value || slider.line != role.line)) {
                put(slider, role.value, role.line)
                moved += char
            }
        }
        val typed = valueLine ?: return moved
        val function = functions.firstOrNull { typed.slider.letter in it.drawn?.letters.orEmpty() }
        if (function == null) closeValue() else typed.function = function
        return moved
    }

    private fun put(slider: Slider, value: Exact, line: SliderLine, shown: Exact = value) {
        slider.value = value
        slider.shown = shown
        slider.line = line
    }

    /** The value of [slider] was chosen by hand. The curves follow; while it is pulled ([isPulled]) nothing is written anew. */
    private fun choose(slider: Slider, value: Exact, line: SliderLine, shown: Exact = value, isPulled: Boolean = false) {
        if (value != slider.value || line != slider.line) slider.isChosen = true
        if (shown == slider.shown && value == slider.value && line == slider.line && isPulled) return
        put(slider, value, line, shown)
        for (function in functions) if (slider.letter in function.drawn?.letters.orEmpty()) look(function, withTexts = !isPulled)
    }

    /** The page has found a place for a slider, in pt from the origin to its 0 mark; or a hand has put it there. */
    fun placeSlider(letter: Char, x: Float, y: Float, isByHand: Boolean = false) {
        val slider = letters[letter] ?: return
        step { slider.place = SliderPlace(x, y, isByHand) }
    }

    /** The line in which a value is typed. */
    private var valueLine: GraphLine.Value? by mutableStateOf(null)

    /** The letter whose value is typed at the moment. */
    val typesValueOf: Char? get() = valueLine?.slider?.letter

    /** A tap on "a = 1,5" on the page: it becomes a line, all of it selected; a second tap ends that. */
    fun openValue(letter: Char) {
        val slider = sliders.firstOrNull { it.letter == letter } ?: return
        if (valueLine?.slider === slider) return closeValue()
        closeUnits()
        closeValue()
        coloring = null
        val line = GraphLine.Value(slider, functions.first { letter in it.drawn?.letters.orEmpty() }, slider.line)
        valueLine = line
        show(line)
        current.typed?.let { edit(current, it.at(it.signs.size)) }
        beforeKey = null
        deletingIn = null
        current = line
    }

    /** The line of the value goes, and the cursor to its function. What was typed counts already. */
    fun closeValue() {
        val line = valueLine ?: return
        valueLine = null
        if (current === line) goTo(line.function.takeIf { it in mutableLines } ?: mutableLines.first())
    }

    private fun show(line: GraphLine.Value) {
        line.formula = Formula.of(line.slider.value.term)
        line.state = LineState.Valid
        line.isSelected = true
    }

    /** The same while the value is pulled or counted in its own line: the cursor stands behind it then. */
    private fun follow(slider: Slider) {
        val line = valueLine?.takeIf { it.slider === slider } ?: return
        show(line)
        line.isSelected = false
        if (pulled?.line === line) pulled = Grip(line, line.formula.signs.indices, slider.letter)
    }

    /** What stands in the line of a value after [key]; null for a key that does nothing there. */
    private fun written(line: GraphLine.Value, key: GraphKey): Formula? = when {
        key == GraphKey.CLEAR || key == GraphKey.DELETE && line.isSelected -> Formula.EMPTY.takeIf { !line.formula.isEmpty }
        key == GraphKey.DELETE -> line.formula.typed(key).takeIf { it !== line.formula }
        key == GraphKey.MINUS || key == GraphKey.COMMA || key.char?.isDigit() == true -> written(line, key.char!!)
        else -> null
    }

    /** The same after a character: a digit takes the place of what is selected. More digits than a value has are not taken. */
    private fun written(line: GraphLine.Value, char: Char): Formula? {
        val sign = when (char) {
            '-', '–' -> '−'
            '.' -> ','
            else -> char
        }
        val before = if (line.isSelected) Formula.EMPTY else line.formula
        // one letter is enough to be told that it does not fit
        if (Formula.isLetter(Sign.Plain(sign)) && before.signs.any(Formula::isLetter)) return null
        val next = before.replaced(before.cursor until before.cursor, listOf(Sign.Plain(sign)))
        // a letter can be typed: then it is said that it does not fit
        val number = next.signs.filterNot { Formula.isLetter(it) }.joinToString("") { (it as Sign.Plain).char.toString() }
        return next.takeIf { VALUE.matches(number) }
    }

    /** A value is typed: every digit moves the knob and the curves. */
    private fun write(line: GraphLine.Value, formula: Formula) {
        val isSame = formula.signs == line.formula.signs
        line.formula = formula
        line.isSelected = false
        if (isSame) return
        val text = if (formula.isEmpty) "" else formula.text(formula.signs.indices)
        val value = if (text.endsWith(',')) null else Exact.read(text)
        line.state = strange(formula) ?: if (value == null) LineState.Unfinished else LineState.Valid
        if (value == null) return
        line.slider.isChosen = true
        choose(line.slider, value, line.before.typed(value) { from, to -> sliderRoom(line.slider.letter, from, to) })
    }

    // -------------------------------------------------------------------------------- pulls

    /** What it was when a finger took hold of something. */
    private var opened: GraphMemo? by mutableStateOf(null)

    /** Something is held: a knob, a number, an end of an axis. Until it is let go no key answers and the slot stays as it is. */
    val isHeld: Boolean get() = opened != null

    /** A finger takes hold of something: all that happens until [letGo] is one step. */
    private fun open() {
        beforeKey = null
        deletingIn = null
        opened = memo()
    }

    private fun close() {
        val before = opened ?: return
        opened = null
        if (!before.isLike(memo())) history.add(before)
    }

    /** What is pulled in a line at the moment. */
    var pulled: Grip? by mutableStateOf(null)
        private set
    private var pulledNumber: FormulaNumber? = null
    private var pulledFrom = Exact.ZERO
    private var pulledUnit = TickUnit.ONE

    /** What a finger that comes down on sign [sign] of [line] can pull there; null when that is nothing. */
    fun gripAt(line: GraphLine, sign: Int): Grip? {
        val formula = line.typed ?: return null
        val all = formula.signs.indices
        return when {
            sign !in all || line.state is LineState.Mistake && line !is GraphLine.Function -> null
            line is GraphLine.Axis -> Grip(line, all).takeIf { TickUnit.of(formula) != null }
            line is GraphLine.Value -> Grip(line, all, line.slider.letter).takeIf { line.state == LineState.Valid }
            Formula.isLetter(formula.signs[sign]) -> sliders.firstOrNull { it.letter == (formula.signs[sign] as Sign.Plain).char }?.let { Grip(line, sign..sign, it.letter) }
            else -> FormulaNumber.at(formula, sign)?.let { Grip(line, it.signs) }
        }
    }

    /** A finger begins to pull what it holds in a line, or a key to count it. */
    fun grab(grip: Grip) {
        if (isHeld) drop()
        select(grip.line)
        open()
        pulled = grip
        when {
            grip.letter != null -> {
                pulledFrom = letters.getValue(grip.letter).value
                makeWhole(grip.letter)
            }
            grip.line is GraphLine.Axis -> pulledUnit = TickUnit.of(grip.line.formula)!!
            else -> pulledNumber = FormulaNumber.at(grip.line.typed!!, grip.signs.last)
        }
    }

    /** It is [steps] steps larger than when the pull began, or smaller. False when that changes nothing. */
    fun pull(steps: Int): Boolean {
        val grip = pulled ?: return false
        val line = grip.line
        val before = memo()
        when {
            grip.letter != null -> letters.getValue(grip.letter).let { slider ->
                choose(slider, slider.line.counted(pulledFrom, steps, slider.isWhole), slider.line, isPulled = true)
                follow(slider)
            }
            line is GraphLine.Axis -> {
                var unit = pulledUnit
                repeat(abs(steps)) { unit = unit.next(isLarger = steps > 0) }
                edit(line, unit.formula)
                pulled = Grip(line, line.formula.signs.indices)
            }
            else -> {
                edit(line, pulledNumber!!.moved(steps))
                // the cursor stands behind the number
                pulled = Grip(line, FormulaNumber.at(line.typed!!, line.typed!!.cursor - 1)!!.signs)
            }
        }
        return !before.isLike(memo())
    }

    /** What the pill over the finger says: "−2", or "a = 1,5" for a letter. */
    val pulledText: String?
        get() {
            val grip = pulled ?: return null
            val slider = letters[grip.letter]
            return if (slider != null) "${slider.letter} = ${slider.value.written(decimal)}" else grip.line.typed!!.text(grip.signs).replace(',', decimal)
        }

    /** The finger is gone, and what it has pulled stays. The cursor stands behind that. */
    fun letGo() {
        val grip = pulled ?: return
        val slider = letters[grip.letter]
        if (slider != null) {
            choose(slider, slider.value, slider.line)
            if (grip.line !is GraphLine.Value) edit(grip.line, grip.line.typed!!.at(grip.signs.last + 1))
        }
        endPull()
        close()
    }

    /** The pull is taken back: another finger, the pen, "Rückgängig" or Back came in between. */
    fun drop() {
        val before = opened ?: return
        endPull()
        heldNow = null
        opened = null
        show(before)
    }

    private fun endPull() {
        pulled = null
        pulledNumber = null
        knob = null
    }

    /** Counts what stands in front of the cursor, or behind it, by [by] steps: Alt and an arrow of a real keyboard. */
    fun count(by: Int): Boolean {
        val at = current.typed?.cursor ?: return false
        return count(gripAt(current, at - 1) ?: gripAt(current, at) ?: return false, by)
    }

    /** Counts [grip] by [by] steps, as a screen reader does. It is one step for "Rückgängig". */
    fun count(grip: Grip, by: Int): Boolean {
        grab(grip)
        return pull(by).also { letGo() }
    }

    /** All that can be pulled in [line], from left to right: what a screen reader can count. */
    fun gripsIn(line: GraphLine): List<Grip> {
        val signs = line.typed?.signs.orEmpty()
        val grips = ArrayList<Grip>()
        var i = 0
        while (i < signs.size) {
            // a + or − belongs to the number behind it, which is asked itself
            val grip = if (Formula.isOperator(signs[i]) && line !is GraphLine.Value) null else gripAt(line, i)
            if (grip != null) grips += grip
            i = (grip?.signs?.last ?: i) + 1
        }
        return grips
    }

    /** Counts the value of [letter] by [by] steps, on its slider with a screen reader. */
    fun countSlider(letter: Char, by: Int): Boolean {
        val slider = sliders.firstOrNull { it.letter == letter } ?: return false
        val next = slider.line.counted(slider.value, by, slider.isWhole)
        if (next == slider.value) return false
        step { choose(slider, next, slider.line) }
        follow(slider)
        return true
    }

    private class Knob(val slider: Slider, val pull: KnobPull, val place: SliderPlace?)

    private var knob: Knob? = null

    /**
     * A finger begins to pull the knob of [letter]. What follows is fed with its way in dp since then
     * ([moveKnob], [waitKnob]) and ends with [letKnobGo] or [drop].
     *
     * @param tickDp how long a tick of the slider is on the screen
     */
    fun grabKnob(letter: Char, tickDp: Float, ms: Long): Boolean {
        val slider = sliders.firstOrNull { it.letter == letter } ?: return false
        if (isHeld) drop()
        open()
        knob = Knob(slider, KnobPull(slider.value, slider.line, slider.isWhole, tickDp, ms) { from, to -> sliderRoom(letter, from, to) }, slider.place)
        return true
    }

    /** The finger is [dp] to the right of where the pull began, at [ms]. */
    fun moveKnob(dp: Float, ms: Long): KnobEvent = follow { move(dp, ms) }

    /** The numbers of the line that is pulled move on although the finger lies still. */
    val isKnobMovingOn: Boolean get() = knob?.pull?.isMovingOn == true

    /** A frame goes by and the finger lies still: the knob goes to its tenth, or the numbers of its line move on. */
    fun waitKnob(ms: Long): KnobEvent = follow { wait(ms) }

    private inline fun follow(act: KnobPull.() -> KnobEvent): KnobEvent {
        val pull = knob?.pull ?: return KnobEvent.NOTHING
        val event = pull.act()
        show(KnobRest(pull.value, pull.line, pull.zero), Exact((pull.position * pull.line.tick.parts).roundToInt()), isPulled = true)
        return event
    }

    private fun show(rest: KnobRest, shown: Exact, isPulled: Boolean) {
        val held = knob ?: return
        held.slider.place = held.place?.let { it.copy(x = it.x + rest.zero * CENTIMETRE * held.slider.stretch) }
        choose(held.slider, rest.value, rest.line, shown, isPulled)
        follow(held.slider)
    }

    /** The finger is gone at [ms]. The knob goes to its tenth. */
    fun letKnobGo(ms: Long) {
        val rest = (knob ?: return).pull.release(ms)
        show(rest, rest.value, isPulled = false)
        endPull()
        close()
    }

    // -------------------------------------------------------------------------------- steps

    private val history = GraphHistory<GraphMemo>()

    /** What it was before the key that is still down, so that this can become another one. */
    private var beforeKey: GraphMemo? = null

    /** The line in which ⌫ is held. */
    private var deletingIn: GraphLine? = null
    private var deletesNext = false

    private fun memo() = GraphMemo(
        lines.map { line ->
            when (line) {
                is GraphLine.Function -> GraphMemo.Line(line, line.formula, line.drawn, line.argb)
                is GraphLine.Tangent -> GraphMemo.Line(line, line.formula, line.drawn, 0, line.exact)
                else -> GraphMemo.Line(line, null, null, 0)
            }
        },
        current.takeIf { it in mutableLines } ?: lineBefore?.takeIf { it in mutableLines } ?: current.function,
        unitX, unitY, range, originX, originY,
        letters.values.map { GraphMemo.Letter(it.letter, it.value, it.line, it.place, it.isChosen, it.isWholeAgain) },
        crosses,
    )

    /** Does something that is one step, unless it is a part of a larger one or changes nothing. */
    private inline fun step(before: GraphMemo, act: () -> Unit) {
        act()
        if (opened == null && !before.isLike(memo())) history.add(before)
    }

    private inline fun step(act: () -> Unit) = if (opened != null) act() else step(memo(), act)

    /**
     * Makes the graph what it was. The lines of a value and of the units are no part of it: they stay
     * open or closed, and say what is true then.
     */
    private fun show(memo: GraphMemo) {
        if (memo.lines.size != mutableLines.size || memo.lines.indices.any { memo.lines[it].line !== mutableLines[it] }) {
            mutableLines.clear()
            mutableLines += memo.lines.map { it.line }
        }
        for (one in memo.lines) when (val line = one.line) {
            is GraphLine.Function -> {
                line.formula = one.formula!!.settled()
                line.drawn = one.drawn
                line.argb = one.argb
            }
            is GraphLine.Tangent -> {
                line.formula = one.formula!!.settled()
                line.drawn = one.drawn
                line.exact = one.exact
            }
            else -> Unit
        }
        unitX = memo.unitX
        unitY = memo.unitY
        range = memo.range
        originX = memo.originX
        originY = memo.originY
        for (one in memo.letters) {
            val slider = letters.getOrPut(one.letter) { Slider(one.letter) }
            slider.isChosen = one.isChosen
            slider.isWholeAgain = one.isWholeAgain
            put(slider, one.value, one.line)
            if (one.place != null) slider.place = one.place
        }
        crosses = memo.crosses
        writing = memo.current
        judgeAll()
        if (typesUnits) lineBefore = memo.current
        if (current in mutableLines || current !in rows) current = memo.current
        showTyped()
    }

    /** The lines of a value and of the units say what is true. False when they did. */
    private fun showTyped(): Boolean {
        val wrong = (listOfNotNull(valueLine) + axisLines.orEmpty()).any { it.state != LineState.Valid && !it.typed!!.isEmpty }
        valueLine?.let { show(it) }
        axisLines?.forEach { show(it) }
        return wrong
    }

    /** Something was written on the page while the graph is open. It is taken back in its turn. */
    fun inkWritten() = history.addInk()

    /** Whether "Rückgängig" does something; [page] says whether the page has ink to take back. */
    fun canUndo(page: Boolean = false): Boolean = history.canUndo(page)

    /** The last step was one of the graph itself, not of the page around it. */
    val isLatest: Boolean get() = history.last != null

    /** Another number after every step of the graph itself. */
    val steps: Int get() = history.own
    fun canRedo(page: Boolean = false): Boolean = history.canRedo(page)

    /**
     * "Rückgängig" while the graph is open: its last step, or the ink written after that; then the
     * page has to do it. A pull that is still going on is dropped first.
     */
    fun undo(page: Boolean = false): Turn {
        prepareTurn()
        // half a number is no step of its own
        if (showTyped()) return Turn.GRAPH
        return history.undo(page, memo(), ::show)
    }

    fun redo(page: Boolean = false): Turn {
        prepareTurn()
        return history.redo(page, memo(), ::show)
    }

    private fun prepareTurn() {
        drop()
        coloring = null
        beforeKey = null
        deletingIn = null
    }

    /** Back has something to close or to drop inside the keyboard. */
    val hasStepBack: Boolean get() = isHeld || coloring != null || typesUnits || valueLine != null

    /** One step back inside the keyboard. False when there is none: then Back means "Abbrechen". */
    fun back(): Boolean {
        when {
            isHeld -> drop()
            coloring != null -> coloring = null
            typesUnits -> closeUnits()
            valueLine != null -> closeValue()
            else -> return false
        }
        return true
    }

    // ------------------------------------------------------------------------------ the end

    /** What it was when it was opened. */
    private var start: GraphMemo = memo()

    /**
     * It is another graph than the one that was opened; a 1 in front of a factor and a + 0 are none. A
     * slider that is whole again is seen on the page, and so it has to become ink with its old value too.
     */
    val isChanged: Boolean get() = !memo().means(start)

    /** So much was done that it can be brought back after "Abbrechen". The session itself is what to keep for that: nothing in it is lost. */
    val isWorthKeeping: Boolean get() = isChanged && (history.own > WORTH_KEEPING || !isReopened && typedSigns > WORTH_KEEPING)

    /**
     * "Fertig": the lines are written as one would write them, and what was open is closed. When something
     * is wrong the cursor goes there instead, and it is false.
     */
    fun finish(): Boolean {
        settle()
        drop()
        if (!canInsert) return false.also { goToMistake() }
        closeValue()
        closeUnits()
        coloring = null
        for (line in lines) if (line is GraphLine.Function || line is GraphLine.Tangent) {
            val tidy = FormulaNumber.tidied(line.typed!!)
            if (tidy.signs != line.typed!!.signs) edit(line, tidy)
        }
        return true
    }

    /**
     * Makes it the graph [memo], which was ink: what it is now is what it was before, and there are no
     * steps yet. The terms in the ink are read with [Formula.reopened].
     */
    fun startWith(memo: GraphMemo, left: InkLeft? = null) {
        show(memo)
        goTo(mutableLines.last())
        current.typed?.let { edit(current, it.at(it.signs.size)) }
        this.left = left
        for (slider in letters.values) slider.stretch = left?.stretchOf(slider.letter) ?: 1f
        start = memo()
    }

    /** All of it as a small text, for the state that is kept when the system ends the app. What is held at the moment has not been pulled yet. */
    fun saved(): String = "$letterKey${history.own}\n" + (opened ?: memo()).text() + if (isReopened) START + start.text() else ""

    /** Makes it what [saved] has written. False when the text is none of these; then nothing changes. Of the steps it only knows how many there were. */
    fun restore(text: String): Boolean {
        val parts = text.substringAfter('\n').split(START)
        val memo = GraphMemo.read(parts[0]) ?: return false
        val before = if (parts.size > 1) GraphMemo.read(parts[1]) ?: return false else start
        letterKey = text.first()
        history.startAt(text.substring(1).substringBefore('\n').toIntOrNull() ?: 0)
        show(memo)
        // what the ink has lost belongs to its lines, and these are others
        left = left?.on(mutableLines)
        start = before
        return true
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
        line.exact = null
        edit(line, Formula.of(if (ofPi) halvesOfPi(halves) else decimals(place, decimals)))
        return true
    }

    /**
     * Lets a tangent touch where its point has caught something: exactly there, whatever the line has room
     * for. False when it is there.
     *
     * @param place [x0] as a term
     */
    fun setTangent(line: GraphLine.Tangent, x0: Double, place: String): Boolean {
        if (line !in mutableLines || line.x0 == x0 && line.state == LineState.Valid) return false
        select(line)
        val isShort = place.substringAfter('.', "").length <= MOST_DECIMALS
        line.exact = null
        edit(line, Formula.of(if (isShort) place else decimals(x0, MOST_DECIMALS)))
        if (!isShort) {
            line.exact = ExactPlace(x0, place)
            judge(line, termOf(line.function))
        }
        return true
    }

    // ------------------------------------------------------------------------------ crosses

    /** Sets a cross; null when there are too many. */
    fun addCross(cross: GraphCross): GraphCross? {
        if (crosses.size >= GraphCross.MOST || cross.line !in mutableLines) return null
        step { crosses = crosses + cross }
        return cross
    }

    fun removeCross(id: Any) {
        val cross = crosses.firstOrNull { it.id === id } ?: return
        step { crosses = crosses - cross }
    }

    /** The page has looked where the places of [moved] are now. That follows from the curves and is no step. */
    fun crossesAre(moved: List<GraphCross>) {
        val next = crosses.map { old -> moved.firstOrNull { it.id === old.id } ?: old }
        if (next.indices.any { next[it] !== crosses[it] }) crosses = next
    }

    /** The last step was the first half of something else, a double tap: it was none. */
    fun takeBackStep() {
        val before = history.last ?: return
        history.forget()
        show(before)
    }

    /** Whoever taps or pulls the letter of a slider in a line gets back what he has rubbed out of it. */
    fun makeWhole(letter: Char) {
        if (left?.slider(letter)?.parts.isNullOrEmpty()) return
        step { letters.getValue(letter).isWholeAgain = true }
    }

    private fun halvesOfPi(n: Int): String {
        val sign = if (n < 0) "-" else ""
        return if (n % 2 == 0) "$sign${factor(abs(n / 2))}π" else "$sign${factor(abs(n))}π/2"
    }

    private fun factor(n: Int) = if (n == 1) "" else n.toString()

    // ------------------------------------------------------------------------------ judging

    private fun judgeAll() {
        // those that have a slider were there first
        val drawn = lettersOf(functions.mapNotNull { it.drawn }).filter { it in usedLetters }
        tooMany = (drawn + usedLetters).toList().distinct().drop(MOST_LETTERS).joinToString("")
        for (function in functions) read(function)
        findSliders()
        for (function in functions) look(function)
    }

    /** The letters there is no room for: those that came last, wherever they stand. */
    private var tooMany = ""

    /** Finds out what is to be said about [function] and all that belongs to it. */
    private fun judge(function: GraphLine.Function) {
        // with a letter too many in one line another one can be wrong or right again
        if (tooMany != "" || usedLetters.length > MOST_LETTERS) return judgeAll()
        read(function)
        val moved = findSliders()
        for (one in functions) if (one === function || one.drawn?.letters.orEmpty().any { it in moved }) look(one)
    }

    /** Whether the term of [function] can be drawn. */
    private fun read(function: GraphLine.Function) {
        val formula = function.formula
        val before = function.term
        function.fault = if (formula.isEmpty) null else oneTooMany(formula) ?: fault(formula, function === writing)
        if (function.fault == null) function.drawn = formula.takeIf { !it.isEmpty }
        if (function.term != before) hasSetAxes = false
    }

    /** The sixth letter of a graph, in the line in which it stands. */
    private fun oneTooMany(formula: Formula): LineState? {
        if (formula.letters.none { it in tooMany }) return null
        val at = formula.signs.indexOfFirst { it is Sign.Plain && it.char in tooMany }
        return LineState.Mistake(R.string.graph_mistake_letters, emptyList(), at..at)
    }

    /**
     * What [function] and all that belongs to it look like with the values of now.
     *
     * @param withTexts the derivative is written anew: its text can change with the term, hardly ever with a value
     */
    private fun look(function: GraphLine.Function, withTexts: Boolean = true) {
        val term = termOf(function)
        function.state = if (function.formula.isEmpty) LineState.Empty else function.fault ?: seen(term!!)
        for (line in lines) if (line.function === function) when (line) {
            is GraphLine.Derivative -> {
                if (withTexts) line.formula = term?.let { engine.derivative(it) }?.let { Formula.of(it) }
                line.state = if (term == null) LineState.Empty else LineState.Valid
            }
            is GraphLine.Tangent -> judge(line, term)
            else -> Unit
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

    private fun judge(tangent: GraphLine.Tangent, term: String?) {
        val formula = tangent.formula
        val fault = if (formula.isEmpty) null else fault(formula, tangent === writing).let { it as? LineState.Mistake ?: strange(formula) ?: it }
        if (fault == null) {
            tangent.drawn = formula.takeIf { !it.isEmpty }
            // a term without x has the same value everywhere
            tangent.x0 = tangent.exact?.x0 ?: if (tangent.drawn != null && engine.reach(formula.term, 0.0, 1.0, four)) four[0] else Double.NaN
        }
        val there = term != null && !tangent.x0.isNaN() && engine.tangent(term, tangent.x0, pair)
        tangent.slope = if (there) pair[0] else Double.NaN
        tangent.intercept = if (there) pair[1] else Double.NaN
        tangent.state = when {
            formula.isEmpty -> LineState.Empty
            fault != null -> fault
            !there && term != null -> LineState.NoTangent
            else -> LineState.Valid
        }
    }

    /** What is wrong with a formula that is not empty; null when nothing is. While it is [written] the place of the cursor is no mistake yet. */
    private fun fault(formula: Formula, written: Boolean): LineState? {
        val found = engine.check(formula.term)
        val code = found and 0xFF
        if (code == NativeEngine.PLOT_OK) return if (formula.isNaming) LineState.Unfinished else null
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
            NativeEngine.PLOT_NAME -> formula.wordAround(at).let { mistake(R.string.graph_mistake_name, formula.text(it), of = it) }
            NativeEngine.PLOT_NUMBER -> mistake(R.string.graph_mistake_number)
            NativeEngine.PLOT_TOO_DEEP -> mistake(R.string.graph_mistake_long)
            NativeEngine.PLOT_LETTERS -> mistake(R.string.graph_mistake_letters)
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

        /** After so long without a sign the beginning of a name is a letter ([settle]). */
        const val NAME_RESTS_MS = 400L

        /** With more signs or steps than this a graph that was cancelled can be brought back. */
        const val WORTH_KEEPING = 3

        private const val LETTERS = "fgh"

        /** So many letters can stand for numbers in one graph. */
        const val MOST_LETTERS = 5

        /** Contrast of a curve to the paper, as for all signs that carry a meaning. */
        private const val MIN_CONTRAST = 3f

        /** More decimals than this are never true for something that was pointed at. */
        private const val MOST_DECIMALS = 2

        private val TENS = doubleArrayOf(1.0, 10.0, 100.0)

        /** The hues of a warm red, in degrees of OKLCH. */
        private val WARM_RED = 10.0..50.0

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

        private fun isWarmRed(argb: Int): Boolean {
            val lab = Color(argb).convert(ColorSpaces.Oklab)
            val isGrey = hypot(lab.green, lab.blue) < GREY
            return !isGrey && Math.toDegrees(atan2(lab.blue, lab.green).toDouble()) in WARM_RED
        }

        /** Less colour than this has no hue. */
        private const val GREY = 0.03f

        private val X = Sign.Plain('x')
        private val NOT_IN_A_PLACE = setOf(
            GraphKey.X, GraphKey.SQUARE, GraphKey.POWER, GraphKey.BAR, GraphKey.SIN, GraphKey.COS, GraphKey.TAN, GraphKey.LN,
        )
        private val IN_A_UNIT = GraphKey.entries.filter { it.char?.isDigit() == true } +
            listOf(GraphKey.COMMA, GraphKey.OVER, GraphKey.PI, GraphKey.DELETE, GraphKey.CLEAR)

        /** No unit has more signs than this: "1234567,1234". */
        private const val LONGEST_UNIT = 12

        /** So many whole numbers are tried to find a place for a tangent. */
        private const val MOST_TRIES = 1000

        /** What can be typed as a value, complete or not: at most four digits on both sides of the comma. */
        private val VALUE = Regex("−?\\d{0,4}(,\\d{0,4})?")

        /** Between the two graphs of [saved]. */
        private const val START = "=\n"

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
