package de.finnbusse.betternotes.feature.editor.canvas

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A hand that marks print: it trembles, comes down beside where it wants to be, drifts from a long
 * line and drags the pen along when it lifts it. A sample every [STEP_MS]. Places are pt of the
 * page, everything the hand does wrong is millimetres on the glass; the same [seed], the same hand.
 */
internal class PrintHand(glassMmPerPt: Float, seed: Int = 1) {
    val random = Random(seed.toLong() * 7919)
    private val mm = 1 / glassMmPerPt

    /**
     * What the hand does wrong: it rests for [restMs] before it goes; [tremble] at 7 to 11 Hz; it
     * comes down [hookX], [hookY] beside the start; it is [drift] too low at the end, more and
     * more; it is dragged [flickX], [flickY] away in the last 30 ms. [speed]: mm/s. [noise] is not
     * the hand's: so far beside the tip the glass sees the pen.
     */
    data class Way(
        val tremble: Float = 0.15f, val hookX: Float = 0f, val hookY: Float = 0f, val drift: Float = 0f,
        val flickX: Float = 0f, val flickY: Float = 0f, val speed: Float = 110f,
        val restMs: Float = 0f, val noise: Float = 0.015f,
    )

    /** How somebody marks who is not thinking about it. */
    fun usual(): Way = Way(
        tremble = 0.08f + 0.2f * random.nextFloat(),
        hookX = gauss(0.3f), hookY = gauss(0.35f), drift = gauss(0.7f),
        flickX = gauss(0.7f), flickY = gauss(0.8f), speed = 50f + 200f * random.nextFloat(),
        restMs = max(0f, 800f * random.nextFloat() - 400f), noise = 0.03f * random.nextFloat(),
    )

    fun gauss(sd: Float): Float = (random.nextGaussian().toFloat() * sd).coerceIn(-2.2f * sd, 2.2f * sd)

    /** Along the corners `x0, y0, x1, y1, …`. */
    fun draw(way: Way = Way(), vararg corners: Float): List<Pt> {
        val n = corners.size / 2
        val ends = FloatArray(n)
        for (i in 1 until n) ends[i] = ends[i - 1] + hypot(corners[2 * i] - corners[2 * i - 2], corners[2 * i + 1] - corners[2 * i - 1])
        val length = ends[n - 1]
        // the whole way first: the end of it is needed for the flick
        val at = MutableList((way.restMs / STEP_MS).toInt()) { 0f }
        var s = 0f
        var t = 0f
        while (s < length) {
            at += s
            t += STEP_MS / 1000f
            // the hand gets going and comes to rest
            val pace = min(1f, min(0.25f + t / 0.08f, 0.25f + (length - s) / (6f * mm)))
            s += way.speed * mm * pace * STEP_MS / 1000f
        }
        at += length
        val phases = FloatArray(4) { (2 * PI).toFloat() * random.nextFloat() }
        val rates = FloatArray(4) { 7f + 4f * random.nextFloat() }
        return at.mapIndexed { i, here ->
            var k = 1
            while (k < n - 1 && ends[k] < here) k++
            val part = if (ends[k] > ends[k - 1]) (here - ends[k - 1]) / (ends[k] - ends[k - 1]) else 0f
            val ms = i * STEP_MS
            fun shake(a: Int) = way.tremble * (0.6f * sin(2 * PI * rates[a] * ms / 1000 + phases[a]) + 0.4f * sin(2 * PI * rates[a + 1] * ms / 1000 + phases[a + 1])).toFloat()
            val landing = exp(-ms / 25f)
            val lifting = ((ms - (at.size - 1) * STEP_MS + 30f) / 30f).coerceAtLeast(0f).let { it * it }
            Pt(
                corners[2 * k - 2] + (corners[2 * k] - corners[2 * k - 2]) * part + mm * (shake(0) + gauss(way.noise) + way.hookX * landing + way.flickX * lifting),
                corners[2 * k - 1] + (corners[2 * k + 1] - corners[2 * k - 1]) * part + mm * (shake(2) + gauss(way.noise) + way.hookY * landing + way.flickY * lifting + way.drift * here / length),
            )
        }
    }

    /** Around ([x], [y]) from [from] degrees on (0 = right, 90 = below), a little more than once. */
    fun around(x: Float, y: Float, rx: Float, ry: Float, from: Float, way: Way = Way()): List<Pt> = draw(
        way,
        *FloatArray(2 * 48) { i ->
            val a = Math.toRadians((from + i / 2 * 8).toDouble())
            if (i % 2 == 0) x + rx * kotlin.math.cos(a).toFloat() else y + ry * sin(a).toFloat()
        },
    )

    companion object {
        const val STEP_MS = 4L

        /** How far [pts] have been from the height [y], in pt. */
        fun farthest(pts: List<Pt>, y: Float): Float = pts.maxOf { abs(it.y - y) }
    }
}
