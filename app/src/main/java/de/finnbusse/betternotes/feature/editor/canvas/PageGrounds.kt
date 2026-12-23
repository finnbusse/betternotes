package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.RectF
import de.finnbusse.betternotes.feature.editor.render.BackdropSource
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkGround
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps [PageSlot.ground] - what the ink of a page is seen on - in step with everything that lies
 * under the ink: the paper, the PDF page, images and filled text boxes, however they changed.
 *
 * [update] is called whenever one of them may have changed; it compares and does nothing when
 * they are the same. Most changes are known at once ([BackdropSource.known]): something was
 * moved, undone, got another colour, or the page was open before. Then the ground is exchanged
 * before anything is drawn again. Only a picture nobody has seen in this size yet has to be
 * looked at, off the main thread, and nothing is shown in a wrong colour meanwhile:
 *
 * - On an open page the ink around the change keeps its look ([PageSlot.groundHeld]) until it is
 *   drawn anew, once.
 * - A page that opens, or gets another paper, shows its ink at once except on the pictures
 *   nobody has looked at ([InkGround.unknown]); there it follows, the visible ones first. (A PDF
 *   page counts as light until it was looked at.)
 *
 * Ink tiles are drawn again only where the ground differs.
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
        ps.groundHeld = emptyList()
        ps.groundMissing = emptySet()
        if (request == null) {
            ps.groundKnown = ps.engine != null
            show(ps, paper, null)
            return
        }
        val now = c.app.backdrops.known(request)
        if (now.isFinal) {
            settle(ps, paper, now)
            return
        }
        if (!ps.groundKnown || ps.ground.paper != paper) {
            show(ps, paper, now)
        } else {
            ps.groundHeld = now.unknown + BackdropSource.changes(ps.ground.backdrop, now.backdrop)
        }
        working++
        ps.groundJob = c.scope.launch {
            try {
                c.app.backdrops.look(request, visible(ps)).collect { result ->
                    if (result.isFinal) settle(ps, paper, result) else if (ps.groundHeld.isEmpty()) show(ps, paper, result)
                }
            } finally {
                working--
            }
        }
    }

    private fun settle(ps: PageSlot, paper: Int, result: BackdropSource.Result) {
        ps.groundKnown = true
        ps.groundMissing = result.missing
        if (ps.groundHeld.isNotEmpty()) {
            ps.groundHeld = emptyList()
            c.invalidate()
        }
        show(ps, paper, result)
    }

    /** The visible area of the page. */
    private fun visible(ps: PageSlot): RectF? {
        if (!c.viewport.hasSize) return null
        val area = FloatArray(4)
        c.viewport.visibleDocRect(area)
        return RectF(area[0], area[1], area[2], area[3]).apply { offset(-c.pageLeft(ps), -c.pageTop(ps)) }
    }

    /** The image [asset] was loaded: it may have been missing when its page was looked at. */
    fun onImageLoaded(asset: String) {
        for (ps in c.slots) {
            if (asset !in ps.groundMissing) continue
            ps.groundRequest = null
            update(ps)
        }
    }

    /** `AppSettings.adaptInk` was switched. */
    fun onAdaptChanged() {
        for (ps in c.slots) show(ps, InkGround(ps.ground.paper, ps.ground.backdrop, c.settings.adaptInk, ps.ground.unknown))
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

    private fun show(ps: PageSlot, paper: Int, result: BackdropSource.Result?) =
        show(ps, InkGround(paper, result?.backdrop, c.settings.adaptInk, result?.unknown ?: emptyList()))

    /** Exchanges the ground of [ps]. */
    private fun show(ps: PageSlot, ground: InkGround) {
        val old = ps.ground
        val same = old.paper == ground.paper && old.adapts == ground.adapts
        if (same && old.backdrop === ground.backdrop && old.unknown == ground.unknown && published[ps.slot] === old) return
        ps.ground = ground
        published[ps.slot] = ground
        c.tiles.onGround(ps.slot, ground, if (same) BackdropSource.changes(old.backdrop, ground.backdrop) else null)
        if (c.textEditor.editingSlot === ps) c.textEditor.reposition()
        c.invalidate()
    }
}
