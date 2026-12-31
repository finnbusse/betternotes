package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ScrollMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.PI
import kotlin.math.sin

/**
 * "Pull for a new page": at the end of a paged document (after the last page: upwards when
 * scrolling vertically, to the left when paging sideways) the rubber band continues into a pull.
 * A small plus in a circle follows the pull and fills; past [THRESHOLD_DP] of finger travel it
 * ticks once and settles into its release state, and letting go adds a page with the document's
 * default paper for that position (the same path as "add page"): the circle opens into the page
 * while the view glides there. Nobody waits for that: whoever touches finds the page as it is.
 *
 * Only a held one-finger drag that started while the view rested at the end counts: never the
 * stylus, a pinch, the momentum of a fling, read mode, whiteboards or while text is edited.
 * Per-event work is arithmetic on fields; nothing allocates or touches the disk.
 */
internal class PagePull(private val c: CanvasEditorController) {
    enum class Phase {
        IDLE,
        PULLING,
        ARMED,

        /** Let go; the page is on its way into the document. */
        ADDING,

        /** The page is there and opens out of the circle. */
        OPENING,

        /** Nothing came of it: the circle goes. */
        CLOSING,
    }

    var phase = Phase.IDLE
        private set

    /** The current drag may become a pull. */
    private var eligible = false

    /** What has pulled the page until now was no finger, and the one that takes it from there goes on with it: once. */
    var isOffered = false

    /** Finger travel (px) beyond the end of the document since the drag began; negative = back into it. */
    private var pull = 0f

    /** Page count when the pull was released: the page after these is the one that was pulled. */
    private var countAtRelease = 0

    /** The circle when the pull ended: its middle in the document (pt), its radius (px) and how far it was filled. */
    private var atX = 0f
    private var atY = 0f
    private var radiusAtRelease = 0f
    private var progressAtRelease = 0f

    /** 0 = the circle, 1 = the page that came out of it. */
    private val opened = SpringAxis(stiffness = 380f, dampingRatio = 0.9f)

    /** 1 = the circle, 0 = gone. */
    private val left = SpringAxis(stiffness = 700f, dampingRatio = 1f)

    /** 0 = pulling look, 1 = release look; follows [Phase.ARMED] with a spring. */
    private val armedLook = SpringAxis(stiffness = 700f, dampingRatio = 0.72f)

    private val range = FloatArray(2)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()
    private val shape = RectF()
    private val path = Path()

    /** Middle and radius (px) of the circle now ([place]). */
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f

    private val threshold: Float get() = THRESHOLD_DP * c.density

    /** Pull progress 0 … 1 (1 = release adds a page). */
    val progress: Float get() = (pull / threshold).coerceIn(0f, 1f)

    /** True while the indicator is on screen or still settling. */
    val isActive: Boolean get() = phase != Phase.IDLE

    /** The indicator is drawn above everything on the page. */
    val isDrawnAbove: Boolean get() = isActive && phase != Phase.OPENING

    /** True while a released pull waits for its page: the view stays where it is (no spring back). */
    val holdsView: Boolean get() = phase == Phase.ADDING

    /** A pan began. [finger]: a single finger drags; [wasMoving]: a fling or spring was still running. */
    fun begin(finger: Boolean, wasMoving: Boolean) {
        if (phase == Phase.ADDING) {
            eligible = false
            return
        }
        land()
        pull = 0f
        phase = Phase.IDLE
        armedLook.snapTo(0f)
        eligible = finger && allowed() && (if (isOffered) isAtEnd(orBeyond = true) else !wasMoving && isAtEnd())
        isOffered = false
    }

    private fun allowed(): Boolean {
        val l = c.viewport.layout
        return !c.readOnly && !l.infinite && l.count > 0 && c.document.value?.type != DocumentType.WHITEBOARD &&
            !c.textEditor.isEditing
    }

    private val vertical: Boolean get() = c.viewport.layout.mode == ScrollMode.VERTICAL

    /** The view is at the end of the document along the scroll axis, or also [orBeyond] it. */
    private fun isAtEnd(orBeyond: Boolean = false): Boolean {
        val vp = c.viewport
        val tolerance = 2f * c.density
        if (vertical) vp.tyRange(vp.scale, range) else vp.txRange(vp.scale, range)
        val t = if (vertical) vp.ty else vp.tx
        return t <= range[0] + tolerance && (orBeyond || t >= range[0] - tolerance)
    }

    /**
     * The drag moved by ([dx], [dy]) px (already applied to the viewport). [single] is false once a
     * second finger joined (a pinch or a two-finger pan): the pull ends for this gesture.
     */
    fun move(dx: Float, dy: Float, single: Boolean) {
        if (!eligible) return
        if (!single) {
            eligible = false
            reset()
            return
        }
        pull -= if (vertical) dy else dx
        if (pull < -BACK_OUT_DP * c.density) {
            // the drag went back into the document: no pull in this gesture any more
            eligible = false
            reset()
            return
        }
        val next = when {
            pull <= 0f -> Phase.IDLE
            pull >= threshold -> Phase.ARMED
            // a little hysteresis so the state does not flicker at the threshold
            phase == Phase.ARMED && pull >= threshold - HYSTERESIS_DP * c.density -> Phase.ARMED
            else -> Phase.PULLING
        }
        if (next != phase) {
            if (next == Phase.ARMED) c.feel(Tick.THRESHOLD)
            phase = next
            val look = if (next == Phase.ARMED) 1f else 0f
            if (c.motionAllowed()) armedLook.target = look else armedLook.snapTo(look)
            c.requestFrame()
        }
    }

    /**
     * The drag ended. [release]: the finger lifted normally (not cancelled). Returns true when a
     * page is being added (the caller must not fling or spring back).
     */
    fun end(release: Boolean): Boolean {
        val commit = eligible && release && phase == Phase.ARMED
        eligible = false
        if (!commit) {
            if (phase == Phase.PULLING || phase == Phase.ARMED) close()
            return false
        }
        place(1f, 1f)
        keepPlace(1f)
        phase = Phase.ADDING
        countAtRelease = c.viewport.layout.count
        c.addPageFromPull()
        return true
    }

    /** The page is in the document and in the layout: it opens out of the circle. */
    fun open() {
        if (phase != Phase.ADDING) return
        phase = Phase.OPENING
        opened.snapTo(0f)
        opened.target = 1f
        if (c.motionAllowed() && !c.input.needsStillPage) c.requestFrame() else land()
    }

    /** No page came. */
    fun fail() {
        if (phase == Phase.ADDING) close()
    }

    /** The page is wanted as it is: it is open, and a circle that was going is gone. */
    fun land() {
        val isThere = phase == Phase.ADDING && c.viewport.layout.count != countAtRelease
        if (phase != Phase.OPENING && phase != Phase.CLOSING && !isThere) return
        reset()
        c.host?.invalidatePages()
    }

    /** The circle goes where it is, together with the space it stands in. */
    private fun close() {
        if (phase != Phase.ADDING) {
            place(progress, armedLook.value.coerceIn(0f, 1.2f))
            keepPlace(progress)
        }
        if (radius < 1f || !c.motionAllowed()) return reset()
        eligible = false
        phase = Phase.CLOSING
        left.snapTo(1f)
        left.target = 0f
        c.requestFrame()
    }

    private fun reset() {
        pull = 0f
        phase = Phase.IDLE
        armedLook.snapTo(0f)
        c.host?.invalidateOverlay()
    }

    /** Advances what moves by itself; true while it still does. */
    fun step(dt: Float): Boolean = when (phase) {
        Phase.IDLE -> false
        Phase.OPENING -> {
            // the page alone changes; at the end it is a page like the others
            if (opened.step(dt, 0.002f, 0.02f)) c.host?.invalidatePages() else land()
            isActive
        }
        Phase.CLOSING -> {
            if (left.step(dt, 0.02f, 0.5f)) c.host?.invalidateOverlay() else reset()
            isActive
        }
        else -> armedLook.step(dt, 0.002f, 0.02f).also { if (it) c.host?.invalidateOverlay() }
    }

    /** Puts the circle ([cx], [cy], [radius]) into the space the pull revealed beyond the last page; [look] as in [armedLook]. */
    private fun place(p: Float, look: Float) {
        val vp = c.viewport
        val l = vp.layout
        val d = c.density
        val last = l.count - 1
        val armed = look.coerceIn(0f, 1f)
        val vertical = vertical
        // the space the pull revealed between the last page and the chrome-covered edge
        val edge = if (vertical) vp.screenY(l.bottom(last)) else vp.screenX(l.right(last))
        val open = if (vertical) vp.height - vp.padBottom - edge else vp.width - vp.padRight - edge
        // grows with the pull (never wider than the gap); a small pop while it settles into the release state
        val full = RADIUS_DP * d * (0.72f + 0.28f * p) * (1f + 0.08f * sin(PI.toFloat() * armed) + 0.4f * max(0f, look - 1f))
        radius = min(full, open / 2f - GAP_DP * d / 2f).let { if (it < 6f * d) 0f else it }
        cx = if (vertical) vp.screenX(l.centerX(last)) else edge + open / 2f
        cy = if (vertical) edge + open / 2f else vp.focusY
    }

    private fun keepPlace(p: Float) {
        atX = c.viewport.docX(cx)
        atY = c.viewport.docY(cy)
        radiusAtRelease = radius
        progressAtRelease = p
    }

    /** Draws the indicator in the space revealed beyond the last page (view px). */
    fun draw(canvas: Canvas) {
        val vp = c.viewport
        val l = vp.layout
        if (!isDrawnAbove || l.count == 0 || (phase == Phase.ADDING && l.count != countAtRelease)) return
        val colors = c.colors
        val d = c.density
        val adding = phase == Phase.ADDING
        val p = if (adding) 1f else if (phase == Phase.CLOSING) progressAtRelease else progress
        val look = if (adding) 1f else armedLook.value.coerceIn(0f, 1.2f)
        val armed = look.coerceIn(0f, 1f)
        if (phase == Phase.CLOSING) {
            cx = vp.screenX(atX)
            cy = vp.screenY(atY)
            radius = radiusAtRelease * left.value.coerceIn(0f, 1f)
        } else {
            place(p, look)
        }
        if (radius <= 0f) return
        val alpha = (p * 2.5f).coerceIn(0f, 1f)
        // disc: the floating surface, turning ink in the release state
        fill.color = blend(colors.pullSurface, colors.ink, armed)
        fill.alpha = (255 * alpha).toInt()
        fill.setShadowLayer(4f * d, 0f, 1.5f * d, withAlpha(colors.pullShadow, alpha))
        canvas.drawCircle(cx, cy, radius, fill)
        fill.clearShadowLayer()
        stroke.strokeWidth = d
        stroke.color = colors.pullOutline
        stroke.alpha = ((colors.pullOutline ushr 24) * alpha * (1f - armed)).toInt()
        if (stroke.alpha > 0) canvas.drawCircle(cx, cy, radius - d / 2f, stroke)
        // progress ring: fills as the pull approaches the threshold
        if (armed < 1f) {
            val ringR = radius - 1.75f * d
            stroke.strokeWidth = 2f * d
            stroke.color = colors.pullContent
            stroke.alpha = (255 * alpha * (1f - armed)).toInt()
            oval.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
            canvas.drawArc(oval, -90f, 360f * p, false, stroke)
        }
        drawPlus(canvas, cx, cy, radius, blend(colors.pullContent, colors.onInk, armed), alpha)
    }

    private fun drawPlus(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int, alpha: Float) {
        val arm = radius * 0.36f
        stroke.strokeWidth = 2f * c.density
        stroke.color = color
        stroke.alpha = (255 * alpha).toInt()
        canvas.drawLine(x - arm, y, x + arm, y, stroke)
        canvas.drawLine(x, y - arm, x, y + arm, stroke)
    }

    // ------------------------------------------------------------------ the page that opens

    /** [ps] is the page that was pulled, and not all of it is seen yet. */
    fun isOpening(ps: PageSlot): Boolean = (phase == Phase.OPENING || phase == Phase.ADDING) && ps.index == countAtRelease

    /**
     * What is seen of the page that lies at [l], [t], [r], [b] (view px): it comes out from behind the
     * circle, which draws in where it was let go. [page] draws the page into it, on [paper] where that
     * does not reach yet.
     */
    inline fun drawOpening(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, paper: Int, page: () -> Unit) {
        val vp = c.viewport
        val p = if (phase == Phase.OPENING) opened.value.coerceIn(0f, 1f) else 0f
        val x = vp.screenX(atX)
        val y = vp.screenY(atY)
        val from = radiusAtRelease
        shape.set(x - from + (l - x + from) * p, y - from + (t - y + from) * p, x + from + (r - x - from) * p, y + from + (b - y - from) * p)
        val corner = from * (1f - p)
        fill.color = paper
        fill.setShadowLayer(4f * c.density, 0f, 1.5f * c.density, withAlpha(c.colors.pullShadow, 1f))
        canvas.drawRoundRect(shape, corner, corner, fill)
        fill.clearShadowLayer()
        path.rewind()
        path.addRoundRect(shape, corner, corner, Path.Direction.CW)
        canvas.clipPath(path)
        page()
        val disc = from * (1f - 2.5f * p)
        if (disc > 0f) {
            fill.color = c.colors.ink
            canvas.drawCircle(x, y, disc, fill)
            drawPlus(canvas, x, y, disc, c.colors.onInk, 1f)
        }
    }

    private fun withAlpha(argb: Int, alpha: Float): Int = (((argb ushr 24) * alpha).toInt() shl 24) or (argb and 0xFFFFFF)

    private fun blend(a: Int, b: Int, t: Float): Int {
        if (t <= 0f) return a
        if (t >= 1f) return b
        var out = 0
        var shift = 0
        while (shift < 32) {
            val x = (a ushr shift) and 0xFF
            val y = (b ushr shift) and 0xFF
            out = out or ((x + (y - x) * t).toInt().coerceIn(0, 255) shl shift)
            shift += 8
        }
        return out
    }

    companion object {
        /** Finger travel beyond the end that adds a page on release. */
        const val THRESHOLD_DP = 96f
        const val RADIUS_DP = 20f
        const val GAP_DP = 10f
        const val HYSTERESIS_DP = 12f
        const val BACK_OUT_DP = 24f
    }
}

/** Adds a page at the end of the document for a released pull and glides to it. */
internal fun CanvasEditorController.addPageFromPull() {
    scope.launch {
        val page = try {
            app.pages.addPage(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // a full disk or a closed database: nothing changed, say so and spring back
            null
        }
        if (page == null) {
            input.pull.fail()
            message(R.string.canvas_pull_failed)
            onViewportSettled()
            return@launch
        }
        feel(Tick.CONFIRM)
        val shown = scrollToPageId(page.id)
        input.pull.open()
        if (!shown) onViewportSettled()
    }
}
