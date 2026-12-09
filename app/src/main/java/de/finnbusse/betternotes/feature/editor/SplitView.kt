package de.finnbusse.betternotes.feature.editor

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import kotlin.math.abs

/**
 * Two documents side by side inside the editor (tablets): which document the second pane shows,
 * where the divider is and which pane was touched last. The first pane always shows the
 * editor's own document. Saved with the instance state (rotation, process death).
 */
@Stable
class SplitViewState(secondDocId: String? = null, fraction: Float = 0.5f, secondActive: Boolean = false) {
    /** Document of the second (end) pane; null = no split. */
    var secondDocId by mutableStateOf(secondDocId)
        private set

    /** Share of the width the first pane takes (one of [SplitDefaults.SNAPS]). */
    var fraction by mutableFloatStateOf(fraction)
        private set

    /** True when the second pane is the active one (top bar, toolbar and sheets act on it). */
    var secondActive by mutableStateOf(secondActive)
        internal set

    val isOpen: Boolean get() = secondDocId != null

    /** Shows [docId] in the second pane and makes it the active one. */
    fun open(docId: String) {
        secondDocId = docId
        secondActive = true
    }

    /** Back to one pane (the divider returns to the middle for next time). */
    fun close() {
        secondDocId = null
        secondActive = false
        fraction = 0.5f
    }

    internal fun settleAt(snap: Float) {
        fraction = snap
    }

    companion object {
        val Saver: Saver<SplitViewState, Any> = listSaver(
            save = { listOf(it.secondDocId.orEmpty(), it.fraction, it.secondActive) },
            restore = { SplitViewState((it[0] as String).ifEmpty { null }, it[1] as Float, it[2] as Boolean) },
        )
    }
}

internal object SplitDefaults {
    /** Narrowest window that offers the split (the expanded width class). */
    val MinWindowWidth = 840.dp

    /** Where the divider rests: a third, half, two thirds of the width. */
    val SNAPS = floatArrayOf(1f / 3f, 0.5f, 2f / 3f)

    /** Released this close to an edge (share of the width), the divider closes the split. */
    const val CLOSE_EDGE = 0.15f

    /** Gap between the panes; the handle sits in it. */
    val Gap = 12.dp

    /** Width of the area that grabs the divider. */
    val Grab = 32.dp

    /** Height of the grip around the handle; above and below it only the gap takes input. */
    val GrabHeight = 72.dp
}

/** What happens when the divider is let go. */
internal sealed interface SplitSettle {
    /** The divider rests at [fraction]. */
    data class Snap(val fraction: Float) : SplitSettle

    /** Dragged to the end edge: the first pane stays alone. */
    data object KeepFirst : SplitSettle

    /** Dragged to the start edge: the second pane's document stays alone. */
    data object KeepSecond : SplitSettle
}

/** Where a divider released at [fraction] (share of the width, start = 0) settles. */
internal fun splitSettle(fraction: Float): SplitSettle = when {
    fraction < SplitDefaults.CLOSE_EDGE -> SplitSettle.KeepSecond
    fraction > 1f - SplitDefaults.CLOSE_EDGE -> SplitSettle.KeepFirst
    else -> SplitSettle.Snap(SplitDefaults.SNAPS.minBy { abs(it - fraction) })
}

/** Width of the first pane and start of the second in a window [width] wide with the divider at [fraction]. */
internal fun splitGeometry(width: Dp, fraction: Float): Pair<Dp, Dp> {
    val center = width * fraction
    return (center - SplitDefaults.Gap / 2) to (center + SplitDefaults.Gap / 2)
}

/**
 * The two canvases of the split view with the divider between them. [padding] is the editor's
 * content padding for the whole window: the first pane takes its start, the second its end.
 * While the divider is dragged only its handle moves; the panes take the new widths once it is
 * let go ([onSettle]), so the canvases are not re-laid out on every frame.
 */
@Composable
internal fun SplitPanes(
    state: SplitViewState,
    padding: PaddingValues,
    onSettle: (SplitSettle) -> Unit,
    first: @Composable (Modifier, PaddingValues) -> Unit,
    second: @Composable (Modifier, PaddingValues) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val width = maxWidth
        val direction = LocalLayoutDirection.current
        val density = LocalDensity.current
        val (firstWidth, secondStart) = splitGeometry(width, state.fraction)
        // Read lazily (at layout), so an animated end padding does not recompose the panes.
        val firstPadding = remember(padding) { PanePadding(padding, first = true) }
        val secondPadding = remember(padding) { PanePadding(padding, first = false) }
        first(Modifier.width(firstWidth).fillMaxHeight().clipToBounds(), firstPadding)
        second(
            Modifier.offset(x = secondStart).width(width - secondStart).fillMaxHeight().clipToBounds(),
            secondPadding,
        )

        // The divider: a small handle in the gap, dragged with a finger to resize or to an edge to
        // close. It takes input only in the gap itself and in a short area around the handle, and
        // never from the pen: writing near the inner edge of a pane reaches the canvas.
        var drag by remember { mutableStateOf<Float?>(null) }
        val shown = drag ?: state.fraction
        val widthPx = with(density) { width.toPx() }
        val settle by rememberUpdatedState(onSettle)
        val rtl = direction == LayoutDirection.Rtl
        val dividerInput = Modifier.pointerInput(widthPx, rtl) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.type != PointerType.Touch && down.type != PointerType.Mouse) return@awaitEachGesture
                fun moveBy(delta: Float) {
                    val dx = if (rtl) -delta else delta
                    drag = ((drag ?: state.fraction) + dx / widthPx).coerceIn(0f, 1f)
                }
                val slop = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                    change.consume()
                    drag = state.fraction
                    moveBy(over)
                } ?: return@awaitEachGesture
                horizontalDrag(slop.id) { change ->
                    moveBy(change.positionChange().x)
                    change.consume()
                }
                val released = drag ?: state.fraction
                drag = null
                settle(splitSettle(released))
            }
        }
        val handleHeight by animateDpAsState(if (drag != null) 56.dp else 40.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "splitHandle")
        val handleAlpha by animateFloatAsState(if (drag != null) 1f else 0.7f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "splitHandleAlpha")
        val description = stringResource(R.string.editor_split_divider)
        // The gap between the panes, full height (covers no canvas).
        Box(
            Modifier
                .offset(x = width * shown - SplitDefaults.Gap / 2)
                .width(SplitDefaults.Gap)
                .fillMaxHeight()
                .then(dividerInput),
        )
        // A wider grip around the visible handle only.
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = width * shown - SplitDefaults.Grab / 2)
                .size(SplitDefaults.Grab, SplitDefaults.GrabHeight)
                .testTag(SPLIT_DIVIDER_TAG)
                .semantics { contentDescription = description }
                .then(dividerInput),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(width = 4.dp, height = handleHeight)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f * handleAlpha)),
            )
        }
    }
}

internal const val SPLIT_DIVIDER_TAG = "split-divider"

/** The part of the editor's [whole] padding one pane takes: the first its start, the second its end. */
private class PanePadding(private val whole: PaddingValues, private val first: Boolean) : PaddingValues {
    private fun keepsLeft(direction: LayoutDirection) = first == (direction == LayoutDirection.Ltr)

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        if (keepsLeft(layoutDirection)) whole.calculateLeftPadding(layoutDirection) else 0.dp

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        if (keepsLeft(layoutDirection)) 0.dp else whole.calculateRightPadding(layoutDirection)

    override fun calculateTopPadding(): Dp = whole.calculateTopPadding()

    override fun calculateBottomPadding(): Dp = whole.calculateBottomPadding()
}
