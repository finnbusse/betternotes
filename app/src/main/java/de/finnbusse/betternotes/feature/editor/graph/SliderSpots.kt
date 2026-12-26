package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How much ink there is in a part of the page (pt); 0 for none. What is printed on a page of a PDF counts too. */
internal fun interface PageInk {
    fun under(area: Rect): Float
}

/**
 * The page on which sliders look for their places.
 *
 * @property width its size in pt, 0 for a board
 * @property grid its printed lines: a slider lies on one, where there are any
 * @property ink all that is on the page but the graph itself and its sliders
 */
internal class SliderPage(val width: Float, val height: Float, val grid: PrintedGrid, val ink: PageInk) {
    /** Whether [box] ends far enough from the edges of the page. */
    fun holds(box: Rect): Boolean =
        width <= 0f || box.left >= EDGE && box.top >= EDGE && box.right <= width - EDGE && box.bottom <= height - EDGE

    companion object {
        /** 6 mm: what lies nearer to the edge may not be printed. */
        const val EDGE = 17f
    }
}

/**
 * Where the sliders of a graph lie: right of it, or below it, in a column, each on a printed line and on
 * no ink. A place is that of the 0 mark, in pt of the page.
 */
internal object SliderSpots {
    /** What a slider takes beyond its first and its last tick, and above and below its line. */
    private const val LEFT = 7f
    private const val RIGHT = 5f
    private const val UP = 18.2f
    private const val DOWN = 16.9f

    /** So far from all ink. */
    private const val AROUND = 6f

    /** Right of the graph the first tick comes so far behind the name of the x axis, … */
    private const val BEHIND_NAME = 7.64f + 24f

    /** … and the first line about so far below the tip of the y axis. */
    private const val BELOW_TIP = 60f

    /** Below the graph the first line comes at least so far below its lowest ink; the numbers of the x axis can be that. */
    private const val BELOW_GRAPH = 45f
    private const val NUMBERS = 17f

    /** The box of a slider with its 0 mark at ([x], [y]). */
    fun box(line: SliderLine, x: Float = 0f, y: Float = 0f): Rect =
        Rect(x + line.from * CENTIMETRE - LEFT, y - UP, x + line.to * CENTIMETRE + RIGHT, y + DOWN)

    /**
     * A place for a new slider with the [line], or for one an axis has grown into.
     *
     * @param area the axes from tip to tip, with the origin at ([originX], [originY])
     * @param others the boxes of the sliders that have their places
     * @param isNarrow a phone: the graph is as wide as the window there, so they stand below it first
     */
    fun find(line: SliderLine, originX: Float, originY: Float, area: PlotArea, others: List<Rect>, page: SliderPage, isNarrow: Boolean): Offset {
        val beside = column(line, page, area.right + BEHIND_NAME, area.top + BELOW_TIP, isAtLeast = false)
        val below = column(line, page, area.left + PlotArea.TAIL_PT, max(area.bottom, originY + NUMBERS) + BELOW_GRAPH, isAtLeast = true)
        for (places in if (isNarrow) listOf(below, beside) else listOf(beside, below)) {
            places.firstOrNull { isFree(box(line, it.x, it.y), others, page) }?.let { return it }
        }
        return leastInk(line, area, others, page, AROUND) ?: leastInk(line, area, others, page, 0f) ?: below.first()
    }

    /** Nothing lies in [box] or near to it, and it ends before the edge of the page. */
    fun isFree(box: Rect, others: List<Rect>, page: SliderPage): Boolean {
        val around = box.inflate(AROUND)
        return page.holds(box) && others.none { it.overlaps(around) } && page.ink.under(around) == 0f
    }

    /** Whether the slider at ([x], [y]) is in the way of axes that have grown to [area], or they in its. */
    fun isInTheWay(line: SliderLine, x: Float, y: Float, area: PlotArea): Boolean =
        box(line, x, y).overlaps(Rect(area.left, area.top, area.right + BEHIND_NAME - LEFT - 1f, area.bottom))

    /** Whether the line of a slider at ([x], [y]) can go from [now] to [next]: what it gains has to be free. */
    fun hasRoom(now: SliderLine, next: SliderLine, x: Float, y: Float, area: PlotArea, others: List<Rect>, page: SliderPage): Boolean {
        val old = box(now, x, y)
        val new = box(next, x, y)
        val graph = Rect(area.left, area.top, area.right, area.bottom)
        fun isFree(gain: Rect) = gain.isEmpty || others.none { it.overlaps(gain) } && !graph.overlaps(gain) && page.ink.under(gain) == 0f
        // around what there was already something may lie: it was there before
        return page.holds(new) && isFree(Rect(new.left - AROUND, new.top, old.left, new.bottom)) && isFree(Rect(old.right, new.top, new.right + AROUND, new.bottom))
    }

    /**
     * Where a slider comes to lie that a finger takes to ([x], [y]): on a printed line, and with its first
     * tick below that of another slider, when it is not farther than [reach] from there.
     */
    fun caught(line: SliderLine, x: Float, y: Float, others: List<Rect>, grid: PrintedGrid, reach: Float): Offset {
        val lineY = nearest(y, grid.y0, grid.dy)
        val lefts = others.map { it.left + LEFT - line.from * CENTIMETRE } + if (grid.printedX) listOf(nearest(x, grid.x0, grid.dx)) else emptyList()
        val lineX = lefts.minByOrNull { abs(it - x) }
        return Offset(if (lineX != null && abs(lineX - x) <= reach) lineX else x, if (grid.printedY && abs(lineY - y) <= reach) lineY else y)
    }

    /**
     * The places below each other with the first tick at [left] and the first line at [top], in pt.
     *
     * @param isAtLeast the first line does not lie higher than [top]
     */
    private fun column(line: SliderLine, page: SliderPage, left: Float, top: Float, isAtLeast: Boolean): List<Offset> {
        val g = page.grid
        val zero = left - line.from * CENTIMETRE
        val x = if (g.printedX) nearest(zero, g.x0, g.dx) else zero
        val y = when {
            !g.printedY -> top
            isAtLeast && !g.printedX -> g.y0 + ceil((top - g.y0) / g.dy) * g.dy
            else -> nearest(top, g.y0, g.dy)
        }
        val height = if (page.height > 0f) page.height else y + BOARD
        return List(max(1, ((height - y) / g.dy).toInt())) { Offset(x, y + it * g.dy) }
    }

    /**
     * The place on the page with the least under it, [apart] from the other sliders of the graph; of those with the
     * same, the one nearest to the graph and to one of these sliders, level with that or right below it, and of those
     * the one that begins where the x axis does. Where no lines are printed the others say which places are level.
     */
    private fun leastInk(line: SliderLine, area: PlotArea, others: List<Rect>, page: SliderPage, apart: Float): Offset? {
        if (page.width <= 0f) return null
        val g = page.grid
        val graph = Rect(area.left, area.top, area.right, area.bottom)
        var best: Offset? = null
        var least = Float.MAX_VALUE
        var nearest = Float.MAX_VALUE
        var beside = Float.MAX_VALUE
        val rows = List(((page.height - g.y0) / g.dy).toInt() + 1) { g.y0 + it * g.dy } + if (g.printedY) emptyList() else others.map { it.top + UP }
        for (y in rows) {
            var x = g.x0
            while (x < page.width) {
                val box = box(line, x, y)
                if (page.holds(box) && !graph.overlaps(box) && box.inflate(apart).let { around -> others.none { it.overlaps(around) } }) {
                    val ink = page.ink.under(box)
                    val away = away(box, graph) + (others.minOfOrNull { away(box, it) + 2 * min(abs(box.left - it.left), abs(box.top - it.top)) } ?: 0f)
                    val left = abs(x + line.from * CENTIMETRE - area.left - PlotArea.TAIL_PT)
                    if (ink < least || ink == least && (away < nearest || away == nearest && left < beside)) {
                        least = ink
                        nearest = away
                        beside = left
                        best = Offset(x, y)
                    }
                }
                x += g.dx
            }
        }
        return best
    }

    /** How far apart two boxes are. */
    private fun away(a: Rect, b: Rect): Float = hypot(max(0f, max(b.left - a.right, a.left - b.right)), max(0f, max(b.top - a.bottom, a.top - b.bottom)))

    private fun nearest(at: Float, first: Float, step: Float) = first + ((at - first) / step).roundToInt() * step

    /** So far down a place is looked for on a board, which has no end. */
    private const val BOARD = 1000f
}
