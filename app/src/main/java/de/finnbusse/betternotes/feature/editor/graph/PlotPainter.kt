package de.finnbusse.betternotes.feature.editor.graph

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.feature.editor.canvas.PageGuide
import de.finnbusse.betternotes.feature.editor.render.InkGround
import de.finnbusse.betternotes.feature.editor.render.InkTone
import kotlin.math.abs
import kotlin.math.hypot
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

    /** A cross that is there, comes or goes. */
    private class Cross(var picture: MarkPicture, start: Float) {
        val fade = Fade(start)
        val ink = Ink()
    }

    private val marks = ArrayList<Mark>()
    private val curves = ArrayList<Curve>()
    private val crosses = ArrayList<Cross>()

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
        show(picture.marks)
        measure()
        isToned = false
    }

    /** Crosses come and go softly, also while a finger holds something. */
    private fun show(now: List<MarkPicture>) {
        val glide = ValueAnimator.areAnimatorsEnabled()
        for (p in now) {
            val cross = crosses.firstOrNull { it.picture.id === p.id } ?: Cross(p, if (glide && isStarted) 0f else 1f).also { crosses += it }
            cross.picture = p
            cross.fade.to(1f, glide && isStarted, fast = true)
        }
        for (c in crosses) if (now.none { it.id === c.picture.id }) c.fade.to(0f, glide)
        crosses.removeAll { it.fade.isResting && it.fade.value == 0f }
        isStarted = true
    }

    /** Something has been drawn: from now on what is new comes softly. */
    private var isStarted = false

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
        for (c in crosses) {
            area.set(c.picture.bounds)
            area.offset(movedX - c.picture.movedX, movedY - c.picture.movedY)
            bounds.union(area)
        }
    }

    /** The cross nearest to a place on the page (pt), at most [reach] away; null when there is none. */
    fun crossAt(x: Float, y: Float, reach: Float): Any? {
        var best = reach
        var found: Any? = null
        for (c in crosses) if (c.fade.target > 0f) {
            val way = hypot(c.picture.x + movedX - c.picture.movedX - x, c.picture.y + movedY - c.picture.movedY - y)
            if (way <= best) {
                best = way
                found = c.picture.id
            }
        }
        return found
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

    /** No number and no cross is on its way in or out. */
    val isResting: Boolean get() = marks.all { it.fade.isResting } && crosses.all { it.fade.isResting }

    /** Numbers go on fading by [dt] seconds; true while they do. */
    fun step(dt: Float): Boolean {
        var moves = false
        var gone = false
        for (i in marks.indices) {
            val f = marks[i].fade
            if (f.step(dt)) moves = true else if (f.target == 0f) gone = true
        }
        if (gone) marks.removeAll { it.fade.isResting && it.fade.value == 0f }
        var isLess = false
        for (i in crosses.indices) {
            val f = crosses[i].fade
            if (f.step(dt)) moves = true else if (f.target == 0f) isLess = true
        }
        if (isLess) crosses.removeAll { it.fade.isResting && it.fade.value == 0f }
        return moves
    }

    /**
     * Draws on [canvas], which is in page pt.
     *
     * @param moving the curves that are there, with how much of each is
     * @param alpha how much of the whole graph is there
     * @param exact the ink keeps its stored colours
     * @param rim while something is held: numbers a tangent runs through stand in front of it, with so much paper around them (pt)
     */
    fun draw(canvas: Canvas, ground: InkGround, moving: List<MovingCurve>, alpha: Float, exact: Boolean, rim: Float = 0f) {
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
        for (i in crosses.indices) {
            val c = crosses[i]
            val a = c.fade.value * seenOf(c.picture.line, moving)
            if (a > 0f) drawInk(canvas, c.ink, c.picture.path, movedX - c.picture.movedX, movedY - c.picture.movedY, a)
        }
        if (rim > 0f) drawNumbers(canvas, ground, moving, rim)
        if (alpha < 1f) canvas.restore()
    }

    /** The numbers and names of the axes once more where a tangent crosses them. */
    private fun drawNumbers(canvas: Canvas, ground: InkGround, moving: List<MovingCurve>, rim: Float) {
        val axes = axes ?: return
        val dx = movedX - axes.movedX
        val dy = movedY - axes.movedY
        for (k in curves.indices) {
            val curve = curves[k].picture
            if (curve.line !is GraphLine.Tangent || seenOf(curve.line, moving) <= 0f) continue
            for (i in marks.indices) {
                val m = marks[i]
                if (m.stroke.name != null || m.fade.value < 1f || !m.stroke.isWriting(axes.originX, axes.originY) || !isCrossed(m.stroke.area, curve, rim)) continue
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2 * rim
                paint.strokeJoin = Paint.Join.ROUND
                paint.color = ground.paper
                drawAt(canvas, m.stroke.path, dx, dy)
                paint.style = Paint.Style.FILL
                paint.color = inks.first { it.argb == m.stroke.argb }.tone.argb or OPAQUE
                drawAt(canvas, m.stroke.path, dx, dy)
            }
        }
    }

    /** Whether the straight line in the box of [tangent] runs through [r]. Its box is as wide as the line is long, and it goes from corner to corner. */
    private fun isCrossed(r: RectF, tangent: CurvePicture, rim: Float): Boolean {
        val b = tangent.bounds
        val point = tangent.point ?: return false
        if (r.right + rim < b.left || r.left - rim > b.right || r.bottom + rim < b.top || r.top - rim > b.bottom) return false
        // the side of the box the point is nearer to a falling or a rising line tells which way it goes
        val falls = abs((point.y - b.top) * b.width() - (point.x - b.left) * b.height())
        val rises = abs((b.bottom - point.y) * b.width() - (point.x - b.left) * b.height())
        val slope = (if (falls <= rises) b.height() else -b.height()) / b.width().coerceAtLeast(rim)
        val far = abs(r.centerY() - point.y - slope * (r.centerX() - point.x))
        return far <= r.height() / 2 + rim + abs(slope) * (r.width() / 2 + rim)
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
            if (m.curve.line === name.line) return if (m.function.generation == name.generation) m.alpha else 0f
        }
        return 0f
    }

    /** The same for what lies on the curve of [line]. */
    private fun seenOf(line: GraphLine, moving: List<MovingCurve>): Float {
        for (i in moving.indices) if (moving[i].curve.line === line) return moving[i].alpha
        return 0f
    }

    private fun drawCurve(canvas: Canvas, c: Curve, alpha: Float) {
        val dx = movedX - c.picture.movedX
        val dy = movedY - c.picture.movedY
        // the function is whole, only its ink is not
        c.picture.whole?.let { drawInk(canvas, c.ink, it, dx, dy, alpha * MovingCurve.PALE) }
        drawInk(canvas, c.ink, c.picture.path, dx, dy, alpha)
    }

    private fun drawInk(canvas: Canvas, ink: Ink, path: Path, dx: Float, dy: Float, alpha: Float) {
        val split = ink.tone.isSplit
        if (split) canvas.saveLayerAlpha(around(ink.bounds), alphaOf(alpha))
        paint.color = PageGuide.faded(ink.tone.argb or OPAQUE, if (split) 1f else alpha)
        drawAt(canvas, path, dx, dy)
        if (split) {
            ink.tone.recolor(canvas)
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
        for (i in crosses.indices) {
            val c = crosses[i]
            c.ink.argb = c.picture.argb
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
