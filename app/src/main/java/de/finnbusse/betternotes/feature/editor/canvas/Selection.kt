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
import de.finnbusse.betternotes.feature.editor.canvas.SelectionLooks.Companion.isLike
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.GroundBands
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkGround
import de.finnbusse.betternotes.feature.editor.render.RichText
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

    /** Something of what is selected is drawn in the tiles. */
    private val hasInk: Boolean get() = kinds and (NativeEngine.KIND_STROKE or NativeEngine.KIND_HIGHLIGHT) != 0

    /** Common colour of the selected strokes (null = none or mixed) and their mean width (pt). */
    private var strokeColor: Int? = null

    /** Whether the selected ink and text adapts to what lies under it. */
    var adaption = InkAdaption.NONE
        private set
    private var strokeWidth = 0f

    /** Transform of the drag in progress (page pt). */
    val live = Affine.identity()

    /** What was let go is on its way to where it lies. */
    private val glide = Glide()
    private val shown = FloatArray(6)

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

    /**
     * The selected ink above the page; a new picture takes the place of the old one when it is ready.
     * As long as there is none the tiles show the ink, and it is [lifted] with the first one. Only ink
     * that has just come (a copy) is lifted from the start: nobody has seen it in the tiles.
     */
    private var sprite: LiftedInk? = null
    private var lifted = false

    /** Ink that is not selected any more and has not come to all of its tiles yet. */
    private val leaving = ArrayList<LiftedInk>()
    private var spriteGen = 0
    private var spritesAtWork = 0
    private var spriteBuffer: ByteBuffer? = null

    /** The first state of the page with this selection, and the revision that changed what is selected (0: none did). */
    private var since = 0L
    private var changed = 0L

    /** What the sprite was (or is being) rendered on: lifted ink looks like the ink in the tiles. */
    private var spriteGround = InkGround.NONE

    /** How it looks while it is pulled over another page, and the pictures for that which are being made. */
    private val looks = SelectionLooks({ c.motionAllowed() }, ::requestLook)
    private var comes: Future<LiftedInk?>? = null

    /** What the page it is pulled over looks like; null over its own one. */
    private var over: InkGround? = null
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "bn-selection").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    var handle = SelectionGeometry.NONE
        private set
    var transforming = false
        private set
    private val startBounds = FloatArray(4)
    private var startX = 0f
    private var startY = 0f

    /** From the pointer to the handle it holds (page pt): a handle keeps its place under the finger. */
    private var gripX = 0f
    private var gripY = 0f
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

    /** The handles of the figure that is selected alone. */
    val corners = ShapeHandles(c)
    private val wetInk by lazy { WetInkPainter(c) }

    private val d = FloatArray(4)
    private val tmp = FloatArray(8)
    private val tmp6 = FloatArray(6)

    /** The turning handle (px), and the direction that leads out of the frame to it; see [placeFrame]. */
    private var turnX = 0f
    private var turnY = 0f
    private var outX = 0f
    private var outY = 0f
    private var cornersPx = FloatArray(0)
    private val toLine = FloatArray(6)

    /** Where the hand that pulls was last, px. */
    private var handX = 0f
    private var handY = 0f
    private val rest = HandRest(c) { if (transforming) dragTo(handX, handY) }
    private val matrix = Matrix()
    private val m9 = FloatArray(9)
    private val rectF = RectF()
    private val area = RectF()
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

    /**
     * Re-reads the engine selection of [ps] (after select*, paste, duplicate, commits). [changed]: what
     * is selected may look different from what the tiles show. [new]: nothing has shown it yet, or the
     * tiles have been without it since the state [from] of the page.
     */
    fun refresh(ps: PageSlot, announce: Boolean = true, changed: Boolean = true, new: Boolean = false, from: Long? = null) {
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
        if (slot != null && slot !== ps) clear()
        val ids = c.engineCall { NativeEngine.selectionIds(ep.handle) } ?: LongArray(0)
        val same = ids.sortedArray().contentEquals(this.ids.sortedArray())
        if (!same) leave()
        val k = c.engineCall { NativeEngine.selectionBounds(ep.handle, bounds) } ?: 0
        if (k == 0) {
            reset()
            return
        }
        slot = ps
        kinds = k
        val sameElements = keepFrame && same
        keepFrame = false
        if (!same) {
            since = from ?: c.engineCall { NativeEngine.pageBoxesRevision(ep.handle) } ?: 0L
            this.changed = 0L
            lifted = new && hasInk
            c.skipSelected(ps, lifted)
        }
        if (changed) this.changed = c.engineCall { NativeEngine.pageRevision(ep.handle) } ?: 0L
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
        c.refreshBoxes(ps, force = true)
        readColors(ps, ep)
        singleImageId = 0L
        singleTextId = 0L
        if (ids.size == 1) {
            val item = ps.boxes.firstOrNull { it.id == ids[0] }
            if (item?.image != null) singleImageId = item.id
            if (item?.text != null) singleTextId = item.id
        }
        corners.read(ps, if (ids.size == 1 && hasInk) ids[0] else 0L)
        requestSprite()
        if (changed) looks.renew()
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

    // ------------------------------------------------------------------ to another page and back

    /** How it looks now, for whoever shows it on its way to another page. */
    fun picture(): SelectionPicture? {
        val ps = slot ?: return null
        val ep = ps.engine ?: return null
        val boxes = ps.boxes.filter { it.element.sel }
        val ink = sprite?.let { if (it.shape == null) it.on(ps, ep, since, changed) else pictureNow(ps, ep) }
        // it is let go in the moment it comes over that page: so short a while one can wait for it
        val look = looks.last { ground -> comes?.get()?.let { SelectionLook(ground, it) } }
        return SelectionPicture(c, ps, ids, ink, boxes, ps.ground, look, frame.copyOf(), frameM.copyOf(), corners.places, since.takeIf { lifted })
    }

    /** The picture of a shape that has been changed a moment ago, and is wanted elsewhere already. */
    private fun pictureNow(ps: PageSlot, ep: EnginePage): LiftedInk? {
        val rect = RectF(bounds[0] - 2f, bounds[1] - 2f, bounds[2] + 2f, bounds[3] + 2f)
        val scale = spriteScale(rect)
        val marks = kinds and NativeEngine.KIND_HIGHLIGHT != 0
        val picture = executor.submit<Bitmap?> {
            renderSprite(ep, rect, scale, ps.ground, if (marks) NativeEngine.RENDER_ONLY_HIGHLIGHT else NativeEngine.RENDER_ONLY_INK)
        }.get() ?: return null
        return LiftedInk(ps, ep, picture.takeIf { marks }, picture.takeIf { !marks }, rect, scale, since, changed)
    }

    /**
     * What is selected goes elsewhere: this canvas has no selection any more, but the page keeps it, and
     * is drawn without it until whoever took it ([picture]) says that it shows there again.
     */
    fun handOver() {
        revision++
        lifted = false
        sprite = null
        forget()
    }

    /** It lies on its page as before, but is selected in the other half of the window from now on. */
    fun giveAway() {
        val ps = slot ?: return
        val ep = ps.engine ?: return reset()
        revision++
        if (lifted) {
            lifted = false
            sprite?.let { leaving += it.on(ps, ep, since, c.engineCall { NativeEngine.pageRevision(ep.handle) } ?: 0L) }
            sprite = null
            c.skipSelected(ps, false)
            invalidateSelected(ps)
        }
        forget()
    }

    /**
     * The elements [ids] of the page [ps], which look like [picture] moved by [m], are selected from now
     * on, and [way] is what is left of their way to there. [since] is the first state of the page with
     * them selected if the tiles have been drawn without them since then, null if the tiles show them.
     * [isBack]: it is the page they came from.
     */
    fun take(ps: PageSlot, ids: LongArray, picture: SelectionPicture, m: FloatArray, way: Glide, since: Long?, isBack: Boolean = false) {
        val ep = ps.engine ?: return
        if (slot != null) clear()
        var from = since
        val now = c.engineCall { NativeEngine.selectionIds(ep.handle) } ?: LongArray(0)
        if (!now.sortedArray().contentEquals(ids.sortedArray())) {
            // something else was selected there meanwhile
            from = null
            c.engineCall { NativeEngine.selectIds(ep.handle, ids, d) }
        }
        if (since != null && from == null) {
            c.skipSelected(ps, false)
            c.tiles.invalidate(ps.slot, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        }
        refresh(ps, new = from != null, from = from)
        if (slot !== ps) {
            // they are not there any more
            c.skipSelected(ps, false)
            return c.invalidate()
        }
        picture.frame.copyInto(frame)
        Affine.concat(m, picture.frameM, frameM)
        val look = picture.look
        ((if (isBack) null else look?.ink) ?: picture.sprite)?.on(ps, ep, this.since, changed)?.let {
            Affine.concat(m, it.place, it.place)
            lift(it)
        }
        if (isBack && look != null) looks.comeHomeFrom(look)
        glide.follow(way)
        publish()
        redraw()
    }

    private fun redraw() {
        if (glide.isRunning || looks.isTurning) c.requestFrame()
        c.host?.invalidateOverlay()
    }

    /** What is selected lies at its place, and is shown at [off] of that first. */
    private fun glideFrom(off: FloatArray) {
        glide.begin(off, c.viewport.scale, c.motionAllowed())
        redraw()
    }

    /** The pages went on under what hangs on the finger. */
    fun moved() = redraw()

    /** What hangs on the finger is over the page [page] now, or (null) over none: it looks as it will there. */
    fun isOver(page: PageSlot?) {
        val ps = slot ?: return
        val ground = page?.takeIf { it !== ps }?.ground
        if (ground === over) return
        over = ground
        looks.turnTo(ground?.takeUnless { looksRightOn(it, ps) }?.let { InkGround(it.overall, null, it.adapts) })
        redraw()
    }

    private fun looksAsAtHome() {
        over = null
        looks.rest()
    }

    /** Whether it looks on plain paper like that of [other] as it does on its page: that is of the same tone where it lies. */
    private fun looksRightOn(other: InkGround, ps: PageSlot): Boolean {
        val ground = ps.ground
        if (!ground.isLike(other)) return false
        val backdrop = ground.backdrop?.takeIf { adaption == InkAdaption.AUTOMATIC } ?: return true
        val bands = GroundBands.within(backdrop, InkContrast.band(ground.paper), bounds[0], bounds[1], bounds[2], bounds[3]) { true }
        val there = InkContrast.band(other.overall)
        return GroundBands.darkest(bands) == there && GroundBands.lightest(bands) == there
    }

    /** Has its look on [ground] made for [then]. Only neutral ink has another one there than at home. */
    private fun requestLook(ground: InkGround, then: (SelectionLook) -> Unit) {
        val ps = slot ?: return
        val ep = ps.engine ?: return
        comes = null
        if (!hasInk || !ground.adapts || adaption != InkAdaption.AUTOMATIC) return then(SelectionLook(ground, null))
        comes = makePictures(ps, ep, ground) {
            if (it == null) return@makePictures
            then(SelectionLook(ground, it))
            redraw()
        }
    }

    /** Nothing has taken it: it goes back to where it lies. */
    fun flyHome() {
        looksAsAtHome()
        val off = placed(FloatArray(6))
        Affine.identity(live)
        glideFrom(off)
        publish()
        c.invalidate()
    }

    /**
     * It was let go on its own page, and lies there where [m] takes it. It is shown at [off] of that
     * first. The frame goes with it, or only by [back] when it was [scaled]: it is larger then.
     */
    fun settle(m: FloatArray, off: FloatArray, scaled: Boolean = false, back: FloatArray = m) {
        val ps = slot
        if (ps == null || Affine.isIdentity(m) || !move(m, back)) return flyHome()
        if (scaled) Affine.mapBounds(scaleLocal, frame[0], frame[1], frame[2], frame[3], frame)
        Affine.identity(live)
        looksAsAtHome()
        glideFrom(off)
        // re-read bounds; the moved sprite stays until the new one is rendered
        refresh(ps)
    }

    /** One step for undo: [m] on the page and on the picture of its ink, [framed] on the frame. */
    fun move(m: FloatArray, framed: FloatArray = m): Boolean {
        val ps = slot ?: return false
        val ep = ps.engine ?: return false
        if (c.engineCall { NativeEngine.selectionTransform(ep.handle, m, d) } != true) return false
        sprite?.let { Affine.concat(m, it.place, it.place) }
        Affine.concat(framed, frameM, frameM)
        keepFrame = true
        c.engineCall { NativeEngine.selectionBounds(ep.handle, bounds) }
        c.applied(ps, d, 1)
        return true
    }

    /** Where the selection is shown, from where it lies, into [out]. */
    private fun placed(out: FloatArray): FloatArray = Affine.concat(glide.at(out), live, out)

    /** True while it is on its way to where it lies, one of its corners moves or it changes how it looks. */
    fun step(dt: Float): Boolean {
        val corner = stepCorner(dt)
        val turns = looks.step(dt)
        if (turns) c.host?.invalidateOverlay()
        val goesOn = corner || turns
        if (!glide.isRunning) return goesOn
        glide.step(dt)
        c.host?.invalidateOverlay()
        return glide.isRunning || goesOn
    }

    private fun stepCorner(dt: Float): Boolean {
        val ps = slot ?: return false
        val comes = corners.isOnItsWay
        if (!corners.step(dt)) return false
        if (comes && !corners.isOnItsWay) cornerIsHome(ps)
        c.host?.invalidateOverlay()
        return true
    }

    /** Clears the engine selection and the local state. */
    fun clear() {
        val ps = slot ?: return
        if (cropping) finishCrop(false)
        ps.engine?.let { ep -> c.engineCall { NativeEngine.selectionClear(ep.handle, d) } }
        reset()
        SharedPages.publish(SharedPages.Change(ps.id, null, c))
    }

    /** Forgets the selection without touching the engine (it was already cleared there, or what was selected [deleted]). */
    fun reset(deleted: Boolean = false) {
        revision++
        if (deleted) drop() else leave()
        forget()
    }

    private fun forget() {
        if (transforming) c.travel.end()
        c.travel.hush()
        glide.stop()
        looks.forget()
        comes = null
        over = null
        slot?.let { c.refreshBoxes(it, force = true) }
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
        corners.forget()
        spriteGen++
        Affine.identity(live)
        transforming = false
        handle = SelectionGeometry.NONE
        cropping = false
        cropItem = null
        c.publishSelection(null)
        c.invalidate()
    }

    /** What lies under the selection is being looked at: what is there keeps its look for that moment. */
    private fun groundHeld(ps: PageSlot) = ps.groundHeld.any { it.left < bounds[2] && it.right > bounds[0] && it.top < bounds[3] && it.bottom > bounds[1] }

    /** Shows [new] above the page. The tiles do without the ink from now on, and are seen where they still have it. */
    private fun lift(new: LiftedInk) {
        sprite = new
        c.host?.invalidateOverlay()
        if (lifted) return
        lifted = true
        c.skipSelected(new.slot, true)
        invalidateSelected(new.slot)
        c.host?.invalidatePages()
    }

    /** The ink goes back to the tiles; it is seen above them where they lack it ([checkLeaving]). */
    private fun leave() {
        val ps = slot ?: return
        if (!lifted) return
        lifted = false
        if (corners.isAway) corners.beHome()
        sprite?.let { s ->
            ps.engine?.let { ep -> s.until = c.engineCall { NativeEngine.pageBoxesRevision(ep.handle) } ?: 0L }
            leaving += s
        }
        sprite = null
        c.skipSelected(ps, false)
        invalidateSelected(ps)
        c.invalidate()
    }

    /** The ink is gone, from the page as well. */
    private fun drop() {
        val ps = slot ?: return
        if (!lifted) return
        lifted = false
        sprite = null
        c.skipSelected(ps, false)
        c.invalidate()
    }

    /** The tiles under the selected ink are to be drawn with it again, or without it. */
    private fun invalidateSelected(ps: PageSlot) {
        fun layer(layer: Int) = c.tiles.invalidateLayer(ps.slot, layer, bounds[0] - 2f, bounds[1] - 2f, bounds[2] + 2f, bounds[3] + 2f)
        if (kinds and NativeEngine.KIND_HIGHLIGHT != 0) layer(TileGrid.LAYER_HIGHLIGHT)
        if (kinds and NativeEngine.KIND_STROKE != 0) layer(TileGrid.LAYER_INK)
    }

    /** No picture of selected ink is being made. */
    val isIdle: Boolean get() = spritesAtWork == 0

    /** The overlay shows something of a selection. */
    val isSeen: Boolean get() = slot != null || leaving.isNotEmpty()

    /** A tile shows something new: maybe the ink that is above it, or it does so no more. */
    fun onTileReady() {
        if (sprite != null || leaving.isNotEmpty()) c.host?.invalidateOverlay()
    }

    /** After the pages were drawn: lets go of ink that all its tiles have, and asks for those that lack it. */
    fun checkLeaving() {
        if (leaving.isEmpty()) return
        leaving.removeAll { s ->
            var there = true
            if (s.isOpen) s.forEachLayer { layer, _ ->
                s.area(area)
                there = c.renderer.isInAllTiles(s.slot, layer, area, s::isIn) && there
            }
            there
        }
    }

    private fun requestSprite() {
        val ps = slot ?: return
        val gen = ++spriteGen
        if (groundHeld(ps)) {
            spriteGround = InkGround.NONE // [draw] asks again
            return
        }
        val ground = ps.ground
        spriteGround = ground
        val ep = ps.engine ?: return
        // a shape that is being changed is drawn as it is now
        if (!hasInk || corners.isAway) return
        makePictures(ps, ep, ground) {
            if (gen != spriteGen || slot !== ps) return@makePictures
            if (it != null) lift(it) else if (sprite == null) leave() // no picture of all of it: the tiles show it
        }
    }

    /** Makes pictures of the selected ink as it looks on [ground], off the main thread; [then] gets them there, null when they do not show all of it. */
    private fun makePictures(ps: PageSlot, ep: EnginePage, ground: InkGround, then: (LiftedInk?) -> Unit): Future<LiftedInk?> {
        val rect = RectF(bounds[0] - 2f, bounds[1] - 2f, bounds[2] + 2f, bounds[3] + 2f)
        val scale = spriteScale(rect)
        val hasHighlight = kinds and NativeEngine.KIND_HIGHLIGHT != 0
        val hasStrokes = kinds and NativeEngine.KIND_STROKE != 0
        val from = since
        val latest = changed
        spritesAtWork++
        return executor.submit(
            Callable {
                val all = try {
                    val highlight = if (hasHighlight) renderSprite(ep, rect, scale, ground, NativeEngine.RENDER_ONLY_HIGHLIGHT) else null
                    val ink = if (hasStrokes) renderSprite(ep, rect, scale, ground, NativeEngine.RENDER_ONLY_INK) else null
                    if (hasHighlight == (highlight != null) && hasStrokes == (ink != null)) LiftedInk(ps, ep, highlight, ink, rect, scale, from, latest) else null
                } catch (e: OutOfMemoryError) {
                    null
                }
                main.post {
                    spritesAtWork--
                    then(all)
                }
                all
            },
        )
    }

    private fun spriteScale(rect: RectF) = min(c.viewport.scale, MAX_SPRITE_PX / max(rect.width(), rect.height()))

    /** One layer ([only]) of the selected ink on [rect] as a picture, null when nothing was drawn. On the sprite thread. */
    private fun renderSprite(ep: EnginePage, rect: RectF, scale: Float, ground: InkGround, only: Int): Bitmap? {
        val w = ceil(rect.width() * scale).toInt().coerceIn(1, MAX_SPRITE_PX.toInt())
        val h = ceil(rect.height() * scale).toInt().coerceIn(1, MAX_SPRITE_PX.toInt())
        val need = w * h * 4
        val buf = spriteBuffer?.takeIf { it.capacity() >= need } ?: ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder()).also { spriteBuffer = it }
        buf.clear()
        val drawn = try {
            NativeEngine.renderSelectionOver(ep.handle, rect.left, rect.top, scale, w, h, buf, ground.flags or only, ground.native)
        } catch (e: IllegalStateException) {
            0
        } catch (e: LinkageError) {
            0
        }
        if (drawn == 0) return null
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { EnginePixels.copy(buf, it); GpuUploads.shared.upload(it) }
    }

    /** Zoom settled: re-render the sprite when its resolution no longer fits. */
    fun onViewportSettled() {
        val s = sprite ?: return
        if (transforming) return
        val ratio = c.viewport.scale / max(s.scale, 1e-3f)
        if (ratio > 1.3f && s.scale < MAX_SPRITE_PX / max(s.rect.width(), s.rect.height()) * 0.99f) requestSprite()
    }

    // ------------------------------------------------------------------ publishing

    /** What is known outside says that it is being changed: nobody asks where it is until that is over. */
    private var isAway = false

    fun publish() {
        if (slot != null && transforming && isAway) return
        isAway = slot != null && transforming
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

    /** The figure has its turning handle: not while its measures can be read, they stand where its stem is. */
    private val canTurn get() = corners.isClosed && !c.marks.isSaid

    /** Handle under the screen point, [SelectionGeometry.BODY] inside, or NONE. A [pen] is more exact than a finger. */
    fun hit(sx: Float, sy: Float, pen: Boolean = false): Int {
        val ps = slot ?: return SelectionGeometry.NONE
        if (cropping) return hitCrop(ps, sx, sy)
        if (corners.isOn) return hitShape(ps, sx, sy, pen)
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

    /** Nothing shows how large the box around a shape is: it is held at its corners, at its line and inside. */
    private fun hitShape(ps: PageSlot, sx: Float, sy: Float, pen: Boolean): Int {
        val x = FloatArray(corners.count) { c.toScreenX(ps, corners.x(it)) }
        val y = FloatArray(corners.count) { c.toScreenY(ps, corners.y(it)) }
        val line = FloatArray(corners.line.size) { if (it % 2 == 0) c.toScreenX(ps, corners.line[it]) else c.toScreenY(ps, corners.line[it]) }
        val reach = (if (pen) PEN_REACH_DP else FINGER_REACH_DP) * c.density
        val held = FigureHit.of(x, y, corners.count, line, corners.isClosed, sx, sy, reach, max(reach, strokeWidth / 2 * c.viewport.scale))
        if (canTurn) {
            placeFrame(ps, frameM)
            val turn = kotlin.math.hypot(sx - turnX, sy - turnY)
            if (turn <= handleRadius && (held < 0 || turn < kotlin.math.hypot(sx - x[held], sy - y[held]))) return SelectionGeometry.ROTATE
        }
        return when (held) {
            FigureHit.NONE -> SelectionGeometry.NONE
            FigureHit.BODY -> SelectionGeometry.BODY
            else -> SelectionGeometry.SHAPE_CORNER + held
        }
    }

    fun beginDrag(h: Int, sx: Float, sy: Float) {
        val ps = slot ?: return
        if (corners.isOnItsWay) cornerIsHome(ps)
        handle = h
        transforming = true
        startX = c.toPageX(ps, sx)
        startY = c.toPageY(ps, sy)
        frame.copyInto(startBounds)
        startCx = Affine.mapX(frameM, (frame[0] + frame[2]) / 2f, (frame[1] + frame[3]) / 2f)
        startCy = Affine.mapY(frameM, (frame[0] + frame[2]) / 2f, (frame[1] + frame[3]) / 2f)
        textWidth = 0f
        Affine.identity(live)
        val atX = SelectionGeometry.handleX(h, frame[0], frame[2])
        val atY = SelectionGeometry.handleY(h, frame[1], frame[3], 0f)
        gripX = Affine.mapX(frameM, atX, atY) - startX
        gripY = Affine.mapY(frameM, atX, atY) - startY
        if (cropping) {
            cropRect.copyInto(cropStart)
            return
        }
        if (h == SelectionGeometry.ROTATE) {
            startAngle = SelectionGeometry.angleOf(startCx, startCy, startX, startY)
            lastSnapped = true
        }
        if (h == SelectionGeometry.BODY) c.travel.begin(sx, sy, startX, startY)
        if (!c.isDrawing.value) c.setDrawing(true)
        if (h >= SelectionGeometry.SHAPE_CORNER) {
            // no line is written that the pill could disturb: it comes and goes as beside the set square
            c.pill.still = false
            corners.hold(ps, h - SelectionGeometry.SHAPE_CORNER, startX, startY)
        }
        publish()
    }

    fun drag(sx: Float, sy: Float) {
        handX = sx
        handY = sy
        if (transforming && corners.isOn && handle != SelectionGeometry.ROTATE) rest.moved()
        dragTo(sx, sy)
    }

    private fun dragTo(sx: Float, sy: Float) {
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
            handle == SelectionGeometry.BODY -> c.travel.pull(sx, sy, live)
            handle == SelectionGeometry.ROTATE -> {
                val angle = SelectionGeometry.rotationAngle(startCx, startCy, startAngle, px, py, SNAP_DEG, snapped)
                Affine.rotate(angle, startCx, startCy, live)
                if (snapped[0] && !lastSnapped) c.feel(Tick.SNAP)
                lastSnapped = snapped[0]
            }
            handle >= SelectionGeometry.SHAPE_CORNER -> {
                corners.pull(ps, px, py)
                showShape(ps)
            }
            singleTextId != 0L && (handle == SelectionGeometry.LEFT || handle == SelectionGeometry.RIGHT) -> {
                // the width is measured in frame space: after a committed move or rotation the
                // frame keeps its old page rect and frameM carries the offset
                Affine.invert(frameM, frameInv)
                val lx = Affine.mapX(frameInv, px + gripX, py + gripY)
                textWidth = if (handle == SelectionGeometry.RIGHT) max(MIN_TEXT_WIDTH, lx - startBounds[0]) else max(MIN_TEXT_WIDTH, startBounds[2] - lx)
            }
            else -> {
                // scale along the frame's own axes: live = frameM ∘ scale ∘ frameM⁻¹
                Affine.invert(frameM, frameInv)
                val lx = Affine.mapX(frameInv, px + gripX, py + gripY)
                val ly = Affine.mapY(frameInv, px + gripX, py + gripY)
                SelectionGeometry.scaleMatrix(handle, startBounds, lx, ly, MIN_SIZE / Affine.meanScale(frameM).coerceAtLeast(1e-3f), scaleLocal)
                Affine.concat(frameM, scaleLocal, live)
                Affine.concat(live, frameInv, live)
            }
        }
        c.host?.invalidateOverlay()
    }

    fun endDrag(cancelled: Boolean) {
        val ps = slot
        val wasTransforming = transforming
        transforming = false
        rest.stop()
        c.setDrawing(false)
        if (ps == null || !wasTransforming) return
        if (cropping) return
        val ep = ps.engine
        if (handle >= SelectionGeometry.SHAPE_CORNER) return dropCorner(ps, cancelled)
        if (handle == SelectionGeometry.BODY) {
            if (!cancelled && ep != null && !Affine.isIdentity(live)) {
                c.travel.drop(placed(FloatArray(6)))
                return corners.lay()
            }
            c.travel.end()
            corners.lay()
        }
        if (cancelled || ep == null) {
            textWidth = 0f
            return flyHome()
        }
        if (singleTextId != 0L && textWidth > 0f) {
            commitTextWidth(ps)
            textWidth = 0f
            return
        }
        if (!Affine.isIdentity(live)) {
            // what was turned or drawn out so far that its middle is not on the page any more comes back
            val back = c.travel.backOnto(ps, live)
            val m = Affine.concat(back, live)
            val off = FloatArray(6)
            if (!Affine.invert(m, off)) return flyHome()
            Affine.concat(placed(tmp6), off, off)
            return if (handle == SelectionGeometry.ROTATE) settle(m, off) else settle(m, off, scaled = true, back = back)
        }
        flyHome()
    }

    // ------------------------------------------------------------------ the corners of a shape

    /** The shape as it changes takes the place of its picture, and of the ink in the tiles. */
    private fun showShape(ps: PageSlot) {
        val ep = ps.engine ?: return
        val shape = corners.ink ?: return
        if (sprite?.shape === shape) return
        spriteGen++
        lift(LiftedInk(ps, ep, null, null, RectF(bounds[0] - 2f, bounds[1] - 2f, bounds[2] + 2f, bounds[3] + 2f), c.viewport.scale, since, changed, shape))
    }

    private fun dropCorner(ps: PageSlot, cancelled: Boolean) {
        val shape = corners.ink
        val ep = ps.engine
        if (!cancelled && ep != null && shape != null && corners.give(d)) {
            // it is seen as it was drawn until there is a picture of it
            shape.bounds(area)
            changed = c.engineCall { NativeEngine.pageRevision(ep.handle) } ?: 0L
            sprite = LiftedInk(ps, ep, null, null, RectF(area.left - 2f, area.top - 2f, area.right + 2f, area.bottom + 2f), c.viewport.scale, since, changed, shape)
            corners.letGo(stays = true)
            c.applied(ps, d, 1)
            return refresh(ps)
        }
        corners.letGo(stays = !cancelled || !corners.isAway)
        if (!corners.goHome(c.motionAllowed())) cornerIsHome(ps)
        publish()
        c.invalidate()
    }

    /** The shape lies as it does on the page: a picture of it takes over from what was drawn. */
    private fun cornerIsHome(ps: PageSlot) {
        if (!corners.isAway) return
        corners.beHome()
        requestSprite()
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

    /** Ink on its way back to the tiles, under everything that was written since. */
    fun drawLeaving(canvas: Canvas) {
        for (i in leaving.indices) if (leaving[i].isOpen) drawLifted(canvas, leaving[i])
    }

    /** Draws [s] where the tiles below lack it; all of it, moved by [m], while it is on its way to somewhere else. [marks]: how much one sees of the highlighters in it. */
    private fun drawLifted(canvas: Canvas, s: LiftedInk, m: FloatArray? = null, alpha: Float = 1f, marks: Float = alpha) {
        val ps = s.slot
        s.forEachLayer { layer, picture ->
            spritePaint.alpha = (255 * if (layer == TileGrid.LAYER_HIGHLIGHT) marks else alpha).roundToInt()
            canvas.save()
            s.area(area)
            if (m == null && c.renderer.cutToView(ps, area)) c.renderer.clipOutTiles(canvas, ps, layer, area, s::isIn)
            canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
            canvas.scale(c.viewport.scale, c.viewport.scale)
            if (m != null) concat(canvas, m)
            concat(canvas, s.place)
            if (picture != null) canvas.drawBitmap(picture, null, s.rect, spritePaint) else s.shape?.let { drawShape(canvas, ps, it) }
            canvas.restore()
        }
        spritePaint.alpha = 255
    }

    /** Draws [shape] on a [canvas] in pt of the page. */
    private fun drawShape(canvas: Canvas, ps: PageSlot, shape: WetStroke) {
        val s = 1f / c.viewport.scale
        canvas.scale(s, s)
        canvas.translate(-c.toScreenX(ps, 0f), -c.toScreenY(ps, 0f))
        wetInk.draw(canvas, shape, lifted = true)
    }

    private fun concat(canvas: Canvas, m: FloatArray) {
        Affine.toMatrix(m, matrix, m9)
        canvas.concat(matrix)
    }

    /** What is selected has a frame around it; one shape has dots at its corners instead. */
    val hasFrame: Boolean get() = !corners.isOn

    /** It hangs on the finger or flies, and is seen above both halves of the window ([SelectionTravel.drawAbove]). */
    val isCarried: Boolean
        get() = slot != null && !cropping && c.travel.above != null && (glide.isRunning || c.travel.isOn && !Affine.isIdentity(live))

    fun draw(canvas: Canvas) {
        val ps = slot ?: return
        // what lies under the selection changed (it was dropped on an image, the paper is another
        // one): its ink is shown for that; while it is dragged it keeps the look it was lifted with
        if (!cropping && ps.ground !== spriteGround && !transforming && !groundHeld(ps)) requestSprite()
        if (cropping) {
            canvas.save()
            canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
            canvas.scale(c.viewport.scale, c.viewport.scale)
            drawCrop(canvas, ps, c.viewport.scale)
            canvas.restore()
            return
        }
        val original = c.travel.original
        if (original > 0f) {
            sprite?.let { drawLifted(canvas, it, alpha = original) }
            drawBoxes(canvas, ps, null, original, ps.ground)
        }
        if (!isCarried) drawCarried(canvas)
    }

    /** What is selected with its frame, where it is shown now. */
    fun drawCarried(canvas: Canvas) {
        val ps = slot ?: return
        placed(shown)
        val moves = !Affine.isIdentity(shown)
        val seen = looks.seen
        if (moves) {
            placeFrame(ps, Affine.concat(shown, frameM, frameLive))
            if (seen < 1f) c.travel.paper.draw(canvas, tmp, (looks.before?.ground ?: ps.ground).overall, 1f - seen)
            c.travel.paper.draw(canvas, tmp, (looks.now?.ground ?: ps.ground).overall, seen)
        }
        if (corners.isAway) corners.draw()
        // both looks have the same outlines, so the new one covers the old one more and more; a highlighter covers nothing
        if (seen < 1f) drawLook(canvas, ps, looks.before, moves, 1f, 1f - seen)
        drawLook(canvas, ps, looks.now, moves, seen, seen)
        // a copy and its frame come together, and a line that still closes round it is the frame
        if ((!lifted || sprite != null) && !c.gestures.isClosing) drawChrome(canvas, ps)
    }

    /** Draws what is selected as it looks at home, or in another [look]. */
    private fun drawLook(canvas: Canvas, ps: PageSlot, look: SelectionLook?, moves: Boolean, alpha: Float, marks: Float) {
        sprite?.let { drawLifted(canvas, look?.ink ?: it, shown.takeIf { moves || corners.isAway }, alpha, marks) }
        drawBoxes(canvas, ps, shown, alpha, look?.ground ?: ps.ground)
    }

    private fun drawBoxes(canvas: Canvas, ps: PageSlot, m: FloatArray?, alpha: Float, ground: InkGround) {
        if (ps.boxes.isEmpty()) return
        val s = c.viewport.scale
        canvas.save()
        canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
        canvas.scale(s, s)
        if (m != null) concat(canvas, m)
        for (i in ps.boxes.indices) {
            val item = ps.boxes[i]
            if (!item.element.sel || item.id == c.textEditor.editingId) continue
            c.boxPainter.draw(canvas, c.docId, item, s, if (item.element.dim) DIM_ALPHA * alpha else alpha, blocking = false, placeholderColor = c.colors.placeholder, ground = ground)
        }
        canvas.restore()
    }

    private fun drawChrome(canvas: Canvas, ps: PageSlot) {
        val dp = c.density
        Affine.concat(shown, frameM, frameLive)
        placeFrame(ps, frameLive)
        val paper = (looks.ground ?: ps.ground).overall
        if (corners.isOn) return drawCorners(canvas, ps, paper)
        drawFrame(canvas, tmp, path, line, c.colors.inkOn(paper), dp)
        if (transforming && handle == SelectionGeometry.BODY) return
        val big = kotlin.math.hypot(tmp[2] - tmp[0], tmp[3] - tmp[1]) > handleRadius * 3 && kotlin.math.hypot(tmp[6] - tmp[0], tmp[7] - tmp[1]) > handleRadius * 3
        val textBox = singleTextId != 0L
        for (i in 0 until 4) handleDot(canvas, tmp[2 * i], tmp[2 * i + 1], paper)
        if (big || textBox) {
            for (i in 0 until 4) {
                val j = (i + 1) % 4
                // text boxes only get side handles (wrap width)
                if (textBox && (i == 0 || i == 2)) continue
                handleDot(canvas, (tmp[2 * i] + tmp[2 * j]) / 2f, (tmp[2 * i + 1] + tmp[2 * j + 1]) / 2f, paper)
            }
        }
        drawTurn(canvas, paper, rotateOffset, FRAME_DP)
    }

    /** How far it is from the turning handle to the line of the figure that [shown] places on the page, px; NaN when it is not on the way. */
    private fun wayToLine(ps: PageSlot, shown: FloatArray): Float {
        if (!Affine.invert(shown, toLine)) return Float.NaN
        val x = c.toPageX(ps, turnX)
        val y = c.toPageY(ps, turnY)
        val scale = c.viewport.scale
        val fromX = Affine.mapX(toLine, x, y)
        val fromY = Affine.mapY(toLine, x, y)
        val dx = Affine.mapX(toLine, x - outX / scale, y - outY / scale) - fromX
        val dy = Affine.mapY(toLine, x - outX / scale, y - outY / scale) - fromY
        val px = kotlin.math.hypot(dx, dy)
        return if (px < 1e-9f) Float.NaN else FigureHit.wayTo(corners.line, fromX, fromY, dx / px, dy / px) / px
    }

    /** Puts the corners of the frame, which [m] places on the page, into [tmp] (px), and where the turning handle is. */
    private fun placeFrame(ps: PageSlot, m: FloatArray) {
        Affine.mapCorners(m, displayLeft(), frame[1], displayRight(), frame[3], tmp)
        for (i in 0 until 4) {
            tmp[2 * i] = c.toScreenX(ps, tmp[2 * i])
            tmp[2 * i + 1] = c.toScreenY(ps, tmp[2 * i + 1])
        }
        // above the middle of the top edge, along the edge normal
        val ex = tmp[2] - tmp[0]
        val ey = tmp[3] - tmp[1]
        val len = max(1e-3f, kotlin.math.hypot(ex, ey))
        outX = ey / len
        outY = -ex / len
        turnX = (tmp[0] + tmp[2]) / 2f + outX * rotateOffset
        turnY = (tmp[1] + tmp[3]) / 2f + outY * rotateOffset
    }

    /** The turning handle at the end of a stem that is [long] px and [wide] dp. */
    private fun drawTurn(canvas: Canvas, paper: Int, long: Float, wide: Float) {
        line.color = c.colors.inkOn(paper)
        line.strokeWidth = wide * c.density
        canvas.drawLine(turnX - outX * long, turnY - outY * long, turnX, turnY, line)
        handleDot(canvas, turnX, turnY, paper)
    }

    /** A shape has a dot at each corner and no frame. The stem of its turning handle ends at its line. */
    private fun drawCorners(canvas: Canvas, ps: PageSlot, paper: Int) {
        val n = corners.count
        if (cornersPx.size != 2 * n) cornersPx = FloatArray(2 * n)
        for (i in 0 until n) {
            cornersPx[2 * i] = c.toScreenX(ps, Affine.mapX(shown, corners.x(i), corners.y(i)))
            cornersPx[2 * i + 1] = c.toScreenY(ps, Affine.mapY(shown, corners.x(i), corners.y(i)))
        }
        val isHeld = transforming && handle != SelectionGeometry.ROTATE
        if (canTurn && !isHeld && !corners.isAway) {
            val way = wayToLine(ps, shown)
            drawTurn(canvas, paper, if (way.isNaN()) rotateOffset else way, STEM_DP)
        }
        for (i in 0 until n) handleDot(canvas, cornersPx[2 * i], cornersPx[2 * i + 1], paper, corners.held(i))
    }

    private fun handleDot(canvas: Canvas, x: Float, y: Float, paper: Int, held: Float = 0f) = drawDot(canvas, x, y, fill, line, c.colors, paper, c.density, held)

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
        val paper = ps.ground.overall
        line.color = c.colors.inkOn(paper)
        line.strokeWidth = 1.5f * c.density
        path.rewind()
        path.moveTo(tmp[0], tmp[1]); path.lineTo(tmp[2], tmp[3]); path.lineTo(tmp[4], tmp[5]); path.lineTo(tmp[6], tmp[7]); path.close()
        canvas.drawPath(path, line)
        for (i in 0 until 4) {
            handleDot(canvas, tmp[2 * i], tmp[2 * i + 1], paper)
            val j = (i + 1) % 4
            handleDot(canvas, (tmp[2 * i] + tmp[2 * j]) / 2f, (tmp[2 * i + 1] + tmp[2 * j + 1]) / 2f, paper)
        }
        canvas.restore()
    }

    fun shutdown() = executor.shutdownNow()

    companion object {
        const val MAX_SPRITE_PX = 2048f

        /** The line of the frame. */
        const val FRAME_DP = 1.25f

        /** The stem of the turning handle of a figure, as thin as what is measured on it. */
        private const val STEM_DP = 1f
        const val SNAP_DEG = 4f
        const val MIN_SIZE = 4f
        const val MIN_TEXT_WIDTH = 24f
        const val DIM_ALPHA = 0.25f

        /** So near to a corner or to the line of a shape one holds it. */
        private const val FINGER_REACH_DP = 24f
        private const val PEN_REACH_DP = 14f

        /** A handle at ([x], [y]) px on [paper], drawn with [fill] and [line]; [held] is 1 in the hand. */
        fun drawDot(canvas: Canvas, x: Float, y: Float, fill: Paint, line: Paint, colors: CanvasColors, paper: Int, density: Float, held: Float = 0f) {
            val r = PageHandle.radius(PageHandle.REST_DP, held) * density
            fill.color = colors.handleOn(paper)
            canvas.drawCircle(x, y, r, fill)
            line.color = colors.inkOn(paper)
            line.strokeWidth = PageHandle.RING_DP * density
            canvas.drawCircle(x, y, r, line)
        }

        /** The frame of a selection, whose [corners] are in px; [path] and [line] are its tools. */
        fun drawFrame(canvas: Canvas, corners: FloatArray, path: Path, line: Paint, color: Int, density: Float) {
            line.color = color
            line.strokeWidth = FRAME_DP * density
            path.rewind()
            path.moveTo(corners[0], corners[1])
            for (i in 1 until 4) path.lineTo(corners[2 * i], corners[2 * i + 1])
            path.close()
            canvas.drawPath(path, line)
        }
    }
}
