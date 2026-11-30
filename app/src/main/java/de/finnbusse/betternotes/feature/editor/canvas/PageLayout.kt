package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.core.model.ScrollMode
import kotlin.math.max

/**
 * Placement of a document's pages in document space (pt). Paged documents are a vertical
 * column centred on x = 0 or a horizontal row centred on y = 0, separated by [gap]. An
 * infinite whiteboard is a single unbounded page with its origin at (0, 0).
 */
class PageLayout private constructor(
    val mode: ScrollMode,
    val infinite: Boolean,
    private val lefts: FloatArray,
    private val tops: FloatArray,
    private val widths: FloatArray,
    private val heights: FloatArray,
    val gap: Float,
) {
    val count: Int get() = lefts.size

    /** Bounds of all pages (doc space); infinite layouts report the page origin. */
    val boundsLeft: Float
    val boundsTop: Float
    val boundsRight: Float
    val boundsBottom: Float
    val maxPageWidth: Float
    val maxPageHeight: Float

    init {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        var mw = 0f
        var mh = 0f
        for (i in lefts.indices) {
            l = minOf(l, lefts[i]); t = minOf(t, tops[i])
            r = max(r, lefts[i] + widths[i]); b = max(b, tops[i] + heights[i])
            mw = max(mw, widths[i]); mh = max(mh, heights[i])
        }
        if (lefts.isEmpty()) { l = 0f; t = 0f; r = 0f; b = 0f }
        boundsLeft = l; boundsTop = t; boundsRight = r; boundsBottom = b
        maxPageWidth = mw; maxPageHeight = mh
    }

    fun left(i: Int): Float = lefts[i]
    fun top(i: Int): Float = tops[i]
    fun width(i: Int): Float = widths[i]
    fun height(i: Int): Float = heights[i]
    fun right(i: Int): Float = lefts[i] + widths[i]
    fun bottom(i: Int): Float = tops[i] + heights[i]
    fun centerX(i: Int): Float = lefts[i] + widths[i] / 2f
    fun centerY(i: Int): Float = tops[i] + heights[i] / 2f

    /** Index of the page containing the doc point, or -1 (points in gaps belong to no page). */
    fun pageAt(x: Float, y: Float): Int {
        if (count == 0) return -1
        if (infinite) return 0
        val i = nearest(x, y)
        return if (x >= lefts[i] && x <= right(i) && y >= tops[i] && y <= bottom(i)) i else -1
    }

    /** Index of the page closest to the doc point along the scroll axis (always valid when count > 0). */
    fun nearest(x: Float, y: Float): Int {
        if (count <= 1 || infinite) return 0
        val v = if (mode == ScrollMode.VERTICAL) y else x
        val starts = if (mode == ScrollMode.VERTICAL) tops else lefts
        val sizes = if (mode == ScrollMode.VERTICAL) heights else widths
        // binary search for the last page starting before v
        var lo = 0
        var hi = count - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= v) lo = mid else hi = mid - 1
        }
        // v may lie in the gap after page lo: pick the closer of lo and lo + 1
        if (lo + 1 < count && v > starts[lo] + sizes[lo]) {
            val distA = v - (starts[lo] + sizes[lo])
            val distB = starts[lo + 1] - v
            if (distB < distA) return lo + 1
        }
        return lo
    }

    /**
     * Writes the first and last index of pages intersecting the doc rect into [out]
     * (`out[0] > out[1]` when none).
     */
    fun visibleRange(l: Float, t: Float, r: Float, b: Float, out: IntArray) {
        if (count == 0) { out[0] = 0; out[1] = -1; return }
        if (infinite) { out[0] = 0; out[1] = 0; return }
        val vertical = mode == ScrollMode.VERTICAL
        var first = nearest(if (vertical) 0f else l, if (vertical) t else 0f)
        var last = nearest(if (vertical) 0f else r, if (vertical) b else 0f)
        // nearest may pick a page just outside; trim pages not intersecting
        while (first <= last && !intersects(first, l, t, r, b)) first++
        while (last >= first && !intersects(last, l, t, r, b)) last--
        out[0] = first
        out[1] = last
    }

    private fun intersects(i: Int, l: Float, t: Float, r: Float, b: Float): Boolean =
        lefts[i] < r && right(i) > l && tops[i] < b && bottom(i) > t

    companion object {
        const val DEFAULT_GAP = 18f

        fun infinite(): PageLayout = PageLayout(
            ScrollMode.VERTICAL, true, floatArrayOf(0f), floatArrayOf(0f), floatArrayOf(0f), floatArrayOf(0f), 0f,
        )

        /** Lays out pages of the given sizes (pt). */
        fun build(widths: FloatArray, heights: FloatArray, mode: ScrollMode, gap: Float = DEFAULT_GAP): PageLayout {
            val n = widths.size
            val lefts = FloatArray(n)
            val tops = FloatArray(n)
            var cursor = 0f
            for (i in 0 until n) {
                if (mode == ScrollMode.VERTICAL) {
                    lefts[i] = -widths[i] / 2f
                    tops[i] = cursor
                    cursor += heights[i] + gap
                } else {
                    tops[i] = -heights[i] / 2f
                    lefts[i] = cursor
                    cursor += widths[i] + gap
                }
            }
            return PageLayout(mode, false, lefts, tops, widths.copyOf(), heights.copyOf(), gap)
        }
    }
}
