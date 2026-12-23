package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.editor.render.GpuUploads
import de.finnbusse.betternotes.feature.editor.render.GroundPainter
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Composites the visible pages every frame in the layer order of ARCHITECTURE §4: paper
 * (vector) or PDF background (preview + tiles), images, text, highlighter tiles (multiply /
 * screen), ink tiles. Missing tiles fall back to cached tiles of other zoom levels so nothing
 * flashes while zooming. Frame work depends only on what is visible.
 */
internal class CanvasRenderer(private val c: CanvasEditorController) {
    /** Tile level used for rendering; frozen while pinching/animating zoom. */
    var renderLevel = 0
        private set
    private var levelInitialised = false

    private val paper = PaperPainter()
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val parts = GroundPainter()
    private val pageToScreen = Matrix()
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val white = Paint().apply { color = PaperColors.WHITE }
    private val dst = RectF()
    private val clip = RectF()
    private val visible = FloatArray(4)
    private val pages = IntArray(2)
    private val range = IntArray(4)
    private val fallbackRange = IntArray(4)
    private val readOnlyNotice by lazy(LazyThreadSafetyMode.NONE) { ReadOnlyPageNotice(c.context, c.density) }

    fun drawPages(canvas: Canvas) {
        val vp = c.viewport
        val tiles = c.tiles
        tiles.beginFrame()
        canvas.drawColor(c.colors.backdrop)
        if (!vp.hasSize || c.slots.isEmpty()) return
        if (!levelInitialised || (!c.input.isPinching && !c.animator.isRunning && !c.paddingMoving)) {
            val level = TileGrid.levelFor(vp.scale)
            if (level != renderLevel && levelInitialised) tiles.dropOtherLevels(level)
            renderLevel = level
            levelInitialised = true
        }
        vp.visibleDocRect(visible)
        vp.layout.visibleRange(visible[0], visible[1], visible[2], visible[3], pages)
        for (i in pages[0]..pages[1]) {
            val ps = c.slots.getOrNull(i) ?: continue
            drawPage(canvas, ps)
        }
        c.input.checkCommittedWet()
    }

    private fun drawPage(canvas: Canvas, ps: PageSlot) {
        val vp = c.viewport
        val s = vp.scale
        val left = c.pageLeft(ps)
        val top = c.pageTop(ps)
        val e = ps.entity
        // page-local visible rect
        val visL = visible[0] - left
        val visT = visible[1] - top
        val visR = visible[2] - left
        val visB = visible[3] - top
        val sl = vp.screenX(left)
        val st = vp.screenY(top)
        canvas.save()
        if (!ps.infinite) {
            val sr = vp.screenX(left + e.width)
            val sb = vp.screenY(top + e.height)
            drawShadow(canvas, sl, st, sr, sb)
            canvas.clipRect(sl, st, sr, sb)
        }
        // 1. paper or PDF background
        canvas.save()
        canvas.translate(sl, st)
        canvas.scale(s, s)
        val pdf = e.pdfAsset != null && !ps.infinite
        if (pdf) {
            canvas.drawRect(0f, 0f, e.width, e.height, white)
            val preview = ps.pdfPreview
            if (preview != null) {
                dst.set(0f, 0f, e.width, e.height)
                canvas.drawBitmap(preview, null, dst, tilePaint)
            } else {
                requestPreview(ps)
            }
            if (ps.links == null) requestLinks(ps)
        } else {
            paper.draw(canvas, e.template, e.spacing, e.paperColor, ps.clipW, ps.clipH, visL, visT, visR, visB, s, density = c.density)
        }
        canvas.restore()
        if (pdf && TileGrid.levelScale(renderLevel) > previewScale(ps) * 1.2f) {
            drawLayer(canvas, ps, TileGrid.LAYER_PDF, tilePaint, visL, visT, visR, visB, left, top)
        }
        // 2./3. images and text
        if (ps.boxes.isNotEmpty()) {
            canvas.save()
            canvas.translate(sl, st)
            canvas.scale(s, s)
            val editing = c.textEditor.editingId
            for (item in ps.boxes) {
                // boxes selected here are drawn by the selection overlay (a selection made in another window is not)
                if ((item.element.sel && c.selectionState.slot === ps) || item.id == editing) continue
                val b = item.bounds
                if (b[2] < visL || b[0] > visR || b[3] < visT || b[1] > visB) continue
                // text waits for what lies under it like ink does, except on a fill of its own
                if (item.text != null && item.text.background ushr 24 != 0xFF && ps.ground.hidden(b[0], b[1], b[2], b[3]).isNotEmpty()) continue
                c.boxPainter.draw(canvas, c.docId, item, s, if (item.element.dim) SelectionState.DIM_ALPHA else 1f, blocking = false, placeholderColor = c.colors.placeholder, ground = ps.ground)
            }
            canvas.restore()
        }
        // 4. highlighter, 5. ink
        if (ps.engine != null) {
            pageToScreen.setScale(s, s)
            pageToScreen.postTranslate(sl, st)
            drawLayer(canvas, ps, TileGrid.LAYER_HIGHLIGHT, tilePaint, visL, visT, visR, visB, left, top)
            drawLayer(canvas, ps, TileGrid.LAYER_INK, tilePaint, visL, visT, visR, visB, left, top)
            val ep = ps.engine
            if (ep != null && ep.readOnly && !ps.infinite) {
                readOnlyNotice.draw(
                    canvas, ep.health, PaperColors.isDark(ps.ground.overall),
                    sl, st, vp.screenX(left + e.width), vp.screenY(top + e.height),
                )
            }
        }
        canvas.restore()
    }

    private fun drawShadow(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val dp = c.density
        val base = c.colors.pageShadow
        val baseAlpha = (base ushr 24) and 0xFF
        for (k in 3 downTo 1) {
            val spread = k * 1.6f * dp
            shadow.color = base
            shadow.alpha = (baseAlpha * (0.22f + 0.1f * (3 - k))).toInt()
            dst.set(l - spread, t - spread + dp, r + spread, b + spread + 1.5f * dp)
            canvas.drawRoundRect(dst, spread + dp, spread + dp, shadow)
        }
    }

    private fun drawLayer(canvas: Canvas, ps: PageSlot, layer: Int, paint: Paint, visL: Float, visT: Float, visR: Float, visB: Float, left: Float, top: Float) {
        val vp = c.viewport
        val tiles = c.tiles
        val level = renderLevel
        val size = TileGrid.tileSizePt(level)
        TileGrid.range(level, visL, visT, visR, visB, ps.clipW, ps.clipH, range)
        if (range[0] > range[2] || range[1] > range[3]) return
        val col0 = range[0]; val row0 = range[1]; val col1 = range[2]; val row1 = range[3]
        val cx = (visL + visR) / 2f
        val cy = (visT + visB) / 2f
        val canRender = layer == TileGrid.LAYER_PDF || ps.engine != null
        for (row in row0..row1) {
            for (col in col0..col1) {
                val key = TileGrid.key(ps.slot, layer, level, col, row)
                val tile = tiles.get(key)
                placeTile(left, top, col, row, size)
                if (tile != null && tile.ready) {
                    tiles.touch(tile)
                    tile.bitmap?.let { drawTile(canvas, ps, layer, tile, it, paint, col * size, row * size, size) }
                } else {
                    drawFallback(canvas, ps, layer, level, col, row, size, paint, left, top)
                }
                if (canRender && (tile == null || !tile.ready || (tile.stale && !isHeld(ps, layer, col * size, row * size, size)))) {
                    tiles.request(key, 0, abs((col + 0.5f) * size - cx) + abs((row + 0.5f) * size - cy))
                }
            }
        }
        if (!canRender) return
        // prefetch one ring around the viewport, and keep it
        TileGrid.range(level, visL - size, visT - size, visR + size, visB + size, ps.clipW, ps.clipH, fallbackRange)
        for (row in fallbackRange[1]..fallbackRange[3]) {
            for (col in fallbackRange[0]..fallbackRange[2]) {
                if (row in row0..row1 && col in col0..col1) continue
                val key = TileGrid.key(ps.slot, layer, level, col, row)
                val tile = tiles.get(key)
                if (tile == null || !tile.ready || (tile.stale && !isHeld(ps, layer, col * size, row * size, size))) {
                    tiles.request(key, 1, abs((col + 0.5f) * size - cx) + abs((row + 0.5f) * size - cy))
                } else {
                    tiles.keep(tile)
                }
            }
        }
    }

    /** Sets [dst] to where a tile lies on the screen: whole pixels, so that neighbours meet without a seam. */
    private fun placeTile(left: Float, top: Float, col: Int, row: Int, size: Float) {
        val vp = c.viewport
        dst.set(
            vp.screenX(left + col * size).roundToInt().toFloat(), vp.screenY(top + row * size).roundToInt().toFloat(),
            vp.screenX(left + (col + 1) * size).roundToInt().toFloat(), vp.screenY(top + (row + 1) * size).roundToInt().toFloat(),
        )
    }

    /** Takes the tiles on [area] (page pt) that show the [revision] of the page already out of what is drawn next. */
    fun clipOutTiles(canvas: Canvas, ps: PageSlot, layer: Int, area: RectF, revision: Long) {
        val size = TileGrid.tileSizePt(renderLevel)
        TileGrid.range(renderLevel, area.left, area.top, area.right, area.bottom, ps.clipW, ps.clipH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) {
            if (!c.tiles.shows(TileGrid.key(ps.slot, layer, renderLevel, col, row), revision)) continue
            placeTile(c.pageLeft(ps), c.pageTop(ps), col, row, size)
            canvas.clipOutRect(dst)
        }
    }

    /** Draws tiles of the nearest other level covering the missing tile (clipped to its place, [dst]). */
    private fun drawFallback(
        canvas: Canvas, ps: PageSlot, layer: Int, level: Int, col: Int, row: Int, size: Float,
        paint: Paint, left: Float, top: Float,
    ) {
        val tiles = c.tiles
        val vp = c.viewport
        val l = col * size
        val t = row * size
        val r = l + size
        val b = t + size
        var chosen = Int.MIN_VALUE
        for (delta in FALLBACK_ORDER) {
            val lv = level + delta
            TileGrid.range(lv, l, t, r, b, ps.clipW, ps.clipH, fallbackRange)
            if (fallbackRange[0] > fallbackRange[2]) continue
            var complete = true
            loop@ for (rr in fallbackRange[1]..fallbackRange[3]) for (cc in fallbackRange[0]..fallbackRange[2]) {
                val tile = tiles.get(TileGrid.key(ps.slot, layer, lv, cc, rr))
                if (tile == null || !tile.ready) { complete = false; break@loop }
            }
            if (complete) { chosen = lv; break }
        }
        if (chosen == Int.MIN_VALUE) return
        val fsize = TileGrid.tileSizePt(chosen)
        canvas.save()
        canvas.clipRect(dst)
        for (rr in fallbackRange[1]..fallbackRange[3]) {
            for (cc in fallbackRange[0]..fallbackRange[2]) {
                val tile = tiles.get(TileGrid.key(ps.slot, layer, chosen, cc, rr)) ?: continue
                tiles.touch(tile)
                val bmp = tile.bitmap ?: continue
                dst.set(
                    vp.screenX(left + cc * fsize), vp.screenY(top + rr * fsize),
                    vp.screenX(left + (cc + 1) * fsize), vp.screenY(top + (rr + 1) * fsize),
                )
                drawTile(canvas, ps, layer, tile, bmp, paint, cc * fsize, rr * fsize, fsize)
            }
        }
        canvas.restore()
    }

    /** True while what lies under the ink of the tile is being looked at: it is drawn again after that, once. */
    private fun isHeld(ps: PageSlot, layer: Int, l: Float, t: Float, size: Float): Boolean =
        layer == TileGrid.LAYER_INK && ps.groundHeld.isNotEmpty() && ps.ground.adapts &&
            ps.groundHeld.any { it.left < l + size && it.right > l && it.top < t + size && it.bottom > t }

    /** Draws a tile (page area [l], [t] with edge [size]) to [dst]: highlighter blended with the ground it lies on. */
    private fun drawTile(canvas: Canvas, ps: PageSlot, layer: Int, tile: Tile, bmp: Bitmap, paint: Paint, l: Float, t: Float, size: Float) {
        val hidden = if (layer == TileGrid.LAYER_INK) tile.hidden else ps.ground.unknownIn(l, t, l + size, t + size)
        if (hidden.isNotEmpty()) {
            canvas.save()
            for (area in hidden) {
                clip.set(area)
                pageToScreen.mapRect(clip)
                canvas.clipOutRect(clip)
            }
        }
        if (layer == TileGrid.LAYER_HIGHLIGHT) {
            parts.highlight(canvas, ps.ground, l, t, l + size, t + size, pageToScreen, tile.cut) { canvas.drawBitmap(bmp, null, dst, it) }
        } else {
            canvas.drawBitmap(bmp, null, dst, paint)
        }
        if (hidden.isNotEmpty()) canvas.restore()
    }

    private fun previewScale(ps: PageSlot): Float = PREVIEW_PX / max(1f, ps.entity.width)

    private fun requestPreview(ps: PageSlot) {
        if (ps.pdfPreviewLoading) return
        val asset = ps.entity.pdfAsset ?: return
        ps.pdfPreviewLoading = true
        val e = ps.entity
        c.scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                val w = PREVIEW_PX.toInt()
                val h = (e.height / max(1f, e.width) * w).toInt().coerceIn(1, 4096)
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val ok = try {
                    c.app.pdfSource.render(c.docId, asset, e.pdfPageIndex, RectF(0f, 0f, e.width, e.height), b)
                } catch (ex: Exception) {
                    false
                }
                if (ok) b.also(GpuUploads.shared::upload) else null
            }
            ps.pdfPreviewLoading = false
            if (bmp != null && ps.entity.pdfAsset == asset) {
                ps.pdfPreview = bmp
                c.host?.invalidatePages()
            }
        }
    }

    private fun requestLinks(ps: PageSlot) {
        if (ps.linksLoading) return
        val asset = ps.entity.pdfAsset ?: return
        ps.linksLoading = true
        c.scope.launch {
            val links = try {
                c.app.pdfSource.links(c.docId, asset, ps.entity.pdfPageIndex)
            } catch (ex: Exception) {
                emptyList()
            }
            ps.linksLoading = false
            ps.links = links
        }
    }

    /** Overlay: lasso, laser, flashes and the selection; wet ink and the cursor ([ink]) unless they have a surface of their own. */
    fun drawOverlay(canvas: Canvas, ink: Boolean = true) {
        c.input.drawOverlay(canvas, ink)
        c.selectionState.draw(canvas)
        c.input.pull.draw(canvas)
    }

    private companion object {
        const val PREVIEW_PX = 480f
        val FALLBACK_ORDER = intArrayOf(-1, 1, -2, 2, -3, 3, -4, 4, -6, 6)
    }
}
