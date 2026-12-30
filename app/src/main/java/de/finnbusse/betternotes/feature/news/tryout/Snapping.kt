package de.finnbusse.betternotes.feature.news.tryout

import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.shown
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Four lines on squared paper, and a round drawn between them with the finger: it becomes the circle that touches them. */
internal class Snapping : Trial() {
    override val seconds = 5.2f
    override val still = 5.1f

    private val ink = Ink()
    private var isDrawing = false

    /** How long the finger has not moved (s): held still at the end, the figure settles as it does in the app. */
    private var rest = 0f
    private var restX = 0f
    private var restY = 0f

    /** What the line became, how long ago (s), and its points on the way there. */
    private var figure: Figure? = null
    private var since = 0f
    private val from = FloatArray(2 * N)
    private val to = FloatArray(2 * N)
    private val now = FloatArray(2 * N)
    private val words = Words()

    /** How much is seen: of the figure that is there, of a line that became nothing and of the figure before. */
    private var dim = 1f
    private var dimTo = 1f
    private var fades = 0f
    private val gone = FloatArray(2 * N)
    private var goneSeen = 0f
    private var goneClosed = false

    override fun hand(t: Float, hand: Hand) {
        val u = part(t, .8f, 2.5f)
        val s = mix(u, soft(u, 0f, 1f), .7f)
        // a round as one draws it, a little further than once round
        val a = -1.72f + 6.42f * s
        val r = FIELD * (1f + .055f * sin(2f * a + .7f) + .04f * sin(3f * a + 2.2f) - .02f * s)
        hand.at(t, .75f, 3.05f, 3f + r * cos(a), 2f + r * sin(a))
    }

    override fun isMine(x: Float, y: Float) = abs(x) < FIELD + REACH && abs(y) < FIELD + REACH

    override fun begin() {
        leave()
        ink.clear()
    }

    override fun invite() {
        dimTo = .42f
    }

    override fun down(x: Float, y: Float) {
        leave()
        ink.clear()
        ink.add(x, y)
        fades = 0f
        isDrawing = true
        rest = 0f
        restX = x
        restY = y
    }

    override fun move(x: Float, y: Float) {
        if (!isDrawing) return
        ink.add(x, y)
        if (hypot(x - restX, y - restY) > STILL) {
            rest = 0f
            restX = x
            restY = y
        }
    }

    override fun up() {
        if (isDrawing && !settle()) cancel()
        isDrawing = false
    }

    override fun cancel() {
        if (!isDrawing) return
        isDrawing = false
        fades = 1f
    }

    /** The line becomes what it was meant to be. False when nobody can say what that is. */
    private fun settle(): Boolean {
        val meant = Figure.of(ink, G, FIELD) ?: return false
        ink.spread(N, from)
        meant.outline(N, atan2(from[1] - meant.y, from[0] - meant.x), Figure.around(ink, meant.x, meant.y) > 0f, to)
        figure = meant
        since = 0f
        dim = 1f
        dimTo = 1f
        isDrawing = false
        onCatch()
        return true
    }

    /** What is there goes. */
    private fun leave() {
        if (figure == null) return
        now.copyInto(gone)
        goneSeen = dim
        figure = null
    }

    override fun advance(dt: Float): Boolean {
        since += dt
        if (isDrawing) {
            rest += dt
            if (rest > HOLD) settle()
        }
        if (fades > 0f) fades = (fades - dt * 2.2f).coerceAtLeast(0f)
        if (goneSeen > 0f) goneSeen = (goneSeen - dt * 4f).coerceAtLeast(0f)
        dim += (dimTo - dim) * (dt * 4f).coerceAtMost(1f)
        if (abs(dimTo - dim) < .005f) dim = dimTo
        return isDrawing || fades > 0f || goneSeen > 0f || dim != dimTo || figure != null && since < SETTLED
    }

    override fun draw(glow: Glow) = with(glow) {
        val there = figure
        val u = if (there == null) 0f else spring(since, .5f, .62f)
        val lit = if (there == null) 0f else shown(since, .1f, .5f, .45f)
        grid(G, alpha = .15f)
        // the lines of the paper near the figure wake up with it
        if (there != null) {
            val wake = soft(since, .1f, .7f) * dim
            for (i in -7..7) {
                val a = .20f * wake * (1f - abs(i) / 8f)
                pencil.line(i * G, -7f * G, i * G, 7f * G, 1.1f, pale, a)
                pencil.line(-7f * G, i * G, 7f * G, i * G, 1.1f, pale, a)
            }
        }
        val line = .5f + .5f * lit
        for (side in SIDES) {
            light(side * FIELD, -FIELD - OVER, side * FIELD, FIELD + OVER, 1.7f, line)
            light(-FIELD - OVER, side * FIELD, FIELD + OVER, side * FIELD, 1.7f, line)
        }
        if (goneSeen > 0f) light(gone, closed = true, width = W, power = goneSeen)
        if (there == null) {
            if (ink.count > 0 && (isDrawing || fades > 0f)) {
                val seen = if (isDrawing) 1f else soft(fades, 0f, 1f)
                light(ink.points, ink.count, width = W, power = seen)
                spark(ink.points[2 * ink.count - 2], ink.points[2 * ink.count - 1], 46f, .9f * seen)
            }
            return
        }
        for (i in 0 until 2 * N) now[i] = mix(from[i], to[i], u)
        area(now, alpha = .20f * part(since, .1f, .5f) * dim)
        light(now, closed = true, width = W, power = dim)
        // one light runs round it, and where it touches a line a point springs up
        val run = part(since, .18f, .95f)
        if (run > 0f && run < 1f) spark(there, run, dim)
        for (k in 0 until 4) {
            val x: Float
            val y: Float
            if (there.isRound) {
                x = there.x + (if (k == 0) 1 else if (k == 2) -1 else 0) * there.halfWide
                y = there.y + (if (k == 1) 1 else if (k == 3) -1 else 0) * there.halfHigh
            } else {
                x = there.x + (if (k == 0 || k == 3) 1 else -1) * there.halfWide
                y = there.y + (if (k < 2) 1 else -1) * there.halfHigh
            }
            catch(x, y, spring(since - .16f - .07f * k, .4f, .55f), dim)
        }
        val said = soft(since, .35f, .7f) * dim
        if (there.isRound) pencil.disc(there.x, there.y, 2.4f, -0x1, said)
        words.clear()
        if (there.isRound) words.add("r ").add(there.halfWide / CM, if ((there.halfWide / G * 2f).toInt() % 2 == 0) 1 else 2, comma)
        else words.add(2f * there.halfWide / CM, 1, comma).add(" × ").add(2f * there.halfHigh / CM, 1, comma)
        words.add(" cm")
        pencil.label(words, there.x + if (there.isRound) .46f * there.halfWide else 0f, there.y - if (there.isRound) 15f else 0f, 16f, -0x1, said)
    }

    private fun Glow.spark(there: Figure, run: Float, power: Float) {
        val at = soft(run, 0f, 1f) * N
        for (k in 0 until 9) {
            val i = ((at - k * 1.1f) + N).toInt() % N
            spark(now[2 * i], now[2 * i + 1], 40f - 3.4f * k, power * (1f - run * run) * (.9f - .09f * k))
        }
    }

    private companion object {
        /** One square, 5 mm, and so much is 1 cm. */
        const val G = 32f
        const val CM = 2 * G

        /** So far from the middle the four lines are: a circle between them has a radius of 1.5 cm. */
        const val FIELD = 3 * G
        const val OVER = 34f
        const val REACH = 30f
        const val W = 3f
        const val N = 128
        const val HOLD = .42f
        const val STILL = 3.5f
        const val SETTLED = 1.5f
        val SIDES = floatArrayOf(-1f, 1f)
    }
}
