package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import kotlin.math.max
import kotlin.math.min

/**
 * A place above the page for ink that is not in the tiles yet and for what else follows the pen. It
 * is drawn on its own: a frame in which only the pen has moved costs the surroundings of the pen,
 * not the window.
 */
internal interface InkSurface {
    /**
     * Shows the ink as it is in the next frame, all of which lies inside [area] (px of the canvas
     * view); false when that is not possible now.
     */
    fun draw(area: Rect): Boolean

    /** Shows nothing from the next frame on. */
    fun hide()
}

/**
 * The ink as a view of the window, beside the one all of Compose is drawn in and above it. Inside
 * of Compose a small view does not help: whatever it changes is a change of the Compose view, and
 * the whole window is drawn again. In the same window it has to stay, for the highlighter mixes
 * with what is under it.
 *
 * The view is laid out once, [width] by [height] px, and then only moved and scaled by powers of
 * two: another size would be a change of its parent, which is as large as the window. [ink] draws
 * in px of the [canvasView], and is told what the view covers of it.
 */
internal class InkView(
    private val canvasView: View,
    private val width: Int = SIZE_PX,
    private val height: Int = SIZE_PX,
    private val ink: (Canvas, Rect) -> Unit,
) : InkSurface {
    private val view = LayerView(canvasView.context, Count.DRAW_OVERLAY, ::paint).apply {
        pivotX = 0f
        pivotY = 0f
        // A view this small would tell the display that a lower frame rate is enough for it.
        if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
    }
    private var shown = false

    /** What the view covers, in px of the canvas view: whole ones, so ink looks the same here and there. */
    private val place = Rect()
    private val canvasAt = IntArray(2)
    private val contentAt = IntArray(2)
    private val removal = Runnable { if (!canvasView.isAttachedToWindow) (view.parent as? ViewGroup)?.removeView(view) }

    fun attach() {
        if (view.parent != null) return
        val content = canvasView.rootView.findViewById<View>(android.R.id.content) as? FrameLayout ?: return
        @Suppress("RtlHardcoded")
        content.addView(view, FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.LEFT))
    }

    /** The canvas leaves the window, perhaps while the window goes through its views: the view follows after that. */
    fun detach() {
        hide()
        view.post(removal)
    }

    /** The view is part of the window and has its place in it. */
    val isReady: Boolean get() = view.isAttachedToWindow && view.width == width && view.height == height

    /** Asks for a frame in which the ink is drawn again where it is. */
    fun invalidate() = view.invalidate()

    override fun draw(area: Rect): Boolean {
        if (!isReady) return false
        val content = view.parent as? View ?: return false
        val w = step(width, area.width())
        val h = step(height, area.height())
        if (w != place.width() || h != place.height() || !place.contains(area)) {
            // around the ink, so that it can go on in every direction before the view has to follow
            place.set(0, 0, w, h)
            place.offset(area.centerX() - w / 2, area.centerY() - h / 2)
        }
        canvasView.getLocationInWindow(canvasAt)
        content.getLocationInWindow(contentAt)
        view.translationX = (canvasAt[0] - contentAt[0] + place.left - view.left).toFloat()
        view.translationY = (canvasAt[1] - contentAt[1] + place.top - view.top).toFloat()
        view.scaleX = w / width.toFloat()
        view.scaleY = h / height.toFloat()
        shown = true
        view.invalidate()
        return true
    }

    override fun hide() {
        if (!shown) return
        shown = false
        view.invalidate()
    }

    private fun paint(canvas: Canvas) {
        if (!shown) return
        canvas.scale(1f / view.scaleX, 1f / view.scaleY)
        canvas.translate(-place.left.toFloat(), -place.top.toFloat())
        ink(canvas, place)
    }

    private fun step(from: Int, px: Int): Int {
        var size = from
        while (size < px) size *= 2
        return size
    }

    private companion object {
        /** Holds a few letters at a time on a tablet. */
        const val SIZE_PX = 256
    }
}

/** Whether something lies over a part of the canvas (px of its view). */
internal fun interface Covered {
    fun over(left: Float, top: Float, right: Float, bottom: Float): Boolean
}

/** A slanted box is looked at in pieces of this length, px, or as long as it is wide. */
private const val PIECE_PX = 16f

/**
 * Whether [covered] says no for a box that lies slanted: it begins at ([x], [y]), goes [length] px in
 * the direction ([ux], [uy]) and reaches from [low] to [high] px to the right of that way.
 */
internal fun isFree(x: Float, y: Float, ux: Float, uy: Float, length: Float, low: Float, high: Float, covered: Covered): Boolean {
    val n = 1 + (length / max(PIECE_PX, high - low)).toInt()
    val dx = ux * length / n
    val dy = uy * length / n
    val left = min(0f, dx) + min(-uy * low, -uy * high)
    val right = max(0f, dx) + max(-uy * low, -uy * high)
    val top = min(0f, dy) + min(ux * low, ux * high)
    val bottom = max(0f, dy) + max(ux * low, ux * high)
    for (i in 0 until n) if (covered.over(x + i * dx + left, y + i * dy + top, x + i * dx + right, y + i * dy + bottom)) return false
    return true
}

/**
 * Decides for every frame where the ink that is not in the tiles yet is drawn, together with the
 * lasso, the laser and the cursor of a hovering pen ([CanvasInput.drawInk]): on a surface of its own
 * ([InkView]) while nothing lies between it and the eye, or in the overlay of the canvas, below the
 * chrome and what the overlay shows. What lies on the page and can be touched ([PageGuests]) is
 * drawn over the ink on that surface as well: the glass of a set square costs a stroke nothing.
 *
 * [place] is the one place that decides. It runs before a frame in which only the ink has changed,
 * and again whenever the overlay is drawn; the surface is drawn after the overlay in the same
 * frame, so the ink is always in exactly one of the two. Whatever else could change the answer (the
 * view of the page, the chrome, the place of the canvas in the window, the canvas going away)
 * has the overlay drawn again.
 */
internal class InkStage(private val host: CanvasHostView, private val c: CanvasEditorController) {
    private enum class At { NOWHERE, SURFACE, OVERLAY }

    private val view = InkView(host) { canvas, area ->
        // tiles may have taken over some of the ink while this frame is drawn: it is gone from here as well
        changed = false
        paint(canvas, area)
    }
    private val layer = RectF()

    /** What is drawn in it stays within what is there: [paint]. */
    private val within = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }
    private val surface: InkSurface = view

    /** Where the ink is in the latest frame. */
    private var at = At.NOWHERE

    /** The ink has changed since [place] looked at it. */
    private var changed = false

    private var attached = false

    /** What the chrome lays over the canvas; null while nobody tells: then anything might. */
    var covers: CanvasCovers? = null
        set(value) {
            if (value === field) return
            if (attached) field?.onMoved?.remove(coversMoved)
            field = value
            if (attached) value?.onMoved?.add(coversMoved)
            host.invalidateOverlay()
        }
    private val coversMoved: () -> Unit = { if (at == At.SURFACE) onInkChanged() }

    private val covered = Covered(::isCovered)

    private val area = Rect()
    private val hostAt = IntArray(2)
    private var lifecycle: Lifecycle? = null
    private val lifecycleObserver = LifecycleEventObserver { _: LifecycleOwner, _ -> onSurroundingsChanged() }
    private var observer: ViewTreeObserver? = null
    private val beforeDraw = ViewTreeObserver.OnPreDrawListener {
        if (changed && place()) host.invalidateOverlay()
        true
    }

    fun attach() {
        attached = true
        view.attach()
        covers?.onMoved?.add(coversMoved)
        observer = host.viewTreeObserver.also { it.addOnPreDrawListener(beforeDraw) }
        lifecycle = host.findViewTreeLifecycleOwner()?.lifecycle?.also { it.addObserver(lifecycleObserver) }
    }

    fun detach() {
        attached = false
        covers?.onMoved?.remove(coversMoved)
        (observer?.takeIf { it.isAlive } ?: host.viewTreeObserver).removeOnPreDrawListener(beforeDraw)
        observer = null
        lifecycle?.removeObserver(lifecycleObserver)
        lifecycle = null
        at = At.NOWHERE
        view.detach()
    }

    /** The ink or what else [CanvasInput.drawInk] draws has changed, and nothing else: the next frame shows it. */
    fun onInkChanged() {
        if (at == At.OVERLAY || covers == null || !view.isReady) {
            host.invalidateOverlay()
        } else {
            changed = true
            view.invalidate()
        }
    }

    /**
     * The pages are drawn again. Wet highlighters show a part of the page with its tiles, which must
     * not be older there than around it: the pixels of a tile that is gone are used for another one.
     */
    fun onPagesChanged() {
        if (!c.input.showsPage) return
        if (at == At.SURFACE) view.invalidate() else host.invalidateOverlay()
    }

    /** What lies around or above the canvas has changed. */
    fun onSurroundingsChanged() {
        if (at == At.SURFACE) host.invalidateOverlay()
    }

    /** Finds the place of the ink in the coming frame; true when the overlay has to draw it. */
    fun place(): Boolean {
        changed = false
        at = when {
            !c.input.inkArea(area) -> At.NOWHERE
            standsApart() && surface.draw(area) -> At.SURFACE
            else -> At.OVERLAY
        }
        if (at != At.SURFACE) surface.hide()
        return at == At.OVERLAY
    }

    /** Nothing lies above the ink, touches it or cuts it off, and the canvas is shown as it is. */
    private fun standsApart(): Boolean {
        if (covers == null || c.host !== host) return false
        // a screen that comes or goes is faded and scaled as a whole
        if (lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != true) return false
        if (c.input.drawsAboveInk || c.selectionState.isSeen || c.travel.isSeen || c.makeRoom.isSeen || c.textEditor.isEditing) return false
        if (area.left < 0 || area.top < 0 || area.right > host.width || area.bottom > host.height) return false
        return !isCovered(area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat()) || c.input.isInkFree(covered)
    }

    /**
     * Draws the ink on the part [area] of the canvas (px), above the overlay. The guests of the page
     * lie over it: they are drawn once more, only where the ink is. Around it the overlay shows them,
     * and the two together look as if the ink were below.
     */
    private fun paint(canvas: Canvas, area: Rect) {
        layer.set(area)
        val covered = c.guests.covers(layer.left, layer.top, layer.right, layer.bottom)
        if (covered) canvas.saveLayer(layer, null)
        c.input.drawInk(canvas, withPage = covered)
        if (covered) {
            canvas.saveLayer(layer, within)
            c.guests.draw(canvas)
            canvas.restore()
            canvas.restore()
        }
        c.guests.drawWithInk(canvas)
    }

    /** Whether the chrome lies over a part of [l], [t], [r], [b] (px of the canvas); false while nobody tells. */
    fun isCovered(l: Float, t: Float, r: Float, b: Float): Boolean {
        val covers = covers ?: return false
        host.getLocationInWindow(hostAt)
        val x = hostAt[0]
        val y = hostAt[1]
        return covers.touch(x + l, y + t, x + r, y + b)
    }
}
