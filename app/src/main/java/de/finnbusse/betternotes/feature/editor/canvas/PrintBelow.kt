package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.BoxPainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What is printed under the ink of a page, on its PDF or on images, for whoever has to tell a field that is
 * shaded from a word that is scribbled out (`NativeEngine.scratchPlan`): the engine sees only ink.
 *
 * Lines are all that is looked for, so the pictures are small. For most pages the one that is shown until
 * the sharp tiles come will do, and nothing has to be drawn.
 */
internal class PrintBelow(private val c: CanvasEditorController) {
    /** [pixels] in rows of [width], `0xAARRGGBB`, with the top left corner at ([left], [top]) pt of the page. */
    class Picture(val pixels: IntArray, val width: Int, val left: Float, val top: Float, val pxPerPt: Float) {
        val height: Int get() = pixels.size / width
    }

    /** Whether anything may be printed on the part [area] (pt) of [ps]. */
    fun isOn(ps: PageSlot, area: RectF): Boolean = hasPdf(ps) || images(ps, area).isNotEmpty()

    /** What is printed there, when a picture of it is at hand that shows its lines; null when it has to be [draw]n. */
    fun atHand(ps: PageSlot, area: RectF, glassMmPerPt: Float): Picture? {
        val page = ps.pdfPreview?.takeIf { hasPdf(ps) && images(ps, area).isEmpty() } ?: return null
        val scale = page.width / ps.entity.width
        if (scale < ENOUGH * glassMmPerPt) return null
        val l = (area.left * scale).toInt().coerceIn(0, page.width)
        val t = (area.top * scale).toInt().coerceIn(0, page.height)
        val w = ceil(area.right * scale).toInt().coerceIn(l, page.width) - l
        val h = ceil(area.bottom * scale).toInt().coerceIn(t, page.height) - t
        if (w == 0 || h == 0 || w * h > AT_ONCE) return null
        val pixels = IntArray(w * h)
        page.getPixels(pixels, 0, w, l, t, w, h)
        return Picture(pixels, w, l / scale, t / scale, scale)
    }

    /** Draws what is printed there, beside the main thread; null when it cannot be read. */
    suspend fun draw(ps: PageSlot, area: RectF, glassMmPerPt: Float): Picture? {
        val scale = min(SHARP * glassMmPerPt, sqrt(MOST / (area.width() * area.height())))
        val w = ceil(area.width() * scale).toInt()
        val h = ceil(area.height() * scale).toInt()
        if (w <= 0 || h <= 0) return null
        val page = ps.entity
        val pdf = page.pdfAsset.takeIf { hasPdf(ps) }
        val images = images(ps, area)
        val shown = c.viewport.scale
        return withContext(Dispatchers.Default) {
            val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val seen = RectF(area.left, area.top, area.left + w / scale, area.top + h / scale)
            picture.eraseColor(if (pdf == null) page.paperColor else PaperColors.WHITE)
            if (pdf != null && !c.app.pdfSource.render(c.docId, pdf, page.pdfPageIndex, seen, picture)) return@withContext null
            val canvas = Canvas(picture)
            canvas.scale(scale, scale)
            canvas.translate(-seen.left, -seen.top)
            // as large as on the screen: that one is in memory
            val painter = BoxPainter(c.images)
            for (image in images) painter.draw(canvas, c.docId, image, shown, 1f, blocking = true)
            val pixels = IntArray(w * h)
            picture.getPixels(pixels, 0, w, 0, 0, w, h)
            picture.recycle()
            Picture(pixels, w, seen.left, seen.top, scale)
        }
    }

    private fun hasPdf(ps: PageSlot) = ps.entity.pdfAsset != null && !ps.infinite

    /** Images from files; a sticker of the app has no fields. */
    private fun images(ps: PageSlot, area: RectF): List<BoxItem> = ps.boxes.filter {
        val b = it.bounds
        it.image?.isBuiltInSticker == false && area.intersects(b[0], b[1], b[2], b[3])
    }

    private companion object {
        /** Pixels for a millimetre on the glass with which the engine finds printed lines, and with which it finds the finest. */
        const val ENOUGH = 1.8f
        const val SHARP = 4f

        /** So many pixels are looked through between two frames, and so many at most. */
        const val AT_ONCE = 60_000
        const val MOST = 1_000_000f
    }
}
