package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.FreeArea
import de.finnbusse.betternotes.feature.editor.canvas.FreePlace
import de.finnbusse.betternotes.feature.editor.canvas.InkMap
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.editor.canvas.viewOf
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Where new axes come to lie: with one tap, below what is written, flush with it, on a crossing of the
// printed lines and on no ink. PlotPlace.look puts the question together on the main thread and has it
// answered by a worker; the answer goes into the session before GraphBuilder.start shows it. How large
// they are seen, and where in the window, is another question: the page goes there with PageGlide.

/**
 * What is there when axes are to come; px of the canvas.
 *
 * @property window what is seen of the page: all of the canvas below the pills at the top
 * @property view where the page lies in it now
 * @property pageWidth its size in pt, 0 for a board
 */
internal class PlotRoom(val window: Rect, val view: PageView, val pageWidth: Float, val pageHeight: Float) {
    val isBoard: Boolean get() = pageWidth <= 0f

    /** All of the page, px of the canvas; of a board as much as one would look for a place in, a window on each side. */
    val whole: Rect
        get() {
            if (isBoard) return Rect(window.left - window.width, window.top - window.height, window.right + window.width, window.bottom + window.height)
            return Rect(view.left, view.top, view.left + pageWidth * view.scale, view.top + pageHeight * view.scale)
        }

    /** Where a place is looked for first: the page as far as it is in view, from one side to the other, because it can be pushed. */
    val first: Rect get() = if (isBoard) window else window.intersect(whole).let { Rect(whole.left, it.top, whole.right, it.bottom) }
}

/**
 * The answer: the origin in page pt and how far the axes reach.
 *
 * @property isFree they cover nothing there
 */
internal class PlotSpot(val originX: Float, val originY: Float, val range: GraphRange, val isFree: Boolean)

internal object PlotPlace {
    /** The largest one that covers nothing is taken; they shrink on all sides alike. */
    val RANGES = listOf(GraphRange(-5, 5, -4, 4), GraphRange(-4, 4, -3, 3), GraphRange(-3, 3, -2, 2))

    /** What stays free around axes, in pt: their names, and somewhere to write on. */
    private const val AROUND = 11.22f

    /** Where nothing is written that they could be flush with: as far left as a slider beside them needs it. */
    private const val SLIDER_BESIDE = 6 * CENTIMETRE + 65f

    /** How far axes with their names reach from their origin at one px per pt: to the left, to the top, to the right, to the bottom. */
    private class Reach(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private fun reach(range: GraphRange, tickX: Float, tickY: Float, scale: Float): Reach {
        val a = PlotArea.of(0f, 0f, tickX, tickY, range)
        return Reach((AROUND - a.left) * scale, (AROUND - a.top) * scale, (a.right + AROUND) * scale, (a.bottom + AROUND) * scale)
    }

    /**
     * The place for new axes on [PlotRoom.first]; the [map] has all of it that should not be covered. They
     * are as large as they can be, wherever they cover the least. Any thread but the main one, once per tap.
     */
    fun find(room: PlotRoom, map: InkMap, grid: PrintedGrid, tickX: Float, tickY: Float): PlotSpot {
        val v = room.view
        val range = RANGES.first()
        val area = PlotArea.of(0f, 0f, tickX, tickY, range)
        val seen = inside(room, room.first)
        val crossings = grid.crossings(v.left, v.top, v.scale, seen, FreePlace.CLOSEST_CELLS * map.cell)
        val r = reach(range, tickX, tickY, v.scale)
        val spot = FreePlace(map, FreeArea(seen, emptyList(), 0f), near(room, area)).forRect(crossings, r.left, r.top, r.right, r.bottom, begin = -area.left * v.scale)
        if (room.isBoard) return PlotSpot((spot.x - v.left) / v.scale, (spot.y - v.top) / v.scale, range, spot.isFree)
        // where only a strip of the page is in view they may reach beyond that, but not beyond the page
        val edge = PlotGuest.EDGE_PT
        val x = onLine(spot.x, crossings.x0, crossings.dx, v.left + (edge - area.left) * v.scale, v.left + (room.pageWidth - edge - area.right) * v.scale)
        val y = onLine(spot.y, crossings.y0, crossings.dy, v.top + (edge - area.top) * v.scale, v.top + (room.pageHeight - edge - area.bottom) * v.scale)
        return PlotSpot((x - v.left) / v.scale, (y - v.top) / v.scale, range, spot.isFree)
    }

    /**
     * Where they cover nothing on all of the page, of which [map] is: right below something that is written and flush
     * with it, as near as possible to what is in view, and further up only when there is no such place further
     * down; they become smaller before they cover something. Null when there is none. Any thread but the main one.
     */
    fun findOnPage(room: PlotRoom, map: InkMap, grid: PrintedGrid, tickX: Float, tickY: Float): PlotSpot? {
        val v = room.view
        val all = inside(room, room.whole)
        val below = Rect(all.left, max(all.top, room.window.top), all.right, all.bottom)
        for (range in RANGES) for (area in listOf(below, all)) {
            if (area.height <= 0f) continue
            val r = reach(range, tickX, tickY, v.scale)
            val crossings = grid.crossings(v.left, v.top, v.scale, area, FreePlace.CLOSEST_CELLS * map.cell)
            val axes = PlotArea.of(0f, 0f, tickX, tickY, range)
            val found = FreePlace(map, FreeArea(area, emptyList(), 0f), near(room, axes)).forRect(crossings, r.left, r.top, r.right, r.bottom, begin = -axes.left * v.scale)
            if (found.isFree) return PlotSpot((found.x - v.left) / v.scale, (found.y - v.top) / v.scale, range, isFree = true)
        }
        return null
    }

    /** So little of the page is in view, on a phone that lies, that axes on it would have to lie beside the task. */
    fun isStrip(room: PlotRoom, tickX: Float, tickY: Float): Boolean =
        !room.isBoard && reach(RANGES.first(), tickX, tickY, room.view.scale).run { top + bottom } > inside(room, room.first).height

    /**
     * For a page of which only a strip is in view: right below what is written there, as far down as that
     * goes, and flush with it. [map] is of all of the page. Beside it only where that is full, and null
     * where they would cover something everywhere. Any thread but the main one.
     */
    fun findBelow(room: PlotRoom, map: InkMap, grid: PrintedGrid, tickX: Float, tickY: Float): PlotSpot? {
        val v = room.view
        val all = inside(room, room.whole)
        val below = Rect(all.left, max(all.top, room.window.top), all.right, all.bottom)
        if (below.height <= 0f) return null
        val range = RANGES.first()
        val area = PlotArea.of(0f, 0f, tickX, tickY, range)
        val r = reach(range, tickX, tickY, v.scale)
        val crossings = grid.crossings(v.left, v.top, v.scale, below, FreePlace.CLOSEST_CELLS * map.cell)
        val found = FreePlace(map, FreeArea(below, emptyList(), 0f), near(room, area)).forRect(crossings, r.left, r.top, r.right, r.bottom, begin = -area.left * v.scale)
        return if (found.isFree) PlotSpot((found.x - v.left) / v.scale, (found.y - v.top) / v.scale, range, isFree = true) else null
    }

    /** Where the middle of axes that reach as far as [area] is best when nothing says otherwise: in what is in view, with room for a slider beside them. */
    private fun near(room: PlotRoom, area: PlotArea): Offset {
        val v = room.view
        if (room.isBoard) return room.window.center
        val right = room.pageWidth - PlotGuest.EDGE_PT - SLIDER_BESIDE - area.right
        val left = PlotGuest.EDGE_PT - area.left
        val origin = max(left, min(right, room.pageWidth / 2))
        return Offset(v.left + (origin + (area.left + area.right) / 2) * v.scale, room.window.intersect(room.whole).center.y)
    }

    /** The line `first + i * step` nearest to [at] between [low] and [high]; [at] itself where there is no room. */
    private fun onLine(at: Float, first: Float, step: Float, low: Float, high: Float): Float {
        if (low > high) return at
        val line = first + step * ((at.coerceIn(low, high) - first) / step).roundToInt()
        return if (line < low - ROUNDING) line + step else if (line > high + ROUNDING) line - step else line
    }

    /** The part of [area] where axes with what is around them may lie, so that they end 8 mm before the edges of the page. */
    private fun inside(room: PlotRoom, area: Rect): Rect = if (room.isBoard) area else area.intersect(room.whole.deflate((PlotGuest.EDGE_PT - AROUND) * room.view.scale))

    private const val ROUNDING = 0.01f

    /**
     * The place for new axes on the page [ps] of [c], with a tick each centimetre, when the pills end at [barBottom] px and something
     * lies over the page from [bottom] on. Main thread; the work is done elsewhere.
     */
    suspend fun look(c: CanvasEditorController, ps: PageSlot, barBottom: Float, bottom: Float = c.viewport.height.toFloat()): PlotSpot {
        val width = c.viewport.width.toFloat()
        val height = c.viewport.height.toFloat()
        val room = PlotRoom(Rect(0f, barBottom.coerceAtMost(height / 2), width, bottom.coerceAtLeast(height / 2)), c.viewOf(ps), ps.clipW, ps.clipH)
        val lines = ps.printedLines
        val isStrip = isStrip(room, CENTIMETRE, CENTIMETRE)
        val whole = if (isStrip) c.inkInView(ps, of = PlotGuest::class.java, room.view, room.whole) else null
        if (whole != null) withContext(Dispatchers.Default) { findBelow(room, whole, lines, CENTIMETRE, CENTIMETRE) }?.let { return it }
        val map = c.inkInView(ps, of = PlotGuest::class.java, room.view, room.first)
        val spot = withContext(Dispatchers.Default) { find(room, map, lines, CENTIMETRE, CENTIMETRE) }
        if (spot.isFree) return spot
        val all = whole ?: c.inkInView(ps, of = PlotGuest::class.java, room.view, room.whole)
        return withContext(Dispatchers.Default) { findOnPage(room, all, lines, CENTIMETRE, CENTIMETRE) } ?: spot
    }
}
