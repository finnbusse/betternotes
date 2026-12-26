package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.takeTo
import de.finnbusse.betternotes.feature.editor.canvas.viewOf
import kotlin.math.abs

/**
 * Takes the page [pageId] to where the graph and what is written above it are seen as long as the
 * keyboard is open, and back again when it closes. Whoever moves or zooms the page in between has
 * decided where it lies: from then on it stays there. One is made each time the keyboard comes. Main
 * thread, and never while a pen or a finger holds the page ([GraphDesk] waits for that).
 */
internal class PageGlide(private val c: CanvasEditorController, val pageId: String) {
    /** Where the page lay when the keyboard came. */
    var before: PageView? = null
        private set

    /** Where the page lies, or comes to rest, unless somebody moves it. */
    private var there: PageView? = resting()

    // between placing and placed
    private var isMovedBefore = false
    private var held: PageView? = null
    private var beganAtTop = false
    private var width = 0
    private var height = 0
    private var baseScale = 0f

    /** Where the page is on its way to; where it lies when nothing moves it. */
    private fun resting(): PageView? {
        val ps = c.slot(pageId) ?: return null
        if (!c.animator.isRunning) return c.viewOf(ps)
        val at = FloatArray(3).also(c.animator::restsAt)
        return PageView(at[0], at[1] + c.pageLeft(ps) * at[0], at[2] + c.pageTop(ps) * at[0])
    }

    /** Somebody has moved the page. A hand on it ends whatever move was under way. */
    val isMoved: Boolean get() = there?.let { resting()?.isNear(it) == false } ?: false

    /** Where the page is seen now, or will be in a moment. */
    val view: PageView? get() = resting()

    /** The page goes until it lies at [view], also beyond the place it has by itself, as long as the keyboard is open. */
    fun to(view: PageView, animate: Boolean) {
        val ps = c.slot(pageId) ?: return
        if (before == null) before = resting()
        c.viewport.letReach(view.scale, view.left - c.pageLeft(ps) * view.scale, view.top - c.pageTop(ps) * view.scale)
        there = c.takeTo(ps, view, animate)
    }

    /** The page lies where somebody has moved it. From there it goes on, and comes back to there. */
    fun beginHere() {
        before = null
        there = resting()
    }

    /** See [GraphDesk.placing]. */
    fun placing() {
        val vp = c.viewport
        isMovedBefore = isMoved
        held = c.slot(pageId)?.let(c::viewOf)
        beganAtTop = before?.let { it.top >= topmost(it.scale) - SAME_PX } == true
        width = vp.width
        height = vp.height
        baseScale = vp.baseScale
    }

    /**
     * See [GraphDesk.placed]. That was no hand on the page: it still lies where it was taken to, and goes
     * back to where it was. While only the chrome takes another part of a canvas that keeps its size, a
     * page that nobody has moved is not moved by that either: it lies where it was, or goes on to where it
     * was going, and [to] says when that is somewhere else.
     */
    fun placed(fromX: Float, fromY: Float, x: Float, y: Float) {
        val vp = c.viewport
        val larger = vp.baseScale / baseScale
        before = before?.let {
            val scale = it.scale * larger
            // the beginning of the notebook stays below the pills, as it does without a keyboard
            val top = if (beganAtTop) topmost(scale) else y - (fromY - it.top) * larger
            PageView(scale, x - (fromX - it.left) * larger, top)
        }
        if (isMovedBefore) return
        val ps = c.slot(pageId) ?: return
        val now = held
        val goal = there
        if (vp.width != width || vp.height != height || now == null || goal == null) {
            there = resting()
            return
        }
        val isOnItsWay = c.animator.isRunning
        vp.place(now.scale, 0f, 0f, now.left - c.pageLeft(ps) * now.scale, now.top - c.pageTop(ps) * now.scale)
        if (isOnItsWay) there = c.takeTo(ps, goal, animate = true)
    }

    /** Where the upper edge of the page is when the notebook is scrolled to its beginning, px. */
    private fun topmost(scale: Float): Float {
        val ps = c.slot(pageId) ?: return Float.MAX_VALUE
        val range = FloatArray(2).also { c.viewport.tyRange(scale, it) }
        return range[1] + c.pageTop(ps) * scale
    }

    /**
     * The page glides back to where it was in the beginning, or only so far that the graph that was [made] there stays
     * in view. One that somebody has moved stays, and only comes back from beyond its place.
     */
    fun back(animate: Boolean, made: PlotScene? = null) {
        if (isMoved) before = null
        c.viewport.holdBack()
        if (made != null) before = before?.let { PlotView.back(it, made, free(), c.density) }
        val to = before
        if (to != null) there = c.slot(pageId)?.let { c.takeTo(it, to, animate) } else if (c.viewport.isOutOfBounds()) c.onViewportSettled()
    }

    /** What is seen of the canvas once the keyboard has gone, px. */
    private fun free() = c.viewport.run { Rect(padLeft, padTop, width - padRight, height - (padBottom - padKeyboard)) }

    private fun PageView.isNear(o: PageView) =
        abs(scale / o.scale - 1f) < SAME_SCALE && abs(left - o.left) < SAME_PX && abs(top - o.top) < SAME_PX

    private companion object {
        const val SAME_SCALE = 0.005f
        const val SAME_PX = 2f
    }
}
