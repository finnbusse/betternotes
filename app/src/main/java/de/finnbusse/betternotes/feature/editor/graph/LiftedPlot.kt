package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.RectF
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.Tile

/**
 * A graph that is open on its page (`NativeEngine.plotLift`): the tiles are drawn without it, and what
 * the engine makes of it with another value is drawn above them. The tiles come one by one. Where one
 * still has the ink, or has it again, nothing is drawn, so the graph is never missing and never there
 * twice; and until all in view are without it the pictures stay what the ink was, so that no curve
 * is in two pieces. Main thread; no allocation while drawing but for the clip of the canvas.
 *
 * @param dirty the part of the page (pt) its ink lies on
 * @param since the first state of the page (`NativeEngine.pageBoxesRevision`) in which it is open
 * @param first what the ink looks like
 * @param hasName name and value of the slider that is pulled are not rubbed out
 */
internal class LiftedPlot(
    private val c: CanvasEditorController,
    val ps: PageSlot,
    private val page: EnginePage,
    private val dirty: RectF,
    private val since: Long,
    private val isExact: Boolean,
    private val first: PullPicture,
    private val hasName: Boolean,
) {
    /** The first state of the page in which it is closed again, and the revision with its new ink (0: it has the old one). */
    private var until = Long.MAX_VALUE
    private var changed = 0L

    private val still = PlotPainter()
    private val curvesPainter = InkPainter()
    private val fixedPainter = InkPainter()
    private val numberPainters = ArrayList<InkPainter>()
    private val namePainter = InkPainter()
    private val knobPainter = InkPainter()

    private var curves = first.curves
    private var name = first.name
    private var sliders = first.sliders
    private var next: PullPicture? = null

    /** No tile in view has the ink any more. */
    private var isOut = false

    /** All that has been seen of it so far, on the page (pt). */
    val area = RectF(dirty)
    private val seen = RectF()

    init {
        first.still?.let { still.show(PlotPicture(it, emptyList(), fades = false), glide = false) }
        reach(first)
    }

    /** Its ink is on the page, or not away yet: what is drawn here looks the same, with knob and name. */
    val isOverInk: Boolean get() = !isOut || until != Long.MAX_VALUE

    /** It was not closed yet. */
    val isLifted: Boolean get() = until == Long.MAX_VALUE

    /** False once the page was closed: nothing of it is to be seen. */
    val isOpen: Boolean get() = ps.engine === page

    /** Whether a tile shows the ink of the graph as it is on the page now. */
    private val isIn: (Tile) -> Boolean = { tile ->
        tile.upTo >= changed && (tile.flags and NativeEngine.RENDER_SKIP_LIFTED == 0 || tile.view < since || tile.view >= until)
    }

    /** [picture] is what it looks like now. [glide]: writing that has found other places cross-fades. */
    fun show(picture: PullPicture, glide: Boolean) {
        val waiting = next
        next = null
        // what an earlier one says about axes and sliders still counts
        val all = if (waiting == null) picture else PullPicture(picture.rest, picture.curves, picture.name, picture.sliders ?: waiting.sliders, picture.still ?: waiting.still)
        if (!isOut && until == Long.MAX_VALUE) {
            next = all
            return
        }
        curves = all.curves
        name = all.name
        all.sliders?.let { sliders = it }
        all.still?.let { still.show(PlotPicture(it, emptyList(), fades = true), glide) }
        reach(all)
    }

    private fun reach(picture: PullPicture) {
        area.union(picture.curves.bounds)
        picture.sliders?.let { s ->
            area.union(s.fixed.bounds)
            for (n in s.numbers) area.union(n.area)
        }
        area.union(picture.name.ink.bounds)
        area.union(still.bounds)
    }

    /**
     * It is closed on the page: [until] is the first state in which that is so, [changed] the revision that
     * has new ink, 0 when it has the old one. [area]: what else is drawn again.
     */
    fun close(until: Long, changed: Long, area: RectF?) {
        this.until = until
        this.changed = changed
        area?.let { this.area.union(it) }
        if (changed == 0L) next = first
        next?.let { show(it, glide = false) }
    }

    /** Whether all tiles have its ink again; asks for those that lack it. */
    fun isBack(): Boolean = until != Long.MAX_VALUE && (!isOpen || c.renderer.isInAllTiles(ps, NativeEngine.LAYER_INK, area, isIn))

    fun step(dt: Float): Boolean = still.step(dt)

    /** Draws it on [canvas], in px. [look] is drawn above it while a finger has it: without ink below, its numbers give way here. */
    fun draw(canvas: Canvas, look: KnobLook?) {
        if (!isOpen) return
        seen.set(area)
        if (!c.renderer.cutToView(ps, seen)) return
        if (!isOut && until == Long.MAX_VALUE && !c.renderer.isInATile(ps, NativeEngine.LAYER_INK, seen, isIn)) {
            isOut = true
            next?.let { show(it, glide = false) }
        }
        val scale = c.viewport.scale
        canvas.save()
        c.renderer.clipOutTiles(canvas, ps, NativeEngine.LAYER_INK, seen, isIn)
        canvas.translate(c.toScreenX(ps, 0f), c.toScreenY(ps, 0f))
        canvas.scale(scale, scale)
        val ground = ps.ground
        still.draw(canvas, ground, emptyList(), 1f, isExact)
        sliders?.let { s ->
            fixedPainter.draw(canvas, s.fixed, ground, isExact)
            while (numberPainters.size < s.numbers.size) numberPainters += InkPainter()
            for (i in s.numbers.indices) {
                numberPainters[i].draw(canvas, s.numbers[i].ink, ground, isExact, if (isOverInk || look == null) 1f else look.presenceOf(s.numbers[i].place))
            }
        }
        curvesPainter.draw(canvas, curves, ground, isExact)
        if (isOverInk || look == null) {
            knobPainter.draw(canvas, name.knob, ground, isExact)
            if (hasName) namePainter.draw(canvas, name.ink, ground, isExact)
        }
        canvas.restore()
    }
}
