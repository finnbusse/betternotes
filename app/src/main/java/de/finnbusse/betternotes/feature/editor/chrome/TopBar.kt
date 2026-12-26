package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.OpenTab
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.SplitSide
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Top-left pill: back, the open documents ([TabStrip]) and "+" to open another one. Where it is
 * [narrow] there is room for one name: the other open documents are the first ones behind "+".
 */
@Composable
internal fun DocumentPill(
    title: String,
    activeDocId: String,
    tabs: List<OpenTab>,
    onBack: () -> Unit,
    actions: TabActions,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
    narrow: Boolean = false,
    pair: TabPair? = null,
    lift: TabLiftState? = null,
) {
    BnFloatingSurface(modifier) {
        Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
            BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack)
            TabStrip(
                title = title,
                activeDocId = activeDocId,
                tabs = tabs,
                actions = actions,
                modifier = Modifier.weight(1f, fill = false),
                pair = pair,
                onlyActive = narrow,
                lift = lift,
            )
            BnIconButton(R.drawable.ms_add, stringResource(R.string.editor_tab_open), onAdd)
        }
    }
}

/** Width of the soft fade where the tab strip continues beyond its edge. */
internal val FadeEdge = 28.dp

/**
 * Fades the content out towards an edge behind which it continues, so a cut-off tab or button
 * reads as "more" instead of as a clipped one.
 */
internal fun Modifier.fadingEdges(state: ScrollableState, width: Dp = FadeEdge): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val edge = width.toPx().coerceAtMost(size.width / 3f)
        if (state.canScrollBackward) {
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = edge),
                size = Size(edge, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
        if (state.canScrollForward) {
            drawRect(
                Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - edge, endX = size.width),
                topLeft = Offset(size.width - edge, 0f),
                size = Size(edge, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** Top-right pill: undo / redo (hold to repeat) and the document actions; what has no room where it is [compact] or [narrow] is in the menu. */
@Composable
internal fun ActionsPill(
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onAudio: () -> Unit,
    onPages: () -> Unit,
    onOverflow: (anchor: Rect) -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier,
    narrow: Boolean = compact,
    overflowOpen: Boolean = false,
    pagesOpen: Boolean = false,
) {
    var moreBounds by remember { mutableStateOf(Rect.Zero) }
    BnFloatingSurface(modifier) {
        Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
            BnIconButton(
                R.drawable.ms_undo,
                stringResource(R.string.action_undo),
                onUndo,
                Modifier.repeatOnHold(canUndo, onUndo),
                enabled = canUndo,
            )
            BnIconButton(
                R.drawable.ms_redo,
                stringResource(R.string.action_redo),
                onRedo,
                Modifier.repeatOnHold(canRedo, onRedo),
                enabled = canRedo,
            )
            if (!narrow) BnIconButton(R.drawable.ms_mic, stringResource(R.string.editor_audio), onAudio)
            if (!compact) {
                // Neutral disc while the page panel is open, like the overflow button.
                QuietToggleButton(R.drawable.ms_grid_view, stringResource(R.string.editor_pages), selected = pagesOpen, onClick = onPages)
            }
            // Neutral disc while open: the ink colour belongs to the active tool.
            QuietToggleButton(
                R.drawable.ms_more_vert,
                stringResource(R.string.action_more),
                selected = overflowOpen,
                onClick = { onOverflow(moreBounds) },
                modifier = Modifier.onGloballyPositioned { moreBounds = it.boundsInRoot() },
            )
        }
    }
}

/** A list-style menu inside a popover: segmented neutral rows, no dividers. */
@Composable
internal fun PopoverMenu(modifier: Modifier = Modifier, width: Dp = 288.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.width(width.withLetters()).verticalScroll(rememberScrollState()).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** What the overflow menu can do; every entry closes the menu itself. */
internal class OverflowActions(
    val onExport: () -> Unit,
    val onFind: () -> Unit,
    val onAudio: () -> Unit,
    val onPages: () -> Unit,
    val onPaper: () -> Unit,
    val onToggleScrollMode: () -> Unit,
    val onZoomToFit: () -> Unit,
    val onToggleBookmark: () -> Unit,
    val onToggleFingerDrawing: () -> Unit,
    val onToggleReadMode: () -> Unit,
    val onFocusMode: () -> Unit,
    val onRemovePageText: () -> Unit = {},
    /** Opens the choice of a second notebook beside this one, or closes the split; null = not offered (narrow windows). */
    val onSplit: (() -> Unit)? = null,
    /** A whiteboard has no page overview, so its earlier states are found here; null = there are none. */
    val onEarlierStates: (() -> Unit)? = null,
)

/**
 * The document's menu, short enough to take in at a glance: what one reaches for during a lesson as
 * tiles, read mode, and one row that leads to the rest ([RareOptions]) in the same popover.
 *
 * @param paperEditable the document has pages whose paper can be changed (imported PDF pages have none)
 */
@Composable
internal fun OverflowMenu(
    actions: OverflowActions,
    compact: Boolean,
    paged: Boolean,
    paperEditable: Boolean,
    scrollMode: ScrollMode,
    bookmarked: Boolean,
    fingerDrawing: Boolean,
    readMode: Boolean = false,
    pageText: Boolean = false,
    splitOpen: Boolean = false,
    narrow: Boolean = compact,
) {
    var more by remember { mutableStateOf(false) }
    BackHandler(enabled = more) { more = false }
    StepContent(more, depth = { if (it) 1 else 0 }, sized = true) { rare ->
        PopoverMenu {
            if (rare) {
                RareOptions(actions, narrow, paged, scrollMode, fingerDrawing, pageText, onBack = { more = false })
            } else {
                OverflowTiles(actions, compact, narrow, paged, paperEditable, bookmarked, splitOpen)
                BnListGroup {
                    MenuRow(
                        stringResource(R.string.editor_read_mode),
                        supporting = stringResource(R.string.editor_read_mode_hint),
                        icon = R.drawable.ms_auto_stories,
                        onClick = actions.onToggleReadMode,
                        trailing = { Switch(checked = readMode, onCheckedChange = null) },
                    )
                    actions.onEarlierStates?.let { MenuRow(stringResource(R.string.undo_states), icon = R.drawable.ms_history, onClick = it) }
                    MenuRow(
                        stringResource(R.string.editor_menu_more),
                        supporting = stringResource(R.string.editor_menu_more_hint),
                        icon = R.drawable.ms_tune,
                        onClick = { more = true },
                        trailing = { BnIcon(R.drawable.ms_chevron_right, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant) },
                    )
                }
            }
        }
    }
}

/** Never more than six: [narrow] windows have no room for recordings in the top bar, [compact] ones none for the pages either, wide ones do. */
@Composable
private fun OverflowTiles(
    actions: OverflowActions,
    compact: Boolean,
    narrow: Boolean,
    paged: Boolean,
    paperEditable: Boolean,
    bookmarked: Boolean,
    splitOpen: Boolean,
) {
    val tiles = buildList<@Composable RowScope.() -> Unit> {
        if (compact && paged) add { MenuTile(R.drawable.ms_grid_view, stringResource(R.string.editor_pages), actions.onPages) }
        if (narrow) add { MenuTile(R.drawable.ms_mic, stringResource(R.string.audio_recordings), actions.onAudio) }
        add {
            MenuTile(R.drawable.ms_search, stringResource(R.string.editor_menu_find_short), actions.onFind, description = stringResource(R.string.editor_menu_find))
        }
        add {
            MenuTile(R.drawable.ms_ios_share, stringResource(R.string.action_share), actions.onExport, description = stringResource(R.string.editor_menu_export))
        }
        if (paged) {
            add {
                MenuTile(
                    R.drawable.ms_bookmark,
                    stringResource(R.string.editor_menu_bookmark),
                    actions.onToggleBookmark,
                    description = stringResource(if (bookmarked) R.string.editor_menu_bookmark_remove else R.string.editor_menu_bookmark_add),
                    selected = bookmarked,
                    selectedIcon = R.drawable.ms_bookmark_fill,
                )
            }
        }
        if (paperEditable) add { MenuTile(R.drawable.ms_description, stringResource(R.string.editor_paper_title), actions.onPaper) }
        if (!compact) {
            actions.onSplit?.let { onSplit ->
                add {
                    MenuTile(
                        R.drawable.ms_splitscreen_right,
                        stringResource(R.string.editor_menu_split),
                        onSplit,
                        description = stringResource(if (splitOpen) R.string.editor_split_close else R.string.editor_split_choose),
                        selected = splitOpen,
                    )
                }
            }
        }
        if (!narrow) add { MenuTile(R.drawable.ms_fullscreen, stringResource(R.string.editor_menu_focus), actions.onFocusMode) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(TileGap)) {
        tiles.chunked(if (tiles.size == 4) 2 else 3).forEach { row ->
            TileRow { row.forEach { it() } }
        }
    }
}

/** Second level of the menu: what is set once in a while. */
@Composable
private fun RareOptions(
    actions: OverflowActions,
    narrow: Boolean,
    paged: Boolean,
    scrollMode: ScrollMode,
    fingerDrawing: Boolean,
    pageText: Boolean,
    onBack: () -> Unit,
) {
    // One of these rows comes to lie where "More options" was: the second of two quick taps does not mean it.
    var read by remember { mutableStateOf(false) }
    val doubleTap = LocalViewConfiguration.current.doubleTapTimeoutMillis
    LaunchedEffect(Unit) {
        delay(doubleTap)
        read = true
    }
    fun whenRead(act: () -> Unit): () -> Unit = { if (read) act() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack)
        Text(
            stringResource(R.string.editor_menu_more),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
    BnListGroup {
        if (paged) {
            MenuRow(
                stringResource(R.string.editor_menu_scroll),
                supporting = stringResource(if (scrollMode == ScrollMode.VERTICAL) R.string.editor_scroll_vertical else R.string.editor_scroll_horizontal),
                icon = if (scrollMode == ScrollMode.VERTICAL) R.drawable.ms_swap_vert else R.drawable.ms_swap_horiz,
                onClick = whenRead(actions.onToggleScrollMode),
            )
        }
        MenuRow(stringResource(R.string.editor_menu_zoom_fit), icon = R.drawable.ms_fit_width, onClick = whenRead(actions.onZoomToFit))
        if (narrow) MenuRow(stringResource(R.string.editor_menu_focus), icon = R.drawable.ms_fullscreen, onClick = whenRead(actions.onFocusMode))
        // Until a pen has been seen, fingers always draw (the canvas cannot know otherwise):
        // show that effective state and keep the switch disabled.
        MenuRow(
            stringResource(R.string.editor_menu_finger),
            supporting = stringResource(R.string.editor_menu_finger_hint),
            icon = R.drawable.ms_touch_app,
            onClick = whenRead(actions.onToggleFingerDrawing),
            trailing = { Switch(checked = fingerDrawing, onCheckedChange = null) },
        )
        if (paged && pageText) {
            MenuRow(stringResource(R.string.editor_menu_remove_page_text), icon = R.drawable.ms_format_clear, onClick = whenRead(actions.onRemovePageText))
        }
    }
}

/** Which halves say the name of the notebook that has come into them. */
@Stable
internal class NameTags {
    private val known = HashMap<SplitSide, String?>()
    private val shown = mutableStateMapOf<SplitSide, Boolean>()

    private val asked = mutableStateMapOf<SplitSide, Int>()

    fun isShown(side: SplitSide): Boolean = shown[side] == true

    /** How often the name on [side] was asked for ([again]): each time [onHalf] says it once more. */
    fun asked(side: SplitSide): Int = asked[side] ?: 0

    fun again(side: SplitSide) {
        known.remove(side)
        asked[side] = asked(side) + 1
    }

    /** [docId] lies in the half on [side], or nothing does: a new one is named for a moment, and only once. */
    suspend fun onHalf(side: SplitSide, docId: String?) {
        if (known.put(side, docId) == docId || docId == null) return
        try {
            shown[side] = true
            delay(NAMED_MS)
        } finally {
            shown.remove(side)
        }
    }
}

/** Long enough to read a name without waiting for it to go. */
private const val NAMED_MS = 2_200L

/**
 * The name behind the page number of a half.
 *
 * @property atStart the number stands at the start of the window, and the name behind it
 * @property room as wide as the whole pill may be; read while laying out
 */
internal class NameTag(val isShown: Boolean, val atStart: Boolean, val room: Density.() -> Dp)

/**
 * Bottom-corner pill: "3 / 24" for paged documents (tap opens the page overview), the zoom in
 * percent for whiteboards (tap fits the content). In the split view it opens for a moment to say
 * whose page that is ([tag]); the number keeps its place meanwhile. [zoom] is only asked for where it is
 * said: beside a keyboard that comes a page gets smaller in every frame.
 */
@Composable
internal fun PageIndicator(
    pageIndex: Int,
    pageCount: Int,
    zoom: () -> Float,
    infinite: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The one of the resting half of the split view: its text steps back, the surface stays solid. */
    quiet: Boolean = false,
    name: String = "",
    tag: NameTag? = null,
) {
    val label = if (infinite) {
        stringResource(R.string.editor_zoom_percent, (zoom() * 100).toInt())
    } else {
        stringResource(R.string.editor_page_of, pageIndex + 1, pageCount.coerceAtLeast(1))
    }
    val action = stringResource(if (infinite) R.string.editor_menu_zoom_fit else R.string.editor_pages)
    val scheme = MaterialTheme.colorScheme
    val color by animateColorAsState(if (quiet) scheme.onSurfaceVariant else scheme.onSurface, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "indicator")
    val open = animateFloatAsState(if (tag?.isShown == true && name.isNotEmpty()) 1f else 0f, MaterialTheme.motionScheme.slowEffectsSpec(), label = "indicatorName")
    val opens by remember { derivedStateOf { open.value > 0f } }
    BnFloatingSurface(modifier) {
        Layout(
            content = {
                Text(
                    label,
                    style = BnTheme.type.numeral.copy(fontSize = 15.sp, lineHeight = 20.sp),
                    color = color,
                    maxLines = 1,
                )
                if (tag != null && opens) {
                    Text(
                        name,
                        style = MaterialTheme.typography.labelLarge,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // The pill says it, as long as it is there.
                        modifier = Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = ((open.value - 0.4f) / 0.6f).coerceIn(0f, 1f) },
                    )
                }
            },
            modifier = Modifier
                .clip(CircleShape)
                .then(if (tag != null && name.isNotEmpty()) Modifier.semantics { contentDescription = name } else Modifier)
                .combinedClickable(onClickLabel = action, onClick = onClick),
        ) { measurables, _ ->
            val edge = 16.dp.roundToPx()
            val gap = 10.dp.roundToPx()
            val height = 44.dp.roundToPx()
            val number = measurables[0].measure(Constraints())
            val room = if (tag == null) 0 else minOf(tag.room(this), NameWidth).roundToPx() - number.width - 2 * edge - gap
            // Three letters are no name.
            val text = measurables.getOrNull(1)?.takeIf { room >= NameLeast.roundToPx() }?.measure(Constraints(maxWidth = room))
            val more = if (text == null) 0 else ((text.width + gap) * open.value).roundToInt().coerceAtLeast(0)
            layout(2 * edge + number.width + more, height) {
                val atStart = tag?.atStart == true
                number.placeRelative(if (atStart) edge else edge + more, (height - number.height) / 2)
                text?.placeRelative(if (atStart) edge + number.width + gap else edge + more - gap - text.width, (height - text.height) / 2)
            }
        }
    }
}

/** The mark of a recording at the edge of the handle. */
private val DotSize = 10.dp

/** The pill with a name is no wider than this, and says none that would be cut to less than that. */
private val NameWidth = 280.dp
private val NameLeast = 52.dp

/**
 * The tiny handle that brings the chrome back in focus mode. Of all the chrome only a recording goes on
 * meanwhile: its dot is there while one is [recording] (null: none, false: it has been paused), and it
 * does not step back with the handle ([strength], read while drawing) while one writes.
 */
@Composable
internal fun FocusRestoreHandle(onClick: () -> Unit, modifier: Modifier = Modifier, recording: Boolean? = null, strength: () -> Float = { 1f }) {
    val scheme = MaterialTheme.colorScheme
    val dot = animateFloatAsState(if (recording != null) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "recordingDot")
    val color = animateColorAsState(if (recording == false) scheme.onSurfaceVariant else scheme.tertiary, MaterialTheme.motionScheme.fastEffectsSpec(), label = "recordingDotColor")
    val state = if (recording == null) null else stringResource(if (recording) R.string.editor_focus_recording else R.string.editor_focus_recording_paused)
    Box(modifier) {
        BnFloatingSurface(Modifier.floatingLayer(origin = { TransformOrigin.Center }, alpha = strength, scale = { 1f })) {
            BnIconButton(
                R.drawable.ms_fullscreen_exit,
                stringResource(R.string.editor_focus_exit),
                onClick,
                if (state == null) Modifier else Modifier.semantics { stateDescription = state },
                size = 40.dp,
                iconSize = 20.dp,
                tint = scheme.onSurfaceVariant,
            )
        }
        Box(
            Modifier.align(Alignment.TopEnd).size(DotSize).drawBehind {
                if (dot.value > 0f) drawCircle(color.value, alpha = dot.value.coerceIn(0f, 1f))
            },
        )
    }
}
