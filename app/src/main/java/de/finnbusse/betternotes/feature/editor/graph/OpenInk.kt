package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.RectF
import android.util.Log
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages

/** What was found where a graph was. */
internal enum class FoundInk { AS_IT_WAS, CHANGED, GONE }

/** What has become of the ink of a graph. [ink] is null when nothing was different, and then nothing was written. */
internal class ReplacedInk(val ink: InsertedInk?)

/**
 * The ink of a graph that is open again. It stays on its page as it is until [replace], also on the disk
 * and in every export; the canvas that shows the graph only leaves it out. Main thread.
 */
internal interface OpenInk {
    /**
     * Opens it on its page: from here on it is the one graph there that [replace] would change. The page goes on
     * showing it. When it is [FoundInk.CHANGED] since it was read, the one that is there now is open; when it is
     * [FoundInk.GONE], none is.
     */
    fun open(): FoundInk

    /** Its picture is there, and the pages go on without it. */
    fun hide()

    /** Nothing in view shows it any more, so another picture can be drawn in its place. That stays so until it is closed. */
    val isOut: Boolean

    /** It was closed, and the pages show it themselves wherever they are in view. */
    val isBack: Boolean

    /** Takes out of what is drawn next on [canvas] (screen) where the pages show it themselves. */
    fun clipOut(canvas: Canvas)

    /** The page has another graph in its place by now, or none. The same one made of other strokes is none, and is open from here on. */
    fun hasChanged(): Boolean

    /** What it looks like; null when it cannot be read. */
    fun sheet(): PlotSheet?

    /** Closes it as it is. */
    fun close()

    /** Closes it and makes it what [spec] says, in one step of undo. Null: the page did not take that, and it is still open. */
    fun replace(spec: String): ReplacedInk?
}

/**
 * The graph that `NativeEngine.plotAt` finds at ([x], [y]) of the page [pageId] of a canvas.
 *
 * @param text what it was when it was read
 * @param reach how far from there it may be, in pt
 * @param sheetOf what a text of the engine looks like
 */
internal class InkOnPage(
    private val c: CanvasEditorController,
    private val pageId: String,
    text: String,
    val x: Float,
    val y: Float,
    val reach: Float,
    private val sheetOf: (String) -> PlotSheet?,
) : OpenInk {
    /** What was read there last. */
    var text: String = text
        private set

    private var tiles: PlotInTiles? = null

    /** All of it, before and after a change, on the page (pt). */
    private val area = RectF()
    private var hasLeft = false

    override fun open(): FoundInk {
        // a page has one open graph at most
        SharedPages.dropPulls(c.docId)
        val ps = c.slot(pageId) ?: return FoundInk.GONE
        val page = c.loadNow(ps)?.takeIf { !it.readOnly } ?: return FoundInk.GONE
        val now = read(page) ?: return FoundInk.GONE
        val d = FloatArray(4)
        if (c.engineCall { NativeEngine.plotLift(page.handle, x, y, reach, d) } != true) return FoundInk.GONE
        val since = c.engineCall { NativeEngine.pageBoxesRevision(page.handle) } ?: 0L
        // NaN: nothing of it is to be seen, and no tile is waited for
        if (d[0].isNaN()) area.setEmpty() else area.set(d[0], d[1], d[2], d[3])
        tiles = PlotInTiles(c, ps, page, RectF(area), since)
        hasLeft = false
        return if (now == text) FoundInk.AS_IT_WAS else FoundInk.CHANGED.also { text = now }
    }

    private fun read(page: EnginePage): String? = c.engineCall { NativeEngine.plotAt(page.handle, x, y, reach, FloatArray(AXES)) }

    override fun hide() {
        val t = tiles?.takeIf { it.isLifted && it.isOpen } ?: return
        c.skipLifted(t.ps, true)
        redraw(t.ps)
    }

    override val isOut: Boolean
        get() {
            val t = tiles ?: return true
            if (!hasLeft && t.isLifted) hasLeft = isInView(t.ps) && t.isOut()
            // where nobody sees it anything can be drawn, and it is asked again when somebody does
            return hasLeft || !isInView(t.ps)
        }

    private val seen = RectF()

    private fun isInView(ps: PageSlot): Boolean {
        seen.set(area)
        return c.renderer.cutToView(ps, seen)
    }

    override val isBack: Boolean get() = tiles?.isBack(area) ?: true

    override fun clipOut(canvas: Canvas) {
        tiles?.clipOut(canvas, area)
    }

    override fun hasChanged(): Boolean {
        val ps = tiles?.takeIf { it.isOpen && it.isLifted }?.ps ?: return false
        val page = ps.engine ?: return false
        if (read(page) != text) return true
        // On a page that went back to an earlier state the same graph can be made of other strokes: they are left out like the first ones.
        val d = FloatArray(4)
        if (c.engineCall { NativeEngine.plotLift(page.handle, x, y, reach, d) } == true && !d[0].isNaN()) {
            area.union(d[0], d[1], d[2], d[3])
            redraw(ps)
        }
        return false
    }

    override fun sheet(): PlotSheet? = sheetOf(text)

    override fun close() {
        val t = tiles?.takeIf { it.isLifted } ?: return
        val page = t.ps.engine
        if (t.isOpen && page != null) c.engineCall { NativeEngine.plotDrop(page.handle, FloatArray(4)) }
        closed(t, changed = 0L)
    }

    /** The page shows it again. [changed]: the revision that has new ink, 0 when it is the old one. */
    private fun closed(t: PlotInTiles, changed: Long) {
        val until = t.ps.engine?.takeIf { t.isOpen }?.let { page -> c.engineCall { NativeEngine.pageBoxesRevision(page.handle) } } ?: 0L
        t.close(until, changed)
        c.skipLifted(t.ps, false)
        redraw(t.ps)
    }

    private fun redraw(ps: PageSlot) {
        c.tiles.invalidateLayer(ps.slot, NativeEngine.LAYER_INK, area.left - 1f, area.top - 1f, area.right + 1f, area.bottom + 1f)
        c.invalidate()
    }

    override fun replace(spec: String): ReplacedInk? {
        val t = tiles?.takeIf { it.isLifted } ?: return null
        val page = t.ps.engine?.takeIf { t.isOpen && !it.readOnly } ?: return null.also { c.readOnlyPageTouched(t.ps) }
        val d = FloatArray(4)
        val now = System.currentTimeMillis()
        val count = try {
            NativeEngine.plotReplace(page.handle, spec, now, d)
        } catch (e: RuntimeException) {
            Log.e("OpenInk", "the graph was not changed", e)
            return null
        }
        // Nothing was different. Or nothing of it was left, for whatever reason: what was made of it is there all the same.
        val isNew = count == 0 && read(page) == null
        val written = if (isNew) c.engineCall { NativeEngine.plotCommit(page.handle, spec, now, d) } ?: 0 else count
        if (written == 0) {
            closed(t, changed = 0L)
            return ReplacedInk(null)
        }
        val revision = c.engineCall { NativeEngine.pageRevision(page.handle) } ?: 0L
        area.union(d[0], d[1], d[2], d[3])
        closed(t, revision)
        c.applied(t.ps, d, 1, layer = NativeEngine.LAYER_INK)
        return ReplacedInk(InsertedInk(d[0], d[1], d[2], d[3], revision))
    }

    private companion object {
        /** So many numbers say where the axes are. */
        const val AXES = 11
    }
}
