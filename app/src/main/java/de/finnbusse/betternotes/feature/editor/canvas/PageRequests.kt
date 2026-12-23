package de.finnbusse.betternotes.feature.editor.canvas

import androidx.compose.ui.geometry.Offset
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.EnginePage

/**
 * What the user asks for on a page (paste, a sticker, a text box, select all): done at once when
 * the page is open. While it is still loading it waits, with the place it was asked for, and is
 * done as soon as the page is there, once and in order; not at all when the page is no longer in
 * view by then. (What the pen does on such a page waits in [CanvasInput]: ink is never dropped.)
 */
internal class PageRequests(private val c: CanvasEditorController) {
    private class Request(val slot: PageSlot, val text: Boolean, val act: (EnginePage) -> Unit)

    private val waiting = ArrayList<Request>()

    /** Asked for before the notebook was laid out: which page is meant is not known yet. */
    private val early = ArrayList<() -> Unit>()

    /** Runs [act] with the engine page of [ps]. [text]: it opens a text box, see [dropText]. */
    fun on(ps: PageSlot, text: Boolean = false, act: (EnginePage) -> Unit) {
        val ep = ps.engine
        if (ep != null) {
            onPageReady(ps)
            act(ep)
            return
        }
        waiting += Request(ps, text, act)
        c.requestPage(ps)
    }

    /** Runs [act] with the page at [position] (view px; default: the middle of the free area) and that place on the page. */
    fun at(position: Offset?, text: Boolean = false, act: (PageSlot, EnginePage, Float, Float) -> Unit) {
        if (!c.isOpened) {
            early += { at(position, text, act) }
            return
        }
        val vp = c.viewport
        val sx = position?.x ?: vp.focusX
        val sy = position?.y ?: vp.focusY
        val ps = c.slotNear(vp.docX(sx), vp.docY(sy)) ?: return
        val px = c.toPageX(ps, sx)
        val py = c.toPageY(ps, sy)
        on(ps, text) { ep -> act(ps, ep, px, py) }
    }

    /** The notebook is laid out and shows the place it was opened at. */
    fun onOpened() {
        val asked = early.toList()
        early.clear()
        asked.forEach { it() }
    }

    fun onPageReady(ps: PageSlot) {
        val ep = ps.engine ?: return
        val due = waiting.filter { it.slot === ps }
        if (due.isEmpty()) return
        waiting.removeAll(due)
        if (c.isPageVisible(ps)) due.forEach { it.act(ep) }
    }

    /** [ps] was deleted, or it could not be opened ([failed]): says so when something was asked for on it. */
    fun onPageGone(ps: PageSlot, failed: Boolean) {
        if (waiting.removeAll { it.slot === ps } && failed && c.isPageVisible(ps) && !c.input.holdsPage(ps)) c.message(R.string.canvas_page_load_failed)
    }

    /** Text editing ended (another tool, a touch elsewhere): a text box that still waits is not opened any more. */
    fun dropText() {
        waiting.removeAll { it.text }
    }

    /** Takes back what was asked for last and still waits; false when nothing does. */
    fun takeBack(): Boolean = waiting.removeLastOrNull() != null
}
