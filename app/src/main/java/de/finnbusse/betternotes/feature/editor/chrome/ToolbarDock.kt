package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal val ToolbarAnchor.isVertical: Boolean
    get() = this == ToolbarAnchor.START || this == ToolbarAnchor.END

/**
 * The edge a toolbar dragged to [center] snaps to: the side zones win near the left/right edge,
 * otherwise the nearer of top and bottom. A little hysteresis around [current] keeps the result
 * from flickering while the finger rests on a border.
 */
internal fun nearestAnchor(
    center: Offset,
    container: IntSize,
    current: ToolbarAnchor,
    rtl: Boolean = false,
    sideZone: Float = 0.14f,
    hysteresis: Float = 0.03f,
): ToolbarAnchor {
    if (container.width <= 0 || container.height <= 0) return current
    val fx = center.x / container.width
    val fy = center.y / container.height
    val left = if (rtl) ToolbarAnchor.END else ToolbarAnchor.START
    val right = if (rtl) ToolbarAnchor.START else ToolbarAnchor.END
    val leftLimit = sideZone + if (current == left) hysteresis else 0f
    val rightLimit = 1f - sideZone - if (current == right) hysteresis else 0f
    val middle = 0.5f + when (current) {
        ToolbarAnchor.TOP -> hysteresis
        ToolbarAnchor.BOTTOM -> -hysteresis
        else -> 0f
    }
    return when {
        fx < leftLimit -> left
        fx > rightLimit -> right
        fy < middle -> ToolbarAnchor.TOP
        else -> ToolbarAnchor.BOTTOM
    }
}

/**
 * Top-left corner of a toolbar of [size] resting at [anchor] inside [container]. Along its edge it
 * is centred as if it were [length] long, whatever tool makes it shorter just now: so its first
 * button stays where it is. [centred] (0..1) moves it to the middle by its own size (collapsed).
 */
internal fun restingOffset(
    anchor: ToolbarAnchor,
    container: IntSize,
    size: IntSize,
    margin: Int,
    topReserved: Int,
    bottomReserved: Int,
    rtl: Boolean = false,
    length: Int = 0,
    centred: Float = 1f,
): IntOffset {
    val middleX = (container.width - size.width) / 2
    val edge = (container.width - maxOf(length, size.width)) / 2
    val centredX = lerp(if (rtl) container.width - edge - size.width else edge, middleX, centred)
    val bandTop = topReserved
    val band = container.height - bottomReserved - bandTop
    val centredY = (bandTop + lerp((band - maxOf(length, size.height)) / 2, (band - size.height) / 2, centred)).coerceAtLeast(margin)
    val leftX = margin
    val rightX = container.width - size.width - margin
    return when (anchor) {
        ToolbarAnchor.BOTTOM -> IntOffset(centredX, container.height - size.height - margin)
        ToolbarAnchor.TOP -> IntOffset(centredX, topReserved)
        ToolbarAnchor.START -> IntOffset(if (rtl) rightX else leftX, centredY)
        ToolbarAnchor.END -> IntOffset(if (rtl) leftX else rightX, centredY)
    }
}

/** Drag/snap state of the floating toolbar. */
@Stable
internal class ToolbarDockState(initial: ToolbarAnchor) {
    /** The committed edge. */
    var anchor by mutableStateOf(initial)

    /** The edge the toolbar would snap to if released now; non-null only while dragging. */
    var dragAnchor by mutableStateOf<ToolbarAnchor?>(null)

    /** Centre of the toolbar while it follows the finger. */
    var dragCenter by mutableStateOf<Offset?>(null)

    /** Remaining distance to the resting place after release; springs to zero. */
    var settle by mutableStateOf(Animatable(Offset.Zero, Offset.VectorConverter))

    var size by mutableStateOf(IntSize.Zero)

    val effectiveAnchor: ToolbarAnchor get() = dragAnchor ?: anchor
    val isDragging: Boolean get() = dragCenter != null
}

/** Dock state starting at the edge stored in the settings. */
@Composable
internal fun rememberToolbarDockState(): ToolbarDockState {
    val settings = LocalAppContainer.current.settings
    return remember { ToolbarDockState(settings.settings.value.toolbarAnchor) }
}

/**
 * Places [content] at the edge given by [state] and lets the user drag it: it follows the finger
 * 1:1, re-orients live when it enters a side zone, ticks on every snap target and settles with a
 * spring on release. [content] receives the edge to lay itself out for and the space it may use.
 */
@Composable
internal fun ToolbarDock(
    state: ToolbarDockState,
    onAnchorChange: (ToolbarAnchor) -> Unit,
    margin: Dp,
    topReserved: Dp,
    bottomReserved: Dp,
    modifier: Modifier = Modifier,
    collapsed: Boolean = false,
    /** Length the toolbar is placed by at an edge, see [restingOffset]. */
    length: (anchor: ToolbarAnchor, maxWidth: Dp, maxHeight: Dp) -> Dp = { _, _, _ -> 0.dp },
    onBounds: (Rect) -> Unit = {},
    content: @Composable (anchor: ToolbarAnchor, maxWidth: Dp, maxHeight: Dp) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val scope = rememberCoroutineScope()
        val haptics = rememberChromeHaptics()
        val spring = MaterialTheme.motionScheme.defaultSpatialSpec<Offset>()
        val container = IntSize(constraints.maxWidth, constraints.maxHeight)
        val marginPx = with(density) { margin.roundToPx() }
        val topPx = with(density) { topReserved.roundToPx() }
        val bottomPx = with(density) { bottomReserved.roundToPx() }

        val availableWidth = maxWidth - margin * 2
        val fullHeight = maxHeight
        fun roomHeight(anchor: ToolbarAnchor) = if (anchor.isVertical) fullHeight - topReserved - bottomReserved else fullHeight
        val centred = animateFloatAsState(if (collapsed) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "collapsed")

        fun rest(anchor: ToolbarAnchor): IntOffset {
            val lengthPx = with(density) { length(anchor, availableWidth, roomHeight(anchor)).roundToPx() }
            return restingOffset(anchor, container, state.size, marginPx, topPx, bottomPx, rtl, lengthPx, centred.value)
        }
        val currentRest by rememberUpdatedState(::rest)
        val currentContainer by rememberUpdatedState(container)
        val currentRtl by rememberUpdatedState(rtl)
        val currentOnAnchorChange by rememberUpdatedState(onAnchorChange)

        fun release() {
            val center = state.dragCenter ?: return
            val target = state.dragAnchor ?: state.anchor
            val resting = currentRest(target)
            val remaining = Offset(
                center.x - state.size.width / 2f - resting.x,
                center.y - state.size.height / 2f - resting.y,
            )
            val settle = Animatable<Offset, AnimationVector2D>(remaining, Offset.VectorConverter)
            state.settle = settle
            state.anchor = target
            state.dragAnchor = null
            state.dragCenter = null
            haptics.snap()
            currentOnAnchorChange(target)
            scope.launch { settle.animateTo(Offset.Zero, spring) }
        }

        val anchor = state.effectiveAnchor
        Box(
            Modifier
                .offset {
                    val drag = state.dragCenter
                    val x: Float
                    val y: Float
                    if (drag != null) {
                        x = drag.x - state.size.width / 2f
                        y = drag.y - state.size.height / 2f
                    } else {
                        val resting = rest(state.anchor)
                        x = resting.x + state.settle.value.x
                        y = resting.y + state.settle.value.y
                    }
                    IntOffset(
                        x.roundToInt().coerceIn(0, (container.width - state.size.width).coerceAtLeast(0)),
                        y.roundToInt().coerceIn(0, (container.height - state.size.height).coerceAtLeast(0)),
                    )
                }
                .onSizeChanged { state.size = it }
                .onGloballyPositioned { onBounds(it.boundsInRoot()) }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = {
                            val resting = currentRest(state.anchor)
                            val settle = state.settle.value
                            state.dragAnchor = state.anchor
                            state.dragCenter = Offset(
                                resting.x + settle.x + state.size.width / 2f,
                                resting.y + settle.y + state.size.height / 2f,
                            )
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            val center = (state.dragCenter ?: return@detectDragGestures) + amount
                            state.dragCenter = center
                            val candidate = nearestAnchor(center, currentContainer, state.dragAnchor ?: state.anchor, currentRtl)
                            if (candidate != state.dragAnchor) {
                                state.dragAnchor = candidate
                                haptics.snap()
                            }
                        },
                        onDragEnd = { release() },
                        onDragCancel = { release() },
                    )
                },
        ) {
            content(anchor, availableWidth, roomHeight(anchor))
        }
    }
}
