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

    /**
     * How many rulings of [spacing] a page of this size has: lines below each other, staves, or
     * squares, dots and triangles across its shorter side.
     */
    fun rulings(template: PaperTemplate, spacing: Float, width: Float, height: Float): Int {
        // The named sheets are in whole points (210 mm are 595 and not 595.3): three times 70 mm fit.
        fun whole(room: Float, step: Float): Int = floor((room + 0.5f) / step).toInt().coerceAtLeast(0)
        fun lines(first: Float, last: Float, step: Float): Int = if (last < first) 0 else whole(last - first, step) + 1
        return when (template) {
            PaperTemplate.BLANK -> 0
            PaperTemplate.RULED, PaperTemplate.RULED_MARGIN -> lines(ruledTop(spacing), height - spacing, spacing)
            PaperTemplate.CORNELL -> lines(cornellHeader(height, spacing) + spacing, cornellSummaryTop(height) - spacing * 0.5f, spacing)
            PaperTemplate.MUSIC -> lines(MUSIC_TOP, height - MUSIC_TOP * 0.5f - spacing * 4f, staffPitch(spacing))
            PaperTemplate.GRID_MARGIN -> whole(min(width, height) - 2 * GRID_INSET, spacing)
            PaperTemplate.GRID, PaperTemplate.DOTTED, PaperTemplate.GRAPH_MM, PaperTemplate.ISOMETRIC -> whole(min(width, height), spacing)
        }
    }

    /** Rulings are skipped when their on-screen distance falls below this (px). */
    const val MIN_SCREEN_SPACING = 3.5f

    /**
     * Rulings closer than this on screen (px) fade out towards [MIN_SCREEN_SPACING]: that close
     * to the pixel grid, antialiased hairlines and dots beat against it (moiré).
     */
    const val FADE_SCREEN_SPACING = 6f

    /**
     * Infinite boards never draw rulings closer than [lodSpacing] on screen. Zooming out doubles
     * the step instead ([lodLevel]), so the pattern keeps a calm, similar density at any zoom.
     * The limit is 6 dp – a board at 100 % shows the real ruling on every display – but at least
     * 8 px, where hairlines stop beating against the pixel grid.
     */
    const val LOD_SCREEN_SPACING_DP = 6f
    const val LOD_MIN_SCREEN_SPACING = 8f

    private const val MAX_LOD = 24

    private fun smooth(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    /** Opacity factor (0..1) of rulings that are [screenSpacing] px apart on screen. */
    fun densityAlpha(screenSpacing: Float): Float =
        smooth((screenSpacing - MIN_SCREEN_SPACING) / (FADE_SCREEN_SPACING - MIN_SCREEN_SPACING))

    /** Smallest on-screen distance (px) of board rulings on a display of [density] px per dp. */
    fun lodSpacing(density: Float): Float = max(LOD_MIN_SCREEN_SPACING, LOD_SCREEN_SPACING_DP * density)

    /**
     * Level of detail of an infinite board: the smallest `k >= 0` for which rulings of step
     * `spacing * 2^k` are at least [limit] px ([lodSpacing]) apart at [scale] px per pt.
     */
    fun lodLevel(spacing: Float, scale: Float, limit: Float): Int {
        if (spacing <= 0f || scale <= 0f) return 0
        var k = 0
        var px = spacing * scale
        while (px < limit && k < MAX_LOD) {
            px *= 2f
            k++
        }
        return k
    }

    /**
     * Weight (0..1) of the rulings of [step] against the next coarser level (`2 * step`, drawn
     * with `1 - weight`): 1 while they are at least 1.5 x [limit] apart, falling to 0 as they
     * reach [limit] – the moment [lodLevel] drops them – so zooming cross-fades, never pops.
     */
    fun lodWeight(step: Float, scale: Float, limit: Float): Float =
        smooth((step * scale - limit) / (limit * 0.5f))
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
     * @param adaptive adapt the density of the rulings to the pixel grid: rulings that get too
     *   close fade out, and infinite boards switch to coarser levels. Off for vector output (PDF),
     *   which has no pixel grid.
     * @param density px per dp of the display the canvas is shown on (1 for off-screen bitmaps)
     * @param strength how much stronger than on a page the rulings are: in a small picture of one they would be too pale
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
        adaptive: Boolean = true,
        density: Float = 1f,
        strength: Float = 1f,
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
        val minor = faded(if (dark) 0x2EFFFFFF else 0x24000000, strength)
        val major = faded(if (dark) 0x4DFFFFFF else 0x3D000000, strength)
        val accent = faded(if (dark) 0x99E8857A.toInt() else 0x80D9483B.toInt(), strength)
        val hair = max(0.45f, 0.8f / scale)
        if (infinite) {
            drawBoard(canvas, template, spacing, l, t, r, b, scale, adaptive, max(1f, density), dark, minor, major)
            return
        }
        val fade = fadeFor(spacing, scale, adaptive)
        val visible = fade > 0f
        when (template) {
            PaperTemplate.BLANK -> Unit
            PaperTemplate.RULED, PaperTemplate.RULED_MARGIN -> {
                val top = PaperGeometry.ruledTop(spacing)
                if (visible) horizontals(canvas, top, spacing, l, r, max(t, top), min(b, pageH - spacing), faded(minor, fade), hair)
                if (template == PaperTemplate.RULED_MARGIN) {
                    vertical(canvas, PaperGeometry.marginX(template, pageW), t, b, accent, hair * 1.4f)
                }
            }
            PaperTemplate.GRID, PaperTemplate.GRID_MARGIN -> {
                val inset = if (template == PaperTemplate.GRID_MARGIN) PaperGeometry.GRID_INSET else 0f
                val gl = max(l, inset)
                val gt = max(t, inset)
                val gr = min(r, pageW - inset)
                val gb = min(b, pageH - inset)
                if (visible && gr > gl && gb > gt) {
                    val ox = inset + PaperGeometry.centredOrigin(pageW - 2 * inset, spacing)
                    val oy = inset + PaperGeometry.centredOrigin(pageH - 2 * inset, spacing)
                    grid(canvas, ox, oy, spacing, gl, gt, gr, gb, faded(minor, fade), hair)
                }
            }
            PaperTemplate.DOTTED -> if (visible) {
                val ox = PaperGeometry.centredOrigin(pageW, spacing)
                val oy = PaperGeometry.centredOrigin(pageH, spacing)
                dots(canvas, ox, oy, spacing, l, t, r, b, faded(dotColor(dark), fade * strength), dotSize(scale))
            }
            PaperTemplate.CORNELL -> {
                val header = PaperGeometry.cornellHeader(pageH, spacing)
                val summary = PaperGeometry.cornellSummaryTop(pageH)
                if (visible) horizontals(canvas, header + spacing, spacing, l, r, max(t, header + spacing), min(b, summary - spacing * 0.5f), faded(minor, fade), hair)
                horizontal(canvas, header, l, r, major, hair * 1.6f)
                horizontal(canvas, summary, l, r, major, hair * 1.6f)
                vertical(canvas, PaperGeometry.marginX(template, pageW), max(t, header), min(b, summary), major, hair * 1.6f)
            }
            PaperTemplate.GRAPH_MM -> {
                val ox = PaperGeometry.centredOrigin(pageW, spacing * 10f)
                val oy = PaperGeometry.centredOrigin(pageH, spacing * 10f)
                if (visible) grid(canvas, ox, oy, spacing, l, t, r, b, faded(mmColor(dark), fade * strength), hair * 0.8f)
                val fade5 = fadeFor(spacing * 5f, scale, adaptive)
                if (fade5 > 0f) grid(canvas, ox, oy, spacing * 5f, l, t, r, b, faded(minor, fade5), hair)
                val fade10 = fadeFor(spacing * 10f, scale, adaptive)
                if (fade10 > 0f) grid(canvas, ox, oy, spacing * 10f, l, t, r, b, faded(major, fade10), hair * 1.3f)
            }
            PaperTemplate.ISOMETRIC -> if (visible) isometric(canvas, spacing, l, t, r, b, faded(minor, fade), hair)
            PaperTemplate.MUSIC -> music(canvas, spacing, pageW, pageH, false, l, t, r, b, major, hair, 1f)
        }
    }

    /**
     * Rulings of an infinite board. They pass through the origin and continue in every direction.
     * With [adaptive] the step doubles whenever the rulings would get closer than
     * [PaperGeometry.lodSpacing]; two neighbouring levels are cross-faded (every line of the
     * coarser level is also a line of the finer one), so the board looks like the same paper at
     * any zoom instead of turning into a grey, flickering texture. Lines and dots keep a
     * display-relative minimum size for the same reason.
     */
    private fun drawBoard(
        canvas: Canvas, template: PaperTemplate, spacing: Float,
        l: Float, t: Float, r: Float, b: Float,
        scale: Float, adaptive: Boolean, density: Float, dark: Boolean, minor: Int, major: Int,
    ) {
        val limit = PaperGeometry.lodSpacing(density)
        val hair = max(0.45f, max(0.8f, 0.4f * density) / scale)
        val dot = max(DOT, max(1.6f, 0.9f * density) / scale)
        when (template) {
            PaperTemplate.BLANK -> Unit
            PaperTemplate.RULED, PaperTemplate.RULED_MARGIN, PaperTemplate.CORNELL ->
                levels(spacing, scale, limit, adaptive) { step, w -> horizontals(canvas, 0f, step, l, r, t, b, faded(minor, w), hair) }
            PaperTemplate.GRID, PaperTemplate.GRID_MARGIN ->
                levels(spacing, scale, limit, adaptive) { step, w -> grid(canvas, 0f, 0f, step, l, t, r, b, faded(minor, w), hair) }
            PaperTemplate.DOTTED ->
                levels(spacing, scale, limit, adaptive) { step, w -> dots(canvas, 0f, 0f, step, l, t, r, b, faded(dotColor(dark), w), dot) }
            PaperTemplate.GRAPH_MM -> {
                // millimetres and half centimetres fade out; the centimetre grid carries on in levels
                val fade1 = fadeFor(spacing, scale, adaptive)
                if (fade1 > 0f) grid(canvas, 0f, 0f, spacing, l, t, r, b, faded(mmColor(dark), fade1), hair * 0.8f)
                val fade5 = fadeFor(spacing * 5f, scale, adaptive)
                if (fade5 > 0f) grid(canvas, 0f, 0f, spacing * 5f, l, t, r, b, faded(minor, fade5), hair)
                levels(spacing * 10f, scale, limit, adaptive) { step, w -> grid(canvas, 0f, 0f, step, l, t, r, b, faded(major, w), hair * 1.3f) }
            }
            PaperTemplate.ISOMETRIC ->
                levels(spacing, scale, limit, adaptive) { step, w -> isometric(canvas, step, l, t, r, b, faded(minor, w), hair) }
            PaperTemplate.MUSIC -> {
                // staves cannot be thinned out: when their lines would merge, each staff becomes one quiet band
                music(canvas, spacing, 0f, 0f, true, l, t, r, b, major, hair, fadeFor(spacing, scale, adaptive))
            }
        }
    }

    /** Calls [draw] for the level(s) of detail to show at [scale], each with its opacity weight. */
    private inline fun levels(spacing: Float, scale: Float, limit: Float, adaptive: Boolean, draw: (step: Float, weight: Float) -> Unit) {
        if (!adaptive) {
            draw(spacing, 1f)
            return
        }
        val step = spacing * (1 shl PaperGeometry.lodLevel(spacing, scale, limit))
        val weight = PaperGeometry.lodWeight(step, scale, limit)
        if (weight > 0f) draw(step, weight)
        if (weight < 1f) draw(step * 2f, 1f - weight)
    }

    private fun fadeFor(step: Float, scale: Float, adaptive: Boolean): Float =
        if (adaptive) PaperGeometry.densityAlpha(step * scale) else 1f

    companion object {
        /** Strongest tone of a merged staff, relative to its lines (hairlines have a minimum width, a band must not add up to a bar). */
        private const val BAND_TONE = 0.3f

        /** Across, in pt. */
        internal const val DOT = 1.1f

        internal fun dotColor(dark: Boolean): Int = if (dark) 0x66FFFFFF else 0x5C000000
    }

    private fun mmColor(dark: Boolean): Int = if (dark) 0x1AFFFFFF else 0x14000000
    private fun dotSize(scale: Float): Float = max(DOT, 1.6f / scale)

    /** [color] with its alpha multiplied by [factor]. */
    private fun faded(color: Int, factor: Float): Int {
        if (factor == 1f) return color
        val a = ((color ushr 24) * factor + 0.5f).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (a shl 24)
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

    /** Horizontal lines `origin + k * step` with y in `[from, to]`. */
    private fun horizontals(canvas: Canvas, origin: Float, step: Float, l: Float, r: Float, from: Float, to: Float, color: Int, width: Float) {
        PaperGeometry.lineRange(origin, step, from, to, range)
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

    /**
     * Staves of five lines. [lines] (0..1) cross-fades from the individual lines (1) to one band
     * per staff of the same average tone (0), for scales at which the lines can no longer be told apart.
     */
    private fun music(canvas: Canvas, step: Float, pageW: Float, pageH: Float, infinite: Boolean, l: Float, t: Float, r: Float, b: Float, color: Int, width: Float, lines: Float) {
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
            if (lines > 0f) {
                for (i in 0 until 5) {
                    ensure(4)
                    val y = y0 + i * step
                    buf[n++] = left; buf[n++] = y; buf[n++] = right; buf[n++] = y
                }
            }
        }
        flushLines(canvas, faded(color, lines), width)
        if (lines >= 1f) return
        for (k in range[0]..range[1]) {
            ensure(4)
            val y = top + k * pitch + staffHeight / 2f
            buf[n++] = left; buf[n++] = y; buf[n++] = right; buf[n++] = y
        }
        val band = staffHeight + width
        flushLines(canvas, faded(color, (1f - lines) * min(BAND_TONE, 5f * width / band)), band)
    }
}
