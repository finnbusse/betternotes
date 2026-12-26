package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.core.model.LassoMode
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The line of the lasso under way and how it is drawn: in dashes that lie still, so that it only grows
 * with the pen, and a pen that rests asks for no frames.
 */
internal class LassoLine(private val c: CanvasEditorController) {
    /** The line `[x, y]` in page pt. */
    var points = FloatArray(256)
        private set

    /** Number of points. */
    var n = 0
        private set

    // The line in screen px as far as it has been drawn: open at the end, and closed as one sees it.
    private val open = Path()
    private val closed = Path()
    private val bounds = RectF()
    private var drawn = 0
    private var left = 0f
    private var top = 0f
    private var scale = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var dashes: DashPathEffect? = null
    private var dashDensity = 0f

    fun clear() {
        n = 0
        drawn = 0
    }

    /** Adds a point (page pt) unless it is where the last one is, as far as one can see. */
    fun add(x: Float, y: Float) {
        if (n > 0 && hypot(x - points[n * 2 - 2], y - points[n * 2 - 1]) * c.viewport.scale < MIN_STEP_PX) return
        if (points.size < (n + 1) * 2) points = points.copyOf(points.size * 2)
        points[n * 2] = x
        points[n * 2 + 1] = y
        n++
    }

    /** Adds what [draw] paints on (px) to [area]. */
    fun cover(ps: PageSlot, area: RectF) {
        if (n < 2) return
        update(ps)
        // half of the line, and as far as a corner of it may stick out (the miter limit of a paint)
        val out = WIDTH_DP * c.density / 2 * paint.strokeMiter
        area.union(bounds.left - out, bounds.top - out, bounds.right + out, bounds.bottom + out)
    }

    /** Draws the line on page [ps] in view coordinates. */
    fun draw(canvas: Canvas, ps: PageSlot) {
        if (n < 2) return
        update(ps)
        val dp = c.density
        paint.color = c.colors.inkOn(ps.ground.overall)
        paint.strokeWidth = WIDTH_DP * dp
        if (dp != dashDensity) {
            dashes = DashPathEffect(floatArrayOf(6f * dp, 6f * dp), 0f)
            dashDensity = dp
        }
        paint.pathEffect = dashes
        canvas.drawPath(closed, paint)
    }

    /** Brings the paths up to date: new points are added; everything is new only when the page has moved. */
    private fun update(ps: PageSlot) {
        val l = c.toScreenX(ps, 0f)
        val t = c.toScreenY(ps, 0f)
        val s = c.viewport.scale
        if (l != left || t != top || s != scale) {
            left = l; top = t; scale = s
            drawn = 0
        }
        if (drawn == n) return
        if (c.tools.lassoMode == LassoMode.RECTANGLE) {
            val x0 = c.toScreenX(ps, points[0]); val y0 = c.toScreenY(ps, points[1])
            val x1 = c.toScreenX(ps, points[n * 2 - 2]); val y1 = c.toScreenY(ps, points[n * 2 - 1])
            bounds.set(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
            closed.rewind()
            closed.addRect(bounds, Path.Direction.CW)
        } else {
            if (drawn == 0) open.rewind()
            for (i in drawn until n) {
                val x = c.toScreenX(ps, points[2 * i])
                val y = c.toScreenY(ps, points[2 * i + 1])
                if (i == 0) {
                    open.moveTo(x, y)
                    bounds.set(x, y, x, y)
                } else {
                    open.lineTo(x, y)
                    bounds.union(x, y)
                }
            }
            closed.set(open)
            closed.close()
        }
        drawn = n
    }

    private companion object {
        const val MIN_STEP_PX = 2f
        const val WIDTH_DP = 1.5f
    }
}
