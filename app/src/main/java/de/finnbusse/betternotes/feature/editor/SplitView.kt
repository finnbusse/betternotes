package de.finnbusse.betternotes.feature.editor

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.coversCanvas
import de.finnbusse.betternotes.feature.editor.canvas.StylusPresence
import kotlin.math.abs
import kotlin.math.roundToInt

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

    /** One of the two that was asked for from outside (a widget), at [pageId] if it named a page. */
    data class Wanted(val docId: String, val pageId: String?)

    /** What was asked for and is still to be brought forward. */
    var wanted by mutableStateOf<Wanted?>(null)

    /** Shows [docId] in the second pane and makes it the active one. */
    fun open(docId: String) {
        secondDocId = docId
        secondActive = true
    }

    /** Back to one pane (the divider returns to the middle for next time). */
    fun close() {
        secondDocId = null
        secondActive = false
        wanted = null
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

    /** Height of the grip around the handle; above and below it only the gap takes hold. */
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
 * let go ([onSettle]), so the canvases are not re-laid out on every frame. While the pen is near
 * ([stylus]), a contact on the divider is the hand that writes and moves nothing.
 */
@Composable
internal fun SplitPanes(
    state: SplitViewState,
    padding: PaddingValues,
    onSettle: (SplitSettle) -> Unit,
    first: @Composable (Modifier, PaddingValues) -> Unit,
    second: @Composable (Modifier, PaddingValues) -> Unit,
    modifier: Modifier = Modifier,
    stylus: StylusPresence = remember { StylusPresence() },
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
        // close. A wider grip around the handle makes it easy to find; it lies over the inner edges
        // of the pages, so it shares its input with them: the pen, a tap and a scroll that start
        // there reach the page, only a sideways pull moves the divider.
        val rtl = direction == LayoutDirection.Rtl
        val widthPx = with(density) { width.toPx() }
        var drag by remember(widthPx, rtl) { mutableStateOf<Float?>(null) }
        var focused by remember { mutableStateOf(false) }
        val shown = drag ?: state.fraction
        val lively = drag != null || focused
        val settle by rememberUpdatedState(onSettle)
        val dividerInput: suspend PointerInputScope.(mouse: Boolean) -> Unit = { mouse ->
            detectSidewaysPull(
                accepts = { (it.type == PointerType.Touch && !stylus.isNear(it.uptimeMillis)) || (mouse && it.type == PointerType.Mouse) },
                // The finger is the divider's now: what it began on the page below is taken back.
                onBegin = stylus::takeFingers,
                onPull = { delta -> drag = ((drag ?: state.fraction) + (if (rtl) -delta else delta) / widthPx).coerceIn(0f, 1f) },
                onEnd = { released ->
                    val at = drag
                    drag = null
                    if (released && at != null) settle(splitSettle(at))
                },
            )
        }
        val handleHeight by animateDpAsState(if (lively) 56.dp else 40.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "splitHandle")
        val handleAlpha by animateFloatAsState(if (lively) 1f else 0.7f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "splitHandleAlpha")
        val inputMode = LocalInputModeManager.current
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = width * shown - SplitDefaults.Grab / 2)
                .size(SplitDefaults.Grab, SplitDefaults.GrabHeight)
                .testTag(SPLIT_DIVIDER_TAG)
                .dividerSemantics(state.fraction, rtl) { settle(it) }
                .onKeyEvent { event ->
                    val target = dividerKey(event.key, state.fraction, rtl) ?: return@onKeyEvent false
                    if (event.type == KeyEventType.KeyDown) settle(SplitSettle.Snap(target))
                    true
                }
                .onFocusChanged { focused = it.isFocused }
                .focusProperties { canFocus = inputMode.inputMode != InputMode.Touch }
                .focusable()
                .then(SharedInputElement)
                .pointerInput(widthPx, rtl) { dividerInput(false) },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(width = 4.dp, height = handleHeight)
                    .coversCanvas()
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f * handleAlpha)),
            )
        }
        // The gap between the panes, full height (covers no canvas).
        Box(
            Modifier
                .offset(x = width * shown - SplitDefaults.Gap / 2)
                .width(SplitDefaults.Gap)
                .fillMaxHeight()
                .pointerInput(widthPx, rtl) { dividerInput(true) },
        )
    }
}

/**
 * Follows contacts that [accepts] takes and that pull sideways: once the pull is past the touch
 * slop comes [onBegin], then [onPull] with every step in px and [onEnd] with whether it was let go
 * (false = cancelled). [accepts] is asked on every step: a contact that turns out to be the hand
 * of a pen ends its pull without effect. Whoever is underneath sees every contact to its end, and
 * nothing is consumed: Compose would keep the rest of the gesture, the pen included, from a canvas
 * one of whose contacts was consumed. Runs in the initial pass, ahead of what lies underneath, so
 * the step that starts the pull is no longer input for the page.
 */
private suspend fun PointerInputScope.detectSidewaysPull(
    accepts: (PointerInputChange) -> Boolean,
    onBegin: () -> Unit,
    onPull: (Float) -> Unit,
    onEnd: (released: Boolean) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    if (!accepts(down)) return@awaitEachGesture
    val slop = viewConfiguration.touchSlop
    var pulling = false
    var released = false
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
        if (!accepts(change)) break
        if (change.changedToUpIgnoreConsumed()) {
            released = !change.isConsumed
            break
        }
        if (pulling) {
            onPull(change.positionChangeIgnoreConsumed().x)
        } else {
            val moved = change.position - down.position
            if (moved.getDistance() <= slop) continue
            if (abs(moved.x) < abs(moved.y)) return@awaitEachGesture
            pulling = true
            onBegin()
            onPull(moved.x - moved.x.coerceIn(-slop, slop))
        }
    }
    if (pulling) onEnd(released)
}

/** Lets what lies underneath receive the same input as the pointer handlers of this layout. */
private data object SharedInputElement : ModifierNodeElement<SharedInputNode>() {
    override fun create() = SharedInputNode()
    override fun update(node: SharedInputNode) = Unit
    override fun InspectorInfo.inspectableProperties() {
        name = "sharedInput"
    }
}

private class SharedInputNode : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
    override fun onCancelPointerInput() = Unit
    override fun sharePointerInputWithSiblings() = true
}

/** Where the next step of the divider from [fraction] rests: towards the end for [step] 1, the start for -1; null at the last one. */
internal fun splitStep(fraction: Float, step: Int): Float? {
    val snaps = SplitDefaults.SNAPS
    val here = snaps.indices.minBy { abs(snaps[it] - fraction) }
    return snaps.getOrNull(here + step)
}

/**
 * Where [key] moves the focused divider: the arrows step through its resting places, Home and End
 * go to the outermost ones (in reading direction). At the last one an arrow leaves it where it is:
 * a key held too long closes no notebook. Null for keys the divider does not use.
 */
private fun dividerKey(key: Key, fraction: Float, rtl: Boolean): Float? = when (key) {
    Key.DirectionLeft -> splitStep(fraction, if (rtl) 1 else -1) ?: fraction
    Key.DirectionRight -> splitStep(fraction, if (rtl) -1 else 1) ?: fraction
    Key.MoveHome -> SplitDefaults.SNAPS.first()
    Key.MoveEnd -> SplitDefaults.SNAPS.last()
    else -> null
}

/** What screen readers say about the divider and offer instead of dragging it. Left and right are the sides of the screen. */
@Composable
private fun Modifier.dividerSemantics(fraction: Float, rtl: Boolean, onSettle: (SplitSettle) -> Unit): Modifier {
    val description = stringResource(R.string.editor_split_divider)
    val left = ((if (rtl) 1f - fraction else fraction) * 100).roundToInt()
    val stateText = stringResource(R.string.editor_split_state, left, 100 - left)
    val wider = stringResource(R.string.editor_split_wider)
    val narrower = stringResource(R.string.editor_split_narrower)
    val closeLeft = stringResource(R.string.editor_split_close_left)
    val closeRight = stringResource(R.string.editor_split_close_right)
    return semantics {
        contentDescription = description
        stateDescription = stateText
        customActions = buildList {
            fun offer(label: String, settle: SplitSettle) = add(CustomAccessibilityAction(label) { onSettle(settle); true })
            splitStep(fraction, if (rtl) -1 else 1)?.let { offer(wider, SplitSettle.Snap(it)) }
            splitStep(fraction, if (rtl) 1 else -1)?.let { offer(narrower, SplitSettle.Snap(it)) }
            offer(closeLeft, if (rtl) SplitSettle.KeepFirst else SplitSettle.KeepSecond)
            offer(closeRight, if (rtl) SplitSettle.KeepSecond else SplitSettle.KeepFirst)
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
