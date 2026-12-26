package de.finnbusse.betternotes.feature.editor.canvas

import android.content.res.Resources
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.chrome.measureNumber
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

// Making room, as numbers: everything below a gap is pulled down or up by a finger, line by line on
// paper with lines. RoomPaper knows the lines of a page, RoomPlan what lies below the gap, RoomPull
// what a pull does with it, RoomFeel what the hand feels, RoomWords what is said. All distances are pt
// of the page, y down; a pull is positive when it goes down. Nothing here draws or changes a page.

/** What added room is counted in. */
internal enum class RoomUnit { LINES, SQUARES, CENTIMETRES }

/** The printed lines of a page, as far as pulled lines arrive on them, and where the page ends. */
internal class RoomPaper private constructor(
    /** The first line and the distance of the lines; [step] 0 = nothing to arrive on. */
    val first: Float,
    val step: Float,
    /** Index of the last printed line. */
    val last: Int,
    val unit: RoomUnit,
    /** The lower edge of the page; infinite on a board. */
    private val bottom: Float,
    /** One writes down to the last printed line; otherwise down to [EDGE] above the edge. */
    private val counted: Boolean,
    /** There is a field without lines below the last one, which is written on as well. */
    private val foot: Boolean = false,
) {
    val endless: Boolean get() = bottom.isInfinite()

    private val lastLine: Float get() = first + last * step

    /** The line writing with its lower [end] stands on: letters like g, j and p reach a little below theirs. */
    fun lineOf(end: Float): Int = ((end - first) / step - BELOW_LINE).roundToInt()

    /**
     * Whether what ends at [end] is still on the page when it is moved [by] pt, a whole number of
     * [step]s on paper with lines. What is not pulled down never leaves the page.
     */
    fun holds(end: Float, by: Float): Boolean {
        if (by <= 0f || endless) return true
        if (!counted) return end + by <= bottom - EDGE + ROUNDING
        val line = lineOf(end)
        return line + (by / step).roundToInt() <= last || (foot && line > last && end + by <= bottom - EDGE)
    }

    /**
     * How far down a gap at [split] can be pulled: until the last printed line, without such lines until [EDGE] above
     * the edge. What ends at [kept] stays on the page whatever happens (NaN = there is nothing like that).
     */
    fun down(split: Float, kept: Float = Float.NaN): Float {
        val most = reach(split)
        if (kept.isNaN() || endless) return most
        if (step == 0f) return min(most, max(0f, bottom - EDGE - kept))
        var lines = (most / step).roundToInt()
        while (lines > 0 && !holds(kept, lines * step)) lines--
        return lines * step
    }

    private fun reach(split: Float): Float {
        if (endless) return Float.POSITIVE_INFINITY
        val room = bottom - EDGE - split
        if (step == 0f) return max(0f, room)
        val lines = when {
            !counted || (foot && split > lastLine) -> floor(room / step + ROUNDING)
            // the nearest whole line to it, on the page
            else -> min(((lastLine - split) / step).roundToInt().toFloat(), floor((bottom - split) / step))
        }
        return max(0f, lines) * step
    }

    /** How far up what begins at [below] can be pulled until it is [KEEP] from what ends at [above] (NaN = the edge of the page). */
    fun up(above: Float, below: Float): Float {
        if (below.isNaN()) return 0f
        val stays = if (above.isNaN()) (if (endless) Float.NEGATIVE_INFINITY else 0f) else above
        val room = max(0f, below - stays - KEEP)
        return -(if (step == 0f) room else floor(room / step + ROUNDING) * step)
    }

    /**
     * By how much writing moves up on a new page like this one: the first line of it ends at [end],
     * and [top] is the upper end of all of it. It begins on the first line that leaves a head of
     * [HEAD], or below that when it is too high for it, and never lower than it was.
     */
    fun rise(end: Float, top: Float): Float {
        if (step == 0f) return max(0f, top - HEAD)
        val begins = max(0, ceil((HEAD - first) / step - ROUNDING).toInt())
        return max(0, min(lineOf(end) - begins, floor((top - EDGE) / step + ROUNDING).toInt())) * step
    }

    companion object {
        const val PT_PER_CM = 72f / 2.54f

        /** What is closed up stops this far (2 mm) below what stays. */
        const val KEEP = 5.7f

        /** Nothing is moved closer than this (1 cm) to the upper and the lower edge of a page. */
        const val EDGE = 28.35f

        /** On a new page there is this much (2 cm) above the first line. */
        const val HEAD = 56.7f

        /** How far below its line writing may end, in lines. */
        private const val BELOW_LINE = 0.15f
        private const val ROUNDING = 1e-3f

        /** The lines of paper of [template], see `PaperPainter`. A page of 0 x 0 pt is a board without an end. */
        fun of(template: PaperTemplate, spacing: Float, width: Float, height: Float): RoomPaper {
            val board = width <= 0f || height <= 0f
            val bottom = if (board) Float.POSITIVE_INFINITY else height
            if (template == PaperTemplate.BLANK || spacing <= 0f) return RoomPaper(0f, 0f, 0, RoomUnit.CENTIMETRES, bottom, counted = false)
            fun lines(first: Float, step: Float, to: Float, unit: RoomUnit, counted: Boolean, foot: Boolean = false): RoomPaper {
                if (board) return RoomPaper(0f, step, Int.MAX_VALUE, unit, bottom, counted = false)
                return RoomPaper(first, step, floor((to - first) / step + ROUNDING).toInt(), unit, bottom, counted, foot)
            }
            return when (template) {
                PaperTemplate.RULED, PaperTemplate.RULED_MARGIN ->
                    lines(PaperGeometry.ruledTop(spacing), spacing, height - spacing, RoomUnit.LINES, counted = true)
                PaperTemplate.CORNELL -> lines(
                    PaperGeometry.cornellHeader(height, spacing) + spacing, spacing,
                    PaperGeometry.cornellSummaryTop(height) - spacing * 0.5f, RoomUnit.LINES, counted = true, foot = true,
                )
                // a line of writing stands on the lowest line of its staff
                PaperTemplate.MUSIC -> lines(
                    PaperGeometry.MUSIC_TOP + 4 * spacing, PaperGeometry.staffPitch(spacing), height - MUSIC_BOTTOM, RoomUnit.LINES, counted = true,
                )
                PaperTemplate.GRID -> lines(PaperGeometry.centredOrigin(height, spacing), spacing, height, RoomUnit.SQUARES, counted = true)
                PaperTemplate.GRID_MARGIN -> PaperGeometry.GRID_INSET.let { inset ->
                    lines(inset + PaperGeometry.centredOrigin(height - 2 * inset, spacing), spacing, height - inset, RoomUnit.SQUARES, counted = true)
                }
                PaperTemplate.DOTTED -> lines(PaperGeometry.centredOrigin(height, spacing), spacing, height, RoomUnit.CENTIMETRES, counted = false)
                // millimetres: every fifth line
                PaperTemplate.GRAPH_MM ->
                    lines(PaperGeometry.centredOrigin(height, 10 * spacing), 5 * spacing, height, RoomUnit.CENTIMETRES, counted = false)
                PaperTemplate.ISOMETRIC -> lines(0f, spacing, height, RoomUnit.CENTIMETRES, counted = false)
                PaperTemplate.BLANK -> error("has no lines")
            }
        }

        /** The last staff ends this far above the edge. */
        private const val MUSIC_BOTTOM = 30f
    }
}

/** A line of handwriting or an object below the gap, a graph with its sliders: goes to another page as a whole. */
internal class RoomBlock(
    val ids: LongArray,
    /** Its lower end as the engine sees it: without what only hangs below the line. */
    val end: Float,
    /** What it covers on the page. */
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** It is a line of handwriting; a drawing, an image and a text box are not. */
    val isLine: Boolean,
) {
    fun movedBy(dy: Float) = RoomBlock(ids, end + dy, left, top + dy, right, bottom + dy, isLine)
}

/** What `NativeEngine.spreadPlan` found: the gap at [split] and the [blocks] below it, from top to bottom. */
internal class RoomPlan(
    val split: Float,
    /** The lower end of what stays; NaN = nothing is in the way. */
    val above: Float,
    /** The upper end of what moves. */
    val below: Float,
    /** The column that is pulled apart; NaN = up to the edge. */
    val left: Float,
    val right: Float,
    val blocks: List<RoomBlock>,
    /** The lower end of what moves and cannot go to another page, because a part of it stays above the gap: a slider without its graph is none. NaN = all of it can. */
    val kept: Float = Float.NaN,
) {
    val ids: LongArray get() = idsFrom(0)

    /** The elements of the blocks from the one at [from] on, those of the page's order. */
    fun idsFrom(from: Int): LongArray = blocks.subList(from, blocks.size).flatMap { it.ids.asList() }.toLongArray()

    /** The same after all of it was moved. */
    fun movedBy(dy: Float) = RoomPlan(split + dy, above, below + dy, left, right, blocks.map { it.movedBy(dy) }, kept + dy)

    companion object {
        /** The ids of one block, by the lower ends that the engine has written behind the header of [out]; from top to bottom. */
        fun blocksOf(ids: LongArray, out: FloatArray): List<Pair<Float, LongArray>> =
            ids.indices.groupBy { out[NativeEngine.SPREAD_HEADER + it] }.entries.sortedBy { it.key }
                .map { (end, at) -> end to LongArray(at.size) { ids[at[it]] } }
    }
}

/** What a pull does with the lines below the gap of [plan] on [paper]. */
internal class RoomPull(val paper: RoomPaper, val plan: RoomPlan) {
    /** The way there is: [up] is 0 or less, [down] 0 or more, both whole lines on paper with lines. */
    val up: Float = paper.up(plan.above, plan.below)
    val down: Float = paper.down(plan.split, plan.kept)

    /**
     * Where the lines are shown when the finger has pulled them by [pull]. Without lines on the
     * paper exactly there. Otherwise they rest around every printed line and are a little faster
     * than the finger in between: never a jump, and never more than a quarter of a line beside it.
     */
    fun shown(pull: Float): Float {
        val p = pull.coerceIn(up, down)
        val s = paper.step
        if (s == 0f) return p
        val n = (p / s).roundToInt()
        val d = p / s - n
        val out = abs(d) - REST
        return (n + if (out <= 0f) 0f else sign(d) * out * 2) * s
    }

    /** Whether they move when the finger moves on: not while they rest on a line, and not at either end of the way. */
    fun moves(pull: Float): Boolean = pull > up && pull < down && restsOn(pull) == BETWEEN

    /** Where they come to rest when they are let go now: on a line, without lines where they are; 0 when nothing would change. */
    fun kept(pull: Float): Float {
        val p = pull.coerceIn(up, down)
        val s = paper.step
        return if (s != 0f) (p / s).roundToInt() * s else if (amount(p) == 0) 0f else p
    }

    /** What is said about it: lines, squares or tenths of a centimetre, less than 0 when room is closed. */
    fun amount(pull: Float): Int {
        val p = pull.coerceIn(up, down)
        val s = paper.step
        val n = if (s == 0f) 0 else (p / s).roundToInt()
        return if (paper.unit != RoomUnit.CENTIMETRES) n else ((if (s == 0f) p else n * s) / RoomPaper.PT_PER_CM * 10).roundToInt()
    }

    /** The line they rest on, or [BETWEEN]. */
    fun restsOn(pull: Float): Int {
        val s = paper.step
        if (s == 0f) return BETWEEN
        val u = pull.coerceIn(up, down) / s
        return if (abs(u - u.roundToInt()) <= REST) u.roundToInt() else BETWEEN
    }

    /**
     * The first of the blocks that is no longer on the page when they are let go now; it goes to a
     * new page with everything below it. The number of blocks when all of them stay.
     */
    fun firstGoing(pull: Float): Int {
        val by = kept(pull)
        for (i in plan.blocks.indices) if (!paper.holds(plan.blocks[i].end, by)) return i
        return plan.blocks.size
    }

    /** How many blocks leave the page when they are let go now. */
    fun going(pull: Float): Int = plan.blocks.size - firstGoing(pull)

    /** By how much the blocks from the one at [from] on lie higher on the new page than on this one. */
    fun rise(from: Int): Float {
        val goes = plan.blocks.subList(from, plan.blocks.size)
        return if (goes.isEmpty()) 0f else paper.rise(goes.first().end, goes.minOf { it.top })
    }

    /** Whether only lines of handwriting are among the blocks from the one at [from] on. */
    fun onlyLines(from: Int): Boolean = (from until plan.blocks.size).all { plan.blocks[it].isLine }

    /** The same after the blocks were moved by [dy] and stand there. */
    fun movedBy(dy: Float) = RoomPull(paper, plan.movedBy(dy))

    companion object {
        const val BETWEEN = Int.MIN_VALUE

        /** How much of a line around each printed line belongs to that line. */
        const val REST = 0.25f
    }
}

/**
 * Says what the hand feels during one pull of [pull], one tick for one movement: the lines have
 * arrived on a printed line ([Tick.SNAP]), let go now the first of them would go to a new page
 * ([Tick.THRESHOLD]), it cannot be closed any further ([Tick.REJECT]).
 */
internal class RoomFeel(private val pull: RoomPull) {
    private var line = 0
    private var leaves = false
    private var meets = false

    /** The finger has pulled by [to] now. */
    fun moved(to: Float): Tick? {
        val step = pull.paper.step
        // the finger goes on, the lines do not
        val touches = to < pull.up - (if (step == 0f) 1f else step * RoomPull.REST)
        val met = touches && !meets
        if (touches) meets = true else if (to >= pull.up + (if (step == 0f) RoomPaper.KEEP else 0f)) meets = false
        val going = pull.going(to) > 0
        val left = going && !leaves
        leaves = going
        val on = pull.restsOn(to)
        val arrived = on != RoomPull.BETWEEN && on != line
        if (arrived) line = on
        return when {
            met -> Tick.REJECT
            left -> Tick.THRESHOLD
            arrived -> Tick.SNAP
            else -> null
        }
    }
}

/** What is said about a pull. */
internal class RoomWords(private val res: Resources) {
    /** "+2 Zeilen", "−1 Kästchen", "+1,5 cm" for an [amount] of [RoomPull.amount]. */
    fun amount(unit: RoomUnit, amount: Int): String {
        val value = if (unit == RoomUnit.CENTIMETRES) {
            measureNumber(amount / 10.0, 1, always = 1, locale = res.configuration.locales[0])
        } else {
            measureNumber(amount.toDouble(), 0)
        }
        val signed = if (amount > 0) "+$value" else value
        return when (unit) {
            RoomUnit.LINES -> res.getQuantityString(R.plurals.room_lines, abs(amount), signed)
            RoomUnit.SQUARES -> res.getQuantityString(R.plurals.room_squares, abs(amount), signed)
            RoomUnit.CENTIMETRES -> res.getString(R.string.room_centimetres, signed)
        }
    }

    /**
     * "2 Zeilen auf neue Seite" for [count] blocks, or "2 Teile …" when they are not [onlyLines].
     * Behind an amount in lines "2 auf neue Seite" is enough.
     */
    fun going(unit: RoomUnit, count: Int, onlyLines: Boolean): String = when {
        !onlyLines -> res.getQuantityString(R.plurals.room_parts_to_new_page, count, count)
        unit == RoomUnit.LINES -> res.getString(R.string.room_to_new_page, count)
        else -> res.getQuantityString(R.plurals.room_lines_to_new_page, count, count)
    }

    /** "2 Zeilen auf Seite 8". */
    fun moved(count: Int, onlyLines: Boolean, page: Int): String =
        res.getQuantityString(if (onlyLines) R.plurals.room_lines_on_page else R.plurals.room_parts_on_page, count, count, page)
}
