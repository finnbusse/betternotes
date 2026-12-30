package de.finnbusse.betternotes.feature.news.stage

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry

/**
 * The lines of a [Sheet] where the app has them, but as they look by lamplight and from near: printed, so they grow with the page.
 * Each kind of paper is laid out once.
 */
internal class Rulings {
    private val points = arrayOfNulls<FloatArray>(PaperTemplate.entries.size)
    private val spacings = FloatArray(PaperTemplate.entries.size)
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    /** Draws them in [color], or as [light] falls on them, or says that this [paper] is one the painter of the app draws better. */
    fun draw(canvas: Canvas, paper: PaperTemplate, spacing: Float, color: Int, light: Shader? = null, alpha: Float = 1f): Boolean {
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
            canvas.drawPoints(points[i]!!, brush)
        } else {
            brush.strokeWidth = .9f
            brush.alpha = (108 * alpha).toInt()
            canvas.drawLines(points[i]!!, brush)
        }
        return true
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
