package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.FreeArea
import de.finnbusse.betternotes.feature.editor.canvas.FreePlace
import de.finnbusse.betternotes.feature.editor.canvas.InkMap
import de.finnbusse.betternotes.feature.editor.canvas.PageHandle
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.PrintedGrid
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import de.finnbusse.betternotes.feature.editor.canvas.nearest
import de.finnbusse.betternotes.feature.editor.canvas.printedLines
import de.finnbusse.betternotes.feature.editor.canvas.takeTo
import de.finnbusse.betternotes.feature.editor.canvas.viewOf
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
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
            return window.intersect(whole)
        }

    /** All of the page, px of the canvas; of a board as much as one would look for a place in, a window on each side. */
    val whole: Rect
        get() {
            if (pageWidth <= 0f) return Rect(window.left - window.width, window.top - window.height, window.right + window.width, window.bottom + window.height)
            return Rect(view.left, view.top, view.left + pageWidth * view.scale, view.top + pageHeight * view.scale)
        }

    /** Where a place is looked for first: the [page] in view, on a phone, where it goes sideways for them anyway, as wide as it is. */
    val first: Rect get() = if (isPhone) page.let { Rect(whole.left, it.top, whole.right, it.bottom) } else page
}

/**
 * The answer: the origin in page pt and how far the axes reach.
 *
 * @property view where the page has to go so that all of it is seen; null when it can stay
 * @property isFree they cover nothing there
 */
internal class PlotSpot(val originX: Float, val originY: Float, val range: GraphRange, val view: PageView?, val isFree: Boolean)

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

    /**
     * The place for new axes on [PlotRoom.first]; the [map] has all of it that should not be covered.
     * The page stays where they fit beside everything, and they become smaller before they cover
     * something. Any thread but the main one, once per tap.
     */
    fun find(room: PlotRoom, map: InkMap, grid: PrintedGrid, tickX: Float, tickY: Float): PlotSpot {
        val v = room.view
        val closest = FreePlace.CLOSEST_CELLS * map.cell
        val seen = inside(room, room.first, tickX, tickY)
        val crossings = grid.crossings(v.left, v.top, v.scale, seen, closest)
        var covering: PlotSpot? = null
        if (!room.isPhone) {
            val free = FreePlace(map, FreeArea(seen, room.taken, room.gap))
            for (range in RANGES) {
                val r = reach(range, tickX, tickY, room.density, v.scale)
                val found = free.forRect(crossings, r.left, r.top, r.right, r.bottom)
                if (!found.fits || !found.isFree && covering != null) continue
                val spot = PlotSpot((found.x - v.left) / v.scale, (found.y - v.top) / v.scale, range, view = null, found.isFree)
                if (spot.isFree) return spot
                covering = spot
            }
        }

        // The page moves. It takes the axes to a part of the window that is large enough for them, and
        // on the page they lie where the least ink is, no matter what of the chrome is above it now.
        val best = moving(room, tickX, tickY).first()
        val now = reach(best, tickX, tickY, room.density, v.scale)
        val area = PlotArea.of(0f, 0f, tickX, tickY, best)
        // on a phone, below the task and flush with it: that way it stays in view
        val begin = if (room.isPhone) -area.left * v.scale else Float.NaN
        val free = FreePlace(map, FreeArea(within(room, seen, best, tickX, tickY), emptyList(), 0f), near = room.page.center.takeIf { room.isPhone })
            .forRect(crossings, now.left, now.top, now.right, now.bottom, begin)
        if (covering != null && !free.isFree) return covering
        // where only a strip of the page is in view, they may reach beyond that, but not beyond the page
        val edge = PlotGuest.EDGE_PT
        val board = room.pageWidth <= 0f
        val foundX = if (board) free.x else onLine(free.x, crossings.x0, crossings.dx, v.left + (edge - area.left) * v.scale, v.left + (room.pageWidth - edge - area.right) * v.scale)
        val foundY = if (board) free.y else onLine(free.y, crossings.y0, crossings.dy, v.top + (edge - area.top) * v.scale, v.top + (room.pageHeight - edge - area.bottom) * v.scale)
        return moved(room, best, foundX, foundY, tickX, tickY, free.isFree)
    }

    /**
     * Where they cover nothing on all of the page, of which [map] is: as near as possible to what is in
     * view, and further up only when there is no such place further down. Null when there is none. Any
     * thread but the main one.
     */
    fun findOnPage(room: PlotRoom, map: InkMap, grid: PrintedGrid, tickX: Float, tickY: Float): PlotSpot? {
        val v = room.view
        val all = inside(room, room.whole, tickX, tickY)
        val below = Rect(all.left, max(all.top, room.window.top), all.right, all.bottom)
        for (range in moving(room, tickX, tickY)) for (area in listOf(below, all)) {
            if (area.height <= 0f) continue
            val r = reach(range, tickX, tickY, room.density, v.scale)
            val crossings = grid.crossings(v.left, v.top, v.scale, area, FreePlace.CLOSEST_CELLS * map.cell)
            val found = FreePlace(map, FreeArea(within(room, area, range, tickX, tickY), emptyList(), 0f), near = room.window.center).forRect(crossings, r.left, r.top, r.right, r.bottom)
            if (found.isFree) return moved(room, range, found.x, found.y, tickX, tickY, isFree = true)
        }
        return null
    }

    /** Those that are seen as large as the page is now when it moves; on a phone the page takes another size for them. The smallest one is always there. */
    private fun moving(room: PlotRoom, tickX: Float, tickY: Float) =
        RANGES.dropWhile { !room.isPhone && it != RANGES.last() && place(room, it, tickX, tickY).scale < room.view.scale }

    /** Axes with their origin at ([x], [y]) px, to which the page goes. */
    private fun moved(room: PlotRoom, range: GraphRange, x: Float, y: Float, tickX: Float, tickY: Float, isFree: Boolean): PlotSpot {
        val originX = (x - room.view.left) / room.view.scale
        val originY = (y - room.view.top) / room.view.scale
        return PlotSpot(originX, originY, range, viewIn(room, place(room, range, tickX, tickY), range, originX, originY, tickX, tickY), isFree)
    }

    /**
     * Where the page has to go so that all of axes that are there already is seen; null when it can
     * stay. In a window that is [new] a phone shows them as wide as that. Main thread.
     */
    fun viewOf(room: PlotRoom, session: GraphSession, new: Boolean = false): PageView? {
        if (!(new && room.isPhone) && isClear(room, session)) return null
        return viewIn(room, place(room, session.range, session.tickX, session.tickY), session.range, session.originX, session.originY, session.tickX, session.tickY)
    }

    /** Nothing lies on the axes of [session], as far as they reach or as far as [range] says, and their handles, or too near to them, and all of them is in the window. */
    fun isClear(room: PlotRoom, session: GraphSession, range: GraphRange = session.range): Boolean {
        val v = room.view
        val r = reach(range, session.tickX, session.tickY, room.density, v.scale)
        val x = v.left + session.originX * v.scale
        val y = v.top + session.originY * v.scale
        val all = Rect(x - r.left + ROUNDING, y - r.top + ROUNDING, x + r.right - ROUNDING, y + r.bottom - ROUNDING)
        val w = room.window
        return all.left >= w.left && all.top >= w.top && all.right <= w.right && all.bottom <= w.bottom &&
            room.taken.none { it.inflate(room.gap).overlaps(all) }
    }

    /** Takes axes with their origin at ([originX], [originY]) pt to [where]: as little as possible on a tablet, to its middle on a phone. */
    private fun viewIn(room: PlotRoom, where: Place, range: GraphRange, originX: Float, originY: Float, tickX: Float, tickY: Float): PageView {
        val v = room.view
        val r = reach(range, tickX, tickY, room.density, where.scale)
        val area = where.area
        val x = if (room.isPhone) area.center.x + (r.left - r.right) / 2 else (v.left + originX * v.scale).within(area.left + r.left, area.right - r.right)
        val y = if (room.isPhone) area.center.y + (r.top - r.bottom) / 2 else (v.top + originY * v.scale).within(area.top + r.top, area.bottom - r.bottom)
        return PageView(where.scale, x - originX * where.scale, y - originY * where.scale)
    }

    private fun Float.within(low: Float, high: Float) = if (low > high) (low + high) / 2 else coerceIn(low, high)

    /** The line `first + i * step` nearest to [at] between [low] and [high]; [at] itself where there is no room. */
    private fun onLine(at: Float, first: Float, step: Float, low: Float, high: Float): Float {
        if (low > high) return at
        val line = first + step * ((at.coerceIn(low, high) - first) / step).roundToInt()
        return if (line < low - ROUNDING) line + step else if (line > high + ROUNDING) line - step else line
    }

    /** The part of [seen] where the axes with their handles may lie, so that the axes end 8 mm before the edges of the page. */
    private fun inside(room: PlotRoom, seen: Rect, tickX: Float, tickY: Float): Rect {
        if (room.pageWidth <= 0f) return seen
        val v = room.view
        val scale = v.scale
        val h = PlotGuest.roomOfHandles(tickX, tickY, room.density, scale)
        val edge = PlotGuest.EDGE_PT * scale
        return seen.intersect(
            Rect(
                v.left + max(0f, edge - h[0]), v.top + max(0f, edge - h[1]),
                v.left + room.pageWidth * scale - max(0f, edge - h[2]), v.top + room.pageHeight * scale - max(0f, edge - h[3]),
            ),
        )
    }

    /**
     * The part of [area] in which axes can lie so that a phone, where they are as wide as the window,
     * does not have to scroll beyond the sides of the page to show them.
     */
    private fun within(room: PlotRoom, area: Rect, range: GraphRange, tickX: Float, tickY: Float): Rect {
        if (!room.isPhone || room.pageWidth <= 0f) return area
        val v = room.view
        val place = place(room, range, tickX, tickY)
        val then = reach(range, tickX, tickY, room.density, place.scale)
        val now = reach(range, tickX, tickY, room.density, v.scale)
        // the origin on the screen, and from there the page as far as its sides are
        val x = place.area.center.x + (then.left - then.right) / 2
        val least = (x - room.window.left) / place.scale
        val most = room.pageWidth - (room.window.right - x) / place.scale
        if (least > most) return area
        return area.intersect(Rect(v.left + least * v.scale - now.left - ROUNDING, area.top, v.left + most * v.scale + now.right + ROUNDING, area.bottom))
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

    /** The place for new axes on the page [ps] of [c], with a tick each centimetre; [taken] as in [PlotRoom]. Main thread; the work is done elsewhere. */
    suspend fun look(c: CanvasEditorController, ps: PageSlot, taken: List<Rect>, isPhone: Boolean): PlotSpot {
        val room = roomOf(c, ps, c.viewOf(ps), taken, isPhone)
        val lines = ps.printedLines
        val map = c.inkInView(ps, of = PlotGuest::class.java, room.view, room.first.takeIf { isPhone })
        val spot = withContext(Dispatchers.Default) { find(room, map, lines, CENTIMETRE, CENTIMETRE) }
        if (spot.isFree) return spot
        val all = c.inkInView(ps, of = PlotGuest::class.java, room.view, room.whole)
        return withContext(Dispatchers.Default) { findOnPage(room, all, lines, CENTIMETRE, CENTIMETRE) } ?: spot
    }

    /** What there is around the page [ps] when it lies at [view]. */
    fun roomOf(c: CanvasEditorController, ps: PageSlot, view: PageView, taken: List<Rect>, isPhone: Boolean) = PlotRoom(
        Rect(0f, 0f, c.viewport.width.toFloat(), c.viewport.height.toFloat()), view, ps.clipW, ps.clipH, taken, c.density, isPhone,
    )
}

/**
 * Takes the page [pageId] to where all of the axes is seen as long as the card is open, and back
 * again when it closes. Whoever moves or zooms the page in between has decided where it lies: from
 * then on it stays there. One is made each time the card opens. Main thread.
 */
internal class PageGlide(private val c: CanvasEditorController, val pageId: String) {
    private var before: PageView? = null

    /** Where the page lies unless somebody moves it; null while it glides in a canvas that has got another size. */
    private var there: PageView? = now()

    /** What was taken when the axes were looked after last, and how far they reached. */
    private var taken: List<Rect>? = null
    private var range: GraphRange? = null
    private var isPhone = false

    /** Nothing lay on the axes before the canvas got another size; null while it has the one it had. */
    private var wasClear: Boolean? = null
    private var isResized = false

    /** The page may lie beyond its place, see [uncover]. */
    private var isPushed = false

    // between placing and placed
    private var moved = false
    private var beganAtTop = false
    private var width = 0
    private var height = 0
    private var baseScale = 0f

    private fun now(): PageView? = c.slot(pageId)?.let(c::viewOf)

    /** The page can be pushed out from under [card], to the left or upwards, wherever that leaves enough of the canvas for it. */
    private fun uncover(card: Rect?) {
        val vp = c.viewport
        isPushed = card != null
        val window = Rect(0f, 0f, vp.width.toFloat(), vp.height.toFloat())
        val on = card?.intersect(window)?.takeIf { it.width > 0f && it.height > 0f }
        vp.coverRight = if (on != null && on.left >= window.width * LEAST_BESIDE) window.right - on.left else 0f
        vp.coverBottom = if (on != null && on.top >= window.height * LEAST_BESIDE) window.bottom - on.top else 0f
    }

    /** Somebody has moved the page. On its way it is not where it was, but a hand on the page would have ended that. */
    private val isMoved: Boolean
        get() {
            val at = there ?: return false
            return !c.animator.isRunning && now()?.isNear(at) == false
        }

    /** The page glides until it lies at [view], as near as it can be scrolled. */
    fun to(view: PageView, animate: Boolean) {
        val ps = c.slot(pageId) ?: return
        if (isMoved) return
        if (before == null) before = c.viewOf(ps)
        there = c.takeTo(ps, view, animate)
    }

    /**
     * The card has another height, [taken] is what lies on the canvas now (as in [PlotRoom]), the card
     * last. When it would cover a part of the axes of [session] that was clear before, the page makes way.
     */
    fun makeWay(session: GraphSession, taken: List<Rect>, isPhone: Boolean, animate: Boolean) {
        val last = this.taken
        this.taken = taken
        range = session.range
        this.isPhone = isPhone
        if (last == taken || last != null && !(wasClear ?: isClear(session, last))) return
        show(session, animate)
    }

    private fun isClear(session: GraphSession, taken: List<Rect>, range: GraphRange = session.range) = roomWith(taken)?.let { PlotPlace.isClear(it, session, range) } ?: false

    /** See [GraphDesk.placing]. */
    fun placing(session: GraphSession?) {
        val taken = taken
        if (wasClear == null && session != null && taken != null) wasClear = isClear(session, taken)
        moved = isMoved
        beganAtTop = before?.let { it.top >= topmost(it.scale) - SAME_PX } == true
        width = c.viewport.width
        height = c.viewport.height
        baseScale = c.viewport.baseScale
    }

    /** See [GraphDesk.placed]. That was no hand on the page: it still lies where it was taken to, and goes back to where it was. */
    fun placed(fromX: Float, fromY: Float, x: Float, y: Float) {
        if (c.viewport.width != width || c.viewport.height != height) isResized = true
        if (isPushed) uncover(taken?.lastOrNull())
        val larger = c.viewport.baseScale / baseScale
        if (!moved) there = if (c.animator.isRunning) null else now()
        before = before?.let {
            val scale = it.scale * larger
            // the beginning of the notebook stays below the pills, as it does without a card
            val top = if (beganAtTop) topmost(scale) else y - (fromY - it.top) * larger
            PageView(scale, x - (fromX - it.left) * larger, top)
        }
    }

    /** Where the upper edge of the page is when the notebook is scrolled to its beginning, px. */
    private fun topmost(scale: Float): Float {
        val ps = c.slot(pageId) ?: return Float.MAX_VALUE
        val range = FloatArray(2).also { c.viewport.tyRange(scale, it) }
        return range[1] + c.pageTop(ps) * scale
    }

    /** The canvas keeps its size. What was clear on it before is to be clear again. */
    fun settled(session: GraphSession, animate: Boolean) {
        if (there == null) there = now()
        val clear = wasClear ?: return
        if (clear) show(session, animate)
        wasClear = null
        isResized = false
    }

    /**
     * The axes of [session] end somewhere else now. Where all of them was clear before, it is clear
     * again, also on a page that somebody has moved: their handles do not go below the card for good.
     * On a phone, where they are as wide as the window, all of them is seen in any case.
     */
    fun follow(session: GraphSession, animate: Boolean) {
        val last = range
        range = session.range
        val wasClear = last != null && taken?.let { isClear(session, it, last) } == true
        if (wasClear && isMoved) beginHere()
        if (wasClear || isPhone) show(session, animate)
    }

    /** The card shows another graph of the page: it has to be seen just as if the card had come for it. */
    fun showOther() {
        taken = null
        range = null
        wasClear = null
    }

    /** Somebody looks for the graph on another page: it comes into view again. */
    fun fetch(session: GraphSession, animate: Boolean) {
        beginHere()
        show(session, animate)
    }

    /** The page lies where somebody has moved it. From there it goes on, and comes back to there. */
    private fun beginHere() {
        before = null
        there = now()
    }

    private fun show(session: GraphSession, animate: Boolean) {
        val taken = taken ?: return
        val ps = c.slot(pageId) ?: return
        if (isMoved) return
        val view = PlotPlace.viewOf(roomWith(taken) ?: return, session, new = isResized) ?: return
        // a page as wide as the canvas lies in its middle, and the last one ends above the toolbar: it leaves that place only when it has to
        uncover(null)
        if (!PlotPlace.isClear(PlotPlace.roomOf(c, ps, c.nearest(ps, view), taken, isPhone), session)) uncover(taken.lastOrNull())
        to(view, animate)
    }

    private fun roomWith(taken: List<Rect>): PlotRoom? {
        val ps = c.slot(pageId) ?: return null
        // on its way it counts as being there already
        val view = there.takeIf { c.animator.isRunning } ?: c.viewOf(ps)
        return PlotPlace.roomOf(c, ps, view, taken, isPhone)
    }

    /** The page glides back to where it was in the beginning, one that somebody has pushed out from under the card only as far as it has to. */
    fun back(animate: Boolean) {
        val to = before.takeIf { !isMoved }
        before = null
        there = null
        taken = null
        uncover(null)
        if (to != null) c.slot(pageId)?.let { c.takeTo(it, to, animate) } else if (c.viewport.isOutOfBounds()) c.onViewportSettled()
    }

    private fun PageView.isNear(o: PageView) =
        abs(scale / o.scale - 1f) < SAME_SCALE && abs(left - o.left) < SAME_PX && abs(top - o.top) < SAME_PX

    companion object {
        private const val SAME_SCALE = 0.005f
        private const val SAME_PX = 2f

        /** Less of the canvas than this beside a card is no room for a page: on a phone the card is as wide as the window. */
        const val LEAST_BESIDE = 0.25f
    }
}
