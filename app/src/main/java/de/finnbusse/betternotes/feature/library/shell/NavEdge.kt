package de.finnbusse.betternotes.feature.library.shell

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.ui.layoutBy

internal val NavExpandedWidth = 232.dp
internal val NavCollapsedWidth = 54.dp
private val PaneGap = 16.dp

/**
 * The end of the navigation column. When the column opens or closes only this edge glides: what
 * is in the column and in the pane is laid out once, for where the edge comes to rest. It is read
 * while measuring, placing and drawing, never while composing.
 */
@Stable
internal class NavEdge(private val density: Density, private val at: State<Dp>, private val rest: State<Dp>) {
    val px: Int get() = with(density) { at.value.roundToPx() }

    /** From 0, closed, to 1, open. */
    val open: Float get() = (at.value - NavCollapsedWidth) / (NavExpandedWidth - NavCollapsedWidth)

    /** How far the pane reaches beyond what is laid out in it; negative when it cuts that off. */
    val ahead: Int get() = with(density) { rest.value.roundToPx() } - px

    /** How much more there is for what is laid out in the pane than with the column open. */
    val spare: Int get() = with(density) { (NavExpandedWidth - rest.value).roundToPx() }
}

@Composable
internal fun rememberNavEdge(open: Boolean): NavEdge {
    val rest = if (open) NavExpandedWidth else NavCollapsedWidth
    val at = animateDpAsState(rest, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "nav edge")
    val latest = rememberUpdatedState(rest)
    val density = LocalDensity.current
    return remember(density) { NavEdge(density, at, latest) }
}

/** The navigation [column], uncovered as far as the [edge], and the [pane] that takes the rest of the width. */
@Composable
internal fun ColumnAndPane(edge: NavEdge, column: @Composable () -> Unit, pane: @Composable () -> Unit, modifier: Modifier = Modifier) {
    Layout(contents = listOf({ Box(Modifier.uncovered(edge)) { column() } }, pane), modifier = modifier) { (columns, panes), constraints ->
        val columnPlaceable = columns.single().measure(Constraints.fixedHeight(constraints.maxHeight))
        val start = edge.px + PaneGap.roundToPx()
        val panePlaceable = panes.single().measure(Constraints.fixed((constraints.maxWidth - start).coerceAtLeast(0), constraints.maxHeight))
        layout(constraints.maxWidth, constraints.maxHeight) {
            columnPlaceable.placeRelative(0, 0)
            panePlaceable.placeRelative(start, 0)
        }
    }
}

/**
 * Takes the width up to the [edge], [before] of it taken by something else, and shows as much of what
 * is in it; that is laid out for the open column, once.
 */
internal fun Modifier.uncovered(edge: NavEdge, before: Dp = 0.dp): Modifier = clipToBounds().layoutBy("uncovered", edge, before) { measurable, constraints ->
    val width = (NavExpandedWidth - before).roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout((edge.px - before.roundToPx()).coerceAtLeast(0), placeable.height) { placeable.placeRelative(0, 0) }
}
