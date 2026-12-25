package de.finnbusse.betternotes.feature.editor.canvas

// How the things that lie on the canvas take its pages somewhere: to new axes, to lines that went
// to another page. Main thread.

/** Where a page lies on the canvas: [scale] px per pt, its top left corner at ([left], [top]) px. */
internal data class PageView(val scale: Float, val left: Float, val top: Float)

/** Where [ps] lies now. */
internal fun CanvasEditorController.viewOf(ps: PageSlot) = PageView(viewport.scale, toScreenX(ps, 0f), toScreenY(ps, 0f))

/** Where [ps] can be scrolled to that is nearest to [view]. */
internal fun CanvasEditorController.nearest(ps: PageSlot, view: PageView): PageView {
    val vp = viewport
    val s = vp.clampScale(view.scale)
    val left = pageLeft(ps) * s
    val top = pageTop(ps) * s
    val range = FloatArray(2)
    vp.txRange(s, range)
    val x = view.left.coerceIn(range[0] + left, range[1] + left)
    vp.tyRange(s, range)
    return PageView(s, x, view.top.coerceIn(range[0] + top, range[1] + top))
}

/**
 * Takes [ps] to where it lies as [view] says, or as near to that as it can be scrolled. With
 * [animate] it glides, with the spring of all moves of a page. Says where it lies in the end.
 */
internal fun CanvasEditorController.takeTo(ps: PageSlot, view: PageView, animate: Boolean): PageView {
    val vp = viewport
    val there = nearest(ps, view)
    val s = there.scale
    val tx = there.left - pageLeft(ps) * s
    val ty = there.top - pageTop(ps) * s
    val x = vp.focusX
    val y = vp.focusY
    if (animate) {
        glideTo(s, (x - tx) / s, (y - ty) / s, x, y)
    } else {
        animator.stop()
        vp.place(s, (x - tx) / s, (y - ty) / s, x, y)
        onViewportChanged()
        onViewportSettled()
    }
    return there
}
