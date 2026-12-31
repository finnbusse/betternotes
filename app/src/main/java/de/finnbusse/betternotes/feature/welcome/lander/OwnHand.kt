package de.finnbusse.betternotes.feature.welcome.lander

import de.finnbusse.betternotes.feature.news.stage.Writing
import kotlin.math.hypot

/**
 * A word as somebody wrote it with a pen: where the pen was, one point after the other at equal steps in time. So it is written again
 * just as it was then, slowly in the curves and fast on the straight lines, and where the pen was slow it left more ink.
 *
 * @param code one stroke after the other, in hundredths, from the left end of the word on its base line; every point but the first of a
 *   stroke counted from the one before
 */
internal class OwnHand(code: String) {
    private val lines: List<List<FloatArray>> = code.split(';').map { stroke ->
        var x = 0f
        var y = 0f
        stroke.split(',').map { point ->
            val (dx, dy) = point.trim().split(' ')
            x += dx.toInt() / 100f
            y += dy.toInt() / 100f
            floatArrayOf(x, y)
        }
    }

    val width = lines.maxOf { line -> line.maxOf { it[0] } }
    val ascent = -lines.minOf { line -> line.minOf { it[1] } }
    val descent = lines.maxOf { line -> line.maxOf { it[1] } }

    /** The word [scale] times as large, with its base line from ([left], [base]) and a line of [thick]. */
    fun strokes(left: Float, base: Float, scale: Float, thick: Float): List<Writing.Stroke> {
        val usual = lines.flatMap { line -> line.zipWithNext { a, b -> hypot(b[0] - a[0], b[1] - a[1]) } }.sorted().let { it[it.size * 2 / 3] }
        // On its way to the next stroke the pen is faster than on the paper.
        var time = 0f
        val begins = lines.mapIndexed { i, line ->
            if (i > 0) {
                val from = lines[i - 1].last()
                time += LIFT + hypot(line[0][0] - from[0], line[0][1] - from[1]) / (usual * 3f)
            }
            time.also { time += line.size - 1 }
        }
        return lines.mapIndexed { i, line ->
            val speed = line.indices.map { k ->
                val near = (k - 2).coerceAtLeast(0)..(k + 2).coerceAtMost(line.size - 1)
                near.zipWithNext { a, b -> hypot(line[b][0] - line[a][0], line[b][1] - line[a][1]) }.average().toFloat() / usual
            }
            val n = (line.size - 1) * FINE + 1
            val x = FloatArray(n)
            val y = FloatArray(n)
            val width = FloatArray(n)
            val at = FloatArray(n)
            for (j in 0 until n) {
                val u = j / FINE.toFloat()
                x[j] = left + scale * round(line, 0, u)
                y[j] = base + scale * round(line, 1, u)
                val k = u.toInt().coerceAtMost(line.size - 2)
                val pace = speed[k] + (speed[k + 1] - speed[k]) * (u - k)
                width[j] = thick * (1.16f - .24f * pace).coerceIn(.80f, 1.14f)
                at[j] = (begins[i] + u) / time
            }
            Writing.Stroke(x, y, width, at)
        }
    }

    /** The line through the points at [u], counted in points: it passes them softly, as a wrist does. */
    private fun round(line: List<FloatArray>, axis: Int, u: Float): Float {
        val k = (u + .5f).toInt().coerceIn(0, line.size - 1)
        val here = line[k][axis]
        val before = line[(k - 1).coerceAtLeast(0)][axis]
        val after = line[(k + 1).coerceAtMost(line.size - 1)][axis]
        if (k == 0) return here + (after - here) * u
        if (k == line.size - 1) return before + (here - before) * (u - k + 1)
        val t = u - k + .5f
        val from = (before + here) / 2f
        val to = (here + after) / 2f
        return (1 - t) * (1 - t) * from + 2 * (1 - t) * t * here + t * t * to
    }

    companion object {
        private const val FINE = 4
        private const val LIFT = 3f

        /** The words there are. */
        fun of(text: String): OwnHand? = if (text == "einfällt") comesToMind else null

        private val comesToMind by lazy(LazyThreadSafetyMode.PUBLICATION) {
            OwnHand(
                """
            536 -1075, 8 8, 10 5, 34 -12, 78 -10, 122 -11, 147 -28, 140 -63, 118 -114, 83 -121, 41 -124, 2 -119, -34 -109, -88 -88,
            -131 -59, -178 -31, -193 11, -197 49, -184 130, -154 218, -103 249, -57 266, 37 273, 164 250, 248 215, 303 125, 327 43,
            322 -18, 297 -125, 262 -171, 205 -188, 155 -188, 108 -183, 58 -154, 31 -109, 32 -73, 13 -32, 21 3, 23 31, 46 97, 66 179,
            88 185, 93 214, 95 182, 76 171, 58 114, 47 14, 6 -37, -23 -204;
            2051 -2537, -9 -3, 6 3, 3 3, 7 35, 30 76, 65 95;
            3989 -1289, 7 5, 1 1, 4 9, 4 12, 26 88, 78 189, 97 254, 119 273, 111 236, 104 164, 85 81, 68 7, 37 -104, 33 -205, 33 -237,
            36 -218, 40 -169, 54 -120, 68 -55, 86 -6, 145 59, 152 170, 158 232, 156 234, 148 210, 132 166, 98 97, 65 34, 26 -52;
            7377 -2661, -21 -18, -52 -93, -91 -88, -71 -60, -75 -25, -38 38, -21 200, 57 454, 255 791, 330 973, 318 934, 322 880, 285 713,
            200 502, 108 277, 39 114, -27 6, -232 -157, -316 -332, -276 -390, -230 -393, -121 -288, -31 -222, 56 -111, 119 -55, 105 -17;
            9621 -555, -5 -13, -25 -38, -38 -58, -47 -56, -62 -50, -85 -42, -92 -21, -100 3, -99 19, -62 57, -42 117, -14 167, 30 194,
            116 186, 157 142, 180 87, 154 -2, 125 -94, 88 -201, 47 -196, 21 -185, -11 -146, 12 -63, 14 -19, 16 30, 27 88, 55 126, 73 134,
            86 130, 91 125, 89 91, 91 47, 72 24;
            8710 -2543, 13 0, 9 3, 27 5, 42 -4, 54 15, 82 2;
            9493 -2388, -12 3, 6 -2, -2 2, 5 2, 4 -2, 22 15, 51 12;
            10969 -2873, -6 7, 1 32, 5 97, 44 210, 102 303, 122 402, 135 446, 144 457, 127 380, 106 284, 80 166, 47 80, 31 18;
            12299 -2622, 0 32, 12 48, 33 146, 55 224, 78 292, 86 350, 98 400, 102 365, 93 317, 83 239, 64 153, 41 85, 25 34, 17 0;
            13519 -2579, 5 15, -1 53, 22 139, 55 223, 84 325, 96 402, 121 422, 103 395, 90 312, 71 201;
            13774 -956, 16 2, 103 -6, 170 -18, 182 -25, 173 -7, 144 -13, 125 -21
                """.trim(),
            )
        }
    }
}
