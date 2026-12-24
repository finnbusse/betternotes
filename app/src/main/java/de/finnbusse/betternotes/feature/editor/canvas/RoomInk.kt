package de.finnbusse.betternotes.feature.editor.canvas

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.annotation.VisibleForTesting
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.EnginePixels
import de.finnbusse.betternotes.feature.editor.render.GpuUploads
import de.finnbusse.betternotes.feature.editor.render.GroundPainter
import de.finnbusse.betternotes.feature.editor.render.InkGround
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How stiff [CanvasSprings.fastEffects] and [CanvasSprings.defaultEffects] are, for a value that comes with one of them and goes with the other. */
internal val FAST_EFFECTS = CanvasSprings.fastEffects().stiffness
internal val DEFAULT_EFFECTS = CanvasSprings.defaultEffects().stiffness

/**
 * Blocks of a page on a page of their own that is only in memory: there each of them can be measured
 * and drawn without the others. Not for the main thread, and for one thread at a time ([RoomInk.worker]).
 */
internal class RoomCopy private constructor(private val page: Long) {
    /** The blocks with what they cover, from top to bottom. */
    lateinit var blocks: List<RoomBlock>
        private set

    /** The highest number of px per pt with which pictures of all of them are not too large. */
    var fullScale = 0f
        private set
    private lateinit var copies: Array<LongArray>
    private lateinit var kinds: IntArray
    private var buffer: ByteBuffer? = null
    private var open = true

    private val dirty = FloatArray(4)

    private fun fill(source: Long, from: List<Pair<Float, LongArray>>, lines: Int, path: (Int) -> String) {
        copies = Array(from.size) { NativeEngine.pageCopyElements(source, from[it].second, page, IDENTITY, dirty) }
        kinds = IntArray(from.size)
        val b = FloatArray(4)
        var area = 0f
        blocks = from.mapIndexed { i, (end, ids) ->
            select(i)
            kinds[i] = NativeEngine.selectionBounds(page, b)
            area += (b[2] - b[0]) * (b[3] - b[1]) * layersOf(kinds[i])
            // each line of handwriting is a block of its own, so as many lines as blocks are all of them
            RoomBlock(ids, end, b[0] - MARGIN, b[1] - MARGIN, b[2] + MARGIN, b[3] + MARGIN, lines == from.size || isLine(i, path))
        }
        fullScale = min(sqrt(MAX_PIXELS / max(area, 1f)), MAX_SIDE / max(1f, blocks.maxOf { max(it.right - it.left, it.bottom - it.top) }))
    }

    private fun select(i: Int) {
        NativeEngine.selectIds(page, copies[i], dirty)
    }

    /** Whether the engine sees handwriting in the block [i] when there is nothing else. */
    private fun isLine(i: Int, path: (Int) -> String): Boolean {
        val alone = NativeEngine.pageOpen(path(i))
        try {
            NativeEngine.pageCopyElements(page, copies[i], alone, IDENTITY, dirty)
            val out = FloatArray(NativeEngine.SPREAD_HEADER)
            NativeEngine.spreadPlan(alone, Float.NaN, Float.NEGATIVE_INFINITY, out)
            return out[3] > 0f
        } finally {
            NativeEngine.pageClose(alone)
        }
    }

    private fun layersOf(kinds: Int): Int =
        (if (kinds and NativeEngine.KIND_STROKE != 0) 1 else 0) + (if (kinds and NativeEngine.KIND_HIGHLIGHT != 0) 1 else 0)

    /** The ink of all blocks with [scale] px per pt as it is seen on [ground], or only what of it lies in [region] (pt). Null once this is closed. */
    fun render(scale: Float, region: RectF?, ground: InkGround): RoomPictures? {
        if (!open) return null
        val rects = arrayOfNulls<RectF>(blocks.size)
        val highlight = arrayOfNulls<Bitmap>(blocks.size)
        val ink = arrayOfNulls<Bitmap>(blocks.size)
        for (i in blocks.indices) {
            if (layersOf(kinds[i]) == 0) continue
            val b = blocks[i]
            val rect = RectF(b.left, b.top, b.right, b.bottom)
            if (region != null && !rect.intersect(region)) continue
            rects[i] = rect
            select(i)
            if (kinds[i] and NativeEngine.KIND_HIGHLIGHT != 0) highlight[i] = picture(rect, scale, ground, NativeEngine.RENDER_ONLY_HIGHLIGHT)
            if (kinds[i] and NativeEngine.KIND_STROKE != 0) ink[i] = picture(rect, scale, ground, NativeEngine.RENDER_ONLY_INK)
        }
        return RoomPictures(rects, highlight, ink, scale, region, ground)
    }

    private fun picture(rect: RectF, scale: Float, ground: InkGround, only: Int): Bitmap? {
        // on the pixels of the tiles: what is lifted looks as it did a moment before
        rect.left = floor(rect.left * scale) / scale
        rect.top = floor(rect.top * scale) / scale
        val w = ceil(rect.width() * scale - ROUNDING).toInt().coerceIn(1, MAX_SIDE.toInt())
        val h = ceil(rect.height() * scale - ROUNDING).toInt().coerceIn(1, MAX_SIDE.toInt())
        // whole pixels: the picture covers a little more than what was asked for, and is not stretched
        rect.right = rect.left + w / scale
        rect.bottom = rect.top + h / scale
        val need = w * h * 4
        val buf = buffer?.takeIf { it.capacity() >= need } ?: ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder()).also { buffer = it }
        buf.clear()
        if (NativeEngine.renderSelectionOver(page, rect.left, rect.top, scale, w, h, buf, ground.flags or only, ground.native) == 0) return null
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { EnginePixels.copy(buf, it); GpuUploads.shared.upload(it) }
    }

    fun close() {
        if (!open) return
        open = false
        buffer = null
        NativeEngine.pageClose(page)
    }

    companion object {
        private val IDENTITY = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)

        /** So that nothing of a stroke is cut off at the edge of its picture (pt). */
        private const val MARGIN = 2f

        /** All pictures together: about as many as a tablet has on its display, twice over. */
        private const val MAX_PIXELS = 10_000_000f
        private const val MAX_SIDE = 4096f

        /** px */
        private const val ROUNDING = 1e-2f

        /**
         * Copies the blocks [from] of the page [source] (lower end and ids, from top to bottom).
         * [lines] is how many lines of handwriting the engine has counted among them. In [dir]
         * nothing is written.
         */
        fun of(source: Long, from: List<Pair<Float, LongArray>>, lines: Int, dir: File): RoomCopy {
            val name = "room-${System.nanoTime()}"
            val page = NativeEngine.pageOpen(File(dir, "$name.bnp").path)
            try {
                return RoomCopy(page).apply { fill(source, from, lines) { File(dir, "$name-$it.bnp").path } }
            } catch (e: IllegalStateException) {
                NativeEngine.pageClose(page)
                throw e
            }
        }
    }
}

/** Pictures of blocks, by their number; null where a block has no such ink. [region] is the part of the page (pt) they are cut to, null when they are whole. */
internal class RoomPictures(
    val rects: Array<RectF?>,
    val highlight: Array<Bitmap?>,
    val ink: Array<Bitmap?>,
    val scale: Float,
    val region: RectF?,
    val ground: InkGround,
) {
    /** The edge of the tiles (pt) that have as many px per pt; NaN when there are no such tiles. */
    val tile: Float = TileGrid.levelFor(scale).let { if (TileGrid.levelScale(it) == scale) TileGrid.tileSizePt(it) else Float.NaN }

    /** The blocks from the one at [from] on. */
    fun from(from: Int) = RoomPictures(
        rects.copyOfRange(from, rects.size), highlight.copyOfRange(from, rects.size), ink.copyOfRange(from, rects.size), scale, region, ground,
    )
}

/**
 * Blocks of a page that float above it while everything else stays where it is: the tiles do without
 * their ink, and pictures show it where the finger has pulled it. As the lifted ink of a selection
 * ([SelectionState]) it is never missing and never there twice: it is drawn above the tiles exactly
 * where they lack it, moves only when no tile in view has it any more, and is drawn on after
 * [leave] until all tiles have it again.
 *
 * Each block has a picture of its own, so one can be paler than the line above it although their
 * letters reach into each other. The blocks are the selection of the engine meanwhile, but the
 * editor knows of none. Main thread.
 */
internal class RoomInk private constructor(private val c: CanvasEditorController, val slot: PageSlot, private val page: EnginePage) {
    /** The blocks where they were when their pictures were made; empty until [RoomCopy] has measured them. */
    var blocks: List<RoomBlock> = emptyList()
        private set
    private var copy: RoomCopy? = null

    /** All of the ink, and what of it is near the window as sharp as the tiles are when that is not sharp enough. */
    private var whole: RoomPictures? = null
    private var sharp: RoomPictures? = null
    private var generation = 0
    private var atWork = false
    private var askedAgain = false

    /** How visible each block is; [GONE] is for one that the page does not have any more. */
    private var alphas = emptyArray<SpringAxis>()
    private var gone = NONE_GONE

    /** How far the page has moved the blocks since their pictures were made, and how far they are shown from there (pt, down). */
    private var moved = 0f
    var offset = 0f

    /** The first state of the page that has them selected, the revision that moved them, and the first state that has them no more. */
    private var since = 0L
    private var changed = 0L
    private var until = Long.MAX_VALUE

    /** The state of the boxes of the page that this has brought about. */
    private var known = 0L

    /** The tiles do without them. */
    private var lifted = false

    /** No tile in view has shown them since: they may move. */
    private var clean = false

    /** Where they lie on the page now, all of them (pt). */
    private val union = RectF()
    private val area = RectF()
    private val at = RectF()
    private val pageToScreen = Matrix()
    private val places = TilePieces(c)
    private val tilePlace = Rect()
    private val from = Rect()
    private var seenInTile = false
    private val painter = GroundPainter()
    private val inkPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Whether the tile shows them as they are now. */
    private val has: (Tile) -> Boolean = {
        it.upTo >= changed && (it.flags and NativeEngine.RENDER_SKIP_SELECTED == 0 || it.view < since || it.view >= until)
    }

    /** Looks at the tiles without taking anything out of the picture. */
    private val look: (Tile) -> Boolean = {
        if (has(it)) seenInTile = true
        false
    }

    /** The images and text boxes among them, and the number of the block of each. */
    private var boxes: List<BoxItem> = emptyList()
    private var boxBlocks = IntArray(0)
    private var boxesOf: List<BoxItem>? = null

    /** How far the page has moved the others since some are [gone]: those boxes are kept as they were. */
    private var goneBy = 0f

    /** False once the page was closed: nothing of it is to be seen. */
    val isOpen: Boolean get() = slot.engine === page

    /** The pictures are there and nothing in the tiles is in the way: what [offset] says is what is seen. */
    val isFree: Boolean get() = clean

    /** The boxes among them are drawn here and nowhere else. */
    val isLifted: Boolean get() = lifted

    /** Another selection was made on the page, or something else happened to its boxes. */
    val isDisturbed: Boolean get() = isOpen && until == Long.MAX_VALUE && slot.boxesRevision != known

    /** No picture is being made. */
    val isIdle: Boolean get() = !atWork

    // ------------------------------------------------------------------ lifting

    private fun select(ids: LongArray): Boolean {
        val dirty = FloatArray(4)
        if ((c.engineCall { NativeEngine.selectIds(page.handle, ids, dirty) } ?: 0) == 0) return false
        selected()
        return true
    }

    private fun selected() {
        since = c.engineCall { NativeEngine.pageBoxesRevision(page.handle) } ?: 0L
        c.refreshBoxes(slot, force = true)
        known = slot.boxesRevision
        SharedPages.publish(SharedPages.Change(slot.id, null, c))
    }

    private fun prepare(from: List<Pair<Float, LongArray>>, lines: Int, onReady: (Boolean) -> Unit) {
        atWork = true
        val gen = ++generation
        val ground = slot.ground
        val now = tileScale()
        val region = RectF().also(::nearView)
        // never at once, however fast the worker is: whoever lifts them has to have them before [onReady]
        c.scope.launch(Dispatchers.Main) {
            var all: RoomPictures? = null
            var near: RoomPictures? = null
            val made = withContext(worker) {
                try {
                    RoomCopy.of(page.handle, from, lines, c.context.cacheDir).also {
                        all = it.render(min(now, it.fullScale), null, ground)
                        if (now > it.fullScale * SOFT) near = it.render(now, region, ground)
                    }
                } catch (e: IllegalStateException) {
                    null
                }
            }
            if (gen != generation || until != Long.MAX_VALUE || !isOpen) {
                made?.let(::close)
                return@launch
            }
            atWork = false
            copy = made
            if (made != null) {
                blocks = made.blocks
                whole = all
                sharp = near
                begin(1f)
                lift()
                refresh()
            }
            onReady(made != null)
        }
    }

    private fun begin(alpha: Float) {
        alphas = Array(blocks.size) { CanvasSprings.fastEffects().apply { snapTo(alpha) } }
        gone = BooleanArray(blocks.size)
        measure()
    }

    private fun measure() {
        union.setEmpty()
        for (i in blocks.indices) if (!gone[i]) blocks[i].let { union.union(it.left, it.top + moved, it.right, it.bottom + moved) }
    }

    private fun lift() {
        lifted = true
        c.skipSelected(slot, true)
        redrawTiles()
        c.invalidate()
    }

    private fun redrawTiles() {
        for (layer in TileGrid.LAYER_INK..TileGrid.LAYER_HIGHLIGHT) c.tiles.invalidateLayer(slot.slot, layer, union.left, union.top, union.right, union.bottom)
    }

    /** Asks for pictures that fit to the zoom, to where the window is and to the paper. After the view has come to rest, and when the ground has changed. */
    fun refresh() {
        val copy = copy ?: return
        val base = whole ?: return
        if (until != Long.MAX_VALUE) return
        if (atWork) {
            askedAgain = true
            return
        }
        val now = tileScale()
        val ground = slot.ground
        val full = min(now, copy.fullScale)
        val newWhole = base.ground !== ground || full > base.scale * SOFT || full * SMALL < base.scale
        val close = now > full * SOFT
        if (!close) sharp = null
        val old = sharp
        val newSharp = close && (old == null || old.ground !== ground || old.scale < now / SOFT || old.scale > now * SMALL || !coversView(checkNotNull(old.region)))
        if (!newWhole && !newSharp) return
        val region = if (newSharp) RectF().also(::nearView) else null
        atWork = true
        val gen = ++generation
        c.scope.launch {
            val (a, b) = withContext(worker) {
                try {
                    Pair(if (newWhole) copy.render(full, null, ground) else null, region?.let { copy.render(now, it, ground) })
                } catch (e: IllegalStateException) {
                    Pair(null, null)
                }
            }
            if (gen != generation || until != Long.MAX_VALUE) return@launch
            atWork = false
            if (a != null) whole = a
            if (b != null) sharp = b
            c.host?.invalidateOverlay()
            if (askedAgain) {
                askedAgain = false
                refresh()
            }
        }
    }

    /** px per pt of the tiles at this zoom: the pictures are exactly as sharp as they are. */
    private fun tileScale(): Float = TileGrid.levelScale(TileGrid.levelFor(c.viewport.scale))

    /** What is in view, in the coordinates of the pictures. */
    private fun view(out: RectF) {
        val vp = c.viewport
        out.set(c.toPageX(slot, 0f), c.toPageY(slot, 0f), c.toPageX(slot, vp.width.toFloat()), c.toPageY(slot, vp.height.toFloat()))
        out.offset(0f, -moved - offset)
    }

    private fun coversView(region: RectF): Boolean {
        view(area)
        return !area.intersect(union.left, union.top - moved, union.right, union.bottom - moved) || region.contains(area)
    }

    private fun nearView(out: RectF) {
        view(out)
        out.inset(-out.width() / 4, -out.height() / 2)
    }

    // ------------------------------------------------------------------ what happens to them

    /** The page has moved them by [dy], and they are shown where they were: whoever says so changes [offset] by as much. */
    fun placed(dy: Float) {
        moved += dy
        goneBy += dy
        changed = c.engineCall { NativeEngine.pageRevision(page.handle) } ?: changed
        known = slot.boxesRevision
        measure()
    }

    /** The page does not have the blocks from the one at [from] on any more; they fade out where they are. */
    fun leftPage(from: Int) {
        goneBy = 0f
        for (i in from until blocks.size) {
            gone[i] = true
            to(alphas[i], 0f, FAST_EFFECTS)
        }
        measure()
    }

    /** The blocks from the one at [from] on are pale, the others are not. True when that changes something. */
    fun pale(from: Int): Boolean {
        var changes = false
        for (i in alphas.indices) if (!gone[i]) changes = to(alphas[i], if (i < from) 1f else PALE, FAST_EFFECTS) || changes
        return changes
    }

    private fun to(alpha: SpringAxis, target: Float, stiffness: Float): Boolean {
        if (alpha.target == target) return false
        alpha.stiffness = stiffness
        alpha.target = target
        if (!ValueAnimator.areAnimatorsEnabled()) alpha.snapTo(target)
        return true
    }

    /** Goes on by [dt] seconds; true while something fades. */
    fun step(dt: Float): Boolean {
        var again = false
        for (a in alphas) if ((a.value != a.target || a.velocity != 0f) && a.step(dt, ALPHA_REST, ALPHA_REST_SPEED)) again = true
        return again
    }

    /** They go back to the tiles, which show them as the page has them; until then they are drawn on where the tiles lack them ([isGone]). */
    fun leave() {
        if (until != Long.MAX_VALUE) return
        generation++
        copy?.let(::close)
        copy = null
        offset = 0f
        if (!isOpen) {
            until = 0L
            return
        }
        val dirty = FloatArray(4)
        // somebody else may have selected something meanwhile: that is not taken away
        val mine = (c.engineCall { NativeEngine.pageBoxesRevision(page.handle) } ?: known) == known
        if (mine) c.engineCall { NativeEngine.selectionClear(page.handle, dirty) }
        until = c.engineCall { NativeEngine.pageBoxesRevision(page.handle) } ?: 0L
        if (c.selectionState.slot !== slot) c.skipSelected(slot, false)
        if (mine) {
            c.refreshBoxes(slot, force = true)
            SharedPages.publish(SharedPages.Change(slot.id, null, c))
        }
        if (lifted) redrawTiles()
        lifted = false
        c.invalidate()
    }

    /** After [leave] and after the pages were drawn: whether all tiles have them again. Asks for those that lack them. */
    fun isGone(): Boolean {
        if (!isOpen || whole == null || union.isEmpty) return true
        area.set(union)
        val ink = c.renderer.isInAllTiles(slot, TileGrid.LAYER_INK, area, has)
        area.set(union)
        return c.renderer.isInAllTiles(slot, TileGrid.LAYER_HIGHLIGHT, area, has) && ink
    }

    /** The same blocks from the one at [from] on, [higher] pt higher than they would be here, on another page, where they are the elements [copies] and come softly. */
    fun arriving(from: Int, higher: Float, slot: PageSlot, page: EnginePage, copies: LongArray): RoomInk {
        val other = RoomInk(c, slot, page)
        other.blocks = blocks.subList(from, blocks.size).mapIndexed { i, b -> RoomBlock(if (i == 0) copies else NO_IDS, b.end, b.left, b.top, b.right, b.bottom, b.isLine) }
        other.whole = whole?.from(from)
        other.sharp = sharp?.from(from)
        other.moved = moved - higher
        other.selected()
        other.begin(0f)
        // nobody has seen them in the tiles
        other.clean = true
        other.lift()
        for (a in other.alphas) other.to(a, 1f, DEFAULT_EFFECTS)
        return other
    }

    private fun close(copy: RoomCopy) {
        c.app.scope.launch(worker) { copy.close() }
    }

    // ------------------------------------------------------------------ drawing

    /** Draws the boxes, the highlighters and the ink, cut off at the edge of the page. Each frame: no allocation. */
    fun draw(canvas: Canvas) {
        if (!isOpen || blocks.isEmpty()) return
        val s = c.viewport.scale
        val left = c.toScreenX(slot, 0f)
        val top = c.toScreenY(slot, 0f)
        if (lifted && !clean) clean = !isInTiles()
        // by whole pixels: they are as sharp as ink of the page wherever they rest
        val px = round((if (lifted && clean) moved + offset else moved) * s)
        canvas.save()
        if (!slot.infinite) canvas.clipRect(left, top, c.toScreenX(slot, slot.entity.width), c.toScreenY(slot, slot.entity.height))
        if (lifted) {
            canvas.save()
            canvas.translate(left, top)
            canvas.scale(s, s)
            drawBoxes(canvas, s, px / s - moved)
            canvas.restore()
        }
        pageToScreen.setScale(s, s)
        pageToScreen.postTranslate(left, top)
        for (k in LAYERS.indices) {
            val layer = LAYERS[k]
            canvas.save()
            if (!(lifted && clean)) {
                area.set(union)
                if (c.renderer.cutToView(slot, area)) c.renderer.clipOutTiles(canvas, slot, layer, area, has)
            }
            val near = sharp
            if (near != null) {
                canvas.save()
                at.set(checkNotNull(near.region))
                pageToScreen.mapRect(at)
                at.offset(0f, px)
                canvas.clipOutRect(at)
                whole?.let { drawPictures(canvas, it, layer, px) }
                canvas.restore()
                drawPictures(canvas, near, layer, px)
            } else {
                whole?.let { drawPictures(canvas, it, layer, px) }
            }
            canvas.restore()
        }
        canvas.restore()
    }

    /** Whether a tile in view still shows them. */
    private fun isInTiles(): Boolean {
        seenInTile = false
        for (k in LAYERS.indices) {
            area.set(union)
            if (c.renderer.cutToView(slot, area)) c.renderer.clipOutTiles(NOWHERE, slot, LAYERS[k], area, look)
        }
        return seenInTile
    }

    /** Draws the pictures of a layer [px] further down on the screen than where they were made. */
    private fun drawPictures(canvas: Canvas, p: RoomPictures, layer: Int, px: Float) {
        val pictures = if (layer == TileGrid.LAYER_INK) p.ink else p.highlight
        for (i in pictures.indices) {
            val picture = pictures[i] ?: continue
            val alpha = alphas[i].value.coerceIn(0f, 1f)
            if (alpha <= 0f) continue
            val rect = p.rects[i]!!
            if (layer == TileGrid.LAYER_INK) {
                inkPaint.alpha = (alpha * 255f + 0.5f).toInt()
                drawPicture(canvas, picture, rect, p, px, inkPaint)
            } else {
                val down = px / c.viewport.scale
                painter.highlight(canvas, slot.ground, rect.left, rect.top + down, rect.right, rect.bottom + down, pageToScreen) { paint ->
                    val full = paint.alpha
                    paint.alpha = (full * alpha + 0.5f).toInt()
                    drawPicture(canvas, picture, rect, p, px, paint)
                    paint.alpha = full
                }
            }
        }
    }

    /**
     * Tiles lie on whole pixels of the screen, each stretched a little for that. A picture is drawn
     * the same way, tile by tile: nothing is seen of it when ink is lifted.
     */
    private fun drawPicture(canvas: Canvas, picture: Bitmap, rect: RectF, p: RoomPictures, px: Float, paint: Paint) {
        if (p.tile.isNaN()) {
            at.set(rect)
            pageToScreen.mapRect(at)
            at.offset(0f, px)
            canvas.drawBitmap(picture, null, at, paint)
            return
        }
        val left = (rect.left * p.scale).roundToInt()
        val top = (rect.top * p.scale).roundToInt()
        for (row in Math.floorDiv(top, TileGrid.TILE_PX)..Math.floorDiv(top + picture.height - 1, TileGrid.TILE_PX)) {
            for (col in Math.floorDiv(left, TileGrid.TILE_PX)..Math.floorDiv(left + picture.width - 1, TileGrid.TILE_PX)) {
                val x = left - col * TileGrid.TILE_PX
                val y = top - row * TileGrid.TILE_PX
                from.set(max(0, -x), max(0, -y), min(picture.width, TileGrid.TILE_PX - x), min(picture.height, TileGrid.TILE_PX - y))
                places.placeOf(slot, col, row, p.tile, tilePlace)
                val sx = tilePlace.width() / TileGrid.TILE_PX.toFloat()
                val sy = tilePlace.height() / TileGrid.TILE_PX.toFloat()
                at.set(
                    tilePlace.left + (x + from.left) * sx, tilePlace.top + (y + from.top) * sy + px,
                    tilePlace.left + (x + from.right) * sx, tilePlace.top + (y + from.bottom) * sy + px,
                )
                canvas.drawBitmap(picture, from, at, paint)
            }
        }
    }

    private fun drawBoxes(canvas: Canvas, s: Float, by: Float) {
        if (boxesOf !== slot.boxes) findBoxes()
        for (i in boxes.indices) {
            val item = boxes[i]
            val block = boxBlocks[i]
            val alpha = alphas[block].value.coerceIn(0f, 1f)
            if (alpha <= 0f) continue
            canvas.save()
            canvas.translate(0f, by + if (gone[block]) goneBy else 0f)
            c.boxPainter.draw(
                canvas, c.docId, item, s, if (item.element.dim) alpha * SelectionState.DIM_ALPHA else alpha,
                blocking = false, placeholderColor = c.colors.placeholder, ground = slot.ground,
            )
            canvas.restore()
        }
    }

    /** The page has other boxes than before: those of blocks that are gone are kept. */
    private fun findBoxes() {
        boxesOf = slot.boxes
        val items = ArrayList<BoxItem>()
        val of = ArrayList<Int>()
        for (i in boxes.indices) if (gone[boxBlocks[i]]) {
            items += boxes[i]
            of += boxBlocks[i]
        }
        for (item in slot.boxes) {
            val block = blocks.indices.firstOrNull { !gone[it] && item.id in blocks[it].ids } ?: continue
            items += item
            of += block
        }
        boxes = items
        boxBlocks = of.toIntArray()
    }

    companion object {
        /** Copies pages and draws pictures of them, one after the other. */
        @VisibleForTesting
        var worker: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

        /** Opacity of lines that would go to a new page. */
        const val PALE = 0.3f

        /** Pictures are made again when the tiles have this many times as many px, or they this many times as many as those. */
        private const val SOFT = 1.05f
        private const val SMALL = 2.5f
        private const val ALPHA_REST = 0.004f
        private const val ALPHA_REST_SPEED = 0.05f

        /** From the lowest to the highest. */
        private val LAYERS = intArrayOf(TileGrid.LAYER_HIGHLIGHT, TileGrid.LAYER_INK)
        private val NONE_GONE = BooleanArray(0)
        private val NO_IDS = LongArray(0)

        /** For looking at tiles where nothing is drawn. */
        private val NOWHERE = Canvas()

        /**
         * Lifts the blocks [from] (lower end and ids, from top to bottom) of the page [page] in [slot];
         * [lines] is how many lines of handwriting are among them. Null when it has none of them.
         * [onReady] says whether they can be pulled; until then they are seen where they were.
         */
        fun lift(
            c: CanvasEditorController, slot: PageSlot, page: EnginePage, from: List<Pair<Float, LongArray>>, lines: Int, onReady: (Boolean) -> Unit,
        ): RoomInk? {
            val ink = RoomInk(c, slot, page)
            if (!ink.select(from.flatMap { it.second.asList() }.toLongArray())) return null
            ink.prepare(from, lines, onReady)
            return ink
        }
    }
}
