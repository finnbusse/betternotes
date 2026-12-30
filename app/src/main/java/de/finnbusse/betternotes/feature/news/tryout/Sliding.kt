package de.finnbusse.betternotes.feature.news.tryout

import de.finnbusse.betternotes.feature.news.stage.Curve
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.hand
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.soft
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt

/** A slider for the letter in f(x) = a·x²: one pulls it, and the curve follows. */
internal class Sliding : Trial() {
    override val seconds = 5.1f
    override val still = 5f

    /** Over the function, beside the curve. */
    override val hintX get() = 108f

    /** The number the letter stands for, and what is seen of a jump on the way. */
    var a = FIRST
        private set
    private var lag = 0f
    private var isHeld = false
    private var grab = 0f
    private var held = 0f
    private var tick = NONE
    private var let = 9f

    /** The curve leaves a little light behind where it was. */
    private val trail = FloatArray(3) { FIRST }
    private val curve = Curve()
    private val words = Words()
    private val formula = Written(hand("f(x) = a·x²", 0f, 0f, 36f))

    private val barY get() = halfHigh - 42f
    private val zeroY get() = .16f * halfHigh

    override fun prepare(glow: Glow) = formula.prepare(glow)

    override fun hand(t: Float, hand: Hand) {
        val to = FIRST + 1.2f * soft(t, .95f, 1.8f) - 2.5f * soft(t, 2.0f, 3.1f) + 1.8f * soft(t, 3.25f, 3.9f)
        hand.at(t, .75f, 4.15f, knob(to), barY + 5f)
    }

    private fun knob(a: Float) = -LONG / 2f + (a - LEAST) / (MOST - LEAST) * LONG

    override fun isMine(x: Float, y: Float) = abs(x) < LONG / 2f + 30f && y > barY - 50f

    override fun begin() {
        isHeld = false
        lag += a - FIRST
        a = FIRST
    }

    override fun down(x: Float, y: Float) {
        isHeld = true
        // a touch beside the knob brings it there
        grab = (knob(a) - x).takeIf { abs(it) < 26f } ?: 0f
        if (grab == 0f) set(x, isJump = true)
    }

    override fun move(x: Float, y: Float) {
        if (isHeld) set(x + grab, isJump = false)
    }

    private fun set(x: Float, isJump: Boolean) {
        val free = (LEAST + (x + LONG / 2f) / LONG * (MOST - LEAST)).coerceIn(LEAST, MOST)
        // the halves catch, as numbers one looks for
        val near = Math.round(free * 2f)
        val catches = abs(free * 2f - near) < .09f
        val now = if (catches) near else NONE
        val seen = a + lag
        a = if (catches) near / 2f else free
        if (isJump || now != tick) lag = seen - a
        if (catches && now != tick) onCatch()
        tick = now
    }

    override fun up() {
        if (!isHeld) return
        isHeld = false
        let = 0f
    }

    override fun advance(dt: Float): Boolean {
        lag *= exp(-dt * 18f)
        if (abs(lag) < .002f) lag = 0f
        held += ((if (isHeld) 1f else 0f) - held) * (dt * 14f).coerceAtMost(1f)
        let += dt
        var moves = isHeld || lag != 0f || held > .01f || let < RUN
        for (i in trail.indices) {
            trail[i] += (a + lag - trail[i]) * (1f - exp(-dt * SPEED[i]))
            if (abs(trail[i] - a) > .004f) moves = true
        }
        return moves
    }

    override fun draw(glow: Glow) = with(glow) {
        grid(G, ZERO, zeroY, .17f)
        val x = halfWide - 14f
        val y = zeroY
        val top = 14f - halfHigh
        // the axes with their arrows, and one unit on each
        light(-x, y, x, y, 1.5f, .5f)
        light(x, y, x - 8f, y - 4.5f, 1.5f, .5f)
        light(x, y, x - 8f, y + 4.5f, 1.5f, .5f)
        light(ZERO, barY - 62f, ZERO, top, 1.5f, .5f)
        light(ZERO, top, ZERO - 4.5f, top + 8f, 1.5f, .5f)
        light(ZERO, top, ZERO + 4.5f, top + 8f, 1.5f, .5f)
        pencil.line(ZERO + UNIT, y - 4f, ZERO + UNIT, y + 4f, 1.6f, pale, .9f)
        pencil.line(ZERO - 4f, y - UNIT, ZERO + 4f, y - UNIT, 1.6f, pale, .9f)

        val now = a + lag
        for (i in trail.indices.reversed()) if (abs(trail[i] - now) > .01f) pencil.trace(points(trail[i], y), 1f, 2f, pale, .34f - .1f * i)
        light(points(now, y), width = 3.2f)
        val u = part(let, 0f, RUN)
        if (u > 0f && u < 1f) {
            // from the middle to both ends
            val far = (curve.n / 2 * soft(u, 0f, 1f)).toInt()
            for (side in -1..1 step 2) {
                val i = curve.n / 2 + side * far
                spark(curve.points[2 * i], curve.points[2 * i + 1], 46f, 1f - u * u)
            }
        }
        formula.draw(this, 46f, 72f - halfHigh)
        slider(this, now)
    }

    /** The curve as far as there is room for it. */
    private fun points(a: Float, y: Float): FloatArray {
        val room = if (a > 0f) y + halfHigh + 6f else barY - 60f - y
        val reach = min((halfWide - ZERO) / UNIT, sqrt(room / UNIT / abs(a).coerceAtLeast(.004f)))
        return curve.set(-reach, reach, ZERO, y, UNIT) { a * it * it }
    }

    private fun slider(glow: Glow, now: Float) = with(glow) {
        val y = barY
        val x = knob(now)
        light(-LONG / 2f, y, LONG / 2f, y, 2.4f, .45f)
        light(knob(0f), y, x, y, 3.2f, .9f)
        for (i in LEAST.toInt()..MOST.toInt()) pencil.line(knob(i.toFloat()), y - 7f, knob(i.toFloat()), y + 7f, 1.6f, pale, .75f)
        spark(x, y, 34f + 22f * held, .7f)
        pencil.disc(x, y, 9f + 3f * held, -0x1)
        words.clear().add("a = ").add(now, 1, comma)
        glow.label(words, x, y - 31f - 6f * held)
    }

    private companion object {
        const val G = 32f
        const val UNIT = G

        /** Where the axes cross, so that the function has its place beside the curve. */
        const val ZERO = -72f
        const val LEAST = -1f
        const val MOST = 2f
        const val FIRST = .5f
        const val LONG = 236f
        const val RUN = .9f
        const val NONE = Int.MIN_VALUE
        val SPEED = floatArrayOf(16f, 9f, 5.5f)
    }
}
