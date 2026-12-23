package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.render.EnginePixels
import de.finnbusse.betternotes.feature.editor.render.GpuUploads
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkGround
import de.finnbusse.betternotes.feature.editor.render.RichText
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The current selection: engine state mirror, floating sprite (selected ink rendered once and
 * moved as a GPU matrix during transforms), handle interaction, commit, and image crop mode.
 */
internal class SelectionState(private val c: CanvasEditorController) {
    var slot: PageSlot? = null
        private set
    val bounds = FloatArray(4)
    var kinds = 0
        private set
    var count = 0
        private set
    var singleImageId = 0L
        private set
    var singleTextId = 0L
        private set

    /** Common colour of the selected strokes (null = none or mixed) and their mean width (pt). */
    private var strokeColor: Int? = null

    /** Whether the selected ink and text adapts to what lies under it. */
    var adaption = InkAdaption.NONE
        private set
    private var strokeWidth = 0f

    /** Transform of the drag in progress (page pt). */
    val live = Affine.identity()

    /**
     * The selection frame: the rect [frame] in frame space, placed on the page by [frameM]. It
     * starts as the axis-aligned [bounds]; committed moves and rotations update [frameM] and
     * committed scales update [frame], so a rotated selection keeps its rotated frame and handles.
     */
    val frame = FloatArray(4)
    val frameM = Affine.identity()
    private val frameInv = FloatArray(6)
    private val scaleLocal = Affine.identity()
    private val frameLive = FloatArray(6)
    private var keepFrame = false
    private var startCx = 0f
    private var startCy = 0f

    /** Transforms committed since [sprite] was rendered (so the old sprite stays in place until the new one is ready). */
    private val spriteXform = Affine.identity()
    private var sprite: Bitmap? = null
    private val spriteRect = RectF()
    private var spriteScale = 0f
    private var spriteGen = 0
    private var spriteBuffer: ByteBuffer? = null

    /** What the sprite was (or is being) rendered on: lifted ink looks like the ink in the tiles. */
    private var spriteGround = InkGround.NONE
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "bn-selection").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    var handle = SelectionGeometry.NONE
        private set
    var transforming = false
        private set
    private val startBounds = FloatArray(4)
    private var startX = 0f
    private var startY = 0f
    private var startAngle = 0f
    private val snapped = BooleanArray(1)
    private var lastSnapped = false
    private var textWidth = 0f

    // crop mode
    var cropping = false
        private set
    private var cropItem: BoxItem? = null
    private val cropRect = FloatArray(4)
    private val cropStart = FloatArray(4)
    private val fullRect = FloatArray(4)
    private val inverse = FloatArray(6)

    private val d = FloatArray(4)
    private val tmp = FloatArray(8)
    private val tmp6 = FloatArray(6)
    private val matrix = Matrix()
    private val m9 = FloatArray(9)
    private val rectF = RectF()
    private val path = Path()
    private val spritePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    // ------------------------------------------------------------------ engine state

    /** Element ids of the selection as last read from the engine. */
    private var ids = LongArray(0)

    /** Changes whenever the engine's selection or its content may have changed (main thread). */
    var revision = 0
        private set

    /**
     * Another controller changed [ps] (same document in another window): keeps the selection when
     * the engine still holds exactly it (re-reading its bounds), forgets it otherwise.
     */
    fun verify(ps: PageSlot) {
        val ep = ps.engine ?: return reset()
        val now = c.engineCall { NativeEngine.selectionIds(ep.handle) } ?: LongArray(0)
        if (now.sortedArray().contentEquals(ids.sortedArray()) && now.isNotEmpty()) {
            keepFrame = true
            refresh(ps, announce = false)
        } else {
            reset()
        }
    }

    /** Re-reads the engine selection of [ps] (after select*, paste, duplicate, commits). */
    fun refresh(ps: PageSlot, announce: Boolean = true) {
        revision++
        val ep = ps.engine ?: return reset()
        // page text is part of the page: never selected, moved or lassoed with the ink on it
        val all = c.engineCall { NativeEngine.selectionIds(ep.handle) } ?: LongArray(0)
        val kept = c.pageText.excludeFromSelection(ps, all)
        if (kept.size != all.size) {
            val dd = FloatArray(4)
            if (kept.isEmpty()) c.engineCall { NativeEngine.selectionClear(ep.handle, dd) } else c.engineCall { NativeEngine.selectIds(ep.handle, kept, dd) }
            c.refreshBoxes(ps, force = true)
        }
        val k = c.engineCall { NativeEngine.selectionBounds(ep.handle, bounds) } ?: 0
        if (k == 0) {
            reset()
            return
        }
        if (slot != null && slot !== ps) clear()
        slot = ps
        kinds = k
        val ids = c.engineCall { NativeEngine.selectionIds(ep.handle) } ?: LongArray(0)
        val sameElements = keepFrame && slot === ps && ids.sortedArray().contentEquals(this.ids.sortedArray())
        keepFrame = false
        if (!sameElements || Affine.isIdentity(frameM)) {
            bounds.copyInto(frame)
            Affine.identity(frameM)
        }
        this.ids = ids
        count = ids.size
        val style = FloatArray(1)
        val argb = c.engineCall { NativeEngine.selectionStrokeStyle(ep.handle, style) } ?: 0
        strokeColor = argb.takeIf { it != 0 }
        strokeWidth = style[0]
        c.setSelectionFlag(ps, true)
        c.refreshBoxes(ps, force = true)
        readColors(ps, ep)
        singleImageId = 0L
        singleTextId = 0L
        if (ids.size == 1) {
            val item = ps.boxes.firstOrNull { it.id == ids[0] }
            if (item?.image != null) singleImageId = item.id
            if (item?.text != null) singleTextId = item.id
        }
        // selected strokes disappear from the tiles (RENDER_SKIP_SELECTED); the sprite covers them meanwhile
        c.tiles.invalidate(ps.slot, bounds[0] - 2f, bounds[1] - 2f, bounds[2] + 2f, bounds[3] + 2f)
        requestSprite()
        publish()
        c.invalidate()
        if (announce) SharedPages.publish(SharedPages.Change(ps.id, null, c))
    }

    /** Reads the common colour of selected text and whether anything selected adapts to its ground. */
    private fun readColors(ps: PageSlot, ep: EnginePage) {
        val ink = c.engineCall { NativeEngine.selectionInk(ep.handle) } ?: 0
        var adapts = ink and NativeEngine.INK_ADAPTS != 0
        var exact = ink and NativeEngine.INK_EXACT != 0
        val texts = if (kinds and NativeEngine.KIND_TEXT == 0) emptyList() else ps.boxes.mapNotNull { if (it.element.sel) it.text else null }
        for (t in texts) {
            if (!InkContrast.isNeutral(t.color) && t.spans.none { s -> s.color?.let { InkContrast.isNeutral(it) } == true }) continue
            if (t.exactColor) exact = true else adapts = true
        }
        adaption = when {
            adapts -> InkAdaption.AUTOMATIC
            exact -> InkAdaption.EXACT
            else -> InkAdaption.NONE
        }
        if (kinds == NativeEngine.KIND_TEXT) strokeColor = texts.map { it.color }.distinct().singleOrNull()
    }

    /** Clears the engine selection and the local state. */
    fun clear() {
        val ps = slot ?: return
        if (cropping) finishCrop(false)
        ps.engine?.let { ep ->
            if (c.engineCall { NativeEngine.selectionClear(ep.handle, d) } == true && c.isDirty(d)) {
                c.tiles.invalidate(ps.slot, d[0] - 1f, d[1] - 1f, d[2] + 1f, d[3] + 1f)
            }
        }
        reset()
        c.refreshBoxes(ps, force = true)
        SharedPages.publish(SharedPages.Change(ps.id, null, c))
    }

    /** Forgets the selection without touching the engine (it was already cleared there). */
    fun reset() {
        revision++
        val ps = slot
        if (ps != null) {
            c.setSelectionFlag(ps, false)
            // tiles rendered without the selected strokes must show them again
            c.tiles.invalidate(ps.slot, bounds[0] - 2f, bounds[1] - 2f, bounds[2] + 2f, bounds[3] + 2f)
            c.refreshBoxes(ps, force = true)
        }
        slot = null
        ids = LongArray(0)
        Affine.identity(frameM)
        keepFrame = false
        strokeColor = null
        adaption = InkAdaption.NONE
        strokeWidth = 0f
        kinds = 0
        count = 0
        singleImageId = 0L
        singleTextId = 0L
        sprite = null
        spriteGen++
        Affine.identity(live)
        Affine.identity(spriteXform)
        transforming = false
        handle = SelectionGeometry.NONE
        cropping = false
        cropItem = null
        c.publishSelection(null)
        c.invalidate()
    }

    /** What lies under the selection is being looked at: what is there keeps its look for that moment. */
    private fun groundHeld(ps: PageSlot) = ps.groundHeld.any { it.left < bounds[2] && it.right > bounds[0] && it.top < bounds[3] && it.bottom > bounds[1] }

    private fun requestSprite() {
        val ps = slot ?: return
        if (groundHeld(ps)) {
            spriteGround = InkGround.NONE // [draw] asks again
            return
        }
        val ground = ps.ground
        spriteGround = ground
        val ep = ps.engine ?: return
        if (kinds and (NativeEngine.KIND_STROKE or NativeEngine.KIND_HIGHLIGHT) == 0) {
            sprite = null
            Affine.identity(spriteXform)
            return
        }
        val gen = ++spriteGen
        val l = bounds[0] - 2f
        val t = bounds[1] - 2f
        val r = bounds[2] + 2f
        val b = bounds[3] + 2f
        val scale = min(c.viewport.scale, MAX_SPRITE_PX / max(r - l, b - t))
        val w = ceil((r - l) * scale).toInt().coerceIn(1, MAX_SPRITE_PX.toInt())
        val h = ceil((b - t) * scale).toInt().coerceIn(1, MAX_SPRITE_PX.toInt())
        val handleValue = ep.handle
        executor.execute {
            val need = w * h * 4
            val buf = spriteBuffer?.takeIf { it.capacity() >= need } ?: ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder()).also { spriteBuffer = it }
            buf.clear()
            val drawn = try {
                NativeEngine.renderSelectionOver(handleValue, l, t, scale, w, h, buf, ground.flags, ground.native)
            } catch (e: IllegalStateException) {
                0
            } catch (e: LinkageError) {
                0
            }
            val bmp = if (drawn != 0) {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { EnginePixels.copy(buf, it); GpuUploads.shared.upload(it) }
            } else {
                null
            }
            main.post {
                if (gen != spriteGen || slot !== ps) return@post
                sprite = bmp
                spriteRect.set(l, t, r, b)
                spriteScale = scale
                Affine.identity(spriteXform)
                c.host?.invalidateOverlay()
            }
        }
    }

    /** Zoom settled: re-render the sprite when its resolution no longer fits. */
    fun onViewportSettled() {
        if (slot == null || transforming || sprite == null) return
        val ratio = c.viewport.scale / max(spriteScale, 1e-3f)
        if (ratio > 1.3f && spriteScale < MAX_SPRITE_PX / max(spriteRect.width(), spriteRect.height()) * 0.99f) requestSprite()
    }

    // ------------------------------------------------------------------ publishing

    fun publish() {
        val ps = slot ?: return c.publishSelection(null)
        Affine.concat(live, frameM, frameLive)
        Affine.mapBounds(frameLive, displayLeft(), frame[1], displayRight(), frame[3], d)
        val l = c.toScreenX(ps, d[0])
        val t = c.toScreenY(ps, d[1])
        val r = c.toScreenX(ps, d[2])
        val b = c.toScreenY(ps, d[3])
        c.publishSelection(
            SelectionInfo(
                pageId = ps.id,
                count = count,
                kinds = kinds,
                bounds = Rect(l, t, r, b),
                transforming = transforming,
                singleImageId = singleImageId,
                singleTextId = singleTextId,
                strokeColor = strokeColor,
                strokeWidth = strokeWidth,
                adaption = adaption,
            ),
        )
    }

    /** Right edge shown while a text box width is dragged. */
    private fun displayRight(): Float = if (transforming && textWidth > 0f && handle == SelectionGeometry.RIGHT) frame[0] + textWidth else frame[2]
    private fun displayLeft(): Float = if (transforming && textWidth > 0f && handle == SelectionGeometry.LEFT) frame[2] - textWidth else frame[0]

    // ------------------------------------------------------------------ interaction

    private val handleRadius get() = 22f * c.density
    private val rotateOffset get() = 30f * c.density

    /** Handle under the screen point, [SelectionGeometry.BODY] inside, or NONE. */
    fun hit(sx: Float, sy: Float): Int {
        val ps = slot ?: return SelectionGeometry.NONE
        if (cropping) return hitCrop(ps, sx, sy)
        // hit-test in the (possibly rotated) frame space, scaled to screen px
        if (!Affine.invert(frameM, frameInv)) return SelectionGeometry.NONE
        val k = c.viewport.scale * Affine.meanScale(frameM)
        val px = c.toPageX(ps, sx)
        val py = c.toPageY(ps, sy)
        val x = Affine.mapX(frameInv, px, py) * k
        val y = Affine.mapY(frameInv, px, py) * k
        val l = frame[0] * k
        val t = frame[1] * k
        val r = frame[2] * k
        val b = frame[3] * k
        val big = r - l > handleRadius * 3 && b - t > handleRadius * 3
        val textBox = singleTextId != 0L
        val h = SelectionGeometry.hit(x, y, l, t, r, b, handleRadius, rotateOffset, big || textBox, true, 10f * c.density)
        if (textBox && (h == SelectionGeometry.TOP || h == SelectionGeometry.BOTTOM)) return SelectionGeometry.BODY
        return h
    }

    fun beginDrag(h: Int, sx: Float, sy: Float) {
        val ps = slot ?: return
        handle = h
        transforming = true
        startX = c.toPageX(ps, sx)
        startY = c.toPageY(ps, sy)
        frame.copyInto(startBounds)
        startCx = Affine.mapX(frameM, (frame[0] + frame[2]) / 2f, (frame[1] + frame[3]) / 2f)
        startCy = Affine.mapY(frameM, (frame[0] + frame[2]) / 2f, (frame[1] + frame[3]) / 2f)
        textWidth = 0f
        Affine.identity(live)
        if (cropping) {
            cropRect.copyInto(cropStart)
            return
        }
        if (h == SelectionGeometry.ROTATE) {
            startAngle = SelectionGeometry.angleOf(startCx, startCy, startX, startY)
            lastSnapped = true
        }
        c.setDrawing(true)
        publish()
    }

    fun drag(sx: Float, sy: Float) {
        val ps = slot ?: return
        if (!transforming) return
        val px = c.toPageX(ps, sx)
        val py = c.toPageY(ps, sy)
        if (cropping) {
            dragCrop(px, py)
            c.host?.invalidateOverlay()
            return
        }
        when {
            handle == SelectionGeometry.BODY -> Affine.translate(px - startX, py - startY, live)
            handle == SelectionGeometry.ROTATE -> {
                val angle = SelectionGeometry.rotationAngle(startCx, startCy, startAngle, px, py, SNAP_DEG, snapped)
                Affine.rotate(angle, startCx, startCy, live)
                if (snapped[0] && !lastSnapped) c.haptic()
                lastSnapped = snapped[0]
            }
            singleTextId != 0L && (handle == SelectionGeometry.LEFT || handle == SelectionGeometry.RIGHT) -> {
                // the width is measured in frame space: after a committed move or rotation the
                // frame keeps its old page rect and frameM carries the offset
                Affine.invert(frameM, frameInv)
                val lx = Affine.mapX(frameInv, px, py)
                textWidth = if (handle == SelectionGeometry.RIGHT) max(MIN_TEXT_WIDTH, lx - startBounds[0]) else max(MIN_TEXT_WIDTH, startBounds[2] - lx)
            }
            else -> {
                // scale along the frame's own axes: live = frameM ∘ scale ∘ frameM⁻¹
                Affine.invert(frameM, frameInv)
                val lx = Affine.mapX(frameInv, px, py)
                val ly = Affine.mapY(frameInv, px, py)
                SelectionGeometry.scaleMatrix(handle, startBounds, lx, ly, MIN_SIZE / Affine.meanScale(frameM).coerceAtLeast(1e-3f), scaleLocal)
                Affine.concat(frameM, scaleLocal, live)
                Affine.concat(live, frameInv, live)
            }
        }
        publish()
        c.host?.invalidateOverlay()
    }

    fun endDrag(cancelled: Boolean) {
        val ps = slot
        val wasTransforming = transforming
        transforming = false
        c.setDrawing(false)
        if (ps == null || !wasTransforming) return
        if (cropping) return
        val ep = ps.engine
        if (cancelled || ep == null) {
            Affine.identity(live)
            textWidth = 0f
            publish()
            c.invalidate()
            return
        }
        if (singleTextId != 0L && textWidth > 0f) {
            commitTextWidth(ps)
            textWidth = 0f
            return
        }
        if (!Affine.isIdentity(live)) {
            val committed = live.copyOf()
            val ok = c.engineCall { NativeEngine.selectionTransform(ep.handle, committed, d) } ?: false
            if (ok) {
                Affine.concat(committed, spriteXform, spriteXform)
                Affine.identity(live)
                if (handle == SelectionGeometry.BODY || handle == SelectionGeometry.ROTATE) {
                    Affine.concat(committed, frameM, frameM)
                } else {
                    Affine.mapBounds(scaleLocal, frame[0], frame[1], frame[2], frame[3], frame)
                }
                keepFrame = true
                c.applied(ps, d, 1)
                // re-read bounds; keep the moved sprite until the new one is rendered
                val keepXform = spriteXform.copyOf()
                val keepSprite = sprite
                val keepRect = RectF(spriteRect)
                refresh(ps)
                if (sprite == null && keepSprite != null) {
                    sprite = keepSprite
                    spriteRect.set(keepRect)
                    keepXform.copyInto(spriteXform)
                }
                return
            }
        }
        Affine.identity(live)
        publish()
        c.invalidate()
    }

    private fun commitTextWidth(ps: PageSlot) {
        val ep = ps.engine ?: return
        val item = ps.boxes.firstOrNull { it.id == singleTextId } ?: return
        val payload = item.text ?: return
        val scaleX = Affine.scaleX(item.m).coerceAtLeast(1e-3f)
        val newW = textWidth / scaleX
        val layout = RichText.layout(RichText.toSpannable(payload), payload, newW)
        val newH = max(RichText.measuredHeight(layout, payload), payload.fontSize + 2 * payload.padding)
        val m = item.m.copyOf()
        if (handle == SelectionGeometry.LEFT) {
            Affine.concat(m, Affine.translate(item.element.w - newW, 0f, tmp6), m)
        }
        val ok = c.engineCall { NativeEngine.elementSetBox(ep.handle, item.id, newW, newH, m) } ?: false
        if (ok) {
            d[0] = min(bounds[0], bounds[2] - textWidth) - 2f
            d[1] = bounds[1] - 2f
            d[2] = max(bounds[2], bounds[0] + textWidth) + 2f
            d[3] = max(bounds[3], bounds[1] + newH * scaleX) + 2f
            c.applied(ps, d, 1)
            refresh(ps)
        }
    }

    // ------------------------------------------------------------------ crop mode

    fun startCrop(): Boolean {
        val ps = slot ?: return false
        if (singleImageId == 0L) return false
        val item = ps.boxes.firstOrNull { it.id == singleImageId } ?: return false
        val p = item.image ?: return false
        if (p.isBuiltInSticker) return false
        cropItem = item
        cropping = true
        cropRect[0] = 0f; cropRect[1] = 0f; cropRect[2] = item.element.w; cropRect[3] = item.element.h
        SelectionGeometry.fullImageRect(cropOf(p), item.element.w, item.element.h, fullRect)
        Affine.invert(item.m, inverse)
        c.invalidate()
        return true
    }

    private fun cropOf(p: ImagePayload): FloatArray = floatArrayOf(
        p.crop.getOrElse(0) { 0f }, p.crop.getOrElse(1) { 0f }, p.crop.getOrElse(2) { 1f }, p.crop.getOrElse(3) { 1f },
    )

    private fun hitCrop(ps: PageSlot, sx: Float, sy: Float): Int {
        val px = c.toPageX(ps, sx)
        val py = c.toPageY(ps, sy)
        val lx = Affine.mapX(inverse, px, py)
        val ly = Affine.mapY(inverse, px, py)
        val item = cropItem ?: return SelectionGeometry.NONE
        val unit = c.viewport.scale * Affine.meanScale(item.m)
        val h = SelectionGeometry.hit(lx, ly, cropRect[0], cropRect[1], cropRect[2], cropRect[3], handleRadius / unit, 0f, true, false, 0f)
        return if (h == SelectionGeometry.NONE) SelectionGeometry.BODY else h
    }

    private fun dragCrop(px: Float, py: Float) {
        val lx = Affine.mapX(inverse, px, py)
        val ly = Affine.mapY(inverse, px, py)
        val sx = Affine.mapX(inverse, startX, startY)
        val sy = Affine.mapY(inverse, startX, startY)
        val dx = lx - sx
        val dy = ly - sy
        val minSize = 8f
        cropStart.copyInto(cropRect)
        when (handle) {
            SelectionGeometry.BODY -> {
                val w = cropStart[2] - cropStart[0]
                val h = cropStart[3] - cropStart[1]
                val nl = (cropStart[0] + dx).coerceIn(fullRect[0], fullRect[2] - w)
                val nt = (cropStart[1] + dy).coerceIn(fullRect[1], fullRect[3] - h)
                cropRect[0] = nl; cropRect[1] = nt; cropRect[2] = nl + w; cropRect[3] = nt + h
            }
            else -> {
                if (handle == SelectionGeometry.TOP_LEFT || handle == SelectionGeometry.BOTTOM_LEFT || handle == SelectionGeometry.LEFT) {
                    cropRect[0] = (cropStart[0] + dx).coerceIn(fullRect[0], cropRect[2] - minSize)
                }
                if (handle == SelectionGeometry.TOP_RIGHT || handle == SelectionGeometry.BOTTOM_RIGHT || handle == SelectionGeometry.RIGHT) {
                    cropRect[2] = (cropStart[2] + dx).coerceIn(cropRect[0] + minSize, fullRect[2])
                }
                if (handle == SelectionGeometry.TOP_LEFT || handle == SelectionGeometry.TOP_RIGHT || handle == SelectionGeometry.TOP) {
                    cropRect[1] = (cropStart[1] + dy).coerceIn(fullRect[1], cropRect[3] - minSize)
                }
                if (handle == SelectionGeometry.BOTTOM_LEFT || handle == SelectionGeometry.BOTTOM_RIGHT || handle == SelectionGeometry.BOTTOM) {
                    cropRect[3] = (cropStart[3] + dy).coerceIn(cropRect[1] + minSize, fullRect[3])
                }
            }
        }
    }

    fun finishCrop(apply: Boolean) {
        val ps = slot
        val item = cropItem
        cropping = false
        cropItem = null
        transforming = false
        if (!apply || ps == null || item == null) {
            c.invalidate()
            return
        }
        val ep = ps.engine ?: return
        val p = item.image ?: return
        val newCrop = FloatArray(4)
        if (!SelectionGeometry.cropFractions(cropOf(p), item.element.w, item.element.h, cropRect, newCrop)) return
        val newW = cropRect[2] - cropRect[0]
        val newH = cropRect[3] - cropRect[1]
        val m = Affine.concat(item.m, Affine.translate(cropRect[0], cropRect[1], tmp6), FloatArray(6))
        var steps = 0
        val payload = ElementJson.encodeToString(ImagePayload.serializer(), p.copy(crop = newCrop.toList()))
        if (c.engineCall { NativeEngine.elementSetPayload(ep.handle, item.id, payload) } == true) steps++
        if (c.engineCall { NativeEngine.elementSetBox(ep.handle, item.id, newW, newH, m) } == true) steps++
        if (steps > 0) {
            item.bounds.copyInto(d)
            c.unionInto(d, FloatArray(4).also { Affine.mapBounds(m, 0f, 0f, newW, newH, it) })
            c.applied(ps, d, steps)
            refresh(ps)
        }
    }

    // ------------------------------------------------------------------ drawing (overlay, screen px)

    fun draw(canvas: Canvas) {
        val ps = slot ?: return
        val vp = c.viewport
        val s = vp.scale
        canvas.save()
        canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
        canvas.scale(s, s)
        if (cropping) {
            drawCrop(canvas, ps, s)
            canvas.restore()
            return
        }
        Affine.toMatrix(live, matrix, m9)
        canvas.concat(matrix)
        // what lies under the selection changed (it was dropped on an image, the paper is another
        // one): its ink is shown for that; while it is dragged it keeps the look it was lifted with
        if (ps.ground !== spriteGround && !transforming && !groundHeld(ps)) requestSprite()
        sprite?.let { bmp ->
            canvas.save()
            Affine.toMatrix(spriteXform, matrix, m9)
            canvas.concat(matrix)
            canvas.drawBitmap(bmp, null, spriteRect, spritePaint)
            canvas.restore()
        }
        for (item in ps.boxes) {
            if (!item.element.sel || item.id == c.textEditor.editingId) continue
            c.boxPainter.draw(canvas, c.docId, item, s, if (item.element.dim) DIM_ALPHA else 1f, blocking = false, placeholderColor = c.colors.placeholder, ground = ps.ground)
        }
        canvas.restore()
        drawChrome(canvas, ps)
    }

    private fun drawChrome(canvas: Canvas, ps: PageSlot) {
        val dp = c.density
        val l = displayLeft()
        val r = displayRight()
        Affine.concat(live, frameM, frameLive)
        Affine.mapCorners(frameLive, l, frame[1], r, frame[3], tmp)
        for (i in 0 until 4) {
            tmp[2 * i] = c.toScreenX(ps, tmp[2 * i])
            tmp[2 * i + 1] = c.toScreenY(ps, tmp[2 * i + 1])
        }
        line.color = c.colors.ink
        line.strokeWidth = 1.25f * dp
        path.rewind()
        path.moveTo(tmp[0], tmp[1]); path.lineTo(tmp[2], tmp[3]); path.lineTo(tmp[4], tmp[5]); path.lineTo(tmp[6], tmp[7]); path.close()
        canvas.drawPath(path, line)
        if (transforming && handle == SelectionGeometry.BODY) return
        val big = kotlin.math.hypot(tmp[2] - tmp[0], tmp[3] - tmp[1]) > handleRadius * 3 && kotlin.math.hypot(tmp[6] - tmp[0], tmp[7] - tmp[1]) > handleRadius * 3
        val textBox = singleTextId != 0L
        for (i in 0 until 4) handleDot(canvas, tmp[2 * i], tmp[2 * i + 1])
        if (big || textBox) {
            for (i in 0 until 4) {
                val j = (i + 1) % 4
                // text boxes only get side handles (wrap width)
                if (textBox && (i == 0 || i == 2)) continue
                handleDot(canvas, (tmp[2 * i] + tmp[2 * j]) / 2f, (tmp[2 * i + 1] + tmp[2 * j + 1]) / 2f)
            }
        }
        // rotate handle above the top edge midpoint, along the edge normal
        val mx = (tmp[0] + tmp[2]) / 2f
        val my = (tmp[1] + tmp[3]) / 2f
        val ex = tmp[2] - tmp[0]
        val ey = tmp[3] - tmp[1]
        val len = max(1e-3f, kotlin.math.hypot(ex, ey))
        val nx = ey / len
        val ny = -ex / len
        val rx = mx + nx * rotateOffset
        val ry = my + ny * rotateOffset
        canvas.drawLine(mx, my, rx, ry, line)
        handleDot(canvas, rx, ry)
    }

    private fun handleDot(canvas: Canvas, x: Float, y: Float) {
        val dp = c.density
        fill.color = c.colors.handleFill
        canvas.drawCircle(x, y, 5.5f * dp, fill)
        line.color = c.colors.ink
        line.strokeWidth = 1.5f * dp
        canvas.drawCircle(x, y, 5.5f * dp, line)
    }

    private fun drawCrop(canvas: Canvas, ps: PageSlot, s: Float) {
        val item = cropItem ?: return
        // ghost of the whole image, the kept part on top
        rectF.set(fullRect[0], fullRect[1], fullRect[2], fullRect[3])
        c.boxPainter.drawUncropped(canvas, c.docId, item, rectF, s, 0.35f)
        canvas.save()
        canvas.concat(item.matrix)
        canvas.clipRect(cropRect[0], cropRect[1], cropRect[2], cropRect[3])
        Affine.toMatrix(inverse, matrix, m9)
        canvas.concat(matrix)
        c.boxPainter.drawUncropped(canvas, c.docId, item, rectF, s, 1f)
        canvas.restore()
        // frame + handles in screen space
        val m = item.m
        Affine.mapCorners(m, cropRect[0], cropRect[1], cropRect[2], cropRect[3], tmp)
        canvas.save()
        canvas.scale(1f / s, 1f / s)
        for (i in 0 until 4) { tmp[2 * i] *= s; tmp[2 * i + 1] *= s }
        line.color = c.colors.ink
        line.strokeWidth = 1.5f * c.density
        path.rewind()
        path.moveTo(tmp[0], tmp[1]); path.lineTo(tmp[2], tmp[3]); path.lineTo(tmp[4], tmp[5]); path.lineTo(tmp[6], tmp[7]); path.close()
        canvas.drawPath(path, line)
        for (i in 0 until 4) {
            handleDot(canvas, tmp[2 * i], tmp[2 * i + 1])
            val j = (i + 1) % 4
            handleDot(canvas, (tmp[2 * i] + tmp[2 * j]) / 2f, (tmp[2 * i + 1] + tmp[2 * j + 1]) / 2f)
        }
        canvas.restore()
    }

    fun shutdown() = executor.shutdownNow()

    companion object {
        const val MAX_SPRITE_PX = 2048f
        const val SNAP_DEG = 4f
        const val MIN_SIZE = 4f
        const val MIN_TEXT_WIDTH = 24f
        const val DIM_ALPHA = 0.25f
    }
}
