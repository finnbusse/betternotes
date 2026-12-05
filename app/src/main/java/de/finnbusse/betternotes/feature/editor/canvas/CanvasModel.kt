package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.InkGeometry
import de.finnbusse.betternotes.feature.pdf.PdfLink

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
    var hasSelection = false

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
    class Entry(val pageId: String, val steps: Int)

    private val undo = ArrayList<Entry>()
    private val redo = ArrayList<Entry>()

    /** Called after every change (several controllers of one document share a history). */
    val listeners = ArrayList<() -> Unit>()

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()

    private fun changed() {
        for (l in listeners.toList()) l()
    }

    fun push(pageId: String, steps: Int) {
        if (steps <= 0) return
        undo += Entry(pageId, steps)
        if (undo.size > MAX) undo.removeAt(0)
        redo.clear()
        changed()
    }

    /** Adds steps to the latest entry of [pageId] (grouping), or pushes a new one. */
    fun extendLast(pageId: String, steps: Int) {
        val last = undo.lastOrNull()
        if (last != null && last.pageId == pageId) {
            undo[undo.size - 1] = Entry(pageId, last.steps + steps)
            redo.clear()
            changed()
        } else {
            push(pageId, steps)
        }
    }

    fun popUndo(): Entry? = undo.removeLastOrNull()?.also { redo += it; changed() }
    fun popRedo(): Entry? = redo.removeLastOrNull()?.also { undo += it; changed() }

    fun pages(): Set<String> = (undo.map { it.pageId } + redo.map { it.pageId }).toSet()

    /** Forgets everything about a page (deleted). */
    fun dropPage(pageId: String) {
        if (undo.removeAll { it.pageId == pageId } or redo.removeAll { it.pageId == pageId }) changed()
    }

    private companion object {
        const val MAX = 500
    }
}

/**
 * Geometry of a wet (in-progress or just committed) stroke in page coordinates. Frozen contours
 * are collected into immutable chunk paths (cached by the GPU renderer) so the per-frame cost
 * stays bounded for long strokes; only the newest chunk and the tail change.
 */
class WetStroke(val slot: PageSlot, val argb: Int, val highlighter: Boolean) {
    val chunks = ArrayList<Path>()
    var current = Path().apply { fillType = Path.FillType.WINDING }
        private set
    private var currentCount = 0
    val tail = Path().apply { fillType = Path.FillType.WINDING }

    /** Set when the stroke was committed: page area and revision whose tiles replace it. */
    var committed = false
    var commitRevision = 0L
    val dirty = FloatArray(4)

    /** Applies a `strokeAdd` delta. */
    fun apply(delta: FloatArray) {
        if (delta.size < 3) return
        if (delta[0] == 1f) {
            chunks.clear()
            current = Path().apply { fillType = Path.FillType.WINDING }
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
                current = Path().apply { fillType = Path.FillType.WINDING }
                currentCount = 0
            }
        }
        tail.rewind()
        InkGeometry.appendContours(delta, off, tailCount, tail)
    }

    val isEmpty: Boolean get() = chunks.isEmpty() && current.isEmpty && tail.isEmpty

    private companion object {
        const val CHUNK = 48
    }
}

/** Fading laser pointer trail in document coordinates. */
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

    fun clear() { size = 0; start = 0 }
}

/** A search hit highlight (page coordinates) that fades out. */
class Flash(val pageId: String, val rects: List<RectF>, val startMs: Long)
