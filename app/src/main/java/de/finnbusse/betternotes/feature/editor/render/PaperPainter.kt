package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Canvas
import android.graphics.Paint
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Page-space layout of the rulings (pt). Pure so it can be unit tested; [PaperPainter] turns it
 * into draw calls.
 */
object PaperGeometry {
    /** Top margin before the first ruled line. */
    fun ruledTop(spacing: Float): Float = spacing * 3f

    /** x of the vertical margin line of RULED_MARGIN / the cue column of CORNELL. */
    fun marginX(template: PaperTemplate, width: Float): Float = when (template) {
        PaperTemplate.CORNELL -> width * 0.3f
        else -> min(72f, width * 0.14f)
    }

    /** Height of the Cornell header band and the start of the summary area. */
    fun cornellHeader(height: Float, spacing: Float): Float = spacing * 3f
    fun cornellSummaryTop(height: Float): Float = height * 0.78f

    /** Inset of GRID_MARGIN (grid only inside). */
    const val GRID_INSET = 28f

    /** Music: margins and distance between staves. */
    const val MUSIC_SIDE = 40f
    const val MUSIC_TOP = 60f
    fun staffPitch(spacing: Float): Float = spacing * 4f + spacing * 7f

    /**
     * Indices k with `origin + k * step` in `[from, to]`. Writes `[first, last]` into [out]
     * (first > last when none).
     */
    fun lineRange(origin: Float, step: Float, from: Float, to: Float, out: IntArray) {
        if (step <= 0f || to < from) { out[0] = 0; out[1] = -1; return }
        out[0] = ceil((from - origin) / step - 1e-4f).toInt()
        out[1] = floor((to - origin) / step + 1e-4f).toInt()
    }

    /** Offset that centres a grid of [step] within [size] (so margins are equal on both sides). */
    fun centredOrigin(size: Float, step: Float): Float = if (size <= 0f || step <= 0f) 0f else (size % step) / 2f

    /** Rulings are skipped when their on-screen distance falls below this (px). */
    const val MIN_SCREEN_SPACING = 3.5f
}

/**
 * Draws paper colour and rulings of every [PaperTemplate] as vectors. Used by the interactive
 * canvas and by [CanvasPageRasterizer]. Not thread-safe (reuses buffers); create one per user.
 *
 * The canvas must be in page units (pt) with the page's top-left at the origin.
 */
class PaperPainter {
    private val fill = Paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private var buf = FloatArray(1024)
    private var n = 0
    private val range = IntArray(2)

    /**
     * @param pageW page width in pt, <= 0 for an infinite page
     * @param visL..visB visible part of the page (pt); rulings are generated only there
     * @param scale px per pt (for hairline widths and density culling)
     */
    fun draw(
        canvas: Canvas,
        template: PaperTemplate,
        spacing: Float,
        paperColor: Int,
        pageW: Float,
        pageH: Float,
        visL: Float,
        visT: Float,
        visR: Float,
        visB: Float,
        scale: Float,
        drawPaper: Boolean = true,
    ) {
        val infinite = pageW <= 0f || pageH <= 0f
        val l = if (infinite) visL else max(visL, 0f)
        val t = if (infinite) visT else max(visT, 0f)
        val r = if (infinite) visR else min(visR, pageW)
        val b = if (infinite) visB else min(visB, pageH)
        if (r <= l || b <= t) return
        if (drawPaper) {
            fill.color = paperColor
            canvas.drawRect(l, t, r, b, fill)
        }
        if (template == PaperTemplate.BLANK || spacing <= 0f) return
        val dark = PaperColors.isDark(paperColor)
        val minor = if (dark) 0x2EFFFFFF else 0x24000000
        val major = if (dark) 0x4DFFFFFF else 0x3D000000
        val accent = if (dark) 0x99E8857A.toInt() else 0x80D9483B.toInt()
        val hair = max(0.45f, 0.8f / scale)
        val visible = spacing * scale >= PaperGeometry.MIN_SCREEN_SPACING
        when (template) {
            PaperTemplate.BLANK -> Unit
            PaperTemplate.RULED, PaperTemplate.RULED_MARGIN -> {
                if (visible) horizontals(canvas, PaperGeometry.ruledTop(spacing), spacing, l, t, r, b, if (infinite) b else pageH - spacing, minor, hair)
                if (template == PaperTemplate.RULED_MARGIN && !infinite) {
                    vertical(canvas, PaperGeometry.marginX(template, pageW), t, b, accent, hair * 1.4f)
                }
            }
            PaperTemplate.GRID, PaperTemplate.GRID_MARGIN -> {
                val inset = if (template == PaperTemplate.GRID_MARGIN && !infinite) PaperGeometry.GRID_INSET else 0f
                val gl = max(l, inset)
                val gt = max(t, inset)
                val gr = if (infinite) r else min(r, pageW - inset)
                val gb = if (infinite) b else min(b, pageH - inset)
                if (visible && gr > gl && gb > gt) {
                    val ox = if (infinite) 0f else inset + PaperGeometry.centredOrigin(pageW - 2 * inset, spacing)
                    val oy = if (infinite) 0f else inset + PaperGeometry.centredOrigin(pageH - 2 * inset, spacing)
                    grid(canvas, ox, oy, spacing, gl, gt, gr, gb, minor, hair)
                }
            }
            PaperTemplate.DOTTED -> if (visible) {
                val ox = if (infinite) 0f else PaperGeometry.centredOrigin(pageW, spacing)
                val oy = if (infinite) 0f else PaperGeometry.centredOrigin(pageH, spacing)
                dots(canvas, ox, oy, spacing, l, t, r, b, if (dark) 0x66FFFFFF else 0x5C000000, max(1.1f, 1.6f / scale))
            }
            PaperTemplate.CORNELL -> {
                if (infinite) {
                    if (visible) horizontals(canvas, 0f, spacing, l, t, r, b, b, minor, hair)
                } else {
                    val header = PaperGeometry.cornellHeader(pageH, spacing)
                    val summary = PaperGeometry.cornellSummaryTop(pageH)
                    if (visible) horizontals(canvas, header + spacing, spacing, l, t, r, b, summary - spacing * 0.5f, minor, hair)
                    horizontal(canvas, header, l, r, major, hair * 1.6f)
                    horizontal(canvas, summary, l, r, major, hair * 1.6f)
                    vertical(canvas, PaperGeometry.marginX(template, pageW), max(t, header), min(b, summary), major, hair * 1.6f)
                }
            }
            PaperTemplate.GRAPH_MM -> {
                val ox = if (infinite) 0f else PaperGeometry.centredOrigin(pageW, spacing * 10f)
                val oy = if (infinite) 0f else PaperGeometry.centredOrigin(pageH, spacing * 10f)
                if (visible) grid(canvas, ox, oy, spacing, l, t, r, b, if (dark) 0x1AFFFFFF else 0x14000000, hair * 0.8f)
                if (spacing * 5f * scale >= PaperGeometry.MIN_SCREEN_SPACING) grid(canvas, ox, oy, spacing * 5f, l, t, r, b, minor, hair)
                if (spacing * 10f * scale >= PaperGeometry.MIN_SCREEN_SPACING) grid(canvas, ox, oy, spacing * 10f, l, t, r, b, major, hair * 1.3f)
            }
            PaperTemplate.ISOMETRIC -> if (visible) isometric(canvas, spacing, l, t, r, b, minor, hair)
            PaperTemplate.MUSIC -> music(canvas, spacing, pageW, pageH, infinite, l, t, r, b, major, hair)
        }
    }

    private fun ensure(extra: Int) {
        if (n + extra > buf.size) buf = buf.copyOf(max(buf.size * 2, n + extra))
    }

    private fun flushLines(canvas: Canvas, color: Int, width: Float) {
        if (n == 0) return
        line.color = color
        line.strokeWidth = width
        canvas.drawLines(buf, 0, n, line)
        n = 0
    }

    private fun horizontals(canvas: Canvas, origin: Float, step: Float, l: Float, t: Float, r: Float, b: Float, limit: Float, color: Int, width: Float) {
        PaperGeometry.lineRange(origin, step, max(t, origin), min(b, limit), range)
        n = 0
        for (k in range[0]..range[1]) {
            ensure(4)
            val y = origin + k * step
            buf[n++] = l; buf[n++] = y; buf[n++] = r; buf[n++] = y
        }
        flushLines(canvas, color, width)
    }

    private fun horizontal(canvas: Canvas, y: Float, l: Float, r: Float, color: Int, width: Float) {
        line.color = color
        line.strokeWidth = width
        canvas.drawLine(l, y, r, y, line)
    }

    private fun vertical(canvas: Canvas, x: Float, t: Float, b: Float, color: Int, width: Float) {
        if (b <= t) return
        line.color = color
        line.strokeWidth = width
        canvas.drawLine(x, t, x, b, line)
    }

    private fun grid(canvas: Canvas, ox: Float, oy: Float, step: Float, l: Float, t: Float, r: Float, b: Float, color: Int, width: Float) {
        n = 0
        PaperGeometry.lineRange(oy, step, t, b, range)
        for (k in range[0]..range[1]) {
            ensure(4)
            val y = oy + k * step
            buf[n++] = l; buf[n++] = y; buf[n++] = r; buf[n++] = y
        }
        PaperGeometry.lineRange(ox, step, l, r, range)
        for (k in range[0]..range[1]) {
            ensure(4)
            val x = ox + k * step
            buf[n++] = x; buf[n++] = t; buf[n++] = x; buf[n++] = b
        }
        flushLines(canvas, color, width)
    }

    private fun dots(canvas: Canvas, ox: Float, oy: Float, step: Float, l: Float, t: Float, r: Float, b: Float, color: Int, size: Float) {
        PaperGeometry.lineRange(ox, step, l, r, range)
        val c0 = range[0]
        val c1 = range[1]
        PaperGeometry.lineRange(oy, step, t, b, range)
        n = 0
        for (row in range[0]..range[1]) {
            val y = oy + row * step
            for (col in c0..c1) {
                ensure(2)
                buf[n++] = ox + col * step
                buf[n++] = y
            }
        }
        if (n == 0) return
        dot.color = color
        dot.strokeWidth = size
        canvas.drawPoints(buf, 0, n, dot)
        n = 0
    }

    /** Three families of lines (vertical and ±30°) forming equilateral triangles of side [step]. */
    private fun isometric(canvas: Canvas, step: Float, l: Float, t: Float, r: Float, b: Float, color: Int, width: Float) {
        val d = step * sqrt(3f) / 2f // distance between parallel lines
        n = 0
        // vertical lines x = k * d
        PaperGeometry.lineRange(0f, d, l, r, range)
        for (k in range[0]..range[1]) {
            ensure(4)
            val x = k * d
            buf[n++] = x; buf[n++] = t; buf[n++] = x; buf[n++] = b
        }
        // slanted lines y = ±tan30 * x + c, spaced `step` along y
        val tan30 = 1f / sqrt(3f)
        for (sign in intArrayOf(1, -1)) {
            val slope = sign * tan30
            // c = y - slope * x over the corners
            val c1 = t - slope * l
            val c2 = t - slope * r
            val c3 = b - slope * l
            val c4 = b - slope * r
            val cMin = min(min(c1, c2), min(c3, c4))
            val cMax = max(max(c1, c2), max(c3, c4))
            PaperGeometry.lineRange(0f, step, cMin, cMax, range)
            for (k in range[0]..range[1]) {
                ensure(4)
                val c = k * step
                buf[n++] = l; buf[n++] = slope * l + c; buf[n++] = r; buf[n++] = slope * r + c
            }
        }
        canvas.save()
        canvas.clipRect(l, t, r, b)
        flushLines(canvas, color, width)
        canvas.restore()
    }

    private fun music(canvas: Canvas, step: Float, pageW: Float, pageH: Float, infinite: Boolean, l: Float, t: Float, r: Float, b: Float, color: Int, width: Float) {
        val pitch = PaperGeometry.staffPitch(step)
        val top = if (infinite) 0f else PaperGeometry.MUSIC_TOP
        val left = if (infinite) l else max(l, PaperGeometry.MUSIC_SIDE)
        val right = if (infinite) r else min(r, pageW - PaperGeometry.MUSIC_SIDE)
        if (right <= left) return
        val staffHeight = step * 4f
        PaperGeometry.lineRange(top, pitch, t - staffHeight, b, range)
        n = 0
        for (k in range[0]..range[1]) {
            val y0 = top + k * pitch
            if (!infinite && (y0 < top || y0 + staffHeight > pageH - PaperGeometry.MUSIC_TOP * 0.5f)) continue
            for (i in 0 until 5) {
                ensure(4)
                val y = y0 + i * step
                buf[n++] = left; buf[n++] = y; buf[n++] = right; buf[n++] = y
            }
        }
        flushLines(canvas, color, width)
    }
}
