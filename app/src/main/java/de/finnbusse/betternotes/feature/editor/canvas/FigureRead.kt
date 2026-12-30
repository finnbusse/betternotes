package de.finnbusse.betternotes.feature.editor.canvas

import kotlin.math.hypot

/**
 * A figure as the engine tells it (`NativeEngine.figureState`, `strokeFigure` and `figureMove`): its handles, and what
 * holds it. In pt of the page. The app knows no kinds of figures: whatever it shows of one follows from the
 * places and roles of the handles.
 *
 * One object is read again and again while a figure is pulled; it makes nothing new for that.
 */
internal class FigureRead {
    /** `NativeEngine.SHAPE_*`, only for the word one says for it; 0 when there is no figure. */
    var code = 0
        private set
    var isClosed = false
        private set

    /** Another number whenever something new holds the figure. */
    var caught = 0
        private set

    /** The handles in the order of the line. */
    var count = 0
        private set
    var x = FloatArray(16)
        private set
    var y = FloatArray(16)
        private set
    private var roles = IntArray(16)
    var centreX = 0f
        private set
    var centreY = 0f
        private set

    /** What holds it, strongest first: `x1, y1, x2, y2` each; a point where both are the same. */
    var hintCount = 0
        private set
    val hints = FloatArray(4 * MOST_HINTS)

    val isNone: Boolean get() = count == 0

    /** Its handles are the ends of the two axes of an ellipse: one end of each, then the other ones. */
    val isRound: Boolean get() = count == 4 && roles[0] == AXIS

    /** The line goes through the handle [i] without a corner. */
    fun isSmooth(i: Int): Boolean = roles[i] == SMOOTH

    /** Reads [state]; false, and no figure any more, when it says that there is none. */
    fun read(state: FloatArray?): Boolean {
        val n = if (state == null || state.size < HEAD) 0 else state[3].toInt()
        if (state == null || n == 0 || state.size < HEAD + 3 * n + 3) {
            clear()
            return false
        }
        if (x.size < n) {
            x = FloatArray(2 * n)
            y = FloatArray(2 * n)
            roles = IntArray(2 * n)
        }
        code = state[0].toInt()
        isClosed = state[1] != 0f
        caught = state[2].toInt()
        count = n
        for (i in 0 until n) {
            val o = HEAD + 3 * i
            x[i] = state[o]
            y[i] = state[o + 1]
            roles[i] = state[o + 2].toInt()
        }
        val o = HEAD + 3 * n
        centreX = state[o]
        centreY = state[o + 1]
        hintCount = state[o + 2].toInt().coerceIn(0, minOf(MOST_HINTS, (state.size - o - 3) / 4))
        state.copyInto(hints, 0, o + 3, o + 3 + 4 * hintCount)
        return true
    }

    /** Is what [other] is. */
    fun set(other: FigureRead) {
        if (x.size < other.count) {
            x = FloatArray(other.x.size)
            y = FloatArray(other.x.size)
            roles = IntArray(other.x.size)
        }
        code = other.code
        isClosed = other.isClosed
        caught = other.caught
        count = other.count
        for (i in 0 until count) {
            x[i] = other.x[i]
            y[i] = other.y[i]
            roles[i] = other.roles[i]
        }
        centreX = other.centreX
        centreY = other.centreY
        hintCount = other.hintCount
        other.hints.copyInto(hints)
    }

    fun clear() {
        code = 0
        isClosed = false
        caught = 0
        count = 0
        hintCount = 0
    }

    companion object {
        /** So many hints are shown at a time. */
        const val MOST_HINTS = 3

        private const val HEAD = 4
        private const val SMOOTH = 1
        private const val AXIS = 2
    }
}

/** What of a figure lies under the hand. */
internal object FigureHit {
    /** Something of the figure is under the hand, and none of its handles. */
    const val BODY = -2
    const val NONE = -1

    /**
     * What is held at ([x], [y]) of a figure with [count] handles at [hx], [hy] and the line [line] (`x, y` each, all in one space):
     * the number of the nearest handle within [reach], [BODY] within [body] of the line or inside of a [closed] one, or [NONE].
     * The middle of a figure is never a handle: so also a short line can be moved, although its ends are close.
     */
    fun of(hx: FloatArray, hy: FloatArray, count: Int, line: FloatArray, closed: Boolean, x: Float, y: Float, reach: Float, body: Float): Int {
        var nearest = NONE
        var distance = Float.MAX_VALUE
        var mx = 0f
        var my = 0f
        for (i in 0 until count) {
            val d = hypot(x - hx[i], y - hy[i])
            if (d < distance) {
                distance = d
                nearest = i
            }
            mx += hx[i] / count
            my += hy[i] / count
        }
        val on = isOn(line, closed, x, y, body)
        return when {
            distance <= reach && (!on || distance <= hypot(x - mx, y - my)) -> nearest
            on -> BODY
            else -> NONE
        }
    }

    /** Whether ([x], [y]) is within [reach] of [line], or inside of it when it is [closed]. */
    fun isOn(line: FloatArray, closed: Boolean, x: Float, y: Float, reach: Float): Boolean {
        val n = line.size / 2
        if (n == 1) return hypot(x - line[0], y - line[1]) <= reach
        var inside = false
        for (i in 0 until n - 1) {
            val ax = line[2 * i]
            val ay = line[2 * i + 1]
            val bx = line[2 * i + 2]
            val by = line[2 * i + 3]
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val t = if (length == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / length).coerceIn(0f, 1f)
            if (hypot(ax + t * dx - x, ay + t * dy - y) <= reach) return true
            if (closed && (ay > y) != (by > y) && x < ax + (y - ay) / dy * dx) inside = !inside
        }
        return inside
    }

    /** How far it is from ([x], [y]) along ([dx], [dy]) (length 1) to [line]; NaN when that way does not meet it. */
    fun wayTo(line: FloatArray, x: Float, y: Float, dx: Float, dy: Float): Float {
        var best = Float.NaN
        for (i in 0 until line.size / 2 - 1) {
            val sx = line[2 * i + 2] - line[2 * i]
            val sy = line[2 * i + 3] - line[2 * i + 1]
            val across = dx * sy - dy * sx
            if (kotlin.math.abs(across) < 1e-6f) continue
            val px = line[2 * i] - x
            val py = line[2 * i + 1] - y
            val way = (px * sy - py * sx) / across
            val along = (px * dy - py * dx) / across
            if (way < 0f || along < -1e-3f || along > 1f + 1e-3f) continue
            if (best.isNaN() || way < best) best = way
        }
        return best
    }
}
