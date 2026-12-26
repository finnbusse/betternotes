package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.toOffset
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface

/** Side of the anchor on which a popover opens. */
internal enum class PopoverSide { ABOVE, BELOW, START, END }

/** Result of [placePopover]: where the popover goes and the point it grows out of. */
internal data class PopoverPlacement(
    val offset: IntOffset,
    /** Pivot of the grow animation as fractions of the popover size (may lie outside 0..1). */
    val originX: Float,
    val originY: Float,
    val side: PopoverSide,
)

/**
 * Positions a popover of [content] size next to [anchor] inside a [container]-sized area.
 *
 * The popover sits on the preferred [side] of [avoid] (the surface that must stay visible, e.g.
 * the whole toolbar), centred on [anchor] along the other axis and pushed back inside the
 * [margin] ([topMargin] at the top, to keep clear of the top pills). When the preferred side has
 * too little room the opposite side is used, if larger.
 */
internal fun placePopover(
    anchor: IntRect,
    avoid: IntRect,
    content: IntSize,
    container: IntSize,
    side: PopoverSide,
    margin: Int,
    gap: Int,
    topMargin: Int = margin,
): PopoverPlacement {
    fun room(s: PopoverSide): Int = when (s) {
        PopoverSide.ABOVE -> avoid.top - gap - topMargin
        PopoverSide.BELOW -> container.height - margin - (avoid.bottom + gap)
        PopoverSide.START -> avoid.left - gap - margin
        PopoverSide.END -> container.width - margin - (avoid.right + gap)
    }

    fun opposite(s: PopoverSide): PopoverSide = when (s) {
        PopoverSide.ABOVE -> PopoverSide.BELOW
        PopoverSide.BELOW -> PopoverSide.ABOVE
        PopoverSide.START -> PopoverSide.END
        PopoverSide.END -> PopoverSide.START
    }

    val needed = if (side == PopoverSide.ABOVE || side == PopoverSide.BELOW) content.height else content.width
    val actual = if (room(side) >= needed || room(side) >= room(opposite(side))) side else opposite(side)

    val maxX = (container.width - margin - content.width).coerceAtLeast(margin)
    val maxY = (container.height - margin - content.height).coerceAtLeast(topMargin)
    val centredX = (anchor.left + anchor.right) / 2 - content.width / 2
    val centredY = (anchor.top + anchor.bottom) / 2 - content.height / 2
    val x: Int
    val y: Int
    when (actual) {
        PopoverSide.ABOVE -> {
            x = centredX.coerceIn(margin, maxX)
            y = (avoid.top - gap - content.height).coerceIn(topMargin, maxY)
        }
        PopoverSide.BELOW -> {
            x = centredX.coerceIn(margin, maxX)
            y = (avoid.bottom + gap).coerceIn(topMargin, maxY)
        }
        PopoverSide.START -> {
            x = (avoid.left - gap - content.width).coerceIn(margin, maxX)
            y = centredY.coerceIn(topMargin, maxY)
        }
        PopoverSide.END -> {
            x = (avoid.right + gap).coerceIn(margin, maxX)
            y = centredY.coerceIn(topMargin, maxY)
        }
    }
    val pivotX = (anchor.left + anchor.right) / 2f
    val pivotY = (anchor.top + anchor.bottom) / 2f
    return PopoverPlacement(
        offset = IntOffset(x, y),
        originX = if (content.width > 0) (pivotX - x) / content.width else 0.5f,
        originY = if (content.height > 0) (pivotY - y) / content.height else 0.5f,
        side = actual,
    )
}

/**
 * How high a popover can be, see [placePopover]: above or below a toolbar it does not lie on that, it
 * scrolls instead. Where [avoid] is in the middle of the window that would leave too little of it.
 */
internal fun highestPopover(avoid: IntRect, container: Int, side: PopoverSide, margin: Int, gap: Int, topMargin: Int): Int {
    val most = container - margin - topMargin
    if (side == PopoverSide.START || side == PopoverSide.END) return most
    val room = maxOf(avoid.top - gap - topMargin, container - margin - avoid.bottom - gap)
    return if (room * 3 >= most * 2) minOf(room, most) else most
}

/** Where a popover hangs as long as it is wanted; when it goes it stays there, whatever becomes of its button. */
private class PopoverHold {
    var anchor = Rect.Zero
    var avoid = Rect.Zero
    var origin = TransformOrigin.Center

    /** Its upper left corner in root coordinates, and the room it was measured in; null before it was seen. */
    var at: Offset? = null
    var room = Constraints()
}

/** The popover of the moment and the one of another kind that goes while it comes; there are never more. */
internal class PopoverSlots {
    private var current: ChromePopover? = null
    private var leaving: ChromePopover? = null

    /** Both, the one in front last, now that [open] is wanted. */
    fun with(open: ChromePopover?): List<ChromePopover> {
        val last = current
        if (open != null) {
            if (last != null && last::class != open::class) leaving = last
            if (leaving?.let { it::class } == open::class) leaving = null
            current = open
        }
        return listOfNotNull(leaving, current)
    }
}

/**
 * An anchored popover drawn inside the editor's own layout (no window), so it animates together
 * with the chrome, never steals focus from the canvas and lets pen strokes pass by.
 *
 * Must be placed in a box that fills the editor. [anchor] and [avoid] are in root coordinates and
 * read while laying out: a button that moves takes its popover along.
 * The popover grows out of the anchor with the spatial spring and fades with the effects spec.
 * Beside what it avoids it is at most as wide as the room there: a tool can be changed under it.
 * Dismissal is driven from outside (see `EditorChromeState.onRootPress`).
 *
 * @param onBounds reports the popover's bounds in root coordinates while it is shown, else null
 */
@Composable
internal fun AnchoredPopover(
    visible: Boolean,
    anchor: () -> Rect,
    side: PopoverSide,
    modifier: Modifier = Modifier,
    avoid: () -> Rect = anchor,
    shape: Shape = ChromeDefaults.PopoverShape,
    gap: Dp = 12.dp,
    margin: Dp = ChromeDefaults.Margin,
    topMargin: Dp = margin,
    onBounds: (Rect?) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = visible
    // Told first: turned round half way it goes on from there, and only then it is known whether anything is seen.
    val transition = rememberTransition(visibleState, label = "popover")
    if (!visibleState.currentState && !visibleState.targetState) return
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val scale by transition.animateFloat({ spatial }, label = "popoverScale") { if (it) 1f else 0.82f }
    val alpha by transition.animateFloat({ effects }, label = "popoverAlpha") { if (it) 1f else 0f }
    val hold = remember { PopoverHold() }
    val density = LocalDensity.current
    val gapPx = with(density) { gap.roundToPx() }
    val marginPx = with(density) { margin.roundToPx() }
    val topMarginPx = with(density) { topMargin.roundToPx() }

    Layout(
        content = {
            BnFloatingSurface(
                modifier = Modifier
                    .then(if (visible) Modifier else Modifier.outOfReach())
                    .floatingLayer({ hold.origin }, { alpha }, { scale })
                    .onGloballyPositioned { onBounds(it.boundsInRoot()) },
                shape = shape,
                content = content,
            )
        },
        modifier = modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        layout(width, height) {
            // Anchor rects are in root coordinates; this layer may be inset (system bars, IME).
            val layer = coordinates?.positionInRoot() ?: Offset.Zero
            if (visible) {
                hold.anchor = anchor()
                hold.avoid = avoid()
            }
            val clear = hold.avoid.translate(-layer.x, -layer.y).roundToIntRect()
            val at = hold.at
            if (!visible && at != null) {
                // one that goes stays where it was, though what comes for it takes its room at once
                measurables.first().measure(hold.room).place((at - layer).round())
                return@layout
            }
            // here, because its height depends on where the layer lies
            val beside = if (side == PopoverSide.START || side == PopoverSide.END) clear.width + gapPx else 0
            hold.room = Constraints(
                maxWidth = (width - 2 * marginPx - beside).coerceAtLeast(0),
                maxHeight = highestPopover(clear, height, side, marginPx, gapPx, topMarginPx).coerceAtLeast(0),
            )
            val placeable = measurables.first().measure(hold.room)
            val placement = placePopover(
                anchor = hold.anchor.translate(-layer.x, -layer.y).roundToIntRect(),
                avoid = clear,
                content = IntSize(placeable.width, placeable.height),
                container = IntSize(width, height),
                side = side,
                margin = marginPx,
                gap = gapPx,
                topMargin = topMarginPx,
            )
            hold.origin = TransformOrigin(placement.originX, placement.originY)
            hold.at = layer + placement.offset.toOffset()
            placeable.place(placement.offset)
        }
    }
    val currentOnBounds by rememberUpdatedState(onBounds)
    DisposableEffect(Unit) { onDispose { currentOnBounds(null) } }
}

/** Keeps the content of a closing popover or sheet alive until its exit animation has finished. */
@Composable
internal fun <T : Any> rememberLastNonNull(value: T?): T? {
    val holder = remember { arrayOfNulls<Any>(1) }
    if (value != null) holder[0] = value
    @Suppress("UNCHECKED_CAST")
    return holder[0] as T?
}
