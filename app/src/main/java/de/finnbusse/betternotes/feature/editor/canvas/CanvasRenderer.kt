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

/**
 * Composites the visible pages every frame in the layer order of ARCHITECTURE §4: paper
 * (vector) or PDF background (preview + tiles), images, text, highlighter tiles (multiply /
 * screen), ink tiles. Where a tile is missing or lacks something, tiles of other zoom levels show
 * what they have ([TilePieces]), so nothing flashes while zooming. Frame work depends only on what
 * is visible.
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
    private val layerLimits = RectF()
    private val visible = FloatArray(4)
    private val inView = FloatArray(4)
    private val pages = IntArray(2)
    private val range = IntArray(4)
    private val ringRange = IntArray(4)
    private val pieces = TilePieces(c)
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
        val more = if (c.makeRoom.pagesMove) 1 else 0
        for (i in pages[0] - more..pages[1] + more) {
            val ps = c.slots.getOrNull(i) ?: continue
            if (c.makeRoom.hides(ps)) continue
            drawPage(canvas, ps)
        }
        c.input.checkCommittedWet()
        c.input.requestTilesOutOfView()
        c.selectionState.checkLeaving()
        c.makeRoom.checkLeaving()
        c.knobs.checkLeaving()
        c.guests.onPagesDrawn()
        c.flight?.let { if (!it.isShown && isComplete()) c.host?.post { it.isShown = true } }
    }

    /** The page in the middle is drawn with everything that is on it, as far as one sees it. */
    private fun isComplete(): Boolean {
        val ps = c.slots.getOrNull(c.viewport.centerPage()) ?: return false
        if (ps.engine == null || ps.entity.pdfAsset != null && !ps.infinite && ps.pdfPreview == null) return false
        clip.set(0f, 0f, ps.clipW, ps.clipH)
        if (!cutToView(ps, clip)) return true
        return (TileGrid.LAYER_INK..TileGrid.LAYER_HIGHLIGHT).all { layer ->
            c.tiles.isCurrent(ps.slot, layer, renderLevel, clip.left, clip.top, clip.right, clip.bottom, ps.clipW, ps.clipH, 0L, range)
        }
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
            if (c.input.pull.isOpening(ps)) {
                c.input.pull.drawOpening(canvas, sl, st, sr, sb, e.paperColor) { drawContent(canvas, ps, visL, visT, visR, visB) }
                canvas.restore()
                return
            }
            // Black paper on the dark backdrop: a line shows where it ends, a shadow would not.
            if (c.colors.pageEdge != 0 && e.pdfAsset == null && e.paperColor == PaperColors.INK) {
                shadow.color = c.colors.pageEdge
                canvas.drawRect(sl - c.density, st - c.density, sr + c.density, sb + c.density, shadow)
            } else {
                drawShadow(canvas, sl, st, sr, sb)
            }
            canvas.clipRect(sl, st, sr, sb)
        }
        drawContent(canvas, ps, visL, visT, visR, visB)
        canvas.restore()
    }

    /** Draws the paper and everything on it, as far as the page area [visL], [visT], [visR], [visB] shows it. */
    private fun drawContent(canvas: Canvas, ps: PageSlot, visL: Float, visT: Float, visR: Float, visB: Float) {
        drawGround(canvas, ps, visL, visT, visR, visB)
        c.guests.drawUnderInk(canvas, ps)
        // 4. highlighter, 5. ink
        if (ps.engine != null) {
            setPageToScreen(ps)
            drawLayer(canvas, ps, TileGrid.LAYER_HIGHLIGHT, visL, visT, visR, visB)
            drawLayer(canvas, ps, TileGrid.LAYER_INK, visL, visT, visR, visB)
            val ep = ps.engine
            if (ep != null && ep.readOnly && !ps.infinite) {
                readOnlyNotice.draw(
                    canvas, ep.health, PaperColors.isDark(ps.ground.overall),
                    c.toScreenX(ps, 0f), c.toScreenY(ps, 0f), c.toScreenX(ps, ps.entity.width), c.toScreenY(ps, ps.entity.height),
                )
            }
        }
    }

    /** Draws what lies under the highlighters and the ink of the page, as far as the page area [visL], [visT], [visR], [visB] shows it. */
    private fun drawGround(canvas: Canvas, ps: PageSlot, visL: Float, visT: Float, visR: Float, visB: Float) {
        val s = c.viewport.scale
        val sl = c.toScreenX(ps, 0f)
        val st = c.toScreenY(ps, 0f)
        val e = ps.entity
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
            drawLayer(canvas, ps, TileGrid.LAYER_PDF, visL, visT, visR, visB)
        }
        // 2./3. images and text
        if (ps.boxes.isNotEmpty()) {
            canvas.save()
            canvas.translate(sl, st)
            canvas.scale(s, s)
            val editing = c.textEditor.editingId
            for (item in ps.boxes) {
                // boxes selected here are drawn by the selection overlay (a selection made in another window is not)
                if ((item.element.sel && (c.selectionState.slot === ps || c.makeRoom.lifts(ps) || c.travel.lifts(ps))) || item.id == editing) continue
                val b = item.bounds
                if (b[2] < visL || b[0] > visR || b[3] < visT || b[1] > visB) continue
                // text waits for what lies under it like ink does, except on a fill of its own
                if (item.text != null && item.text.background ushr 24 != 0xFF && ps.ground.hidden(b[0], b[1], b[2], b[3]).isNotEmpty()) continue
                c.boxPainter.draw(canvas, c.docId, item, s, if (item.element.dim) SelectionState.DIM_ALPHA else 1f, blocking = false, placeholderColor = c.colors.placeholder, ground = ps.ground)
            }
            canvas.restore()
        }
    }

    private fun setPageToScreen(ps: PageSlot) {
        pageToScreen.setScale(c.viewport.scale, c.viewport.scale)
        pageToScreen.postTranslate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
    }

    /** True when the tiles show a highlighter or ink on [area] (page pt): what is drawn there now does not simply lie on the ground. */
    fun isMarked(ps: PageSlot, area: RectF): Boolean {
        TileGrid.range(renderLevel, area.left, area.top, area.right, area.bottom, ps.clipW, ps.clipH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) for (layer in TileGrid.LAYER_INK..TileGrid.LAYER_HIGHLIGHT) {
            pieces.find(ps, layer, renderLevel, col, row)
            for (i in 0 until pieces.size) if (pieces[i].tile.bitmap != null) return true
        }
        return false
    }

    /**
     * Draws [area] (page pt) of the page once more, together with the highlighters that are not in
     * the tiles yet ([CanvasInput.drawAmongHighlighters]): under the ink and in one layer with the
     * others, as the tiles will show them. Drawn on top they would colour the ink as well.
     */
    fun drawWithWetHighlighters(canvas: Canvas, ps: PageSlot, area: RectF) {
        if (!cutToView(ps, area)) return
        val s = c.viewport.scale
        canvas.save()
        if (!ps.infinite) canvas.clipRect(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f), c.toScreenX(ps, ps.entity.width), c.toScreenY(ps, ps.entity.height))
        layerLimits.set(c.toScreenX(ps, area.left), c.toScreenY(ps, area.top), c.toScreenX(ps, area.right), c.toScreenY(ps, area.bottom))
        canvas.clipRect(layerLimits.left, layerLimits.top, layerLimits.right, layerLimits.bottom)
        // the ground reaches a little further, so that no pixel at the edge of the clip is left out
        val room = 1f / s
        drawGround(canvas, ps, area.left - room, area.top - room, area.right + room, area.bottom + room)
        c.guests.drawUnderInk(canvas, ps)
        setPageToScreen(ps)
        parts.highlight(canvas, ps.ground, area.left, area.top, area.right, area.bottom, pageToScreen) { blend ->
            canvas.saveLayer(layerLimits, blend)
            showLayer(canvas, ps, TileGrid.LAYER_HIGHLIGHT, area, blended = false)
            c.input.drawAmongHighlighters(canvas, ps)
            canvas.restore()
        }
        showLayer(canvas, ps, TileGrid.LAYER_INK, area)
        canvas.restore()
    }

    /** Draws the tiles there are on [area] (page pt) and asks for none. */
    private fun showLayer(canvas: Canvas, ps: PageSlot, layer: Int, area: RectF, blended: Boolean = true) {
        TileGrid.range(renderLevel, area.left, area.top, area.right, area.bottom, ps.clipW, ps.clipH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) {
            pieces.find(ps, layer, renderLevel, col, row)
            drawPieces(canvas, ps, layer, blended)
        }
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

    private fun drawLayer(canvas: Canvas, ps: PageSlot, layer: Int, visL: Float, visT: Float, visR: Float, visB: Float) {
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
                pieces.find(ps, layer, level, col, row)
                drawPieces(canvas, ps, layer)
                if (canRender && (tile == null || !tile.ready || (tile.stale && !isHeld(ps, layer, col * size, row * size, size)))) {
                    tiles.request(key, 0, abs((col + 0.5f) * size - cx) + abs((row + 0.5f) * size - cy))
                }
            }
        }
        if (!canRender) return
        // prefetch one ring around the viewport, and keep it
        TileGrid.range(level, visL - size, visT - size, visR + size, visB + size, ps.clipW, ps.clipH, ringRange)
        for (row in ringRange[1]..ringRange[3]) {
            for (col in ringRange[0]..ringRange[2]) {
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

    /** Draws what [pieces] has found; [blended]: highlighters with the ground they lie on. */
    private fun drawPieces(canvas: Canvas, ps: PageSlot, layer: Int, blended: Boolean = true) {
        if (pieces.size == 0) return
        val whole = pieces[0].at == pieces.place
        if (!whole) {
            canvas.save()
            canvas.clipRect(pieces.place)
        }
        for (i in 0 until pieces.size) {
            val piece = pieces[i]
            c.tiles.touch(piece.tile)
            piece.tile.bitmap?.let {
                dst.set(piece.at)
                drawTile(canvas, ps, layer, piece.tile, it, piece.left, piece.top, piece.size, blended)
            }
            if (i < pieces.size - 1) canvas.clipOutRect(piece.part)
        }
        if (!whole) canvas.restore()
    }

    /** Cuts [area] (pt on [ps]) to what is in view; false when that is nothing. */
    fun cutToView(ps: PageSlot, area: RectF): Boolean {
        c.viewport.visibleDocRect(inView)
        val left = c.pageLeft(ps)
        val top = c.pageTop(ps)
        return area.intersect(inView[0] - left, inView[1] - top, inView[2] - left, inView[3] - top)
    }

    /** Takes out of what is drawn next where the layer shows a tile that [has] it already, on [area] (page pt, in view). */
    fun clipOutTiles(canvas: Canvas, ps: PageSlot, layer: Int, area: RectF, has: (Tile) -> Boolean) {
        TileGrid.range(renderLevel, area.left, area.top, area.right, area.bottom, ps.clipW, ps.clipH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) {
            pieces.find(ps, layer, renderLevel, col, row)
            for (i in 0 until pieces.size) {
                if (has(pieces[i].tile)) canvas.clipOutRect(pieces[i].part)
            }
        }
    }

    /** True when a tile that is seen on [area] (page pt, in view) [has] it. */
    fun isInATile(ps: PageSlot, layer: Int, area: RectF, has: (Tile) -> Boolean): Boolean {
        TileGrid.range(renderLevel, area.left, area.top, area.right, area.bottom, ps.clipW, ps.clipH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) {
            pieces.find(ps, layer, renderLevel, col, row)
            for (i in 0 until pieces.size) if (has(pieces[i].tile)) return true
        }
        return false
    }

    /**
     * True when every tile of the layer on [area] (page pt) [has] it, in view and out of view, at any
     * level. Asks for the others: they are from a moment one can come back to.
     */
    fun isInAllTiles(ps: PageSlot, layer: Int, area: RectF, has: (Tile) -> Boolean): Boolean {
        var all = true
        c.tiles.forEachStale(ps.slot, layer, area.left, area.top, area.right, area.bottom) { tile ->
            if (has(tile)) return@forEachStale
            all = false
            val size = TileGrid.tileSizePt(TileGrid.levelOf(tile.key))
            if (!isHeld(ps, layer, TileGrid.originX(tile.key), TileGrid.originY(tile.key), size)) c.tiles.request(tile.key, 1, Float.MAX_VALUE)
        }
        if (!all || !cutToView(ps, area)) return all
        TileGrid.range(renderLevel, area.left, area.top, area.right, area.bottom, ps.clipW, ps.clipH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) {
            if (c.tiles.get(TileGrid.key(ps.slot, layer, renderLevel, col, row))?.ready != true) return false
        }
        return true
    }

    /** Adds the tiles to [out] that one sees on [area] (page pt, cut to the view) and that are drawn again next, because they are out of date or not there. */
    fun outOfDate(ps: PageSlot, area: RectF, out: MutableCollection<Long>) {
        if (ps.engine == null || c.makeRoom.hides(ps) || !cutToView(ps, area)) return
        TileGrid.range(renderLevel, area.left, area.top, area.right, area.bottom, ps.clipW, ps.clipH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) for (layer in TileGrid.LAYER_INK..TileGrid.LAYER_HIGHLIGHT) {
            val key = TileGrid.key(ps.slot, layer, renderLevel, col, row)
            if (c.tiles.get(key)?.run { ready && !stale } != true) out += key
        }
    }

    /** Asks for the tiles of [level] on [area] (page pt) that lack the [revision] of the page, after those one can see. */
    fun requestTiles(ps: PageSlot, layer: Int, level: Int, area: RectF, revision: Long) {
        val tiles = c.tiles
        val size = TileGrid.tileSizePt(level)
        TileGrid.range(level, area.left, area.top, area.right, area.bottom, ps.clipW, ps.clipH, range)
        for (row in range[1]..range[3]) for (col in range[0]..range[2]) {
            val key = TileGrid.key(ps.slot, layer, level, col, row)
            if (tiles.shows(key, revision) || isHeld(ps, layer, col * size, row * size, size)) continue
            tiles.request(key, 1, Float.MAX_VALUE)
        }
    }

    /** True while what lies under the ink of the tile is being looked at, or an effect needs what it shows: it is drawn again after that, once. */
    private fun isHeld(ps: PageSlot, layer: Int, l: Float, t: Float, size: Float): Boolean =
        c.effects.holds(ps, layer, l, t, l + size, t + size) || layer == TileGrid.LAYER_INK && ps.groundHeld.isNotEmpty() && ps.ground.adapts &&
            ps.groundHeld.any { it.left < l + size && it.right > l && it.top < t + size && it.bottom > t }

    /** Draws a tile (page area [l], [t] with edge [size]) to [dst]. */
    private fun drawTile(canvas: Canvas, ps: PageSlot, layer: Int, tile: Tile, bmp: Bitmap, l: Float, t: Float, size: Float, blended: Boolean) {
        val hidden = if (layer == TileGrid.LAYER_INK) tile.hidden else ps.ground.unknownIn(l, t, l + size, t + size)
        if (hidden.isNotEmpty()) {
            canvas.save()
            for (area in hidden) {
                clip.set(area)
                pageToScreen.mapRect(clip)
                canvas.clipOutRect(clip)
            }
        }
        if (layer == TileGrid.LAYER_HIGHLIGHT && blended) {
            parts.highlight(canvas, ps.ground, l, t, l + size, t + size, pageToScreen, tile.cut) { canvas.drawBitmap(bmp, null, dst, it) }
        } else {
            canvas.drawBitmap(bmp, null, dst, tilePaint)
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

    /** Overlay: flashes, what fades and the selection; wet ink, the lasso, the laser and the cursor ([ink]) unless they have a surface of their own. */
    fun drawOverlay(canvas: Canvas, ink: Boolean = true) {
        // may draw a part of the page once more: before everything that lies above the page
        if (ink) c.input.drawWetHighlighters(canvas)
        c.selectionState.drawLeaving(canvas)
        c.makeRoom.drawInk(canvas)
        c.knobs.drawInk(canvas)
        c.effects.draw(canvas, belowInk = true)
        c.input.drawOverlay(canvas, ink)
        c.travel.draw(canvas)
        c.selectionState.draw(canvas)
        if (ink) c.marks.draw(canvas)
        c.effects.draw(canvas, belowInk = false)
        c.guests.draw(canvas)
        if (ink) c.guests.drawWithInk(canvas)
        c.input.pull.draw(canvas)
    }

    private companion object {
        const val PREVIEW_PX = 480f
    }
}
