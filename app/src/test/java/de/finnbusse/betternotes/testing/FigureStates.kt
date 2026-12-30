package de.finnbusse.betternotes.testing

import de.finnbusse.betternotes.core.engine.NativeEngine
import kotlin.math.cos
import kotlin.math.sin

/** What the engine says about figures, made by hand: `code, closed, caught, n, (x, y, role)*, centreX, centreY, hints, (x1, y1, x2, y2)*`. */
object FigureStates {
    /** A path with straight sides through [at] (`x, y` each). */
    fun path(vararg at: Float, closed: Boolean = false, smooth: Set<Int> = emptySet(), hints: List<FloatArray> = emptyList(), caught: Int = 0): FloatArray {
        val n = at.size / 2
        val code = when {
            smooth.isNotEmpty() -> 8
            !closed -> if (n == 2) NativeEngine.SHAPE_LINE else 7
            n == 3 -> NativeEngine.SHAPE_TRIANGLE
            else -> NativeEngine.SHAPE_POLYGON
        }
        var x = 0f
        var y = 0f
        for (i in 0 until n) {
            x += at[2 * i] / n
            y += at[2 * i + 1] / n
        }
        val nodes = List(n) { listOf(at[2 * it], at[2 * it + 1], if (it in smooth) 1f else 0f) }.flatten()
        return (listOf(code.toFloat(), if (closed) 1f else 0f, caught.toFloat(), n.toFloat()) + nodes + listOf(x, y, hints.size.toFloat()) + hints.flatMap { it.toList() }).toFloatArray()
    }

    fun closed(vararg at: Float, hints: List<FloatArray> = emptyList()) = path(*at, closed = true, hints = hints)

    /** An ellipse with the half axes [a] and [b], turned by [turn] degrees. */
    fun ellipse(x: Float, y: Float, a: Float, b: Float = a, turn: Float = 0f, hints: List<FloatArray> = emptyList()): FloatArray {
        val w = Math.toRadians(turn.toDouble())
        val ux = (a * cos(w)).toFloat()
        val uy = (a * sin(w)).toFloat()
        val vx = (-b * sin(w)).toFloat()
        val vy = (b * cos(w)).toFloat()
        val ends = listOf(x + ux, y + uy, 2f, x + vx, y + vy, 2f, x - ux, y - uy, 2f, x - vx, y - vy, 2f)
        return (listOf(NativeEngine.SHAPE_ELLIPSE.toFloat(), 1f, 0f, 4f) + ends + listOf(x, y, hints.size.toFloat()) + hints.flatMap { it.toList() }).toFloatArray()
    }

    fun point(x: Float, y: Float) = floatArrayOf(x, y, x, y)
}
