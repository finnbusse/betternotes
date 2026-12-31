package de.finnbusse.betternotes.feature.news

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.LeavingSheetLetsTouchesThrough
import de.finnbusse.betternotes.core.ui.LocalSheetLeave
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.heldSheet
import de.finnbusse.betternotes.core.ui.rememberLeavingSheetState
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.news.tryout.FeatureStage
import kotlin.math.absoluteValue
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** One [feature] of [version], as the window shows it. */
internal class NewsStep(val version: Version, val feature: Feature)

internal fun Release.steps(): List<NewsStep> = features.map { NewsStep(version, it) }

/** What the window looks like. It follows from the room there is, not from the device. */
internal enum class NewsForm(
    /** The part of the window that belongs to the stage. */
    val share: Float,
) {
    /** A sheet almost as high as the screen, the stage above the words. */
    SHEET(.465f),

    /** A window in the middle with the stage beside the words, … */
    LYING(.56f),

    /** … or above them, where there is no room beside them. */
    UPRIGHT(.465f);

    /** How large the window is in [room]. Larger letters get a larger window as long as there is room for it. */
    fun window(room: DpSize, fontScale: Float): DpSize {
        val larger = fontScale.coerceIn(1f, 1.3f)
        val margin = if (room.height < 480.dp) 16.dp else 32.dp
        val size = when (this) {
            SHEET -> return room
            LYING -> DpSize(920.dp * larger.coerceAtMost(1.15f), 480.dp * larger)
            UPRIGHT -> DpSize(560.dp, 660.dp * larger)
        }
        return DpSize(size.width.coerceAtMost(room.width - margin * 2), size.height.coerceAtMost(room.height - margin * 2))
    }

    /** About how large the stage is in it. */
    fun stage(room: DpSize, fontScale: Float): DpSize = window(room, fontScale).let {
        if (this == LYING) DpSize(it.width * share, it.height) else DpSize(it.width, it.height * share)
    }

    companion object {
        fun of(room: DpSize): NewsForm = of(room.width, room.height)

        fun of(width: Dp, height: Dp): NewsForm = when {
            width < 600.dp -> SHEET
            width >= 1000.dp || height < 680.dp -> LYING
            else -> UPRIGHT
        }
    }
}

/** The room there is for the window. */
@Composable
internal fun newsRoom(): DpSize = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.let { DpSize(it.width.toDp(), it.height.toDp()) } }

/** Where one is in the [steps]; the same in the sheet and in the window, so that turning the device keeps it. */
@Stable
private class NewsWalk(val steps: List<NewsStep>, val pager: PagerState, val backstage: Backstage) {
    /** The step that was asked for: the stage and the buttons do not wait until the words have arrived. */
    private var asked by mutableStateOf<Int?>(null)

    val at: Int get() = (asked ?: pager.currentPage).coerceIn(steps.indices)
    val step: NewsStep get() = steps[at]
    val isLast: Boolean get() = at == steps.lastIndex

    suspend fun go(to: Int) {
        if (to !in steps.indices) return
        asked = to
        try {
            pager.animateScrollToPage(to)
        } finally {
            if (asked == to) asked = null
        }
    }
}

/**
 * Shows [steps], one at a time, beginning with the [first]; nothing while there are none. One goes on
 * with the button or by swiping.
 *
 * @param onAll after an update: the way to everything that is new. The steps can then be skipped
 * @param backstage where the film of the first step may have been painted before
 * @param onGo closes the window and then takes the way of a feature
 */
@Composable
internal fun NewsWindow(
    steps: List<NewsStep>, first: Int = 0, onAll: (() -> Unit)? = null, backstage: Backstage = remember { Backstage() }, onGo: (Way) -> Unit, onClose: () -> Unit,
) {
    val room = newsRoom()
    val form = NewsForm.of(room)
    val walk = if (steps.isEmpty()) null else key(steps) {
        val pager = rememberPagerState(first) { steps.size }
        remember(pager) { NewsWalk(steps, pager, backstage) }
    }
    DisposableEffect(walk) { onDispose { if (walk != null) backstage.clear() } }
    SheetHost(walk?.takeIf { form == NewsForm.SHEET }) { NewsSheet(it, onAll, onGo, onClose) }
    if (walk != null && form != NewsForm.SHEET) {
        Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
            val lying = form == NewsForm.LYING
            val size = form.window(room, LocalDensity.current.fontScale)
            Surface(
                Modifier.size(size),
                shape = RoundedCornerShape(28.dp),
                color = BnTheme.pane,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                if (lying) {
                    Row(Modifier.walked(walk)) {
                        NewsStage(walk, onClose, Modifier.weight(form.share).fillMaxHeight())
                        NewsWords(walk, onAll, onGo, onClose, stacked = size.height >= StackedFrom, Modifier.weight(1f - form.share).padding(top = 24.dp, bottom = 20.dp))
                    }
                } else {
                    Column(Modifier.walked(walk)) {
                        NewsStage(walk, onClose, Modifier.weight(form.share).fillMaxWidth())
                        NewsWords(walk, onAll, onGo, onClose, stacked = true, Modifier.weight(1f - form.share).padding(top = 20.dp, bottom = 20.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewsSheet(walk: NewsWalk, onAll: (() -> Unit)?, onGo: (Way) -> Unit, onClose: () -> Unit) {
    val leave = LocalSheetLeave.current
    ModalBottomSheet(
        onDismissRequest = { if (leave?.leaving != true) onClose() },
        modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(top = 8.dp).heldSheet(),
        sheetState = rememberLeavingSheetState(onLeave = onClose),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = BnTheme.pane,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        LeavingSheetLetsTouchesThrough()
        Column(Modifier.fillMaxHeight().walked(walk)) {
            NewsStage(walk, onClose, Modifier.weight(NewsForm.SHEET.share).fillMaxWidth())
            NewsWords(walk, onAll, onGo, onClose, stacked = true, Modifier.weight(1f - NewsForm.SHEET.share).padding(top = 20.dp).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 16.dp))
        }
    }
}

/** What belongs to the whole window: its name for TalkBack, the arrow keys, and a tick for every step. */
@Composable
private fun Modifier.walked(walk: NewsWalk): Modifier {
    val scope = rememberCoroutineScope()
    val haptics by rememberUpdatedState(rememberHaptics())
    val focus = remember { FocusRequester() }
    val title = stringResource(R.string.news_title)
    LaunchedEffect(walk) {
        focus.requestFocus()
        snapshotFlow { walk.at }.drop(1).collect { haptics.tick() }
    }
    return this
        .fillMaxSize()
        .semantics { paneTitle = title }
        .onKeyEvent { event ->
            val by = when (event.key) {
                Key.DirectionRight -> 1
                Key.DirectionLeft -> -1
                else -> return@onKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown) scope.launch { walk.go(walk.at + by) }
            true
        }
        .focusRequester(focus)
        .focusable()
}

/** The film of the step or what one tries in its place, up to the edges, and the way out on top of it. A swipe on it goes on like one on the words. */
@Composable
private fun NewsStage(walk: NewsWalk, onClose: () -> Unit, modifier: Modifier) = Box(
    modifier
        .background(BnTheme.card)
        .scrollable(walk.pager, Orientation.Horizontal, reverseDirection = true, flingBehavior = PagerDefaults.flingBehavior(walk.pager)),
) {
    // One place for all steps: it goes from picture to picture by itself.
    FeatureStage(walk.step.feature, Modifier.fillMaxSize(), ahead = walk.steps.getOrNull(walk.at + 1)?.feature, backstage = walk.backstage)
    Surface(
        onClick = onClose,
        modifier = Modifier.padding(16.dp).size(48.dp),
        shape = CircleShape,
        color = BnTheme.pane,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(contentAlignment = Alignment.Center) { BnIcon(R.drawable.ms_close, stringResource(R.string.action_close), Modifier.size(22.dp)) }
    }
}

/** Which version, which step, the words of the step and the way on. */
@Composable
private fun NewsWords(walk: NewsWalk, onAll: (() -> Unit)?, onGo: (Way) -> Unit, onClose: () -> Unit, stacked: Boolean, modifier: Modifier) = Column(modifier) {
    Row(Modifier.fillMaxWidth().padding(horizontal = WordsPadding), verticalAlignment = Alignment.CenterVertically) {
        StepContent(walk.step.version, Modifier.weight(1f)) { version ->
            Text(
                stringResource(R.string.news_new_in, version.toString()),
                Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)).padding(horizontal = 11.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        if (walk.steps.size > 1) Dots(walk)
    }
    Spacer(Modifier.height(16.dp - DotsAbove))
    HorizontalPager(walk.pager, Modifier.fillMaxWidth().weight(1f), beyondViewportPageCount = 1, verticalAlignment = Alignment.Top) { page ->
        Column(
            Modifier
                .fillMaxSize()
                // On its way the one is gone before the other is there.
                .graphicsLayer { alpha = 1f - (walk.pager.getOffsetDistanceInPages(page).absoluteValue * 2f).coerceIn(0f, 1f) }
                .fadingScroll()
                .padding(horizontal = WordsPadding)
                .padding(top = DotsAbove, bottom = FadeAbove),
        ) {
            val feature = walk.steps[page].feature
            Text(stringResource(feature.name), Modifier.semantics { heading() }, style = BnTheme.type.headlineSerif, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(10.dp))
            WithSigns(stringResource(feature.text), MaterialTheme.typography.bodyLarge, MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val scope = rememberCoroutineScope()
    val isLast = walk.isLast
    val next = ButtonOf(if (isLast) R.string.action_done else R.string.news_next) { if (isLast) onClose() else scope.launch { walk.go(walk.at + 1) } }
    val aside = onAll?.let { all -> ButtonOf(if (isLast) R.string.news_all else R.string.news_skip) { if (isLast) all() else onClose() } }
    // Where a feature has a way of its own that is the one filled button, and the quiet one leads on: to skip the rest there is the cross.
    val way = walk.step.feature.way
    val first = if (way == null) next else ButtonOf(way.word) { onGo(way) }
    val second = if (way == null) aside else if (isLast && aside != null) aside else next
    val main = @Composable { button: Modifier ->
        Button(first.act, ButtonDefaults.shapes(), button) { Text(stringResource(first.word), style = MaterialTheme.typography.titleSmall) }
    }
    val quiet = if (second == null) null else @Composable { button: Modifier ->
        OutlinedButton(second.act, ButtonDefaults.shapes(), button, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Text(stringResource(second.word), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        }
    }
    if (stacked) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            main(Modifier.fillMaxWidth().heightIn(min = 52.dp))
            quiet?.invoke(Modifier.fillMaxWidth().heightIn(min = 52.dp))
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(horizontal = WordsPadding), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            quiet?.invoke(Modifier.heightIn(min = 48.dp))
            main(Modifier.heightIn(min = 48.dp))
        }
    }
}

/** What stands on a button and what it does. */
private class ButtonOf(@param:StringRes val word: Int, val act: () -> Unit)

/** One dot for every step; the one that is there is longer, and the others make room for it. */
@Composable
private fun Dots(walk: NewsWalk) {
    val spoken = stringResource(R.string.news_step, walk.at + 1, walk.steps.size)
    val here = MaterialTheme.colorScheme.onSurface
    val other = MaterialTheme.colorScheme.outline
    val count = walk.steps.size
    Canvas(Modifier.clearAndSetSemantics { contentDescription = spoken }.size(width = DotSize * (2 * count - 1) + DotLonger, height = DotSize)) {
        var x = 0f
        for (index in 0 until count) {
            val near = 1f - walk.pager.getOffsetDistanceInPages(index).absoluteValue.coerceIn(0f, 1f)
            val length = size.height + DotLonger.toPx() * near
            val left = if (layoutDirection == LayoutDirection.Ltr) x else size.width - x - length
            drawRoundRect(lerpColor(other, here, near), Offset(left, 0f), Size(length, size.height), CornerRadius(size.height / 2))
            x += length + size.height
        }
    }
}

/** Scrolls what has no room, and lets it go softly at the foot for as long as there is more of it. */
@Composable
private fun Modifier.fadingScroll(): Modifier {
    val state = rememberScrollState()
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fade = FadeAbove.toPx()
            val more = ((state.maxValue - state.value) / fade).coerceIn(0f, 1f)
            if (more > 0f) {
                drawRect(
                    Brush.verticalGradient(listOf(Color.Black, Color.Black.copy(alpha = 1f - more)), startY = size.height - fade, endY = size.height),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
        .verticalScroll(state)
}

/** A text in which the sign of the menu is the icon the app itself has there, not the letter of some typeface. */
@Composable
private fun WithSigns(text: String, style: TextStyle, color: Color) {
    val spoken = stringResource(R.string.news_menu_sign)
    val signed: AnnotatedString = remember(text, spoken) {
        buildAnnotatedString {
            text.split(MENU_SIGN).forEachIndexed { index, words ->
                if (index > 0) appendInlineContent(MENU_SIGN, spoken)
                append(words)
            }
        }
    }
    Text(
        signed,
        style = style,
        color = color,
        inlineContent = mapOf(
            MENU_SIGN to InlineTextContent(Placeholder(1.1.em, 1.1.em, PlaceholderVerticalAlign.TextCenter)) {
                BnIcon(R.drawable.ms_more_vert, null, Modifier.fillMaxSize(), color)
            },
        ),
    )
}

private const val MENU_SIGN = "⋮"

/** From this height of a window on its two buttons lie one above the other. */
private val StackedFrom = 420.dp
private val DotSize = 5.dp
private val DotLonger = 11.dp
private val WordsPadding = 24.dp
private val FadeAbove = 24.dp

/** What scrolls cuts off what stands above it, and the dots of a capital "Ü" stand above their line. */
private val DotsAbove = 8.dp
