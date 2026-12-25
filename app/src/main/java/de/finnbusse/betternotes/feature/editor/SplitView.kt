package de.finnbusse.betternotes.feature.editor

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.coversCanvas
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.canvas.StylusPresence
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.outOfReach
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** How large what one can take hold of between the halves is, along the axis and across it. */
private object Divider {
    /** The area that grabs the handle; above and below it only the gap takes hold. */
    val Grab = 32.dp
    val GrabAcross = 72.dp

    val Handle = 5.dp
    val HandleAcross = 48.dp

    /** The same under a finger. */
    val HeldHandle = 7.dp
    val HeldHandleAcross = 60.dp
}

/** The field that shows where a tab will lie that is held over the halves. */
private object Field {
    val Inset = 12.dp
    val Corner = 28.dp
    val Line = 2.dp
}

/** What the handle between the halves asks of the chrome around them. */
internal class SplitHandle(
    /** It was tapped, or opened with a key: its menu comes, or goes again. */
    val onMenu: (byKey: Boolean) -> Unit = {},
    /** It is pulled or was tapped twice: its menu is not what is wanted. */
    val onTaken: () -> Unit = {},
    /** Where one can take hold of it, px of the root. */
    val onPlaced: (Rect) -> Unit = {},
)

/** The mark of the active half: a line along its edge at the gap that ends some way round the corners. */
private object Mark {
    val Width = 2.dp
    val Reach = 72.dp
    const val STRENGTH = 0.55f
}

/**
 * The canvases of the editor on their [desk]: one that fills the window, or two halves with the
 * divider between them, beside each other or one above the other. [padding] is what the chrome
 * covers of the whole window; each half takes what of it reaches into it. [canvas] shows a notebook,
 * [chooser] what a half shows in which one is being chosen.
 *
 * While the divider is dragged the halves follow the finger. Where they lie is only read while
 * laying out and drawing: no step of it composes anything. While the pen is near ([stylus]), a
 * contact on the divider is the hand that writes and moves nothing.
 */
@Composable
internal fun SplitPanes(
    desk: SplitDesk,
    scene: SplitScene,
    fraction: Float,
    padding: PaddingValues,
    onSettle: (SplitSettle) -> Unit,
    canvas: @Composable (SplitPlace, SplitPaper, HalfPadding) -> Unit,
    modifier: Modifier = Modifier,
    chooser: @Composable (SplitPlace, HalfPadding) -> Unit = { _, _ -> },
    onSwap: () -> Unit = {},
    handle: SplitHandle = remember { SplitHandle() },
    stylus: StylusPresence = remember { StylusPresence() },
) {
    val tone = splitGapColor()
    Box(
        modifier
            .layout { measurable, constraints ->
                desk.onWindow(IntSize(constraints.maxWidth, constraints.maxHeight), this, layoutDirection)
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .drawBehind { if (scene.places.size > 1) drawRect(tone) },
    ) {
        val active = scene.active
        for (place in scene.places) key(place.half) {
            Half(desk, place, isActive = scene.isSplit && place === active, axis = scene.axis.takeIf { scene.places.size > 1 }, padding) { room ->
                val top = place.papers.indexOf(place.paper)
                place.papers.forEachIndexed { i, paper ->
                    key(paper) {
                        // one that goes again before it was all there takes no touches any more
                        Box(Modifier.fillMaxSize().then(if (i > top) Modifier.outOfReach() else Modifier).graphicsLayer { alpha = paper.shown.value }) {
                            canvas(place, paper, room)
                        }
                    }
                }
                if (place.showsChooser) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .then(if (place.chooses) Modifier.coversCanvas() else Modifier.outOfReach())
                            .graphicsLayer { alpha = place.half.chooser.value }
                            .background(BnTheme.backdrop),
                    ) { chooser(place, room) }
                }
                if (place.showsField) HalfField(place.half, room)
            }
        }
        val axis = scene.axis
        if (axis != null && scene.places.size > 1) {
            SplitDivider(desk, axis, fraction, isInUse = scene.isDecided, onSettle, onSwap, handle, stylus)
        }
    }
}

/** The desk of an editor; [flush] saves what a controller holds whose notebook is on its way out. */
@Composable
internal fun rememberSplitDesk(flush: (EditorController) -> Unit = {}): SplitDesk {
    val scope = rememberCoroutineScope()
    val save by rememberUpdatedState(flush)
    val desk = remember(scope) { SplitDesk(scope) { save(it) } }
    val specs = MaterialTheme.motionScheme
    desk.motion = remember(specs) { SplitDesk.Motion(specs.defaultSpatialSpec(), specs.fastSpatialSpec(), specs.fastEffectsSpec()) }
    return desk
}

/** The tone of the desk between two notebooks. */
@Composable
internal fun splitGapColor(): Color = with(MaterialTheme.colorScheme) { if (BnTheme.isDark) surfaceContainerHigh else surfaceDim }

/** One half: a sheet with round corners at the gap. [axis] is that of the two halves, null for one that is alone. */
@Composable
private fun Half(desk: SplitDesk, place: SplitPlace, isActive: Boolean, axis: Orientation?, padding: PaddingValues, content: @Composable (HalfPadding) -> Unit) {
    val half = place.half
    val backdrop = BnTheme.backdrop
    val ink = MaterialTheme.colorScheme.primary
    val room = remember(desk, half, padding) { HalfPadding(desk, half, padding) }
    val mark = animateFloatAsState(if (isActive) Mark.STRENGTH else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "splitMark")
    val fades by remember { derivedStateOf { mark.value > 0f } }
    Box(
        Modifier
            .zIndex(if (isActive) 1f else 0f)
            .layout { measurable, constraints ->
                val at = desk.boundsOf(half)
                val placeable = measurable.measure(Constraints.fixed(at.width, at.height))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(at.left, at.top) }
            }
            .graphicsLayer {
                clip = true
                shape = desk.shapeOf(half)
            }
            .drawWithContent {
                if (desk.fadeOf(place) > 0f) drawRect(backdrop)
                drawContent()
                if (mark.value > 0f) drawMark(desk, half, ink.copy(alpha = mark.value))
            },
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - desk.fadeOf(place) }) { content(room) }
        // What is leaving takes no new touches; a stroke that is still being written there goes on.
        if (place.leaves) Box(Modifier.fillMaxSize().pointerInput(Unit) {})
        if (axis != null) EdgeCovers(desk, place, axis, isMarked = isActive || fades)
    }
}

/**
 * A half with a tab held over it: cleared when the tab brings another notebook, with a calm field where
 * that will lie. It shines as long as letting go means this half.
 */
@Composable
private fun HalfField(half: SplitHalf, room: HalfPadding) {
    val ground = BnTheme.backdrop
    val paper = BnTheme.pane
    // Seen on white paper and on black, whatever the theme is: a page may lie there already.
    val pencil = MaterialTheme.colorScheme.outline
    Box(
        Modifier.fillMaxSize().coversCanvas().drawBehind {
            val cleared = half.cleared.value.coerceIn(0f, 1f)
            val light = half.light.value.coerceIn(0f, 1f)
            if (cleared > 0f) drawRect(ground, alpha = cleared)
            // Clear of the chrome, which leaves a small gap around itself already.
            fun inset(chrome: Dp) = if (chrome > 0.dp) (chrome + Field.Inset - ChromeDefaults.Gap).toPx() else Field.Inset.toPx()
            val at = Offset(inset(room.calculateLeftPadding(layoutDirection)), inset(room.calculateTopPadding()))
            val area = Size(
                (size.width - at.x - inset(room.calculateRightPadding(layoutDirection))).coerceAtLeast(0f),
                (size.height - at.y - inset(room.calculateBottomPadding())).coerceAtLeast(0f),
            )
            val corner = CornerRadius(Field.Corner.toPx())
            // An empty sheet where one comes, and hardly a breath over one that is there and only moves.
            if (cleared > 0f) drawRoundRect(paper, at, area, corner, alpha = lerp(0.35f, 0.8f, light) * cleared)
            if (light > 0f) {
                drawRoundRect(pencil, at, area, corner, alpha = 0.12f * light * (1f - cleared))
                val line = Field.Line.toPx()
                drawRoundRect(pencil, at + Offset(line / 2, line / 2), Size(area.width - line, area.height - line), CornerRadius(corner.x - line / 2), Stroke(line), alpha = light)
            }
        },
    )
}

/** The line that says which half is the active one, on its edge at the gap. */
private fun ContentDrawScope.drawMark(desk: SplitDesk, half: SplitHalf, color: Color) {
    val corner = desk.cornerOf(half)
    if (corner <= 0f) return
    val line = Mark.Width.toPx()
    val reach = Mark.Reach.toPx() + corner
    val lead = half.lead.value.coerceIn(0f, 1f)
    val stacked = desk.axis == Orientation.Vertical
    // the half that stands first has the gap at its end, on the left in RTL
    val atEnd = (lead < 0.5f) != (!stacked && layoutDirection == LayoutDirection.Rtl)
    val length = if (stacked) size.height else size.width
    val edge = if (atEnd) length else 0f
    val far = if (atEnd) length - reach else reach
    val clear = color.copy(alpha = 0f)
    val brush = if (stacked) {
        Brush.verticalGradient(0f to clear, 1f to color, startY = far, endY = edge)
    } else {
        Brush.horizontalGradient(0f to clear, 1f to color, startX = far, endX = edge)
    }
    // Closed far outside of the window, where nobody sees it: the line has no ends.
    val beyond = reach + corner
    val left = line / 2f - if (!stacked && atEnd) beyond else 0f
    val top = line / 2f - if (stacked && atEnd) beyond else 0f
    drawRoundRect(
        brush,
        topLeft = Offset(left, top),
        size = Size(size.width - line + if (stacked) 0f else beyond, size.height - line + if (stacked) beyond else 0f),
        cornerRadius = CornerRadius(corner - line / 2f),
        style = Stroke(line),
    )
}

/**
 * What lies over the canvas of a half at its edge at the gap: the round corners cut it off, and the
 * mark is drawn on it. Only these strips: ink anywhere else is drawn on its own surface.
 */
@Composable
private fun EdgeCovers(desk: SplitDesk, place: SplitPlace, axis: Orientation, isMarked: Boolean) {
    val half = place.half
    val stacked = axis == Orientation.Vertical
    for (last in Ends) {
        // where the gap is now: at the end of the half that stands first, at the start of the other one
        fun Modifier.atGap(along: Dp, across: Dp?): Modifier = layout { measurable, constraints ->
            val a = along.roundToPx()
            val b = across?.roundToPx() ?: if (stacked) constraints.maxWidth else constraints.maxHeight
            val placeable = measurable.measure(if (stacked) Constraints.fixed(b, a) else Constraints.fixed(a, b))
            layout(constraints.maxWidth, constraints.maxHeight) {
                val first = (half.lead.value < 0.5f) != (!stacked && layoutDirection == LayoutDirection.Rtl)
                val length = if (stacked) constraints.maxHeight else constraints.maxWidth
                val across0 = if (last) (if (stacked) constraints.maxWidth else constraints.maxHeight) - b else 0
                val along0 = if (first) length - a else 0
                if (stacked) placeable.place(across0, along0) else placeable.place(along0, across0)
            }
        }
        Box(Modifier.atGap(SplitDefaults.Corner, SplitDefaults.Corner).coversCanvas())
        if (isMarked) Box(Modifier.atGap(SplitDefaults.Corner + Mark.Reach, Mark.Width).coversCanvas())
        if (isMarked && last) Box(Modifier.atGap(Mark.Width, null).coversCanvas())
    }
    // While the halves change places one lies over the other, and one that is about to close fades.
    Box(
        Modifier.layout { measurable, constraints ->
            val covered = half.lead.value > 0f && half.lead.value < 1f || desk.fadeOf(place) > 0f
            val placeable = measurable.measure(constraints)
            layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(if (covered) 0 else FarAway, 0) }
        }.fillMaxSize().coversCanvas(),
    )
}

private val Ends = booleanArrayOf(false, true)

/** Farther (px) than any window reaches. */
private const val FarAway = 10_000

/**
 * The divider: a handle in the gap, dragged with a finger to resize or to an edge to close, tapped
 * for its menu and tapped twice for two equal halves. A wider grip around the handle makes it easy
 * to find; it lies over the inner edges of the pages, so it shares its input with them: the pen and
 * a scroll that start there reach the page. A pen opens the menu only where there is no page, in
 * the gap itself, and it never moves the divider.
 */
@Composable
private fun SplitDivider(
    desk: SplitDesk,
    axis: Orientation,
    fraction: Float,
    isInUse: Boolean,
    onSettle: (SplitSettle) -> Unit,
    onSwap: () -> Unit,
    handle: SplitHandle,
    stylus: StylusPresence,
) {
    val stacked = axis == Orientation.Vertical
    val rtl = !stacked && LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptics = rememberChromeHaptics()
    var touched by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val settle by rememberUpdatedState(onSettle)
    val resting by rememberUpdatedState(fraction)
    val asks by rememberUpdatedState(handle)

    val taps = remember { longArrayOf(0L) }
    val doubleTap = LocalViewConfiguration.current.doubleTapTimeoutMillis
    fun tapped(at: Long) {
        // Nobody waits for a second tap: when it comes it takes back what the first one opened.
        if (at - taps[0] < doubleTap) {
            taps[0] = 0L
            asks.onTaken()
            if (resting != HALVES) {
                haptics.tick()
                settle(SplitSettle.Snap(HALVES))
            }
        } else {
            taps[0] = at
            asks.onMenu(false)
        }
    }
    /** Whether [at] lies beside the handle and not somewhere else along the gap. */
    fun PointerInputScope.isAtHandle(at: Offset): Boolean {
        val away = if (stacked) at.x - size.width / 2f else at.y - size.height / 2f
        return abs(away) <= Divider.GrabAcross.toPx() / 2f
    }

    // The grip lies over the gap and shares its input with it: a finger is followed once.
    val taken = remember { Taken() }
    val input: suspend PointerInputScope.(mouse: Boolean) -> Unit = { mouse ->
        detectPull(
            axis,
            taken,
            accepts = { (it.type == PointerType.Touch && !stylus.isNear(it.uptimeMillis)) || (mouse && it.type == PointerType.Mouse) },
            onTouched = { touched = it },
            onTap = { at, time ->
                if (!mouse || isAtHandle(at)) {
                    stylus.takeFingers()
                    tapped(time)
                }
            },
            onBegin = {
                // The finger is the divider's now: what it began on the page below is taken back.
                stylus.takeFingers()
                asks.onTaken()
                desk.grab()
            },
            onPull = { step ->
                val before = desk.divider.value
                desk.pull(if (rtl) -step else step)
                val now = desk.divider.value
                when {
                    desk.settleAt(before) is SplitSettle.Snap && desk.settleAt(now) !is SplitSettle.Snap -> haptics.snap()
                    SplitDefaults.SNAPS.any { (before - it) * (now - it) < 0f || now == it && before != it } -> haptics.tick()
                }
            },
            onEnd = { released, speed ->
                val at = desk.divider.value
                desk.letGo(if (rtl) -speed else speed)
                settle(if (released) desk.settleAt(at) else SplitSettle.Snap(resting))
            },
        )
    }

    val lively = touched || focused
    val size = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()
    val along = animateDpAsState(if (lively) Divider.HeldHandle else Divider.Handle, size, label = "splitHandle")
    val across = animateDpAsState(if (lively) Divider.HeldHandleAcross else Divider.HandleAcross, size, label = "splitHandleAcross")
    val strength = animateFloatAsState(if (lively) 1f else 0.8f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "splitHandleAlpha")
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val inputMode = LocalInputModeManager.current

    // The gap between the halves, all of it (covers no canvas).
    if (isInUse) {
        Box(
            Modifier
                .atDivider(desk, axis)
                .then(if (stacked) Modifier.height(SplitDefaults.Gap).fillMaxWidth() else Modifier.width(SplitDefaults.Gap).fillMaxHeight())
                .pointerInput(desk, axis, rtl) { input(true) }
                .pointerInput(desk, axis) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        if (down.type != PointerType.Stylus || !isAtHandle(down.position)) return@awaitEachGesture
                        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation(PointerEventPass.Initial) }
                        if (up != null && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) tapped(up.uptimeMillis)
                    }
                },
        )
    }
    Box(
        Modifier
            .atDivider(desk, axis)
            .then(if (stacked) Modifier.size(Divider.GrabAcross, Divider.Grab) else Modifier.size(Divider.Grab, Divider.GrabAcross))
            .then(
                if (!isInUse) {
                    Modifier
                } else {
                    Modifier
                        .testTag(SPLIT_DIVIDER_TAG)
                        .onGloballyPositioned { asks.onPlaced(it.boundsInRoot()) }
                        .dividerSemantics(fraction, axis, rtl, onSwap, onMenu = { asks.onMenu(false) }) { settle(it) }
                        .onKeyEvent { event ->
                            if (event.key in OpeningKeys) {
                                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) asks.onMenu(true)
                                return@onKeyEvent true
                            }
                            val target = dividerKey(event.key, fraction, axis, rtl) ?: return@onKeyEvent false
                            if (event.type == KeyEventType.KeyDown) settle(SplitSettle.Snap(target))
                            true
                        }
                        .onFocusChanged { focused = it.isFocused }
                        .focusProperties { canFocus = inputMode.inputMode != InputMode.Touch }
                        .focusable()
                        .then(SharedInputElement)
                        .pointerInput(desk, axis, rtl) { input(false) }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .layout { measurable, _ ->
                    val a = along.value.roundToPx()
                    val b = across.value.roundToPx()
                    val placeable = measurable.measure(if (stacked) Constraints.fixed(b, a) else Constraints.fixed(a, b))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .coversCanvas()
                .clip(CircleShape)
                // there is no gap to hold while the halves pass each other
                .drawBehind { drawRect(color, alpha = strength.value * (1f - 5f * desk.crossing).coerceAtLeast(0f)) },
        )
    }
}

/** Where the divider rests between two equal halves. */
private const val HALVES = 0.5f

/** What opens the menu of the focused divider. */
private val OpeningKeys = setOf(Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter)

/** Whether a contact has the divider already. */
private class Taken(var isTaken: Boolean = false)

/** In the middle of the gap, wherever that is, over both halves; read while laying out. */
private fun Modifier.atDivider(desk: SplitDesk, axis: Orientation): Modifier = zIndex(2f).layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(constraints.maxWidth, constraints.maxHeight) {
        val centre = desk.centre
        if (axis == Orientation.Vertical) {
            placeable.place((constraints.maxWidth - placeable.width) / 2, (centre - placeable.height / 2f).roundToInt())
        } else {
            val x = if (layoutDirection == LayoutDirection.Rtl) constraints.maxWidth - centre else centre
            placeable.place((x - placeable.width / 2f).roundToInt(), (constraints.maxHeight - placeable.height) / 2)
        }
    }
}

/**
 * Follows contacts that [accepts] takes and that pull along [axis], one at a time ([taken]): once the
 * pull is past the touch slop comes [onBegin], then [onPull] with every step in px and [onEnd] with
 * whether it was let go (false = cancelled) and its speed. One that soon goes up where it came down is
 * [onTap]. [accepts] is asked on every step: a contact that turns out to be the hand of a pen ends its
 * pull without effect. Whoever is underneath sees every contact to its end, and nothing is consumed:
 * Compose would keep the rest of the gesture, the pen included, from a canvas one of whose contacts was
 * consumed. Runs in the initial pass, ahead of what lies underneath, so the step that starts the pull is
 * no longer input for the page.
 */
private suspend fun PointerInputScope.detectPull(
    axis: Orientation,
    taken: Taken,
    accepts: (PointerInputChange) -> Boolean,
    onTouched: (Boolean) -> Unit,
    onTap: (at: Offset, time: Long) -> Unit,
    onBegin: () -> Unit,
    onPull: (Float) -> Unit,
    onEnd: (released: Boolean, speed: Float) -> Unit,
) = awaitEachGesture {
    fun Offset.along() = if (axis == Orientation.Vertical) y else x
    fun Offset.across() = if (axis == Orientation.Vertical) x else y
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    if (taken.isTaken || !accepts(down)) return@awaitEachGesture
    val slop = viewConfiguration.touchSlop
    val speed = VelocityTracker()
    var place = Offset.Zero
    var pulling = false
    var released = false
    taken.isTaken = true
    onTouched(true)
    // Also when the divider goes away under the finger, or the window turns: nothing hangs on it any more.
    try {
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            if (!accepts(change)) break
            if (change.changedToUpIgnoreConsumed()) {
                released = !change.isConsumed
                if (released && !pulling && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) onTap(down.position, change.uptimeMillis)
                break
            }
            // The divider goes along with the finger: how far it went is the sum of its steps.
            place += change.positionChangeIgnoreConsumed()
            speed.addPosition(change.uptimeMillis, place)
            if (pulling) {
                onPull(change.positionChangeIgnoreConsumed().along())
            } else {
                if (place.getDistance() <= slop) continue
                if (abs(place.along()) < abs(place.across())) break
                pulling = true
                onBegin()
                onPull(place.along() - place.along().coerceIn(-slop, slop))
            }
        }
    } finally {
        taken.isTaken = false
        onTouched(false)
        if (pulling) onEnd(released, if (released) speed.calculateVelocity().let { Offset(it.x, it.y).along() } else 0f)
    }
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
 * Where [key] moves the focused divider: the arrows along the [axis] step through its resting
 * places, Home and End go to the outermost ones (in reading direction). At the last one an arrow
 * leaves it where it is: a key held too long closes no notebook. Null for keys the divider does not use.
 */
private fun dividerKey(key: Key, fraction: Float, axis: Orientation, rtl: Boolean): Float? {
    val before = if (axis == Orientation.Vertical) Key.DirectionUp else Key.DirectionLeft
    val behind = if (axis == Orientation.Vertical) Key.DirectionDown else Key.DirectionRight
    return when (key) {
        before -> splitStep(fraction, if (rtl) 1 else -1) ?: fraction
        behind -> splitStep(fraction, if (rtl) -1 else 1) ?: fraction
        Key.MoveHome -> SplitDefaults.SNAPS.first()
        Key.MoveEnd -> SplitDefaults.SNAPS.last()
        else -> null
    }
}

/**
 * What screen readers say about the divider and offer instead of dragging it. Left and right are the
 * sides of the screen, whatever the reading direction.
 */
@Composable
private fun Modifier.dividerSemantics(fraction: Float, axis: Orientation, rtl: Boolean, onSwap: () -> Unit, onMenu: () -> Unit, onSettle: (SplitSettle) -> Unit): Modifier {
    val stacked = axis == Orientation.Vertical
    val description = stringResource(R.string.editor_split_divider)
    val first = ((if (rtl) 1f - fraction else fraction) * 100).roundToInt()
    val stateText = stringResource(if (stacked) R.string.editor_split_state_stacked else R.string.editor_split_state, first, 100 - first)
    val larger = stringResource(if (stacked) R.string.editor_split_taller else R.string.editor_split_wider)
    val smaller = stringResource(if (stacked) R.string.editor_split_shorter else R.string.editor_split_narrower)
    val swap = stringResource(R.string.editor_split_swap)
    val menu = stringResource(R.string.editor_split_menu)
    val closeFirst = stringResource(if (stacked) R.string.editor_split_close_top else R.string.editor_split_close_left)
    val closeLast = stringResource(if (stacked) R.string.editor_split_close_bottom else R.string.editor_split_close_right)
    return semantics {
        contentDescription = description
        stateDescription = stateText
        onClick(menu) { onMenu(); true }
        customActions = buildList {
            fun offer(label: String, act: () -> Unit) = add(CustomAccessibilityAction(label) { act(); true })
            splitStep(fraction, if (rtl) -1 else 1)?.let { offer(larger) { onSettle(SplitSettle.Snap(it)) } }
            splitStep(fraction, if (rtl) 1 else -1)?.let { offer(smaller) { onSettle(SplitSettle.Snap(it)) } }
            offer(swap, onSwap)
            offer(closeFirst) { onSettle(if (rtl) SplitSettle.KeepFirst else SplitSettle.KeepSecond) }
            offer(closeLast) { onSettle(if (rtl) SplitSettle.KeepSecond else SplitSettle.KeepFirst) }
        }
    }
}

internal const val SPLIT_DIVIDER_TAG = "split-divider"

/**
 * What of the editor's [whole] padding reaches into [half]: at an edge of the window all of it, less
 * the farther the half is from there. Read while laying out, like the place of the half.
 */
internal class HalfPadding(private val desk: SplitDesk, private val half: SplitHalf, private val whole: PaddingValues) : PaddingValues {
    /** How far (px) the half ends above the bottom edge of the window. */
    fun below(): Int = max(0, desk.windowSize.height - desk.boundsOf(half).bottom)

    private fun rest(padding: Dp, away: Int): Dp = max(0f, padding.value - max(0, away) / desk.pxPerDp).dp

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        rest(whole.calculateLeftPadding(layoutDirection), desk.boundsOf(half).left)

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        rest(whole.calculateRightPadding(layoutDirection), desk.windowSize.width - desk.boundsOf(half).right)

    override fun calculateTopPadding(): Dp = rest(whole.calculateTopPadding(), desk.boundsOf(half).top)

    override fun calculateBottomPadding(): Dp =
        rest(whole.calculateBottomPadding(), desk.windowSize.height - desk.boundsOf(half).bottom)
}
