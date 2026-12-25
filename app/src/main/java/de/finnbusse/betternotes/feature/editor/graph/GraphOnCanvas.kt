package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull

/**
 * What lies on the canvas while a graph is being built: from it the page learns where the axes can be
 * seen. The screen makes a new one when the place, the area or the canvas is another.
 *
 * @param place where the card comes to rest
 * @param area the area [place] was made for, in the window
 * @param isPhone the card takes the width of the window
 * @param bars the pills at the top, and the toolbar where it stays beside the card, in the window; asked for when it counts
 * @param start where the canvas begins in the window. It moves with the divider of two notebooks: asked for when it counts, too
 */
@Stable
internal class GraphRoom(
    val place: GraphCardPlace, private val area: Rect, val isPhone: Boolean, private val density: Density,
    private val start: () -> Offset = { Offset.Zero }, private val bars: () -> List<Rect>,
) {
    /** Where the canvas begins in the window now. */
    val canvasStart: Offset get() = start()

    /** What of the canvas (px on it) is covered by a card with [lines] lines once it has grown to its height, by the bars alone when there are none. */
    fun taken(lines: Int): List<Rect> {
        val covered = if (lines == 0) bars() else with(density) {
            val right = area.right - place.end.toPx()
            val bottom = area.bottom - place.bottom.toPx()
            bars() + Rect(right - place.width.toPx(), bottom - place.heightOf(lines).toPx(), right, bottom)
        }
        val from = canvasStart
        return covered.map { it.translate(-from) }
    }
}

/** What the card of the graph that [graphs] builds shows beside it; null while there is none. */
@Composable
internal fun rememberGraphCard(graphs: GraphBuilder?): GraphCardState? {
    val session = graphs?.session
    return remember(session) { session?.let(::GraphCardState) }
}

/**
 * The [card] beside the canvas of [desk], to be laid into the box that holds the other chrome. The
 * page makes way for it when it comes and with every line, on a phone also for an axis that was made
 * longer, and goes back when it is gone.
 */
@Composable
internal fun BoxScope.GraphOnCanvas(desk: GraphDesk, card: GraphCardState?, room: GraphRoom) {
    val lines = card?.session?.lines?.size ?: 0
    LaunchedEffect(desk, card, lines, room) {
        if (card == null) return@LaunchedEffect
        snapshotFlow { room.canvasStart }.collectLatest {
            // the canvas learns while it is laid out how much of it is free now
            withFrameNanos { }
            desk.cardIs(room.taken(lines), room.isPhone, animate = true)
        }
    }
    LaunchedEffect(desk, card) {
        val session = card?.session ?: return@LaunchedEffect
        // under the finger that pulls an axis the page lies still
        snapshotFlow { session.range.takeIf { session.held == null } }.filterNotNull().distinctUntilChanged().drop(1).collect {
            desk.axesHaveChanged(animate = true)
        }
    }
    DisposableEffect(desk, card) {
        // the page belongs to the next graph already when there is one
        onDispose { if (card != null && desk.graphs.session.let { it == null || it === card.session }) desk.closed(animate = true) }
    }
    GraphCardHost(card, room.place, onInsert = { desk.graphs.insert() }, onCancel = { desk.graphs.cancel() })
}
