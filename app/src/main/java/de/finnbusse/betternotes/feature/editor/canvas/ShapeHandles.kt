package de.finnbusse.betternotes.feature.editor.canvas

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.chrome.PILL_FROM_HANDLE_DP
import de.finnbusse.betternotes.feature.editor.chrome.PillPlace
import de.finnbusse.betternotes.feature.editor.chrome.PillRoom
import de.finnbusse.betternotes.feature.editor.chrome.PillSide
import de.finnbusse.betternotes.feature.editor.chrome.measureNumber
import de.finnbusse.betternotes.feature.editor.chrome.pillBeside
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The corners of a line, an arrow, a triangle or a polygon, as `x, y` pairs in one array: what lies under
 * the hand, and what is measured at one of them. A shape of two points is a line, all others are closed.
 */
internal object ShapeCorners {
    /** Something of the shape is under the hand, and none of its corners. */
    const val BODY = -2
    const val NONE = -1

    /**
     * What is held at ([x], [y]): the number of the nearest corner within [reach], [BODY] within [body] of
     * the line or inside of a closed shape, or [NONE]. The middle of a shape is never a corner: so also a
     * short line can be moved, although its ends are close.
     */
    fun hit(points: FloatArray, x: Float, y: Float, reach: Float, body: Float): Int {
        val n = points.size / 2
        var nearest = NONE
        var distance = Float.MAX_VALUE
        var mx = 0f
        var my = 0f
        for (i in 0 until n) {
            val d = hypot(x - points[2 * i], y - points[2 * i + 1])
            if (d < distance) {
                distance = d
                nearest = i
            }
            mx += points[2 * i] / n
            my += points[2 * i + 1] / n
        }
        val on = isOn(points, x, y, body)
        return when {
            distance <= reach && (!on || distance <= hypot(x - mx, y - my)) -> nearest
            on -> BODY
            else -> NONE
        }
    }

    /** Whether ([x], [y]) is within [reach] of the line of the shape, or inside of it. */
    fun isOn(points: FloatArray, x: Float, y: Float, reach: Float): Boolean {
        val n = points.size / 2
        var inside = false
        for (i in 0 until if (n == 2) 1 else n) {
            val j = (i + 1) % n
            val ax = points[2 * i]
            val ay = points[2 * i + 1]
            val bx = points[2 * j]
            val by = points[2 * j + 1]
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val t = if (length == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / length).coerceIn(0f, 1f)
            if (hypot(ax + t * dx - x, ay + t * dy - y) <= reach) return true
            if (n > 2 && (ay > y) != (by > y) && x < ax + (y - ay) / dy * dx) inside = !inside
        }
        return inside
    }

    /** How long the side from the corner [i] to the next one is, or to the one [step] further. */
    fun side(points: FloatArray, i: Int, step: Int = 1): Float {
        val n = points.size / 2
        val j = (i + step + n) % n
        return hypot(points[2 * j] - points[2 * i], points[2 * j + 1] - points[2 * i + 1])
    }

    /**
     * The angle at the corner [i] in degrees: that between its sides, or how steep a line is, as the set square
     * says it: 0 lies, 90 stands.
     */
    fun angle(points: FloatArray, i: Int): Float {
        val n = points.size / 2
        val x = points[2 * i]
        val y = points[2 * i + 1]
        val a = (i + n - 1) % n
        val b = (i + 1) % n
        val ax = points[2 * a] - x
        val ay = points[2 * a + 1] - y
        val angle = if (n == 2) {
            atan2(abs(ay), abs(ax))
        } else {
            val bx = points[2 * b] - x
            val by = points[2 * b + 1] - y
            atan2(abs(ax * by - ay * bx), ax * bx + ay * by)
        }
        return Math.toDegrees(angle.toDouble()).toFloat()
    }

    /** The direction (radians, 0 is up, to the right positive) that leads out of the shape at the corner [i], away from its sides. */
    fun outward(points: FloatArray, i: Int): Float {
        val n = points.size / 2
        val a = side(points, i, -1).coerceAtLeast(1e-6f)
        val b = side(points, i, 1).coerceAtLeast(1e-6f)
        val before = 2 * ((i + n - 1) % n)
        val after = 2 * ((i + 1) % n)
        val x = (points[2 * i] - points[before]) / a + (points[2 * i] - points[after]) / b
        val y = (points[2 * i + 1] - points[before + 1]) / a + (points[2 * i + 1] - points[after + 1]) / b
        return if (abs(x) < 1e-3f && abs(y) < 1e-3f) 0f else atan2(x, -y)
    }

    /**
     * How far it is from ([x], [y]) along ([dx], [dy]) (length 1) to the line of the shape; NaN when that way
     * does not meet it.
     */
    fun wayTo(points: FloatArray, x: Float, y: Float, dx: Float, dy: Float): Float {
        val n = points.size / 2
        var best = Float.NaN
        for (i in 0 until n) {
            val j = (i + 1) % n
            val sx = points[2 * j] - points[2 * i]
            val sy = points[2 * j + 1] - points[2 * i + 1]
            val across = dx * sy - dy * sx
            if (abs(across) < 1e-6f) continue
            val px = points[2 * i] - x
            val py = points[2 * i + 1] - y
            val way = (px * sy - py * sx) / across
            val along = (px * dy - py * dx) / across
            if (way < 0f || along < -1e-3f || along > 1f + 1e-3f) continue
            if (best.isNaN() || way < best) best = way
        }
        return best
    }
}

/**
 * The pill beside a corner that is held: outside of the shape, so that it covers neither of the sides that
 * change, and never below the corner, where the hand lies. It goes along without a jump while the corner goes
 * around the shape; only for a corner straight below it has to choose a side, and keeps that for a while.
 */
@Stable
internal class PlaceOutside(private val distance: Float) : PillPlace {
    /** The corner (px). */
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)

    /** Where it stands as seen from there: radians, 0 is above, to the right positive. */
    var turn by mutableFloatStateOf(0f)
        private set
    private var toRight = false

    /** The way out of the shape is [outward] now, see [ShapeCorners.outward]; [begins]: another corner is held. */
    fun turnTo(outward: Float, begins: Boolean) {
        // below, both sides are equally good
        if (begins || abs(outward) < Math.PI.toFloat() - KEEPS) toRight = outward > 0f
        turn = min(abs(outward), FARTHEST) * if (toRight) 1f else -1f
    }

    override fun at(size: IntSize, room: PillRoom): Offset {
        val dx = sin(turn)
        val dy = -cos(turn)
        val hw = size.width / 2f
        val hh = size.height / 2f
        val away = distance + abs(dx) * hw + abs(dy) * hh
        val cx = x + dx * away
        val cy = y + dy * away
        val way = room.slide(cx, cy, 1f, 0f, size)
        if (!way.isNaN() && abs(way) <= hw / 2f) return Offset(cx + way - hw, cy - hh)
        // no room up there, or at that side
        return pillBeside(x, y, if (toRight) PillSide.RIGHT else PillSide.LEFT, distance, size, room)
    }

    private companion object {
        /** It is always more above the corner than beside it (60 degrees at most). */
        const val FARTHEST = 1.047f

        /** So near to straight below (radians) it stays on its side. */
        const val KEEPS = 0.3f
    }
}

/**
 * The dots at the corners of the one shape that is selected; they are there instead of the frame. A shape
 * says by itself whether it has corners to be pulled (`NativeEngine.shapePoints`): rectangles, ellipses, cut
 * and freehand ink have none.
 *
 * A corner in the hand ([hold], [pull]) takes nothing but itself along. It catches where the engine says so,
 * the pill says what is measured there, and the shape is drawn as wet [ink], which looks as it will on the
 * page. The page gets it when the corner is let go ([give]); a corner that is not to stay goes home.
 * One per selection, main thread.
 */
internal class ShapeHandles(private val c: CanvasEditorController) {
    private var id = 0L

    /** Where the corners lie on the page (pt), and where they are shown. Empty without corners. */
    private var lying = FloatArray(0)
    private var shown = lying
    private var pen = lying

    /** The corner in the hand, or the one that was there last. */
    private var held = 0
    private var gripX = 0f
    private var gripY = 0f
    private var grid: FloatArray? = null

    /** What the corner has caught, and where that is. */
    private var caught = 0
    private val at = FloatArray(2)

    /** The shape while it is not what the page has; null at all other times. */
    private var wet: WetStroke? = null
    private var isDrawn = false

    /** What is left of the way of a corner that goes home. */
    private val home = CanvasSprings.defaultSpatial()
    private var homeX = 0f
    private var homeY = 0f
    private val look = HeldLook()

    private val place = PlaceOutside(PILL_FROM_HANDLE_DP * c.density)

    /** What is measured at the corner: the length of its side or sides in mm, and the angle. */
    private var before = 0
    private var after = 0
    private var degrees = 0

    /** The selection has dots at its corners and no frame. */
    val isOn: Boolean get() = lying.isNotEmpty()

    /** It has an inside, and can be turned. */
    val isClosed: Boolean get() = lying.size > 4

    val count: Int get() = lying.size / 2

    val isAway: Boolean get() = wet != null

    /** What is measured at a corner can be read, in the hand or just let go. Snapshot state. */
    val isSaid: Boolean get() = c.pill.isSeenAt(place)

    /** Where the corners lie on the page (pt). */
    val places: FloatArray get() = lying.copyOf()

    /** Reads the corners of [id], the only thing that is selected on [ps]; 0 when there is more, or something else. */
    fun read(ps: PageSlot, id: Long) {
        val ep = ps.engine
        val points = (if (id == 0L || ep == null) null else c.engineCall { NativeEngine.shapePoints(ep.handle, id) }) ?: FloatArray(0)
        // somebody else has changed the page while a corner is held: that goes on
        if (isAway && id == this.id && points.contentEquals(lying)) return
        this.id = id
        lying = points
        shown = points.copyOf()
        pen = points.copyOf()
        wet = null
    }

    fun forget() {
        id = 0L
        lying = FloatArray(0)
        shown = lying
        pen = lying
        wet = null
        if (look.held) c.pill.hide()
        look.held = false
    }

    fun x(i: Int): Float = shown[2 * i]
    fun y(i: Int): Float = shown[2 * i + 1]

    /** How much larger the dot of the corner [i] is: 0 at rest, 1 in the hand. */
    fun held(i: Int): Float = if (i == held) look.value else 0f

    // ------------------------------------------------------------------ in the hand

    /** The corner [i] is taken hold of at ([x], [y]) (page pt). It says what is measured there also when it stays. */
    fun hold(ps: PageSlot, i: Int, x: Float, y: Float) {
        if (i !in 0 until count) return
        val again = look.held && held == i
        home.snapTo(0f)
        lying.copyInto(shown)
        lying.copyInto(pen)
        isDrawn = false
        held = i
        gripX = x(i) - x
        gripY = y(i) - y
        grid = ps.printedLines.forEngine()
        at[0] = x(i)
        at[1] = y(i)
        caught = snap(ps)
        look.held = true
        measure(ps, begins = !again)
        c.requestFrame()
    }

    /** The hand is at ([x], [y]) (page pt); it tells the corner where to be. */
    fun pull(ps: PageSlot, x: Float, y: Float) {
        if (!look.held) return
        pen[2 * held] = inside(x + gripX, ps.entity.width, lying[2 * held], ps)
        pen[2 * held + 1] = inside(y + gripY, ps.entity.height, lying[2 * held + 1], ps)
        val now = snap(ps)
        shown[2 * held] = at[0]
        shown[2 * held + 1] = at[1]
        if (now and caught.inv() != 0) c.feel(Tick.SOFT)
        caught = now
        if (wet == null) begin(ps)
        isDrawn = false
        measure(ps, begins = false)
    }

    /** [at] on a page that is [size] long; a corner that [lay] beside it already may lie there, and no farther. */
    private fun inside(at: Float, size: Float, lay: Float, ps: PageSlot) = if (ps.infinite) at else at.coerceIn(min(0f, lay), max(size, lay))

    /** Puts where the corner is into [at], and says what it has caught there: nothing beside the page. */
    private fun snap(ps: PageSlot): Int {
        val ep = ps.engine
        val now = (if (ep == null || !c.tools.snapFigures) null else c.engineCall { NativeEngine.shapeSnap(ep.handle, id, pen, held, grid, at) }) ?: 0
        if (now != 0 && at[0] == inside(at[0], ps.entity.width, lying[2 * held], ps) && at[1] == inside(at[1], ps.entity.height, lying[2 * held + 1], ps)) return now
        at[0] = pen[2 * held]
        at[1] = pen[2 * held + 1]
        return 0
    }

    private fun begin(ps: PageSlot) {
        val ep = ps.engine ?: return
        val brush = c.engineCall { NativeEngine.shapeBrush(ep.handle, id) } ?: return
        val argb = c.engineCall { NativeEngine.shapeColor(ep.handle, id) } ?: return
        val exact = (c.engineCall { NativeEngine.selectionInk(ep.handle) } ?: 0) and NativeEngine.INK_EXACT != 0
        wet = WetStroke(ps, argb, brush == NativeEngine.BRUSH_HIGHLIGHTER, brush == NativeEngine.BRUSH_PENCIL, exact)
    }

    /** The shape while it is shown otherwise than it is on the page, else null. [draw] brings it up to date. */
    val ink: WetStroke? get() = wet

    /** Brings [ink] to where the corners are shown. Once per frame, however often the hand has moved. */
    fun draw(ps: PageSlot) {
        val ep = ps.engine
        if (isDrawn || ep == null) return
        wet?.let { ink -> c.engineCall { NativeEngine.shapeOutline(ep.handle, id, shown) }?.let(ink::apply) }
        isDrawn = true
    }

    /** One undo step: the page has the shape as it is shown. The [ink] of that is done. False when nothing is different. */
    fun give(ps: PageSlot, dirty: FloatArray): Boolean {
        val ep = ps.engine
        if (!isAway || ep == null) return false
        draw(ps)
        if (c.engineCall { NativeEngine.shapeSetPoints(ep.handle, id, shown, dirty) } != true) return false
        shown.copyInto(lying)
        wet = null
        return true
    }

    /** Nothing is in the hand any more; [stays]: what is measured can be read for a moment, and is said by TalkBack. */
    fun letGo(stays: Boolean) {
        if (!look.held) return
        look.held = false
        if (stays) {
            c.pill.letGo()
            c.travel.say(words())
        } else {
            c.pill.hide()
        }
        c.requestFrame()
    }

    /** The corner sets out for where it lies; false when it is not seen on its way: then [beHome]. */
    fun goHome(moves: Boolean): Boolean {
        homeX = x(held) - lying[2 * held]
        homeY = y(held) - lying[2 * held + 1]
        if (!isAway || !moves || homeX == 0f && homeY == 0f) return false
        home.snapTo(1f)
        home.target = 0f
        c.requestFrame()
        return true
    }

    /** A corner is on its way home. */
    val isOnItsWay: Boolean get() = home.value != 0f

    /** The shape is as it lies on the page; so [ink] shows it from now on, for whoever still has that. */
    fun beHome(ps: PageSlot) {
        home.snapTo(0f)
        lying.copyInto(shown)
        isDrawn = false
        draw(ps)
        wet = null
    }

    /** Goes on by [dt] seconds; true while something moves. */
    fun step(dt: Float): Boolean {
        val grows = look.step(dt)
        if (!isOnItsWay) return grows
        if (!home.step(dt, REST, REST_SPEED)) home.snapTo(0f)
        shown[2 * held] = lying[2 * held] + homeX * home.value
        shown[2 * held + 1] = lying[2 * held + 1] + homeY * home.value
        isDrawn = false
        return true
    }

    // ------------------------------------------------------------------ the pill

    /** Says the length and the angle at the corner, if they are others than before, and goes along with it. */
    private fun measure(ps: PageSlot, begins: Boolean) {
        place.x = c.toScreenX(ps, x(held))
        place.y = c.toScreenY(ps, y(held))
        place.turnTo(ShapeCorners.outward(shown, held), begins)
        val before = mm(ShapeCorners.side(shown, held, -1))
        // two sides that have caught each other are said to be equal, wherever they are rounded
        val after = if (caught and NativeEngine.CORNER_EQUAL_SIDES != 0) before else mm(ShapeCorners.side(shown, held))
        val degrees = ShapeCorners.angle(shown, held).roundToInt()
        if (!begins && before == this.before && after == this.after && degrees == this.degrees && c.pill.isShown) return
        this.before = before
        this.after = after
        this.degrees = degrees
        if (isClosed) {
            c.pill.show("${cm(before)} · ${cm(after)} · $degrees°", place, widest = WIDEST_CORNER)
        } else {
            c.pill.show("${cm(before)} · $degrees°", place, widest = WIDEST_LINE)
        }
    }

    private fun words(): String = c.context.resources.run {
        if (isClosed) getQuantityString(R.plurals.shape_corner_spoken, degrees, cm(before), cm(after), degrees)
        else getQuantityString(R.plurals.shape_end_spoken, degrees, cm(before), degrees)
    }

    private fun mm(pt: Float) = (pt / SetSquareShape.PT_PER_MM).roundToInt()

    private fun cm(mm: Int) = "${measureNumber(mm / 10.0, decimals = 1, always = 1)} cm"

    private companion object {
        /** The rest of the way home that nobody sees, of all of it. */
        const val REST = 0.002f
        const val REST_SPEED = 0.05f

        /** The pill has room for these from the beginning, so that a number that grows does not move the others. */
        const val WIDEST_LINE = "00,0 cm · 00°"
        const val WIDEST_CORNER = "00,0 cm · 00,0 cm · 000°"
    }
}
