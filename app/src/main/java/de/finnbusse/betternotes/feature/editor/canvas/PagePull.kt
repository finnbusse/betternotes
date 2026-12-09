package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.Paint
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
 * default paper for that position (the same path as "add page") and glides to it.
 *
 * Only a held one-finger drag that started while the view rested at the end counts: never the
 * stylus, a pinch, the momentum of a fling, read mode, whiteboards or while text is edited.
 * Per-event work is arithmetic on fields; nothing allocates or touches the disk.
 */
internal class PagePull(private val c: CanvasEditorController) {
    enum class Phase { IDLE, PULLING, ARMED, ADDING }

    var phase = Phase.IDLE
        private set

    /** The current drag may become a pull. */
    private var eligible = false

    /** Finger travel (px) beyond the end of the document since the drag began; negative = back into it. */
    private var pull = 0f

    /** Page count when the pull was released (the indicator hides once the new page is laid out). */
    private var countAtRelease = 0

    /** 0 = pulling look, 1 = release look; follows [Phase.ARMED] with a spring. */
    private val armedLook = SpringAxis(stiffness = 700f, dampingRatio = 0.72f)

    private val range = FloatArray(2)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()

    private val threshold: Float get() = THRESHOLD_DP * c.density

    /** Pull progress 0 … 1 (1 = release adds a page). */
    val progress: Float get() = (pull / threshold).coerceIn(0f, 1f)

    /** True while the indicator is on screen or still settling. */
    val isActive: Boolean get() = phase != Phase.IDLE

    /** True while a released pull waits for its page: the view stays where it is (no spring back). */
    val holdsView: Boolean get() = phase == Phase.ADDING

    /** A pan began. [finger]: a single finger drags; [wasMoving]: a fling or spring was still running. */
    fun begin(finger: Boolean, wasMoving: Boolean) {
        if (phase == Phase.ADDING) {
            eligible = false
            return
        }
        pull = 0f
        phase = Phase.IDLE
        armedLook.snapTo(0f)
        eligible = finger && !wasMoving && allowed() && restsAtEnd()
    }

    private fun allowed(): Boolean {
        val l = c.viewport.layout
        return !c.readOnly && !l.infinite && l.count > 0 && c.document.value?.type != DocumentType.WHITEBOARD &&
            !c.textEditor.isEditing
    }

    private val vertical: Boolean get() = c.viewport.layout.mode == ScrollMode.VERTICAL

    /** The view rests at the end of the document along the scroll axis. */
    private fun restsAtEnd(): Boolean {
        val vp = c.viewport
        val tolerance = 2f * c.density
        if (vertical) vp.tyRange(vp.scale, range) else vp.txRange(vp.scale, range)
        val t = if (vertical) vp.ty else vp.tx
        return t <= range[0] + tolerance && t >= range[0] - tolerance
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
            if (next == Phase.ARMED) c.haptic()
            phase = next
            armedLook.target = if (next == Phase.ARMED) 1f else 0f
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
            if (phase != Phase.ADDING) reset()
            return false
        }
        phase = Phase.ADDING
        countAtRelease = c.viewport.layout.count
        c.addPageFromPull()
        return true
    }

    /** The page was added (or adding failed): the indicator goes away. */
    fun finish() {
        if (phase == Phase.ADDING) reset()
    }

    private fun reset() {
        pull = 0f
        phase = Phase.IDLE
        armedLook.snapTo(0f)
        c.host?.invalidateOverlay()
    }

    /** Advances the settle animation; true while it still moves. */
    fun step(dt: Float): Boolean = isActive && armedLook.step(dt, 0.002f, 0.02f)

    /** Draws the indicator in the space revealed beyond the last page (view px). */
    fun draw(canvas: Canvas) {
        if (phase == Phase.IDLE) return
        val vp = c.viewport
        val l = vp.layout
        if (l.count == 0 || (phase == Phase.ADDING && l.count != countAtRelease)) return
        val colors = c.colors
        val d = c.density
        val last = l.count - 1
        val p = if (phase == Phase.ADDING) 1f else progress
        val look = if (phase == Phase.ADDING) 1f else armedLook.value.coerceIn(0f, 1.2f)
        val armed = look.coerceIn(0f, 1f)
        // grows with the pull; a small pop while it settles into the release state
        val vertical = vertical
        // the space the pull revealed between the last page and the chrome-covered edge
        val edge = if (vertical) vp.screenY(l.bottom(last)) else vp.screenX(l.right(last))
        val open = if (vertical) vp.height - vp.padBottom - edge else vp.width - vp.padRight - edge
        // grows with the pull (never wider than the gap); a small pop while it settles into the release state
        val full = RADIUS_DP * d * (0.72f + 0.28f * p) * (1f + 0.08f * sin(PI.toFloat() * armed) + 0.4f * max(0f, look - 1f))
        val radius = min(full, open / 2f - GAP_DP * d / 2f)
        if (radius < 6f * d) return
        val cx = if (vertical) vp.screenX(l.centerX(last)) else edge + open / 2f
        val cy = if (vertical) edge + open / 2f else vp.focusY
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
        // plus
        val arm = radius * 0.36f
        stroke.strokeWidth = 2f * d
        stroke.color = blend(colors.pullContent, colors.onInk, armed)
        stroke.alpha = (255 * alpha).toInt()
        canvas.drawLine(cx - arm, cy, cx + arm, cy, stroke)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, stroke)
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
            input.pull.finish()
            message(R.string.canvas_pull_failed)
            onViewportSettled()
            return@launch
        }
        val shown = scrollToPageId(page.id)
        input.pull.finish()
        if (!shown) onViewportSettled()
    }
}
