package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.canvas.SetSquares
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What TalkBack finds where the set square lies: its angle, how to turn it and how to put it away.
 * It draws nothing and takes no touches. Lay it exactly over the canvas, beside the
 * [MeasurePillHost], and leave it out in read mode. It says the angle when the set square is let
 * go, not while it is turned.
 */
@Composable
internal fun SetSquareNode(setSquares: SetSquares, modifier: Modifier = Modifier) {
    val square = setSquares.square ?: return
    val spoken = square.spoken ?: return
    val degrees = pluralStringResource(R.plurals.set_square_spoken, spoken.degrees, spoken.degrees)
    val sign = when (spoken.sign) {
        null -> null
        MeasureSign.PERPENDICULAR -> stringResource(R.string.set_square_perpendicular)
        MeasureSign.PARALLEL -> stringResource(R.string.set_square_parallel)
    }
    val actions = listOf(
        action(stringResource(R.string.set_square_left)) { square.turnBy(-1) },
        action(stringResource(R.string.set_square_right)) { square.turnBy(1) },
        action(stringResource(R.string.set_square_right_more)) { square.turnBy(MORE) },
        action(stringResource(R.string.set_square_put_away)) { setSquares.putAway() },
    )
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier.over(spoken.area).semantics {
                contentDescription = if (sign == null) degrees else "$degrees, $sign"
                liveRegion = LiveRegionMode.Polite
                customActions = actions
            },
        )
        val cross = spoken.cross
        if (cross != null) {
            val putAway = stringResource(R.string.set_square_cross)
            Box(
                Modifier.over(cross).semantics {
                    contentDescription = putAway
                    role = Role.Button
                    onClick { setSquares.putAway(); true }
                },
            )
        }
    }
}

private fun action(label: String, run: () -> Unit) = CustomAccessibilityAction(label) { run(); true }

/** Lies over the part of [area] (px) that is in view. */
private fun Modifier.over(area: Rect): Modifier = layout { measurable, constraints ->
    val left = max(0f, area.left).roundToInt()
    val top = max(0f, area.top).roundToInt()
    val width = max(0, min(constraints.maxWidth, area.right.roundToInt()) - left)
    val height = max(0, min(constraints.maxHeight, area.bottom.roundToInt()) - top)
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(left, top) }
}

/** The step of the larger turn, in degrees: where the set square catches. */
private const val MORE = 15
