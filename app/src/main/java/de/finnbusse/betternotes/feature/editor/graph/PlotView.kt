package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.graph.RowsUnderPills.Companion.BESIDE
import de.finnbusse.betternotes.feature.editor.graph.RowsUnderPills.Companion.CLEAR
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Where the page goes while the keyboard is open: whoever writes a task and draws the graph below it
// has to see both, the graph and the last line above it. Lengths are dp of the window, or pt of the page.

/** How [this] view of a page looks in px, when it is given in dp. */
internal fun PageView.inPx(density: Float) = PageView(scale * density, left * density, top * density)

/**
 * The part of the window in which the page is seen.
 *
 * @property left and
 * @property right its edges: those of the window, of the page panel, of the other notebook, or of a keyboard at the side
 * @property barTop and
 * @property barBottom edges of the pills over the page
 * @property bottom upper edge of the keyboard; lower edge of the window when that stands at the side
 * @property isNarrow a phone: its page is wider than its window, so the graph and not the page comes to the middle
 * @property pageWidth size of the page in pt, 0 for a board
 */
@Immutable
internal data class PlotStage(
    val left: Float,
    val right: Float,
    val barTop: Float,
    val barBottom: Float,
    val bottom: Float,
    val isNarrow: Boolean,
    val pageWidth: Float,
)

/** From one place to another across the page or the window. */
@Immutable
internal data class Reach(val from: Float, val to: Float)

/**
 * A row of what lies over the page at the top: the pills, or the bar of a recording below them. From its upper
 * to its lower edge, and the [gaps] between and beside it in which the page is seen, from left to right in dp.
 */
@Immutable
internal data class Cover(val top: Float, val bottom: Float, val gaps: List<Reach> = emptyList())

/**
 * A line of writing on the page, or anything else that should not be cut: from its upper to its lower edge in pt.
 *
 * @property words what stands in it, from left to right
 */
@Immutable
internal data class InkRow(val top: Float, val bottom: Float, val words: List<Reach> = emptyList()) {
    /** Not a picture, nor axes: these may go on behind the pills. */
    val isLine: Boolean get() = bottom - top <= LINE

    companion object {
        /** No line of writing is higher than this, in pt. */
        const val LINE = 34f
    }
}

/**
 * What is to be seen of the page, in pt of it.
 *
 * @property graph the axes from tip to tip
 * @property sliders the boxes of the sliders ([SliderSpots.box])
 * @property first the slider that is held or has just come: with the graph it goes before the others
 * @property rows what is written above the graph
 */
@Immutable
internal class PlotScene(val graph: PlotArea, val sliders: List<Rect> = emptyList(), val first: Rect? = null, val rows: List<InkRow> = emptyList())

internal object PlotView {
    /** So much stays free between the page and what lies over it. */
    const val GAP = 12f

    /** Room for the pill of a point above the graph, … */
    private const val ABOVE = 52f

    /** … and for the lower handle, or a finger, below it. */
    private const val BELOW = 21f

    /** The upper handle beyond the name of its axis: less than this below the pills it would be half behind them. */
    private const val HANDLE = 23f

    /** So far an axis ends from the edge: the handle beyond it stands clear of the gestures of the system. */
    private const val TO_EDGE = 49f
    private const val TO_EDGE_NARROW = 47f

    /** The same on the right, behind the name of the axis; a slider has no handle and can stand nearer. */
    private const val TO_RIGHT = 45f
    private const val TO_RIGHT_NARROW = 47f
    private const val SLIDER_TO_RIGHT = 14f

    /** How far the names x and y reach beyond the tips. */
    private const val NAME_X = 7.64f
    private const val NAME_Y = 11.22f

    /** dp per pt. A page is not shown larger than it is on paper, about. */
    private const val MOST = 1.98f

    /** For a whole line of writing a centimetre may become this small, … */
    private const val FOR_ROWS = 45f / CENTIMETRE

    /** … and for sliders this small. Rather than that one cannot be seen it becomes smaller still, as long as a finger can take a knob. */
    private const val FOR_SLIDERS = 44f / CENTIMETRE
    private const val FOR_SLIDERS_NARROW = 24f / CENTIMETRE
    private const val FOR_ALL_SLIDERS = 28f / CENTIMETRE

    /** On a phone everything is small already: there it gets smaller by a tenth at most. */
    private const val LITTLE = .9f

    /** Elsewhere by so much, where the bar of a recording is below the pills as well. */
    private const val FAR_LITTLE = .8f

    /** In a window that is too low for a good scale it may become so much of what the graph alone has, for a slider that is not seen otherwise. */
    private const val FOR_ONE_SLIDER = .75f

    /** In such steps it is tried. */
    private const val STEP = .25f / CENTIMETRE

    /** Smaller than this nothing of a graph can be read, however low the window is. */
    private const val LEAST = .2f
    private const val PLACES = 20

    /** Farther from the middle than this the page looks as if it had slipped, no word is worth that. */
    private const val ASIDE = 96f

    /** In a wide window, and on a phone, that is so much of its width where the bar of a recording is below the pills as well. */
    private const val ASIDE_PART = .1f
    private const val ASIDE_STEP = 8f

    /** So much it counts there that the page is a tenth smaller; as far to the side as it may lie counts 1. For the rest see [RowsUnderPills]. */
    private const val SMALLER = 4f

    /** The upper edge of the page is never lower than this below the pills. */
    private const val PAGE_BELOW_BAR = 8f

    /** What has to fit, in pt. */
    private class Need(val left: Float, val top: Float, val right: Float, val bottom: Float, val toRight: Float)

    private fun need(scene: PlotScene, sliders: List<Rect>, isNarrow: Boolean): Need {
        val g = scene.graph
        val name = g.right + NAME_X
        val right = max(name, sliders.maxOfOrNull { it.right } ?: name)
        return Need(
            min(g.left, sliders.minOfOrNull { it.left } ?: g.left), g.top - NAME_Y, right, max(g.bottom, sliders.maxOfOrNull { it.bottom } ?: g.bottom),
            if (right > name) SLIDER_TO_RIGHT else if (isNarrow) TO_RIGHT_NARROW else TO_RIGHT,
        )
    }

    private fun toEdge(stage: PlotStage) = if (stage.isNarrow) TO_EDGE_NARROW else TO_EDGE

    /** Upper edge of what is free. On a phone the room above the graph is distance enough from the pills. */
    private fun top(stage: PlotStage) = stage.barBottom + if (stage.isNarrow) 0f else GAP

    /** The largest scale at which [need] fits. */
    private fun scaleOf(stage: PlotStage, need: Need): Float {
        val high = (stage.bottom - GAP - top(stage) - ABOVE - BELOW) / (need.bottom - need.top)
        val wide = (stage.right - stage.left - toEdge(stage) - need.toRight) / (need.right - need.left)
        return min(high, wide).coerceIn(LEAST, MOST)
    }

    /**
     * Where the page goes when the keyboard comes: the graph with its handles, its sliders and one whole
     * line of what is written above it, if there is room for that. No line is cut by the pills or by the edge
     * of the window, if that can be, and no word by a pill beside it or by the side of the window.
     * In dp and dp per pt, see [inPx].
     *
     * @param covers what lies over the page at the top, row by row; between the edges of the [stage] nothing is seen without them
     */
    fun near(stage: PlotStage, scene: PlotScene, covers: List<Cover> = emptyList()): PageView {
        val axes = need(scene, emptyList(), stage.isNarrow)
        val alone = scaleOf(stage, axes)
        val all = need(scene, scene.sliders, stage.isNarrow)
        val first = need(scene, listOfNotNull(scene.first), stage.isNarrow)
        val good = min(alone, forSliders(stage))
        // when not all sliders fit, the one that counts most comes first, then those that lie nearest; for one that would be out of sight even then the page does not move
        val fitting = listOf(all, first).firstNotNullOfOrNull { need -> scaleWithSliders(stage, need, alone)?.let { need to it } }
            ?: scene.sliders.asSequence().map { need(scene, listOf(it), stage.isNarrow) }.sortedBy { (it.bottom - it.top) + (it.right - it.left) }
                .firstNotNullOfOrNull { need -> scaleWithSliders(stage, need, alone)?.takeIf { it >= good * FOR_ONE_SLIDER }?.let { need to it } }
        val (need, most) = fitting ?: if (isKnobSeen(stage, scene, first, good)) first to good else axes to alone
        val least = min(most, forSliders(stage))

        if (scene.rows.isNotEmpty()) {
            if (covers.size > 1) return amongRows(stage, scene, need, covers, most)
            val low = if (stage.isNarrow) max(least, most * LITTLE) else min(most, FOR_ROWS)
            // rather a word that is cut than half a line
            for (looksAtWords in booleanArrayOf(true, false)) {
                // lines that are written close together leave no more than a hair between one and the next
                for (clear in floatArrayOf(CLEAR, 0f)) {
                    var scale = most
                    while (scale > low - STEP / 100) {
                        val left = across(stage, need, scale)
                        for (top in places(stage, scene, need, scale)) {
                            if (scene.rows.any { isCut(stage, it, scale, top, clear) } || !isAnySeen(stage, scene, scale, top, clear)) continue
                            val at = if (looksAtWords) besideWords(stage, scene, need, covers, PageView(scale, left, top)) else PageView(scale, left, top)
                            if (at != null) return at
                        }
                        scale -= STEP
                    }
                }
            }
        }
        val top = places(stage, scene, need, most).minBy { hidden(stage, scene, most, it) }
        return PageView(most, across(stage, need, most), top)
    }

    private fun forSliders(stage: PlotStage) = if (stage.isNarrow) FOR_SLIDERS_NARROW else FOR_SLIDERS

    /**
     * The same below two rows of pills, one of which leaves much free at its sides. There a line can be seen beside a
     * bar and lie behind it at the same height, and seldom a place is right for every word: the page comes to the one
     * where it looks best ([RowsUnderPills.harm]), at the scale [most] or a little smaller, in the middle or a little beside it.
     */
    private fun amongRows(stage: PlotStage, scene: PlotScene, need: Need, covers: List<Cover>, most: Float): PageView {
        val rows = RowsUnderPills(stage, scene.rows, covers)
        var best = PageView(most, across(stage, need, most), places(stage, scene, need, most).first())
        var least = Float.MAX_VALUE
        val low = most * if (stage.isNarrow) LITTLE else FAR_LITTLE
        val part = (stage.right - stage.left) * ASIDE_PART
        val far = if (stage.isNarrow) part else max(ASIDE, part)
        var scale = most
        while (scale > low) {
            val smaller = (1 - scale / most) / (1 - LITTLE) * SMALLER
            if (smaller >= least) break
            val free = lefts(stage, need, scale)
            val middle = across(stage, need, scale)
            // on a phone the graph lies in the middle and not the page: no word is worth that still more of the table is seen beside it
            val table = if (stage.isNarrow) table(stage, middle, scale) else Float.MAX_VALUE
            // to the right and to the left in turn, farther and farther
            val lefts = FloatArray((2 * far / ASIDE_STEP).toInt() + 1) { middle + (if (it % 2 == 1) (it + 1) / 2 else -it / 2) * ASIDE_STEP }
            rows.size(scale, lefts)
            for (top in places(stage, scene, need, scale)) {
                rows.lay(top)
                for (n in lefts.indices) {
                    val before = smaller + abs(lefts[n] - middle) / far
                    if (before >= least) break
                    if (lefts[n] !in free || table(stage, lefts[n], scale) > table) continue
                    val all = before + rows.harm(n, least - before)
                    if (all < least) {
                        least = all
                        best = PageView(scale, lefts[n], top)
                    }
                }
            }
            scale -= STEP
        }
        return best
    }

    /** So much of what is free is not covered by the page when its left edge is at [left]. A board has no edges. */
    private fun table(stage: PlotStage, left: Float, scale: Float): Float =
        if (stage.pageWidth <= 0f) 0f else (left - stage.left).coerceAtLeast(0f) + (stage.right - left - stage.pageWidth * scale).coerceAtLeast(0f)

    /** The scale for [need], with sliders in it: a good one, or the largest at which they are just seen; null when that is too small. [alone] is that of the axes without them. */
    private fun scaleWithSliders(stage: PlotStage, need: Need, alone: Float): Float? {
        val good = min(alone, forSliders(stage))
        val well = scaleOf(stage, need)
        if (well >= good) return well
        val just = min(tight(stage).height / (need.bottom - need.top), free(stage, need).width / (need.right - need.left))
        val enough = if (alone < forSliders(stage)) good * FOR_ONE_SLIDER else good
        return min(good, just).takeIf { it >= min(enough, FOR_ALL_SLIDERS) }
    }

    /** The knob of the first slider is above the keyboard when the page lies as far up as [need] lets it. */
    private fun isKnobSeen(stage: PlotStage, scene: PlotScene, need: Need, scale: Float): Boolean =
        tight(stage).let { it.top + ((scene.first ?: return true).center.y - need.top) * scale <= it.bottom }

    /** Upper edges the page can have at [scale], from the lowest one upwards: the lower more of what is above the graph is seen. */
    private fun places(stage: PlotStage, scene: PlotScene, need: Need, scale: Float): List<Float> {
        val page = if (stage.pageWidth > 0f) stage.barBottom + PAGE_BELOW_BAR else Float.MAX_VALUE
        val high = min(top(stage) + ABOVE - need.top * scale, page)
        val low = min(stage.bottom - GAP - BELOW - need.bottom * scale, page)
        if (low >= high) return List(PLACES + 1) { low + (high - low) * it / PLACES }
        // a slider is seen down to its numbers rather than that a pill has room above the graph
        val tight = tight(stage)
        val highest = tight.top - need.top * scale
        val lowest = min(high, max(highest, tight.bottom - need.bottom * scale))
        return List(PLACES + 1) { lowest + (min(lowest, highest) - lowest) * it / PLACES }
    }

    /**
     * The pills cut [row] when the upper edge of the page is at [top]. Behind them or above the window it is only
     * hidden, and [clear] below them it is whole. A picture may reach from there to behind the pills, but it does
     * not look out below them.
     */
    private fun isCut(stage: PlotStage, row: InkRow, scale: Float, top: Float, clear: Float): Boolean {
        val a = top + row.top * scale
        val b = top + row.bottom * scale
        return b > 0f && a < stage.barBottom + clear && !((a >= stage.barTop || !row.isLine) && b <= stage.barBottom)
    }

    /** What is cut, from the least to the worst: a word by a pill beside it or by the side of the window, a line that looks out above the pills or between them, one that looks out below them. */
    enum class Cut { NOTHING, WORD, ABOVE, LINE }

    /** The worst that is cut of the page at [view], in dp. */
    fun cut(stage: PlotStage, scene: PlotScene, covers: List<Cover>, view: PageView): Cut = when {
        covers.size > 1 -> RowsUnderPills(stage, scene.rows, covers).let { all -> scene.rows.maxOfOrNull { cutAmongRows(stage, it, all, covers, view) } } ?: Cut.NOTHING
        scene.rows.any { view.top + it.top * view.scale < stage.barBottom && view.top + it.bottom * view.scale > stage.barBottom } -> Cut.LINE
        scene.rows.any { isCut(stage, it, view.scale, view.top, clear = 0f) } -> Cut.ABOVE
        cutWords(stage, scene, covers, view).isNotEmpty() -> Cut.WORD
        else -> Cut.NOTHING
    }

    private fun cutAmongRows(stage: PlotStage, row: InkRow, rows: RowsUnderPills, covers: List<Cover>, view: PageView): Cut {
        val a = view.top + row.top * view.scale
        val b = view.top + row.bottom * view.scale
        val isHalf = a < stage.barBottom && b > stage.barBottom
        return when {
            if (row.isLine) row.words.none { rows.sight(view.left + it.from * view.scale, a, view.left + it.to * view.scale, b) == RowsUnderPills.Sight.CUT } else !isHalf -> Cut.NOTHING
            isHalf -> Cut.LINE
            b > stage.barBottom || covers.any { a >= it.top && b <= it.bottom } -> Cut.WORD
            else -> Cut.ABOVE
        }
    }

    /** What cuts a word of a line, and that word, in dp of the window: it reaches over the edge [from][Reach.from] or [to][Reach.to] of what is seen where it stands. */
    private data class CutWord(val seen: Reach, val word: Reach)

    private fun cutWords(stage: PlotStage, scene: PlotScene, covers: List<Cover>, at: PageView): List<CutWord> {
        val window = listOf(Reach(stage.left, stage.right))
        return scene.rows.filter { it.isLine && at.top + it.bottom * at.scale > 0f }.flatMap { row ->
            // a line behind the pills looks out between them
            val seen = if (at.top + row.bottom * at.scale <= stage.barBottom) covers.firstOrNull()?.gaps.orEmpty() else window
            row.words.map { Reach(at.left + it.from * at.scale, at.left + it.to * at.scale) }.flatMap { word ->
                seen.filter { word.from < it.to && word.to > it.from && (word.from < it.from || word.to > it.to) }.map { CutWord(it, word) }
            }
        }
    }

    /** The page at [view], or moved to one side as little as it has to, so that no word is cut; null when that cannot be. */
    private fun besideWords(stage: PlotStage, scene: PlotScene, need: Need, covers: List<Cover>, view: PageView): PageView? {
        val cut = cutWords(stage, scene, covers, view)
        if (cut.isEmpty()) return view
        val free = lefts(stage, need, view.scale)
        return cut.asSequence()
            // into what is seen, or behind a pill
            .flatMap { (seen, word) ->
                val into = listOf(seen.to - BESIDE - word.to, seen.from + BESIDE - word.from)
                if (covers.any { seen in it.gaps }) into + listOf(seen.to + BESIDE - word.from, seen.from - BESIDE - word.to) else into
            }
            .filter { view.left + it in free && abs(it) <= ASIDE }.sortedBy { abs(it) }
            .map { view.copy(left = view.left + it) }.firstOrNull { cutWords(stage, scene, covers, it).isEmpty() }
    }

    /** How much of the line that is cut most lies behind the pills or, if that is less, below them. */
    private fun hidden(stage: PlotStage, scene: PlotScene, scale: Float, top: Float): Float = scene.rows.maxOfOrNull { row ->
        min(stage.barBottom - (top + row.top * scale), top + row.bottom * scale - stage.barBottom).coerceAtLeast(0f)
    } ?: 0f

    private fun isAnySeen(stage: PlotStage, scene: PlotScene, scale: Float, top: Float, clear: Float) = scene.rows.any { top + it.top * scale >= stage.barBottom + clear }

    /** What is left between the pills and the keyboard when it has to be enough for more than it holds well: with room for the upper handle, and none for a pill or a finger. */
    private fun tight(stage: PlotStage) = Rect(stage.left, stage.barBottom + HANDLE, stage.right, stage.bottom - GAP)

    /** Left edges the page can have: nothing of what is needed is beyond an edge. Where it is too wide the left end counts, a handle stands there. */
    private fun lefts(stage: PlotStage, need: Need, scale: Float): ClosedFloatingPointRange<Float> {
        val low = stage.left + toEdge(stage) - need.left * scale
        return low..max(low, stage.right - need.toRight - need.right * scale)
    }

    /** The one it has: the page lies in the middle as always, as far as that can be. */
    private fun across(stage: PlotStage, need: Need, scale: Float): Float {
        val free = lefts(stage, need, scale)
        val middle = if (stage.isNarrow || stage.pageWidth <= 0f) (free.start + free.endInclusive) / 2 else (stage.left + stage.right - stage.pageWidth * scale) / 2
        return middle.coerceIn(free)
    }

    /**
     * Something has become larger while the page lies at [view] (in dp): a line of the keyboard has come, an
     * end of an axis was pulled, a slider is new. Where the page has to go so that all is seen, by the shortest
     * way; null when it can stay. When there is no room for all, [focus] (pt) is what has to be seen.
     */
    fun makeRoom(stage: PlotStage, scene: PlotScene, view: PageView, focus: Rect? = null): PageView? {
        val all = need(scene, scene.sliders, stage.isNarrow)
        fun along(needLow: Float, needHigh: Float, focusLow: Float?, focusHigh: Float?, at: Float, from: Float, to: Float): Float {
            val low = at + needLow * view.scale
            val high = at + needHigh * view.scale
            if (fits(low, high, from, to)) return shift(low, high, from, to)
            if (focusLow == null || focusHigh == null) return 0f
            return shift(at + focusLow * view.scale, at + focusHigh * view.scale, from, to)
        }

        val free = free(stage, all)
        val dy = along(all.top, all.bottom, focus?.top, focus?.bottom, view.top, free.top, free.bottom)
        val dx = along(all.left, all.right, focus?.left, focus?.right, view.left, free.left, free.right)
        return if (dx == 0f && dy == 0f) null else view.copy(left = view.left + dx, top = view.top + dy)
    }

    /**
     * Where the page goes from [view] when not all of the [scene] is seen there any more: as little out of the way as it
     * has to ([makeRoom]), or to a new place ([near]) when it is shown too large for that, or when less is cut there.
     * Where somebody has put it ([isMoved]) a line may be cut. Null when it stays.
     */
    fun makeWay(stage: PlotStage, scene: PlotScene, covers: List<Cover>, view: PageView, focus: Rect?, isMoved: Boolean): PageView? {
        if (!isMoved && !hasRoom(stage, scene, view.scale)) return near(stage, scene, covers)
        val least = makeRoom(stage, scene, view, focus) ?: return null
        val cut = cut(stage, scene, covers, least)
        if (isMoved || cut == Cut.NOTHING) return least
        return near(stage, scene, covers).takeIf { cut(stage, scene, covers, it) < cut } ?: least
    }

    /** All of the [scene] has room at [scale], wherever the page lies then. */
    fun hasRoom(stage: PlotStage, scene: PlotScene, scale: Float): Boolean {
        val all = need(scene, scene.sliders, stage.isNarrow)
        val free = free(stage, all)
        return (all.right - all.left) * scale <= free.width + ROUNDING && (all.bottom - all.top) * scale <= free.height + ROUNDING
    }

    /** All of the [scene] is seen with the page at [view]. */
    fun isSeen(stage: PlotStage, scene: PlotScene, view: PageView): Boolean = hasRoom(stage, scene, view.scale) && makeRoom(stage, scene, view) == null

    /**
     * Where [need] may lie, with its handles and clear of the gestures of the system. Above it there is only
     * the room for a handle: the pill of a point has its own when the page comes to its place, see [near].
     */
    private fun free(stage: PlotStage, need: Need) = Rect(stage.left + toEdge(stage), stage.barBottom + HANDLE, stage.right - need.toRight, stage.bottom - GAP - BELOW)

    /**
     * Where the page goes that lay at [view] before the keyboard came: there, or as little beside it as the new graph of
     * [scene] needs to be seen as a whole in what is [free] then. In px, with [density] of them per dp.
     */
    fun back(view: PageView, scene: PlotScene, free: Rect, density: Float): PageView {
        val all = need(scene, scene.sliders, isNarrow = false)
        // of one that is larger than what is free as much is seen as there is room for
        fun along(low: Float, high: Float, from: Float, to: Float): Float {
            val a = from + GAP * density - low
            val b = to - GAP * density - high
            return 0f.coerceIn(min(a, b), max(a, b))
        }
        return view.copy(
            left = view.left + along(view.left + all.left * view.scale, view.left + all.right * view.scale, free.left, free.right),
            top = view.top + along(view.top + all.top * view.scale, view.top + all.bottom * view.scale, free.top, free.bottom),
        )
    }

    private fun fits(low: Float, high: Float, from: Float, to: Float) = high - low <= to - from + ROUNDING
    private fun shift(low: Float, high: Float, from: Float, to: Float) = if (low < from - ROUNDING) from - low else if (high > to + ROUNDING) to - high else 0f

    private const val ROUNDING = 0.01f
}
