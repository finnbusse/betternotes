package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.roundToInt

/**
 * How much there is of something that folds away along an [Axis]: 1 all of it, 0 nothing, and past 1
 * where it swings. [open] is only read while laying out and drawing; what is folded need not be
 * composed any more once it [isFolded].
 */
@Stable
internal class Folding(folded: Boolean) {
    // Whether it is on its way is asked for its bounds: whoever makes one while composing would compose again with every way it goes.
    private val part = Animatable(if (folded) 0f else 1f).apply { Snapshot.withoutReadObservation { updateBounds(lowerBound = 0f) } }

    val open: Float get() = part.value

    var isFolded by mutableStateOf(folded)
        private set

    /** Unfolds like everything large; it folds quickly, for a finger may hold it. */
    @Composable
    fun Follow(folded: Boolean) {
        val unfolds = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
        val folds = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        LaunchedEffect(folded) {
            if (!folded) isFolded = false
            part.animateTo(if (folded) 0f else 1f, if (folded) folds else unfolds)
            isFolded = folded
        }
    }
}

/** The [Folding] of something that is there or not. */
@Composable
internal fun rememberFolding(folded: Boolean): Folding = remember { Folding(folded) }.apply { Follow(folded) }

/** On a child of an [Axis]: how much of its room it has. */
private class FoldingPart(val open: () -> Float) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any = this@FoldingPart
}

private val Measurable.folding: FoldingPart? get() = parentData as? FoldingPart

/** The less room it has, the smaller and fainter: so it is seen whole or not at all, never cut and never over its neighbour. */
private fun GraphicsLayerScope.asLargeAs(open: Float) {
    scaleX = open.coerceIn(0f, 1f)
    scaleY = scaleX
    alpha = ((open - 0.15f) / 0.45f).coerceIn(0f, 1f)
}

/**
 * One part of an [Axis] that folds away. Folded it takes no taps any more, but whoever holds the
 * whole may still take it there.
 */
@Composable
internal fun Foldable(folded: Boolean, open: () -> Float, content: @Composable () -> Unit) {
    Box(FoldingPart(open).then(if (folded) Modifier.untapped() else Modifier)) { content() }
}

private fun Modifier.untapped(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        waitForUpOrCancellation(PointerEventPass.Initial)?.consume()
    }
}

/**
 * One after another along the toolbar, each in the middle across it; everything stays itself when
 * the toolbar turns. A [Foldable] is measured at its full size and has only the part of its room
 * that is there.
 */
@Composable
internal fun Axis(vertical: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        var room = if (vertical) constraints.maxHeight else constraints.maxWidth
        val ends = FloatArray(measurables.size)
        var end = 0f
        val items = measurables.mapIndexed { i, measurable ->
            val item = measurable.measure(if (vertical) Constraints(maxWidth = constraints.maxWidth, maxHeight = room) else Constraints(maxWidth = room, maxHeight = constraints.maxHeight))
            val length = if (vertical) item.height else item.width
            if (room != Constraints.Infinity) room = (room - length).coerceAtLeast(0)
            end += length * (measurable.folding?.open?.invoke() ?: 1f)
            ends[i] = end
            item
        }
        val length = end.roundToInt()
        val width = constraints.constrainWidth(if (vertical) items.maxOfOrNull { it.width } ?: 0 else length)
        val height = constraints.constrainHeight(if (vertical) length else items.maxOfOrNull { it.height } ?: 0)
        layout(width, height) {
            items.forEachIndexed { i, item ->
                val middle = ((if (i == 0) 0f else ends[i - 1]) + ends[i]) / 2f
                val x = if (vertical) (width - item.width) / 2 else (middle - item.width / 2f).roundToInt()
                val y = if (vertical) (middle - item.height / 2f).roundToInt() else (height - item.height) / 2
                val folding = measurables[i].folding
                if (folding == null) item.placeRelative(x, y) else item.placeRelativeWithLayer(x, y) { asLargeAs(folding.open()) }
            }
        }
    }
}
