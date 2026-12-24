package de.finnbusse.betternotes.core.ui

import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider

// The movements the whole app shares; which change uses which is in docs/DESIGN.md, "Motion".

/** How far a deeper level comes from the side. */
private val StepShift = 24.dp

/**
 * A place that shows one thing after another. The old and the new are never seen at the same time:
 * the old is gone after a third of the fade, only then does the new come in. [depth] says where a
 * state lies: a deeper one comes from the end and goes back there, one of the same depth fades on
 * its place. [sized]: the place takes the size of what it shows (popovers, pills).
 *
 * Everything that moves is read while drawing; [content] is composed once per state.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <S> StepContent(
    state: S,
    modifier: Modifier = Modifier,
    depth: (S) -> Int = { 0 },
    contentKey: (S) -> Any? = { it },
    sized: Boolean = false,
    content: @Composable (S) -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val spatial = if (sized) motion.fastSpatialSpec<Float>() else motion.defaultSpatialSpec()
    val effects = if (sized) motion.fastEffectsSpec<Float>() else motion.defaultEffectsSpec()
    val resize = motion.fastSpatialSpec<IntSize>()
    val steps = updateTransition(state, label = "step")
    val layers = remember(sized) { Layers { if (sized) SizeTransform { _, _ -> resize } else null } }
    layers.raise(contentKey(state))
    steps.AnimatedContent(
        modifier = modifier,
        contentAlignment = Alignment.TopStart,
        contentKey = contentKey,
        transitionSpec = { layers.of(contentKey(targetState)) },
    ) { mine ->
        // How far from its place (a spring that may swing), and how gone: -1 not yet, 0 here, 1 no more.
        val away = transition.animateFloat({ spatial }, label = "away") { if (it == EnterExitState.Visible) 0f else 1f }
        val gone = transition.animateFloat({ effects }, label = "gone") {
            when (it) {
                EnterExitState.PreEnter -> -1f
                EnterExitState.Visible -> 0f
                EnterExitState.PostExit -> 1f
            }
        }
        val side = remember { intArrayOf(0) }
        val other = if (contentKey(mine) == contentKey(steps.targetState)) steps.currentState else steps.targetState
        if (contentKey(other) != contentKey(mine)) {
            val lies = (depth(mine) - depth(other)).coerceIn(-1, 1)
            side[0] = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -lies else lies
        }
        Box(
            Modifier.untouched(transition.targetState == EnterExitState.PostExit).graphicsLayer {
                val g = gone.value
                alpha = (if (g < 0f) (0.75f + g) / 0.75f else 1f - g / 0.35f).coerceIn(0f, 1f)
                translationX = side[0] * away.value * StepShift.toPx()
            },
        ) { content(mine) }
    }
}

/**
 * How the states of a [StepContent] lie on top of each other: what was asked for last is the
 * uppermost and gets the touches, also when it comes back before it was gone.
 */
private class Layers(private val size: () -> SizeTransform?) {
    private val transforms = HashMap<Any?, ContentTransform>()
    private var top: ContentTransform? = null
    private var asked = 0f

    fun of(key: Any?): ContentTransform = transforms.getOrPut(key) {
        ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = size())
    }

    fun raise(key: Any?) {
        val next = of(key)
        if (next !== top) {
            top = next
            next.targetContentZIndex = ++asked
        }
    }
}

/** What is [leaving] is no longer there for a finger, even where nothing new has taken its place. */
private fun Modifier.untouched(leaving: Boolean): Modifier = if (!leaving) {
    this
} else {
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

/** How everything in a list moves: it glides to its new place, comes in softly and is gone quickly. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LazyGridItemScope.moving(modifier: Modifier = Modifier): Modifier {
    val motion = MaterialTheme.motionScheme
    return modifier.animateItem(motion.defaultEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec())
}

/** The same in a row or column. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LazyItemScope.moving(modifier: Modifier = Modifier): Modifier {
    val motion = MaterialTheme.motionScheme
    return modifier.animateItem(motion.defaultEffectsSpec(), motion.defaultSpatialSpec(), motion.fastEffectsSpec())
}

/** What a sheet knows of the [SheetHost] around it. */
@Stable
class SheetLeave internal constructor() {
    /** Whoever opened the sheet has closed it; it is only still sliding out. */
    var leaving by mutableStateOf(false)
        internal set
    internal var sheets = 0
    internal var gone: () -> Unit = {}
}

val LocalSheetLeave = staticCompositionLocalOf<SheetLeave?> { null }

/**
 * Shows [content] for [open], and when [open] becomes null keeps it until the sheet in it has slid
 * out. Dialogs and anything else without a [rememberLeavingSheetState] go at once. Nobody waits
 * for it: what was chosen has already happened, and a leaving sheet lets touches through.
 */
@Composable
fun <T : Any> SheetHost(open: T?, content: @Composable (T) -> Unit) {
    val leave = remember { SheetLeave() }
    var last by remember { mutableStateOf(open) }
    if (open != null && last != open) last = open
    SideEffect {
        leave.gone = { last = null }
        if (open == null && last != null && leave.sheets == 0) last = null
        leave.leaving = open == null && last != null
    }
    val shown = open ?: last ?: return
    CompositionLocalProvider(LocalSheetLeave provides leave) { content(shown) }
}

/** State of a bottom sheet that slides out by itself once its [SheetHost] has nothing open any more. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberLeavingSheetState(dismissible: Boolean = true): SheetState {
    val leave = LocalSheetLeave.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { dismissible || leave?.leaving == true })
    if (leave != null) {
        DisposableEffect(leave) {
            leave.sheets++
            onDispose { leave.sheets-- }
        }
        LaunchedEffect(leave.leaving) {
            if (leave.leaving) {
                try { state.hide() } finally { if (leave.leaving) leave.gone() }
            }
        }
    }
    return state
}

/** Put this into the sheet: while it leaves, its window takes no touches and nobody waits for it. */
@Composable
fun LeavingSheetLetsTouchesThrough() {
    val leave = LocalSheetLeave.current ?: return
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    val leaving = leave.leaving
    LaunchedEffect(window, leaving) {
        if (leaving) window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) else window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }
}
