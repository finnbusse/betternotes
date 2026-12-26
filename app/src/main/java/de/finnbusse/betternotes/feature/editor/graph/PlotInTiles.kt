package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.RectF
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.Tile

/**
 * Which tiles show the ink of a graph that is open on its page (`NativeEngine.plotLift`). They are drawn
 * without it one by one, and with it again when it is closed. Main thread.
 *
 * @param dirty the part of the page (pt) its ink lies on
 * @param since the first state of the page (`NativeEngine.pageBoxesRevision`) in which it is open
 */
internal class PlotInTiles(private val c: CanvasEditorController, val ps: PageSlot, private val page: EnginePage, private val dirty: RectF, private val since: Long) {
    /** The first state of the page in which it is closed again, and the revision with its new ink (0: it has the old one). */
    private var until = Long.MAX_VALUE
    private var changed = 0L
    private val seen = RectF()

    /** It was not closed yet. */
    val isLifted: Boolean get() = until == Long.MAX_VALUE

    /** False once the page was closed: nothing of it is to be seen. */
    val isOpen: Boolean get() = ps.engine === page

    private val isIn: (Tile) -> Boolean = { tile ->
        tile.upTo >= changed && (tile.flags and NativeEngine.RENDER_SKIP_LIFTED == 0 || tile.view < since || tile.view >= until)
    }

    /** No tile in view has its ink any more. */
    fun isOut(): Boolean {
        seen.set(dirty)
        return !c.renderer.cutToView(ps, seen) || !c.renderer.isInATile(ps, NativeEngine.LAYER_INK, seen, isIn)
    }

    /** It is closed: [until] is the first state in which that is so, [changed] the revision that has new ink, 0 when it has the old one. */
    fun close(until: Long, changed: Long) {
        this.until = until
        this.changed = changed
    }

    /** Whether all tiles on [area] have its ink again; asks for those that lack it. */
    fun isBack(area: RectF): Boolean {
        if (isLifted || !isOpen) return !isLifted
        seen.set(area)
        return c.renderer.isInAllTiles(ps, NativeEngine.LAYER_INK, seen, isIn)
    }

    /** Takes out of what is drawn next on [canvas] (px) where a tile has its ink. [area]: all that is drawn, on the page (pt). */
    fun clipOut(canvas: Canvas, area: RectF) {
        // a tile beside its ink never had any of it, however old it is
        seen.set(if (isLifted) dirty else area)
        if (c.renderer.cutToView(ps, seen)) c.renderer.clipOutTiles(canvas, ps, NativeEngine.LAYER_INK, seen, isIn)
    }
}
