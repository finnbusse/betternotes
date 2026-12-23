package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.RectF
import de.finnbusse.betternotes.feature.editor.render.Backdrop
import de.finnbusse.betternotes.feature.editor.render.BackdropSource
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkGround
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps [PageSlot.ground] - what the ink of a page is seen on - in step with everything that lies
 * under the ink: the paper, the PDF page, images and filled text boxes, however they changed.
 *
 * [update] is called whenever one of them may have changed; it compares and does nothing when
 * they are the same. Looking at them happens off the main thread, once per change. Until it is
 * done the old ground stays as a whole (paper and backdrop belong together); then it is
 * exchanged at once and only the ink tiles where the two differ are drawn again. A page one
 * comes back to has its ground immediately ([BackdropSource.remembered]).
 *
 * Main thread only, except [of].
 */
internal class PageGrounds(private val c: CanvasEditorController) {
    private val published = ConcurrentHashMap<Int, InkGround>()
    private var working = 0

    /** True when no change is being looked at. */
    val isIdle: Boolean get() = working == 0

    /** The ground of the page in [slot] for the tile workers (any thread). */
    fun of(slot: Int): InkGround = published[slot] ?: InkGround.NONE

    /** Something that decides about the ground of [ps] may have changed. */
    fun update(ps: PageSlot) {
        val paper = InkContrast.paperOf(ps.entity)
        // while the page is not open its boxes are not known (and its ink is not shown)
        val request = if (ps.engine == null) null else c.app.backdrops.request(ps.entity, paper, ps.boxes)
        if (request != null && request == ps.groundRequest) return
        ps.groundJob?.cancel()
        ps.groundJob = null
        ps.groundRequest = request
        ps.groundIncomplete = false
        val known = request?.let { c.app.backdrops.remembered(it)?.backdrop }
        if (request == null || (known != null && !ps.groundKnown)) {
            ps.groundKnown = ps.engine != null
            ps.groundPending = false
            show(ps, paper, known, BackdropSource.changes(ps.ground.backdrop, known))
            return
        }
        // A PDF page counts as light until it was looked at. With images or notes on a page that
        // was just opened anything is possible: its ink waits (some milliseconds).
        ps.groundPending = !ps.groundKnown && request.boxes.isNotEmpty()
        working++
        ps.groundJob = c.scope.launch {
            try {
                val result = c.app.backdrops.of(request)
                val old = ps.ground.backdrop
                val changes = withContext(Dispatchers.Default) { BackdropSource.changes(old, result.backdrop) }
                ps.groundKnown = true
                ps.groundPending = false
                ps.groundIncomplete = !result.complete
                show(ps, paper, result.backdrop, changes)
            } finally {
                working--
            }
        }
    }

    /** An image was loaded: it may be one that was missing when its page was looked at. */
    fun onImageLoaded() {
        for (ps in c.slots) {
            if (!ps.groundIncomplete) continue
            ps.groundRequest = null
            update(ps)
        }
    }

    /** `AppSettings.adaptInk` was switched. */
    fun onAdaptChanged() {
        for (ps in c.slots) show(ps, ps.ground.paper, ps.ground.backdrop, emptyList())
    }

    /** The engine page of [ps] was let go. */
    fun release(ps: PageSlot) {
        ps.groundKnown = false
        update(ps)
    }

    /** [ps] was deleted from the document. */
    fun remove(ps: PageSlot) {
        ps.groundJob?.cancel()
        published.remove(ps.slot)
    }

    /** Exchanges the ground of [ps]; [changes] are the page areas where the backdrop differs from the old one. */
    private fun show(ps: PageSlot, paper: Int, backdrop: Backdrop?, changes: List<RectF>) {
        val old = ps.ground
        val adapts = c.settings.adaptInk
        val same = old.paper == paper && old.adapts == adapts
        if (same && old.backdrop === backdrop && published[ps.slot] === old) return
        val ground = InkGround(paper, backdrop, adapts)
        ps.ground = ground
        published[ps.slot] = ground
        if (!same) {
            c.tiles.invalidateLayer(ps.slot, TileGrid.LAYER_INK, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        } else if (adapts) {
            for (r in changes) c.tiles.invalidateLayer(ps.slot, TileGrid.LAYER_INK, r.left - 1f, r.top - 1f, r.right + 1f, r.bottom + 1f)
        }
        if (c.textEditor.editingSlot === ps) c.textEditor.reposition()
        c.invalidate()
    }
}
