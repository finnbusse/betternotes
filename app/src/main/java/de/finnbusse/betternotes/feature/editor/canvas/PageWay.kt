package de.finnbusse.betternotes.feature.editor.canvas

// How the things that lie on the canvas take its pages somewhere: to new axes, to lines that went
// to another page. Main thread.

/** Where a page lies on the canvas: [scale] px per pt, its top left corner at ([left], [top]) px. */
internal data class PageView(val scale: Float, val left: Float, val top: Float)

/** Where [ps] lies now. */
internal fun CanvasEditorController.viewOf(ps: PageSlot) = PageView(viewport.scale, toScreenX(ps, 0f), toScreenY(ps, 0f))

/**
 * Takes [ps] to where it lies as [view] says, or as near to that as it can be scrolled. With
 * [animate] it glides, with the spring of all moves of a page. Says where it lies in the end.
 */
internal fun CanvasEditorController.takeTo(ps: PageSlot, view: PageView, animate: Boolean): PageView {
    val vp = viewport
    val s = vp.clampScale(view.scale)
    val range = FloatArray(2)
    vp.txRange(s, range)
    val tx = (view.left - pageLeft(ps) * s).coerceIn(range[0], range[1])
    vp.tyRange(s, range)
    val ty = (view.top - pageTop(ps) * s).coerceIn(range[0], range[1])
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
    return PageView(s, tx + pageLeft(ps) * s, ty + pageTop(ps) * s)
}

/** Takes doc point ([docX], [docY]) to screen ([fx], [fy]) with [scale]. */
internal fun CanvasEditorController.glideTo(scale: Float, docX: Float, docY: Float, fx: Float = viewport.focusX, fy: Float = viewport.focusY) {
    animator.animateTo(scale, docX, docY, fx, fy)
    requestFrame()
}
