package de.finnbusse.betternotes.feature.welcome.setup

import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.graphics.ColorUtils
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** What is printed on a page: the pattern, its distance (pt) and the colour of the paper. */
internal data class BookPaper(val template: PaperTemplate, val spacing: Float, val color: Int) {
    val isDark: Boolean get() = PaperColors.isDark(color)
}

/**
 * The ruling of an A4 page, exactly where the app has it, and drawn anew when it changes: first the old one vanishes, then the lines
 * run across the page as along a ruler, one after the other, or the dots come in a wave.
 */
internal class BookRuling {
    private class Print(val paper: BookPaper) {
        val down = lines(paper, isDown = true)
        val across = lines(paper, isDown = false)

        /** s since the first line began, and what is left of it when it goes. */
        var time = 0f
        var strength = 1f
        val isDone: Boolean get() = time >= WHOLE
    }

    private var now: Print? = null
    private var before: Print? = null
    private val painter = PaperPainter()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val points = FloatArray(2 * MOST_POINTS)
    private var n = 0

    fun show(paper: BookPaper, atOnce: Boolean) {
        val old = now
        if (old?.paper == paper) {
            if (atOnce) settle()
            return
        }
        if (old != null) before = old
        now = Print(paper)
        if (atOnce || old == null) settle()
    }

    fun settle() {
        before = null
        now?.time = WHOLE
    }

    /** [isSeen]: nobody draws lines on a page that is not to be seen. */
    fun advance(dt: Float, isSeen: Boolean): Boolean {
        if (!isSeen) settle()
        before?.let {
            it.strength -= dt / GOES
            if (it.strength <= 0f) before = null
            return true
        }
        val print = now ?: return false
        if (print.isDone) return false
        print.time += dt
        return true
    }

    /** The colour of the paper, on its way to the new one. */
    val color: Int
        get() {
            val to = now?.paper?.color ?: return PaperColors.WHITE
            val from = before ?: return to
            return ColorUtils.blendARGB(from.paper.color, to, 1f - from.strength.coerceIn(0f, 1f))
        }

    /** [scale] px per pt, for lines that are never thinner than the screen can show. */
    fun draw(canvas: Canvas, scale: Float) {
        val old = before
        if (old != null) draw(canvas, old, scale) else now?.let { draw(canvas, it, scale) }
    }

    private fun draw(canvas: Canvas, print: Print, scale: Float) {
        val paper = print.paper
        val dark = paper.isDark
        val hair = max(.45f, .8f / scale)
        when (paper.template) {
            PaperTemplate.BLANK -> return
            PaperTemplate.RULED, PaperTemplate.RULED_MARGIN, PaperTemplate.GRID, PaperTemplate.GRID_MARGIN -> {
                val inset = if (paper.template == PaperTemplate.GRID_MARGIN) PaperGeometry.GRID_INSET else 0f
                line.color = faded(if (dark) 0x2EFFFFFF else 0x24000000, STRENGTH * print.strength)
                line.strokeWidth = hair
                n = 0
                val wide = BookSize.PAGE_WIDTH - 2 * inset
                val high = BookSize.PAGE_HEIGHT - 2 * inset
                val upright = if (print.across.isEmpty()) 0f else UPRIGHT
                print.down.forEachIndexed { i, y ->
                    val u = run(print.time - (LINES - upright) * i / print.down.size)
                    if (u > 0f) add(inset, y, inset + wide * u, y)
                }
                print.across.forEachIndexed { i, x ->
                    val u = run(print.time - (LINES - upright) - upright * i / print.across.size)
                    if (u > 0f) add(x, inset, x, inset + high * u)
                }
                canvas.drawLines(points, 0, n, line)
                if (paper.template == PaperTemplate.RULED_MARGIN) {
                    val u = run(print.time - LINES)
                    line.color = faded(if (dark) 0x99E8857A.toInt() else 0x80D9483B.toInt(), print.strength)
                    line.strokeWidth = hair * 1.4f
                    val x = PaperGeometry.marginX(paper.template, BookSize.PAGE_WIDTH)
                    if (u > 0f) canvas.drawLine(x, 0f, x, BookSize.PAGE_HEIGHT * u, line)
                }
            }
            PaperTemplate.DOTTED -> dots(canvas, print, max(PaperPainter.DOT, 1.6f / scale))
            else -> {
                // What nobody chooses here comes from the left edge on.
                val u = run((print.time - .1f) * .6f)
                canvas.save()
                canvas.clipRect(0f, 0f, BookSize.PAGE_WIDTH * u, BookSize.PAGE_HEIGHT)
                if (u > 0f) painter.draw(
                    canvas, paper.template, paper.spacing, paper.color, BookSize.PAGE_WIDTH, BookSize.PAGE_HEIGHT,
                    0f, 0f, BookSize.PAGE_WIDTH, BookSize.PAGE_HEIGHT, scale, drawPaper = false, strength = STRENGTH * print.strength,
                )
                canvas.restore()
            }
        }
    }

    /** They grow where the wave is, a little larger than they stay. Dots of one size are drawn together. */
    private fun dots(canvas: Canvas, print: Print, size: Float) {
        dot.color = faded(PaperPainter.dotColor(print.paper.isDark), STRENGTH * print.strength)
        val long = hypot(BookSize.PAGE_WIDTH, BookSize.PAGE_HEIGHT)
        for (step in 1..SIZES) {
            n = 0
            for (y in print.down) for (x in print.across) {
                val u = if (print.isDone) 1f else (print.time - LINES * hypot(x, y) / long) / GROWS
                if (stepOf(u) != step || n + 2 > points.size) continue
                points[n++] = x
                points[n++] = y
            }
            if (n == 0) continue
            dot.strokeWidth = size * SIZE_OF[step]
            canvas.drawPoints(points, 0, n, dot)
        }
    }

    private fun stepOf(u: Float): Int = if (u <= 0f) 0 else if (u >= 1f) SIZES else 1 + (u * (SIZES - 1)).toInt()

    /** How far a line is that began [time] s ago: fast at first, and it comes to rest at the edge. */
    private fun run(time: Float): Float {
        val u = 1f - (time / RUNS).coerceIn(0f, 1f)
        return 1f - u * u * u
    }

    private fun add(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (n + 4 > points.size) return
        points[n++] = x0
        points[n++] = y0
        points[n++] = x1
        points[n++] = y1
    }

    private companion object {
        /** s: the old ruling goes; the lines begin after each other; one runs across; a dot grows. */
        const val GOES = .18f
        const val LINES = .55f
        const val UPRIGHT = .25f
        const val RUNS = .5f
        const val GROWS = .3f
        const val WHOLE = LINES + RUNS + .1f

        /** The page is looked at from a little farther away than when one writes on it. */
        const val STRENGTH = 1.3f

        const val SIZES = 6
        val SIZE_OF = floatArrayOf(0f, .5f, 1.1f, 1.7f, 1.8f, 1.35f, 1f)
        const val MOST_POINTS = 4000

        fun faded(color: Int, factor: Float): Int = ColorUtils.setAlphaComponent(color, min(255, ((color ushr 24) * max(factor, 0f) + .5f).toInt()))

        /** The places of the lines, from the painter of the pages: y of those that lie across, or x of the upright ones. */
        fun lines(paper: BookPaper, isDown: Boolean): FloatArray {
            val long = if (isDown) BookSize.PAGE_HEIGHT else BookSize.PAGE_WIDTH
            val step = paper.spacing
            val from: Float
            val to: Float
            when (paper.template) {
                PaperTemplate.RULED, PaperTemplate.RULED_MARGIN -> {
                    if (!isDown) return FloatArray(0)
                    from = PaperGeometry.ruledTop(step)
                    to = long - step
                }
                PaperTemplate.GRID, PaperTemplate.DOTTED -> {
                    from = PaperGeometry.centredOrigin(long, step)
                    to = long
                }
                PaperTemplate.GRID_MARGIN -> {
                    from = PaperGeometry.GRID_INSET + PaperGeometry.centredOrigin(long - 2 * PaperGeometry.GRID_INSET, step)
                    to = long - PaperGeometry.GRID_INSET
                }
                else -> return FloatArray(0)
            }
            if (step <= 0f) return FloatArray(0)
            val range = IntArray(2)
            PaperGeometry.lineRange(from, step, from, to, range)
            return FloatArray(max(0, range[1] - range[0] + 1)) { from + (range[0] + it) * step }
        }
    }
}
