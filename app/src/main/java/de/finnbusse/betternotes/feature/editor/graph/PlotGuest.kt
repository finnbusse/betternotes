package de.finnbusse.betternotes.feature.editor.graph

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.HeldLook
import de.finnbusse.betternotes.feature.editor.canvas.PageGuest
import de.finnbusse.betternotes.feature.editor.canvas.PageHandle
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.Tick
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.chrome.PillSide
import de.finnbusse.betternotes.feature.editor.chrome.PlaceBeside
import de.finnbusse.betternotes.feature.editor.render.InkGround
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/**
 * The canvas and the page a graph lies on, as far as the graph needs to know them. Main thread.
 * Screen means px of the canvas view, page means pt of the page.
 */
internal interface PlotCanvas {
    val pageId: String

    /** px per dp. */
    val density: Float

    /** Handles are a little easier to hit, and stay away from the edges the system listens at. */
    val isPhone: Boolean

    /** px per pt now, and when the page is as wide as the window. */
    val scale: Float
    val fitScale: Float

    /** The size of the page; 0 for a board without an end. */
    val pageWidth: Float
    val pageHeight: Float

    /** What its ink is seen on. */
    val ground: InkGround

    /** A stroke is being drawn: nothing else takes time. */
    val isWriting: Boolean

    fun screenX(pageX: Float): Float
    fun screenY(pageY: Float): Float
    fun pageX(screenX: Float): Float
    fun pageY(screenY: Float): Float

    /** Asks for a frame with `PageGuests.step`. */
    fun requestFrame()

    /** Asks for a new picture of the overlay. */
    fun redraw()
    fun tick(tick: Tick)

    /** Gestures of the system do not begin in [areas] (screen); an empty list gives everything back. */
    fun excludeGestures(areas: List<Rect>)

    /** Adds the plot [spec] to the page as one undo step; null when nothing was added. */
    fun insert(spec: String): InsertedInk?

    /** The pages show [ink] themselves everywhere in view. */
    fun isShown(ink: InsertedInk): Boolean

    /** Takes out of what is drawn next on [canvas] (screen) where the pages show [ink] themselves already. */
    fun clipOutShown(canvas: Canvas, ink: InsertedInk)
}

/** Ink that was just added: where it is on the page (pt), and the first revision of the page that has it. */
internal class InsertedInk(val left: Float, val top: Float, val right: Float, val bottom: Float, val revision: Long)

/**
 * The printed lines of a page, for a graph that is moved: [x0] + i · [dx] and [y0] + k · [dy] in pt.
 * A distance of 0 where there are no lines in that direction.
 */
internal class PlotGrid(val x0: Float, val dx: Float, val y0: Float, val dy: Float) {
    companion object {
        /** Paper without lines. */
        val PLAIN = PlotGrid(0f, 0f, 0f, 0f)
    }
}

/**
 * A graph that is being built, on its page: its ink before it is ink, the four handles at the ends
 * of the axes and the points of tangents. One is made for each [GraphSession] and thrown away with
 * it; [GraphBuilder] does that.
 *
 * **Showing.** [sync] looks at the session and draws what is different; call it whenever something
 * in it has changed. The curves glide there with the frames of the canvas ([step]), each frame is
 * drawn by the engine on a background thread and shown when it is there. When nothing moves
 * nobody asks for a frame.
 *
 * **Touching.** Pen, finger and mouse pull the handles by whole ticks and the points along their
 * curve. Everywhere else on the graph a finger moves all of it, and the pen writes. A second finger
 * does nothing here: on a graph that is held as a whole ([letsPinch]) the canvas takes the first one
 * back and zooms the page, as everywhere.
 *
 * @param grid the lines the origin falls onto when the graph is moved
 * @param drawn the ends of axes that are ink already, when functions are added to them
 * @param exact the pen writes ink that keeps its colour on every ground
 * @param background where the engine draws; one [Runnable] at a time
 * @param main takes the pictures back to the main thread
 */
internal class PlotGuest(
    val session: GraphSession,
    private val canvas: PlotCanvas,
    private val pill: MeasurePillState,
    private val grid: PlotGrid,
    private val drawn: PlotArea? = null,
    private val exact: Boolean = false,
    background: Executor = Dispatchers.Default.limitedParallelism(1).asExecutor(),
    main: Executor = Handler(Looper.getMainLooper()).let { handler -> Executor { handler.post(it) } },
    engine: PlotOutlines = PlotOutlines.Native,
    isEverywhere: (String) -> Boolean = NativeEngine::plotIsEverywhere,
) : PageGuest {
    private enum class Phase { WAITING, HERE, LEAVING, LANDING, GONE }

    /** The point of a tangent while it is on the page. */
    private class Point(val line: GraphLine.Tangent) {
        val look = HeldLook()
    }

    override val z get() = Z

    /** It has faded out, or the page shows its ink: it can be taken away. */
    var onGone: () -> Unit = {}

    /** Its page is no longer there. */
    var onPageLost: () -> Unit = {}

    private var phase = Phase.WAITING
    private var sheet: PlotSheet? = null
    private val glide = PlotGlide(isEverywhere)
    private val painter = PlotPainter()
    private val drawer = PlotDrawer(background, main, engine, ::take)

    /** All of it, and the handles alone. */
    private val presence = Fade(0f)
    private val handles = Fade(1f)

    /** The handles on the left and below, which are not shown when the page is small. */
    private val outer = Fade(1f)

    private val looks = Array(AxisEnd.entries.size) { HeldLook() }
    private val points = ArrayList<Point>()
    private val handle = PageHandle(canvas.density)
    private val at = FloatArray(2)
    private var landed: InsertedInk? = null
    private var waited = 0f

    // What is held, and where it was when it was taken.
    private var held: Held? = null
    private var startX = 0f
    private var startY = 0f
    private var startOriginX = 0f
    private var startOriginY = 0f
    private var startTicks = 0
    private var startX0 = 0.0
    private var numbersOf: PlotArea? = null

    /** What it has fallen into last: a crossing, or a tick for a tangent. NaN: nothing. */
    private var caughtX = Float.NaN
    private var caughtY = Float.NaN

    private val pillPlace = PlaceBeside(PillSide.ABOVE, PILL_DP * canvas.density)

    /** What the pill speaks of, also while it is only still there to be read. */
    private var spoken: Held? = null

    /** The centres of the four handles on the screen, by [AxisEnd], once the view rests; for TalkBack. Empty without handles. */
    var nodes: List<Offset> by mutableStateOf(emptyList())
        private set

    /** The page may be zoomed with two fingers although one of them holds this. */
    val letsPinch: Boolean get() = held == Held.Graph

    /** With "Remove animations" everything is there at once, and while the pen writes nothing takes its time. */
    private val glides: Boolean get() = held == null && ValueAnimator.areAnimatorsEnabled() && !canvas.isWriting

    // ----------------------------------------------------------------------------- showing

    /** Shows the session as it is now. Cheap when nothing is different. */
    fun sync() {
        // a graph in the hand is only drawn elsewhere; what was typed meanwhile comes when it is let go
        if (phase == Phase.LEAVING || phase == Phase.GONE || held == Held.Graph) return
        val next = PlotSheet.of(session, drawn, exact)
        if (next == null || next == sheet) return
        sheet = next
        glide.show(next, glides && painter.axes != null)
        points.removeAll { p -> next.curves.none { it.line === p.line } }
        for (c in next.curves) if (c.line is GraphLine.Tangent && points.none { it.line === c.line }) points += Point(c.line)
        ask()
        canvas.requestFrame()
    }

    /** Lets the engine draw what is to be seen now. */
    private fun ask() {
        val sheet = sheet ?: return
        val curves = glide.curves.map { m ->
            val f = m.function
            CurveFrame(m.curve, f.generation, if (f.isLeaving) null else f.term, m.place?.place, m.place?.x0 ?: Double.NaN)
        }
        drawer.draw(
            PlotFrame(
                sheet, if (held is Held.End) numbersOf else null, keepsAxes = held is Held.Point, curves,
                fades = held == null, painter.movedX, painter.movedY,
            ),
        )
    }

    /** A picture has come from the engine. */
    private fun take(picture: PlotPicture) {
        if (phase == Phase.GONE) return
        val glide = ValueAnimator.areAnimatorsEnabled()
        painter.show(picture, glide && picture.fades && !canvas.isWriting)
        if (phase == Phase.WAITING) {
            phase = Phase.HERE
            presence.to(1f, glide)
            settleHandles()
        }
        canvas.redraw()
        if (!painter.isResting || !presence.isResting) canvas.requestFrame()
    }

    override fun step(dt: Float): Boolean {
        if (phase == Phase.GONE) return false
        var moves = false
        if (!glide.isResting) {
            if (glide.step(dt)) moves = true
            // also the last one, which stays
            ask()
        }
        if (painter.step(dt)) moves = true
        if (presence.step(dt)) moves = true
        if (handles.step(dt)) moves = true
        if (outer.step(dt)) moves = true
        for (i in looks.indices) if (looks[i].step(dt)) moves = true
        for (i in points.indices) if (points[i].look.step(dt)) moves = true
        val ink = landed
        if (phase == Phase.LANDING && ink != null) {
            waited += dt
            if (!canvas.isShown(ink) && waited < LONGEST_LANDING_S) return true
            if (!moves) go()
        } else if (phase == Phase.LEAVING && !moves) {
            go()
        }
        return moves
    }

    private fun go() {
        phase = Phase.GONE
        drawer.close()
        canvas.redraw()
        onGone()
    }

    /** It is not wanted any more: it fades out, then [onGone] is called. */
    fun leave() {
        if (phase == Phase.GONE) return
        release()
        hidePill()
        phase = Phase.LEAVING
        presence.to(0f, ValueAnimator.areAnimatorsEnabled())
        settleHandles()
        canvas.redraw()
        canvas.requestFrame()
    }

    /**
     * It is ink now. Its preview stays until the pages show it themselves, so that nothing
     * flickers; only the handles go. Then [onGone] is called.
     */
    fun land(ink: InsertedInk) {
        release()
        hidePill()
        if (!glide.isResting) {
            glide.finish()
            ask()
        }
        phase = Phase.LANDING
        landed = ink
        presence.to(1f, glide = false)
        handles.to(0f, ValueAnimator.areAnimatorsEnabled())
        settleHandles()
        canvas.requestFrame()
    }

    override fun draw(canvas: Canvas) {
        val page = this.canvas
        if (phase == Phase.WAITING || phase == Phase.GONE) return
        canvas.save()
        landed?.let { page.clipOutShown(canvas, it) }
        canvas.translate(page.screenX(0f), page.screenY(0f))
        canvas.scale(page.scale, page.scale)
        if (page.pageWidth > 0f) canvas.clipRect(0f, 0f, page.pageWidth, page.pageHeight)
        painter.draw(canvas, page.ground, glide.curves, presence.value, exact)
        canvas.restore()
        val alpha = presence.value * handles.value
        if (alpha <= 0f) return
        for (i in points.indices) drawPoint(canvas, points[i], alpha)
        if (!session.adding) drawHandles(canvas, alpha)
        followPill()
    }

    private fun drawPoint(canvas: Canvas, point: Point, alpha: Float) {
        if (!pointAt(point.line, at)) return
        val moving = glide.curves
        for (i in moving.indices) {
            val m = moving[i]
            if (m.curve.line !== point.line) continue
            handle.drawPoint(canvas, at[0], at[1], painter.colour(point.line, m.curve.argb), session.paper, point.look.value, alpha * m.alpha)
        }
    }

    private fun drawHandles(canvas: Canvas, alpha: Float) {
        val few = isSmall()
        if (few != (outer.target == 0f)) {
            outer.to(if (few) 0f else 1f, ValueAnimator.areAnimatorsEnabled())
            this.canvas.requestFrame()
        }
        for (end in ENDS) {
            if (!centreOf(end, at)) return
            val there = if (end == AxisEnd.LEFT || end == AxisEnd.BOTTOM) outer.value else 1f
            handle.draw(canvas, at[0], at[1], session.paper, looks[end.ordinal].value, alpha * there)
        }
    }

    /** So small on the screen that only two of the handles have room. */
    private fun isSmall() = canvas.scale < SMALL_PAGE * canvas.fitScale

    // ------------------------------------------------------------------------------- places

    /** The centre of the handle at [end] on the screen, beside the axes as they are drawn; false before that. */
    private fun centreOf(end: AxisEnd, out: FloatArray): Boolean {
        val a = painter.axes ?: return false
        val dx = painter.movedX - a.movedX
        val dy = painter.movedY - a.movedY
        centre(end, a.area.left + dx, a.area.top + dy, a.area.right + dx, a.area.bottom + dy, a.originX + dx, a.originY + dy, out)
        return true
    }

    /** The same for axes with these ends (pt). */
    private fun centre(end: AxisEnd, left: Float, top: Float, right: Float, bottom: Float, originX: Float, originY: Float, out: FloatArray) {
        val name = nameHeight(session.tickX, session.tickY)
        val away = AWAY_DP * canvas.density
        when (end) {
            AxisEnd.LEFT -> out[0] = canvas.screenX(left) - away
            AxisEnd.RIGHT -> out[0] = canvas.screenX(right + NAME_GAP_PT + X_WIDTH * name) + away
            AxisEnd.TOP -> out[1] = canvas.screenY(top - NAME_GAP_PT - Y_HEIGHT * name) - away
            AxisEnd.BOTTOM -> out[1] = canvas.screenY(bottom) + away
        }
        if (end.horizontal) out[1] = canvas.screenY(originY) else out[0] = canvas.screenX(originX)
    }

    /** Where the point of [line] is on the screen; false where its curve has none. */
    private fun pointAt(line: GraphLine.Tangent, out: FloatArray): Boolean {
        if (!painter.point(line, out)) return false
        out[0] = canvas.screenX(out[0])
        out[1] = canvas.screenY(out[1])
        return true
    }

    private fun isOnGraph(x: Float, y: Float): Boolean {
        val a = painter.axes ?: return false
        val px = canvas.pageX(x) - (painter.movedX - a.movedX)
        val py = canvas.pageY(y) - (painter.movedY - a.movedY)
        val name = NAME_GAP_PT + nameHeight(session.tickX, session.tickY)
        return px in a.area.left..a.area.right + name && py in a.area.top - name..a.area.bottom
    }

    override fun covers(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        if (phase == Phase.WAITING || phase == Phase.GONE || painter.bounds.isEmpty) return false
        val b = painter.bounds
        val room = if (session.adding) 0f else (AWAY_DP + PageHandle.HELD_DP + PageHandle.RING_DP) * canvas.density
        return left < canvas.screenX(b.right) + room && right > canvas.screenX(b.left) - room &&
            top < canvas.screenY(b.bottom) + room && bottom > canvas.screenY(b.top) - room
    }

    // ----------------------------------------------------------------------------- touching

    override fun claim(x: Float, y: Float, kind: PointerKind): Boolean {
        if (phase != Phase.HERE || kind == PointerKind.PALM || kind == PointerKind.ERASER) return false
        val target = nearest(x, y) ?: if (kind != PointerKind.STYLUS && !session.adding && isOnGraph(x, y)) Held.Graph else return false
        startX = x
        startY = y
        caughtX = Float.NaN
        caughtY = Float.NaN
        glide.finish()
        ask() // the last picture of the glide, before anything is held
        when (target) {
            is Held.End -> {
                startTicks = session.range[target.end]
                numbersOf = sheet?.area
                looks[target.end.ordinal].held = true
            }
            is Held.Point -> {
                startX0 = target.tangent.x0
                // the finger may be beside the point: it keeps that distance
                if (pointAt(target.tangent, at)) startX = at[0] - x
                points.firstOrNull { it.line === target.tangent }?.look?.held = true
            }
            Held.Graph -> {
                startOriginX = session.originX
                startOriginY = session.originY
                // where it lies already it is not caught once more
                val gx = lineNear(startOriginX, grid.x0, grid.dx)
                val gy = lineNear(startOriginY, grid.y0, grid.dy)
                if (away(startOriginX, gx) + away(startOriginY, gy) < THERE_PT) {
                    caughtX = gx
                    caughtY = gy
                }
            }
        }
        if (spoken != null && spoken != target) hidePill()
        held = target
        session.held = target
        canvas.requestFrame()
        return true
    }

    /** What can be taken at ([x], [y]): the nearest handle or point the finger reaches. */
    private fun nearest(x: Float, y: Float): Held? {
        var best = (if (canvas.isPhone) REACH_PHONE_DP else REACH_DP) * canvas.density
        var found: Held? = null
        if (!session.adding) for (end in ENDS) {
            if (isSmall() && (end == AxisEnd.LEFT || end == AxisEnd.BOTTOM) || !centreOf(end, at)) continue
            val away = hypot(at[0] - x, at[1] - y)
            if (away <= best) {
                best = away
                found = Held.End(end)
            }
        }
        for (p in points) {
            if (!pointAt(p.line, at)) continue
            val away = hypot(at[0] - x, at[1] - y)
            if (away <= best) {
                best = away
                found = Held.Point(p.line)
            }
        }
        return found
    }

    override fun move(x: Float, y: Float) {
        when (val h = held) {
            is Held.End -> pull(h.end, x, y)
            is Held.Point -> slide(h.tangent, x + startX)
            Held.Graph -> carry((x - startX) / canvas.scale, (y - startY) / canvas.scale)
            null -> Unit
        }
    }

    /** Lets the axis end at the tick next to the finger. */
    private fun pull(end: AxisEnd, x: Float, y: Float) {
        val tick = if (end.horizontal) session.tickX else session.tickY
        val sign = outwards(end)
        // outwards on the screen: to the right and up for the ends with an arrow
        val way = (if (end.horizontal) x - startX else startY - y) * sign / canvas.scale
        val next = PlotTicks.next(
            ticksTo(end), startTicks * sign + way / tick, PlotTicks.step(tick * canvas.scale / canvas.density),
            least(end), max(startTicks * sign, last(end)),
        )
        if (!session.setRange(end, next * sign)) return
        canvas.tick(Tick.SNAP)
        sync()
        val unit = (if (end.horizontal) session.unitX else session.unitY) ?: return
        speak(PlotWords.range(session.range, end, unit, session.decimal), if (end.horizontal) PillSide.ABOVE else PillSide.RIGHT)
    }

    /** The last tick [end] can have on this page, counted outwards. */
    private fun last(end: AxisEnd): Int {
        if (canvas.pageWidth <= 0f) return PlotTicks.MOST
        return when (end) {
            AxisEnd.RIGHT -> PlotTicks.last(canvas.pageWidth - EDGE_PT - session.originX, PlotArea.HEAD_PT, session.tickX)
            AxisEnd.LEFT -> PlotTicks.last(session.originX - EDGE_PT, PlotArea.TAIL_PT, session.tickX)
            AxisEnd.TOP -> PlotTicks.last(session.originY - EDGE_PT, PlotArea.HEAD_PT, session.tickY)
            AxisEnd.BOTTOM -> PlotTicks.last(canvas.pageHeight - EDGE_PT - session.originY, PlotArea.TAIL_PT, session.tickY)
        }
    }

    /** Lets the tangent touch where the curve is under the finger. */
    private fun slide(line: GraphLine.Tangent, x: Float) {
        val unit = session.unitX ?: return
        var ticks = (canvas.pageX(x) - session.originX) / session.tickX
        val half = (ticks * 2).roundToInt() / 2f
        val near = abs(half - ticks) * session.tickX * canvas.scale <= CATCH_DP * canvas.density
        if (near) ticks = half
        ticks = ticks.coerceIn(session.range.left.toFloat(), session.range.right.toFloat())
        val changed = session.setTangent(line, ticks * unit.value)
        val caught = if (near && ticks == half) half else Float.NaN
        if (!caught.isNaN() && caught != caughtX && (changed || !caughtX.isNaN())) canvas.tick(Tick.SNAP)
        caughtX = caught
        if (!changed) return
        sync()
        if (line.isDrawn) speak(PlotWords.slope(line.slope, session.decimal), PillSide.RIGHT) else hidePill()
    }

    /** Moves all of it by ([dx], [dy]) pt from where it was; the origin falls onto the lines of the paper. */
    private fun carry(dx: Float, dy: Float) {
        var x = insideX(startOriginX + dx)
        var y = insideY(startOriginY + dy)
        var gx = lineNear(x, grid.x0, grid.dx)
        var gy = lineNear(y, grid.y0, grid.dy)
        if (insideX(gx) != gx) gx = Float.NaN
        if (insideY(gy) != gy) gy = Float.NaN
        val caught = hypot(away(x, gx), away(y, gy)) <= CATCH_PT && !(gx.isNaN() && gy.isNaN())
        if (caught) {
            if (!gx.isNaN()) x = gx
            if (!gy.isNaN()) y = gy
            if (!same(gx, caughtX) || !same(gy, caughtY)) canvas.tick(Tick.SNAP)
        }
        caughtX = if (caught) gx else Float.NaN
        caughtY = if (caught) gy else Float.NaN
        moveTo(x, y)
    }

    private fun same(a: Float, b: Float) = a == b || a.isNaN() && b.isNaN()

    /** The printed line next to [v]; NaN where there are none. */
    private fun lineNear(v: Float, first: Float, step: Float) = if (step > 0f) first + ((v - first) / step).roundToInt() * step else Float.NaN

    private fun away(v: Float, line: Float) = if (line.isNaN()) 0f else abs(v - line)

    /** Where the origin can be without the axes coming too near to the edges of the page. */
    private fun insideX(x: Float): Float {
        if (canvas.pageWidth <= 0f) return x
        val r = session.range
        return inside(x, startOriginX, EDGE_PT + PlotArea.TAIL_PT - r.left * session.tickX, canvas.pageWidth - EDGE_PT - PlotArea.HEAD_PT - r.right * session.tickX)
    }

    private fun insideY(y: Float): Float {
        if (canvas.pageWidth <= 0f) return y
        val r = session.range
        return inside(y, startOriginY, EDGE_PT + PlotArea.HEAD_PT + r.top * session.tickY, canvas.pageHeight - EDGE_PT - PlotArea.TAIL_PT + r.bottom * session.tickY)
    }

    /** [v] between [low] and [high], or no farther out than it was when the graph has no room there. */
    private fun inside(v: Float, start: Float, low: Float, high: Float) =
        v.coerceIn(min(min(low, high), start), max(max(low, high), start))

    private fun moveTo(x: Float, y: Float) {
        val dx = x - session.originX
        val dy = y - session.originY
        if (dx == 0f && dy == 0f) return
        session.moveOrigin(x, y)
        painter.moveBy(dx, dy)
        canvas.redraw()
    }

    override fun end(x: Float, y: Float, vx: Float, vy: Float, tap: Boolean, cancelled: Boolean) {
        when (val h = held) {
            is Held.End -> if (cancelled) session.setRange(h.end, startTicks)
            is Held.Point -> if (cancelled && h.tangent.x0 != startX0) session.setTangent(h.tangent, startX0)
            // a tap moves nothing, however the finger trembled
            Held.Graph -> if (cancelled || tap) moveTo(startOriginX, startOriginY)
            null -> return
        }
        release()
        if (cancelled) hidePill() else if (spoken != null) pill.letGo { spoken = null }
    }

    /** Nothing is held any more; numbers go where they belong now. */
    private fun release() {
        if (held == null) return
        held = null
        session.held = null
        numbersOf = null
        for (l in looks) l.held = false
        for (p in points) p.look.held = false
        if (phase == Phase.HERE) {
            sync()
            ask()
        }
        settleHandles()
        canvas.requestFrame()
    }

    /** The pen writes: whatever moves is where it was going at once, and takes no more time. */
    override fun onStrokeStarting(ps: PageSlot?): Boolean {
        if (phase == Phase.HERE && !glide.isResting) {
            glide.finish()
            ask()
        }
        return false
    }

    override fun onViewSettled() = settleHandles()

    override fun onPageGone(pageId: String) {
        if (pageId == canvas.pageId && phase != Phase.GONE) onPageLost()
    }

    // --------------------------------------------------------------------------- the pill

    private fun speak(text: String, side: PillSide) {
        spoken = held
        pillPlace.side = side
        followPill()
        pill.show(text, pillPlace)
    }

    private fun hidePill() {
        if (spoken != null) pill.hide()
        spoken = null
    }

    /** The pill stays beside what it speaks of, also when the page is scrolled while it is still there. */
    private fun followPill() {
        when (val s = spoken) {
            is Held.End -> {
                val r = session.range
                centre(
                    s.end, session.originX + r.left * session.tickX - PlotArea.TAIL_PT, session.originY - r.top * session.tickY - PlotArea.HEAD_PT,
                    session.originX + r.right * session.tickX + PlotArea.HEAD_PT, session.originY - r.bottom * session.tickY + PlotArea.TAIL_PT,
                    session.originX, session.originY, at,
                )
            }
            is Held.Point -> {
                val unitX = session.unitX ?: return
                val unitY = session.unitY ?: return
                if (!s.tangent.isDrawn) return
                at[0] = canvas.screenX(session.originX + (s.tangent.x0 / unitX.value).toFloat() * session.tickX)
                at[1] = canvas.screenY(session.originY - (s.tangent.y0 / unitY.value).toFloat() * session.tickY)
            }
            else -> return
        }
        pillPlace.x = at[0]
        pillPlace.y = at[1]
    }

    // ----------------------------------------------------------- the system and TalkBack

    /** The view or the axes rest: tells the system where its gestures do not begin, and TalkBack where the handles are. */
    private fun settleHandles() {
        val there = phase == Phase.HERE && !session.adding && painter.axes != null
        nodes = if (!there) emptyList() else AxisEnd.entries.map { centreOf(it, at); Offset(at[0], at[1]) }
        val half = (EXCLUDED_DP * canvas.density / 2).roundToInt()
        canvas.excludeGestures(
            if (!there || isSmall()) emptyList() else SIDES.map {
                centreOf(it, at)
                val x = at[0].roundToInt()
                val y = at[1].roundToInt()
                Rect(x - half, y - half, x + half, y + half)
            },
        )
    }

    /** What TalkBack says of the handle at [end]: the number its axis ends at. */
    fun endValue(end: AxisEnd): String =
        PlotWords.atTick(session.range[end], (if (end.horizontal) session.unitX else session.unitY) ?: TickUnit.ONE, session.decimal)

    /** How many ticks there are up to [end], counted outwards. */
    fun ticksTo(end: AxisEnd): Int = session.range[end] * outwards(end)

    /** How many there can be on this page. */
    fun ticksOf(end: AxisEnd): IntRange = least(end)..max(ticksTo(end), last(end))

    /** Lets the axis end [ticks] farther out, or nearer when negative; false when it does not go on there. */
    fun adjust(end: AxisEnd, ticks: Int): Boolean {
        if (phase != Phase.HERE || held != null) return false
        if (!session.setRange(end, (ticksTo(end) + ticks).coerceIn(ticksOf(end)) * outwards(end))) return false
        sync()
        return true
    }

    private fun outwards(end: AxisEnd) = if (end == AxisEnd.RIGHT || end == AxisEnd.TOP) 1 else -1

    /** The arrows are at least one tick away from the origin; on the other side the axes can begin there. */
    private fun least(end: AxisEnd) = if (outwards(end) > 0) 1 else 0

    companion object {
        /** Above the set square and other things that lie on the page. */
        const val Z = 30

        /** From the outer edge of the name of an axis, or its tail, to the centre of the handle. */
        const val AWAY_DP = 15f

        /** So far from its centre a handle or point can be taken. */
        const val REACH_DP = 22f
        const val REACH_PHONE_DP = 24f

        /** From the centre of a handle to the nearest edge of the pill. */
        private const val PILL_DP = 36f

        /** The side of the squares around the left and the right handle that the system leaves alone. */
        private const val EXCLUDED_DP = 48f

        /** On a page smaller than this part of the window there are two handles only. */
        private const val SMALL_PAGE = 0.4f

        /** Axes end at least 8 mm before the edge of the page. */
        const val EDGE_PT = 8f * 72f / 25.4f

        /** The origin falls onto a line within 1.5 mm of the page. */
        private const val CATCH_PT = 1.5f * 72f / 25.4f

        /** So near to a crossing it lies on it. */
        private const val THERE_PT = 0.05f

        /** The point of a tangent falls onto whole and half ticks. */
        private const val CATCH_DP = 6f

        /** Tiles that do not come do not keep the preview for ever. */
        private const val LONGEST_LANDING_S = 3f

        // The names of the axes, as the engine writes them (`bn-core/src/plot/axes.rs`).
        private const val NAME_GAP_PT = 3.4f
        private const val NAME_SCALE = 1.15f
        private const val DIGIT_SHARE = 0.25f
        private const val LOWEST_DIGIT_PT = 5.5f
        private const val HIGHEST_DIGIT_PT = 7.6f

        /** Width of "x" and height of "y" in heights of the names. */
        private const val X_WIDTH = 0.52f
        private const val Y_HEIGHT = 0.96f

        /** The height of "x" and "y" at axes with these ticks, in pt. */
        fun nameHeight(tickX: Float, tickY: Float): Float =
            NAME_SCALE * (DIGIT_SHARE * min(tickX, tickY)).coerceIn(LOWEST_DIGIT_PT, HIGHEST_DIGIT_PT)

        /**
         * How far a graph with its handles goes beyond the tips and tails of its axes: to the left,
         * to the top, to the right and to the bottom, at [density] px per dp and [scale] px per pt.
         * [margin] dp more around the centres of the handles.
         */
        fun roomOfHandles(tickX: Float, tickY: Float, density: Float, scale: Float, margin: Float = PageHandle.REST_DP + PageHandle.RING_DP): FloatArray {
            val name = nameHeight(tickX, tickY)
            val away = (AWAY_DP + margin) * density
            return floatArrayOf(away, away + (NAME_GAP_PT + Y_HEIGHT * name) * scale, away + (NAME_GAP_PT + X_WIDTH * name) * scale, away)
        }

        private val ENDS = AxisEnd.entries.toTypedArray()
        private val SIDES = listOf(AxisEnd.LEFT, AxisEnd.RIGHT)
    }
}
