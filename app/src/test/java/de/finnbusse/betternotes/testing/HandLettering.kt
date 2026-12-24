package de.finnbusse.betternotes.testing

import kotlin.math.hypot
import kotlin.math.sin

/**
 * A small single-stroke hand: turns words into pen strokes that look like handwriting, for
 * pictures and tests that need real writing instead of wavy lines. Every letter is a few control
 * points (baseline 0, x-height 1, ascender 2, y up) smoothed into a curve; slant, baseline and
 * size wander a little, always in the same way.
 */
object HandLettering {
    /** One pen stroke: x, y (pt) and pressure of each sample. */
    class PenStroke(val xs: FloatArray, val ys: FloatArray, val ps: FloatArray)

    private class Glyph(val width: Float, val strokes: List<FloatArray>)

    private fun glyph(width: Double, spec: String) = Glyph(
        width.toFloat(),
        spec.split("/").map { s -> s.trim().split(Regex("[ ,]+")).map { it.toFloat() }.toFloatArray() },
    )

    private val glyphs: Map<Char, Glyph> = mapOf(
        'a' to glyph(0.95, "0.8,0.85 0.5,1 0.15,0.75 0.08,0.35 0.3,0.02 0.6,0.15 0.8,0.6 0.8,0.9 0.78,0.3 0.95,0.02"),
        'b' to glyph(0.85, "0.1,2 0.1,1 0.1,0.05 / 0.1,0.6 0.4,1 0.75,0.7 0.7,0.2 0.4,0 0.1,0.15"),
        'c' to glyph(0.78, "0.7,0.85 0.4,1 0.1,0.65 0.12,0.25 0.4,0 0.72,0.15"),
        'd' to glyph(0.95, "0.75,0.85 0.4,1 0.1,0.6 0.15,0.15 0.45,0 0.75,0.35 0.8,1.2 0.8,2 0.78,0.3 0.92,0"),
        'e' to glyph(0.8, "0.1,0.5 0.4,0.52 0.7,0.65 0.55,0.97 0.3,0.97 0.08,0.6 0.15,0.15 0.45,0 0.75,0.2"),
        'f' to glyph(0.62, "0.65,1.9 0.45,2 0.3,1.7 0.28,1 0.25,0 / 0.05,1 0.6,1.02"),
        'g' to glyph(0.9, "0.75,0.85 0.4,1 0.1,0.6 0.2,0.15 0.5,0.05 0.75,0.5 0.78,0.95 0.75,0 0.6,-0.8 0.3,-0.95 0.08,-0.7"),
        'h' to glyph(0.9, "0.1,2 0.1,1 0.1,0 / 0.1,0.55 0.4,1 0.7,0.85 0.72,0.3 0.78,0"),
        'i' to glyph(0.45, "0.15,1 0.15,0.3 0.25,0 0.38,0.05 / 0.15,1.45 0.17,1.38"),
        'j' to glyph(0.45, "0.25,1 0.25,0 0.15,-0.8 -0.1,-0.9 / 0.25,1.45 0.27,1.38"),
        'k' to glyph(0.82, "0.1,2 0.1,1 0.1,0 / 0.65,1 0.15,0.5 0.4,0.3 0.75,0"),
        'l' to glyph(0.45, "0.15,2 0.13,0.9 0.15,0.2 0.3,0 0.4,0.08"),
        'm' to glyph(1.3, "0.08,1 0.1,0.5 0.1,0 / 0.1,0.6 0.35,1 0.58,0.85 0.6,0 / 0.6,0.6 0.85,1 1.1,0.85 1.12,0.2 1.22,0"),
        'n' to glyph(0.92, "0.08,1 0.1,0.5 0.1,0 / 0.1,0.6 0.4,1 0.7,0.85 0.72,0.25 0.82,0"),
        'o' to glyph(0.85, "0.4,1 0.1,0.65 0.12,0.2 0.42,0 0.74,0.3 0.72,0.75 0.42,1 0.3,0.97"),
        'p' to glyph(0.85, "0.1,1 0.1,0 0.08,-1 / 0.1,0.6 0.4,1 0.75,0.7 0.7,0.2 0.4,0 0.1,0.2"),
        'q' to glyph(0.9, "0.75,0.85 0.4,1 0.1,0.6 0.2,0.15 0.5,0.05 0.75,0.5 0.78,0.95 0.75,0 0.75,-0.95"),
        'r' to glyph(0.62, "0.1,1 0.12,0.5 0.1,0 / 0.11,0.6 0.3,0.95 0.55,0.95"),
        's' to glyph(0.68, "0.58,0.85 0.35,1 0.12,0.8 0.3,0.55 0.55,0.35 0.5,0.08 0.25,0 0.05,0.12"),
        't' to glyph(0.65, "0.3,1.6 0.28,0.8 0.3,0.15 0.48,0 0.62,0.1 / 0.05,1.05 0.58,1.08"),
        'u' to glyph(0.95, "0.1,1 0.1,0.3 0.35,0 0.65,0.2 0.75,0.6 0.76,1 0.76,0.3 0.9,0"),
        'v' to glyph(0.8, "0.08,1 0.35,0 0.4,0.02 0.72,1"),
        'w' to glyph(1.1, "0.08,1 0.28,0 0.55,0.8 0.8,0 1.02,1"),
        'x' to glyph(0.78, "0.08,1 0.7,0 / 0.68,1 0.06,0"),
        'y' to glyph(0.85, "0.1,1 0.15,0.4 0.4,0.1 0.7,0.4 / 0.76,1 0.7,0 0.5,-0.8 0.2,-0.95"),
        'z' to glyph(0.78, "0.1,1 0.4,1 0.65,1 0.4,0.5 0.1,0 0.4,0 0.7,0.02"),
        'A' to glyph(1.05, "0.05,0 0.5,1.9 0.95,0 / 0.22,0.7 0.8,0.72"),
        'B' to glyph(0.95, "0.1,1.9 0.1,0 / 0.1,1.85 0.6,1.8 0.7,1.3 0.15,1 0.75,0.85 0.8,0.2 0.4,0 0.1,0.03"),
        'D' to glyph(1.05, "0.1,1.9 0.1,0 / 0.1,1.9 0.6,1.8 0.95,1.1 0.8,0.3 0.4,0 0.1,0"),
        'E' to glyph(0.9, "0.8,1.9 0.1,1.85 0.1,0.95 0.1,0.02 0.85,0.02 / 0.1,1 0.65,1"),
        'F' to glyph(0.85, "0.85,1.9 0.12,1.85 0.1,1 0.1,0 / 0.1,1 0.65,1"),
        'G' to glyph(1.05, "0.9,1.6 0.55,1.92 0.12,1.3 0.15,0.4 0.55,0 0.9,0.3 0.92,0.85 0.55,0.85"),
        'H' to glyph(1.05, "0.1,1.9 0.1,0 / 0.9,1.9 0.9,0 / 0.1,0.95 0.9,1"),
        'I' to glyph(0.4, "0.2,1.9 0.18,1 0.2,0"),
        'K' to glyph(0.95, "0.1,1.9 0.1,0 / 0.85,1.9 0.15,0.9 0.9,0"),
        'L' to glyph(0.85, "0.12,1.9 0.1,0.9 0.12,0.02 0.8,0"),
        'M' to glyph(1.25, "0.08,0 0.15,1.9 0.6,0.7 1.05,1.9 1.15,0"),
        'O' to glyph(1.05, "0.5,1.9 0.12,1.4 0.1,0.5 0.5,0 0.92,0.5 0.9,1.4 0.52,1.9 0.38,1.82"),
        'P' to glyph(0.85, "0.1,1.9 0.1,0 / 0.1,1.85 0.6,1.85 0.78,1.4 0.55,0.95 0.1,0.9"),
        'S' to glyph(0.9, "0.8,1.65 0.5,1.92 0.15,1.6 0.4,1.1 0.8,0.7 0.7,0.15 0.35,0 0.05,0.25"),
        'T' to glyph(1.0, "0.5,1.9 0.48,1 0.5,0 / 0,1.88 1,1.92"),
        'W' to glyph(1.35, "0.05,1.9 0.35,0 0.65,1.4 0.95,0 1.3,1.9"),
        '1' to glyph(0.6, "0.1,1.4 0.4,1.9 0.4,1 0.4,0"),
        '2' to glyph(0.85, "0.1,1.5 0.4,1.9 0.7,1.5 0.5,0.8 0.08,0.02 0.8,0"),
        '3' to glyph(0.8, "0.1,1.7 0.45,1.9 0.65,1.5 0.35,1.05 0.7,0.7 0.6,0.1 0.3,0 0.08,0.2"),
        '4' to glyph(0.85, "0.5,1.9 0.1,0.7 0.8,0.7 / 0.6,1.1 0.6,0"),
        '=' to glyph(0.85, "0.1,0.55 0.75,0.57 / 0.1,0.95 0.75,0.97"),
        '+' to glyph(0.9, "0.1,0.8 0.8,0.8 / 0.45,1.2 0.45,0.4"),
        '-' to glyph(0.7, "0.1,0.7 0.6,0.72"),
        '.' to glyph(0.35, "0.12,0.04 0.16,0"),
        ',' to glyph(0.35, "0.16,0.1 0.08,-0.25"),
        ':' to glyph(0.35, "0.14,0.9 0.17,0.85 / 0.14,0.12 0.17,0.07"),
        '!' to glyph(0.4, "0.2,1.9 0.17,0.6 / 0.16,0.08 0.18,0.02"),
    )

    /** The width of [text] in pt at x-height [size]. */
    fun width(text: String, size: Float): Float = text.fold(0f) { x, c -> x + advance(c) * size }

    private fun advance(c: Char): Float = if (c == ' ') 0.62f else (glyphs[c]?.width ?: 0.6f) + 0.12f

    /** The strokes of [text] with its baseline starting at ([x], [y]) pt, rising by [slope] (pt per pt). */
    fun strokes(text: String, x: Float, y: Float, size: Float, slope: Float = 0f, step: Float = 1.1f): List<PenStroke> {
        val out = ArrayList<PenStroke>()
        var pen = x
        text.forEachIndexed { index, c ->
            val wobble = size * 0.07f * sin(index * 2.3f + x)
            val grow = size * (1f + 0.05f * sin(index * 1.7f + y))
            glyphs[c]?.strokes?.forEach { s ->
                val n = s.size / 2
                val px = FloatArray(n) { pen + (s[it * 2] + 0.16f * s[it * 2 + 1]) * grow }
                val py = FloatArray(n) { y - s[it * 2 + 1] * grow + wobble - (px[it] - x) * slope }
                out += smooth(px, py, step, index)
            }
            pen += advance(c) * size
        }
        return out
    }

    /** Catmull-Rom through the points, sampled about every [step] pt, light at both ends. */
    private fun smooth(px: FloatArray, py: FloatArray, step: Float, seed: Int): PenStroke {
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        for (i in 0 until px.size - 1) {
            val i0 = maxOf(0, i - 1)
            val i3 = minOf(px.size - 1, i + 2)
            val n = maxOf(2, (hypot(px[i + 1] - px[i], py[i + 1] - py[i]) / step).toInt())
            for (k in 0 until n) {
                val t = k / n.toFloat()
                xs += spline(px[i0], px[i], px[i + 1], px[i3], t)
                ys += spline(py[i0], py[i], py[i + 1], py[i3], t)
            }
        }
        xs += px.last()
        ys += py.last()
        val last = (xs.size - 1).coerceAtLeast(1)
        val pressures = FloatArray(xs.size) { i ->
            val t = i / last.toFloat()
            (0.42f + 0.28f * sin(Math.PI.toFloat() * t) + 0.06f * sin(i * 0.7f + seed)).coerceIn(0.15f, 0.9f)
        }
        return PenStroke(xs.toFloatArray(), ys.toFloatArray(), pressures)
    }

    private fun spline(a: Float, b: Float, c: Float, d: Float, t: Float): Float =
        0.5f * ((2f * b) + (c - a) * t + (2f * a - 5f * b + 4f * c - d) * t * t + (3f * b - a - 3f * c + d) * t * t * t)
}
