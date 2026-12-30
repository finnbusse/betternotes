package de.finnbusse.betternotes.testing

import de.finnbusse.betternotes.core.engine.NativeEngine
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** Figures as a test wants them: laid down as the shapes tool does it, and every handle put to its place. */
object Figures {
    /**
     * A figure of the [kind] on the engine page [page] whose handles lie at [at] (`x, y` each, in pt); an ellipse in the box
     * between two of them. Its id.
     */
    fun put(page: Long, kind: Int, argb: Int, vararg at: Float, width: Float = 1.6f, brush: Int = NativeEngine.BRUSH_SHAPE, flags: Int = 0, time: Long = System.currentTimeMillis()): Long {
        val dirty = FloatArray(4)
        val isBox = kind == NativeEngine.SHAPE_ELLIPSE && at.size == 4
        val stroke = NativeEngine.strokeBegin(page, brush, argb, width, 0f, flags, time)
        NativeEngine.strokeSetShape(stroke, kind, GLASS, null, 0)
        NativeEngine.strokeAdd(stroke, floatArrayOf(at[0], at[1], 0.5f, 0f, 0f, if (isBox) at[2] else at[0] + 60f, if (isBox) at[3] else at[1] + 40f, 0.5f, 0f, 50f), 2, null, 0)
        val id = NativeEngine.strokeEnd(stroke, dirty)
        if (isBox) return id
        // where one handle takes others along, the second time all of them are where they belong
        repeat(2) { for (i in 0 until at.size / 2) move(page, id, i, at[2 * i], at[2 * i + 1]) }
        return id
    }

    /** The handle [i] of the figure [id] goes to ([x], [y]); [i] -1: all of it by that much. One undo step, if anything moves. */
    fun move(page: Long, id: Long, i: Int, x: Float, y: Float): Boolean {
        val from = handles(page, id)
        val fx = if (i < 0) 0f else from[2 * i]
        val fy = if (i < 0) 0f else from[2 * i + 1]
        val pull = NativeEngine.figureBegin(page, id, i, fx, fy, GLASS, null, 0)
        if (pull == 0L) return false
        NativeEngine.figureMove(pull, x, y, Float.NaN)
        return NativeEngine.figureEnd(pull, FloatArray(4))
    }

    /** Where the handles of the figure [id] lie, `x, y` each; empty for whatever is no figure. */
    fun handles(page: Long, id: Long): FloatArray {
        val state = NativeEngine.figureState(page, id) ?: return FloatArray(0)
        return FloatArray(2 * state[3].toInt()) { state[4 + it / 2 * 3 + it % 2] }
    }

    /** `SHAPE_*`, 0 for whatever is no figure. */
    fun code(page: Long, id: Long): Int = NativeEngine.figureState(page, id)?.get(0)?.toInt() ?: 0

    /** Whether the engine finds what a figure can catch on: the end of a line comes to rest just beside level. */
    fun catches(): Boolean {
        val file = File.createTempFile("catches", ".bnp").also { it.delete() }
        val page = NativeEngine.pageOpen(file.path)
        val id = put(page, NativeEngine.SHAPE_LINE, 0xFF000000.toInt(), 100f, 300f, 400f, 380f)
        val pull = NativeEngine.figureBegin(page, id, 1, 400f, 380f, GLASS, null, NativeEngine.SNAP_CATCHES)
        for (i in 1..40) NativeEngine.figureMove(pull, 400f, 380f - 2f * i.coerceAtMost(39), 8f * i)
        val now = NativeEngine.figureMove(pull, 400f, 302f, 900f)
        NativeEngine.figureCancel(pull)
        NativeEngine.pageClose(page)
        file.delete()
        return now[8] == now[5]
    }

    /** How long the side from the handle [i] of a closed figure to the next one is, or to the one [step] further. */
    fun side(at: FloatArray, i: Int, step: Int = 1): Float {
        val n = at.size / 2
        val j = (i + step + n) % n
        return hypot(at[2 * j] - at[2 * i], at[2 * j + 1] - at[2 * i + 1])
    }

    /** The angle between the two sides at the handle [i] of a closed figure, degrees. */
    fun angle(at: FloatArray, i: Int): Float {
        val n = at.size / 2
        val a = (i + n - 1) % n
        val b = (i + 1) % n
        val ax = at[2 * a] - at[2 * i]
        val ay = at[2 * a + 1] - at[2 * i + 1]
        val bx = at[2 * b] - at[2 * i]
        val by = at[2 * b + 1] - at[2 * i + 1]
        return Math.toDegrees(atan2(abs(ax * by - ay * bx), ax * bx + ay * by).toDouble()).toFloat()
    }

    private const val GLASS = 25.4f / 72f
}
