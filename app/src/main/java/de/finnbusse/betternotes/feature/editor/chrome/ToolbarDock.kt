package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.components.coversCanvas
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val ToolbarAnchor.isVertical: Boolean
    get() = this == ToolbarAnchor.START || this == ToolbarAnchor.END

/**
 * The edge a toolbar held at [finger] snaps to: the side zones win near the left/right edge,
 * otherwise the nearer of top and bottom. A little hysteresis around [current] keeps the result
 * from flickering while the finger rests on a border. [without] is a side that does not count.
 */
internal fun nearestAnchor(
    finger: Offset,
    container: IntSize,
    current: ToolbarAnchor,
    rtl: Boolean = false,
    sideZone: Float = SIDE_ZONE,
    hysteresis: Float = 0.03f,
    without: ToolbarAnchor? = null,
): ToolbarAnchor {
    if (container.width <= 0 || container.height <= 0) return current
    val fx = finger.x / container.width
    val fy = finger.y / container.height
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
        fx < leftLimit && without != left -> left
        fx > rightLimit && without != right -> right
        fy < middle -> ToolbarAnchor.TOP
        else -> ToolbarAnchor.BOTTOM
    }
}

private const val SIDE_ZONE = 0.14f

/**
 * Top-left corner of a toolbar of [size] resting at [anchor] inside [container]. Along its edge it
 * is centred as if it were [length] long, whatever tool makes it a little shorter or longer just now:
 * so its first button stays where it is. Without a [length] it is centred as it is.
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
): IntOffset {
    fun along(seen: Int) = if (length > 0) length else seen
    val edge = ((container.width - along(size.width)) / 2).coerceAtLeast(margin)
    val centredX = if (rtl) container.width - edge - size.width else edge
    val band = container.height - bottomReserved - topReserved
    val centredY = (topReserved + (band - along(size.height)) / 2).coerceAtLeast(margin)
    val leftX = margin
    val rightX = container.width - size.width - margin
    return when (anchor) {
        ToolbarAnchor.BOTTOM -> IntOffset(centredX, container.height - size.height - margin)
        ToolbarAnchor.TOP -> IntOffset(centredX, topReserved)
        ToolbarAnchor.START -> IntOffset(if (rtl) rightX else leftX, centredY)
        ToolbarAnchor.END -> IntOffset(if (rtl) leftX else rightX, centredY)
    }
}

/** Where the floating toolbar is: at an edge, on a finger, or on its way to one of the two. */
@Stable
internal class ToolbarDockState(initial: ToolbarAnchor) {
    /** The edge it is at. While a finger has it this is the one it was taken from: the page waits until it is let go. */
    var anchor by mutableStateOf(initial)

    /** The edge it would snap to if released now; non-null only while a finger has it. */
    var dragAnchor by mutableStateOf<ToolbarAnchor?>(null)
        private set

    val effectiveAnchor: ToolbarAnchor get() = dragAnchor ?: anchor
    val isDragging: Boolean get() = dragAnchor != null

    /**
     * The pill with the tools in what hangs here, as it is measured: the toolbar is held and placed
     * by this pill, whatever comes and goes beside it. Empty where there is none.
     */
    var tools by mutableStateOf(IntRect.Zero)

    private var finger by mutableStateOf(Offset.Zero)

    /** Where the finger took the pill with the tools, and how large that was then. */
    private var grip = Offset.Zero
    private var taken = IntSize.Zero

    /** The side the finger took it at does not count until the finger has been away from it: dragged up along the side, it is meant for the top. */
    private var takenAt: ToolbarAnchor? = null

    /** What is left of the way to its edge, or to the finger that took it. Springs to zero. */
    private var way by mutableStateOf(Animatable(Offset.Zero, Offset.VectorConverter))
    private var start = Offset.Zero
    private var glide: Job? = null

    /** Its corner in the dock as laid out last. */
    private var corner = IntOffset.Zero

    /**
     * Its place, when [rest] is the one of the [tools] at its edge; past that it swings by no more
     * than [mostSwing]. It grows on its way there and stays in sight: past [farthest] it is no more
     * than it was when it was let go.
     */
    fun place(rest: IntOffset, farthest: IntOffset, mostSwing: Float): IntOffset {
        val (x, y) = way.value
        val left = Offset(
            x.coerceIn(minOf(start.x, -mostSwing), maxOf(start.x, mostSwing)),
            y.coerceIn(minOf(start.y, -mostSwing), maxOf(start.y, mostSwing)),
        )
        val at = if (isDragging) {
            onFinger() + left
        } else {
            Offset(
                within(rest.x + left.x, maxOf(farthest.x, rest.x).toFloat(), left.x, start.x),
                within(rest.y + left.y, maxOf(farthest.y, rest.y).toFloat(), left.y, start.y),
            ) - tools.topLeft.toOffset()
        }
        corner = at.round()
        return corner
    }

    /** [place], and what of it lies past [farthest] goes with the [left] part of the way from its [start]. */
    private fun within(place: Float, farthest: Float, left: Float, start: Float): Float =
        if (place <= farthest) place else farthest + (place - farthest) * if (start == 0f) 1f else (left / start).coerceIn(0f, 1f)

    private fun onFinger(): Offset =
        finger - Offset(tools.left + held(grip.x, taken.width, tools.width), tools.top + held(grip.y, taken.height, tools.height))

    /**
     * How far into the pill the finger is now that it is [length] long, when it was taken at
     * [position] and [taken] long. The folding itself brings what is left of it to the finger, so
     * the finger is on it all the way.
     */
    private fun held(position: Float, taken: Int, length: Int): Float {
        val folded = minOf(this.taken.width, this.taken.height)
        if (taken <= folded) return position
        // Hardly larger than a fingertip it is held well inside, not at its rim.
        val there = position.coerceIn(folded * 0.25f, folded * 0.75f)
        return lerp(there, position, ((length - folded) / (taken - folded).toFloat()).coerceIn(0f, 1f))
    }

    /** A finger that came down [on] it takes it along; meanwhile it is at [position]. */
    fun take(on: Offset, position: Offset, container: IntSize, rtl: Boolean, scope: CoroutineScope, spec: AnimationSpec<Offset>) {
        finger = corner.toOffset() + position
        taken = tools.size
        // Taken by the pill beside it, that with the tools comes to the finger.
        grip = Offset(
            (on.x - tools.left).coerceIn(0f, taken.width.toFloat()),
            (on.y - tools.top).coerceIn(0f, taken.height.toFloat()),
        )
        takenAt = nearestAnchor(finger, container, anchor, rtl).takeIf { it.isVertical && it != anchor }
        dragAnchor = anchor
        go(corner.toOffset() - onFinger(), scope, spec, Offset.Zero)
    }

    /** The finger is at [position] of it now. True when it would snap to another edge than before. */
    fun follow(position: Offset, container: IntSize, rtl: Boolean): Boolean {
        val before = dragAnchor ?: return false
        val at = corner.toOffset() + position
        finger = Offset(at.x.coerceIn(0f, container.width.toFloat()), at.y.coerceIn(0f, container.height.toFloat()))
        if (nearestAnchor(finger, container, before, rtl) != takenAt) takenAt = null
        val next = nearestAnchor(finger, container, before, rtl, without = takenAt)
        dragAnchor = next
        return next != before
    }

    /** In the dock; the toolbar itself moves under the finger. */
    val fingerAt: Offset get() = finger

    /** The finger lets go of it at the edge it is meant for, or it was taken away from the finger (not [kept]) and goes home. */
    fun letGo(kept: Boolean, velocity: Offset, rest: (ToolbarAnchor, IntSize) -> IntOffset, scope: CoroutineScope, spec: AnimationSpec<Offset>) {
        val from = onFinger() + way.value
        if (kept) anchor = effectiveAnchor
        dragAnchor = null
        go(from - (rest(anchor, tools.size) - tools.topLeft).toOffset(), scope, spec, if (kept) velocity else Offset.Zero)
    }

    /** It is gone from the screen: when it comes again it is at its edge. */
    fun drop() {
        dragAnchor = null
        glide?.cancel()
        way = Animatable(Offset.Zero, Offset.VectorConverter)
    }

    private fun go(from: Offset, scope: CoroutineScope, spec: AnimationSpec<Offset>, velocity: Offset) {
        glide?.cancel()
        start = from
        way = Animatable(from, Offset.VectorConverter)
        glide = scope.launch(start = CoroutineStart.UNDISPATCHED) { way.animateTo(Offset.Zero, spec, velocity) }
    }
}

/** Dock state starting at the edge stored in the settings. */
@Composable
internal fun rememberToolbarDockState(): ToolbarDockState {
    val settings = LocalAppContainer.current.settings
    return remember { ToolbarDockState(settings.settings.value.toolbarAnchor) }
}

/**
 * The room a toolbar takes at each edge, from the page and from what keeps clear of it. It moves
 * when the toolbar has got another edge, once; only read while laying out, so that nothing composes.
 */
@Stable
internal class DockRoom(private val rooms: List<State<Dp>>) {
    private fun at(edge: ToolbarAnchor): Dp = rooms[edge.ordinal].value.coerceAtLeast(0.dp)

    val top: Dp get() = at(ToolbarAnchor.TOP)
    val bottom: Dp get() = at(ToolbarAnchor.BOTTOM)

    fun left(direction: LayoutDirection): Dp = at(if (direction == LayoutDirection.Ltr) ToolbarAnchor.START else ToolbarAnchor.END)
    fun right(direction: LayoutDirection): Dp = at(if (direction == LayoutDirection.Ltr) ToolbarAnchor.END else ToolbarAnchor.START)

    /** For what opens in the upper corner at the end: it leaves a toolbar at the top or at the end free. */
    val beside: PaddingValues = object : PaddingValues {
        // A toolbar at a side already has the margin in its room.
        private fun gap(room: Dp): Dp = (room - ChromeDefaults.Margin + ChromeDefaults.Gap).coerceAtLeast(0.dp)

        override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Rtl) gap(at(ToolbarAnchor.END)) else 0.dp
        override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) gap(at(ToolbarAnchor.END)) else 0.dp
        override fun calculateTopPadding(): Dp = top
        override fun calculateBottomPadding(): Dp = 0.dp
    }
}

/** The room of a toolbar at [anchor], where it takes [along] from the top or the bottom. */
@Composable
internal fun rememberDockRoom(anchor: ToolbarAnchor, along: Dp): DockRoom {
    val spring = MaterialTheme.motionScheme.defaultSpatialSpec<Dp>()
    val rooms = ToolbarAnchor.entries.map { edge ->
        val room = when {
            edge != anchor -> 0.dp
            edge.isVertical -> ChromeDefaults.Margin + ChromeDefaults.PillHeight
            else -> along
        }
        animateDpAsState(room, spring, label = "dockRoom")
    }
    return remember { DockRoom(rooms) }
}

/**
 * How long a toolbar is at an edge: what it is placed by there (see [restingOffset]), and with the tool of the
 * moment. [row] is how long its quick settings are where they have a pill of their own.
 */
internal data class DockLength(val placed: Dp, val seen: Dp, val row: Dp = 0.dp)

/** How long a toolbar is in a [room]: at the top or bottom, and at a side. */
private class DockFit(val room: DpSize, private val along: DockLength, private val upright: DockLength) {
    fun at(edge: ToolbarAnchor): DockLength = if (edge.isVertical) upright else along

    fun isLike(other: DockFit): Boolean = along == other.along && upright == other.upright
}

/**
 * What hangs in a dock. It is composed for a room and stays as it is there when that becomes another one
 * in which it is as long: the edge of the page panel moves it, and nothing of it is new.
 */
private class Hanging(private val content: @Composable (DockFit) -> Unit) {
    private var fit: DockFit? = null
    var composed: @Composable () -> Unit = {}
        private set

    /** It hangs in the room of [now] from here on; what it is composed for. */
    fun into(now: DockFit): DockFit = fit?.takeIf { it.isLike(now) } ?: now.also {
        fit = it
        composed = { content(it) }
    }
}

/** What a toolbar in a [ToolbarDock] knows of its place. */
internal class Docked(
    /** The edge to lay itself out for. */
    val anchor: ToolbarAnchor,
    val maxWidth: Dp,
    val maxHeight: Dp,
    /** It has to be one button, and is that once [folding] says so. */
    val collapsed: Boolean,
    val folding: Folding,
    /** The length it is placed by now that it is so long. Only read while laying out. */
    val placed: (Int) -> Int,
)

/**
 * Places [content] at the edge given by [state] and lets the user drag it: the finger holds the
 * point it took, wherever it goes and however small the toolbar becomes; a quiet capsule shows
 * where it would land, every other edge ticks, and let go it flies there with the speed it has.
 * On the finger it is one button: the page stays in sight, and it need not turn at the sides.
 * Not [inUse] (it is going) it is taken away from the finger that has it.
 *
 * @param topReserved the room above it, where it lies at the top and which says how long it can be at a side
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
    inUse: Boolean = true,
    length: (anchor: ToolbarAnchor, maxWidth: Dp, maxHeight: Dp) -> DockLength = { _, _, _ -> DockLength(0.dp, ChromeDefaults.PillHeight) },
    onBounds: (Rect) -> Unit = {},
    onTaken: () -> Unit = {},
    content: @Composable (Docked) -> Unit,
) {
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    val haptics = rememberChromeHaptics()
    val motion = MaterialTheme.motionScheme
    // The room it has just now, and how long it is there: for the finger, and otherwise only read while laying out.
    var container by remember { mutableStateOf(IntSize.Zero) }
    val fitted = remember { arrayOf(DockFit(DpSize.Zero, DockLength(0.dp, 0.dp), DockLength(0.dp, 0.dp))) }
    val marginPx = with(density) { margin.roundToPx() }
    // Its own speed never takes it over its neighbours.
    val swing = with(density) { ChromeDefaults.Gap.toPx() }
    val topPx = with(density) { topReserved.roundToPx() }
    val bottomPx = with(density) { bottomReserved.roundToPx() }

    // It turns as one button: what is let go at a side before it has folded does that first.
    val folding = remember { Folding(collapsed) }
    val laid = remember { arrayOf(state.anchor) }
    if (folding.isFolded || laid[0].isVertical == state.anchor.isVertical) laid[0] = state.anchor
    val anchor = laid[0]
    val turns = anchor != state.anchor
    val folds = collapsed || turns || state.isDragging
    folding.Follow(folds)
    // Folded by a tap it goes to the middle of its edge and comes back from there. Let go it
    // unfolds where it lands: then there is one way for it, not one to the middle and one back.
    val landed = remember { booleanArrayOf(false) }
    if (collapsed) landed[0] = false

    fun roomHeight(edge: ToolbarAnchor, height: Dp) = if (edge.isVertical) height - topReserved - bottomReserved else height
    fun placed(edge: ToolbarAnchor, collapsed: Float): Int =
        with(density) { lerp(fitted[0].at(edge).placed.toPx(), ChromeDefaults.PillHeight.toPx(), collapsed).roundToInt() }
    fun placedNow(edge: ToolbarAnchor): Int = placed(edge, if (landed[0]) 0f else 1f - folding.open)
    fun rest(edge: ToolbarAnchor, size: IntSize, placed: Int): IntOffset =
        restingOffset(edge, container, size, marginPx, topPx, bottomPx, rtl, placed)

    val currentRest by rememberUpdatedState { edge: ToolbarAnchor, size: IntSize -> rest(edge, size, placedNow(edge)) }
    val currentRtl by rememberUpdatedState(rtl)
    val currentOnAnchorChange by rememberUpdatedState(onAnchorChange)
    val currentOnTaken by rememberUpdatedState(onTaken)
    val currentOnBounds by rememberUpdatedState(onBounds)
    DisposableEffect(state) { onDispose { state.drop() } }
    val held = Modifier
        .onGloballyPositioned { currentOnBounds(it.boundsInRoot()) }
        .pointerInput(state, inUse) {
            if (!inUse) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val taken = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() } ?: return@awaitEachGesture
                state.take(down.position, taken.position, container, currentRtl, scope, motion.fastSpatialSpec())
                landed[0] = true
                currentOnTaken()
                val tracker = VelocityTracker()
                tracker.addPosition(taken.uptimeMillis, state.fingerAt)
                var kept = false
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == taken.id }
                        if (change == null || change.isConsumed) break
                        if (state.follow(change.position, container, currentRtl)) haptics.snap()
                        tracker.addPosition(change.uptimeMillis, state.fingerAt)
                        change.consume()
                        if (change.changedToUpIgnoreConsumed()) {
                            kept = true
                            break
                        }
                    }
                } finally {
                    if (state.isDragging) {
                        state.letGo(kept, tracker.calculateVelocity().let { Offset(it.x, it.y) }, currentRest, scope, motion.defaultSpatialSpec())
                        if (kept) {
                            haptics.snap()
                            currentOnAnchorChange(state.anchor)
                        }
                    }
                }
            }
        }

    val hanging = Hanging { fit ->
        ToolbarAnchor.entries.forEach { edge ->
            val landing = Modifier.layout { measurable, _ ->
                val seen = (if (collapsed) ChromeDefaults.PillHeight else fit.at(edge).seen).roundToPx()
                val across = ChromeDefaults.PillHeight.roundToPx()
                val size = if (edge.isVertical) IntSize(across, seen) else IntSize(seen, across)
                val place = measurable.measure(Constraints.fixed(size.width, size.height))
                layout(size.width, size.height) { place.placeWithLayer(rest(edge, size, placed(edge, if (collapsed) 1f else 0f))) }
            }
            AnimatedVisibility(state.dragAnchor == edge, landing, enter = fadeIn(motion.fastEffectsSpec()), exit = fadeOut(motion.fastEffectsSpec())) { LandingPlace() }
        }
        val placedFor by rememberUpdatedState { length: Int -> if (turns || state.isDragging) length else placedNow(anchor) }
        val width = fit.room.width - margin * 2
        val height = roomHeight(anchor, fit.room.height)
        val docked = remember(anchor, width, height, folds, folding) { Docked(anchor, width, height, folds, folding) { placedFor(it) } }
        Box(held) { content(docked) }
    }
    SubcomposeLayout(modifier.fillMaxSize()) { constraints ->
        container = IntSize(constraints.maxWidth, constraints.maxHeight)
        val room = DpSize(constraints.maxWidth.toDp(), constraints.maxHeight.toDp())
        fun lengthAt(edge: ToolbarAnchor) = length(edge, room.width - margin * 2, roomHeight(edge, room.height))
        val fit = hanging.into(DockFit(room, lengthAt(ToolbarAnchor.BOTTOM), lengthAt(ToolbarAnchor.START)))
        fitted[0] = fit
        val hangs = subcompose(Unit, hanging.composed)
        // Measured as it was composed: nothing in it is laid out again either while the room changes.
        val most = Constraints(maxWidth = fit.room.width.roundToPx(), maxHeight = fit.room.height.roundToPx())
        val landings = hangs.dropLast(1).map { it.measure(most) }
        val toolbar = hangs.last().measure(most)
        layout(constraints.maxWidth, constraints.maxHeight) {
            // Everything here is placed by its distance from the left, whatever the direction of reading.
            for (landing in landings) landing.place(0, 0)
            val tools = state.tools
            val farthest = IntOffset(
                container.width - marginPx - tools.width,
                container.height - (if (state.anchor.isVertical) bottomPx else marginPx) - tools.height,
            )
            toolbar.placeWithLayer(state.place(rest(state.anchor, tools.size, placedNow(state.anchor)), farthest, swing))
        }
    }
}

/** Where the toolbar goes when it is let go now. */
@Composable
private fun LandingPlace() {
    Box(
        Modifier
            .fillMaxSize()
            .coversCanvas()
            .background(ChromeDefaults.wellColor, CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f), CircleShape),
    )
}
