package de.finnbusse.betternotes.feature.editor.canvas

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import de.finnbusse.betternotes.core.model.PaperColors
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/**
 * How things look that are printed on the page for a while: the set square, dashed guides, the
 * handles of a graph. They lie on the paper and follow it, never the theme and never the colour of
 * the app: dark on light paper, light on dark paper. Which paper it is says
 * `InkContrast.paperOf(page)`; a page of a PDF is light.
 */
internal object PageGuide {
    /** Everything printed on light paper. */
    const val ON_LIGHT = 0xFF1C1B19.toInt()

    /** Everything printed on dark paper. */
    const val ON_DARK = 0xFFF1EFEA.toInt()

    /** The inside of a handle on light paper; on dark paper it is [ON_DARK] like its ring. */
    private const val HANDLE_ON_LIGHT = 0xFFFFFFFF.toInt()

    /** Opacity of a dashed guide. */
    const val DASHED_ALPHA = 0.6f

    /** The colour of what is printed on [paper]. */
    fun color(paper: Int): Int = if (PaperColors.isDark(paper)) ON_DARK else ON_LIGHT

    /** The inside of a handle on [paper]. */
    fun handleFill(paper: Int): Int = if (PaperColors.isDark(paper)) ON_DARK else HANDLE_ON_LIGHT

    /** [color] with [alpha] (0..1) times its own opacity. */
    fun faded(color: Int, alpha: Float): Int =
        (color and 0x00FFFFFF) or (((color ushr 24) * alpha.coerceIn(0f, 1f) + 0.5f).toInt() shl 24)
}

/**
 * A dashed line on the page: the horizontal of the set square, the line of making room. It begins
 * and ends with a whole dash, so it is up to one dash and one gap shorter than its way.
 *
 * [density] is px per dp; make one per canvas and keep it.
 */
internal class DashedGuide(private val density: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = STROKE_DP * density
    }

    /** The ends of the dashes, for one call of the canvas. */
    private var ends = FloatArray(4 * 64)

    /**
     * Draws from ([x0], [y0]) towards ([x1], [y1]) (px) in [color], see [PageGuide.color].
     * [alpha] is how much of it is there while it comes and goes. The first dash begins at the first point.
     */
    fun draw(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, color: Int, alpha: Float = 1f) {
        val length = hypot(x1 - x0, y1 - y0)
        val dashes = dashes(length / density)
        if (dashes == 0 || alpha <= 0f) return
        if (ends.size < 4 * dashes) ends = FloatArray(max(4 * dashes, 2 * ends.size))
        val ux = (x1 - x0) / length
        val uy = (y1 - y0) / length
        var o = 0
        for (i in 0 until dashes) {
            val a = i * (DASH_DP + GAP_DP) * density
            val b = a + DASH_DP * density
            ends[o++] = x0 + ux * a
            ends[o++] = y0 + uy * a
            ends[o++] = x0 + ux * b
            ends[o++] = y0 + uy * b
        }
        paint.color = PageGuide.faded(color, PageGuide.DASHED_ALPHA * alpha)
        canvas.drawLines(ends, 0, o, paint)
    }

    companion object {
        const val STROKE_DP = 1.25f
        const val DASH_DP = 6f
        const val GAP_DP = 4f

        /** So that a way of exactly some dashes does not lose one when px become dp. */
        private const val ROUNDING = 0.001f

        /** Number of whole dashes on a way of [length] dp. */
        fun dashes(length: Float): Int =
            floor((max(0f, length) + GAP_DP + ROUNDING) / (DASH_DP + GAP_DP)).toInt()

        /** How long the guide is on a way of [length] dp. */
        fun drawnLength(length: Float): Float =
            dashes(length).let { if (it == 0) 0f else it * (DASH_DP + GAP_DP) - GAP_DP }
    }
}

/**
 * The points one can take hold of on the page: the handle at the end of an axis and the point of a
 * tangent. What is held grows, and nothing else happens to it. `held` is 0 at rest and 1 in the
 * hand; its spring ([HeldLook]) may swing a little beyond both.
 *
 * [density] is px per dp; make one per canvas and keep it.
 */
internal class PageHandle(private val density: Float) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = RING_DP * density
    }

    /** The handle at ([x], [y]) (px) on [paper]; [alpha] (0..1) while it comes and goes. */
    fun draw(canvas: Canvas, x: Float, y: Float, paper: Int, held: Float, alpha: Float = 1f) {
        if (alpha <= 0f) return
        val r = radius(REST_DP, held) * density
        val inside = PageGuide.handleFill(paper)
        val edge = PageGuide.color(paper)
        if (inside == edge) {
            // One disc: a ring of the same colour would show where the two lie on each other while they fade.
            fill.color = PageGuide.faded(edge, alpha)
            canvas.drawCircle(x, y, r + ring.strokeWidth / 2, fill)
            return
        }
        fill.color = PageGuide.faded(inside, alpha)
        canvas.drawCircle(x, y, r, fill)
        ring.color = PageGuide.faded(edge, alpha)
        canvas.drawCircle(x, y, r, ring)
    }

    /** The point of a tangent at ([x], [y]) (px): a dot of [color] with a ring of [paper] around it. */
    fun drawPoint(canvas: Canvas, x: Float, y: Float, color: Int, paper: Int, held: Float, alpha: Float = 1f) {
        if (alpha <= 0f) return
        val r = radius(POINT_REST_DP, held) * density
        ring.color = PageGuide.faded(paper, alpha)
        canvas.drawCircle(x, y, r + ring.strokeWidth / 2, ring)
        fill.color = PageGuide.faded(color, alpha)
        canvas.drawCircle(x, y, r, fill)
    }

    companion object {
        /** Radius to the middle of the ring. */
        const val REST_DP = 5.5f
        const val HELD_DP = 8f

        /** Radius of the point of a tangent, without its ring. */
        const val POINT_REST_DP = 5f
        const val RING_DP = 1.5f

        /** The radius (dp) of what has [rest] at rest. */
        fun radius(rest: Float, held: Float): Float = max(0f, rest + (HELD_DP - rest) * held)
    }
}

/**
 * Whether something is in the hand, as a value that follows with the spring of small things: 0 at
 * rest, 1 held, a little beyond on the way. Set [held], ask for a frame, and call [step] with each
 * one until it says false.
 */
internal class HeldLook {
    private val spring = CanvasSprings.fastSpatial()

    var held = false
        set(value) {
            if (field == value) return
            field = value
            spring.target = if (value) 1f else 0f
            // with "Remove animations" everything is at its place at once
            if (!ValueAnimator.areAnimatorsEnabled()) spring.snapTo(spring.target)
        }

    val value: Float get() = spring.value

    /** Goes on by [dt] seconds; true while it moves. */
    fun step(dt: Float): Boolean =
        (spring.value != spring.target || spring.velocity != 0f) && spring.step(dt, REST, REST_SPEED)

    private companion object {
        /** A hundredth of a dp of the radius cannot be seen. */
        const val REST = 0.004f
        const val REST_SPEED = 0.05f
    }
}
