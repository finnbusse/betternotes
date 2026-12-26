package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.RectF
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine

/**
 * Selected ink as pictures that float above their page while the tiles are drawn without it
 * (`RENDER_SKIP_SELECTED`). The tiles come one by one, those of the highlighters and those of the ink
 * apart from each other. So there is a picture for either layer, and each is shown where the tiles
 * of its layer do not have the ink ([isIn]): it is never missing, and never there twice.
 */
internal class LiftedInk(
    val slot: PageSlot,
    private val page: EnginePage,
    /** The selected highlighters and the other strokes; null when there are none. */
    val highlight: Bitmap?,
    val ink: Bitmap?,
    /** The part of the page the pictures show, as it was when they were made, and their pixels per pt. */
    val rect: RectF,
    val scale: Float,
    /** The first state of the page (`NativeEngine.pageBoxesRevision`) that has the ink selected. */
    private val since: Long,
    /** The revision of the page that changed the ink last, 0 when that was before it was selected. */
    private val changed: Long,
    /** The one shape that is selected, while there is no picture of it as it is now; then there is no other. */
    val shape: WetStroke? = null,
) {
    /** Where it has been moved since the pictures were made (page pt). */
    val place = Affine.identity()

    /** The first state of the page in which the ink is not selected any more. */
    var until = Long.MAX_VALUE

    /** False once the page was closed: nothing of it is to be seen. */
    val isOpen: Boolean get() = slot.engine === page

    /** The same pictures above the [page] of [slot], which has the ink selected [since] that state, and [changed] last. */
    fun on(slot: PageSlot, page: EnginePage, since: Long, changed: Long): LiftedInk =
        LiftedInk(slot, page, highlight, ink, rect, scale, since, changed, shape).also { place.copyInto(it.place) }

    /** Whether the [tile] shows the ink, as it is now. */
    fun isIn(tile: Tile): Boolean =
        tile.upTo >= changed && (tile.flags and NativeEngine.RENDER_SKIP_SELECTED == 0 || tile.view < since || tile.view >= until)

    /** The area of the page (pt) it lies on now, into [out]. */
    fun area(out: RectF) {
        val b = FloatArray(4)
        Affine.mapBounds(place, rect.left, rect.top, rect.right, rect.bottom, b)
        out.set(b[0], b[1], b[2], b[3])
    }

    /** The layers it has something of, each with its picture; without one it is the [shape]. */
    inline fun forEachLayer(action: (layer: Int, picture: Bitmap?) -> Unit) {
        highlight?.let { action(TileGrid.LAYER_HIGHLIGHT, it) }
        ink?.let { action(TileGrid.LAYER_INK, it) }
        shape?.let { action(it.layer, null) }
    }
}
