package de.finnbusse.betternotes.feature.editor.canvas

import android.animation.ValueAnimator
import android.os.SystemClock
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.chrome.MeasureSign
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The set square in mm of the page. Its zero mark is the origin, the long edge runs along x, the
 * tip lies above it; it is turned clockwise about the zero mark.
 */
internal object SetSquareShape {
    /** Half of the long edge, which is also the height. */
    const val HALF_MM = 80f

    /** Half of one of the two shorter edges; so far their middles are from the zero mark too. */
    const val HALF_LEG_MM = 56.568542f

    /** What counts as its middle lies so far above the zero mark. */
    const val MIDDLE_MM = 27f

    /** Radius of the ring with the degrees. */
    const val RING_MM = 50f

    /** The cross stands so far above the zero mark, between the ring and the tip. */
    const val CROSS_MM = 63.2f

    /** The other place it can have, within the ring: so far beside the middle line and above the zero mark, free of what is printed there. */
    const val INNER_CROSS_X_MM = 18f
    const val INNER_CROSS_Y_MM = 26f

    const val PT_PER_MM = NativeEngine.SET_SQUARE_LENGTH / (2 * HALF_MM)

    /** How far the direction of an edge (`NativeEngine.SET_SQUARE_*_EDGE`) is turned from that of the long one. */
    fun edgeTurn(edge: Int): Float = when (edge) {
        NativeEngine.SET_SQUARE_LEFT_EDGE -> -45f
        NativeEngine.SET_SQUARE_RIGHT_EDGE -> 45f
        else -> 0f
    }
}

/** Where the page of the set square lies on the canvas just now. Everything in px of the canvas unless it says pt. */
internal class PageSight {
    var left = 0f
        private set
    var top = 0f
        private set

    /** px per pt of the page. */
    var scale = 1f
        private set

    /** The size of the canvas. */
    var width = 0f
        private set
    var height = 0f
        private set

    /** Where the page ends; a board has no end. */
    var right = 0f
        private set
    var bottom = 0f
        private set

    /** The page of [pageWidth] x [pageHeight] pt (0 for a board) has its corner at ([left], [top]). True when that is new. */
    fun set(left: Float, top: Float, scale: Float, width: Float, height: Float, pageWidth: Float, pageHeight: Float): Boolean {
        val r = if (pageWidth > 0f) left + pageWidth * scale else Float.POSITIVE_INFINITY
        val b = if (pageHeight > 0f) top + pageHeight * scale else Float.POSITIVE_INFINITY
        if (left == this.left && top == this.top && scale == this.scale && width == this.width && height == this.height && r == right && b == bottom) return false
        this.left = left
        this.top = top
        this.scale = scale
        this.width = width
        this.height = height
        right = r
        bottom = b
        return true
    }

    val isBoard: Boolean get() = right == Float.POSITIVE_INFINITY

    fun pageX(x: Float): Float = (x - left) / scale
    fun pageY(y: Float): Float = (y - top) / scale
    fun screenX(px: Float): Float = left + px * scale
    fun screenY(py: Float): Float = top + py * scale

    // The part of the page that is in view.
    val seenLeft: Float get() = max(0f, if (isBoard) 0f else left)
    val seenTop: Float get() = max(0f, if (isBoard) 0f else top)
    val seenRight: Float get() = min(width, right)
    val seenBottom: Float get() = min(height, bottom)
}

/**
 * Where the set square lies and what it is doing: it is moved and turned by fingers, catches
 * angles and lines through the engine, glides, and goes. No views, no clock and no page: it is
 * driven by positions of pointers (px of the canvas) and by [step], and [sight] says where the page
 * is; whoever calls it fills that before. Main thread, no allocation after it was made.
 *
 * Coming: [come]. Fingers: [dragBegin], [dragMove] …, a second one [pairBegin], [pairMove] …,
 * [pairEnd], then [dragMove] again, and at last [end], [takeBack] or [cancel]. After each of them
 * [isMoving] says whether frames are needed; then [step] with every frame until it says false.
 *
 * What is seen is [x], [y], [turn]; [pose] is what it settles on. Between the two are springs and
 * a glide, which only ever run out: the finger itself moves it 1:1.
 */
internal class SetSquareState(
    private val density: Float,
    private val sight: PageSight,
    private val engine: Catches,
    private val told: Told,
    private val animated: () -> Boolean = ValueAnimator::areAnimatorsEnabled,
    /** Milliseconds, of any clock that never goes back. */
    private val now: () -> Long = SystemClock::uptimeMillis,
) {
    /** `NativeEngine.setSquareSnap` for its page: puts what is shown for [raw] into [shown] and returns what was caught. */
    fun interface Catches {
        fun snap(raw: FloatArray, pivotX: Float, pivotY: Float, settle: Boolean, shown: FloatArray): Int
    }

    /** What the hand should feel. */
    interface Told {
        /** It has caught an angle, the last line or a printed line; once per catch. */
        fun caught()

        /** Let go now it would be put away. */
        fun wouldGo()
    }

    enum class Phase { HERE, GOING, GONE }

    var phase = Phase.HERE
        private set

    /** Where it lies: `x, y` (page pt) and clockwise degrees from 0 to 360, for the engine. */
    val pose = FloatArray(3)

    /** Where the fingers have put it, before anything has caught it. */
    private val raw = FloatArray(3)

    /** [pose] when the first finger came, and when that was. */
    private val before = FloatArray(3)
    private var since = 0L

    /** Two fingers have had it since. */
    private var byTwo = false

    /** The printed lines of its page as the engine takes them; to tell one line from the next. */
    var grid: FloatArray? = null

    /** Direction in degrees of the last line on the page, NaN when it is not known; for the sign in front of the angle. */
    var lastLine = Float.NaN

    // How far what is seen is still away from the pose.
    private val offX = SpringAxis(CATCH_STIFFNESS, CATCH_DAMPING)
    private val offY = SpringAxis(CATCH_STIFFNESS, CATCH_DAMPING)
    private val offTurn = SpringAxis(CATCH_STIFFNESS, CATCH_DAMPING)
    private var glideX = 0f
    private var glideY = 0f

    val x: Float get() = pose[0] + offX.value + glideX
    val y: Float get() = pose[1] + offY.value + glideY
    val turn: Float get() = around(pose[2] + offTurn.value)

    // ---- how it looks: 0..1 each, for the painter
    private val alphaAxis = CanvasSprings.defaultEffects()
    private val sizeAxis = CanvasSprings.defaultSpatial()
    private val heldAxis = CanvasSprings.fastEffects()
    private val awayAxis = CanvasSprings.fastEffects()
    private val readAxis = CanvasSprings.fastEffects()
    private val innerAxis = CanvasSprings.fastEffects()
    private val flatRightAxis = CanvasSprings.fastEffects()
    private val flatLeftAxis = CanvasSprings.fastEffects()
    private val flipAxis = CanvasSprings.fastEffects()
    private val inkedAxis = CanvasSprings.fastEffects()

    /** Opacity of all of it: while it comes and goes, and while letting go would put it away. */
    val alpha: Float get() = alphaAxis.value * (1f - (1f - AWAY_ALPHA) * awayAxis.value)

    /** Its size while it comes and goes; 1 = true to scale. */
    val size: Float get() = sizeAxis.value

    /** In the hand it is clearer. */
    val held: Float get() = heldAxis.value

    /** The horizontal of the page and the degrees up to it. */
    val read: Float get() = readAxis.value

    /** Which row of degrees is read: 0 the outer one, 1 the inner one. */
    val inner: Float get() = innerAxis.value

    /** The horizontal runs along the centimetres of the right or the left half. */
    val flatRight: Float get() = flatRightAxis.value
    val flatLeft: Float get() = flatLeftAxis.value

    /** 1 = every numeral is turned by 180 degrees, so that none stands on its head. */
    val flip: Float get() = flipAxis.value

    /** The millimetres that were drawn, from [inkedFrom] to [inkedTo] mm along the long edge. */
    val inked: Float get() = inkedAxis.value
    var inkedFrom = 0f
        private set
    var inkedTo = 0f
        private set

    /** Fingers on it. */
    var fingers = 0
        private set

    /** The angle is being said: from the second finger until the pill goes ([angleRead]). */
    var saysAngle = false
        private set

    /** The whole degrees between the long edge and the horizontal of the page, 0 to 90. */
    val degrees: Int get() = (pose[2].roundToInt() % 180).let { min(it, 180 - it) }

    /** How the long edge lies to the last line, once that has caught it. */
    var sign: MeasureSign? = null
        private set

    val isLeaving: Boolean get() = phase != Phase.HERE

    /** It lies still at its place: nobody holds it and nothing moves it. How it looks may still change. */
    val isPlaced: Boolean get() = phase == Phase.HERE && fingers == 0 && !isUnderWay && alphaAxis.isStill && sizeAxis.isStill

    /** It lies still and shows nothing but its print. */
    val isPlain: Boolean
        get() = isPlaced && held == 0f && awayAxis.value == 0f && read == 0f && inner == 0f && flatRight == 0f && flatLeft == 0f && flipAxis.isStill

    private val isUnderWay: Boolean
        get() = glideX != 0f || glideY != 0f || !offX.isStill || !offY.isStill || !offTurn.isStill

    /** Frames are needed: for the glass itself, or for the millimetres that were drawn. */
    val isMoving: Boolean get() = glassMoves || inkMoves
    val glassMoves: Boolean
        get() = phase != Phase.GONE && (isUnderWay || !alphaAxis.isStill || !sizeAxis.isStill || !heldAxis.isStill || !awayAxis.isStill ||
            !readAxis.isStill || !innerAxis.isStill || !flatRightAxis.isStill || !flatLeftAxis.isStill || !flipAxis.isStill)
    val inkMoves: Boolean get() = phase != Phase.GONE && !inkedAxis.isStill

    // ---- the hand
    /** From the zero mark to the finger, in pt. */
    private var gripX = 0f
    private var gripY = 0f

    /** After turning the finger that is left has not moved yet; it was at ([waitX], [waitY]). */
    private var waits = false
    private var waitX = 0f
    private var waitY = 0f

    /** The pose with which two fingers began, their middle (pt) and their direction (radians). */
    private val pair = FloatArray(3)
    private var pairX = 0f
    private var pairY = 0f
    private var pairTurn = 0f
    private var middleX = 0f
    private var middleY = 0f

    /** What holds it: the angle, and the printed lines an edge lies on; NaN = nothing. */
    private var heldTurn = Float.NaN
    private var heldX = Float.NaN
    private var heldY = Float.NaN
    private var lineX = Float.NaN
    private var lineY = Float.NaN

    /** By how much what holds it has corrected the fingers: [pose] - [raw]. */
    private var fixX = 0f
    private var fixY = 0f
    private var fixTurn = 0f

    /** From here on the fingers go on from where it lies. */
    private fun takeUp() {
        pose.copyInto(raw)
        fixX = 0f
        fixY = 0f
        fixTurn = 0f
    }

    /** Lies down at ([x], [y]) pt, turned by [turn] degrees. */
    fun come(x: Float, y: Float, turn: Float = 0f) {
        phase = Phase.HERE
        pose[0] = x
        pose[1] = y
        pose[2] = around(turn)
        stop()
        alphaAxis.snapTo(0f)
        sizeAxis.snapTo(SMALL)
        alphaAxis.goTo(1f)
        sizeAxis.goTo(1f)
        flipAxis.snapTo(if (this.turn > FLIPS_FROM && this.turn < FLIPS_TO) 1f else 0f)
    }

    /** Its middle has been in view since it was taken: only then can it be pushed off the page. */
    private var canGo = false

    /** The first finger is on it at ([sx], [sy]). What glides stops under it. */
    fun dragBegin(sx: Float, sy: Float) {
        if (isLeaving) return
        pose[0] += glideX
        pose[1] += glideY
        glideX = 0f
        glideY = 0f
        pose.copyInto(before)
        since = now()
        byTwo = false
        takeUp()
        canGo = isMiddleInView(0f, 0f)
        waits = false
        fingers = 1
        grip(sx, sy)
        // what it lies on already is not caught once more
        heldTurn = pose[2]
        findLines()
        heldX = lineX
        heldY = lineY
        heldAxis.goTo(1f)
    }

    private fun grip(sx: Float, sy: Float) {
        gripX = sight.pageX(sx) - raw[0]
        gripY = sight.pageY(sy) - raw[1]
    }

    /** The one finger that holds it is at ([sx], [sy]). */
    fun dragMove(sx: Float, sy: Float) {
        if (fingers != 1) return
        if (waits) {
            if (hypot(sx - waitX, sy - waitY) < LEFT_FINGER_DP * density) return
            waits = false
            grip(sx, sy)
        }
        raw[0] = sight.pageX(sx) - gripX
        raw[1] = sight.pageY(sy) - gripY
        catch(sight.pageX(sx), sight.pageY(sy), turning = false, settle = false)
        look()
    }

    /** A second finger is there: from now on it is turned and moved about the middle of the two. */
    fun pairBegin(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (isLeaving || fingers == 0) return
        fingers = 2
        byTwo = true
        waits = false
        saysAngle = true
        sign = null
        raw.copyInto(pair)
        pairX = sight.pageX((x0 + x1) / 2)
        pairY = sight.pageY((y0 + y1) / 2)
        pairTurn = atan2(y1 - y0, x1 - x0)
        middleX = pairX
        middleY = pairY
        aim()
    }

    fun pairMove(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (fingers != 2) return
        middleX = sight.pageX((x0 + x1) / 2)
        middleY = sight.pageY((y0 + y1) / 2)
        val by = atan2(y1 - y0, x1 - x0) - pairTurn
        val c = cos(by)
        val s = sin(by)
        val ax = pair[0] - pairX
        val ay = pair[1] - pairY
        raw[0] = middleX + c * ax - s * ay
        raw[1] = middleY + s * ax + c * ay
        raw[2] = pair[2] + Math.toDegrees(by.toDouble()).toFloat()
        catch(middleX, middleY, turning = true, settle = false)
        look()
    }

    /** One of the two has left; the other one, at ([sx], [sy]), holds it on. The angle settles now. */
    fun pairEnd(sx: Float, sy: Float) {
        if (fingers != 2) return
        settleTurn()
        fingers = 1
        // Lifting one finger moves the other a little: that must not push it off its place.
        waits = true
        waitX = sx
        waitY = sy
    }

    private fun settleTurn() {
        catch(middleX, middleY, turning = true, settle = true)
        takeUp()
        aim()
    }

    /** Let go with a speed of ([vx], [vy]) px/s: it stays, glides to where it comes to rest, or goes. */
    fun end(vx: Float, vy: Float) {
        if (fingers == 0) return
        if (fingers == 2) settleTurn()
        fingers = 0
        heldAxis.goTo(0f)
        val slow = waits || hypot(vx, vy) < STANDS_DP * density
        val wayX = if (slow) 0f else vx / FRICTION
        val wayY = if (slow) 0f else vy / FRICTION
        if (canGo && (!isMiddleInView(0f, 0f) || !isMiddleInView(wayX, wayY))) {
            slide(wayX, wayY)
            fade()
            return
        }
        awayAxis.goTo(0f)
        if (slow) return
        // where it comes to rest it may lie on a printed line: then it glides exactly there
        val fromX = pose[0]
        val fromY = pose[1]
        raw[0] = fromX + wayX / sight.scale
        raw[1] = fromY + wayY / sight.scale
        raw[2] = pose[2]
        lay()
        if (animated()) {
            glideX = fromX - pose[0]
            glideY = fromY - pose[1]
        }
    }

    /** Puts [pose] to [raw], or onto the printed line beside it. */
    private fun lay() {
        val turn = raw[2]
        pose.fill(Float.NaN)
        engine.snap(raw, raw[0], raw[1], false, pose)
        if (pose[2] != turn || pose[0].isNaN()) raw.copyInto(pose)
    }

    /** It was only touched. */
    fun takeBack() {
        if (fingers == 0) return
        val fromX = x
        val fromY = y
        val fromTurn = pose[2] + offTurn.value
        before.copyInto(pose)
        fingers = 0
        saysAngle = false
        heldAxis.goTo(0f)
        awayAxis.goTo(0f)
        if (animated()) {
            offX.value = fromX - pose[0]
            offY.value = fromY - pose[1]
            offTurn.value = nearestTurn(fromTurn - pose[2])
        }
        aim()
    }

    /**
     * The touch was not let go: the pen has come, or it was the hand. It stays where it was put, by
     * however little, and is held there while a line is drawn. Only what the hand that writes has
     * shifted goes back: that comes as one touch, just before the pen, and does not go far.
     */
    fun cancel() {
        if (fingers == 0) return
        val hand = !byTwo && now() - since < HAND_MS && hypot(pose[0] - before[0], pose[1] - before[1]) * sight.scale < HAND_DP * density
        if (hand || !isMiddleInView(0f, 0f)) takeBack() else end(0f, 0f)
    }

    /** Turns it by whole degrees about its zero mark, without fingers. */
    fun turnBy(by: Int) {
        if (isLeaving || fingers != 0) return
        val from = pose[2] + offTurn.value
        pose[2] = around(pose[2].roundToInt() + by.toFloat())
        saysAngle = true
        sign = null
        if (animated()) offTurn.value = nearestTurn(from - pose[2])
        aim()
    }

    /** The pill with the angle has gone, and with it what belongs to it. */
    fun angleRead() {
        saysAngle = false
        aim()
    }

    /** The cross or the switch: it goes where it lies. */
    fun leave() {
        if (isLeaving) return
        fingers = 0
        sizeAxis.stiffness = CanvasSprings.fastEffects().stiffness
        sizeAxis.dampingRatio = 1f
        sizeAxis.goTo(SMALL)
        fade()
    }

    private fun fade() {
        phase = Phase.GOING
        saysAngle = false
        alphaAxis.stiffness = CanvasSprings.fastEffects().stiffness
        alphaAxis.goTo(0f)
        if (alphaAxis.isStill) phase = Phase.GONE
        aim()
    }

    /** Goes on by itself for so many px. */
    private fun slide(wayX: Float, wayY: Float) {
        val dx = wayX / sight.scale
        val dy = wayY / sight.scale
        pose[0] += dx
        pose[1] += dy
        if (animated()) {
            glideX -= dx
            glideY -= dy
        }
    }

    /** A stroke begins: from now on nothing about it moves or fades, wherever that has got to. */
    fun stand() {
        pose[0] += glideX
        pose[1] += glideY
        stop()
        saysAngle = false
        aim()
        for (a in looks) a.snapTo(a.target)
        inkedAxis.snapTo(0f)
        if (phase == Phase.GOING) phase = Phase.GONE
    }

    private fun stop() {
        glideX = 0f
        glideY = 0f
        offX.snapTo(0f)
        offY.snapTo(0f)
        offTurn.snapTo(0f)
    }

    /** A line along the long edge covers [from] to [to] mm. */
    fun ink(from: Float, to: Float) {
        inkedFrom = from
        inkedTo = to
        inkedAxis.snapTo(1f)
    }

    /** The marks of the line go; [now] = the line left no ink. */
    fun inkRead(now: Boolean = false) {
        if (now) inkedAxis.snapTo(0f) else inkedAxis.goTo(0f)
    }

    private val looks = arrayOf(alphaAxis, sizeAxis, heldAxis, awayAxis, readAxis, innerAxis, flatRightAxis, flatLeftAxis, flipAxis, inkedAxis)

    /** Goes on by [dt] seconds; true while something moves. */
    fun step(dt: Float): Boolean {
        if (phase == Phase.GONE) return false
        val turns = !offTurn.isStill
        offX.run(dt, PLACE_REST, PLACE_REST_SPEED)
        offY.run(dt, PLACE_REST, PLACE_REST_SPEED)
        offTurn.run(dt, TURN_REST, TURN_REST_SPEED)
        if (glideX != 0f || glideY != 0f) {
            val left = exp(-FRICTION * dt)
            glideX *= left
            glideY *= left
            if (hypot(glideX, glideY) * sight.scale < GLIDE_REST_DP * density) {
                glideX = 0f
                glideY = 0f
            }
        }
        if (turns) aim()
        for (a in looks) a.run(dt, LOOK_REST, LOOK_REST_SPEED)
        if (phase == Phase.GOING && alphaAxis.value <= GONE_ALPHA) phase = Phase.GONE
        return isMoving
    }

    // ---- catching

    /**
     * Lets the engine show what the fingers have put to [raw]. When something else holds it than
     * before, what is seen stays and moves into its new place with a spring.
     */
    private fun catch(pivotX: Float, pivotY: Float, turning: Boolean, settle: Boolean) {
        val byX = fixX
        val byY = fixY
        val byTurn = fixTurn
        var caught = engine.snap(raw, pivotX, pivotY, settle, pose)
        if (!turning && pose[2] != raw[2]) {
            // it is only moved: whatever lies near its angle, that stays
            raw.copyInto(pose)
            caught = 0
        }
        val turn = if (caught and ANGLES != 0) pose[2] else if (turning) Float.NaN else heldTurn
        if (caught and NativeEngine.SET_SQUARE_SNAP_GRID != 0) findLines() else {
            lineX = Float.NaN
            lineY = Float.NaN
        }
        val fresh = isNew(turn, heldTurn) || isNew(lineX, heldX) || isNew(lineY, heldY)
        val other = fresh || turn.isNaN() != heldTurn.isNaN() || lineX.isNaN() != heldX.isNaN() || lineY.isNaN() != heldY.isNaN()
        heldTurn = turn
        heldX = lineX
        heldY = lineY
        if (turning) sign = if (caught and NativeEngine.SET_SQUARE_SNAP_LINE != 0) signTo(pose[2], lastLine) else null
        fixX = pose[0] - raw[0]
        fixY = pose[1] - raw[1]
        fixTurn = nearestTurn(pose[2] - raw[2])
        if ((other || settle) && animated()) {
            offX.value += byX - fixX
            offY.value += byY - fixY
            offTurn.value += byTurn - fixTurn
        }
        if (fresh && !settle) told.caught()
    }

    /** Something holds it that did not hold it before. */
    private fun isNew(now: Float, then: Float): Boolean = !now.isNaN() && !(abs(now - then) < SAME)

    /** The printed lines ([lineX] upright, [lineY] level) on which an edge of [pose] lies. */
    private fun findLines() {
        lineX = Float.NaN
        lineY = Float.NaN
        val g = grid ?: return
        val turn = pose[2]
        if (turn % 45f != 0f) return
        if (turn % 90f == 0f) {
            if (turn % 180f == 0f) lineY = onLine(pose[1], g[1], g[3]) else lineX = onLine(pose[0], g[0], g[2])
            return
        }
        // the two shorter edges lie along the page: both lines go through the tip
        val a = Math.toRadians(turn.toDouble())
        val up = SetSquareShape.HALF_MM * SetSquareShape.PT_PER_MM
        lineX = onLine(pose[0] + up * sin(a).toFloat(), g[0], g[2])
        lineY = onLine(pose[1] - up * cos(a).toFloat(), g[1], g[3])
    }

    private fun onLine(at: Float, first: Float, apart: Float): Float {
        if (apart <= 0f) return Float.NaN
        val line = first + ((at - first) / apart).roundToInt() * apart
        return if (abs(line - at) < SAME) line else Float.NaN
    }

    // ---- what follows from where it lies

    /**
     * Its middle is on the part of the page in view when it is moved by ([dx], [dy]) px from where
     * it is seen. Zoomed in so far that the middle is more than [MIDDLE_DP] from the edges, everything
     * that far inside them is the middle: a small triangle around the point. Otherwise an edge could
     * not be drawn along in a large zoom without the glass being put away.
     */
    private fun isMiddleInView(dx: Float, dy: Float): Boolean {
        val l = sight.seenLeft
        val t = sight.seenTop
        val r = sight.seenRight
        val b = sight.seenBottom
        if (l > r || t > b) return false
        val mm = SetSquareShape.PT_PER_MM * sight.scale
        val height = SetSquareShape.MIDDLE_MM * mm
        val grown = max(0f, 1f - MIDDLE_DP * density / height)
        val a = Math.toRadians(turn.toDouble())
        // along the long edge and up to the tip, 1 px long
        val ax = cos(a).toFloat()
        val ay = sin(a).toFloat()
        val ux = ay
        val uy = -ax
        val x = sight.screenX(x) + dx + ux * height
        val y = sight.screenY(y) + dy + uy * height
        // from the middle to the ends of the long edge and to the tip
        val half = SetSquareShape.HALF_MM * mm * grown
        val down = height * grown
        val up = half - down
        val x0 = x - ax * half - ux * down
        val y0 = y - ay * half - uy * down
        val x1 = x + ax * half - ux * down
        val y1 = y + ay * half - uy * down
        val x2 = x + ux * up
        val y2 = y + uy * up
        if (max(x0, max(x1, x2)) < l || min(x0, min(x1, x2)) > r || max(y0, max(y1, y2)) < t || min(y0, min(y1, y2)) > b) return false
        // all of the view lies beyond one of its sides
        return !isBeyond(-ux, -uy, x0, y0, l, t, r, b) && !isBeyond(ax + ux, ay + uy, x1, y1, l, t, r, b) && !isBeyond(ux - ax, uy - ay, x0, y0, l, t, r, b)
    }

    /** The rectangle lies wholly on the side to which ([nx], [ny]) points of the line through ([px], [py]). */
    private fun isBeyond(nx: Float, ny: Float, px: Float, py: Float, l: Float, t: Float, r: Float, b: Float): Boolean =
        ((if (nx > 0f) l else r) - px) * nx + ((if (ny > 0f) t else b) - py) * ny > 0f

    /** After it was moved: whether it would go now, and what the ring shows. */
    private fun look() {
        val seen = isMiddleInView(0f, 0f)
        if (seen) canGo = true
        val out = canGo && !seen
        if (out && awayAxis.target == 0f) told.wouldGo()
        awayAxis.goTo(if (out) 1f else 0f)
        aim()
    }

    private fun aim() {
        val t = turn
        val d = t % 180f
        val on = saysAngle && d > NO_ANGLE && d < 180f - NO_ANGLE
        readAxis.goTo(if (on) 1f else 0f)
        innerAxis.goTo(if (on && d > 90f) 1f else 0f)
        flatRightAxis.goTo(if (on && d < FLAT) 1f else 0f)
        flatLeftAxis.goTo(if (on && d > 180f - FLAT) 1f else 0f)
        if (t > FLIPS_FROM && t < FLIPS_TO) flipAxis.goTo(1f) else if (t < FLIPS_BACK_BELOW || t > FLIPS_BACK_ABOVE) flipAxis.goTo(0f)
    }

    private fun SpringAxis.goTo(to: Float) {
        if (animated()) target = to else snapTo(to)
    }

    private val SpringAxis.isStill: Boolean get() = value == target && velocity == 0f

    private fun SpringAxis.run(dt: Float, rest: Float, restSpeed: Float) {
        if (!isStill) step(dt, rest, restSpeed)
    }

    companion object {
        /** It moves into what has caught it, and onto the whole degree. */
        const val CATCH_STIFFNESS = 420f
        const val CATCH_DAMPING = 0.92f

        /** Its middle is never farther from the edges than this, dp: as far as on a page that is as wide as a tablet. See [isMiddleInView]. */
        private const val MIDDLE_DP = 162f

        /** Opacity while letting go would put it away. */
        const val AWAY_ALPHA = 0.4f

        /** Its size when it begins to come and when it has gone. */
        const val SMALL = 0.94f

        /** How fast it loses its speed, per second. */
        const val FRICTION = 4.2f

        /** Slower than this (dp/s) it stands. */
        const val STANDS_DP = 120f

        /** Under this angle the horizontal runs along the centimetres. */
        const val FLAT = 10f

        /** Below this there is no angle to show, in degrees. */
        const val NO_ANGLE = 0.05f

        // Where the numerals turn over, and where they turn back: apart, so that nothing flickers.
        const val FLIPS_FROM = 100f
        const val FLIPS_TO = 260f
        const val FLIPS_BACK_BELOW = 80f
        const val FLIPS_BACK_ABOVE = 280f

        /** After turning the finger that is left moves it only once it has gone this far. */
        const val LEFT_FINGER_DP = 6f

        /** The hand that writes lies down so shortly before the pen, and shifts what is under it by less than this. */
        const val HAND_MS = 400L
        const val HAND_DP = 16f

        /** The same printed line, or the same angle. */
        private const val SAME = 0.02f
        private const val PLACE_REST = 0.01f
        private const val PLACE_REST_SPEED = 0.5f
        private const val TURN_REST = 0.004f
        private const val TURN_REST_SPEED = 0.1f
        private const val GLIDE_REST_DP = 0.15f
        private const val LOOK_REST = 0.003f
        private const val LOOK_REST_SPEED = 0.05f
        private const val GONE_ALPHA = 0.003f
        private const val ANGLES = NativeEngine.SET_SQUARE_SNAP_ANGLE or NativeEngine.SET_SQUARE_SNAP_LINE

        /** The angle within a full turn. */
        fun around(degrees: Float): Float = (((degrees % 360f) + 360f) % 360f).let { if (it >= 360f) 0f else it }

        /** The shorter way around, from -180 to 180. */
        fun nearestTurn(degrees: Float): Float = around(degrees + 180f) - 180f

        /** How something turned by [turn] lies to a line with the direction [line] (degrees); null for any other angle. */
        fun signTo(turn: Float, line: Float): MeasureSign? {
            if (line.isNaN()) return null
            val between = around(turn - line) % 90f
            if (min(between, 90f - between) > SAME_DIRECTION) return null
            return if ((around(turn - line) / 90f).roundToInt() % 2 == 0) MeasureSign.PARALLEL else MeasureSign.PERPENDICULAR
        }

        /** So much may two directions differ that are meant to be the same, in degrees. */
        private const val SAME_DIRECTION = 0.06f
    }
}

/**
 * Which marks are printed at which zoom: steps, not slopes. A step is there or it is not, and the
 * change itself fades. It comes 5 % above its limit and goes 5 % below it.
 */
internal class PrintSteps(private val animated: () -> Boolean = ValueAnimator::areAnimatorsEnabled) {
    /** The highest step that is there: 0 the outline alone … [LAST]. */
    var level = -1
        private set
    private val axes = Array(LAST + 1) { CanvasSprings.fastEffects() }

    /** How much of step [n] is there, 0..1. */
    operator fun get(n: Int): Float = axes[n].value

    /** The zoom has come to rest at [k] dp per mm of the page. */
    fun settle(k: Float) {
        var l = level
        if (l < 0) {
            l = 0
            while (l < LAST && k >= FROM[l + 1]) l++
        } else {
            while (l < LAST && k >= FROM[l + 1] * (1 + SLACK)) l++
            while (l > 0 && k < FROM[l] * (1 - SLACK)) l--
        }
        val first = level < 0
        level = l
        for (n in axes.indices) {
            val to = if (n <= l) 1f else 0f
            if (first || !animated()) axes[n].snapTo(to) else axes[n].target = to
        }
    }

    val isMoving: Boolean get() = axes.any { it.value != it.target || it.velocity != 0f }

    fun step(dt: Float): Boolean {
        for (a in axes) if (a.value != a.target || a.velocity != 0f) a.step(dt, REST, REST_SPEED)
        return isMoving
    }

    /** A stroke begins: nothing fades any more. */
    fun stand() {
        for (a in axes) a.snapTo(a.target)
    }

    companion object {
        /** Centimetres and every tenth degree. */
        const val TENS = 1

        /** 5 mm and 5 degrees, a few numerals, the middle line, the cross. */
        const val FIVES = 2

        /** Millimetres and degrees, all numerals of the edge and of one row of degrees, the ends of the ring. */
        const val ONES = 3

        /** The second row of degrees, the parallels. */
        const val SECOND_ROW = 4

        /** Half millimetres and half degrees. */
        const val HALVES = 5
        const val LAST = HALVES
        private const val SLACK = 0.05f
        private const val REST = 0.003f
        private const val REST_SPEED = 0.05f

        /** dp per mm of the page from which each step is there. */
        private val FROM = floatArrayOf(0f, 0.6f, 1.2f, 2.8f, 3.6f, 14f)

        /** One millimetre of print in dp: a true one up to [FINE], beyond that it grows more slowly and stays fine print. */
        fun unit(k: Float): Float = if (k <= FINE) k else FINE * Math.pow((k / FINE).toDouble(), 0.55).toFloat()

        private const val FINE = 6f
    }
}
