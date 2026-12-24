package de.finnbusse.betternotes.feature.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.withClip
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.ThumbnailStore
import de.finnbusse.betternotes.feature.editor.render.BoardFrame
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The round corners of a picture in px, for what no launcher cuts to shape. */
internal data class Corners(val topLeft: Float = 0f, val topRight: Float = 0f, val bottomRight: Float = 0f, val bottomLeft: Float = 0f) {
    constructor(all: Float) : this(all, all, all, all)

    fun scaled(by: Float) = Corners(topLeft * by, topRight * by, bottomRight * by, bottomLeft * by)

    val none: Boolean get() = topLeft == 0f && topRight == 0f && bottomRight == 0f && bottomLeft == 0f

    fun path(area: RectF, inset: Float = 0f): Path = Path().apply {
        val radii = floatArrayOf(topLeft, topLeft, topRight, topRight, bottomRight, bottomRight, bottomLeft, bottomLeft)
        addRoundRect(area, FloatArray(8) { (radii[it] - inset).coerceAtLeast(0f) }, Path.Direction.CW)
    }
}

/** A hairline around a picture, so that white paper is seen on a white surface: its [width] in px along [corners]. */
internal data class Edge(val width: Float, val corners: Corners)

/** Pictures of pages, cut to the shape they have on the home screen and as large as they are shown there. */
internal class WidgetPictures(private val thumbnails: ThumbnailStore) {
    /**
     * [page] filling [width] x [height] px from where one begins to read it; a board stands in it
     * as a whole. Null when the page cannot be drawn.
     *
     * @param foot the height in px that is covered by a label at the bottom: a board stands above it
     * @param head how much lower a page begins, in px: its paper goes on above it, so that no round
     *   corner cuts into its first line
     */
    suspend fun page(page: PageEntity, width: Int, height: Int, foot: Int = 0, head: Int = 0, corners: Corners = Corners(), edge: Edge? = null): Bitmap? {
        val ratio = height / width.toFloat()
        val top = if (page.isInfinite) 0 else head
        // A page wider than the space it fills is drawn wide enough to reach its foot.
        val needed = if (page.isInfinite || page.height <= 0f) 1f else ((height - top) / width.toFloat() * page.width / page.height).coerceAtLeast(1f)
        val picture = thumbnails.load(page, (width * needed).roundToInt().coerceAtMost(MAX_WIDTH), BoardFrame(ratio, foot / height.toFloat())) ?: return null
        return cut(picture, page.paperColor, width, height, corners, edge, top, above(page, width, top, max(width / page.width, (height - top) / page.height)))
    }

    /**
     * The [height] px of paper above [page] shown with [scale] px per pt, if it has a pattern that goes
     * on there. Null where the uppermost row of the page goes on just as well: margins, a PDF page.
     */
    private fun above(page: PageEntity, width: Int, height: Int, scale: Float): Bitmap? {
        if (height <= 0 || page.pdfAsset != null) return null
        val period = when (page.template) {
            PaperTemplate.GRID, PaperTemplate.DOTTED, PaperTemplate.ISOMETRIC -> page.spacing
            PaperTemplate.GRAPH_MM -> page.spacing * 10f
            else -> 0f
        }
        if (period <= 0f) return null
        // The page has the same pattern a whole number of periods further down.
        val strip = height / scale
        val top = ceil(strip / period) * period - strip
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.scale(scale, scale)
        canvas.translate(0f, -top)
        PaperPainter().draw(canvas, page.template, page.spacing, page.paperColor, page.width, page.height, 0f, top, page.width, top + strip, scale)
        return out
    }

    /** The paper alone, for a page that cannot be drawn. */
    fun paper(color: Int, width: Int, height: Int, corners: Corners = Corners(), edge: Edge? = null): Bitmap = cut(null, color, width, height, corners, edge)

    private fun cut(picture: Bitmap?, paper: Int, width: Int, height: Int, corners: Corners, edge: Edge?, top: Int = 0, above: Bitmap? = null): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val area = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.color = paper
        val shape = corners.path(area)
        canvas.drawPath(shape, paint)
        if (picture != null) {
            // Drawn in its size it stays as sharp as it is.
            val scale = max(width / picture.width.toFloat(), (height - top) / picture.height.toFloat())
            paint.shader = shader(picture, Matrix().apply { setScale(scale, scale); postTranslate(0f, top.toFloat()) })
            canvas.drawPath(shape, paint)
            if (above != null) {
                paint.shader = shader(above, null)
                canvas.withClip(0, 0, width, top) { drawPath(shape, paint) }
            }
            paint.shader = null
        }
        if (edge != null) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = edge.width
            paint.color = if (PaperColors.isDark(paper)) 0x33FFFFFF else 0x1F1C1B19
            area.inset(edge.width / 2, edge.width / 2)
            canvas.drawPath(edge.corners.path(area, edge.width / 2), paint)
        }
        if (corners.none) out.setHasAlpha(false)
        return out
    }

    private fun shader(picture: Bitmap, matrix: Matrix?) = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }

    companion object {
        private const val MAX_WIDTH = 2400

        /** Bytes the pictures of one update may have: half of what the system allows (one and a half screens). */
        fun budget(screenWidth: Int, screenHeight: Int): Long = 3L * screenWidth * screenHeight

        /** By how much pictures with [pixels] in total have to be made smaller to stay within [budget] bytes. */
        fun scaleFor(pixels: Long, budget: Long): Float = if (pixels * 4 <= budget) 1f else sqrt(budget / (pixels * 4f))
    }
}
