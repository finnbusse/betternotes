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
 * @param bars upper and lower edge of the pills at the top
 * @param tabs where the two pills at the top stand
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
    private val bars: () -> ClosedFloatingPointRange<Float>,
    private val tabs: () -> List<Rect>,
    private val keyboard: () -> IntSize,
    private val isUp: () -> Boolean,
    private val pageWidth: () -> Float,
) {
    val size: IntSize get() = window()

    /** The row of the pills at the top, in px of the canvas and as wide as that. */
    val pills: Rect get() = Rect(0f, 0f, (canvas() ?: Rect.Zero).width, barBottom)

    /** Where the pills at the top end, in px of the canvas. */
    val barBottom: Float get() = (bars().endInclusive - (canvas()?.top ?: 0f)).coerceAtLeast(0f)

    /** What is seen of the canvas between and beside the pills at the top, from left to right in dp of it. */
    fun gaps(): List<Reach> {
        val on = canvas() ?: return emptyList()
        val pills = tabs().filter { !it.isEmpty }.sortedBy { it.left }
        if (pills.isEmpty()) return emptyList()
        val ends = pills.map { it.right.coerceIn(on.left, on.right) }
        val begins = pills.map { it.left.coerceIn(on.left, on.right) }
        return (listOf(on.left) + ends).zip(begins + on.right) { from, to -> Reach((from - on.left) / density.density, (to - on.left) / density.density) }.filter { it.to > it.from }
    }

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
        val size = window()
        val (left, right) = sides()
        val bars = bars()
        val d = density.density
        val end = if (covers.width > 0) size.width - covers.width.toFloat() else size.width - right
        fun top(y: Float) = ((y - on.top) / d).coerceAtLeast(0f)
        return PlotStage(
            left = (left.coerceAtLeast(on.left) - on.left) / d, right = (end.coerceAtMost(on.right) - on.left) / d,
            barTop = top(bars.start), barBottom = top(bars.endInclusive),
            bottom = ((size.height - covers.height).toFloat().coerceAtMost(on.bottom) - on.top) / d,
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
        desk.gaps = room::gaps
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
