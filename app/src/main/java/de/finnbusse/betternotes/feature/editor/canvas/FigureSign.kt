package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/**
 * The dots at the handles of a figure that the pen rests on without having drawn: resting on, it would take hold of it.
 * Nothing has changed by then, and a pen that goes on draws; then they fade.
 */
internal class FigureSign(private val c: CanvasEditorController) {
    private val figure = FigureRead()
    private var slot: PageSlot? = null
    private val alpha = CanvasSprings.fastEffects()
    private var now = 0L
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** It is there, and stays while the pen rests. */
    val isShown: Boolean get() = slot != null && alpha.target > 0f
    val isRunning: Boolean get() = slot != null && alpha.value != alpha.target

    /** The pen rests on the figure [state] of [ps]; false when that is none. */
    fun show(ps: PageSlot, state: FloatArray?, time: Long): Boolean {
        if (!figure.read(state)) return false
        slot = ps
        now = time
        alpha.snapTo(0f)
        go(1f)
        return true
    }

    /** The pen goes on, or is lifted. */
    fun leave() {
        if (slot != null) go(0f)
    }

    /** Something else shows the figure now. */
    fun hide() {
        if (slot == null) return
        slot = null
        alpha.snapTo(0f)
        c.host?.ink?.onInkChanged()
    }

    private fun go(to: Float) {
        if (c.motionAllowed()) alpha.target = to else alpha.snapTo(to)
        if (alpha.value == 0f && to == 0f) slot = null
        c.host?.ink?.onInkChanged()
        if (isRunning) c.requestFrame()
    }

    /** The next frame shows it as it is at [time] (uptime ms). */
    fun animate(time: Long) {
        if (!isRunning) return
        val dt = ((time - now) / 1000f).coerceIn(0f, 0.05f)
        now = maxOf(now, time)
        if (!alpha.step(dt, REST, REST_SPEED) && alpha.target == 0f) slot = null
        c.host?.ink?.onInkChanged()
    }

    /** Adds to [out] where [draw] paints, px. */
    fun cover(out: RectF) {
        val ps = slot ?: return
        val r = (PageHandle.REST_DP + PageHandle.RING_DP) * c.density
        for (i in 0 until figure.count) {
            val x = c.toScreenX(ps, figure.x[i])
            val y = c.toScreenY(ps, figure.y[i])
            out.union(x - r, y - r, x + r, y + r)
        }
    }

    fun draw(canvas: Canvas) {
        val ps = slot ?: return
        val a = alpha.value.coerceIn(0f, 1f)
        val paper = ps.ground.overall
        fill.color = PageGuide.faded(c.colors.handleOn(paper), a)
        ring.color = PageGuide.faded(c.colors.inkOn(paper), a)
        ring.strokeWidth = PageHandle.RING_DP * c.density
        for (i in 0 until figure.count) {
            val x = c.toScreenX(ps, figure.x[i])
            val y = c.toScreenY(ps, figure.y[i])
            canvas.drawCircle(x, y, PageHandle.REST_DP * c.density, fill)
            canvas.drawCircle(x, y, PageHandle.REST_DP * c.density, ring)
        }
    }

    private companion object {
        const val REST = 0.004f
        const val REST_SPEED = 0.05f
    }
}
