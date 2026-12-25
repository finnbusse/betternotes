package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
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
 * The handles of new axes for screen readers: each says the number at its end of the axis and is
 * adjusted tick by tick. Nothing is drawn here and nothing is touched: hands and pens take the
 * handles from the canvas. It lies on the canvas, as large as that, while [guest] is there
 * (`GraphBuilder.guest`), below the keyboard.
 */
@Composable
internal fun PlotHandles(guest: PlotGuest, modifier: Modifier = Modifier) {
    if (guest.nodes.isEmpty()) return
    Box(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        for ((end, name) in ENDS) key(end) {
            val spoken = stringResource(name, guest.endValue(end))
            val ticks = guest.ticksTo(end)
            val possible = guest.ticksOf(end)
            Box(
                Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            // read here: a page that was moved places them anew and does nothing else
                            val at = guest.nodes.getOrNull(end.ordinal) ?: return@layout
                            placeable.place(at.x.roundToInt() - placeable.width / 2, at.y.roundToInt() - placeable.height / 2)
                        }
                    }
                    .size(48.dp)
                    .semantics {
                        contentDescription = spoken
                        // the number is said above, and no percentage beside it
                        stateDescription = ""
                        progressBarRangeInfo = ProgressBarRangeInfo(ticks.toFloat(), possible.first.toFloat()..possible.last.toFloat(), (possible.last - possible.first - 1).coerceAtLeast(0))
                        setProgress { target -> guest.adjust(end, target.roundToInt() - ticks) }
                    },
            )
        }
    }
}
