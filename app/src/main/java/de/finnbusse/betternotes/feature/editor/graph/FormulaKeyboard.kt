package de.finnbusse.betternotes.feature.editor.graph

import android.content.res.Configuration
import android.view.KeyCharacterMap
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.coversCanvas
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.FLOATS_FROM
import de.finnbusse.betternotes.feature.editor.chrome.floatingLayer
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics
import de.finnbusse.betternotes.feature.editor.chrome.rememberLastNonNull
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * How the keyboard of the system comes and goes on this device: whoever has seen it move gives what
 * they have seen, so that the two move alike.
 */
@Immutable
internal data class KeyboardCurve(val ms: Int, val easing: Easing) {
    companion object {
        /** As long as the system's keyboard has not been seen. */
        val UNSEEN = KeyboardCurve(285, CubicBezierEasing(.2f, 0f, 0f, 1f))
    }
}

/**
 * What the editor has to know of the formula keyboard: how much of the window it covers, whether a
 * finger lies on it, and that it takes the keys of a real keyboard. One per editor. Main thread only.
 *
 * @param computing where the engine is asked how the axes would fit
 */
@Stable
internal class FormulaKeyboardState(internal val computing: CoroutineContext = Dispatchers.Default) {
    internal val held = KeysHeld()
    internal val pull = PullShown()

    /** 0 below the edge of the window, 1 at its place. */
    internal val there = Animatable(0f)
    internal var isAway by mutableStateOf(true)

    /** So far the finger of the back gesture has pulled it down already, 0 to 1. */
    internal var back by mutableFloatStateOf(0f)
    private var coversBottom by mutableIntStateOf(0)
    private var coversRight by mutableIntStateOf(0)
    private var arrivedBottom by mutableIntStateOf(0)
    private var arrivedRight by mutableIntStateOf(0)

    /**
     * What it covers at the right edge from when it begins to come until it has gone. What stands beside it
     * there is laid out once when it comes and once when it is gone, and in between drawn along its [edge].
     */
    var beside by mutableIntStateOf(0)
        private set

    /** It has begun to come, and not to go again: the page sets off in the same frame, both ways. */
    var isUp by mutableStateOf(false)
        internal set

    /** What of it is drawn, and where; null as long as it is away. */
    private var drawn: Drawn? by mutableStateOf(null)

    /** With a real keyboard: he has touched the lines, so he wants the keys on the glass. */
    internal var wantsKeys by mutableStateOf(false)

    /** The chips have the keys of a real keyboard, he has gone there with Tab. */
    internal var isInChips by mutableStateOf(false)

    /** Counted up when a chip was pressed: it may be gone after that, and the writing goes on in the line. */
    internal var toLine by mutableIntStateOf(0)

    private var session: GraphSession? = null
    private var onDone: () -> Unit = {}
    private var onCancel: () -> Unit = {}

    /** The editor has been told that this one is at its end. Two fingers on "Fertig" are not two graphs. */
    internal var ended: GraphSession? by mutableStateOf(null)

    /**
     * What the keyboard covers of the window when it is at its place, at the lower edge or on a phone
     * lying down at the right one. It changes in one step, when the keyboard begins to come, to go or to
     * change its height: whoever makes room moves there in their own way. To be read in layout.
     */
    val covers: WindowInsets = insets({ coversRight }, { coversBottom })

    /**
     * The same for what stands at the edge it covers and only gets smaller: it says so when the
     * keyboard has got there, and when it goes at once. In between nothing has to be laid out, what is
     * under the [edge] is not seen.
     */
    val arrived: WindowInsets = insets({ arrivedRight }, { arrivedBottom })

    /**
     * How far the surface reaches into the window just now, px from the right and from the lower edge.
     * It moves with the keyboard, so it is only to be read while drawing.
     */
    val edge: Offset
        get() {
            val drawn = drawn ?: return Offset.Zero
            val reach = drawn.size * there.value - back * drawn.lean
            return if (drawn.isSide) Offset(reach.coerceAtLeast(0f), 0f) else Offset(0f, (reach - drawn.lift()).coerceAtLeast(0f))
        }

    private fun insets(right: () -> Int, bottom: () -> Int) = object : WindowInsets {
        override fun getLeft(density: Density, layoutDirection: LayoutDirection) = 0
        override fun getTop(density: Density) = 0
        override fun getRight(density: Density, layoutDirection: LayoutDirection) = right()
        override fun getBottom(density: Density) = bottom()
    }

    /** A finger lies on a key: nobody else takes hold of something then. */
    val isPressed: Boolean get() = held.isPressed

    internal fun covers(right: Int, bottom: Int, drawn: Drawn? = null) {
        coversRight = right
        coversBottom = bottom
        arrivedRight = min(arrivedRight, right)
        arrivedBottom = min(arrivedBottom, bottom)
        beside = if (drawn?.isSide == true) max(beside, right) else right
        this.drawn = drawn
    }

    /** Sees to it that [arrived] says the same as [covers] when the surface has got there. */
    internal suspend fun followArrival() = snapshotFlow {
        val edge = edge
        if (edge.x + NEARLY < coversRight || edge.y + NEARLY < coversBottom) null else coversRight to coversBottom
    }.collect { covers ->
        if (covers != null) {
            arrivedRight = covers.first
            arrivedBottom = covers.second
        }
    }

    internal fun serves(session: GraphSession?, onDone: () -> Unit, onCancel: () -> Unit) {
        this.session = session
        this.onDone = onDone
        this.onCancel = onCancel
        // it was let go, and when it is wanted back it can end once more
        if (session == null) ended = null
    }

    /** Back: one step inside the keyboard, or it goes. */
    internal fun goBack() {
        if (session?.back() == false) cancel()
    }

    /** "Abbrechen". What a finger still holds is not pulled any more: the graph can be brought back. */
    internal fun cancel() = end { open ->
        open.drop()
        onCancel()
    }

    /** The graph has nothing wrong in it and is to be written. */
    internal fun done() = end { onDone() }

    private inline fun end(tell: (GraphSession) -> Unit) {
        val open = session?.takeIf { it !== ended } ?: return
        ended = open
        tell(open)
    }

    /** "Fertig" of a real keyboard and of the row that stands there with it. With a mistake it leads there. */
    internal fun finish(): Boolean {
        val open = session ?: return false
        return (!open.isHeld && open.finish()).also { if (it) done() }
    }

    /**
     * A key of a real keyboard; to be asked before all shortcuts of the editor. True when it was
     * meant for the formula. Combinations with Ctrl are left to the editor.
     */
    fun onKey(event: KeyEvent): Boolean {
        val session = session ?: return false
        if (event.type != KeyEventType.KeyDown || event.isMetaPressed) return false
        // the key for the third sign of a key counts as Ctrl and Alt on some keyboards
        if (event.isCtrlPressed && !event.isAltPressed) return false
        // a key that is held ends nothing: it may have been pressed for something else
        val isAnew = event.nativeKeyEvent.repeatCount == 0
        if (event.key == Key.Escape) {
            if (isAnew) goBack()
            return true
        }
        // Tab goes on to the chips by itself, and there Enter is a tap
        if (event.key == Key.Tab || isInChips && event.key in CHIP_KEYS) return false
        val char = charOf(event)
        // whatever writes nothing here belongs to the system or to the editor: Back, the volume, Page up
        if (char == null && event.key !in OWN_KEYS) return false
        // while a finger holds something no key answers
        if (session.isHeld) return true
        when (event.key) {
            Key.Enter, Key.NumPadEnter -> if (isAnew) finish()
            Key.Backspace -> if (isAnew) session.type(GraphKey.DELETE) else session.goOnDeleting()
            Key.Delete -> if (isAnew) session.deleteNext() else session.goOnDeleting()
            Key.DirectionLeft -> session.moveCursor(-1)
            Key.DirectionRight -> session.moveCursor(1)
            Key.MoveHome -> session.moveCursor(-Int.MAX_VALUE)
            Key.MoveEnd -> session.moveCursor(Int.MAX_VALUE)
            Key.DirectionUp -> if (event.isAltPressed) session.count(1) else session.selectNext(-1)
            Key.DirectionDown -> if (event.isAltPressed) session.count(-1) else session.selectNext(1)
            else -> session.type(char!!)
        }
        wantsKeys = false
        return true
    }

    /** What the key writes, null for one that writes nothing. */
    private fun charOf(event: KeyEvent): Char? {
        // an accent that waits for its letter: here ^ is a sign of its own
        val char = (event.utf16CodePoint and KeyCharacterMap.COMBINING_ACCENT_MASK).toChar()
        return if (char == CIRCUMFLEX) '^' else char.takeIf { it >= ' ' && it != DELETED }
    }

    private companion object {
        const val CIRCUMFLEX = 'ˆ'
        const val DELETED = '\u007F'
        val OWN_KEYS = setOf(
            Key.Enter, Key.NumPadEnter, Key.Backspace, Key.Delete, Key.MoveHome, Key.MoveEnd,
            Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
        )
        val CHIP_KEYS = setOf(Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)
    }
}

/** The surface of the keyboard: its [size] in px in the direction it comes from, how much lower than its place it is drawn, and how far it leans with a back gesture. */
@Immutable
internal class Drawn(val isSide: Boolean, val size: Int, val lean: Float, val lift: () -> Float)

@Composable
internal fun rememberFormulaKeyboardState(): FormulaKeyboardState = remember { FormulaKeyboardState() }

/** A keyboard with letters is connected and open. */
@Composable
internal fun hasRealKeyboard(): Boolean = LocalConfiguration.current.let {
    it.keyboard == Configuration.KEYBOARD_QWERTY && it.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
}

/**
 * The formula keyboard: it stands where the keyboard of the system stands and is as large, with the
 * lines of [session] in it. It is there as long as there is a session, comes from the lower edge and
 * goes there; on a phone lying down it is the right one.
 *
 * It fills the window, but only takes the touches on its own surface. Everything in it is measured once
 * for its place. Coming, going and gliding are translations.
 *
 * @param onDone the graph is to be written: the session has nothing wrong in it
 * @param onCancel "Abbrechen", or Back when there is no step left inside
 * @param pen where the pen is, asked at every touch
 * @param rejectsPalms the setting of the app, asked at every touch
 * @param takesBack false while something lies above it that goes first
 * @param inset height of the bar of the system at the lower edge; the keyboard stands under it too
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FormulaKeyboard(
    session: GraphSession?,
    onDone: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    state: FormulaKeyboardState = rememberFormulaKeyboardState(),
    curve: KeyboardCurve = KeyboardCurve.UNSEEN,
    pen: () -> PenNear = { PenNear.AWAY },
    rejectsPalms: () -> Boolean = { true },
    takesBack: Boolean = true,
    inset: Dp = with(LocalDensity.current) { WindowInsets.navigationBars.getBottom(this).toDp() },
    hasRealKeyboard: Boolean = hasRealKeyboard(),
) {
    SideEffect { state.serves(session, onDone, onCancel) }
    val shown = rememberLastNonNull(session)
    val scope = rememberCoroutineScope()
    PredictiveBackHandler(session != null && takesBack) { gesture ->
        try {
            gesture.collect { event ->
                // it only leans down when it would go; a step inside has nothing to show before
                state.back = if (session == null || session.hasStepBack) 0f else event.progress
            }
            state.goBack()
            if (state.back > 0f) scope.launch { Animatable(state.back).animateTo(0f, tween(curve.ms, easing = curve.easing)) { state.back = value } }
        } catch (stopped: CancellationException) {
            state.back = 0f
            throw stopped
        }
    }
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val imeGoal = WindowInsets.imeAnimationTarget
    // the system's keyboard lies over this one, whichever of them is larger: then only that one is seen
    val isUnder by remember(ime, imeGoal, density) { derivedStateOf { imeGoal.getBottom(density).let { it > 0 && ime.getBottom(density) >= it } } }
    LaunchedEffect(session != null) {
        if (session != null) state.isAway = false
        val to = if (session != null) 1f else 0f
        // the system's keyboard makes place for it: it stands there already and is uncovered
        if (session != null && ime.getBottom(density) > 0) state.there.snapTo(to)
        // interrupted it turns round where it is, and has only that much of the way
        val way = abs(to - state.there.value)
        state.there.animateTo(to, tween((curve.ms * way).roundToInt(), easing = curve.easing)) { state.isUp = session != null }
        // also when there was no way to go
        state.isUp = session != null
        if (session == null) state.isAway = true
    }
    if (shown == null || session == null && state.isAway || isUnder) {
        SideEffect { state.covers(0, 0) }
        return
    }
    LaunchedEffect(shown) { state.wantsKeys = false }
    LaunchedEffect(state) {
        // an editor that lets it stay can be told again, a second finger cannot tell it twice
        snapshotFlow { state.ended }.collectLatest { if (it != null) { delay(ENDED_MS); state.ended = null } }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val typeScale = LocalDensity.current.fontScale
        val hasKeys = !hasRealKeyboard || state.wantsKeys
        val form = remember(maxWidth, maxHeight, inset, typeScale, hasKeys) { KeyboardForm(maxWidth, maxHeight, inset, typeScale, hasKeys) }
        // while it goes nothing in it means anything any more
        key(shown) { Panel(shown, form, state, isLeaving = session == null, pen, rejectsPalms, constraints.maxHeight) }
    }
}

/**
 * What moves when the height of the keyboard changes: it stands at once where it will stand, and is
 * drawn [value] px lower than that.
 *
 * @property carriesKeys keys that come rise with the edge. A line more or less never moves a key
 */
private class Lift(val height: Int, val hasKeys: Boolean, val window: Pair<Dp, Dp>, from: Float, val carriesKeys: Boolean) {
    val value = Animatable(from)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Panel(
    session: GraphSession, form: KeyboardForm, state: FormulaKeyboardState, isLeaving: Boolean,
    pen: () -> PenNear, rejectsPalms: () -> Boolean, windowHeight: Int,
) {
    val density = LocalDensity.current
    val haptics = rememberChromeHaptics()
    val rows = session.rows
    val lines = rows.size
    val height = with(density) { form.heightInWindow(lines).roundToPx() }
    val isSide = form.shape == KeyboardShape.SIDE
    val surface = with(density) { form.surface.roundToPx() }
    val last = remember { arrayOfNulls<Lift>(1) }
    val window = form.width to form.height
    val lift = remember(height, form.hasKeys, window) {
        val before = last[0]?.takeIf { it.window == window }
        // it keeps its upper edge for the first frame; after the window has changed it is there at once
        val from = if (before == null) 0f else Snapshot.withoutReadObservation { before.value.value } + height - before.height
        val carries = before != null && (before.hasKeys != form.hasKeys || before.carriesKeys && before.value.isRunning)
        Lift(height, form.hasKeys, window, from, carries).also { last[0] = it }
    }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(lift) { lift.value.animateTo(0f, spatial) }

    val far = with(density) { Lean.toPx() }
    val drawn = remember(lift, isSide, surface, far) { Drawn(isSide, if (isSide) surface else height, far) { lift.value.value } }
    SideEffect { state.covers(right = if (isSide && !isLeaving) surface else 0, bottom = if (isSide || isLeaving) 0 else height, drawn) }
    LaunchedEffect(state) { state.followArrival() }
    val slide = {
        val away = 1f - state.there.value
        val lean = state.back * far
        if (isSide) Offset(away * surface + lean, 0f) else Offset(0f, away * height + lean)
    }
    val slideKeys = { if (lift.carriesKeys) slide() + Offset(0f, lift.value.value) else slide() }

    LaunchedEffect(session) {
        // a name that is typed letter by letter is read when nothing more comes
        snapshotFlow { session.current.typed?.takeIf { it.isNaming } }.collectLatest {
            if (it == null) return@collectLatest
            delay(GraphSession.NAME_RESTS_MS)
            session.settle()
        }
    }
    val rested = remember(session) { mutableStateOf(false) }
    LaunchedEffect(session) {
        snapshotFlow { session.fitQuestion to session.current.state }.collectLatest { (question, _) ->
            rested.value = false
            delay(RESTS_MS)
            rested.value = true
            if (question != null) session.answered(withContext(state.computing) { session.answerTo(question) })
        }
    }
    val pale by remember(session) {
        derivedStateOf {
            // it stands there as soon as what is there draws something
            session.nextLetter.takeIf { !session.typesUnits && session.typesValueOf == null && session.lines.all { it !is GraphLine.Function || it.isDrawn } }
        }
    }
    val title = stringResource(R.string.graph_keyboard)
    val finish = { if (state.finish()) haptics.confirm() }
    Box(
        Modifier
            .absoluteOffset { IntOffset(0, windowHeight - height) }
            .size(form.width, with(density) { height.toDp() })
            .semantics {
                paneTitle = title
                isTraversalGroup = true
            },
    ) {
        Ground(form, isSide, height, slide = { slide() + Offset(0f, lift.value.value) })
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationX = slide().x
            translationY = slide().y + lift.value.value
        }) {
            key(form.copy(hasKeys = true)) {
                FormulaLines(
                    session, form, rows, pale.takeIf { form.showsNext(lines) }, state.held, state.pull, haptics,
                    asksForFocus = { state.toLine },
                    answers = !isLeaving, pen = pen, rejectsPalms = rejectsPalms,
                    onTouched = { state.wantsKeys = true },
                )
            }
        }
        FormulaSlot(
            session, form, lines, isRested = { rested.value }, haptics, state::cancel, finish,
            Modifier
                .graphicsLayer {
                    val by = slideKeys()
                    translationX = by.x
                    translationY = by.y
                }
                .onFocusChanged { state.isInChips = it.hasFocus },
            pen = pen, rejectsPalms = rejectsPalms,
            onPressed = { state.toLine++ },
        )
        if (form.hasKeys) {
            FormulaKeys(session, form, lines, state.held, haptics, state::done, state::cancel, answers = !isLeaving, pen = pen, rejectsPalms = rejectsPalms, shift = slideKeys)
            LetterChoice(form, lines, state.held)
        }
        PullPill(session, form, state.pull)
        if (isLeaving) Spacer(Modifier.fillMaxSize().takesAll())
    }
}

/** Nothing below it gets the touch. */
private fun Modifier.takesAll() = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
}

/** The surface of the keyboard. It goes on below the edge of the window, so no gap opens when it swings. */
@Composable
private fun Ground(form: KeyboardForm, isSide: Boolean, height: Int, slide: () -> Offset) {
    val isDark = BnTheme.isDark
    val edge = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) .7f else .55f)
    val ground = BnTheme.keyboard
    val shape = RoundedCornerShape(Corner)
    Spacer(
        Modifier
            .absoluteOffset(form.width - form.surface)
            .size(form.surface, with(LocalDensity.current) { height.toDp() })
            .coversCanvas(ShadowReach)
            .takesAll()
            .layout { measurable, constraints ->
                val more = Below.roundToPx()
                val large = measurable.measure(Constraints.fixed(constraints.maxWidth + if (isSide) more else 0, constraints.maxHeight + if (isSide) 0 else more))
                layout(constraints.maxWidth, constraints.maxHeight) { large.place(0, 0) }
            }
            .graphicsLayer {
                translationX = slide().x
                translationY = slide().y
            }
            .dropShadow(shape, Shadow(radius = 17.dp, color = Color.Black.copy(alpha = if (isDark) .16f else .08f), offset = if (isSide) DpOffset((-4).dp, 0.dp) else DpOffset(0.dp, (-4).dp)))
            .drawBehind { surface(ground, edge, Corner) },
    )
}

/**
 * What a finger pulls in a line, over the finger where it does not cover it. Within one pull it only gets
 * wider, so it does not twitch between "0,9" and "1".
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PullPill(session: GraphSession, form: KeyboardForm, pull: PullShown) {
    val type = rememberFormulaType(FormulaType.SMALL)
    val density = LocalDensity.current
    val ink = MaterialTheme.colorScheme.onSurface
    val set = remember(session, type) {
        var last: SetFormula? = null
        derivedStateOf {
            session.pulled?.let { grip ->
                val slider = grip.letter?.let { letter -> session.sliders.firstOrNull { it.letter == letter } }
                val formula = Formula.of(slider?.value?.term ?: grip.line.typed!!.text(grip.signs))
                last = SetFormula(type, with(density) { PillType.toPx() }, slider?.let { Lead.Value(it.letter) } ?: Lead.None, formula, session.decimal, cursor = false, lift = true)
            }
            last
        }
    }
    val seen = remember { Animatable(0f) }
    val size = remember { Animatable(FLOATS_FROM) }
    val widest = remember { mutableIntStateOf(0) }
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val comes = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val goes = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(session) {
        snapshotFlow { session.pulled != null }.collectLatest { isPulled ->
            if (isPulled) {
                launch { seen.animateTo(1f, comes) }
                launch { size.animateTo(1f, spatial) }
                // it is measured from here on, and grows with what it says
                var most = 0
                snapshotFlow { set.value?.width ?: 0f }.collect {
                    most = max(most, it.roundToInt())
                    widest.intValue = most
                }
            } else {
                launch { seen.animateTo(0f, goes) }
                size.animateTo(FLOATS_FROM, goes)
            }
        }
    }
    val isThere by remember(session) { derivedStateOf { session.pulled != null || seen.value > 0f } }
    Box(
        Modifier
            .clearAndSetSemantics { }
            .layout { measurable, _ ->
                val wide = max(PillLeast.roundToPx(), max(widest.intValue, set.value?.width?.roundToInt() ?: 0) + (PillInside * 2).roundToPx())
                val pill = measurable.measure(Constraints.fixed(wide, PillHeight.roundToPx()))
                layout(0, 0) {
                    val edge = 12.dp.roundToPx()
                    if (!isThere) {
                        // it is only ready then, out of the window: over the page it would take what finger and pen do there
                        pill.place(0, form.height.roundToPx())
                    } else if (form.shape == KeyboardShape.SIDE) {
                        // above it there is nothing: beside it, at the height of the lines
                        pill.place((form.width - form.surface).roundToPx() - PillGap.roundToPx() - wide, edge)
                    } else {
                        val most = max(edge, form.width.roundToPx() - edge - wide)
                        pill.place((pull.x - wide / 2f).roundToInt().coerceIn(edge, most), -PillGap.roundToPx() - pill.height)
                    }
                }
            }
            .floatingLayer({ TransformOrigin(.5f, 1f) }, { seen.value.coerceIn(0f, 1f) }, { size.value }),
    ) {
        BnFloatingSurface(Modifier.fillMaxSize(), CircleShape) {
            Spacer(
                Modifier.fillMaxSize().drawBehind {
                    val formula = set.value ?: return@drawBehind
                    formula.draw(this, (this.size.width - formula.width) / 2, PillBase.toPx(), ink)
                },
            )
        }
    }
}

private val Corner = 28.dp

/** The keyboard follows the back gesture by no more than this. */
private val Lean = 24.dp

/** So far the surface goes on where nobody sees it. */
private val Below = 240.dp
private val ShadowReach = 24.dp

private val PillHeight = 44.dp
private val PillLeast = 64.dp
private val PillInside = 16.dp
private val PillGap = 8.dp
private val PillType = 18.dp
private val PillBase = 27.2f.dp
private const val ENDED_MS = 1000L

/** So close to its place it is there. */
private const val NEARLY = .5f
