package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.feature.editor.render.BackdropSource
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkGeometry
import de.finnbusse.betternotes.feature.editor.render.InkGround
import de.finnbusse.betternotes.feature.editor.render.InkTone
import de.finnbusse.betternotes.feature.pdf.PdfLink
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex

/** Editor-side state of one page of the open document. Main thread only unless noted. */
class PageSlot(var entity: PageEntity, val slot: Int) {
    val id: String get() = entity.id
    val infinite: Boolean get() = entity.isInfinite

    /** Index in the current layout (document order). */
    var index = 0

    var engine: EnginePage? = null
    var loading = false
    var closing = false

    /** Box elements (images, text) in z-order; refreshed after mutations. */
    var boxes: List<BoxItem> = emptyList()
    var boxesRevision = Long.MIN_VALUE

    /** The `elementsJson` [boxes] were parsed from. */
    var boxesJson: String? = null

    /** What the ink and text of the page are seen on; kept by [PageGrounds]. */
    var ground = InkGround(InkContrast.paperOf(entity), null, true)

    /** Whether everything under the ink has been looked at since the page was opened. */
    var groundKnown = false

    /** Page areas in which the ground is about to change: ink tiles there keep their look until it has. */
    var groundHeld: List<RectF> = emptyList()

    /** The images that were missing when their ground was looked at. */
    var groundMissing: Set<String> = emptySet()
    var groundRequest: BackdropSource.Request? = null
    var groundJob: Job? = null

    var links: List<PdfLink>? = null
    var linksLoading = false
    var pdfPreview: Bitmap? = null
    var pdfPreviewLoading = false

    /** Width/height for tile clipping (0 for infinite pages). */
    val clipW: Float get() = if (infinite) 0f else entity.width
    val clipH: Float get() = if (infinite) 0f else entity.height
}

/**
 * Document-level undo order on top of the per-page engine histories. Each entry is the number
 * of engine undo steps one user action created on a page (text edits and crops group several).
 */
class History {
    /** One undo step: [steps] engine steps on [pageId], a page-text [group] spanning pages, or lines that went to a new page ([room]). */
    class Entry internal constructor(val pageId: String, val steps: Int, internal val group: FlowGroup?, internal val room: RoomStep? = null) {
        constructor(pageId: String, steps: Int) : this(pageId, steps, null)

        /** The higher, the later it was done. */
        internal var number = 0

        internal fun isOn(page: String?) = pageId == page && group == null && room == null
    }

    private val undo = ArrayList<Entry>()
    private val redo = ArrayList<Entry>()
    private var count = 0

    /** [count] when lines came to a page for the last time ([mark]). */
    private var marked = 0

    /** Whoever moves lines between two pages of the document holds it: one at a time, in whichever window. */
    internal val turn = Mutex()

    /** Called after every change (several controllers of one document share a history). */
    val listeners = ArrayList<() -> Unit>()

    /** The number of the step that was done last. */
    internal val latest: Int get() = count

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()

    private fun changed() {
        for (l in listeners.toList()) l()
    }

    private fun add(entry: Entry) {
        entry.number = ++count
        undo += entry
        if (undo.size > MAX) undo.removeAt(0)
        forgetOld(entry.pageId)
        redo.clear()
        changed()
    }

    /** The engine keeps so many steps of each page. What is older on [pageId] cannot be taken back any more, and is no step. */
    private fun forgetOld(pageId: String) {
        var steps = 0
        for (i in undo.indices.reversed()) {
            val e = undo[i]
            // whatever lines went from here to another page was one step here
            steps += if (e.isOn(pageId)) e.steps else if (e.room != null && e.pageId == pageId) 1 else continue
            if (steps > PAGE_MAX && i < undo.lastIndex) undo.removeAt(i)
        }
    }

    fun push(pageId: String, steps: Int) {
        if (steps > 0) add(Entry(pageId, steps))
    }

    /** Pushes one page-text undo step covering several pages. */
    internal fun pushGroup(group: FlowGroup) {
        add(Entry(group.parts.first().pageId, 0, group))
    }

    /** A page was re-created under a new id (page-text undo): entries follow it. */
    internal fun remapPage(old: String, new: String) {
        for (e in undo + redo) e.group?.parts?.forEach {
            if (it.pageId == old) it.pageId = new
            if (it.anchor == old) it.anchor = new
        }
    }

    /** Pushes the step that took lines to a new page. */
    internal fun pushRoom(step: RoomStep) = add(Entry(step.source, 0, null, step))

    /** Lines come to a page in this moment: what is done from now on is later than this, and an entry of its own. */
    internal fun mark(): Int {
        marked = count
        return count
    }

    /**
     * Puts [step] where the page its lines went to has it: behind what was done there before they
     * came ([RoomStep.mark]), in front of what was done there since. It is recorded only when they
     * are on the disk, and until then somebody may write there in another window.
     */
    internal fun order(step: RoomStep) {
        val at = undo.indexOfFirst { it.room === step }
        if (at < 0) return
        val later = undo.subList(0, at).filter { it.isOn(step.target) && it.number > step.mark }
        val earlier = undo.subList(at + 1, undo.size).filter { it.isOn(step.target) && it.number <= step.mark }
        if (later.isEmpty() && earlier.isEmpty()) return
        val entry = undo[at]
        undo.removeAll(later + earlier)
        undo.addAll(undo.indexOf(entry) + 1, later)
        undo.addAll(undo.indexOf(entry), earlier)
    }

    /**
     * The lines of [step] were taken from [pageId] again. When that took a step of its own ([over])
     * because something else was done there since, undo of that something goes back to before the
     * lines came, all at once: between the two they would be seen there again.
     */
    internal fun cleared(step: RoomStep, pageId: String, over: Boolean) {
        val since = undo.filter { it.isOn(pageId) && it.number > step.mark }
        if (over && since.isNotEmpty()) {
            val last = since.last()
            undo[undo.indexOf(last)] = Entry(pageId, since.sumOf { it.steps } + 2).also { it.number = last.number }
            undo.removeAll(since)
        }
        // what was taken back there since can be brought back only after the lines
        val at = redo.indexOfFirst { it.room === step }
        val before = redo.size
        redo.removeAll(redo.subList(at + 1, redo.size).filter { it.isOn(pageId) && it.number > step.mark })
        if (redo.size != before) changed()
    }

    /** [entry] could not be done again just now: it waits for the next try, unless something new came after it. */
    internal fun notRedone(entry: Entry) {
        val isLatest = undo.lastOrNull() === entry
        undo.remove(entry)
        if (isLatest) redo += entry
        changed()
    }

    /**
     * [entry], lines that went to another page, cannot be taken back ([undone]) or brought back any more. The
     * engine stands in front of that step on their own page, so what lies beyond it there is out of reach as
     * well; what lies on this side of it can still be done, in both directions.
     */
    internal fun blocked(entry: Entry, undone: Boolean) {
        undo.remove(entry)
        redo.remove(entry)
        val beyond = if (undone) undo else redo
        beyond.removeAll { it.group == null && it.pageId == entry.pageId }
        for (e in beyond) e.room?.onStepsLost(entry.pageId)
        for (e in beyond) e.group?.parts?.forEach { if (it.pageId == entry.pageId) it.detached = true }
        changed()
    }

    /** Adds steps to the latest entry of [pageId] (grouping), or pushes a new one. */
    fun extendLast(pageId: String, steps: Int) {
        val last = undo.lastOrNull()
        if (last != null && last.isOn(pageId) && last.number > marked) {
            undo[undo.size - 1] = Entry(pageId, last.steps + steps).also { it.number = last.number }
            forgetOld(pageId)
            redo.clear()
            changed()
        } else {
            push(pageId, steps)
        }
    }

    /** What [popUndo] or [popRedo] would give. */
    internal fun next(undo: Boolean): Entry? = (if (undo) this.undo else redo).lastOrNull()

    fun popUndo(): Entry? = undo.removeLastOrNull()?.also { redo += it; changed() }
    fun popRedo(): Entry? = redo.removeLastOrNull()?.also { undo += it; changed() }

    fun pages(): Set<String> {
        val out = HashSet<String>()
        for (e in undo + redo) {
            val g = e.group
            e.room?.let { out += it.pages }
            if (g == null) out += e.pageId else g.parts.forEach { if (!it.detached) out += it.pageId }
        }
        return out
    }

    /**
     * Forgets the steps on a page that was closed or deleted: the engine does not know them any more.
     * Page-text steps keep their part of the page, detached from its (gone) engine history: their undo
     * re-creates the page from what they recorded. A step that took lines to the page stays as well.
     */
    fun dropPage(pageId: String) {
        var changed = false
        for (e in undo + redo) e.room?.onStepsLost(pageId)
        for (e in undo + redo) e.group?.parts?.forEach { if (it.pageId == pageId && !it.detached) { it.detached = true; changed = true } }
        if (undo.removeAll { it.group == null && it.pageId == pageId } or redo.removeAll { it.group == null && it.pageId == pageId }) changed = true
        if (changed) changed()
    }

    private companion object {
        const val MAX = 500

        /** `UNDO_LIMIT` of the engine. */
        const val PAGE_MAX = 100
    }
}

/**
 * Geometry of a wet (in-progress or just committed) stroke in page coordinates. Frozen contours
 * are collected into immutable chunk paths (cached by the GPU renderer) so the per-frame cost
 * stays bounded for long strokes; only the newest chunk and the tail change.
 */
class WetStroke(val slot: PageSlot, argb: Int, val highlighter: Boolean, val pencil: Boolean = false, val exact: Boolean = false) {
    /**
     * Colour the stroke would be committed with; a pencil's tone (alpha) follows the pressure.
     * It is shown readable on what lies under it ([InkTone]) unless the stroke is [exact].
     */
    var argb: Int = argb
    val chunks = ArrayList<Path>()
    var current = Path().apply { fillType = Path.FillType.WINDING }
        private set
    private var currentCount = 0
    val tail = Path().apply { fillType = Path.FillType.WINDING }

    /** The tiles it becomes part of. */
    val layer: Int get() = if (highlighter) TileGrid.LAYER_HIGHLIGHT else TileGrid.LAYER_INK

    /** Set when the stroke was committed: page area and revision whose tiles replace it. */
    var committed = false
    var commitRevision = 0L
    val dirty = FloatArray(4)

    /** The zoom level of the tiles it was written on: all of it was in view there. */
    var level = 0

    /** Applies a `strokeAdd` delta. */
    fun apply(delta: FloatArray) {
        if (delta.size < 3) return
        if (delta[0] == 1f) {
            chunks.clear()
            chunkBounds.setEmpty()
            if (currentCount > 0) current = Path().apply { fillType = Path.FillType.WINDING }
            currentCount = 0
        }
        val frozen = delta[1].toInt()
        val tailCount = delta[2].toInt()
        var off = 3
        for (i in 0 until frozen) {
            off = InkGeometry.appendContours(delta, off, 1, current)
            if (off < 0) return
            currentCount++
            if (currentCount >= CHUNK) {
                chunks += current
                @Suppress("DEPRECATION") current.computeBounds(part, true)
                chunkBounds.union(part)
                current = Path().apply { fillType = Path.FillType.WINDING }
                currentCount = 0
            }
        }
        tail.rewind()
        InkGeometry.appendContours(delta, off, tailCount, tail)
    }

    val isEmpty: Boolean get() = chunks.isEmpty() && current.isEmpty && tail.isEmpty

    private val chunkBounds = RectF()
    private val part = RectF()

    /** The page area of the stroke, into [out]. */
    @Suppress("DEPRECATION")
    fun bounds(out: RectF) {
        out.set(chunkBounds)
        current.computeBounds(part, true)
        out.union(part)
        tail.computeBounds(part, true)
        out.union(part)
    }

    private companion object {
        const val CHUNK = 48
    }
}

/** Fading laser pointer trail in document coordinates. Times are uptime ms, like those of events and frames. */
class LaserTrail {
    private val cap = 256
    val xs = FloatArray(cap)
    val ys = FloatArray(cap)
    val ts = LongArray(cap)
    var start = 0
        private set
    var size = 0
        private set
    var down = false
    var lastX = 0f
    var lastY = 0f
    var upTime = 0L

    fun add(x: Float, y: Float, t: Long) {
        val i = (start + size) % cap
        xs[i] = x; ys[i] = y; ts[i] = t
        if (size < cap) size++ else start = (start + 1) % cap
        lastX = x; lastY = y
    }

    fun at(k: Int): Int = (start + k) % cap

    /** Drops points older than [maxAge] ms. */
    fun expire(now: Long, maxAge: Long) {
        while (size > 0 && now - ts[start] > maxAge) {
            start = (start + 1) % cap
            size--
        }
    }
}

/** A search hit highlight (page coordinates) that fades out from [startMs] (uptime) on. */
class Flash(val pageId: String, val rects: List<RectF>, val quiet: Boolean = false) {
    /** When it lit up (uptime ms); 0 while the page is still on its way there. */
    var startMs = 0L
}
