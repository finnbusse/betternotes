package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.hypot

/**
 * How a line around something becomes a selection: its [ink] goes, and a dashed line that lies where it was
 * closes round what is caught. Its gaps close with it, so that it ends as the frame of the selection,
 * which shows itself from then on. A shape has no frame but dots at its corners: there the line fades
 * while it closes. The pen may take the selection along meanwhile.
 *
 * [line] is the line, `x, y` for each point, and [frame] what the frame goes around; both in pt of the page.
 */
internal class LoopClose(private val c: CanvasEditorController, private val ink: WetStroke, line: FloatArray, frame: FloatArray) : OverlayEffect {
    private val ps = ink.slot
    private val way = LoopWay(line, frame)

    /** The ink is seen with this share of its opacity. */
    private val opacity = ink.argb ushr 24
    private val rgb = ink.argb and 0xFFFFFF
    private val painter = WetInkPainter(c)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dashes = Array(DASHES) {
        val gap = GAP_DP * (1f - it / (DASHES - 1f))
        if (gap == 0f) null else DashPathEffect(floatArrayOf((2 * GAP_DP - gap) * c.density, gap * c.density), 0f)
    }
    private val path = Path()
    private val at = FloatArray(2)
    private val m = FloatArray(6)
    private var since = 0L
    private var t = 0f

    override val isBelowInk get() = false
    override fun isAbout(ps: PageSlot) = false

    override fun animate(now: Long): Boolean {
        if (since == 0L) since = now
        t = ((now - since) / CLOSE_MS).coerceIn(0f, 1f)
        return t < 1f && c.selectionState.slot === ps
    }

    override fun draw(canvas: Canvas) {
        val selection = c.selectionState
        if (selection.slot !== ps) return
        val inkLeft = 1f - t / INK_SHARE
        if (inkLeft > 0f) {
            // it is whole again when undo brings it back
            val argb = ink.argb
            ink.argb = (opacity * inkLeft + 0.5f).toInt() shl 24 or rgb
            painter.draw(canvas, ink)
            ink.argb = argb
        }
        val left = 1f - t
        val near = 1f - left * left * left
        Affine.concat(selection.live, selection.frameM, m)
        path.rewind()
        for (i in 0 until LoopWay.POINTS) {
            way.at(i, near, at)
            val x = c.toScreenX(ps, Affine.mapX(m, at[0], at[1]))
            val y = c.toScreenY(ps, Affine.mapY(m, at[0], at[1]))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        paint.color = c.colors.inkOn(ps.ground.overall)
        if (!selection.hasFrame) paint.alpha = (paint.alpha * left + 0.5f).toInt()
        paint.strokeWidth = (LassoLine.WIDTH_DP + (SelectionState.FRAME_DP - LassoLine.WIDTH_DP) * near) * c.density
        paint.pathEffect = dashes[(near * (DASHES - 1) + 0.5f).toInt()]
        canvas.drawPath(path, paint)
    }

    companion object {
        const val CLOSE_MS = 180f

        /** The ink has gone after this share of the time. */
        private const val INK_SHARE = 0.6f

        /** A dash of the lasso and the gap behind it are as long as each other. */
        private const val GAP_DP = 6f
        private const val DASHES = 13
    }
}

/**
 * The way of a closed line to a frame around the same: every point of the one has its place on the
 * other, in the same order, so that nothing crosses, and the corners of the frame come from where the
 * line reaches farthest into them.
 */
internal class LoopWay(line: FloatArray, frame: FloatArray) {
    private val from = FloatArray(2 * POINTS)
    private val to = FloatArray(2 * POINTS)

    init {
        val points = closed(line, frame)
        val n = points.size / 2
        val gone = FloatArray(n)
        for (i in 1 until n) gone[i] = gone[i - 1] + hypot(points[2 * i] - points[2 * i - 2], points[2 * i + 1] - points[2 * i - 1])
        val length = gone[n - 1]
        val corners = corners(points, gone, frame)
        val p = FloatArray(2)
        for (side in 0 until 4) {
            val next = (side + 1) % 4
            val way = (corners[next] - corners[side] + length) % length
            for (k in 0 until PER_SIDE) {
                val f = k / PER_SIDE.toFloat()
                val i = 2 * (side * PER_SIDE + k)
                pointAt(points, gone, (corners[side] + f * way) % length, p)
                from[i] = p[0]
                from[i + 1] = p[1]
                to[i] = x(side, frame) + f * (x(next, frame) - x(side, frame))
                to[i + 1] = y(side, frame) + f * (y(next, frame) - y(side, frame))
            }
        }
    }

    /** The point [i] at the share [near] of its way, into [out]. */
    fun at(i: Int, near: Float, out: FloatArray) {
        out[0] = from[2 * i] + near * (to[2 * i] - from[2 * i])
        out[1] = from[2 * i + 1] + near * (to[2 * i + 1] - from[2 * i + 1])
    }

    companion object {
        private const val PER_SIDE = 24
        const val POINTS = 4 * PER_SIDE

        /** The corners of the frame, clockwise from the top left. */
        private fun x(corner: Int, frame: FloatArray) = if (corner == 0 || corner == 3) frame[0] else frame[2]
        private fun y(corner: Int, frame: FloatArray) = if (corner < 2) frame[1] else frame[3]

        /** [line] clockwise and with its first point again at the end; a line without any length is the [frame] itself. */
        private fun closed(line: FloatArray, frame: FloatArray): FloatArray {
            var n = line.size / 2
            while (n > 1 && line[2 * n - 2] == line[0] && line[2 * n - 1] == line[1]) n--
            if (n < 3) return FloatArray(10) { if (it % 2 == 0) x(it / 2 % 4, frame) else y(it / 2 % 4, frame) }
            var area = 0f
            for (i in 0 until n) {
                val j = (i + 1) % n
                area += (line[2 * i] - line[0]) * (line[2 * j + 1] - line[1]) - (line[2 * j] - line[0]) * (line[2 * i + 1] - line[1])
            }
            return FloatArray(2 * n + 2) {
                val i = it / 2 % n
                line[2 * (if (area >= 0f) i else n - 1 - i) + it % 2]
            }
        }

        /** Where on the line ([gone] is its length up to each point) its four corners are. */
        private fun corners(points: FloatArray, gone: FloatArray, frame: FloatArray): FloatArray {
            val length = gone.last()
            val w = maxOf(frame[2] - frame[0], 1e-3f)
            val h = maxOf(frame[3] - frame[1], 1e-3f)
            val at = FloatArray(4)
            for (corner in 0 until 4) {
                val dx = (if (corner == 0 || corner == 3) -1f else 1f) / w
                val dy = (if (corner < 2) -1f else 1f) / h
                var most = -Float.MAX_VALUE
                for (i in 0 until gone.size - 1) {
                    val reach = points[2 * i] * dx + points[2 * i + 1] * dy
                    if (reach > most) {
                        most = reach
                        at[corner] = gone[i]
                    }
                }
            }
            // in this order around the line; a line that winds gives them up and has them at equal distances
            var around = 0f
            var least = length
            for (corner in 0 until 4) {
                val way = (at[(corner + 1) % 4] - at[corner] + length) % length
                around += way
                least = minOf(least, way)
            }
            if (around > 1.01f * length || least <= 0f) for (corner in 1 until 4) at[corner] = (at[0] + corner * length / 4f) % length
            return at
        }

        private fun pointAt(points: FloatArray, gone: FloatArray, way: Float, out: FloatArray) {
            var i = gone.binarySearch(way)
            if (i < 0) i = -i - 2
            i = i.coerceIn(0, gone.size - 2)
            val step = gone[i + 1] - gone[i]
            val f = if (step > 0f) ((way - gone[i]) / step).coerceIn(0f, 1f) else 0f
            out[0] = points[2 * i] + f * (points[2 * i + 2] - points[2 * i])
            out[1] = points[2 * i + 1] + f * (points[2 * i + 3] - points[2 * i + 1])
        }
    }
}
