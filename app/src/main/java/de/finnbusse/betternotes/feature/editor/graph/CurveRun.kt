package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasSprings
import de.finnbusse.betternotes.feature.editor.canvas.PageHandle
import de.finnbusse.betternotes.feature.editor.canvas.SpringAxis
import kotlin.math.abs
import kotlin.math.hypot

/** What a finger that runs along a curve asks the engine, once per frame and on the main thread. */
internal interface CurveAsks {
    /** See [NativeEngine.plotNearest]. */
    fun nearest(term: String, view: DoubleArray, px: Double, py: Double, last: Double, way: Double, out: DoubleArray): Boolean

    /** See [NativeEngine.plotRunning]. */
    fun running(term: String, x: Double, decimalsX: Int, decimalsY: Int, dpPerY: Double, out: DoubleArray): Boolean

    /** The value of [term] at [x]; NaN where it has none. */
    fun value(term: String, x: Double): Double

    /** The engine of the app. */
    object Native : CurveAsks {
        private const val NEXT_TO = 1e-9
        private val four = DoubleArray(4)

        override fun nearest(term: String, view: DoubleArray, px: Double, py: Double, last: Double, way: Double, out: DoubleArray) =
            NativeEngine.plotNearest(term, view, px, py, last, way, out)

        override fun running(term: String, x: Double, decimalsX: Int, decimalsY: Int, dpPerY: Double, out: DoubleArray) =
            NativeEngine.plotRunning(term, x, decimalsX, decimalsY, dpPerY, out)

        // of a stretch that is next to nothing
        override fun value(term: String, x: Double): Double =
            if (NativeEngine.plotReach(term, x, x + NEXT_TO * maxOf(1.0, abs(x)), four)) four[0] else Double.NaN
    }
}

/** The part of the plane a graph shows, and how large it is on the screen. */
internal class CurveView(
    val left: Double, val right: Double, val low: Double, val high: Double,
    /** dp per unit of x and of y. */
    val dpX: Double, val dpY: Double,
    /** What a tick of the x axis stands for. */
    val tickX: Double,
) {
    val array = doubleArrayOf(left, right, low, high, dpX, dpY)

    fun has(y: Double) = y in low..high

    override fun equals(other: Any?) = other is CurveView && array.contentEquals(other.array) && tickX == other.tickX
    override fun hashCode() = array.contentHashCode()
}

/** A point on a curve as a finger has it: caught on a [place] or a [tick], or free. */
internal class CurvePoint {
    var x = Double.NaN
        internal set
    var y = Double.NaN
        internal set
    var place: CurvePlace? = null
        internal set

    /** In ticks from the origin, halves too; NaN when no tick has it. */
    var tick = Double.NaN
        internal set
    val isCaught: Boolean get() = place != null || !tick.isNaN()
}

/**
 * A finger runs along one curve. Its own place there goes on underneath, whatever [point] is caught by. The
 * units are those of the axes, y goes up; main thread.
 */
internal class CurveRun(private val asks: CurveAsks) {
    val point = CurvePoint()

    /** What can be caught, for the small points on the curve. */
    var beads: List<Beads.Bead> = emptyList()
        private set

    /** How far the finger was from the curve when it came down, in dp. */
    var distance = Float.NaN
        private set

    private var term = ""
    private var view: CurveView? = null
    private var places: CurvePlaces = CurvePlaces.NONE
    private var catch = CurveCatch(1f)
    private val speed = FingerSpeed()
    private val found = DoubleArray(3)
    private var last = Double.NaN
    private var fingerX = 0.0
    private var fingerY = 0.0

    /** The curve is that of [term] from now on, with [places] on it. While a finger is down they can change below it. */
    fun on(term: String, view: CurveView, places: CurvePlaces) {
        if (term == this.term && view == this.view && places === this.places) return
        if (view.dpX * view.tickX != this.view?.let { it.dpX * it.tickX }) catch = CurveCatch((view.dpX * view.tickX).toFloat())
        this.term = term
        this.view = view
        this.places = places
        beads = Beads.apart(places.places.filter { view.has(it.y) }.map { Beads.Bead(it, (it.x * view.dpX).toFloat(), (-it.y * view.dpY).toFloat()) })
    }

    /** A finger comes down at ([x], [y]). False when there is nothing of the curve on the axes. */
    fun begin(x: Double, y: Double, ms: Long): Boolean {
        val view = view ?: return false
        last = Double.NaN
        speed.clear()
        catch = CurveCatch((view.dpX * view.tickX).toFloat())
        if (!asks.nearest(term, view.array, x, y, Double.NaN, 0.0, found)) return false
        distance = found[2].toFloat()
        fingerX = x
        fingerY = y
        settle(speed.add((x * view.dpX).toFloat(), (y * view.dpY).toFloat(), ms))
        return true
    }

    /** The finger is at ([x], [y]). True when it has caught something it had not before. */
    fun move(x: Double, y: Double, ms: Long): Boolean {
        val view = view ?: return false
        val way = hypot((x - fingerX) * view.dpX, (y - fingerY) * view.dpY)
        // nothing there to go on: the point waits, and the finger may have gone far when there is
        if (!asks.nearest(term, view.array, x, y, last, way, found)) return false
        fingerX = x
        fingerY = y
        return settle(speed.add((x * view.dpX).toFloat(), (y * view.dpY).toFloat(), ms))
    }

    /** Lets the point be at [found], or on what it has caught. */
    private fun settle(speed: Float): Boolean {
        val view = view!!
        last = found[0]
        val caught = catch.move((found[0] * view.dpX).toFloat(), (-found[1] * view.dpY).toFloat(), found[0] / view.tickX, beads, speed) { tick ->
            (tick * view.tickX).let { it >= view.left && it <= view.right && view.has(asks.value(term, it)) }
        }
        val place = catch.place
        point.place = place
        point.tick = catch.tick
        point.x = place?.x ?: if (catch.tick.isNaN()) found[0] else catch.tick * view.tickX
        point.y = place?.y ?: if (catch.tick.isNaN()) found[1] else asks.value(term, point.x)
        return caught
    }
}

/**
 * What is seen on a curve while a finger runs along it: the point, and small points where it can be caught.
 * Belongs to the overlay.
 */
internal class RunLook(density: Float) {
    /** One small point, that comes and goes by its size. */
    private class Dot(val bead: Beads.Bead) {
        val size: SpringAxis = CanvasSprings.fastSpatial().apply { snapTo(SMALL) }
        var isSeen = false
        val isThere: Boolean get() = isSeen || size.value > SMALL

        fun step(dt: Float, isSeen: Boolean, glides: Boolean): Boolean {
            this.isSeen = isSeen
            size.target = if (isSeen) 1f else SMALL
            if (!glides) size.snapTo(size.target)
            val moves = (size.value != size.target || size.velocity != 0f) && size.step(dt, REST, REST * 10)
            // on its way out nobody wants to see it swing back
            if (!isSeen && size.value <= SMALL) size.snapTo(SMALL)
            return moves && isThere
        }
    }

    private val handle = PageHandle(density)
    private var dots = emptyList<Dot>()
    private var beads: List<Beads.Bead> = emptyList()

    /** Those that are there now. */
    val seen: List<CurvePlace> get() = dots.filter { it.isSeen }.map { it.bead.place }

    /** The small points are those of [run]; null: they are gone at once. */
    fun show(run: CurveRun?) {
        val next = run?.beads.orEmpty()
        if (next === beads) return
        beads = next
        dots = next.map { bead -> dots.firstOrNull { it.bead.place === bead.place }?.let { old -> Dot(bead).also { it.size.snapTo(old.size.value) } } ?: Dot(bead) }
    }

    /** Goes on by [dt] seconds, with the point at ([x], [y]) in dp from the origin; true while something moves. */
    fun step(dt: Float, x: Float, y: Float, glides: Boolean): Boolean {
        var moves = false
        for (i in dots.indices) if (dots[i].step(dt, Beads.isSeen(dots[i].bead, dots.size, x, y), glides)) moves = true
        return moves
    }

    /** Draws the small points, with the origin at ([x], [y]) px. */
    fun drawDots(canvas: Canvas, x: Float, y: Float, density: Float, color: Int, paper: Int, isSmall: Boolean) {
        for (i in dots.indices) {
            val d = dots[i]
            if (d.isThere) handle.drawDot(canvas, x + d.bead.x * density, y + d.bead.y * density, BEAD_DP * d.size.value, if (isSmall) RIM_SMALL_DP else PageHandle.RING_DP, color, paper)
        }
    }

    /** Draws the point at ([x], [y]) px. [held]: how large it is, from the point of a tangent at rest (0) to one in the hand (1). */
    fun drawPoint(canvas: Canvas, x: Float, y: Float, color: Int, paper: Int, held: Float, alpha: Float, isSmall: Boolean) = handle.drawPoint(
        canvas, x, y, color, paper, held, alpha, if (isSmall) HELD_SMALL_DP else PageHandle.HELD_DP, if (isSmall) RIM_SMALL_DP else PageHandle.RING_DP,
    )

    companion object {
        private const val BEAD_DP = 3f

        /** A small point begins and ends with so much of its size. */
        private const val SMALL = 0.6f
        private const val REST = 0.004f

        /** On a graph whose y axis is lower than this the point in the hand is smaller: it would cover most of a tick. */
        const val SMALL_GRAPH_DP = 320f
        private const val HELD_SMALL_DP = 6f
        private const val RIM_SMALL_DP = 1f
    }
}
