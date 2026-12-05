package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.core.model.ScrollMode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure viewport math: maps document space (pt) to screen space (px) with
 * `screen = doc * scale + t`. Knows the page layout, the content padding covered by chrome and
 * the zoom limits, and computes the allowed pan range used for rubber-banding.
 */
class Viewport(var density: Float = 1f) {
    var scale = 1f
    var tx = 0f
    var ty = 0f
    var width = 0
        private set
    var height = 0
        private set

    var padLeft = 0f
    var padTop = 0f
    var padRight = 0f
    var padBottom = 0f

    var layout: PageLayout = PageLayout.infinite()
        private set

    val hasSize: Boolean get() = width > 0 && height > 0

    /** Margin (px) kept between page edges and the viewport/padding at zoom 1. */
    private val margin: Float get() = 12f * density

    fun setSize(w: Int, h: Int) {
        width = w
        height = h
    }

    fun setLayout(newLayout: PageLayout) {
        layout = newLayout
    }

    /** Screen px per pt at zoom 1.0 (page width fits the viewport). */
    val baseScale: Float
        get() {
            if (!hasSize) return density
            if (layout.infinite || layout.count == 0) return density
            val availW = max(1f, width - padLeft - padRight - 2 * margin)
            val fitW = availW / max(1f, layout.maxPageWidth)
            if (layout.mode == ScrollMode.VERTICAL) return fitW
            val availH = max(1f, height - padTop - padBottom - 2 * margin)
            return min(fitW, availH / max(1f, layout.maxPageHeight))
        }

    val zoom: Float get() = scale / baseScale

    val minZoom: Float get() = if (layout.infinite) 0.1f else 0.35f
    val maxZoom: Float get() = if (layout.infinite) 10f else 8f
    val minScale: Float get() = baseScale * minZoom
    val maxScale: Float get() = baseScale * maxZoom

    fun docX(sx: Float): Float = (sx - tx) / scale
    fun docY(sy: Float): Float = (sy - ty) / scale
    fun screenX(dx: Float): Float = dx * scale + tx
    fun screenY(dy: Float): Float = dy * scale + ty

    /** Visible doc rect into [out] `[l, t, r, b]`. */
    fun visibleDocRect(out: FloatArray) {
        out[0] = docX(0f); out[1] = docY(0f); out[2] = docX(width.toFloat()); out[3] = docY(height.toFloat())
    }

    /** Sets a new scale keeping the doc point under ([fx], [fy]) fixed. */
    fun zoomTo(newScale: Float, fx: Float, fy: Float) {
        val dx = docX(fx)
        val dy = docY(fy)
        scale = newScale
        tx = fx - dx * newScale
        ty = fy - dy * newScale
    }

    /** Places doc point ([dx], [dy]) at screen ([fx], [fy]) with [newScale]. */
    fun place(newScale: Float, dx: Float, dy: Float, fx: Float, fy: Float) {
        scale = newScale
        tx = fx - dx * newScale
        ty = fy - dy * newScale
    }

    /** Applies a soft limit to scale while pinching beyond the zoom limits. */
    fun resistScale(s: Float): Float {
        val lo = minScale
        val hi = maxScale
        return when {
            s > hi -> hi * (s / hi).pow(0.25f)
            s < lo -> lo * (s / lo).pow(0.25f)
            else -> s
        }
    }

    fun clampScale(s: Float): Float = s.coerceIn(minScale, maxScale)

    /** Allowed [tx] range for [s]: `out[0] = min`, `out[1] = max` (equal when content is centred). */
    fun txRange(s: Float, out: FloatArray) {
        if (layout.infinite || layout.count == 0) { out[0] = -Float.MAX_VALUE; out[1] = Float.MAX_VALUE; return }
        range(layout.boundsLeft, layout.boundsRight, s, width.toFloat(), padLeft + margin, padRight + margin, out)
        if (layout.mode == ScrollMode.HORIZONTAL && out[0] < out[1]) {
            // Paged sideways, the first and last page must be able to sit in the centre like every
            // other page (they are snap targets, and the centre page is the current page).
            out[1] = max(out[1], focusX - layout.centerX(0) * s)
            out[0] = min(out[0], focusX - layout.centerX(layout.count - 1) * s)
        }
    }

    fun tyRange(s: Float, out: FloatArray) {
        if (layout.infinite || layout.count == 0) { out[0] = -Float.MAX_VALUE; out[1] = Float.MAX_VALUE; return }
        range(layout.boundsTop, layout.boundsBottom, s, height.toFloat(), padTop + margin, padBottom + margin, out)
    }

    private fun range(lo: Float, hi: Float, s: Float, size: Float, padA: Float, padB: Float, out: FloatArray) {
        val content = (hi - lo) * s
        val avail = size - padA - padB
        if (content <= avail) {
            val t = padA + (avail - content) / 2f - lo * s
            out[0] = t; out[1] = t
        } else {
            out[0] = size - padB - hi * s
            out[1] = padA - lo * s
        }
    }

    private val tmp = FloatArray(2)

    /** Pans by ([dx], [dy]) px with rubber-band resistance outside the allowed range. */
    fun panBy(dx: Float, dy: Float) {
        txRange(scale, tmp)
        tx += resist(tx, dx, tmp[0], tmp[1], width.toFloat())
        tyRange(scale, tmp)
        ty += resist(ty, dy, tmp[0], tmp[1], height.toFloat())
    }

    private fun resist(v: Float, d: Float, lo: Float, hi: Float, size: Float): Float {
        val over = when {
            v >= hi && d > 0 -> v - hi
            v <= lo && d < 0 -> lo - v
            else -> return d
        }
        val f = (1f - over / (size * 0.5f)).coerceIn(0.05f, 1f) * 0.55f
        return d * f
    }

    /** True when the viewport lies outside the allowed range (needs a spring back). */
    fun isOutOfBounds(): Boolean {
        if (scale < minScale - 1e-4f || scale > maxScale + 1e-4f) return true
        txRange(scale, tmp)
        if (tx < tmp[0] - 0.5f || tx > tmp[1] + 0.5f) return true
        tyRange(scale, tmp)
        return ty < tmp[0] - 0.5f || ty > tmp[1] + 0.5f
    }

    /** Clamps scale and translation into range (no animation). */
    fun clampNow() {
        val s = clampScale(scale)
        if (s != scale) zoomTo(s, width / 2f, height / 2f)
        txRange(scale, tmp)
        tx = tx.coerceIn(tmp[0], tmp[1])
        tyRange(scale, tmp)
        ty = ty.coerceIn(tmp[0], tmp[1])
    }

    /** Index of the page at the viewport centre (nearest along the scroll axis). */
    fun centerPage(): Int {
        if (layout.count == 0) return 0
        val cx = docX(padLeft + (width - padLeft - padRight) / 2f)
        val cy = docY(padTop + (height - padTop - padBottom) / 2f)
        return layout.nearest(cx, cy)
    }

    /** Scale and doc centre that show page [i] at zoom 1 (top aligned when taller than the viewport). */
    fun pageTarget(i: Int, out: FloatArray) {
        val s = baseScale
        val l = layout
        out[0] = s
        out[1] = l.centerX(i)
        val availH = (height - padTop - padBottom) / s
        out[2] = if (l.mode == ScrollMode.VERTICAL && l.height(i) > availH) l.top(i) - margin / s + availH / 2f else l.centerY(i)
    }

    /** Screen x/y of the centre of the area not covered by chrome. */
    val focusX: Float get() = padLeft + (width - padLeft - padRight) / 2f
    val focusY: Float get() = padTop + (height - padTop - padBottom) / 2f
}

/** Damped spring for one value; semi-implicit Euler with sub-steps. */
class SpringAxis(var stiffness: Float = 420f, var dampingRatio: Float = 0.92f) {
    var value = 0f
    var velocity = 0f
    var target = 0f

    fun snapTo(v: Float) { value = v; target = v; velocity = 0f }

    /** Advances by [dt] seconds; returns true while still moving. */
    fun step(dt: Float, restDelta: Float, restVelocity: Float): Boolean {
        val damping = 2f * dampingRatio * sqrt(stiffness)
        var remaining = dt
        while (remaining > 0f) {
            val h = min(remaining, 1f / 240f)
            val force = -stiffness * (value - target) - damping * velocity
            velocity += force * h
            value += velocity * h
            remaining -= h
        }
        if (abs(value - target) < restDelta && abs(velocity) < restVelocity) {
            value = target
            velocity = 0f
            return false
        }
        return true
    }
}

/**
 * Frame-driven viewport animations: fling (exponential decay), spring back into range and
 * animated moves. Moves are expressed as "doc point under a fixed screen anchor" so zooming
 * stays anchored; scale is animated in log space.
 */
class ViewportAnimator(private val vp: Viewport) {
    private enum class Mode { NONE, FLING, SPRING }

    private var mode = Mode.NONE
    private var vx = 0f
    private var vy = 0f
    private val logScale = SpringAxis()
    private val docX = SpringAxis()
    private val docY = SpringAxis()
    private var anchorX = 0f
    private var anchorY = 0f
    private val range = FloatArray(2)
    private val target = FloatArray(3)

    /** Snap behaviour for horizontal paging (set by the controller). */
    var snapPages = false

    val isRunning: Boolean get() = mode != Mode.NONE

    fun stop() { mode = Mode.NONE }

    /** Starts a fling with velocity in px/s. */
    fun fling(velocityX: Float, velocityY: Float) {
        if (snapPages && snapToPage(velocityX)) return
        vx = velocityX
        vy = velocityY
        mode = Mode.FLING
        if (abs(vx) < MIN_FLING && abs(vy) < MIN_FLING) springBack(vp.focusX, vp.focusY)
    }

    private fun snapToPage(velocityX: Float): Boolean {
        val l = vp.layout
        if (l.infinite || l.mode != ScrollMode.HORIZONTAL || l.count == 0) return false
        if (vp.zoom > 1.05f) return false
        // projected end of the fling
        val endTx = vp.tx + velocityX / FRICTION
        val cx = (vp.focusX - endTx) / vp.scale
        var page = l.nearest(cx, 0f)
        val current = vp.centerPage()
        // never skip more than one page per fling
        page = page.coerceIn(current - 1, current + 1).coerceIn(0, l.count - 1)
        vp.pageTarget(page, target)
        animateTo(target[0], target[1], target[2], vp.focusX, vp.focusY, -velocityX / vp.scale)
        return true
    }

    /** Animates so that doc point ([dx], [dy]) lands at screen ([fx], [fy]) with scale [s]. */
    fun animateTo(s: Float, dx: Float, dy: Float, fx: Float, fy: Float, initialDocVx: Float = 0f, initialDocVy: Float = 0f) {
        anchorX = fx
        anchorY = fy
        logScale.snapTo(ln(vp.scale))
        logScale.target = ln(s)
        docX.snapTo(vp.docX(fx))
        docX.target = dx
        docX.velocity = initialDocVx
        docY.snapTo(vp.docY(fy))
        docY.target = dy
        docY.velocity = initialDocVy
        mode = Mode.SPRING
    }

    /** Springs scale and translation back into the allowed range, anchored at ([fx], [fy]). */
    fun springBack(fx: Float, fy: Float, docVx: Float = 0f, docVy: Float = 0f) {
        val s = vp.clampScale(vp.scale)
        val dx = vp.docX(fx)
        val dy = vp.docY(fy)
        var ttx = fx - dx * s
        var tty = fy - dy * s
        vp.txRange(s, range)
        ttx = ttx.coerceIn(range[0], range[1])
        vp.tyRange(s, range)
        tty = tty.coerceIn(range[0], range[1])
        val targetDx = (fx - ttx) / s
        val targetDy = (fy - tty) / s
        if (s == vp.scale && abs(targetDx - dx) * s < 0.5f && abs(targetDy - dy) * s < 0.5f) {
            mode = Mode.NONE
            return
        }
        animateTo(s, targetDx, targetDy, fx, fy, docVx, docVy)
    }

    /** Advances the animation by [dt] seconds. Returns true while running. */
    fun step(dt: Float): Boolean {
        when (mode) {
            Mode.NONE -> return false
            Mode.FLING -> {
                val decay = exp(-FRICTION * dt)
                vp.tx += vx * (1 - decay) / FRICTION
                vp.ty += vy * (1 - decay) / FRICTION
                vx *= decay
                vy *= decay
                vp.txRange(vp.scale, range)
                val outX = vp.tx < range[0] || vp.tx > range[1]
                vp.tyRange(vp.scale, range)
                val outY = vp.ty < range[0] || vp.ty > range[1]
                if (outX || outY) {
                    springBack(vp.focusX, vp.focusY, if (outX) -vx / vp.scale * 0.5f else 0f, if (outY) -vy / vp.scale * 0.5f else 0f)
                    // keep the in-range axis gliding: the spring targets the clamped point anyway
                    return mode != Mode.NONE
                }
                if (abs(vx) < MIN_FLING && abs(vy) < MIN_FLING) {
                    mode = Mode.NONE
                    return false
                }
                return true
            }
            Mode.SPRING -> {
                val s = exp(logScale.value)
                val rest = 0.25f / max(s, 1e-3f)
                val a = logScale.step(dt, 1e-4f, 1e-3f)
                val b = docX.step(dt, rest, rest * 4)
                val c = docY.step(dt, rest, rest * 4)
                vp.place(exp(logScale.value), docX.value, docY.value, anchorX, anchorY)
                if (!(a || b || c)) {
                    mode = Mode.NONE
                    return false
                }
                return true
            }
        }
    }

    companion object {
        /** Exponential velocity decay rate (1/s). */
        const val FRICTION = 4.2f
        const val MIN_FLING = 40f
    }
}
