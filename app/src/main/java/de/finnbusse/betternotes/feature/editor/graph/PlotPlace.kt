package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.FreeArea
import de.finnbusse.betternotes.feature.editor.canvas.FreePlace
import de.finnbusse.betternotes.feature.editor.canvas.InkMap
import de.finnbusse.betternotes.feature.editor.canvas.PageHandle
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Where new axes come to lie: with one tap, where they cover the least ink, on a crossing of the
// printed lines. PlotPlace.look puts the question together on the main thread and has it answered
// by a worker; the answer goes into the session before GraphBuilder.start shows it, and when the
// page has to go somewhere else for it, PageGlide takes it there.

/** Where a page lies on the canvas: [scale] px per pt, its top left corner at ([left], [top]) px. */
internal data class PageView(val scale: Float, val left: Float, val top: Float)

/**
 * What is there when axes are to come; px of the canvas.
 *
 * @property window all of the canvas
 * @property view where the page lies in it now
 * @property pageWidth its size in pt, 0 for a board
 * @property taken the pills at the top, the toolbar, the card at the place where it is going to be
 * @property isPhone the page always goes to the axes, and they become as wide as the window
 */
internal class PlotRoom(
    val window: Rect,
    val view: PageView,
    val pageWidth: Float,
    val pageHeight: Float,
    val taken: List<Rect>,
    val density: Float,
    val isPhone: Boolean,
) {
    val gap: Float get() = FreeArea.GAP_DP * density

    /** The part of the page in view. */
    val page: Rect
        get() {
            if (pageWidth <= 0f) return window
            return window.intersect(Rect(view.left, view.top, view.left + pageWidth * view.scale, view.top + pageHeight * view.scale))
        }
}

/**
 * The answer: the origin in page pt and how far the axes reach.
 *
 * @property view where the page has to go so that all of it is seen; null when it can stay
 */
internal class PlotSpot(val originX: Float, val originY: Float, val range: GraphRange, val view: PageView?)

internal object PlotPlace {
    /** The largest one that fits is taken; they shrink on all sides alike. */
    val RANGES = listOf(GraphRange(-5, 5, -4, 4), GraphRange(-4, 4, -3, 3), GraphRange(-3, 3, -2, 2))

    /** On a phone the centres of the handles are this far from the edges of the window, where the gestures of the system begin. */
    const val PHONE_EDGE_DP = 32f

    /** How far axes with names and handles reach from their origin, in px: to the left, to the top, to the right, to the bottom. */
    private class Reach(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = left + right
        val height get() = top + bottom
    }

    private fun reach(range: GraphRange, tickX: Float, tickY: Float, density: Float, scale: Float): Reach {
        val a = PlotArea.of(0f, 0f, tickX, tickY, range)
        val h = PlotGuest.roomOfHandles(tickX, tickY, density, scale)
        return Reach(-a.left * scale + h[0], -a.top * scale + h[1], a.right * scale + h[2], a.bottom * scale + h[3])
    }

    /** Any thread but the main one, once per tap. The [map] has all that should not be covered. */
    fun find(room: PlotRoom, map: InkMap, grid: PrintedGrid, tickX: Float, tickY: Float): PlotSpot {
        val v = room.view
        val closest = FreePlace.CLOSEST_CELLS * map.cell
        fun spot(x: Float, y: Float, range: GraphRange, view: PageView?) = PlotSpot((x - v.left) / v.scale, (y - v.top) / v.scale, range, view)

        if (!room.isPhone) {
            val place = inside(room, tickX, tickY, v.scale)
            val free = FreePlace(map, FreeArea(place, room.taken, room.gap))
            val crossings = grid.crossings(v.left, v.top, v.scale, place, closest)
            for (range in RANGES) {
                val r = reach(range, tickX, tickY, room.density, v.scale)
                val found = free.forRect(crossings, r.left, r.top, r.right, r.bottom)
                if (found.fits) return spot(found.x, found.y, range, view = null)
            }
        }

        // The page moves. It takes the axes to a part of the window that is large enough for them.
        var best = RANGES.last()
        var where = place(room, best, tickX, tickY)
        for (range in RANGES) {
            val there = place(room, range, tickX, tickY)
            if (there.scale < v.scale && range != RANGES.last() && !room.isPhone) continue
            best = range
            where = there
            break
        }
        // On the page they lie where the least ink is, no matter what of the chrome is above it now.
        val seen = inside(room, tickX, tickY, v.scale)
        val now = reach(best, tickX, tickY, room.density, v.scale)
        val crossings = grid.crossings(v.left, v.top, v.scale, seen, closest)
        val free = FreePlace(map, FreeArea(seen, emptyList(), 0f)).forRect(crossings, now.left, now.top, now.right, now.bottom)
        // where only a strip of the page is in view, they may reach beyond that, but not beyond the page
        val edge = PlotGuest.EDGE_PT
        val board = room.pageWidth <= 0f
        val area = PlotArea.of(0f, 0f, tickX, tickY, best)
        val foundX = if (board) free.x else onLine(free.x, crossings.x0, crossings.dx, v.left + (edge - area.left) * v.scale, v.left + (room.pageWidth - edge - area.right) * v.scale)
        val foundY = if (board) free.y else onLine(free.y, crossings.y0, crossings.dy, v.top + (edge - area.top) * v.scale, v.top + (room.pageHeight - edge - area.bottom) * v.scale)
        val origin = spot(foundX, foundY, best, view = null)
        val then = reach(best, tickX, tickY, room.density, where.scale)
        // as little as possible on a tablet, to the middle on a phone
        val x = if (room.isPhone) where.area.center.x + (then.left - then.right) / 2 else foundX.within(where.area.left + then.left, where.area.right - then.right)
        val y = if (room.isPhone) where.area.center.y + (then.top - then.bottom) / 2 else foundY.within(where.area.top + then.top, where.area.bottom - then.bottom)
        return PlotSpot(origin.originX, origin.originY, best, PageView(where.scale, x - origin.originX * where.scale, y - origin.originY * where.scale))
    }

    private fun Float.within(low: Float, high: Float) = if (low > high) (low + high) / 2 else coerceIn(low, high)

    /** The line `first + i * step` nearest to [at] between [low] and [high]; [at] itself where there is no room. */
    private fun onLine(at: Float, first: Float, step: Float, low: Float, high: Float): Float {
        if (low > high) return at
        val line = first + step * ((at.coerceIn(low, high) - first) / step).roundToInt()
        return if (line < low - ROUNDING) line + step else if (line > high + ROUNDING) line - step else line
    }

    /** The part of the page in view where the axes with their handles may lie, so that the axes end 8 mm before its edges. */
    private fun inside(room: PlotRoom, tickX: Float, tickY: Float, scale: Float): Rect {
        val seen = room.page
        if (room.pageWidth <= 0f) return seen
        val h = PlotGuest.roomOfHandles(tickX, tickY, room.density, scale)
        val edge = PlotGuest.EDGE_PT * scale
        val v = room.view
        return seen.intersect(
            Rect(
                v.left + max(0f, edge - h[0]), v.top + max(0f, edge - h[1]),
                v.left + room.pageWidth * scale - max(0f, edge - h[2]), v.top + room.pageHeight * scale - max(0f, edge - h[3]),
            ),
        )
    }

    /** A free part of the window, and the scale at which axes fit into it. */
    private class Place(val area: Rect, val scale: Float)

    private fun place(room: PlotRoom, range: GraphRange, tickX: Float, tickY: Float): Place {
        val d = room.density
        // the parts of the reach that grow with the page, and those that do not
        val one = reach(range, tickX, tickY, d, 1f)
        val two = reach(range, tickX, tickY, d, 2f)
        val wide = two.width - one.width
        val high = two.height - one.height
        val window = if (!room.isPhone) room.window else {
            // the centres of the handles are at the edge of it, not their rings
            val side = PHONE_EDGE_DP * d - (PageHandle.REST_DP + PageHandle.RING_DP) * d
            Rect(room.window.left + side, room.window.top, room.window.right - side, room.window.bottom)
        }
        fun scale(area: Rect) = min((area.width - (one.width - wide)) / wide, (area.height - (one.height - high)) / high)
        val most = if (room.isPhone) scale(Rect(window.left, 0f, window.right, Float.MAX_VALUE)) else room.view.scale
        val area = largest(window, room.taken.map { it.inflate(room.gap) }) { min(scale(it), most) }
        return Place(area, min(scale(area), most).coerceAtLeast(LEAST_SCALE * d))
    }

    /** The part of [window] without the [blocked] ones that is worth the most; of those that are worth the same, the largest. */
    private fun largest(window: Rect, blocked: List<Rect>, worth: (Rect) -> Float): Rect {
        val xs = (blocked.flatMap { listOf(it.left, it.right) } + window.left + window.right).filter { it in window.left..window.right }.distinct().sorted()
        val ys = (blocked.flatMap { listOf(it.top, it.bottom) } + window.top + window.bottom).filter { it in window.top..window.bottom }.distinct().sorted()
        var best = window
        var most = Float.NEGATIVE_INFINITY
        for (l in xs) for (r in xs) for (t in ys) for (b in ys) {
            if (l >= r || t >= b) continue
            val area = Rect(l, t, r, b)
            if (blocked.any { it.left < r && it.right > l && it.top < b && it.bottom > t }) continue
            val w = worth(area)
            if (w > most || w == most && area.width * area.height > best.width * best.height) {
                most = w
                best = area
            }
        }
        return best
    }

    private const val ROUNDING = 0.01f

    /** px per pt and dp: smaller than this nothing of a graph can be read. */
    private const val LEAST_SCALE = 0.2f

    /**
     * The place for new axes on the page [pageId] of [c], with 1 cm for each unit. Null when the page
     * is not open. Main thread; the work is done elsewhere.
     *
     * @param taken as in [PlotRoom]
     * @param grid the lines of its paper
     */
    suspend fun look(c: CanvasEditorController, pageId: String, taken: List<Rect>, grid: PrintedGrid, tickX: Float, tickY: Float, isPhone: Boolean): PlotSpot? {
        val ps = c.slot(pageId) ?: return null
        val page = ps.engine ?: return null
        val vp = c.viewport
        val view = PageView(vp.scale, c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
        val room = PlotRoom(Rect(0f, 0f, vp.width.toFloat(), vp.height.toFloat()), view, ps.clipW, ps.clipH, taken, c.density, isPhone)
        val map = InkMap.of(vp.width, vp.height, c.density)
        c.refreshBoxes(ps)
        val boxes = ps.boxes.map { b -> Rect(b.bounds[0], b.bounds[1], b.bounds[2], b.bounds[3]) }
        return withContext(Dispatchers.Default) {
            map.addPage(page.handle, c.toPageX(ps, 0f), c.toPageY(ps, 0f), view.scale)
            for (b in boxes) {
                map.addBox(Rect(view.left + b.left * view.scale, view.top + b.top * view.scale, view.left + b.right * view.scale, view.top + b.bottom * view.scale))
            }
            find(room, map, grid, tickX, tickY)
        }
    }
}

/**
 * Takes the page [pageId] to where all of new axes is seen, with the spring of all moves of the
 * page, and back again when the card closes, unless somebody has moved it in between. Main thread.
 */
internal class PageGlide(private val c: CanvasEditorController, private val pageId: String) {
    private var before: PageView? = null
    private var there: PageView? = null

    private fun now(): PageView? = c.slot(pageId)?.let { PageView(c.viewport.scale, c.toScreenX(it, 0f), c.toScreenY(it, 0f)) }

    /** The page glides until it lies at [view], as near as it can be scrolled. */
    fun to(view: PageView, animate: Boolean) {
        val from = now() ?: return
        there = move(view, animate)
        before = from
    }

    /** The page glides back to where it was before [to]. It stays where it is when somebody has moved it since. */
    fun back(animate: Boolean) {
        val to = before ?: return
        val at = there
        before = null
        there = null
        val now = now() ?: return
        // still on its way counts as not moved: a hand on the page ends the glide
        if (at == null || !(c.animator.isRunning || now.isNear(at))) return
        move(to, animate)
    }

    private fun PageView.isNear(o: PageView) =
        abs(scale / o.scale - 1f) < SAME_SCALE && abs(left - o.left) < SAME_PX && abs(top - o.top) < SAME_PX

    /** What it comes to in the end. */
    private fun move(view: PageView, animate: Boolean): PageView? {
        val ps = c.slot(pageId) ?: return null
        val vp = c.viewport
        val s = vp.clampScale(view.scale)
        val range = FloatArray(2)
        vp.txRange(s, range)
        val tx = (view.left - c.pageLeft(ps) * s).coerceIn(range[0], range[1])
        vp.tyRange(s, range)
        val ty = (view.top - c.pageTop(ps) * s).coerceIn(range[0], range[1])
        val x = vp.focusX
        val y = vp.focusY
        if (animate) {
            c.animator.animateTo(s, (x - tx) / s, (y - ty) / s, x, y)
            c.requestFrame()
        } else {
            c.animator.stop()
            vp.place(s, (x - tx) / s, (y - ty) / s, x, y)
            c.onViewportChanged()
            c.onViewportSettled()
        }
        return PageView(s, tx + c.pageLeft(ps) * s, ty + c.pageTop(ps) * s)
    }

    private companion object {
        const val SAME_SCALE = 0.005f
        const val SAME_PX = 2f
    }
}
