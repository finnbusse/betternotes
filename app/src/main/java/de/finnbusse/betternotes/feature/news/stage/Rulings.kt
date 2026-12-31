package de.finnbusse.betternotes.feature.news.stage

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import kotlin.math.max
import kotlin.math.min

/**
 * The lines of a [Sheet] where the app has them, but as they look by lamplight and from near: printed, so they grow with the page.
 * Each kind of paper is laid out once.
 */
internal class Rulings {
    private val points = arrayOfNulls<FloatArray>(PaperTemplate.entries.size)
    private val spacings = FloatArray(PaperTemplate.entries.size)
    private var cut = FloatArray(0)
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    /**
     * Draws those in [part] of the sheet, counted from its middle, in [color] or as [light] falls on them. Says no when this [paper] is
     * one the painter of the app draws better.
     */
    fun draw(canvas: Canvas, paper: PaperTemplate, spacing: Float, part: RectF, color: Int, light: Shader? = null, alpha: Float = 1f): Boolean {
        val i = paper.ordinal
        if (points[i] == null || spacings[i] != spacing) {
            points[i] = layOut(paper, spacing) ?: return false
            spacings[i] = spacing
        }
        brush.color = color
        brush.shader = light
        if (paper == PaperTemplate.DOTTED) {
            brush.strokeWidth = 2.2f
            brush.alpha = (120 * alpha).toInt()
            val n = dotsIn(points[i]!!, part)
            canvas.drawPoints(cut, 0, n, brush)
        } else {
            brush.strokeWidth = .9f
            brush.alpha = (108 * alpha).toInt()
            val n = linesIn(points[i]!!, part)
            canvas.drawLines(cut, 0, n, brush)
        }
        return true
    }

    private fun dotsIn(all: FloatArray, part: RectF): Int {
        if (cut.size < all.size) cut = FloatArray(all.size)
        var n = 0
        for (i in all.indices step 2) if (part.contains(all[i] - Sheet.WIDTH / 2f, all[i + 1] - Sheet.HEIGHT / 2f)) {
            cut[n++] = all[i]
            cut[n++] = all[i + 1]
        }
        return n
    }

    /** All of them lie across or upright. */
    private fun linesIn(all: FloatArray, part: RectF): Int {
        if (cut.size < all.size) cut = FloatArray(all.size)
        val left = part.left + Sheet.WIDTH / 2f
        val right = part.right + Sheet.WIDTH / 2f
        val top = part.top + Sheet.HEIGHT / 2f
        val bottom = part.bottom + Sheet.HEIGHT / 2f
        var n = 0
        for (i in all.indices step 4) {
            if (all[i] > right || all[i + 2] < left || all[i + 1] > bottom || all[i + 3] < top) continue
            cut[n++] = max(all[i], left)
            cut[n++] = max(all[i + 1], top)
            cut[n++] = min(all[i + 2], right)
            cut[n++] = min(all[i + 3], bottom)
        }
        return n
    }

    private fun layOut(paper: PaperTemplate, spacing: Float): FloatArray? {
        val w = Sheet.WIDTH
        val h = Sheet.HEIGHT
        fun places(from: Float, to: Float) = generateSequence(from) { it + spacing }.takeWhile { it < to }
        val across = places(PaperGeometry.centredOrigin(w, spacing), w)
        val down = places(PaperGeometry.centredOrigin(h, spacing), h)
        return when (paper) {
            PaperTemplate.RULED -> places(PaperGeometry.ruledTop(spacing), h - spacing).flatMap { sequenceOf(0f, it, w, it) }
            PaperTemplate.GRID -> across.flatMap { sequenceOf(it, 0f, it, h) } + down.flatMap { sequenceOf(0f, it, w, it) }
            PaperTemplate.DOTTED -> across.flatMap { x -> down.flatMap { sequenceOf(x, it) } }
            else -> return null
        }.toList().toFloatArray()
    }
}
