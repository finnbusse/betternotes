package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Where the grip of making room is and what it says. There is one per canvas; whoever moves the
 * line (`MakeRoom`) writes it, [MakeRoomGrip] shows it. Main thread.
 */
@Stable
internal class RoomGripState {
    /** Its middle, in px of the canvas. */
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var alpha by mutableFloatStateOf(0f)

    /** 0 at rest, 1 in the hand, a little beyond both on the way. */
    var held by mutableFloatStateOf(0f)

    /** It is there, or on its way to be or to go. */
    var isShown by mutableStateOf(false)

    /** What was added when it was let go last ("+2 Zeilen"), for those who listen; null = nothing yet. */
    var value by mutableStateOf<String?>(null)

    /** How many steps there are up and down from where the lines lie, and at which of them they are shown. */
    var stepsUp by mutableIntStateOf(0)
    var stepsDown by mutableIntStateOf(0)
    var step by mutableIntStateOf(0)

    /** TalkBack goes to a step, and is done with it. */
    var onStep: (Int) -> Unit = {}
    var onDone: () -> Unit = {}
}

/**
 * The layer with the grip of making room, a round floating surface at the end of the dashed line.
 * It has to lie exactly over the canvas (its px are those of the canvas view), above the page and
 * below menus. It takes no touches: the canvas gets them and offers them to `MakeRoom`. For that
 * its siblings must include the canvas; do not wrap it.
 */
@Composable
internal fun MakeRoomGrip(state: RoomGripState, modifier: Modifier = Modifier) {
    if (!state.isShown) return
    val value = state.value
    val label = if (value == null) stringResource(R.string.room_make) else stringResource(R.string.room_grip_value, value)
    val done = stringResource(R.string.action_done)
    val more = with(LocalDensity.current) { (TargetSize - GripSize).toPx() / 2 }
    Layout(
        content = {
            Box(
                Modifier
                    .graphicsLayer {
                        alpha = state.alpha.coerceIn(0f, 1f)
                        scaleX = max(0f, 1f + (HeldScale - 1f) * state.held)
                        scaleY = scaleX
                    }
                    // room for the shadow: while it fades, everything outside of the layer is cut off
                    .padding(ShadowRoom)
                    .systemGestureExclusion { bounds ->
                        Rect(-more, -more, bounds.size.width + more, bounds.size.height + more)
                    }
                    .semantics {
                        contentDescription = label
                        // what it is at is in the label, not a share of the way
                        stateDescription = ""
                        liveRegion = LiveRegionMode.Polite
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            state.step.toFloat(), -state.stepsUp.toFloat()..state.stepsDown.toFloat(), max(0, state.stepsUp + state.stepsDown - 1),
                        )
                        setProgress { to ->
                            val step = to.roundToInt().coerceIn(-state.stepsUp, state.stepsDown)
                            (step != state.step).also { if (it) state.onStep(step) }
                        }
                        customActions = listOf(CustomAccessibilityAction(done) { state.onDone(); true })
                    },
            ) {
                BnFloatingSurface(Modifier.size(GripSize)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BnIcon(R.drawable.ms_height, null, Modifier.size(IconSize), MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        },
        modifier = modifier.fillMaxSize().then(TouchesGoThrough),
    ) { measurables, constraints ->
        val grip = measurables.single().measure(Constraints())
        layout(constraints.maxWidth, constraints.maxHeight) {
            // on whole pixels: its edge and the icon stay sharp
            grip.place((state.x - grip.width / 2f).roundToInt(), (state.y - grip.height / 2f).roundToInt())
        }
    }
}

/** What lies under the grip gets every touch, as if it were not there. */
private data object TouchesGoThrough : ModifierNodeElement<TouchesGoThroughNode>() {
    override fun create() = TouchesGoThroughNode()
    override fun update(node: TouchesGoThroughNode) = Unit
    override fun InspectorInfo.inspectableProperties() {
        name = "touchesGoThrough"
    }
}

private class TouchesGoThroughNode : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
    override fun onCancelPointerInput() = Unit
    override fun sharePointerInputWithSiblings() = true
}

/**
 * Where the pill of making room stands: on the dashed line, to the left of the grip, so that it
 * grows to the left. When the line is too short for it, or it would lie on the words that are
 * pulled, it stands above the line. All numbers are px of the canvas.
 */
@Stable
internal class PlaceOnLine(private val onMoved: () -> Unit) : PillPlace {
    /** The middle of the grip, and where the line begins. */
    var gripX by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var start by mutableFloatStateOf(0f)

    /** The first of the lines that are pulled: how far below the dashed line it begins, and from where to where it goes. */
    var firstBelow by mutableFloatStateOf(Float.POSITIVE_INFINITY)
    var firstLeft by mutableFloatStateOf(0f)
    var firstRight by mutableFloatStateOf(0f)

    /** The left edge of the pill as it was laid out last; NaN when it does not stand on the line. */
    var edge = Float.NaN
        private set

    override fun at(size: IntSize, room: PillRoom): Offset = with(room.density) {
        val right = gripX - FromGrip.toPx()
        val left = right - size.width
        val covers = firstBelow < size.height / 2f && firstLeft < right && firstRight > left
        val above = covers || left - LineClearance.toPx() <= start
        val middle = if (above) y - AboveLine.toPx() - size.height / 2f else y
        val way = room.slide(left + size.width / 2f, middle, 0f, 1f, size)
        val now = if (above) Float.NaN else left
        if (now.compareTo(edge) != 0) {
            edge = now
            onMoved()
        }
        Offset(left, middle + (if (way.isNaN()) 0f else way) - size.height / 2f)
    }

    companion object {
        /** From the middle of the grip to the right edge of the pill. */
        private val FromGrip = 32.dp
        private val AboveLine = 12.dp

        /** What stays free between the end of the line and the pill or the grip. */
        val LineClearance = 8.dp
    }
}

internal val GripSize = 44.dp
private val IconSize = 22.dp

/** 48 dp in the hand; the icon grows with it. */
private const val HeldScale = 48f / 44f

/** What a finger can touch, and where the system's own gestures do not begin. */
internal val TargetSize = 48.dp

/** More than the shadow of a floating surface reaches. */
private val ShadowRoom = 40.dp
