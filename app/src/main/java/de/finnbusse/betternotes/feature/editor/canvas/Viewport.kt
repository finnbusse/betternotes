package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.core.model.ScrollMode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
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

    /**
     * The part of [padBottom] the on-screen keyboard takes. It lies over the page and is gone soon:
     * no page is made smaller for it, and one that fits without it stays where it is; it can be
     * pushed up to see what the keyboard covers.
     */
    var padKeyboard = 0f

    /** The same as soon as the keyboard sets out, while [padKeyboard] still follows its way up. */
    var keyboardDue = 0f

    /**
     * What lies over the window from each of its edges (px), as long as the pages may be pushed out
     * from under it: beyond the place the padding gives them, up to there. As with the keyboard no
     * page is made smaller for it.
     */
    var coverLeft = 0f
    var coverTop = 0f
    var coverRight = 0f
    var coverBottom = 0f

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
            val availH = max(1f, height - padTop - (padBottom - padKeyboard) - 2 * margin)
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
        if (coverLeft > 0f) out[1] = max(out[1], coverLeft + margin - layout.boundsLeft * s)
        if (coverRight > 0f) out[0] = min(out[0], width - coverRight - margin - layout.boundsRight * s)
    }

    fun tyRange(s: Float, out: FloatArray) = tyRange(s, padKeyboard, out)

    private fun tyRange(s: Float, keyboard: Float, out: FloatArray) {
        if (layout.infinite || layout.count == 0) { out[0] = -Float.MAX_VALUE; out[1] = Float.MAX_VALUE; return }
        val below = padBottom - padKeyboard + margin
        range(layout.boundsTop, layout.boundsBottom, s, height.toFloat(), padTop + margin, below, out)
        if (keyboard > 0f) out[0] = min(out[0], height - below - keyboard - layout.boundsBottom * s)
        if (coverTop > 0f) out[1] = max(out[1], coverTop + margin - layout.boundsTop * s)
        if (coverBottom > 0f) out[0] = min(out[0], height - coverBottom - margin - layout.boundsBottom * s)
    }

    /** The pages may lie as far off as with the translation ([x], [y]) at [s], until [holdBack]. */
    fun letReach(s: Float, x: Float, y: Float) {
        coverLeft = max(0f, x + layout.boundsLeft * s - margin)
        coverTop = max(0f, y + layout.boundsTop * s - margin)
        coverRight = max(0f, width - margin - layout.boundsRight * s - x)
        coverBottom = max(0f, height - margin - layout.boundsBottom * s - y)
    }

    /** Nothing lies over the pages any more. */
    fun holdBack() {
        coverLeft = 0f
        coverTop = 0f
        coverRight = 0f
        coverBottom = 0f
    }

    /** A page lies beside its place to be seen. */
    val isPushed: Boolean get() = coverLeft > 0f || coverRight > 0f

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

    /**
     * What a move to doc point ([dx], [dy]) at screen ([fx], [fy]) with scale [s] ends at, into
     * [out] `[x, y]`: that point, or the nearest one the page can bring there.
     */
    fun clampTarget(s: Float, dx: Float, dy: Float, fx: Float, fy: Float, out: FloatArray) {
        out[0] = dx
        out[1] = dy
        txRange(s, tmp)
        val x = fx - dx * s
        if (x < tmp[0]) out[0] = (fx - tmp[0]) / s else if (x > tmp[1]) out[0] = (fx - tmp[1]) / s
        tyRange(s, max(padKeyboard, keyboardDue), tmp)
        val y = fy - dy * s
        if (y < tmp[0]) out[1] = (fy - tmp[0]) / s else if (y > tmp[1]) out[1] = (fy - tmp[1]) / s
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

    /** How far (px) the beginning of the first page is above the place it has when it is as far down as it goes. */
    fun fromTop(): Float {
        tyRange(scale, tmp)
        return tmp[1] - ty
    }

    /** Nothing covers the beginning of the first page. */
    fun isAtTop(): Boolean = fromTop() <= margin

    /** Back into the allowed range at once; a page whose beginning was in sight stays [fromTop] of its place at the top. */
    fun stayWithin(fromTop: Float?) {
        if (fromTop != null) {
            tyRange(scale, tmp)
            ty = tmp[1] - fromTop
        }
        clampNow()
    }

    /** Index of the page at the viewport centre (nearest along the scroll axis). */
    fun centerPage(): Int {
        if (layout.count == 0) return 0
        val cx = docX(padLeft + (width - padLeft - padRight) / 2f)
        val cy = docY(padTop + (height - padTop - padBottom) / 2f)
        return layout.nearest(cx, cy)
    }

    /** Scale and doc centre that show page [i] at zoom 1 (top aligned when taller than the viewport, a page turned sideways as if there were no keyboard). */
    fun pageTarget(i: Int, out: FloatArray) {
        val s = baseScale
        val l = layout
        out[0] = s
        out[1] = l.centerX(i)
        val availH = (height - padTop - padBottom) / s
        out[2] = when {
            l.mode == ScrollMode.HORIZONTAL -> l.centerY(i) - padKeyboard / 2f / s
            l.height(i) > availH -> l.top(i) - margin / s + availH / 2f
            else -> l.centerY(i)
        }
    }

    /** The part of the window (px) that nothing covers, a keyboard on its way up included, into [out] `[l, t, r, b]`. */
    fun freeArea(out: FloatArray) {
        out[0] = padLeft
        out[1] = padTop
        out[2] = max(padLeft + 1f, width - padRight)
        out[3] = max(padTop + 1f, height - padBottom + padKeyboard - max(padKeyboard, keyboardDue))
    }

    /** Screen x/y of the centre of the area not covered by chrome. */
    val focusX: Float get() = padLeft + (width - padLeft - padRight) / 2f
    val focusY: Float get() = padTop + (height - padTop - padBottom) / 2f
}

/**
 * Where the page stands in a room (size and padding of the [Viewport]) that changes. Every step
 * starts from the place it had at first, not from the step before: a page that had to give way at
 * the narrowest point does not end up somewhere else.
 */
internal class PlaceInRoom {
    private val room = FloatArray(7)
    private val now = FloatArray(7)
    private var layout: PageLayout? = null
    private var scale = 1f
    private var tx = 0f
    private var ty = 0f
    private var zoom = 1f
    private var x = 0f
    private var y = 0f
    private var top = 0f
    private var fromTop: Float? = null

    private var lastScale = 0f
    private var lastTx = 0f
    private var lastTy = 0f

    /** The page kept what was at its upper edge in the last step, not what was in the middle. */
    var keepsTop = false
        private set

    /** Nothing but its room has moved the page since [take]. */
    fun isStill(vp: Viewport) = layout === vp.layout && vp.scale == lastScale && vp.tx == lastTx && vp.ty == lastTy

    /** Remembers the page as it stands before the first step. */
    fun take(vp: Viewport) {
        read(vp, room)
        layout = vp.layout
        scale = vp.scale
        tx = vp.tx
        ty = vp.ty
        zoom = vp.zoom
        x = vp.docX(vp.focusX)
        y = vp.docY(vp.height / 2f)
        top = vp.docY(vp.padTop)
        fromTop = vp.fromTop().takeIf { vp.isAtTop() }
    }

    /** Puts the page into the room as it is now; one that [rested] stays within its bounds. */
    fun put(vp: Viewport, rested: Boolean) {
        read(vp, now)
        if (now.contentEquals(room)) {
            vp.scale = scale
            vp.tx = tx
            vp.ty = ty
        } else {
            // Only higher or lower: more or less of the page is uncovered at the bottom, it stands still.
            // Otherwise it gets larger or smaller around its middle.
            val s = vp.baseScale * zoom
            keepsTop = now[1] != room[1] && abs(s - scale) < 1e-4f
            if (keepsTop) vp.place(s, x, top, vp.focusX, vp.padTop) else vp.place(s, x, y, vp.focusX, vp.height / 2f)
            if (rested) vp.stayWithin(fromTop)
        }
        lastScale = vp.scale
        lastTx = vp.tx
        lastTy = vp.ty
    }

    private fun read(vp: Viewport, out: FloatArray) {
        out[0] = vp.width.toFloat()
        out[1] = vp.height.toFloat()
        out[2] = vp.padLeft
        out[3] = vp.padTop
        out[4] = vp.padRight
        out[5] = vp.padBottom
        out[6] = vp.padKeyboard
    }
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
 * Frame-driven moves of the page. Left to itself each axis goes its own way: it glides on after the
 * hand let go (exponential decay), or a spring takes it to its place. A move that changes the scale
 * takes both together, as "doc point under a fixed screen anchor", so zooming stays anchored; the
 * scale moves in log space. Whatever begins takes over the speed of what was running.
 *
 * Where animations are switched off ([motionAllowed], asked when a move begins) the page is at its
 * end at once, and nothing glides.
 */
class ViewportAnimator(private val vp: Viewport, private val motionAllowed: () -> Boolean = { true }) {
    private enum class Way { REST, GLIDE, SPRING }

    /** One direction of the page; [SpringAxis.value] is its translation (px), [SpringAxis.velocity] its speed either way. */
    private class Axis {
        var way = Way.REST
        val spring = SpringAxis()

        /** The doc point the spring brings to the middle of the free area. */
        var goal = 0f

        val speed: Float get() = if (way == Way.REST) 0f else spring.velocity

        fun springTo(target: Float, at: Float, velocity: Float) {
            spring.value = at
            spring.target = target
            spring.velocity = velocity
            way = if (abs(target - at) < REST_PX && abs(velocity) < REST_SPEED) Way.REST else Way.SPRING
        }

        /** Where it comes to rest within [range], from [at]. */
        fun restsAt(at: Float, range: FloatArray): Float = when (way) {
            Way.REST -> at
            Way.GLIDE -> (at + spring.velocity / FRICTION).coerceIn(range[0], range[1])
            Way.SPRING -> spring.target
        }

        /** Advances from [at] within [range]; returns where the axis is now. */
        fun step(at: Float, range: FloatArray, dt: Float): Float = when (way) {
            Way.REST -> at
            Way.GLIDE -> {
                val decay = exp(-FRICTION * dt)
                val next = at + spring.velocity * (1 - decay) / FRICTION
                val v = spring.velocity * decay
                spring.velocity = v
                if (next < range[0] || next > range[1]) {
                    springTo(next.coerceIn(range[0], range[1]), next, v * EDGE_SPEED)
                } else if (abs(v) < MIN_FLING) {
                    way = Way.REST
                }
                next
            }
            Way.SPRING -> {
                if (!spring.step(dt, REST_PX, REST_SPEED)) way = Way.REST
                spring.value
            }
        }
    }

    private val x = Axis()
    private val y = Axis()

    /** The scale is moving: [logScale], [docX] and [docY] about the anchor, instead of the two axes. */
    private var zooming = false
    private val logScale = SpringAxis()
    private val docX = SpringAxis()
    private val docY = SpringAxis()
    private var anchorX = 0f
    private var anchorY = 0f

    /** The scale the zoom goes to, in fit widths. */
    private var goalZoom = 1f
    private val range = FloatArray(2)
    private val target = FloatArray(3)

    /** Whether the page turns sideways, one after the other (set by the controller). */
    var snapPages = false

    /** The page a turn is on its way to, or -1. */
    private var turningTo = -1

    /** The page a hand took hold of ([hold]) and where the view stood then. */
    private var heldPage = -1
    private var heldTx = 0f

    val isRunning: Boolean get() = zooming || x.way != Way.REST || y.way != Way.REST

    /** Moves so that one sees it. The last dp of a move are rest to the eye, and to whoever touches the page. */
    val isSeenMoving: Boolean
        get() {
            val speed = SEEN_SPEED_DP * vp.density
            val way = SEEN_WAY_DP * vp.density
            if (zooming) {
                val s = vp.scale
                return abs(logScale.value - logScale.target) > 0.01f || isSeen(docX, way / s, speed / s) || isSeen(docY, way / s, speed / s)
            }
            return x.way == Way.GLIDE && abs(x.speed) > speed || y.way == Way.GLIDE && abs(y.speed) > speed ||
                x.way == Way.SPRING && isSeen(x.spring, way, speed) || y.way == Way.SPRING && isSeen(y.spring, way, speed)
        }

    private fun isSeen(a: SpringAxis, way: Float, speed: Float) = abs(a.value - a.target) > way || abs(a.velocity) > speed

    fun stop() {
        x.way = Way.REST
        y.way = Way.REST
        zooming = false
        turningTo = -1
    }

    /** A hand takes the page: it stops where it is. A page turned from here counts from this one, or from the one it was just turning to. */
    fun hold() {
        heldPage = if (turningTo >= 0) turningTo else vp.centerPage()
        heldTx = vp.tx
        stop()
    }

    /**
     * The hand let go of the page with this speed (px/s). An axis that has nowhere to go, or was
     * pulled over its end, springs into its place; the other one glides on. Turns pages sideways.
     */
    fun fling(velocityX: Float, velocityY: Float) {
        if (turnsPages) {
            turn(velocityX)
            heldPage = -1
            return
        }
        heldPage = -1
        val moves = motionAllowed()
        stop()
        vp.txRange(vp.scale, range)
        vp.tx = letGo(x, vp.tx, velocityX, moves)
        vp.tyRange(vp.scale, range)
        vp.ty = letGo(y, vp.ty, velocityY, moves)
    }

    private fun letGo(axis: Axis, at: Float, velocity: Float, moves: Boolean): Float {
        val home = at.coerceIn(range[0], range[1])
        if (!moves) return home
        axis.goal = Float.NaN
        if (home != at || range[1] - range[0] < 1f) {
            axis.springTo(home, at, velocity * EDGE_SPEED)
        } else if (abs(velocity) >= MIN_FLING) {
            axis.spring.velocity = velocity
            axis.way = Way.GLIDE
        }
        return at
    }

    private val turnsPages: Boolean
        get() = snapPages && vp.layout.mode == ScrollMode.HORIZONTAL && !vp.layout.infinite && vp.layout.count > 0 && vp.zoom <= 1.05f

    /** A page is turned sideways, not between two: it rests only with one in the middle. */
    fun isBetweenPages(): Boolean {
        if (!turnsPages || vp.zoom < FIT_FROM || vp.isPushed) return false
        return abs(vp.docX(vp.focusX) - vp.layout.centerX(vp.centerPage())) * vp.scale > 1f
    }

    /** A flick turns to the page before or after the one it began on, letting go slowly goes to the nearest: never more than one. */
    private fun turn(velocityX: Float) {
        val from = if (heldPage >= 0) heldPage else vp.centerPage()
        val dragged = if (heldPage >= 0) vp.tx - heldTx else 0f
        val page = when {
            abs(velocityX) < TURN_SPEED_DP * vp.density -> if (abs(dragged) < 1f) from else vp.centerPage()
            // pulled one way and flicked back: the page stays
            dragged * velocityX < 0f && abs(dragged) > TAKEN_BACK_DP * vp.density -> from
            velocityX < 0f -> from + 1
            else -> from - 1
        }.coerceIn(from - 1, from + 1).coerceIn(0, vp.layout.count - 1)
        stop()
        x.spring.velocity = velocityX
        x.way = Way.GLIDE
        vp.pageTarget(page, target)
        animateTo(target[0], target[1], target[2], vp.focusX, vp.focusY)
        if (isRunning) turningTo = page
    }

    /** Animates so that doc point ([dx], [dy]) lands at screen ([fx], [fy]) with scale [s], or as near to it as the page goes. */
    fun animateTo(s: Float, dx: Float, dy: Float, fx: Float, fy: Float) {
        vp.clampTarget(s, dx, dy, fx, fy, target)
        val toX = target[0]
        val toY = target[1]
        if (!motionAllowed()) {
            stop()
            vp.place(s, toX, toY, fx, fy)
            return
        }
        // what runs, as speeds of the doc point under the new anchor
        val atX = vp.docX(fx)
        val atY = vp.docY(fy)
        val vs = if (zooming) logScale.velocity else 0f
        val vx = if (zooming) docX.velocity + (docX.value - atX) * vs else -x.speed / vp.scale
        val vy = if (zooming) docY.velocity + (docY.value - atY) * vs else -y.speed / vp.scale
        stop()
        if (s == vp.scale && abs(vs) < 1e-3f) {
            x.springTo(fx - toX * s, vp.tx, -vx * s)
            y.springTo(fy - toY * s, vp.ty, -vy * s)
            x.goal = toX + (vp.focusX - fx) / s
            y.goal = toY + (vp.focusY - fy) / s
            return
        }
        anchorX = fx
        anchorY = fy
        goalZoom = s / vp.baseScale
        set(logScale, ln(vp.scale), ln(s), vs)
        set(docX, atX, toX, vx)
        set(docY, atY, toY, vy)
        zooming = true
    }

    private fun set(a: SpringAxis, value: Float, target: Float, velocity: Float) {
        a.value = value
        a.target = target
        a.velocity = velocity
    }

    /** Where the page comes to rest: scale and translation, into [out] `[scale, tx, ty]`. */
    fun restsAt(out: FloatArray) {
        if (zooming) {
            val s = exp(logScale.target)
            out[0] = s
            out[1] = anchorX - docX.target * s
            out[2] = anchorY - docY.target * s
            return
        }
        out[0] = vp.scale
        vp.txRange(vp.scale, range)
        out[1] = x.restsAt(vp.tx, range)
        vp.tyRange(vp.scale, range)
        out[2] = y.restsAt(vp.ty, range)
    }

    /** Springs scale and translation back into the allowed range, anchored at ([fx], [fy]). */
    fun springBack(fx: Float, fy: Float) = animateTo(vp.clampScale(vp.scale), vp.docX(fx), vp.docY(fy), fx, fy)

    /**
     * The view was placed anew under a move that runs: the window or the chrome around it changed its
     * size, or pages came and went ([movedX], [movedY]: how far the one in the middle moved, in pt).
     * The move goes on from there to the same place on the page.
     */
    fun onPlaced(movedX: Float = 0f, movedY: Float = 0f) {
        if (!isRunning) return
        if (zooming) {
            val s = vp.clampScale(vp.baseScale * goalZoom)
            vp.clampTarget(s, docX.target + movedX, docY.target + movedY, anchorX, anchorY, target)
            set(logScale, ln(vp.scale), ln(s), logScale.velocity)
            set(docX, vp.docX(anchorX), target[0], docX.velocity)
            set(docY, vp.docY(anchorY), target[1], docY.velocity)
            return
        }
        vp.txRange(vp.scale, range)
        reTarget(x, vp.tx, vp.focusX, movedX)
        vp.tyRange(vp.scale, range)
        reTarget(y, vp.ty, vp.focusY, movedY)
    }

    private fun reTarget(axis: Axis, at: Float, focus: Float, moved: Float) {
        if (axis.way != Way.SPRING) return
        val to = if (axis.goal.isNaN()) {
            at
        } else {
            axis.goal += moved
            focus - axis.goal * vp.scale
        }
        axis.springTo(to.coerceIn(range[0], range[1]), at, axis.spring.velocity)
    }

    /** Advances the animation by [dt] seconds. Returns true while running. */
    fun step(dt: Float): Boolean {
        if (zooming) {
            val rest = REST_PX / max(exp(logScale.value), 1e-3f)
            val a = logScale.step(dt, 1e-4f, 1e-3f)
            val b = docX.step(dt, rest, rest * 4)
            val c = docY.step(dt, rest, rest * 4)
            vp.place(exp(logScale.value), docX.value, docY.value, anchorX, anchorY)
            zooming = a || b || c
        } else {
            if (x.way == Way.GLIDE) vp.txRange(vp.scale, range)
            vp.tx = x.step(vp.tx, range, dt)
            if (y.way == Way.GLIDE) vp.tyRange(vp.scale, range)
            vp.ty = y.step(vp.ty, range, dt)
        }
        if (!isRunning) turningTo = -1
        return isRunning
    }

    companion object {
        /** Exponential velocity decay rate (1/s). */
        const val FRICTION = 4.2f
        const val MIN_FLING = 40f

        /** What is left of the speed where the page ends. */
        private const val EDGE_SPEED = 0.5f

        /** Letting go faster than this turns the page. */
        const val TURN_SPEED_DP = 400f
        private const val TAKEN_BACK_DP = 12f

        /** From this zoom on (of fit width) a page fills the window. */
        const val FIT_FROM = 0.97f

        private const val REST_PX = 0.25f
        private const val REST_SPEED = 1f
        private const val SEEN_WAY_DP = 4f
        private const val SEEN_SPEED_DP = 48f
    }
}

/**
 * Keeps a drag straight. A hand never moves quite straight, and a page as wide as the window has
 * nowhere to go sideways: while the drag goes along the other axis ([ACROSS] times as far), such an
 * axis stays where it is until the finger has moved [ACROSS_DP] across.
 */
class DragLock(private val vp: Viewport) {
    private var wayX = 0f
    private var wayY = 0f
    private var undecided = false
    private val range = FloatArray(2)

    var holdsX = false
        private set
    var holdsY = false
        private set

    /** A drag begins that has already moved the finger by ([dx], [dy]) px. */
    fun begin(dx: Float, dy: Float) {
        wayX = 0f
        wayY = 0f
        vp.txRange(vp.scale, range)
        holdsX = range[1] - range[0] < 1f
        vp.tyRange(vp.scale, range)
        holdsY = range[1] - range[0] < 1f
        undecided = true
        move(dx, dy)
    }

    /** The finger moved by ([dx], [dy]) px. */
    fun move(dx: Float, dy: Float) {
        if (!holdsX && !holdsY) return
        wayX += dx
        wayY += dy
        if (undecided && hypot(wayX, wayY) >= DECIDE_DP * vp.density) {
            undecided = false
            if (abs(wayY) <= ACROSS * abs(wayX)) holdsX = false
            if (abs(wayX) <= ACROSS * abs(wayY)) holdsY = false
        }
        if (abs(wayX) >= ACROSS_DP * vp.density) holdsX = false
        if (abs(wayY) >= ACROSS_DP * vp.density) holdsY = false
    }

    /** The page is not dragged but zoomed: it goes where the fingers are. */
    fun release() {
        holdsX = false
        holdsY = false
    }

    private companion object {
        const val DECIDE_DP = 4f
        const val ACROSS = 1.5f
        const val ACROSS_DP = 24f
    }
}
