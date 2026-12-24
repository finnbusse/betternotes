package de.finnbusse.betternotes.feature.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.ThumbnailStore
import de.finnbusse.betternotes.feature.editor.render.BoardFrame
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import kotlin.math.abs
import kotlin.math.ceil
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

/**
 * What a label covers at the foot of a page, [width] x [height] from where its lines begin. Only
 * paper is drawn there, or cut-off lines would look out all around the label. Beside it the
 * writing comes back over [fade].
 */
internal data class Covered(val width: Float, val height: Float, val fade: Float) {
    fun scaled(by: Float) = Covered(width * by, height * by, fade * by)
}

/**
 * The place of a page in a picture of [width] x [height]; all in the same unit.
 *
 * @param foot the height that is covered by a label at the bottom: a board stands above it
 * @param head how much lower a page begins: its paper goes on above it, so that no round corner
 *   cuts into its first line
 * @param spine the width of the spine beside the page
 * @param covered what a label covers of a page
 * @param mirrored whether the spine and the label are at the right
 */
internal data class PageArea(
    val width: Int,
    val height: Int,
    val foot: Int = 0,
    val head: Int = 0,
    val spine: Int = 0,
    val covered: Covered? = null,
    val mirrored: Boolean = false,
    val corners: Corners = Corners(),
    val edge: Edge? = null,
) {
    /** Rounded down, or a picture made smaller for the budget would be larger than that by a row. */
    fun scaled(by: Float): PageArea {
        fun of(length: Int) = (length * by).toInt()
        return copy(
            width = of(width).coerceAtLeast(1),
            height = of(height).coerceAtLeast(1),
            foot = of(foot),
            head = of(head),
            spine = of(spine),
            covered = covered?.scaled(by),
            corners = corners.scaled(by),
            edge = edge?.let { Edge(it.width * by, it.corners.scaled(by)) },
        )
    }
}

/** Pictures of pages, cut to the shape they have on the home screen and as large as they are shown there. */
internal class WidgetPictures(private val thumbnails: ThumbnailStore) {
    /**
     * [page] over the whole width of [area] (in px), from where one begins to read it. Where it ends
     * sooner its paper goes on. A board stands in it as a whole. Null when the page cannot be drawn.
     */
    suspend fun page(page: PageEntity, area: PageArea): Bitmap? {
        val height = area.height.toFloat()
        val board = BoardFrame(height / area.width, area.foot / height, area.head / height)
        val width = if (page.isInfinite) area.width else area.width - area.spine
        val picture = thumbnails.load(page, width.coerceIn(1, MAX_WIDTH), board) ?: return null
        return cut(area, page.paperColor) { canvas ->
            if (page.isInfinite) {
                canvas.drawBitmap(picture, null, RectF(0f, 0f, width.toFloat(), height), smooth)
            } else {
                if (!area.mirrored) canvas.translate(area.spine.toFloat(), 0f)
                Sheet(page, picture, canvas, width, area.height, area.head, area.mirrored).draw(area.covered)
            }
        }
    }

    /** The paper alone, for a page that cannot be drawn. */
    fun paper(color: Int, area: PageArea): Bitmap = cut(area, color) {}

    /** Draws the [picture] of [page] on a [canvas] of [width] x [height] px, [head] px below its upper edge. */
    private inner class Sheet(
        private val page: PageEntity,
        private val picture: Bitmap,
        private val canvas: Canvas,
        private val width: Int,
        private val height: Int,
        private val head: Int,
        private val mirrored: Boolean,
    ) {
        private val scale = width / page.width

        /** Where the page ends: the last row of its picture may be only half a row of the page. */
        private val end = head + (picture.height - 1) * width / picture.width.toFloat()

        /** After how many pt the pattern repeats; 0 for paper that has none, or a beginning and an end. */
        private val period = if (page.pdfAsset != null) 0f else when (page.template) {
            PaperTemplate.GRID, PaperTemplate.DOTTED, PaperTemplate.ISOMETRIC, PaperTemplate.RULED, PaperTemplate.RULED_MARGIN -> page.spacing
            PaperTemplate.GRAPH_MM -> page.spacing * 10f
            else -> 0f
        }
        private val ruled = page.template == PaperTemplate.RULED || page.template == PaperTemplate.RULED_MARGIN

        fun draw(covered: Covered?) {
            // Drawn in its size it stays as sharp as it is.
            canvas.drawBitmap(picture, null, RectF(0f, head.toFloat(), width.toFloat(), head + picture.height * width / picture.width.toFloat()), smooth)
            if (head > 0) above()
            if (end < height) below()
            if (covered != null) under(covered)
        }

        /** The uppermost row of a page goes on above it just as well where that is a margin or a print. */
        private fun above() {
            if (period <= 0f || ruled) {
                canvas.drawBitmap(picture, Rect(0, 0, picture.width, 1), RectF(0f, 0f, width.toFloat(), head.toFloat()), null)
                return
            }
            // The page has the same pattern a whole number of periods further down.
            val strip = head / scale
            val further = ceil(strip / period) * period
            canvas.withSave {
                scale(scale, scale)
                translate(0f, strip - further)
                paper(this, further - strip, further)
            }
        }

        private fun below() {
            if (page.pdfAsset != null) {
                canvas.drawRect(0f, end, width.toFloat(), height.toFloat(), Paint().apply { color = lastColor() })
                return
            }
            canvas.withSave {
                translate(0f, head.toFloat())
                scale(scale, scale)
                val from = (end - head) / scale
                paper(this, from, (height - head) / scale)
                // The last line of a page stands one line above its end.
                if (ruled) paper(this, page.height - page.spacing + 1f, from, onlyLines = true)
            }
        }

        private fun under(covered: Covered) {
            val from = height - covered.height
            val to = if (page.pdfAsset != null) minOf(height.toFloat(), end) else height.toFloat()
            val across = minOf(covered.width + covered.fade, width.toFloat())
            val area = if (mirrored) RectF(width - across, from, width.toFloat(), to) else RectF(0f, from, across, to)
            if (area.isEmpty || (page.pdfAsset != null && !isBare(area))) return
            canvas.withClip(area) {
                val whole = across >= width
                if (!whole) saveLayer(area, null)
                withSave {
                    translate(0f, head.toFloat())
                    scale(scale, scale)
                    paper(this, (from - head) / scale, (to - head) / scale)
                }
                if (!whole) {
                    val clear = if (mirrored) area.left else area.right
                    val full = if (mirrored) clear + covered.fade else clear - covered.fade
                    drawRect(
                        area,
                        Paint().apply {
                            shader = LinearGradient(full, 0f, clear, 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                        },
                    )
                    restore()
                }
            }
        }

        /** The paper with its pattern from [top] to [bottom] pt, as if the page had no end if the pattern has none. */
        private fun paper(canvas: Canvas, top: Float, bottom: Float, onlyLines: Boolean = false) {
            val long = if (period > 0f) page.height + ceil((bottom + 2 * period - page.height).coerceAtLeast(0f) / period) * period else page.height
            if (!onlyLines) canvas.drawRect(0f, top, page.width, bottom, Paint().apply { color = page.paperColor })
            canvas.withClip(0f, top, page.width, bottom) {
                PaperPainter().draw(this, if (onlyLines) PaperTemplate.RULED else page.template, page.spacing, page.paperColor, page.width, long, 0f, top, page.width, bottom, scale, drawPaper = false)
            }
        }

        /** The colour a print ends with, if its last whole row has only one: a dark slide goes on dark. */
        private fun lastColor(): Int {
            val row = IntArray(picture.width).also { picture.getPixels(it, 0, picture.width, 0, (picture.height - 2).coerceAtLeast(0), picture.width, 1) }
            val color = row[row.size / 2]
            return if (row.count { it.isLike(color) } >= row.size * 0.95f) color else page.paperColor
        }

        /** Whether a print has little more than paper in [area]. */
        private fun isBare(area: RectF): Boolean {
            val by = width / picture.width.toFloat()
            var bare = 0
            for (i in 0 until SAMPLES) for (j in 0 until SAMPLES) {
                val x = (area.left + area.width() * (i + 0.5f) / SAMPLES) / by
                val y = (area.top + area.height() * (j + 0.5f) / SAMPLES - head) / by
                if (picture.getPixel(x.toInt().coerceIn(0, picture.width - 1), y.toInt().coerceIn(0, picture.height - 1)).isLike(page.paperColor)) bare++
            }
            return bare >= SAMPLES * SAMPLES * 0.7f
        }
    }

    /** What [draw] puts on [paper], cut to the shape of [place]. */
    private fun cut(place: PageArea, paper: Int, draw: (Canvas) -> Unit): Bitmap {
        val (width, height) = place
        val corners = place.corners
        val sheet = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        sheet.eraseColor(paper)
        draw(Canvas(sheet))
        val area = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val out = if (corners.none) sheet else Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            val round = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(sheet, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            Canvas(it).drawPath(corners.path(area), round)
        }
        place.edge?.let { edge ->
            val line = Paint(Paint.ANTI_ALIAS_FLAG)
            line.style = Paint.Style.STROKE
            line.strokeWidth = edge.width
            line.color = if (PaperColors.isDark(paper)) 0x33FFFFFF else 0x1F1C1B19
            area.inset(edge.width / 2, edge.width / 2)
            Canvas(out).drawPath(edge.corners.path(area, edge.width / 2), line)
        }
        if (corners.none) out.setHasAlpha(false)
        return out
    }

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)

    companion object {
        private const val MAX_WIDTH = 2400
        private const val SAMPLES = 24

        private fun Int.isLike(other: Int): Boolean =
            abs(Color.red(this) - Color.red(other)) <= 20 && abs(Color.green(this) - Color.green(other)) <= 20 && abs(Color.blue(this) - Color.blue(other)) <= 20

        /** Bytes the pictures of one update may have: half of what the system allows (one and a half screens). */
        fun budget(screenWidth: Int, screenHeight: Int): Long = 3L * screenWidth * screenHeight

        /** By how much pictures with [pixels] in total have to be made smaller to stay within [budget] bytes. */
        fun scaleFor(pixels: Long, budget: Long): Float = if (pixels * 4 <= budget) 1f else sqrt(budget / (pixels * 4f))
    }
}
