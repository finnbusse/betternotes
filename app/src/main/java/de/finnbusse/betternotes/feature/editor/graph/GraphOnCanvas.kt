package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * What lies over the window while a graph is being built: from it the page learns what of the canvas is
 * free. All of it is in px of the window and is asked for when it counts, so that nothing is composed
 * when the divider of two notebooks moves or the keyboard gets a line more.
 *
 * @param window its size
 * @param canvas the part of it the canvas of the graph has; null as long as that is not laid out
 * @param sides what the bars of the system and the page panel take at the left and at the right, the latter once it has come to rest
 * @param low what the bar of the system takes at the lower edge
 * @param bars upper edge of the pills at the top, and lower edge of them or of the bar of a recording below them
 * @param tabs where the two pills at the top stand
 * @param bar how wide and how high the bar of a recording is, 0 x 0 without one; it stands in the middle of what is free
 * @param keyboard what the formula keyboard covers of the window, at the right and at the bottom
 * @param isUp the keyboard has begun to come, and not to go again
 * @param pageWidth of the page of the graph, 0 for a board
 */
@Stable
internal class GraphRoom(
    val isNarrow: Boolean,
    private val density: Density,
    private val window: () -> IntSize,
    private val canvas: () -> Rect?,
    private val sides: () -> Pair<Float, Float>,
    private val low: () -> Float,
    private val bars: () -> ClosedFloatingPointRange<Float>,
    private val tabs: () -> List<Rect>,
    private val bar: () -> IntSize,
    private val keyboard: () -> IntSize,
    private val isUp: () -> Boolean,
    private val pageWidth: () -> Float,
) {
    val size: IntSize get() = window()

    /** The row of the pills at the top, in px of the canvas and as wide as that. */
    val pills: Rect get() = Rect(0f, 0f, (canvas() ?: Rect.Zero).width, barBottom)

    /** Where the pills at the top end, in px of the canvas. */
    val barBottom: Float get() = (bars().endInclusive - (canvas()?.top ?: 0f)).coerceAtLeast(0f)

    /** What lies over the canvas at the top, in dp of it: the row of the pills, and that of the bar of a recording below them. */
    fun covers(): List<Cover> {
        val on = canvas() ?: return emptyList()
        val bars = bars()
        val under = bar()
        fun top(y: Float) = ((y - on.top) / density.density).coerceAtLeast(0f)
        val pills = gaps(on, tabs().filter { !it.isEmpty }.sortedBy { it.left }.map { Reach(it.left, it.right) })
        if (under.width == 0 || under.height == 0) return listOf(Cover(top(bars.start), top(bars.endInclusive), pills))
        // the bar has the middle of the window, or of what the keyboard and the panel leave of it: one half of that sees a part of it
        val middle = ends().let { (left, right) -> (left + right) / 2 }
        val room = with(density) { ChromeDefaults.Gap.toPx() }
        return listOf(
            Cover(top(bars.start), top(bars.endInclusive - under.height - room), pills),
            Cover(top(bars.endInclusive - under.height), top(bars.endInclusive), gaps(on, listOf(Reach(middle - under.width / 2f, middle + under.width / 2f)))),
        )
    }

    /** What is seen of the canvas that lies at [on] between and beside [those] that lie over it (px), from left to right in dp of it. */
    private fun gaps(on: Rect, those: List<Reach>): List<Reach> {
        if (those.isEmpty()) return emptyList()
        val (left, right) = free(on)
        val ends = those.map { it.to.coerceIn(left, right) }
        val begins = those.map { it.from.coerceIn(left, right) }
        return (listOf(left) + ends).zip(begins + right) { from, to -> Reach((from - on.left) / density.density, (to - on.left) / density.density) }.filter { it.to > it.from }
    }

    /** From where to where the window is free beside the panel of the pages and a keyboard at the side, in px. */
    private fun ends(): Pair<Float, Float> {
        val (left, right) = sides()
        val beside = keyboard().width
        return left to size.width - if (beside > 0) beside.toFloat() else right
    }

    /** The same of the canvas that lies at [on]. */
    private fun free(on: Rect): Pair<Float, Float> = ends().let { (left, right) -> left.coerceAtLeast(on.left) to right.coerceAtMost(on.right).coerceAtLeast(on.left) }

    /**
     * The upper edge of a keyboard that covers so [much] at the lower edge. Beside one at the side the page goes on to the
     * end of the window, but a finger that takes a handle in the bar of the system there moves the app and not the handle:
     * what always stays free at the edge may lie in it, and nothing else.
     */
    private fun bottom(much: Int): Float =
        window().height - if (much > 0) much.toFloat() else (low() - PlotView.GAP * density.density).coerceAtLeast(0f)

    /** Waits until the keyboard begins to go. */
    suspend fun untilItGoes() {
        snapshotFlow(isUp).first { !it }
    }

    /** What is free of the canvas beside the keyboard, in dp of it; null while there is no keyboard, and until it sets off. */
    fun stage(): PlotStage? {
        if (!isUp()) return null
        val on = canvas() ?: return null
        val covers = keyboard()
        if (covers.width == 0 && covers.height == 0) return null
        val (left, right) = free(on)
        val bars = bars()
        val d = density.density
        fun top(y: Float) = ((y - on.top) / d).coerceAtLeast(0f)
        return PlotStage(
            left = (left - on.left) / d, right = (right - on.left) / d,
            barTop = top(bars.start), barBottom = top(bars.endInclusive),
            bottom = (bottom(covers.height).coerceAtMost(on.bottom) - on.top) / d,
            isNarrow, pageWidth(),
        )
    }
}

/**
 * Follows the graph [desk] is about and what lies over its canvas ([room]), as long as [session] is open.
 * It shows nothing itself.
 */
@Composable
internal fun GraphOnCanvas(desk: GraphDesk, session: GraphSession?, room: GraphRoom) {
    LaunchedEffect(desk, session, room) {
        desk.covers = room::covers
        if (session != null) snapshotFlow { room.stage()?.let { it to room.size } }.filterNotNull().collect { (stage, window) -> desk.stageIs(stage, window) }
    }
    LaunchedEffect(desk, session) {
        if (session == null) return@LaunchedEffect
        // under the finger that pulls an axis or a slider the page lies still
        snapshotFlow { if (session.isHeld) null else listOf(session.range, session.originX, session.originY) + session.sliders.map { Triple(it.letter, it.line, it.place) } }
            .filterNotNull().distinctUntilChanged().drop(1).collect { desk.changed() }
    }
    val here by rememberUpdatedState(room)
    DisposableEffect(desk, session) {
        // the page belongs to the next graph already when there is one
        onDispose { if (session != null && desk.graphs.session.let { it == null || it === session }) desk.closed(animate = true, goes = here::untilItGoes) }
    }
}
