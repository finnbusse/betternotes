package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.render.GroundPainter
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkTone
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A gesture that began on a page whose engine page is still being opened (a jump far into a
 * long notebook, a fast fling). Its samples (page pt) are kept and replayed into the engine
 * as soon as the page is ready, so no input is lost; until then [path] shows it as wet ink.
 */
internal class PendingGesture(val slot: PageSlot, val tool: Tool, val kind: PointerKind, val argb: Int, val width: Float, val highlighter: Boolean) {
    /** Samples `[x, y, pressure, tilt, dtMs]` in page pt. */
    var samples = FloatArray(5 * 64)
    var n = 0
    val path = Path()
    var tap = false

    /** See [LiveStroke.cutOff]. */
    var cutOff = false
    var endX = 0f
    var endY = 0f
    private var left = 0f
    private var top = 0f
    private var right = 0f
    private var bottom = 0f

    fun add(x: Float, y: Float, p: Float, tilt: Float, dt: Float) {
        if (samples.size < (n + 1) * 5) samples = samples.copyOf(samples.size * 2)
        val o = n * 5
        samples[o] = x; samples[o + 1] = y; samples[o + 2] = p; samples[o + 3] = tilt; samples[o + 4] = dt
        if (n == 0) {
            path.moveTo(x, y); path.lineTo(x + 0.01f, y)
            left = x; top = y; right = x; bottom = y
        } else {
            path.lineTo(x, y)
            left = min(left, x); top = min(top, y); right = max(right, x); bottom = max(bottom, y)
        }
        n++
    }

    /** The page area of the line when it is [width] pt wide, into [out]. */
    fun bounds(width: Float, out: RectF) {
        out.set(left, top, right, bottom)
        out.inset(-width / 2f, -width / 2f)
    }
}

/**
 * Draws ink that is not in the tiles yet: the stroke under the pen, finished strokes whose tiles
 * are still being rendered, gestures that wait for their page. The one place that knows how wet
 * ink looks, for whatever canvas it is given in the coordinates of the canvas view: page and zoom
 * come from the viewport, and nothing but the ink and its surroundings is touched.
 *
 * Ink that needs a layer (pencil grain, highlighter blending, translucent ink, two colours on the
 * border of a backdrop) gets one of the size of the ink, not of the page: a letter covers a
 * thousandth of the screen, and a layer is written and read again in every frame.
 */
internal class WetInkPainter(private val c: CanvasEditorController) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val layer = Paint()
    private val pencil = WetPencil()
    private val parts = GroundPainter()
    private val tone = InkTone()

    /** What the ink covers (page pt), and the limits of its layer around that. */
    private val ink = RectF()
    private val limits = RectF()

    /** The same in px of the canvas view. */
    private val around = RectF()

    /** [lifted]: it hangs above the page like everything that is selected, also over the edge of it. */
    fun draw(canvas: Canvas, w: WetStroke, lifted: Boolean = false) {
        if (w.isEmpty) return
        canvas.save()
        val s = toPage(canvas, w.slot, clips = !lifted)
        w.bounds(ink)
        val alpha = (w.argb ushr 24) and 0xFF
        if (w.highlighter && lifted) {
            // as the engine draws it for its picture: one can see through it
            if (limitToInk(canvas, s)) {
                layer.alpha = LIFTED_ALPHA
                canvas.saveLayer(limits, layer)
                contours(canvas, w, w.argb)
                canvas.restore()
            }
        } else if (w.highlighter) {
            if (limitToInk(canvas, s)) highlight(canvas, w)
        } else {
            tone.set(w.slot.ground, w.argb, w.exact, ink.left, ink.top, ink.right, ink.bottom)
            if (w.pencil) {
                if (limitToInk(canvas, s)) pencil.draw(canvas, w, s, tone, limits)
            } else if (alpha == 255 && !tone.isSplit) {
                contours(canvas, w, tone.argb)
            } else if (limitToInk(canvas, s)) {
                layer.alpha = alpha
                canvas.saveLayer(limits, layer)
                contours(canvas, w, tone.argb)
                tone.recolor(canvas)
                canvas.restore()
            }
        }
        canvas.restore()
    }

    /** Draws nothing but the shape of [w] in its colour, for a layer that is blended as a whole. */
    fun drawPlain(canvas: Canvas, w: WetStroke) {
        canvas.save()
        toPage(canvas, w.slot)
        contours(canvas, w, w.argb)
        canvas.restore()
    }

    /** Provisional ink of a gesture waiting for its page (a plain polyline at the tool width). */
    fun draw(canvas: Canvas, p: PendingGesture) {
        if (!isInk(p)) return
        val ground = p.slot.ground
        canvas.save()
        val s = toPage(canvas, p.slot)
        line.strokeWidth = max(p.width, 1f / s)
        if (p.highlighter) {
            p.bounds(line.strokeWidth, ink)
            if (limitToInk(canvas, s)) {
                canvas.saveLayer(limits, parts.blend(PaperColors.isDark(ground.paper)))
                line.color = p.argb or OPAQUE
                canvas.drawPath(p.path, line)
                canvas.restore()
            }
        } else {
            // (what lies on a page that is not open yet is not known either)
            line.color = (if (c.tools.adaptInk) InkContrast.shown(p.argb, ground.inkPaper) else p.argb) or OPAQUE
            canvas.drawPath(p.path, line)
        }
        canvas.restore()
    }

    /** Adds to [out] (page pt) what [draw] paints on for [w]. */
    fun area(w: WetStroke, out: RectF) {
        val room = EDGE_PX / c.viewport.scale
        w.bounds(ink)
        out.union(ink.left - room, ink.top - room, ink.right + room, ink.bottom + room)
    }

    /** Adds to [out] (px of the canvas view) what [draw] paints on for [w]. */
    fun cover(w: WetStroke, out: RectF) {
        if (w.isEmpty) return
        w.bounds(ink)
        cover(w.slot, out)
    }

    /**
     * Whether [covered] says no for all that [draw] paints on for [w]. Most of the rectangle around a
     * slanted line is empty: where something lies over that, a narrower box is asked for.
     */
    fun isFree(w: WetStroke, covered: Covered): Boolean {
        for (i in w.chunks.indices) if (!isFree(w.slot, w.chunks[i], covered)) return false
        return isFree(w.slot, w.current, covered) && isFree(w.slot, w.tail, covered)
    }

    private fun isFree(ps: PageSlot, path: Path, covered: Covered): Boolean {
        if (path.isEmpty) return true
        @Suppress("DEPRECATION") path.computeBounds(ink, true)
        around.setEmpty()
        cover(ps, around)
        if (!covered.over(around.left, around.top, around.right, around.bottom)) return true
        // it lies along the way from its first point to the one that is farthest from there
        val scale = c.viewport.scale
        val at = path.approximate(1f / scale)
        val x = at[1]
        val y = at[2]
        var length = 0f
        var ux = 0f
        var uy = 0f
        for (i in 3 until at.size step 3) {
            val d = hypot(at[i + 1] - x, at[i + 2] - y)
            if (d <= length) continue
            length = d
            ux = (at[i + 1] - x) / d
            uy = (at[i + 2] - y) / d
        }
        if (length == 0f) return false
        var from = 0f
        var low = 0f
        var high = 0f
        for (i in 3 until at.size step 3) {
            val dx = at[i + 1] - x
            val dy = at[i + 2] - y
            from = min(from, dx * ux + dy * uy)
            val across = dy * ux - dx * uy
            low = min(low, across)
            high = max(high, across)
        }
        return isFree(
            c.toScreenX(ps, x) + from * scale * ux - EDGE_PX * ux, c.toScreenY(ps, y) + from * scale * uy - EDGE_PX * uy, ux, uy,
            (length - from) * scale + 2 * EDGE_PX, low * scale - EDGE_PX, high * scale + EDGE_PX, covered,
        )
    }

    /** Adds to [out] (px of the canvas view) what [draw] paints on for [p]. */
    fun cover(p: PendingGesture, out: RectF) {
        if (!isInk(p)) return
        p.bounds(max(p.width, 1f / c.viewport.scale), ink)
        cover(p.slot, out)
    }

    private fun cover(ps: PageSlot, out: RectF) = out.union(
        c.toScreenX(ps, ink.left) - EDGE_PX, c.toScreenY(ps, ink.top) - EDGE_PX,
        c.toScreenX(ps, ink.right) + EDGE_PX, c.toScreenY(ps, ink.bottom) + EDGE_PX,
    )

    private fun isInk(p: PendingGesture) = p.tool == Tool.PEN || p.tool == Tool.HIGHLIGHTER || p.tool == Tool.SHAPE

    private fun highlight(canvas: Canvas, w: WetStroke) {
        parts.highlight(canvas, w.slot.ground, ink.left, ink.top, ink.right, ink.bottom) { blend ->
            canvas.saveLayer(limits, blend)
            contours(canvas, w, w.argb)
            canvas.restore()
        }
    }

    private fun contours(canvas: Canvas, w: WetStroke, argb: Int) {
        fill.color = argb or OPAQUE
        for (i in w.chunks.indices) canvas.drawPath(w.chunks[i], fill)
        canvas.drawPath(w.current, fill)
        canvas.drawPath(w.tail, fill)
    }

    /** Page coordinates for what follows, on the page only when it [clips]; returns the px per pt. */
    private fun toPage(canvas: Canvas, ps: PageSlot, clips: Boolean = true): Float {
        val s = c.viewport.scale
        canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
        canvas.scale(s, s)
        if (clips && !ps.infinite) canvas.clipRect(0f, 0f, ps.entity.width, ps.entity.height)
        return s
    }

    /** Clips to [ink] with room for its smoothed edges and sets [limits]; false when nothing of it is in sight. */
    private fun limitToInk(canvas: Canvas, scale: Float): Boolean {
        limits.set(ink)
        limits.inset(-EDGE_PX / scale, -EDGE_PX / scale)
        return canvas.clipRect(limits)
    }

    private companion object {
        const val OPAQUE = 0xFF shl 24

        /** `renderSelection` draws the highlighter with half of its strength. */
        const val LIFTED_ALPHA = 128

        /** The smoothed edge reaches less than a pixel beyond the outline; clips are cut at whole pixels. */
        const val EDGE_PX = 2f
    }
}
