package de.finnbusse.betternotes.feature.news.tryout

import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/** A triangle on squared paper whose corners one pulls: lengths and angle run along, the squares and the right angle catch. */
internal class Changing : Trial() {
    override val seconds = 4.9f
    override val still = 4.8f

    /** The corners, and how far what is seen still is behind them. */
    val corners = START.copyOf()
    private val lag = FloatArray(6)
    private val seen = FloatArray(6)

    /** The corner whose measures are shown, and whether it is held; with [isWhole] all of the triangle is. */
    private var active = TOP
    private var isHeld = false
    private var isWhole = false
    private var grabX = 0f
    private var grabY = 0f
    private var held = 0f

    /** Where the corner has caught, how long ago (s), and the time since it was let go. */
    private var caughtX = 0f
    private var caughtY = 0f
    private var isCaught = false
    private var caught = NEVER
    private var let = NEVER

    private val left = Words()
    private val right = Words()
    private val angle = Words()
    private val bow = FloatArray(2 * BOW)

    override fun hand(t: Float, hand: Hand) {
        val a = soft(t, .95f, 2.0f)
        val b = soft(t, 2.1f, 2.8f)
        hand.at(t, .75f, 3.1f, mix(mix(START[4], 38f, a), 2f, b), mix(mix(START[5], -98f, a), -62f, b))
    }

    private fun nearest(x: Float, y: Float): Int {
        var best = 0
        for (i in 1 until 3) if (away(i, x, y) < away(best, x, y)) best = i
        return best
    }

    private fun away(i: Int, x: Float, y: Float) = hypot(x - corners[2 * i], y - corners[2 * i + 1])

    private fun isInside(x: Float, y: Float): Boolean {
        var sum = 0
        for (i in 0 until 3) {
            val k = (i + 1) % 3
            val side = (corners[2 * k] - corners[2 * i]) * (y - corners[2 * i + 1]) - (corners[2 * k + 1] - corners[2 * i + 1]) * (x - corners[2 * i])
            sum += if (side > 0f) 1 else -1
        }
        return abs(sum) == 3
    }

    override fun isMine(x: Float, y: Float) = away(nearest(x, y), x, y) < REACH || isInside(x, y)

    override fun begin() {
        for (i in 0 until 6) to(i, START[i])
        active = TOP
        isHeld = false
        isCaught = false
    }

    private fun to(i: Int, value: Float) {
        lag[i] += corners[i] - value
        corners[i] = value
    }

    override fun down(x: Float, y: Float) {
        val i = nearest(x, y)
        isWhole = away(i, x, y) >= REACH
        if (!isWhole) active = i
        val from = if (isWhole) 0 else i
        grabX = corners[2 * from] - x
        grabY = corners[2 * from + 1] - y
        isHeld = true
        isCaught = false
    }

    override fun move(x: Float, y: Float) {
        if (!isHeld) return
        if (isWhole) return moveAll(x + grabX - corners[0], y + grabY - corners[1])
        val i = active
        val px = (x + grabX).coerceIn(-halfWide + RIM, halfWide - RIM)
        val py = (y + grabY).coerceIn(-halfHigh + RIM, halfHigh - RIM)
        // the crossings of the squares, then the right angle
        val gx = Math.round(px / G) * G
        val gy = Math.round(py / G) * G
        var cx = px
        var cy = py
        var catches = false
        if (hypot(px - gx, py - gy) < CATCH) {
            cx = gx
            cy = gy
            catches = true
        } else {
            val a = (i + 1) % 3
            val b = (i + 2) % 3
            val mx = (corners[2 * a] + corners[2 * b]) / 2f
            val my = (corners[2 * a + 1] + corners[2 * b + 1]) / 2f
            val r = hypot(corners[2 * a] - mx, corners[2 * a + 1] - my)
            val far = hypot(px - mx, py - my)
            // where the angle is a right one the corner lies on the circle over the side opposite
            if (far > 1f && abs(far - r) < 4.5f) {
                cx = mx + (px - mx) * r / far
                cy = my + (py - my) * r / far
                catches = true
            }
        }
        // a triangle stays one
        for (k in 0 until 3) if (k != i && hypot(cx - corners[2 * k], cy - corners[2 * k + 1]) < 1.2f * G) return
        if (catches && (!isCaught || hypot(cx - caughtX, cy - caughtY) > CATCH)) {
            caughtX = cx
            caughtY = cy
            caught = 0f
            // what is seen springs over into it
            lag[2 * i] += corners[2 * i] - cx
            lag[2 * i + 1] += corners[2 * i + 1] - cy
            onCatch()
        } else if (!catches && isCaught) {
            lag[2 * i] += corners[2 * i] - cx
            lag[2 * i + 1] += corners[2 * i + 1] - cy
        }
        isCaught = catches
        corners[2 * i] = cx
        corners[2 * i + 1] = cy
    }

    private fun moveAll(dx: Float, dy: Float) {
        var x = dx
        var y = dy
        for (i in 0 until 3) {
            x = x.coerceIn(-halfWide + RIM - corners[2 * i], halfWide - RIM - corners[2 * i])
            y = y.coerceIn(-halfHigh + RIM - corners[2 * i + 1], halfHigh - RIM - corners[2 * i + 1])
        }
        for (i in 0 until 3) {
            corners[2 * i] += x
            corners[2 * i + 1] += y
        }
    }

    override fun up() {
        if (!isHeld) return
        isHeld = false
        let = 0f
        if (!isWhole) return
        // all of it lies down on the squares
        val dx = Math.round(corners[0] / G) * G - corners[0]
        val dy = Math.round(corners[1] / G) * G - corners[1]
        for (i in 0 until 6) to(i, corners[i] + if (i % 2 == 0) dx else dy)
        onCatch()
    }

    override fun advance(dt: Float): Boolean {
        val stays = exp(-dt * 16f)
        var moves = isHeld
        for (i in 0 until 6) {
            lag[i] *= stays
            if (abs(lag[i]) < .05f) lag[i] = 0f else moves = true
        }
        held += ((if (isHeld && !isWhole) 1f else 0f) - held) * (dt * 14f).coerceAtMost(1f)
        caught += dt
        let += dt
        return moves || held > .01f || caught < 1f || let < RUN
    }

    /** The angle at the corner [i] in degrees. */
    fun angle(i: Int): Float {
        val a = (i + 1) % 3
        val b = (i + 2) % 3
        val ux = corners[2 * a] - corners[2 * i]
        val uy = corners[2 * a + 1] - corners[2 * i + 1]
        val vx = corners[2 * b] - corners[2 * i]
        val vy = corners[2 * b + 1] - corners[2 * i + 1]
        val n = (hypot(ux, uy) * hypot(vx, vy)).coerceAtLeast(1e-3f)
        return acos(((ux * vx + uy * vy) / n).coerceIn(-1f, 1f)) * 180f / PI.toFloat()
    }

    /** How long the side between two corners is, in cm. */
    fun length(i: Int, k: Int): Float = hypot(corners[2 * i] - corners[2 * k], corners[2 * i + 1] - corners[2 * k + 1]) / CM

    override fun draw(glow: Glow) = with(glow) {
        grid(G, alpha = .17f)
        for (i in 0 until 6) seen[i] = corners[i] + lag[i]
        area(seen, alpha = .22f + .10f * held)
        light(seen, closed = true, width = 3f)
        run(this)
        val i = active
        val a = (i + 1) % 3
        val b = (i + 2) % 3
        corner(this, i, a, b)
        for (k in 0 until 3) {
            val big = if (k == i) held else 0f
            spark(seen[2 * k], seen[2 * k + 1], 22f + 20f * big, .55f)
            pencil.disc(seen[2 * k], seen[2 * k + 1], 5.6f + 1.6f * big, -0x1)
            if (big > .01f) pencil.ring(seen[2 * k], seen[2 * k + 1], 13f, 1.6f, -0x1, .8f * big)
        }
        if (caught < .6f) pencil.ring(caughtX, caughtY, 9f + 26f * soft(caught, 0f, .6f), 1.6f, -0x1, 1f - part(caught, 0f, .6f))
        side(this, i, a, b, left)
        side(this, i, b, a, right)
    }

    /** One light runs from the corner that was let go over both sides. */
    private fun run(glow: Glow) {
        val u = part(let, 0f, RUN)
        if (u <= 0f || u >= 1f) return
        val s = soft(u, 0f, 1f)
        for (way in 1..2) {
            val k = (active + way) % 3
            glow.spark(mix(seen[2 * active], seen[2 * k], s), mix(seen[2 * active + 1], seen[2 * k + 1], s), 44f, 1f - u * u)
        }
    }

    /** The bow in the corner, or the square of a right angle, and its size written beside it. */
    private fun corner(glow: Glow, i: Int, a: Int, b: Int) {
        val x = seen[2 * i]
        val y = seen[2 * i + 1]
        val from = atan2(seen[2 * a + 1] - y, seen[2 * a] - x)
        var by = atan2(seen[2 * b + 1] - y, seen[2 * b] - x) - from
        if (by > PI) by -= 2f * PI.toFloat() else if (by < -PI) by += 2f * PI.toFloat()
        val size = angle(i)
        if (abs(size - 90f) < .3f) {
            val c = 16f
            bow[0] = x + c * cos(from)
            bow[1] = y + c * sin(from)
            bow[4] = x + c * cos(from + by)
            bow[5] = y + c * sin(from + by)
            bow[2] = bow[0] + bow[4] - x
            bow[3] = bow[1] + bow[5] - y
            glow.light(bow, 3, width = 1.6f, power = .8f)
        } else {
            for (k in 0 until BOW) {
                val w = from + by * k / (BOW - 1f)
                bow[2 * k] = x + 25f * cos(w)
                bow[2 * k + 1] = y + 25f * sin(w)
            }
            glow.light(bow, BOW, width = 1.6f, power = .7f)
        }
        angle.clear().add(size, 0, glow.comma).add("°")
        // in a pointed corner there is room only further in
        val far = 44f + 15f * part(50f - size, 0f, 30f)
        val pop = 1f + .12f * (1f - spring(caught, .5f)) * if (isCaught) 1f else 0f
        glow.pencil.label(angle, x + far * cos(from + by / 2f), y + far * sin(from + by / 2f), 16f * pop, -0x1)
    }

    /** The length of the side from [i] to [k] in a dark label beside it, away from the corner [other]. */
    private fun side(glow: Glow, i: Int, k: Int, other: Int, words: Words) {
        val dx = seen[2 * k] - seen[2 * i]
        val dy = seen[2 * k + 1] - seen[2 * i + 1]
        val n = hypot(dx, dy).coerceAtLeast(1f)
        var nx = -dy / n
        var ny = dx / n
        val mx = (seen[2 * i] + seen[2 * k]) / 2f
        val my = (seen[2 * i + 1] + seen[2 * k + 1]) / 2f
        if (nx * (seen[2 * other] - mx) + ny * (seen[2 * other + 1] - my) > 0f) {
            nx = -nx
            ny = -ny
        }
        val far = abs(nx) * 37f + abs(ny) * 16f + 11f
        words.clear().add(length(i, k), 1, glow.comma).add(" cm")
        glow.label(words, (mx + nx * far).coerceIn(-halfWide + 42f, halfWide - 42f), (my + ny * far).coerceIn(-halfHigh + 22f, halfHigh - 22f))
    }

    companion object {
        private const val G = 32f
        private const val CM = 2 * G
        private const val TOP = 2

        /** The third corner is pulled to where the angle is a right one. */
        val START = floatArrayOf(-128f, 64f, 128f, 64f, -96f, -32f)
        private const val REACH = 44f
        private const val CATCH = 9f
        private const val RIM = 26f
        private const val RUN = .8f
        private const val NEVER = 9f
        private const val BOW = 16
    }
}
