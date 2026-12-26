package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.layoutBy

/**
 * Where the bar of a recording lies while it is made or played: in the middle of the top, under a
 * toolbar that is there. It keeps clear of the toolbar, never the toolbar or the page of it.
 * Beside a keyboard at the side it is as narrow as what that leaves.
 * [width] is the most it gets and stands from the beginning; what is on its way to another place is
 * read only while laying out.
 */
@Stable
internal class RecordingPlace(val width: Dp, private val below: State<Dp>, private val start: State<Dp>, private val end: State<Dp>) {
    /** Lays the bar out there, [margin] from the sides. [top] is where the chrome goes on below the first row. */
    fun modifier(top: Dp, margin: Dp): Modifier = Modifier.layoutBy(this, top, margin) { measurable, constraints ->
        val most = minOf(constraints.maxWidth - 2 * margin.roundToPx(), width.roundToPx()).coerceAtLeast(0)
        val bar = measurable.measure(Constraints(maxWidth = most, maxHeight = constraints.maxHeight))
        layout(constraints.maxWidth, bar.height) {
            val free = constraints.maxWidth - bar.width
            // Out of the middle only as far as a toolbar beside it asks for.
            val x = maxOf(minOf(free / 2, free - (margin + end.value).roundToPx()), (margin + start.value).roundToPx())
            bar.placeRelative(x, (top + below.value.coerceAtLeast(0.dp)).roundToPx())
        }
    }
}

/**
 * The place of that bar in a window that has [room] for it from side to side. [depth] is how far a
 * toolbar at the top reaches down; [isBeside] says that one at a side reaches up to the bar. While the
 * toolbar [givesWay] to the formula keyboard its place at the top is the bar's: the page needs that room.
 */
@Composable
internal fun rememberRecordingPlace(dock: ToolbarDockState, room: Dp, depth: Dp, isBeside: Boolean, givesWay: Boolean): RecordingPlace {
    val spring = MaterialTheme.motionScheme.defaultSpatialSpec<Dp>()
    // The toolbar that is held over the top finds its place there free.
    val isUnder by remember(dock, givesWay) { derivedStateOf { !givesWay && (dock.anchor == ToolbarAnchor.TOP || dock.dragAnchor == ToolbarAnchor.TOP) } }
    val aside = if (isBeside) ChromeDefaults.PillHeight + ChromeDefaults.Gap else 0.dp
    val below = animateDpAsState(if (isUnder) depth + ChromeDefaults.Gap else 0.dp, spring, label = "recordingBelow")
    val start = animateDpAsState(if (dock.anchor == ToolbarAnchor.START) aside else 0.dp, spring, label = "recordingStart")
    val end = animateDpAsState(if (dock.anchor == ToolbarAnchor.END) aside else 0.dp, spring, label = "recordingEnd")
    return remember(room, aside, below, start, end) { RecordingPlace(room - aside, below, start, end) }
}
