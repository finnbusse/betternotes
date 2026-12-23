package de.finnbusse.betternotes.feature.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.ui.ThumbnailStore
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

/** Pictures of pages, cut to the shape they have on the home screen and as large as they are shown there. */
internal class WidgetPictures(private val thumbnails: ThumbnailStore) {
    /**
     * [page] filling [width] x [height] px from where one begins to read it; a board from its
     * middle. Null when the page cannot be drawn.
     *
     * @param foot the height in px that is covered by a label at the bottom: a board stands above it
     * @param edge a hairline around it in px, so that white paper is seen on a white surface; 0 for none
     */
    suspend fun page(page: PageEntity, width: Int, height: Int, foot: Int = 0, corners: Corners = Corners(), edge: Float = 0f): Bitmap? {
        val aspect = if (page.isInfinite || page.width <= 0f) 0f else page.height / page.width
        // A page wider than the space it fills is drawn wide enough to reach its foot.
        val wide = if (aspect > 0f && width * aspect < height) (height / aspect).roundToInt() else width
        var picture = thumbnails.load(page, wide.coerceAtMost(MAX_WIDTH)) ?: return null
        // How wide a board is drawn is only known now.
        val seen = height - foot
        if (page.isInfinite && picture.height < seen) {
            val needed = (width * seen / picture.height.toFloat()).roundToInt().coerceAtMost(minOf(2 * width, MAX_WIDTH))
            if (needed > width) picture = thumbnails.load(page, needed) ?: picture
        }
        return cut(picture, page.paperColor, width, height, if (page.isInfinite) seen else null, corners, edge)
    }

    /** The paper alone, for a page that cannot be drawn. */
    fun paper(color: Int, width: Int, height: Int, corners: Corners = Corners(), edge: Float = 0f): Bitmap = cut(null, color, width, height, null, corners, edge)

    /** @param middleOf the height in whose middle the picture stands; null: it starts at the top left */
    private fun cut(picture: Bitmap?, paper: Int, width: Int, height: Int, middleOf: Int?, corners: Corners, edge: Float): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val area = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.color = paper
        val shape = corners.path(area)
        canvas.drawPath(shape, paint)
        if (picture != null) {
            val scale = max(width / picture.width.toFloat(), (middleOf ?: height) / picture.height.toFloat())
            // Whole pixels: a page drawn in its size stays as sharp as it is.
            val left = if (middleOf == null) 0f else ((width - picture.width * scale) / 2f).roundToInt().toFloat()
            val top = if (middleOf == null) 0f else ((middleOf - picture.height * scale) / 2f).roundToInt().toFloat()
            paint.shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(
                    Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(left, top)
                    },
                )
            }
            canvas.save()
            canvas.clipRect(0f, 0f, width.toFloat(), top + picture.height * scale)
            canvas.drawPath(shape, paint)
            canvas.restore()
            paint.shader = null
        }
        if (edge > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = edge
            paint.color = if (PaperColors.isDark(paper)) 0x33FFFFFF else 0x1F1C1B19
            area.inset(edge / 2, edge / 2)
            canvas.drawPath(corners.path(area, edge / 2), paint)
        }
        if (corners.none) out.setHasAlpha(false)
        return out
    }

    companion object {
        private const val MAX_WIDTH = 2400

        /** Bytes the pictures of one update may have: half of what the system allows (one and a half screens). */
        fun budget(screenWidth: Int, screenHeight: Int): Long = 3L * screenWidth * screenHeight

        /** By how much pictures with [pixels] in total have to be made smaller to stay within [budget] bytes. */
        fun scaleFor(pixels: Long, budget: Long): Float = if (pixels * 4 <= budget) 1f else sqrt(budget / (pixels * 4f))
    }
}
