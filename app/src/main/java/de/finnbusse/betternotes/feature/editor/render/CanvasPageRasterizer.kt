package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Whole-page rendering for thumbnails and export, built from the same painters as the
 * interactive canvas ([PaperPainter], [BoxPainter], engine tiles or vector outlines).
 * Works without any View; all work happens on background dispatchers.
 */
class CanvasPageRasterizer(private val app: AppContainer) : PageRasterizer {
    override val look: String get() = if (app.settings.settings.value.adaptInk) LOOK else LOOK + "x"

    private val images by lazy { ImageCache(app.context, app.files, 24 * 1024 * 1024) }

    init {
        TextFonts.install(app.context)
    }

    override suspend fun render(page: PageEntity, widthPx: Int, options: RenderOptions): Bitmap = withContext(Dispatchers.Default) {
        // Thumbnails show a page that cannot be read as its paper, like the editor does.
        app.pageStore.withPage(page.docId, page.id, allowReadOnly = options.allowReadOnly) { ep ->
            withContext(Dispatchers.Default) { bitmapOf(page, ep, widthPx, options) }
        }
    }

    override suspend fun renderFile(page: PageEntity, content: List<File>, widthPx: Int): Bitmap = withContext(Dispatchers.IO) {
        // A copy: the engine puts a page file in order when it opens it, and its files may be moved meanwhile.
        val copy = File.createTempFile("look-", ".bnp", app.context.cacheDir)
        copy.delete()
        try {
            content.firstOrNull { NativeEngine.pageFileCheck(it.path, true) == NativeEngine.FILE_VALID }?.copyTo(copy)
            val handle = NativeEngine.pageOpen(copy.path)
            try {
                withContext(Dispatchers.Default) { bitmapOf(page, EnginePage(handle, page.docId, page.id), widthPx, RenderOptions()) }
            } finally {
                NativeEngine.pageClose(handle)
            }
        } finally {
            copy.delete()
        }
    }

    private suspend fun bitmapOf(page: PageEntity, ep: EnginePage, widthPx: Int, options: RenderOptions): Bitmap {
        val area = pageArea(page, ep, options.board)
        val w = max(1f, area.width())
        val scale = max(1, widthPx) / w
        val heightPx = ceil(area.height() * scale).toInt().coerceIn(1, 16384)
        val bitmap = Bitmap.createBitmap(max(1, widthPx), heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (options.backgroundColor != 0) canvas.drawColor(options.backgroundColor)
        canvas.scale(scale, scale)
        canvas.translate(-area.left, -area.top)
        drawContent(canvas, page, ep, options, area, scale, rasterInk = true, bitmapCanvas = true)
        return bitmap
    }

    override suspend fun draw(canvas: Canvas, page: PageEntity, options: RenderOptions) {
        app.pageStore.withPage(page.docId, page.id) { ep ->
            withContext(Dispatchers.Default) {
                val area = pageArea(page, ep, options.board)
                if (options.backgroundColor != 0) {
                    val bg = Paint().apply { color = options.backgroundColor }
                    canvas.drawRect(area, bg)
                }
                drawContent(canvas, page, ep, options, area, EXPORT_SCALE, rasterInk = !options.vectorInk, bitmapCanvas = false)
            }
        }
    }

    /** Page rect (finite) or content bounds plus margin (infinite), extended to [frame]. */
    private fun pageArea(page: PageEntity, ep: EnginePage, frame: BoardFrame?): RectF {
        if (!page.isInfinite) return RectF(0f, 0f, page.width, page.height)
        val b = FloatArray(4)
        val content = if (NativeEngine.pageContentBounds(ep.handle, b)) {
            RectF(b[0] - INFINITE_MARGIN, b[1] - INFINITE_MARGIN, b[2] + INFINITE_MARGIN, b[3] + INFINITE_MARGIN)
        } else {
            RectF(0f, 0f, 800f, 600f)
        }
        if (frame == null) return content
        val seen = frame.ratio * (1f - frame.foot - frame.head)
        val width = max(content.width(), content.height() / seen)
        val left = content.centerX() - width / 2
        val top = content.centerY() - width * (seen / 2 + frame.ratio * frame.head)
        return RectF(left, top, left + width, top + width * frame.ratio)
    }

    /**
     * The paper the ink and text of [page] end up on with [options]: its own paper (white for a
     * PDF page), or what is behind the page when the paper is left out (an export without paper
     * lands on the given background or on the white of a PDF page). Stored colours that would
     * not be readable there are drawn in the contrasting neutral, as on the canvas.
     */
    private fun inkPaper(page: PageEntity, options: RenderOptions): Int = when {
        options.paper || (page.pdfAsset != null && !page.isInfinite) -> InkContrast.paperOf(page)
        options.backgroundColor ushr 24 == 0xFF -> options.backgroundColor
        else -> PaperColors.WHITE
    }

    private suspend fun drawContent(canvas: Canvas, page: PageEntity, ep: EnginePage, options: RenderOptions, area: RectF, scale: Float, rasterInk: Boolean, bitmapCanvas: Boolean) {
        val boxes = BoxItem.parse(NativeEngine.elementsJson(ep.handle, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT))
        val paper = inkPaper(page, options)
        val adapts = app.settings.settings.value.adaptInk
        // A PDF page left out here is under the ink all the same: an export puts the original there.
        // (Most pages of an imported PDF have nothing on them: then there is nothing to look at.)
        val written = NativeEngine.pageElementCount(ep.handle, NativeEngine.KIND_ALL and NativeEngine.KIND_IMAGE.inv()) > 0
        val ground = if (written) app.backdrops.ground(page, paper, boxes, adapts) else InkGround(paper, null, adapts)
        // Recorded canvases (PdfDocument) may keep references to drawn bitmaps: never reuse or recycle them there.
        // 1. paper or PDF background
        val pdf = page.pdfAsset
        if (pdf != null && options.pdfBackground && !page.isInfinite) {
            val pxW = (page.width * scale).toInt().coerceIn(1, 4096)
            val pxH = (page.height * pxW / page.width).toInt().coerceIn(1, 4096)
            val bmp = Bitmap.createBitmap(pxW, pxH, Bitmap.Config.ARGB_8888)
            if (app.pdfSource.render(page.docId, pdf, page.pdfPageIndex, RectF(0f, 0f, page.width, page.height), bmp)) {
                canvas.drawBitmap(bmp, null, RectF(0f, 0f, page.width, page.height), Paint(Paint.FILTER_BITMAP_FLAG))
            } else if (options.paper) {
                canvas.drawRect(0f, 0f, page.width, page.height, Paint().apply { color = page.paperColor })
            }
            if (bitmapCanvas) bmp.recycle()
        } else if (options.paper) {
            PaperPainter().draw(
                canvas, page.template, page.spacing, page.paperColor,
                if (page.isInfinite) 0f else page.width, if (page.isInfinite) 0f else page.height,
                area.left, area.top, area.right, area.bottom, scale,
                adaptive = bitmapCanvas, // vector output (PDF) has no pixel grid to adapt to
            )
        }
        // 2./3. images and text
        if (boxes.isNotEmpty()) {
            val painter = BoxPainter(images)
            for (item in boxes) painter.draw(canvas, page.docId, item, scale, 1f, blocking = true, placeholderColor = 0, ground = ground)
        }
        // 4. highlighter, 5. ink
        val parts = GroundPainter()
        if (rasterInk) {
            drawTiles(canvas, ep, NativeEngine.LAYER_HIGHLIGHT, area, scale, bitmapCanvas, ground) { bmp, dst ->
                parts.highlight(canvas, ground, dst.left, dst.top, dst.right, dst.bottom) { canvas.drawBitmap(bmp, null, dst, it) }
            }
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            drawTiles(canvas, ep, NativeEngine.LAYER_INK, area, scale, bitmapCanvas, ground) { bmp, dst -> canvas.drawBitmap(bmp, null, dst, paint) }
        } else {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val highlights = InkGeometry.parseOutlines(NativeEngine.exportOutlines(ep.handle, NativeEngine.LAYER_HIGHLIGHT))
            if (highlights.isNotEmpty()) {
                parts.highlight(canvas, ground, area.left, area.top, area.right, area.bottom) { blend ->
                    canvas.saveLayer(area, blend)
                    for (s in highlights) { p.color = s.argb or (0xFF shl 24); canvas.drawPath(s.path, p) }
                    canvas.restore()
                }
            }
            val bounds = RectF()
            // in the colours the tiles have (NativeEngine.RENDER_PAPER)
            for (s in InkGeometry.parseOutlines(NativeEngine.exportOutlinesOver(ep.handle, NativeEngine.LAYER_INK, ground.flags, ground.native), toned = true)) {
                p.color = s.argb
                if (!s.isSplit) {
                    canvas.drawPath(s.path, p)
                    continue
                }
                // The stroke lies across a border: each part is drawn in its colour.
                @Suppress("DEPRECATION") s.path.computeBounds(bounds, true)
                parts.ink(canvas, ground, s.argb, s.beyond!!, bounds) { argb ->
                    p.color = argb
                    canvas.drawPath(s.path, p)
                }
            }
        }
    }

    /** Renders [layer] in 512 px tiles at [scale] and has [draw] put each on [canvas] at its place (page units). */
    private inline fun drawTiles(canvas: Canvas, ep: EnginePage, layer: Int, area: RectF, scale: Float, reuse: Boolean, ground: InkGround, draw: (Bitmap, RectF) -> Unit) {
        val tile = TILE
        val buffer = ByteBuffer.allocateDirect(tile * tile * 4).order(ByteOrder.nativeOrder())
        var bitmap: Bitmap? = null
        val sizePt = tile / scale
        val dst = RectF()
        var y = area.top
        while (y < area.bottom) {
            var x = area.left
            while (x < area.right) {
                buffer.clear()
                val drawn = NativeEngine.renderTileOver(ep.handle, layer, x, y, scale, tile, tile, buffer, ground.flags, ground.native)
                if (drawn != 0) {
                    val bmp = (if (reuse) bitmap else null) ?: Bitmap.createBitmap(tile, tile, Bitmap.Config.ARGB_8888).also { if (reuse) bitmap = it }
                    EnginePixels.copy(buffer, bmp)
                    dst.set(x, y, x + sizePt, y + sizePt)
                    canvas.save()
                    canvas.clipRect(x, y, min(x + sizePt, area.right), min(y + sizePt, area.bottom))
                    draw(bmp, dst)
                    canvas.restore()
                }
                x += sizePt
            }
            y += sizePt
        }
        bitmap?.recycle()
    }

    private companion object {
        /** Changes with everything that makes pages look different without a change of the page. */
        const val LOOK = "b2"
        const val TILE = 512
        const val INFINITE_MARGIN = 24f

        /** Raster ink resolution for [draw] without vector ink (px per pt, ≈ 216 dpi). */
        const val EXPORT_SCALE = 3f
    }
}
