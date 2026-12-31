package de.finnbusse.betternotes.feature.welcome.lander

import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.news.stage.Painter
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** What is nothing but ink. */
internal object ThingInk {
    /** The word one says when one has understood something. */
    val aha = Thing("aha", 120f, 76f, -8f) {
        val word = string(R.string.welcome_thing_aha)
        large(word, -3.4f, 14f, min(59f, 95f / wide(word, 1f)), freeInk, 1.02f)
        draw(-54f, 29.5f, -24f, 24.4f, 12f, 22.6f, 52f, 24.6f, width = 3.2f, color = freeInk, ends = .22f, run = .4f)
        draw(-14f, 33.4f, 8f, 30.6f, 34f, 31.4f, width = 2.6f, color = freeInk, ends = .22f, run = .4f)
    }

    /** The circle of Thales over a side of a triangle, drawn with a pair of compasses and a ruler. */
    val circle = Thing("circle", 128f, 132f, 6f) {
        val r = 45f
        val y = -7f
        val ink = freeInk
        val c = -1.06f
        val cx = r * cos(c)
        val cy = y + r * sin(c)
        // the compasses begin and end at the same place, and go a little too far
        draw(*FloatArray(2 * 65) { val a = -2.2f + (2f * PI.toFloat() + .16f) * (it / 2) / 64f; if (it % 2 == 0) r * cos(a) else y + r * sin(a) }, width = 1.2f, color = ink, lively = .5f, ends = .4f, run = .05f)
        fun side(x1: Float, y1: Float, x2: Float, y2: Float) {
            val dx = (x2 - x1) * .035f
            val dy = (y2 - y1) * .035f
            draw(x1 - dx, y1 - dy, (x1 + x2) / 2f, (y1 + y2) / 2f, x2 + dx, y2 + dy, width = 2.2f, color = ink, lively = .4f, ends = .7f, run = .05f)
        }
        side(-r, y, r, y)
        side(-r, y, cx, cy)
        side(cx, cy, r, y)
        // the way from the middle to the corner
        for (i in 0 until 5) {
            val u = .06f + i * .155f
            line(cx * u, y + (cy - y) * u, cx * (u + .085f), y + (cy - y) * (u + .085f), .95f, ink)
        }
        round(0f, y, 3.6f, 3.6f, 1.8f, ink)
        fun angle(x: Float, y: Float, radius: Float, ax: Float, ay: Float, bx: Float, by: Float) {
            val from = atan2(ay - y, ax - x)
            var by2 = atan2(by - y, bx - x) - from
            if (by2 > PI) by2 -= 2f * PI.toFloat()
            if (by2 < -PI) by2 += 2f * PI.toFloat()
            draw(*FloatArray(2 * 9) { val a = from + by2 * (it / 2) / 8f; if (it % 2 == 0) x + radius * cos(a) else y + radius * sin(a) }, width = 1.2f, color = ink, lively = .5f, ends = .8f)
        }
        angle(-r, y, 17f, r, y, cx, cy)
        angle(r, y, 12f, -r, y, cx, cy)
        angle(r, y, 14.6f, -r, y, cx, cy)
        angle(cx, cy, 12f, -r, y, r, y)
        // the right angle has a dot
        val mx = (-r - cx) / hypot(-r - cx, y - cy) + (r - cx) / hypot(r - cx, y - cy)
        val my = (y - cy) / hypot(-r - cx, y - cy) + (y - cy) / hypot(r - cx, y - cy)
        round(cx + mx * 4.6f, cy + my * 4.6f, 2.4f, 2.4f, 1.2f, ink)
        words("A", -r - 13f, y + 5f, 15f, ink, 1.2f)
        words("B", r + 5f, y + 5f, 15f, ink, 1.2f)
        words("C", cx + 2f, cy - 5f, 15f, ink, 1.2f)
        words("M", -4f, y + 14f, 12f, ink, 1.1f)
        val formula = string(R.string.welcome_thing_formula)
        words(formula, 0f, 57f, min(21f, 96f / wide(formula, 1f)), ink, 1.2f, centred = true)
    }

    /** A star in one line, as one draws it at the edge of a page. */
    val star = Thing("star", 56f, 56f, 9f) {
        val r = 24f
        fun corner(i: Int, far: Float = 1f): Pair<Float, Float> {
            val a = -PI.toFloat() / 2f + i * 4f * PI.toFloat() / 5f
            return r * far * cos(a) to r * far * sin(a) + 1.5f
        }
        for (i in 0 until 5) {
            val (x1, y1) = corner(i, if (i == 0) 1.06f else 1f)
            val (x2, y2) = corner(i + 1, if (i == 4) 1.12f else 1f)
            val bend = if (i % 2 == 0) 1.1f else -.8f
            val mx = (x1 + x2) / 2f + (y2 - y1) / r * bend
            val my = (y1 + y2) / 2f - (x2 - x1) / r * bend
            draw(x1, y1, mx, my, x2 + if (i == 4) 1.5f else 0f, y2, width = 3f, color = freeInk, ends = if (i == 0 || i == 4) .5f else .9f)
        }
    }
}
