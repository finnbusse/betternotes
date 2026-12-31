package de.finnbusse.betternotes.feature.welcome.tour

import android.graphics.Canvas
import android.graphics.Path
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PagePull
import de.finnbusse.betternotes.feature.news.stage.Writing
import de.finnbusse.betternotes.feature.news.stage.mix
import de.finnbusse.betternotes.feature.news.stage.part
import de.finnbusse.betternotes.feature.news.stage.shown
import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * One showing of a move by the ghost: a picture of every moment of it. All places are px of the canvas. [still] is the moment that
 * says most without movement.
 */
internal abstract class GhostScene(val seconds: Float, val still: Float) {
    /** Before the picture of [t] is drawn: what moves besides the ghost. */
    open fun step(t: Float) = Unit

    /** It is over, or somebody has touched the page. */
    open fun leave() = Unit

    abstract fun draw(canvas: Canvas, pen: GhostPen, t: Float)

    protected companion object {
        const val COMES = .5f

        /** How strong the ink of the ghost is: it is a hint, and nobody takes it for his own. */
        const val FAINT = .5f
    }
}

/** Writes [text] with its line beginning at ([x], [y]). */
internal class WriteScene(text: String, x: Float, y: Float, size: Float, private val over: Float = 1.7f) : GhostScene(COMES + over + 2.4f, COMES + over + .6f) {
    private val writing = Writing(text, x, y, size, thick = .85f)
    private val path = Path()
    private val tip = FloatArray(3)

    override fun draw(canvas: Canvas, pen: GhostPen, t: Float) {
        val u = soft(t, COMES - .05f, COMES + over)
        val alpha = FAINT * (1f - soft(t, seconds - .75f, seconds))
        for (stroke in writing.strokes) {
            if (u < stroke.from || u <= 0f) break
            if (u >= stroke.to) {
                pen.fill(canvas, stroke.whole, alpha)
            } else {
                path.rewind()
                stroke.into(path, u)
                pen.fill(canvas, path, alpha)
            }
        }
        writing.tip(u, tip)
        val out = soft(t, COMES + over + .1f, COMES + over + .6f)
        pen.hand(canvas, tip[0], tip[1], spring(t, .55f, .95f) * (1f - out), z = tip[2] / pen.dp(1f))
    }
}

/** Scribbles over [word], and that is gone for a moment: its lines, [width] px wide, are covered with paper. */
internal class ScribbleScene(private val word: TourThing, private val width: Float, room: Float) : GhostScene(COMES + 1.15f + 2.1f, COMES + 1f) {
    private val line = word.bounds.let { b ->
        val rx = b.width / 2f + room
        val top = b.top + b.height * .18f
        val bottom = b.bottom - b.height * .12f
        GhostLine.of(120, { b.center.x + rx * -cos(RUNS * PI.toFloat() * it) * (1f - .06f * sin(9f * it)) }, { mix(top, bottom, it) - b.height * .16f * cos(RUNS * PI.toFloat() * it) })
    }
    private val strokes = word.lines.map { GhostLine(it) }
    private val path = Path()
    private val tip = FloatArray(2)

    override fun draw(canvas: Canvas, pen: GhostPen, t: Float) {
        val end = COMES + 1.15f
        val gone = soft(t, end - .05f, end + .3f)
        val back = soft(t, seconds - .5f, seconds)
        if (gone > 0f) for (s in strokes) {
            s.into(path, 1f)
            pen.stroke(canvas, path, width * 1.9f + pen.dp(1f), .9f * gone * (1f - back), pen.paper)
        }
        val u = part(t, COMES, end)
        line.into(path, u, tip)
        if (u > 0f) pen.stroke(canvas, path, pen.dp(3f), FAINT * (1f - gone))
        pen.hand(canvas, tip[0], tip[1], spring(t, .55f, .95f) * (1f - soft(t, end + .1f, end + .6f)))
    }

    private companion object {
        const val RUNS = 7f
    }
}

/** Draws a circle by hand, rests, and the circle is clean. */
internal class ShapeScene(private val x: Float, private val y: Float, private val r: Float) : GhostScene(END + 2.3f, END + .8f) {
    private val rough = GhostLine.round(x, y, r, r)
    private val path = Path()
    private val tip = FloatArray(2)

    override fun draw(canvas: Canvas, pen: GhostPen, t: Float) {
        val alpha = FAINT * (1f - soft(t, seconds - .6f, seconds))
        rough.into(path, soft(t, COMES, DRAWN), tip)
        val clean = spring(t - END, .42f, .5f)
        if (t >= END) GhostLine.round(x, y, r, r, clean).into(path, 1f)
        if (t > COMES) pen.stroke(canvas, path, pen.dp(3.2f), alpha)
        pen.rests(canvas, tip[0], tip[1], part(t, DRAWN + .05f, END), part(t, END, END + .3f))
        pen.hand(canvas, tip[0], tip[1], spring(t, .55f, .95f) * (1f - soft(t, END + .45f, END + .95f)))
    }

    private companion object {
        const val DRAWN = COMES + 1.25f
        const val END = DRAWN + .7f
    }
}

/** Draws a line round [thing], rests, and takes it along by ([dx], [dy]). */
internal class LoopScene(private val thing: TourThing, private val width: Float, room: Float, private val dx: Float, private val dy: Float) : GhostScene(END + 2.9f, END + 1.1f) {
    private val round = thing.bounds.let { b ->
        // a circle in a circle would be a second circle: the hand goes wide round it
        val wide = if (thing.isFigure) 1.42f else 1.16f
        GhostLine.round(b.center.x + b.width * .03f, b.center.y, b.width / 2f * wide + room, b.height / 2f * 1.18f + room)
    }
    private val strokes = thing.lines.map { GhostLine(it) }
    private val path = Path()
    private val piece = Path()
    private val tip = FloatArray(2)

    override fun draw(canvas: Canvas, pen: GhostPen, t: Float) {
        val last = 1f - soft(t, seconds - .6f, seconds)
        val held = soft(t, END - .05f, END + .15f)
        val way = soft(t, END + .2f, END + 1.05f)
        val mx = dx * way
        val my = dy * way - pen.dp(10f) * sin(PI.toFloat() * way)
        round.into(path, soft(t, COMES, DRAWN), tip)
        if (held > 0f) for (s in strokes) {
            s.into(piece, 1f)
            pen.stroke(canvas, piece, width * 1.9f + pen.dp(1f), .9f * held * last, pen.paper)
        }
        canvas.save()
        canvas.translate(mx, my)
        pen.fill(canvas, path, .09f * held * last)
        if (t > COMES) pen.stroke(canvas, path, pen.dp(mix(3f, 2f, held)), FAINT * mix(1f, .7f, held) * last)
        if (held > 0f) for (s in strokes) {
            s.into(piece, 1f)
            pen.stroke(canvas, piece, width, .8f * held * last)
        }
        canvas.restore()
        pen.rests(canvas, tip[0], tip[1], part(t, DRAWN + .05f, END), part(t, END, END + .3f))
        pen.hand(canvas, tip[0] + mx, tip[1] + my, spring(t, .55f, .95f) * (1f - soft(t, END + 1.35f, END + 1.85f)))
    }

    private companion object {
        const val DRAWN = COMES + 1.2f
        const val END = DRAWN + .95f
    }
}

/** Taps ([x], [y]). */
internal class TapScene(private val x: Float, private val y: Float) : GhostScene(2.6f, 1.05f) {
    override fun draw(canvas: Canvas, pen: GhostPen, t: Float) {
        val press = shown(t, .85f, 1.05f, .12f)
        pen.tapped(canvas, x, y, part(t, 1f, 1.55f))
        pen.hand(canvas, x, y, spring(t, .6f, .95f) * (1f - soft(t, 1.7f, 2.2f)), z = 12f * (1f - soft(t, .7f, .95f)) + 10f * soft(t, 1.15f, 1.4f), press = press)
    }
}

/**
 * A finger pulls the page itself up as far as it goes, and then nearly far enough for a new one; then it lets go, and everything goes
 * back to its place. Nobody but the ghost moves the page meanwhile: it ends with the first touch.
 */
internal class PullScene(private val c: CanvasEditorController, area: Rect) : GhostScene(5.4f, 1.6f) {
    private val x = area.left + area.width * .62f
    private val from = area.top + area.height * .74f
    private val vp = c.viewport

    /** As far as the page goes, and how much of that the finger does before it is let go. */
    private val far = FloatArray(2).also { vp.tyRange(vp.scale, it) }.let { (vp.ty - it[0]).coerceAtLeast(0f) }
    private val swipe = min(far, area.height * .42f)
    private val isFar = far > c.density * 2f
    private val pulls = if (isFar) 2f else COMES + .1f
    private val pull = PagePull.THRESHOLD_DP * c.density * .84f
    private var gone = 0f
    private var pulled = 0f
    private var hasBegun = false
    private var isOver = false

    override fun step(t: Float) {
        if (isOver) return
        val at = far * soft(t, COMES + .1f, COMES + 1.15f)
        if (at > gone) {
            vp.panBy(0f, gone - at)
            gone = at
            c.onViewportChanged()
        }
        if (t < pulls + .1f) return
        if (t > pulls + 1.7f) return leave()
        if (!hasBegun) {
            hasBegun = true
            c.input.pull.begin(finger = true, wasMoving = false)
        }
        val by = pull * soft(t, pulls + .1f, pulls + 1.1f)
        if (by > pulled) {
            vp.panBy(0f, pulled - by)
            c.input.pull.move(0f, pulled - by, single = true)
            pulled = by
            c.onViewportChanged()
        }
    }

    override fun leave() {
        if (isOver) return
        isOver = true
        if (hasBegun) c.input.pull.end(release = false)
        if (gone > 0f || hasBegun) c.onViewportSettled()
    }

    override fun draw(canvas: Canvas, pen: GhostPen, t: Float) {
        if (isFar) {
            val u = soft(t, COMES + .1f, COMES + 1.15f)
            val y = from - min(far * u, swipe)
            val lets = soft(t, COMES + .8f, COMES + 1.15f)
            pen.hand(canvas, x, y, spring(t, .5f, .95f) * (1f - lets), press = soft(t, COMES - .1f, COMES + .1f))
        }
        val begins = if (isFar) pulls - .45f else 0f
        if (t < begins) return
        val lets = soft(t, pulls + 1.65f, pulls + 2f)
        val y = from - pull * soft(t, pulls + .1f, pulls + 1.1f)
        pen.hand(canvas, x, y, spring(t - begins, .5f, .95f) * (1f - lets), press = soft(t, pulls - .1f, pulls + .1f) * (1f - lets))
    }
}
