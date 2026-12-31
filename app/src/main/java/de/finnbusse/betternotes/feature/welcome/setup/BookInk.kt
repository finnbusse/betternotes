package de.finnbusse.betternotes.feature.welcome.setup

import android.graphics.Path
import de.finnbusse.betternotes.feature.welcome.SignedLine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** The width in pt of the pen of somebody who writes so boldly (0 fine … 1 bold); in the middle it is the usual one of the app. */
internal fun penWidthOf(thickness: Float): Float = 1.4f * 2f.pow(2f * thickness.coerceIn(0f, 1f) - 1f)

/** The width in pt of the signature: one signs large, and looks at the page from farther away than when one writes on it. */
internal fun signatureWidthOf(thickness: Float): Float = penWidthOf(thickness) * 1.5f

/**
 * A line of the signature as the fountain pen of the app draws it: broader where one presses, finer where one is fast, with ends that
 * run out. The engine does that to ink on a page (`bn-core/src/stroke`); these are its numbers, so that the signature looks the same
 * when it is on the page of a real notebook.
 *
 * Points are added while one writes. What cannot change any more is in [pieces]; only the short [rest] is made anew ([show]).
 */
internal class PenLine(val width: Float) {
    /** Shapes to fill, one after the other. They overlap where they meet. */
    val pieces = ArrayList<Path>()
    val rest = Path()

    /** All of it as one shape, for ink one can see through. Only for a line that is finished. */
    val whole = Path()

    // The line in the middle: where it is, how far from its beginning, its radius before the ends are drawn in.
    private var x = FloatArray(256)
    private var y = FloatArray(256)
    private var r = FloatArray(256)
    private var s = FloatArray(256)
    private var size = 0
    private var done = 0

    // the last two places of the pen, smoothed, with their radius
    private var ax = 0f
    private var ay = 0f
    private var ar = 0f
    private var bx = 0f
    private var by = 0f
    private var br = 0f
    private var count = 0

    // where the pen is
    private var rawX = 0f
    private var rawY = 0f
    private var pressure = .5f
    private var speed = NEUTRAL
    private var lastX = 0f
    private var lastY = 0f
    private var lastT = 0f
    private var most = 0f

    /** Adds a place of the pen: pt, pressure 0..1, ms since the line began. */
    fun add(px: Float, py: Float, p: Float, t: Float) {
        rawX = px
        rawY = py
        val apart = hypot(px - lastX, py - lastY)
        val least = (.15f * width).coerceIn(.05f, .6f)
        // a pen that rests may still press harder
        if (count > 0 && apart < least && p <= most + BLOT) return
        most = p
        val pressed = .5f + (p - .5f) * SENSITIVITY
        if (count == 0) pressure = pressed else {
            pressure += (if (apart < least) .5f else 1f - exp(-apart / (.6f * width + .3f))) * (pressed - pressure)
            val dt = t - lastT
            if (dt > .01f) speed += (1f - exp(-apart / (2f * width + 1.5f))) * (min(apart / dt * 1000f, FASTEST) - speed)
        }
        val radius = width / 2f * (.35f + 1.35f * pressure - .1f * pressure * pressure) * (1.08f - .46f * smooth(ln(40f), ln(1600f), ln(max(speed, 1f))))
        lastX = px
        lastY = py
        lastT = t
        val jitter = (.08f * width).coerceIn(.03f, .25f)
        val d = hypot(px - bx, py - by)
        val follows = if (count == 0) 1f else max(d / (d + jitter), .3f)
        control(bx + (px - bx) * follows, by + (py - by) * follows, radius)
        freeze()
    }

    /** A curve through the middles between the places, bent towards them. */
    private fun control(cx: Float, cy: Float, cr: Float) {
        when (count) {
            0 -> push(cx, cy, cr)
            1 -> push((bx + cx) / 2f, (by + cy) / 2f, (br + cr) / 2f)
            else -> bend((ax + bx) / 2f, (ay + by) / 2f, (ar + br) / 2f, bx, by, (bx + cx) / 2f, (by + cy) / 2f, (br + cr) / 2f)
        }
        ax = bx
        ay = by
        ar = br
        bx = cx
        by = cy
        br = cr
        count++
    }

    private fun bend(x0: Float, y0: Float, r0: Float, cx: Float, cy: Float, x1: Float, y1: Float, r1: Float) {
        val long = hypot(cx - x0, cy - y0) + hypot(x1 - cx, y1 - cy)
        val n = ceil(long / STEP).toInt().coerceIn(1, 24)
        for (i in 1..n) {
            val u = i / n.toFloat()
            val v = 1f - u
            push(v * v * x0 + 2f * v * u * cx + u * u * x1, v * v * y0 + 2f * v * u * cy + u * u * y1, r0 + (r1 - r0) * u)
        }
    }

    private fun push(px: Float, py: Float, pr: Float) {
        if (size == x.size) {
            x = x.copyOf(size * 2)
            y = y.copyOf(size * 2)
            r = r.copyOf(size * 2)
            s = s.copyOf(size * 2)
        }
        x[size] = px
        y[size] = py
        r[size] = pr
        s[size] = if (size == 0) 0f else s[size - 1] + hypot(px - x[size - 1], py - y[size - 1])
        size++
    }

    /** What lies farther from the end than its taper is long stays as it is. */
    private fun freeze() {
        val total = s[size - 1]
        if (total < taperIn + taperOut) return
        var last = done
        while (last < size - 1 && total - s[last + 1] >= taperOut) last++
        if (last - done < PIECE) return
        val piece = Path()
        outline(piece, done, last, total, 1f)
        pieces += piece
        done = last
    }

    /** Makes the end of the line, up to where the pen is now. */
    fun show() {
        rest.rewind()
        if (count == 0) return
        val kept = size
        if (hypot(rawX - x[size - 1], rawY - y[size - 1]) > .01f) {
            if (count > 1) bend(x[size - 1], y[size - 1], r[size - 1], bx, by, rawX, rawY, br) else push(rawX, rawY, br)
        }
        val total = s[size - 1]
        if (total < width / 2f) {
            rest.addCircle(x[size - 1], y[size - 1], max(DOT * width / 2f, r[size - 1]), Path.Direction.CW)
        } else {
            outline(rest, done, size - 1, total, smooth(.25f * (taperIn + taperOut), taperIn + taperOut, total))
        }
        size = kept
    }

    /** Nothing comes any more. */
    fun finish() {
        show()
        whole.rewind()
        pieces.forEach(whole::addPath)
        whole.addPath(rest)
        pieces.clear()
        rest.rewind()
    }

    private val taperIn get() = 1.6f * width + .4f
    private val taperOut get() = 2.2f * width + .6f

    private fun radius(i: Int, total: Float, strength: Float): Float {
        fun taper(distance: Float, long: Float, floor: Float): Float {
            if (distance >= long) return 1f
            val u = max(distance / long, 0f)
            return 1f - strength * (1f - floor) * (1f - u * (2f - u))
        }
        return max(r[i] * taper(s[i], taperIn, .42f) * taper(total - s[i], taperOut, .3f), .04f)
    }

    /** The shape of the line from point [a] to point [b], in parts that each turn only one way: a sharp corner is round, and nothing is hollow. */
    private fun outline(path: Path, a: Int, b: Int, total: Float, strength: Float) {
        var begin = a
        var turned = 0f
        for (i in a + 1 until b) {
            val turn = abs(angle(i))
            turned += turn
            if (turn > SHARP || turned > MOST_TURN) {
                part(path, begin, i, total, strength)
                begin = i
                turned = 0f
            }
        }
        part(path, begin, b, total, strength)
    }

    private fun angle(i: Int): Float {
        val ux = x[i] - x[i - 1]
        val uy = y[i] - y[i - 1]
        val vx = x[i + 1] - x[i]
        val vy = y[i + 1] - y[i]
        return atan2(ux * vy - uy * vx, ux * vx + uy * vy)
    }

    private fun part(path: Path, a: Int, b: Int, total: Float, strength: Float) {
        if (b <= a) return
        side(path, a, b, total, strength, 1)
        side(path, b, a, total, strength, -1)
        path.close()
    }

    private fun side(path: Path, a: Int, b: Int, total: Float, strength: Float, step: Int) {
        var i = a
        while (true) {
            val before = if (i == a) i else i - step
            val after = if (i == b) i else i + step
            val dx = x[after] - x[before]
            val dy = y[after] - y[before]
            val n = max(hypot(dx, dy), 1e-4f)
            val w = radius(i, total, strength)
            val nx = -dy / n * w
            val ny = dx / n * w
            if (i == a && step > 0) path.moveTo(x[i] + nx, y[i] + ny) else path.lineTo(x[i] + nx, y[i] + ny)
            if (i == b) {
                for (k in 1..ROUND) {
                    val turn = PI.toFloat() * k / (ROUND + 1)
                    path.lineTo(x[i] + nx * cos(turn) + dx / n * w * sin(turn), y[i] + ny * cos(turn) + dy / n * w * sin(turn))
                }
                return
            }
            i += step
        }
    }

    companion object {
        /** [line] as it is written with a pen of this [width]. */
        fun of(line: SignedLine, width: Float): PenLine = PenLine(width).also {
            val p = line.points
            for (i in 0 until line.size) it.add(p[i * 4], p[i * 4 + 1], p[i * 4 + 2], p[i * 4 + 3])
            it.finish()
        }

        private fun smooth(from: Float, to: Float, at: Float): Float {
            val u = ((at - from) / (to - from)).coerceIn(0f, 1f)
            return u * u * (3f - 2f * u)
        }

        /** How much the pressure counts, as it is set in the app at first. */
        private const val SENSITIVITY = .7f
        private const val NEUTRAL = 100f
        private const val FASTEST = 6000f
        private const val BLOT = .06f
        private const val DOT = .6f

        /** Points of the middle line are so far apart (pt). */
        private const val STEP = 1.1f
        private const val PIECE = 24
        private const val ROUND = 5
        private const val SHARP = .7f
        private const val MOST_TURN = 1.6f
    }
}
