package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.InkGround
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What lies above both halves of a window. A selection that is pulled from one half into the other is
 * drawn there ([SelectionTravel.drawAbove]): a half cuts off whatever reaches beyond it.
 */
internal interface SelectionLayer {
    /** The canvases of the halves, those one can let something go over. */
    val canvases: List<CanvasEditorController>

    /** The overlay of one of them is drawn again: so is what of it is seen here. */
    fun redraw()
}

/** Where on a page a selection comes to lie that is let go over it. Page pt. */
internal object SelectionLanding {
    /** How far [lo] to [hi] has to go to lie within [from] to [to]. What is longer than that covers it. */
    fun into(lo: Float, hi: Float, from: Float, to: Float): Float = when {
        hi - lo <= to - from -> if (lo < from) from - lo else if (hi > to) to - hi else 0f
        lo > from -> from - lo
        hi < to -> to - hi
        else -> 0f
    }
}

/**
 * How the pages move on under a selection that is held at an edge of the view, along the way they are
 * scrolled. They wait for [DELAY_S], begin softly, and are the faster the closer the finger is to the
 * edge. Not where the finger only came from: it has to have gone towards that edge.
 */
internal class EdgeScroll(density: Float) {
    private val zone = ZONE_DP * density
    private val slop = SLOP_DP * density
    private val top = SPEED_DP * density

    /** The farthest the finger has been from either edge. */
    private var fromStart = 0f
    private var fromEnd = 0f
    private var at = 0f
    private var held = 0f

    /** The finger comes to the view at [at] px. */
    fun begin(at: Float) {
        fromStart = at
        fromEnd = at
        this.at = at
        held = 0f
    }

    fun move(at: Float) {
        this.at = at
        fromStart = max(fromStart, at)
        fromEnd = min(fromEnd, at)
    }

    /** How far the finger is in the zone at one of the edges of [start] to [end]: -1 at the first, 1 at the other one, or beyond. */
    fun depth(start: Float, end: Float): Float = when {
        // a view without room for both has none
        end - start < 3 * zone -> 0f
        at > end - zone && at > fromEnd + slop -> min(1f, (at - end + zone) / zone)
        at < start + zone && at < fromStart - slop -> -min(1f, (start + zone - at) / zone)
        else -> 0f
    }

    /** The finger is at no edge: at the next one it is waited again. */
    fun leave() {
        held = 0f
    }

    /** How fast the pages go (px/s, on in the document positive) after another [dt] seconds. */
    fun speed(start: Float, end: Float, dt: Float): Float {
        val depth = depth(start, end)
        if (depth == 0f) {
            leave()
            return 0f
        }
        held += dt
        if (held <= DELAY_S) return 0f
        return top * depth * abs(depth) * min(1f, (held - DELAY_S) / SOFT_S)
    }

    internal companion object {
        const val ZONE_DP = 48f
        const val SPEED_DP = 900f
        const val SLOP_DP = 8f
        const val DELAY_S = 0.25f

        /** So long it takes until the pages have their speed. */
        const val SOFT_S = 0.3f
    }
}

/**
 * The way from where something was let go to where it lies: what is shown is off its place by less
 * and less. Input does not wait for it, and what is on the page is there already.
 */
internal class Glide {
    private val left = SpringAxis(SPRING_STIFFNESS, SPRING_DAMPING)
    private val off = Affine.identity()

    val isRunning: Boolean get() = left.value != 0f

    /** What lies at its place is shown at [off] of it now ([scale] px per pt). */
    fun begin(off: FloatArray, scale: Float, moves: Boolean) {
        off.copyInto(this.off)
        if (!moves || Affine.isIdentity(off, 1e-3f)) return left.snapTo(0f)
        left.snapTo(1f)
        left.target = 0f
        rest = REST_PX / max(REST_PX * 4f, hypot(off[4], off[5]) * scale)
    }

    private var rest = 0f

    fun step(dt: Float) {
        if (isRunning) left.step(dt, rest, rest * REST_SPEED)
    }

    /** Goes on with what is left of the way of [other], as fast as that went. */
    fun follow(other: Glide) {
        other.off.copyInto(off)
        rest = other.rest
        left.snapTo(other.left.value)
        left.velocity = other.left.velocity
        left.target = 0f
    }

    fun stop() = left.snapTo(0f)

    /** Where what lies at its place is shown now, into [out]. */
    fun at(out: FloatArray): FloatArray {
        val v = left.value
        Affine.identity(out)
        if (v != 0f) for (i in 0 until 6) out[i] += (off[i] - out[i]) * v
        return out
    }

    private companion object {
        const val SPRING_STIFFNESS = 420f
        const val SPRING_DAMPING = 0.92f
        const val REST_PX = 0.25f
        const val REST_SPEED = 20f
    }
}

/** The fine line around the page a selection would come to. It fades from one page to the next. */
internal class LandingFrame(private val c: CanvasEditorController) {
    private class Around {
        var slot: PageSlot? = null
        val seen = CanvasSprings.defaultEffects()
    }

    private var now = Around()
    private var before = Around()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    val isSeen: Boolean get() = now.seen.value > 0f || before.seen.value > 0f

    /** The page that has the line, or is getting it. */
    val slot: PageSlot? get() = now.slot.takeIf { now.seen.target == 1f }

    fun show(slot: PageSlot?) {
        if (slot === this.slot) return
        if (slot == null || now.slot !== slot) {
            val last = before
            before = now
            now = last
            before.seen.target = 0f
            now.slot = slot
            now.seen.snapTo(0f)
        }
        if (slot != null) now.seen.target = 1f
        if (!c.motionAllowed()) {
            now.seen.snapTo(now.seen.target)
            before.seen.snapTo(0f)
        }
        c.host?.invalidateOverlay()
        c.requestFrame()
    }

    fun step(dt: Float): Boolean {
        val a = fade(now, dt)
        val b = fade(before, dt)
        if (a || b) c.host?.invalidateOverlay()
        return a || b
    }

    private fun fade(around: Around, dt: Float): Boolean {
        val seen = around.seen
        if (seen.value == seen.target && seen.velocity == 0f) return false
        seen.step(dt, 0.004f, 0.05f)
        return true
    }

    fun draw(canvas: Canvas) {
        draw(canvas, before)
        draw(canvas, now)
    }

    private fun draw(canvas: Canvas, around: Around) {
        val ps = around.slot ?: return
        val seen = around.seen.value.coerceIn(0f, 1f)
        if (seen == 0f || ps.infinite) return
        // around the paper, on the ground it lies on: between white paper and a dark ground a line of either tone is not seen
        val width = LINE_DP * c.density
        val out = GAP_DP * c.density + width / 2f
        val s = c.viewport.scale
        val l = c.toScreenX(ps, 0f)
        val t = c.toScreenY(ps, 0f)
        line.color = c.colors.ink
        line.alpha = (line.alpha * seen).toInt()
        line.strokeWidth = width
        canvas.drawRect(l - out, t - out, l + ps.entity.width * s + out, t + ps.entity.height * s + out, line)
    }

    /** [ps] is not in the document any more, and its line with it. */
    fun forget(ps: PageSlot) {
        forget(now, ps)
        forget(before, ps)
    }

    private fun forget(around: Around, ps: PageSlot) {
        if (around.slot !== ps) return
        around.slot = null
        around.seen.snapTo(0f)
    }

    private companion object {
        const val LINE_DP = 1.5f
        const val GAP_DP = 2f
    }
}

/**
 * The paper under what is pulled, wherever no page of the same tone lies under it: ink is made for paper of
 * one tone, and on a page of another one, or on the ground beside the pages, nobody would see it. One per
 * canvas; main thread, nothing is made per frame.
 */
internal class PaperBelow(private val c: CanvasEditorController) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val seen = FloatArray(4)
    private val range = IntArray(2)
    private val here = IntArray(2)
    private val there = IntArray(2)

    /** The colour of the paper that is being drawn: pages of its tone have it. */
    private var tone = 0

    /** Draws [paper] under a frame whose [corners] are in px of this canvas; less than all of it is seen when [alpha] is below 1. */
    fun draw(canvas: Canvas, corners: FloatArray, paper: Int, alpha: Float = 1f) {
        tone = paper
        val margin = MARGIN_DP * c.density
        val l = min(min(corners[0], corners[2]), min(corners[4], corners[6])) - margin
        val t = min(min(corners[1], corners[3]), min(corners[5], corners[7])) - margin
        val r = max(max(corners[0], corners[2]), max(corners[4], corners[6])) + margin
        val b = max(max(corners[1], corners[3]), max(corners[5], corners[7])) + margin
        canvas.save()
        if (!clipPages(canvas, c, 0f, 0f, l, t, r, b) && !clipOthers(canvas, l, t, r, b)) {
            paint.color = paper
            paint.alpha = (255 * alpha).roundToInt()
            paint.strokeWidth = 2 * margin
            path.rewind()
            path.moveTo(corners[0], corners[1])
            for (i in 1 until 4) path.lineTo(corners[2 * i], corners[2 * i + 1])
            path.close()
            canvas.drawPath(path, paint)
        }
        canvas.restore()
    }

    private fun clipOthers(canvas: Canvas, l: Float, t: Float, r: Float, b: Float): Boolean {
        val all = c.travel.above?.canvases ?: return false
        c.host?.getLocationInWindow(here) ?: return false
        for (i in all.indices) {
            val other = all[i]
            if (other === c) continue
            (other.host ?: continue).getLocationInWindow(there)
            if (clipPages(canvas, other, (there[0] - here[0]).toFloat(), (there[1] - here[1]).toFloat(), l, t, r, b)) return true
        }
        return false
    }

    /** Leaves out the pages of that tone seen on [of], which lies ([dx], [dy]) px from this canvas. True when one of them is under all of [l] to [b]. */
    private fun clipPages(canvas: Canvas, of: CanvasEditorController, dx: Float, dy: Float, l: Float, t: Float, r: Float, b: Float): Boolean {
        val vp = of.viewport
        vp.visibleDocRect(seen)
        vp.layout.visibleRange(seen[0], seen[1], seen[2], seen[3], range)
        for (i in range[0]..range[1]) {
            val ps = of.slots.getOrNull(i) ?: continue
            if (!SelectionLooks.isAlike(ps.ground.overall, tone)) continue
            // a page ends at the edge of its view, and the paper reaches under it by a part of a pixel
            val pl = dx + if (ps.infinite) 0f else ceil(max(0f, of.toScreenX(ps, 0f)))
            val pt = dy + if (ps.infinite) 0f else ceil(max(0f, of.toScreenY(ps, 0f)))
            val pr = dx + if (ps.infinite) vp.width.toFloat() else floor(min(vp.width.toFloat(), of.toScreenX(ps, ps.entity.width)))
            val pb = dy + if (ps.infinite) vp.height.toFloat() else floor(min(vp.height.toFloat(), of.toScreenY(ps, ps.entity.height)))
            if (pl >= pr || pt >= pb) continue
            if (l >= pl && t >= pt && r <= pr && b <= pb) return true
            canvas.clipOutRect(pl, pt, pr, pb)
        }
        return false
    }

    private companion object {
        /** Room for the dots of a shape, and for the line of a frame. */
        const val MARGIN_DP = 8f
    }
}

/** What was selected, as it is seen above its page: taken from there with [SelectionState.handOver]. Everything lies as on that page. */
internal class SelectionPicture(
    val c: CanvasEditorController,
    val slot: PageSlot,
    val ids: LongArray,
    /** The ink; null as long as there is no picture of it, then the page shows it still. */
    val sprite: LiftedInk?,
    private val boxes: List<BoxItem>,
    private val ground: InkGround,
    /** How it looks on the page it was let go over; null when it looks there as on its own one. */
    val look: SelectionLook?,
    /** Its frame, see [SelectionState.frame]. */
    val frame: FloatArray,
    val frameM: FloatArray,
    /** The corners of a shape, which has dots there instead of the frame; empty for all others. */
    private val dots: FloatArray,
    /** The first state of the page that has it selected, if its tiles have been drawn without it since then. */
    val since: Long?,
) {
    private val ink = Paint(Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val matrix = Matrix()
    private val m9 = FloatArray(9)
    private val corners = FloatArray(8)
    private val placed = FloatArray(6)

    val assets: Set<String> get() = boxes.mapNotNullTo(LinkedHashSet()) { box -> box.image?.takeUnless { it.isBuiltInSticker }?.asset }

    /** Draws it where [m] takes it on the page [on] of the canvas [to]. */
    fun draw(canvas: Canvas, to: CanvasEditorController, on: PageSlot, m: FloatArray) {
        val s = to.viewport.scale
        val x = to.toScreenX(on, 0f)
        val y = to.toScreenY(on, 0f)
        Affine.concat(m, frameM, placed)
        Affine.mapCorners(placed, frame[0], frame[1], frame[2], frame[3], corners)
        for (i in 0 until 4) {
            corners[2 * i] = x + corners[2 * i] * s
            corners[2 * i + 1] = y + corners[2 * i + 1] * s
        }
        val ground = look?.ground ?: ground
        to.travel.paper.draw(canvas, corners, ground.overall)
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(s, s)
        concat(canvas, m)
        (look?.ink ?: sprite)?.let {
            canvas.save()
            concat(canvas, it.place)
            it.highlight?.let { picture -> canvas.drawBitmap(picture, null, it.rect, ink) }
            it.ink?.let { picture -> canvas.drawBitmap(picture, null, it.rect, ink) }
            canvas.restore()
        }
        val size = s * Affine.meanScale(m)
        for (i in boxes.indices) {
            val box = boxes[i]
            c.boxPainter.draw(canvas, c.docId, box, size, if (box.element.dim) SelectionState.DIM_ALPHA else 1f, blocking = false, placeholderColor = c.colors.placeholder, ground = ground)
        }
        canvas.restore()
        val paper = on.ground.overall
        for (i in 0 until dots.size / 2) {
            val px = x + Affine.mapX(m, dots[2 * i], dots[2 * i + 1]) * s
            val py = y + Affine.mapY(m, dots[2 * i], dots[2 * i + 1]) * s
            SelectionState.drawDot(canvas, px, py, fill, line, to.colors, paper, c.density)
        }
        if (dots.isEmpty()) SelectionState.drawFrame(canvas, corners, path, line, to.colors.inkOn(paper), c.density)
    }

    private fun concat(canvas: Canvas, m: FloatArray) {
        Affine.toMatrix(m, matrix, m9)
        canvas.concat(matrix)
    }
}

/**
 * Takes what is selected to where it is pulled: to another page of the notebook, and into the other
 * half of a split window. One per canvas, made with it. Main thread.
 *
 * While it is pulled ([begin], [pull], [end]) it hangs on the finger at the point where it was gripped.
 * The page it would come to is the one under its middle, or the nearest; that page has a fine line
 * around it ([LandingFrame]). At an edge of the view the pages begin to move ([EdgeScroll]). In the
 * other half it has the size it will have there, and when that shows another notebook the original is seen at its
 * place again: what comes there is a copy. Over paper of another tone it looks as it will there ([SelectionLooks]).
 *
 * [drop] says where it comes to lie. It goes to another page of the notebook with [MakeRoom.carry], so
 * at every moment it is on one of the two pages on the disk, or on both; until it is there
 * ([SelectionArrival]) its picture lies where it will be, and neither page shows it. Where it cannot go
 * it flies home. It is never let go where nobody sees it.
 */
internal class SelectionTravel(private val c: CanvasEditorController) {
    private val sel get() = c.selectionState

    /** Lies above both halves; null when there are not two. */
    var above: SelectionLayer? = null
        set(value) {
            if (field === value) return
            field?.redraw()
            field = value
            value?.redraw()
            c.host?.invalidateOverlay()
        }

    /** A selection of this canvas hangs on the finger. */
    var isOn = false
        private set

    /** The canvas it is over, and the page there it would come to. */
    var over = c
        private set
    var target: PageSlot? = null
        private set
    private var others = emptyList<CanvasEditorController>()

    /** The finger, in px of this canvas, and the point of the page it has taken hold of. */
    private var x = 0f
    private var y = 0f
    private var grabX = 0f
    private var grabY = 0f

    /** From px of this canvas to px of [over]. */
    private var dx = 0f
    private var dy = 0f
    private val here = IntArray(2)
    private val there = IntArray(2)

    /** How large it is: 0 as on its own page, 1 as in the half beside, whose canvas is [beside]. */
    private val size = CanvasSprings.defaultSpatial()
    private var beside: CanvasEditorController? = null
    private val edge = EdgeScroll(c.density)
    private val range = FloatArray(2)

    /** How much of the original is seen at its place, while a copy hangs on the finger. */
    private val home = CanvasSprings.defaultEffects()
    val original: Float get() = home.value.coerceIn(0f, 1f)

    private val frame = LandingFrame(c)
    val paper = PaperBelow(c)

    /** What is on its way from a page of this canvas, or to one. */
    private val arrivals = ArrayList<SelectionArrival>()

    /** What TalkBack is to say about the selection: where it came to, or what a corner of it was pulled to. Snapshot state. */
    var spoken by mutableStateOf("")
        private set

    // ------------------------------------------------------------------ on the finger

    /** The selection is taken hold of at the point ([grabX], [grabY]) of its page (pt), which lies under ([x], [y]). */
    fun begin(x: Float, y: Float, grabX: Float, grabY: Float) {
        others = above?.canvases.orEmpty().filter { it !== c }
        isOn = true
        over = c
        target = sel.slot
        this.x = x
        this.y = y
        this.grabX = grabX
        this.grabY = grabY
        dx = 0f
        dy = 0f
        size.snapTo(0f)
        home.snapTo(0f)
        edge.begin(along(c))
    }

    /** The finger is at ([x], [y]). Writes into [live] where the selection is now, in pt of its page. */
    fun pull(x: Float, y: Float, live: FloatArray) {
        this.x = x
        this.y = y
        val now = underFinger()
        if (now !== over) cross(now)
        look()
        edge.move(along(over))
        follow(live)
        if (size.value != size.target || goesOn()) c.requestFrame()
    }

    private fun follow(live: FloatArray) {
        val ps = sel.slot ?: return
        val other = beside
        val r = if (size.value == 0f || other == null) 1f else 1f + (other.viewport.scale / c.viewport.scale - 1f) * size.value
        live[0] = r
        live[1] = 0f
        live[2] = 0f
        live[3] = r
        live[4] = c.toPageX(ps, x) - r * grabX
        live[5] = c.toPageY(ps, y) - r * grabY
        aim(ps, live)
        // one figure catches on its own page as it does at a handle
        sel.corners.slide(ps, grabX, grabY, live, x, y, isHere = over === c && target === ps && r == 1f)
    }

    /** The canvas the finger is over; in the gap between the halves and beside them that where it was last. */
    private fun underFinger(): CanvasEditorController {
        if (others.isEmpty()) return c
        val host = c.host ?: return over
        if (x >= 0f && y >= 0f && x < host.width && y < host.height) return c
        host.getLocationInWindow(here)
        for (i in others.indices) {
            val other = others[i]
            val view = other.host ?: continue
            if (other.isLeaving || !other.isOpened || !view.isShown) continue
            view.getLocationInWindow(there)
            val ox = here[0] + x - there[0]
            val oy = here[1] + y - there[1]
            if (ox >= 0f && oy >= 0f && ox < view.width && oy < view.height) return other
        }
        return over
    }

    private fun cross(now: CanvasEditorController) {
        leave()
        over = now
        if (now !== c) {
            beside = now
            // whatever moved there: something is about to be laid on it
            now.holdStill()
        }
        go(size, if (now === c) 0f else 1f)
        go(home, if (now.docId == c.docId) 0f else 1f)
        look()
        edge.begin(along(now))
        c.requestFrame()
    }

    private fun go(axis: SpringAxis, to: Float) {
        axis.target = to
        if (!c.motionAllowed()) axis.snapTo(to)
    }

    /** It is not over [over] any more. */
    private fun leave() {
        over.travel.frame.show(null)
        if (over !== c) over.letGo()
    }

    /** Where the canvas under the finger lies, seen from this one. */
    private fun look() {
        dx = 0f
        dy = 0f
        if (over === c) return
        c.host?.getLocationInWindow(here) ?: return
        over.host?.getLocationInWindow(there) ?: return
        dx = (here[0] - there[0]).toFloat()
        dy = (here[1] - there[1]).toFloat()
    }

    /** Looks for the page under the middle of what is pulled. */
    private fun aim(ps: PageSlot, live: FloatArray) {
        val vp = over.viewport
        val b = sel.bounds
        val mx = (b[0] + b[2]) / 2f
        val my = (b[1] + b[3]) / 2f
        val sx = c.toScreenX(ps, Affine.mapX(live, mx, my)) + dx
        val sy = c.toScreenY(ps, Affine.mapY(live, mx, my)) + dy
        val at = over.slots.getOrNull(vp.layout.nearest(vp.docX(sx), over.makeRoom.inLayout(vp.docY(sy))))?.takeUnless(over.makeRoom::isClosed)
        if (at !== target && at != null) over.requestPage(at)
        target = at
        sel.isOver(at)
        over.travel.frame.show(at?.takeIf { (over !== c || it !== ps) && it.engine?.readOnly != true })
    }

    private val isSideways get() = over.viewport.layout.mode == ScrollMode.HORIZONTAL

    private fun along(canvas: CanvasEditorController) = if (canvas.viewport.layout.mode == ScrollMode.HORIZONTAL) x + dx else y + dy

    /** Between what of the view nothing lies over. */
    private fun start(canvas: CanvasEditorController): Float = canvas.viewport.let { max(0f, (if (isSideways) it.padLeft else it.padTop) - PAD_GAP_DP * c.density) }
    private fun end(canvas: CanvasEditorController): Float =
        canvas.viewport.let { if (isSideways) min(it.width.toFloat(), it.width - it.padRight + PAD_GAP_DP * c.density) else min(it.height.toFloat(), it.height - it.padBottom + PAD_GAP_DP * c.density) }

    /** Whether the finger is at an edge where there are more pages: at the end of them it can rest without a frame. */
    private fun goesOn(): Boolean {
        val vp = over.viewport
        val depth = edge.depth(start(over), end(over))
        if (depth == 0f) edge.leave()
        if (depth == 0f || vp.layout.infinite) return false
        val sideways = isSideways
        if (sideways) vp.txRange(vp.scale, range) else vp.tyRange(vp.scale, range)
        val at = if (sideways) vp.tx else vp.ty
        return if (depth > 0f) at > range[0] else at < range[1]
    }

    /** Moves the pages of [over] on by [by] px. False at their end. */
    private fun scroll(by: Float): Boolean {
        val vp = over.viewport
        if (by == 0f || vp.layout.infinite) return false
        val sideways = isSideways
        if (sideways) vp.txRange(vp.scale, range) else vp.tyRange(vp.scale, range)
        val before = if (sideways) vp.tx else vp.ty
        val after = if (by > 0f) max(min(before, range[0]), before - by) else min(max(before, range[1]), before - by)
        if (after == before) return false
        if (sideways) vp.tx = after else vp.ty = after
        over.onMovedUnderHold()
        over.onViewportChanged()
        return true
    }

    /** A frame of whatever goes on by itself. */
    fun step(dt: Float): Boolean {
        var again = false
        if (isOn) {
            var moved = false
            if (size.value != size.target || size.velocity != 0f) {
                size.step(dt, 1e-3f, 1e-2f)
                moved = true
                again = true
            }
            val a = start(over)
            val b = end(over)
            if (scroll(edge.speed(a, b, dt) * dt)) moved = true
            if (goesOn()) again = true
            if (home.value != home.target || home.velocity != 0f) {
                home.step(dt, 0.004f, 0.05f)
                c.host?.invalidateOverlay()
                again = true
            }
            if (moved) {
                look()
                follow(sel.live)
                sel.moved()
            }
        }
        if (frame.step(dt)) again = true
        for (i in arrivals.indices) {
            val arrival = arrivals[i]
            if (arrival.to !== c || !arrival.glide.isRunning) continue
            arrival.glide.step(dt)
            c.host?.invalidateOverlay()
            again = true
        }
        return again
    }

    /** It does not hang on the finger any more. */
    fun end() {
        if (!isOn) return
        leave()
        isOn = false
        others = emptyList()
        size.snapTo(0f)
        home.snapTo(0f)
        over = c
        target = null
        beside = null
        c.host?.invalidateOverlay()
    }

    // ------------------------------------------------------------------ let go

    /** The selection is let go where it is shown: [placed] says where that is, in pt of its page. */
    fun drop(placed: FloatArray) {
        val from = sel.slot
        val to = over
        val slot = target
        val source = from?.engine
        // the page may not have been needed until now
        val page = slot?.let(to::loadNow)
        val fingerX = x + dx
        val fingerY = y + dy
        val shown = if (from == null || slot == null) null else shown(from, to, slot, placed)
        end()
        if (from == null || source == null || slot == null || page == null || page.readOnly || to.readOnly || shown == null) {
            c.feel(Tick.REJECT)
            if (page?.readOnly == true) to.readOnlyPageTouched(slot)
            return sel.flyHome()
        }
        val isHere = slot === from && to === c
        val m = if (isHere && sel.corners.isSliding) Affine.translate(sel.live[4], sel.live[5])
        else Affine.translate(to.toPageX(slot, fingerX) - grabX, to.toPageY(slot, fingerY) - grabY)
        settle(m, slot, stays = isHere)
        val off = FloatArray(6)
        Affine.invert(m, off)
        Affine.concat(shown, off, off)
        if (isHere) return sel.settle(m, off)
        c.feel(Tick.SNAP)
        SharedPages.finishTyping(c.docId, listOf(from.id))
        SharedPages.finishTyping(to.docId, listOf(slot.id))
        SharedPages.dropPulls(c.docId)
        SharedPages.dropPulls(to.docId)
        if (to !== c) to.selectionState.clear()
        val picture = sel.picture() ?: return sel.flyHome()
        val arrival = SelectionArrival(picture, source, to, slot, page, m, off)
        when {
            to.docId != c.docId -> copy(arrival)
            page === source -> {
                if (!sel.move(m)) return sel.flyHome()
                sel.giveAway()
                to.onEngaged?.invoke()
                arrival.isTaken(picture.ids, since = null)
            }
            else -> {
                sel.handOver()
                if (to !== c) to.onEngaged?.invoke()
                carry(arrival)
            }
        }
    }

    /** What is [placed] so on the page [from], in pt of the page [slot] of [to]. */
    private fun shown(from: PageSlot, to: CanvasEditorController, slot: PageSlot, placed: FloatArray): FloatArray {
        val s = to.viewport.scale
        val k = c.viewport.scale / s
        val x = (c.toScreenX(from, 0f) + dx - to.toScreenX(slot, 0f)) / s
        val y = (c.toScreenY(from, 0f) + dy - to.toScreenY(slot, 0f)) / s
        return Affine.concat(floatArrayOf(k, 0f, 0f, k, x, y), placed)
    }

    /**
     * [m] takes the selection to the page [slot]: corrects it so that all of it lies there that has room.
     * What [stays] on its page lies where it is let go, over the edge as well; only when its middle is not
     * on the page any more it comes back as far as it reached over the edge before.
     */
    private fun settle(m: FloatArray, slot: PageSlot, stays: Boolean) {
        if (slot.infinite) return
        val b = sel.bounds
        val x = (b[0] + b[2]) / 2f + m[4]
        val y = (b[1] + b[3]) / 2f + m[5]
        if (stays && x in 0f..slot.entity.width && y in 0f..slot.entity.height) return
        val l = if (stays) min(0f, b[0]) else 0f
        val t = if (stays) min(0f, b[1]) else 0f
        val r = if (stays) max(slot.entity.width, b[2]) else slot.entity.width
        val o = if (stays) max(slot.entity.height, b[3]) else slot.entity.height
        m[4] += SelectionLanding.into(b[0] + m[4], b[2] + m[4], l, r)
        m[5] += SelectionLanding.into(b[1] + m[5], b[3] + m[5], t, o)
    }

    /** From where what [m] does to the selection of [ps] leaves it there again, if its middle is not on the page any more. */
    fun backOnto(ps: PageSlot, m: FloatArray): FloatArray {
        val back = Affine.identity()
        if (ps.infinite) return back
        val b = sel.bounds
        val box = FloatArray(4)
        Affine.mapBounds(m, b[0], b[1], b[2], b[3], box)
        val w = ps.entity.width
        val h = ps.entity.height
        if ((box[0] + box[2]) / 2f in 0f..w && (box[1] + box[3]) / 2f in 0f..h) return back
        back[4] = SelectionLanding.into(box[0], box[2], 0f, w)
        back[5] = SelectionLanding.into(box[1], box[3], 0f, h)
        return back
    }

    /** To another page of this notebook. */
    private fun carry(arrival: SelectionArrival) {
        arrivals += arrival
        if (arrival.to !== c) arrival.to.travel.arrivals += arrival
        arrival.to.requestFrame()
        arrival.to.host?.invalidateOverlay()
        write(arrival)
    }

    private fun write(arrival: SelectionArrival) {
        if (SharedPages.movesLines(c.docId)?.defer(undo = false) { write(arrival) } == true) return
        c.makeRoom.carry(arrival.source, arrival.page, arrival.picture.ids, arrival.matrix, arrival)
    }

    /** To another notebook, the files of its images first. The original is where it was. */
    private fun copy(arrival: SelectionArrival) {
        val to = arrival.to
        val assets = arrival.picture.assets
        to.travel.arrivals += arrival
        to.requestFrame()
        // that half is the one that is used now, and nothing is selected in this one any more
        to.onEngaged?.invoke()
        sel.clear()
        if (assets.isEmpty()) return arrival.copyNow()
        to.scope.launch {
            val complete = withContext(Dispatchers.IO) { assets.all { to.app.files.ensureAsset(to.docId, it, c.docId) } }
            if (complete) {
                arrival.copyNow()
            } else {
                arrival.gone()
                to.message(R.string.canvas_image_import_failed)
            }
        }
    }

    // ------------------------------------------------------------------ on its way

    fun remove(arrival: SelectionArrival) {
        arrivals -= arrival
        c.host?.invalidateOverlay()
        c.host?.invalidatePages()
    }

    /** What is selected on [ps] is on its way from there or to there, and nobody shows it on the page. */
    fun lifts(ps: PageSlot): Boolean {
        for (i in arrivals.indices) if (arrivals[i].lifts(c, ps)) return true
        return false
    }

    /** [ps] has to stay open. */
    fun holds(ps: PageSlot): Boolean = lifts(ps) || over.travel.let { isOn && over === c && target === ps }

    fun onPageGone(ps: PageSlot) {
        frame.forget(ps)
        if (target === ps) target = null
        for (arrival in arrivals.filter { it.target === ps && it.to === c }) arrival.gone()
    }

    fun say(text: String) {
        // the same words again are said again
        spoken = if (text == spoken) "$text " else text
    }

    /** What was said is not true any more. */
    fun hush() {
        spoken = ""
    }

    // ------------------------------------------------------------------ drawing

    /** The overlay shows something of it. */
    val isSeen: Boolean get() = isOn || arrivals.isNotEmpty() || frame.isSeen

    /** On the overlay of this canvas, below its selection. */
    fun draw(canvas: Canvas) {
        frame.draw(canvas)
        if (above == null) drawArrivals(canvas)
    }

    /** Something of this canvas lies above both halves. */
    val isAbove: Boolean get() = arrivals.isNotEmpty() || sel.isCarried

    /** That, in px of this canvas. */
    fun drawAbove(canvas: Canvas) {
        drawArrivals(canvas)
        if (sel.isCarried) sel.drawCarried(canvas)
    }

    private fun drawArrivals(canvas: Canvas) {
        for (i in arrivals.indices) if (arrivals[i].to === c) arrivals[i].draw(canvas)
    }

    private companion object {
        /** The padding of the view begins this far below the pills at the top and above the toolbar. */
        const val PAD_GAP_DP = 12f
    }
}

/**
 * What was let go over the page [target] of [to] and is not there yet for good. Its picture lies where
 * it will be. When it has [arrived] it is selected there, unless somebody writes there already.
 */
internal class SelectionArrival(
    val picture: SelectionPicture,
    val source: EnginePage,
    val to: CanvasEditorController,
    val target: PageSlot,
    val page: EnginePage,
    /** From its page to where it lies on the other one. */
    val matrix: FloatArray,
    off: FloatArray,
) : RoomArrival {
    private val from = picture.slot
    private val c = picture.c
    val glide = Glide().apply { begin(off, to.viewport.scale, to.motionAllowed()) }
    private val drawn = FloatArray(6)
    private val isCopy get() = to.docId != c.docId

    /** Its elements on the other page; none before they are there. */
    private var copies = LongArray(0)

    /** The first state of that page with them selected; null when they are not. */
    private var since: Long? = null

    fun lifts(canvas: CanvasEditorController, ps: PageSlot): Boolean = !isCopy && canvas === c && ps === from || copies.isNotEmpty() && canvas === to && ps === target

    fun draw(canvas: Canvas) = picture.draw(canvas, to, target, Affine.concat(glide.at(drawn), matrix, drawn))

    private val isOpen get() = !to.isDisposed && to.slot(target.id) === target && target.engine === page

    /**
     * The copies are on the other page; the tiles do without them as long as the picture lies there. What
     * the hand has selected on that page meanwhile stays selected, and the tiles show them at once.
     */
    override fun copied(target: EnginePage, copies: LongArray) {
        this.copies = copies
        since = null
        if (to.selectionState.slot === this.target) return
        to.engineCall { NativeEngine.selectIds(target.handle, copies, FloatArray(4)) }
        since = to.engineCall { NativeEngine.pageBoxesRevision(target.handle) }
        if (isOpen && picture.sprite != null) to.skipSelected(this.target, true)
    }

    override fun arrived() {
        // what its tiles did without is not there any more; what is selected there by now is
        if (!isCopy && c.selectionState.slot !== from) c.skipSelected(from, false)
        gone()
        if (!isOpen) return
        if (to.selectionState.slot != null) return showsAgain(to, target, page)
        isTaken(copies, since.takeIf { picture.sprite != null })
        if (to.input.isBusy || to.textEditor.isEditing || to.readOnly || to.isLeaving) to.selectionState.clear()
        if (!isCopy) to.travel.say(to.context.getString(R.string.selection_moved, target.index + 1))
    }

    /** It is selected where it lies now, as [ids]. */
    fun isTaken(ids: LongArray, since: Long?) {
        if (to !== c) for (asset in picture.assets) to.images.borrow(c.images, c.docId, to.docId, asset)
        to.selectionState.take(target, ids, picture, matrix, glide, since)
    }

    /** Something else is selected in [canvas] by now: its page [ps] shows what lies there like everything else, selected only what the hand has selected. */
    private fun showsAgain(canvas: CanvasEditorController, ps: PageSlot, page: EnginePage) {
        if (canvas.selectionState.slot !== ps) {
            canvas.engineCall { NativeEngine.selectionClear(page.handle, FloatArray(4)) }
            canvas.skipSelected(ps, false)
        }
        canvas.tiles.invalidate(ps.slot, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        canvas.refreshBoxes(ps, force = true)
        canvas.invalidate()
    }

    /** Lays the copy into the other notebook, where the files of its images are by now. */
    fun copyNow() {
        val dirty = FloatArray(4)
        val copies = if (!isOpen || from.engine !== source) null else to.engineCall { NativeEngine.pageCopyElements(source.handle, picture.ids, page.handle, matrix, dirty) }
        if (copies == null || copies.isEmpty()) {
            to.feel(Tick.REJECT)
            return gone()
        }
        copied(page, copies)
        to.applied(target, dirty, 1)
        // the line around it has done what it was drawn for, and undo beside it goes on where it was
        c.input.dropLoop()
        arrived()
        to.emit(EditorEvent.Message(to.context.getString(R.string.selection_copied, to.document.value?.title?.ifBlank { null } ?: to.context.getString(R.string.editor_untitled))))
    }

    /** It could not be written: it is where it was, selected as before unless something else is by now. */
    override fun failed() {
        val shown = Affine.concat(glide.at(FloatArray(6)), matrix)
        gone()
        if (copies.isNotEmpty() && isOpen) showsAgain(to, target, page)
        c.feel(Tick.REJECT)
        if (c.isDisposed || from.engine !== source || c.slot(from.id) !== from) return
        if (c.selectionState.slot != null) return showsAgain(c, from, source)
        // where it is shown now, in pt of its own page
        val s = c.viewport.scale
        val k = to.viewport.scale / s
        var dx = 0
        var dy = 0
        if (to !== c) {
            val a = IntArray(2)
            val b = IntArray(2)
            to.host?.getLocationInWindow(a)
            c.host?.getLocationInWindow(b)
            dx = a[0] - b[0]
            dy = a[1] - b[1]
            c.onEngaged?.invoke()
        }
        val off = floatArrayOf(k, 0f, 0f, k, (dx + to.toScreenX(target, 0f) - c.toScreenX(from, 0f)) / s, (dy + to.toScreenY(target, 0f) - c.toScreenY(from, 0f)) / s)
        val way = Glide().apply { begin(Affine.concat(off, shown), s, c.motionAllowed()) }
        c.selectionState.take(from, picture.ids, picture, Affine.identity(), way, picture.since, isBack = true)
    }

    /** Its picture goes. */
    fun gone() {
        c.travel.remove(this)
        if (to !== c) to.travel.remove(this)
    }
}
