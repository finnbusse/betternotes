package de.finnbusse.betternotes.feature.news.tryout

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** A line the finger draws: its points as they come, without making anything new while it grows. */
internal class Ink(private val most: Int = 900) {
    val points = FloatArray(2 * most)
    var count = 0
        private set

    /** How long it is. */
    var length = 0f
        private set

    fun clear() {
        count = 0
        length = 0f
    }

    /** One more point; what lies closer than a hair to the last one says nothing. */
    fun add(x: Float, y: Float) {
        if (count > 0) {
            val way = hypot(x - points[2 * count - 2], y - points[2 * count - 1])
            if (way < HAIR) return
            // a very long scribble goes on at the end of the line that is there
            if (count == most) points.copyInto(points, 0, 2, 2 * count).also { count-- }
            length += way
        }
        points[2 * count] = x
        points[2 * count + 1] = y
        count++
    }

    /** [n] points along the line, all equally far from one another, into [out]. */
    fun spread(n: Int, out: FloatArray) {
        var i = 1
        var gone = 0f
        for (k in 0 until n) {
            val at = length * k / n
            while (i < count - 1 && gone + step(i) < at) gone += step(i++)
            val u = if (count < 2) 0f else ((at - gone) / step(i).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
            val a = (i - 1).coerceAtLeast(0)
            val b = i.coerceAtMost(count - 1)
            out[2 * k] = points[2 * a] + (points[2 * b] - points[2 * a]) * u
            out[2 * k + 1] = points[2 * a + 1] + (points[2 * b + 1] - points[2 * a + 1]) * u
        }
    }

    private fun step(i: Int) = hypot(points[2 * i] - points[2 * i - 2], points[2 * i + 1] - points[2 * i - 1])

    private companion object {
        const val HAIR = .8f
    }
}

/**
 * The circle or the rectangle somebody meant with a line drawn by hand, laid on the lines of squared paper: a small likeness of what
 * the app does with a figure on a page, for the one shape it is asked for here.
 */
internal class Figure(val isRound: Boolean, val x: Float, val y: Float, val halfWide: Float, val halfHigh: Float) {
    /** [n] points of it, going round like the line that begins at the angle [from] (rad), into [out]. A corner is one of the points. */
    fun outline(n: Int, from: Float, isRight: Boolean, out: FloatArray) {
        val turn = if (isRight) TURN else -TURN
        for (i in 0 until n) {
            val a = from + turn * i / n
            val c = cos(a)
            val s = sin(a)
            val far = if (isRound) halfWide else min(halfWide / abs(c).coerceAtLeast(1e-4f), halfHigh / abs(s).coerceAtLeast(1e-4f))
            out[2 * i] = x + far * c
            out[2 * i + 1] = y + far * s
        }
        if (isRound) return
        for (k in 0 until 4) {
            val cx = if (k == 0 || k == 3) halfWide else -halfWide
            val cy = if (k < 2) halfHigh else -halfHigh
            val way = ((atan2(cy, cx) - from) / turn).let { it - kotlin.math.floor(it) }
            val i = (way * n).roundToInt() % n
            out[2 * i] = x + cx
            out[2 * i + 1] = y + cy
        }
    }

    companion object {
        private const val TURN = 2f * PI.toFloat()

        /**
         * What [ink] was meant to be on lines that are [apart], or null when it is neither of the two. A figure drawn round the middle
         * about as large as the field [field] to each side lies on the four lines there.
         */
        fun of(ink: Ink, apart: Float, field: Float): Figure? {
            if (ink.count < 8) return null
            val p = ink.points
            var left = p[0]
            var right = p[0]
            var top = p[1]
            var bottom = p[1]
            var area = 0f
            for (i in 0 until ink.count) {
                val x = p[2 * i]
                val y = p[2 * i + 1]
                left = min(left, x)
                right = maxOf(right, x)
                top = min(top, y)
                bottom = maxOf(bottom, y)
                val next = (i + 1) % ink.count
                area += x * p[2 * next + 1] - p[2 * next] * y
            }
            val w = right - left
            val h = bottom - top
            val size = (w + h) / 2f
            if (w < .62f * h || h < .62f * w || size < 1.6f * apart) return null
            val open = hypot(p[0] - p[2 * ink.count - 2], p[1] - p[2 * ink.count - 1])
            if (open > .42f * size) return null
            // once round, not a ball of wool and not an eight
            val round = around(ink, (left + right) / 2f, (top + bottom) / 2f)
            if (abs(round) < 5f || abs(round) > 8.6f || ink.length > 5f * size) return null
            val full = abs(area) / 2f / (w * h)
            if (full < .6f) return null
            val isRound = full < .88f
            val cx = (left + right) / 2f
            val cy = (top + bottom) / 2f
            if (abs(size / 2f - field) < .3f * field && abs(cx) < .3f * field && abs(cy) < .3f * field) return Figure(isRound, 0f, 0f, field, field)
            if (!isRound) {
                val x1 = Math.round(left / apart) * apart
                val x2 = maxOf(x1 + apart, Math.round(right / apart) * apart)
                val y1 = Math.round(top / apart) * apart
                val y2 = maxOf(y1 + apart, Math.round(bottom / apart) * apart)
                return Figure(false, (x1 + x2) / 2f, (y1 + y2) / 2f, (x2 - x1) / 2f, (y2 - y1) / 2f)
            }
            // so many half squares that all four sides touch a line
            val k = Math.round(size / apart).coerceAtLeast(2)
            return Figure(true, middle(cx, apart, k), middle(cy, apart, k), k * apart / 2f, k * apart / 2f)
        }

        private fun middle(at: Float, apart: Float, k: Int): Float = if (k % 2 == 0) Math.round(at / apart) * apart else (Math.round(at / apart - .5f) + .5f) * apart

        /** How far the line goes round ([x], [y]), rad; to the right it is above 0. */
        fun around(ink: Ink, x: Float, y: Float): Float {
            var sum = 0f
            var last = atan2(ink.points[1] - y, ink.points[0] - x)
            for (i in 1 until ink.count) {
                val a = atan2(ink.points[2 * i + 1] - y, ink.points[2 * i] - x)
                var d = a - last
                if (d > PI) d -= TURN else if (d < -PI) d += TURN
                sum += d
                last = a
            }
            return sum
        }
    }
}
