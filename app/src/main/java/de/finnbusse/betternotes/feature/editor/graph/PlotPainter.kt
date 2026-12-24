package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.feature.editor.canvas.PageGuide
import de.finnbusse.betternotes.feature.editor.render.InkGround
import de.finnbusse.betternotes.feature.editor.render.InkTone
import kotlin.math.roundToInt

/**
 * Draws the ink of a graph that is not on the page yet: axes and curves in the colours the paper
 * gives them, exactly as the tiles show them once they are ink. Its measures are those of the page,
 * so scrolling and zooming need nothing new, and a graph that is moved is only drawn elsewhere.
 *
 * Main thread. [show] takes a picture, [step] cross-fades what is different in it, [draw] allocates
 * nothing.
 */
internal class PlotPainter {
    /** A stroke of the axes that is there, comes or goes. */
    private class Mark(var stroke: AxisStroke, var movedX: Float, var movedY: Float, start: Float) {
        val fade = Fade(start)
        var isKept = false
    }

    /** Ink of one colour, and what the ground below it makes of that. */
    private class Ink {
        val tone = InkTone()
        val bounds = RectF()
        var argb = 0
    }

    /** A curve as it was drawn last. */
    private class Curve(var picture: CurvePicture) {
        val ink = Ink()
    }

    private val marks = ArrayList<Mark>()
    private val curves = ArrayList<Curve>()

    /** The colours of [marks]: that of the axes, and those of the names of graphs. */
    private val inks = ArrayList<Ink>(3)

    /** The axes as they are drawn; null before the first picture. */
    var axes: AxesPicture? = null
        private set
    private var ground: InkGround? = null
    private var exact = false
    private var isToned = false

    /** How far the graph has been moved by hand since the first picture, in pt. */
    var movedX = 0f
        private set
    var movedY = 0f
        private set

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val area = RectF()

    /** All that is drawn, on the page now (pt); empty before the first picture. */
    val bounds = RectF()

    /** Moves everything on the page. Costs nothing: the same paths are drawn elsewhere. */
    fun moveBy(dx: Float, dy: Float) {
        movedX += dx
        movedY += dy
        bounds.offset(dx, dy)
        isToned = false
    }

    /**
     * Takes a new picture. With [glide], numbers and names that are not where they were cross-fade,
     * what is the same stays; otherwise everything is there at once.
     */
    fun show(picture: PlotPicture, glide: Boolean) {
        if (picture.axes !== axes) {
            axes = picture.axes
            replaceMarks(picture.axes, glide)
        }
        curves.removeAll { c -> picture.curves.none { it.line === c.picture.line } }
        for (p in picture.curves) curves.firstOrNull { it.picture.line === p.line }?.let { it.picture = p } ?: curves.add(Curve(p))
        measure()
        isToned = false
    }

    private fun replaceMarks(axes: AxesPicture, glide: Boolean) {
        val before = marks.size
        for (stroke in axes.strokes) {
            var same: Mark? = null
            for (i in 0 until before) {
                val m = marks[i]
                if (!m.isKept && stroke.looksLike(m.stroke, axes.movedX - m.movedX, axes.movedY - m.movedY)) {
                    same = m
                    break
                }
            }
            val mark = same ?: Mark(stroke, axes.movedX, axes.movedY, if (glide && before > 0) 0f else 1f).also { marks += it }
            mark.stroke = stroke
            mark.movedX = axes.movedX
            mark.movedY = axes.movedY
            mark.isKept = true
        }
        for (m in marks) {
            m.fade.to(if (m.isKept) 1f else 0f, glide && before > 0, fast = true)
            m.isKept = false
        }
        marks.removeAll { it.fade.isResting && it.fade.value == 0f }
    }

    private fun measure() {
        bounds.setEmpty()
        for (m in marks) {
            m.stroke.path.computeBounds(area, true)
            area.offset(movedX - m.movedX, movedY - m.movedY)
            bounds.union(area)
        }
        for (c in curves) {
            area.set(c.picture.bounds)
            area.offset(movedX - c.picture.movedX, movedY - c.picture.movedY)
            bounds.union(area)
        }
    }

    /** The point where the tangent [line] touches, on the page now, into [out]; false when there is none. */
    fun point(line: GraphLine, out: FloatArray): Boolean {
        for (i in curves.indices) {
            val p = curves[i].picture
            if (p.line !== line) continue
            val point = p.point ?: return false
            out[0] = point.x + movedX - p.movedX
            out[1] = point.y + movedY - p.movedY
            return true
        }
        return false
    }

    /** The colour of [line] on this ground, for its point; [stored] before anything was drawn. */
    fun colour(line: GraphLine, stored: Int): Int {
        for (i in curves.indices) if (curves[i].picture.line === line) return curves[i].ink.tone.argb.takeIf { isToned } ?: stored
        return stored
    }

    /** No number is on its way in or out. */
    val isResting: Boolean get() = marks.all { it.fade.isResting }

    /** Numbers go on fading by [dt] seconds; true while they do. */
    fun step(dt: Float): Boolean {
        var moves = false
        var gone = false
        for (i in marks.indices) {
            val f = marks[i].fade
            if (f.step(dt)) moves = true else if (f.target == 0f) gone = true
        }
        if (gone) marks.removeAll { it.fade.isResting && it.fade.value == 0f }
        return moves
    }

    /**
     * Draws on [canvas], which is in page pt.
     *
     * @param moving the curves that are there, with how much of each is
     * @param alpha how much of the whole graph is there
     * @param exact the ink keeps its stored colours
     */
    fun draw(canvas: Canvas, ground: InkGround, moving: List<MovingCurve>, alpha: Float, exact: Boolean) {
        if (alpha <= 0f || bounds.isEmpty) return
        tone(ground, moving, exact)
        // As a whole: where two strokes lie on each other nothing may be darker while it comes.
        if (alpha < 1f) canvas.saveLayerAlpha(around(bounds), alphaOf(alpha))
        for (i in inks.indices) drawMarks(canvas, inks[i], moving)
        for (i in moving.indices) {
            val m = moving[i]
            val a = m.alpha
            if (a <= 0f) continue
            for (k in curves.indices) {
                val p = curves[k].picture
                if (p.line === m.curve.line && p.generation == m.function.generation) drawCurve(canvas, curves[k], a)
            }
        }
        if (alpha < 1f) canvas.restore()
    }

    private fun drawMarks(canvas: Canvas, ink: Ink, moving: List<MovingCurve>) {
        val split = ink.tone.isSplit
        if (split) canvas.saveLayer(around(ink.bounds), null)
        for (i in marks.indices) {
            val m = marks[i]
            if (m.stroke.argb != ink.argb) continue
            val name = m.stroke.name
            val alpha = if (name == null) m.fade.value else m.fade.value * seenOf(name, moving)
            if (alpha <= 0f) continue
            paint.color = PageGuide.faded(ink.tone.argb or OPAQUE, alpha)
            drawAt(canvas, m.stroke.path, movedX - m.movedX, movedY - m.movedY)
        }
        if (split) {
            ink.tone.recolor(canvas)
            canvas.restore()
        }
    }

    /** A name is there as much as its curve is. */
    private fun seenOf(name: NameOf, moving: List<MovingCurve>): Float {
        for (i in moving.indices) {
            val m = moving[i]
            if (m.curve.line === name.function) return if (m.function.generation == name.generation) m.alpha else 0f
        }
        return 0f
    }

    private fun drawCurve(canvas: Canvas, c: Curve, alpha: Float) {
        val split = c.ink.tone.isSplit
        if (split) canvas.saveLayerAlpha(around(c.ink.bounds), alphaOf(alpha))
        paint.color = PageGuide.faded(c.ink.tone.argb or OPAQUE, if (split) 1f else alpha)
        drawAt(canvas, c.picture.path, movedX - c.picture.movedX, movedY - c.picture.movedY)
        if (split) {
            c.ink.tone.recolor(canvas)
            canvas.restore()
        }
    }

    private fun drawAt(canvas: Canvas, path: Path, dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) {
            canvas.drawPath(path, paint)
            return
        }
        canvas.translate(dx, dy)
        canvas.drawPath(path, paint)
        canvas.translate(-dx, -dy)
    }

    /** Finds out which colours all ink has here. Only after something has changed. */
    private fun tone(ground: InkGround, moving: List<MovingCurve>, exact: Boolean) {
        for (i in moving.indices) {
            val m = moving[i]
            for (k in curves.indices) if (curves[k].picture.line === m.curve.line && curves[k].ink.argb != m.curve.argb) {
                curves[k].ink.argb = m.curve.argb
                isToned = false
            }
        }
        if (isToned && ground === this.ground && exact == this.exact) return
        this.ground = ground
        this.exact = exact
        isToned = true
        var n = 0
        for (i in marks.indices) {
            val m = marks[i]
            m.stroke.path.computeBounds(area, true)
            area.offset(movedX - m.movedX, movedY - m.movedY)
            var at = 0
            while (at < n && inks[at].argb != m.stroke.argb) at++
            if (at == n) {
                if (n == inks.size) inks += Ink()
                inks[n].argb = m.stroke.argb
                inks[n].bounds.set(area)
                n++
            } else {
                inks[at].bounds.union(area)
            }
        }
        while (inks.size > n) inks.removeAt(inks.size - 1)
        for (i in inks.indices) tone(inks[i], ground, exact)
        for (i in curves.indices) {
            val c = curves[i]
            c.ink.bounds.set(c.picture.bounds)
            c.ink.bounds.offset(movedX - c.picture.movedX, movedY - c.picture.movedY)
            tone(c.ink, ground, exact)
        }
    }

    private fun tone(ink: Ink, ground: InkGround, exact: Boolean) =
        ink.tone.set(ground, ink.argb, exact, ink.bounds.left, ink.bounds.top, ink.bounds.right, ink.bounds.bottom)

    /** [r] with room for the smoothed edges of what is in it. */
    private fun around(r: RectF): RectF {
        area.set(r)
        area.inset(-EDGE_PT, -EDGE_PT)
        return area
    }

    private fun alphaOf(alpha: Float) = (alpha * 255).roundToInt()

    private companion object {
        const val OPAQUE = 0xFF shl 24
        const val EDGE_PT = 2f
    }
}
