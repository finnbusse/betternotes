package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import kotlin.math.roundToInt

/** The order in which they are read. */
private val ENDS = listOf(
    AxisEnd.RIGHT to R.string.graph_end_right,
    AxisEnd.LEFT to R.string.graph_end_left,
    AxisEnd.TOP to R.string.graph_end_top,
    AxisEnd.BOTTOM to R.string.graph_end_bottom,
)

/**
 * An open graph for screen readers. Its handles say the number at their end of the axis and are adjusted
 * tick by tick; a curve is adjusted from place to place and has crosses there; a slider by one step. Nothing
 * is drawn here and nothing is touched: hands and pens take all of it from the canvas. It lies on the canvas, as
 * large as that, while [guest] is there (`GraphBuilder.guest`), below the keyboard.
 */
@Composable
internal fun PlotHandles(guest: PlotGuest, modifier: Modifier = Modifier) {
    WhileSomebodyListens(guest) { guest.isListenedTo = it }
    if (guest.nodes.isEmpty() && guest.curves.isEmpty() && guest.sliderNodes.isEmpty()) return
    Box(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        if (guest.nodes.isNotEmpty()) for ((end, name) in ENDS) key(end) {
            val spoken = stringResource(name, guest.endValue(end))
            val ticks = guest.ticksTo(end)
            Box(
                Modifier
                    .lying { guest.nodes.getOrNull(end.ordinal) }
                    .semantics {
                        contentDescription = spoken
                        // the number is said above, and no percentage beside it
                        stateDescription = ""
                        adjusted(ticks, guest.ticksOf(end)) { guest.adjust(end, it - ticks) }
                    },
            )
        }
        for (node in guest.curves) key(node.line) { Curve(guest, node) }
        for (node in guest.sliderNodes) key(node.slider.letter) { OpenSlider(guest, node) }
    }
}

@Composable
private fun Curve(guest: PlotGuest, node: CurveNode) {
    val resources = LocalContext.current.resources
    val turn = stringResource(if (node.hasCross) R.string.graph_cross_remove else R.string.graph_cross_set)
    Box(
        Modifier
            .lying { node.at }
            .semantics {
                contentDescription = node.name(resources)
                // alone, so that only the next place is said when it is adjusted
                stateDescription = node.spoken(resources, guest.session.decimal)
                if (node.place == null) return@semantics
                adjusted(node.number, node.places.indices) { guest.readPlace(node, it) }
                customActions = listOf(CustomAccessibilityAction(turn) { guest.turnCross(node) })
            },
    )
}

@Composable
private fun OpenSlider(guest: PlotGuest, node: SliderNode) {
    val slider = node.slider
    val resources = LocalContext.current.resources
    val nothing = stringResource(R.string.graph_no_values)
    val enter = stringResource(R.string.graph_value_enter)
    Box(
        Modifier
            .lying { node.at }
            .semantics {
                val spoken = slider.spoken(resources, guest.session.decimal)
                contentDescription = if (guest.hasCurve(slider.letter)) spoken else "$spoken. $nothing"
                stateDescription = ""
                val step = slider.line.step(slider.isWhole).parts
                val now = Math.floorDiv(slider.value.parts, step)
                adjusted(now, Math.floorDiv(slider.line.low.parts, step)..Math.floorDiv(slider.line.high.parts, step)) { guest.count(slider.letter, it - now) }
                customActions = listOf(CustomAccessibilityAction(enter) { guest.onType(slider.letter); true })
            },
    )
}

/** Large enough for a finger, with its middle at [place] on the canvas (px). A page that was moved places it anew and does nothing else. */
internal fun Modifier.lying(place: () -> Offset?): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        val at = place() ?: return@layout
        placeable.place(at.x.roundToInt() - placeable.width / 2, at.y.roundToInt() - placeable.height / 2)
    }
}.size(48.dp)

/** It is number [now] of [all], and [to] takes it to another one: one swipe up or down is one of them. */
internal fun SemanticsPropertyReceiver.adjusted(now: Int, all: IntRange, to: (Int) -> Boolean) {
    progressBarRangeInfo = ProgressBarRangeInfo(now.toFloat(), all.first.toFloat()..all.last.toFloat(), (all.last - all.first - 1).coerceAtLeast(0))
    setProgress { target -> to(target.roundToInt()) }
}
