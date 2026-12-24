package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.OpenTab
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlinx.coroutines.delay

/**
 * Top-left pill: back, the open documents as tabs (the active one carries the title – tap to
 * rename – and a close button) and "+" to open another document. Tabs slide and fade when one
 * is opened or closed. On a phone ([compact]) there is room for one name: the other open
 * documents are the first ones behind "+".
 */
@Composable
internal fun DocumentPill(
    title: String,
    activeDocId: String,
    tabs: List<OpenTab>,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onSwitch: (String) -> Unit,
    onClose: (String) -> Unit,
    onTabMenu: (docId: String, anchor: Rect) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val maxTabWidth = if (compact) CompactTabWidth else TabMaxWidth
    val others = tabs.any { it.docId != activeDocId }
    // The active document is always shown, even before its tab row arrives from the database.
    val all = if (tabs.any { it.docId == activeDocId }) tabs else tabs + OpenTab(activeDocId, tabs.size, title, DocumentType.NOTEBOOK, 0)
    val entries = if (compact) all.filter { it.docId == activeDocId } else all
    val listState = rememberLazyListState()
    val activeIndex = entries.indexOfFirst { it.docId == activeDocId }
    LaunchedEffect(activeIndex, entries.size) {
        if (activeIndex >= 0) listState.animateScrollToItem(activeIndex)
    }
    BnFloatingSurface(modifier) {
        Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
            BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack)
            LazyRow(
                modifier = Modifier.weight(1f, fill = false).fadingEdges(listState),
                state = listState,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(entries, key = { it.docId }) { tab ->
                    val active = tab.docId == activeDocId
                    TabChip(
                        // the title of a document that is only just being opened comes a moment after its tab
                        label = title.takeIf { active && it.isNotBlank() }.orEmpty().ifEmpty { tab.title }.ifBlank { stringResource(R.string.editor_untitled) },
                        active = active,
                        closable = active && others,
                        maxWidth = maxTabWidth,
                        onClick = { if (active) onRename() else onSwitch(tab.docId) },
                        onClose = { onClose(tab.docId) },
                        onMenu = { bounds -> onTabMenu(tab.docId, bounds) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            BnIconButton(R.drawable.ms_add, stringResource(R.string.editor_tab_open), onAdd)
        }
    }
}

/** Widest label of a tab. */
private val TabMaxWidth = 180.dp

/** The same on a phone, where name, close button and "+" share the row with the actions. */
private val CompactTabWidth = 96.dp

/** Narrowest label of a tab; enough for a short word, never a cut-off fragment. */
private val TabMinWidth = 64.dp

/** Width of the soft fade where the tab strip continues beyond its edge. */
private val FadeEdge = 28.dp

/**
 * Fades the content out towards an edge behind which it continues, so a cut-off tab or button
 * reads as "more" instead of as a clipped one.
 */
internal fun Modifier.fadingEdges(state: ScrollableState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val edge = FadeEdge.toPx().coerceAtMost(size.width / 3f)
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

@Composable
private fun TabChip(
    label: String,
    active: Boolean,
    closable: Boolean,
    maxWidth: Dp,
    onClick: () -> Unit,
    onClose: () -> Unit,
    onMenu: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberChromeHaptics()
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Row(
        modifier
            .height(44.dp)
            .onGloballyPositioned { bounds = it.boundsInRoot() }
            .clip(CircleShape)
            .background(if (closable) BnTheme.cardSelected else Color.Transparent)
            .combinedClickable(
                onClickLabel = stringResource(if (active) R.string.action_rename else R.string.editor_tab_switch),
                onLongClick = {
                    haptics.longPress()
                    onMenu(bounds)
                },
                onClick = onClick,
            )
            .padding(start = 14.dp, end = if (closable) 2.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = if (active) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // A tab never shrinks to a couple of letters: below this width it rather scrolls.
            modifier = Modifier.widthIn(min = minOf(TabMinWidth, maxWidth), max = maxWidth),
        )
        AnimatedVisibility(
            visible = closable,
            enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) + expandHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) + shrinkHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()),
        ) {
            BnIconButton(
                R.drawable.ms_close,
                stringResource(R.string.editor_tab_close),
                onClose,
                size = 40.dp,
                iconSize = 18.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Top-right pill: undo / redo (hold to repeat) and the document actions. */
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
            if (!compact) {
                BnIconButton(R.drawable.ms_mic, stringResource(R.string.editor_audio), onAudio)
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
        modifier.width(width).verticalScroll(rememberScrollState()).padding(8.dp),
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
) {
    var more by remember { mutableStateOf(false) }
    BackHandler(enabled = more) { more = false }
    StepContent(more, depth = { if (it) 1 else 0 }, sized = true) { rare ->
        PopoverMenu {
            if (rare) {
                RareOptions(actions, compact, paged, scrollMode, fingerDrawing, pageText, onBack = { more = false })
            } else {
                OverflowTiles(actions, compact, paged, paperEditable, bookmarked, splitOpen)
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

/** Never more than six: narrow windows have no room for pages and recordings in the top bar, wide ones do. */
@Composable
private fun OverflowTiles(
    actions: OverflowActions,
    compact: Boolean,
    paged: Boolean,
    paperEditable: Boolean,
    bookmarked: Boolean,
    splitOpen: Boolean,
) {
    val tiles = buildList<@Composable RowScope.() -> Unit> {
        if (compact) {
            if (paged) add { MenuTile(R.drawable.ms_grid_view, stringResource(R.string.editor_pages), actions.onPages) }
            add { MenuTile(R.drawable.ms_mic, stringResource(R.string.audio_recordings), actions.onAudio) }
        }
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
            add { MenuTile(R.drawable.ms_fullscreen, stringResource(R.string.editor_menu_focus), actions.onFocusMode) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(if (tiles.size == 4) 2 else 3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { it() } }
        }
    }
}

/** Second level of the menu: what is set once in a while. */
@Composable
private fun RareOptions(
    actions: OverflowActions,
    compact: Boolean,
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
        if (compact) MenuRow(stringResource(R.string.editor_menu_focus), icon = R.drawable.ms_fullscreen, onClick = whenRead(actions.onFocusMode))
        // Until a pen has been seen, fingers always draw (the canvas cannot know otherwise):
        // show that effective state and keep the switch disabled.
        MenuRow(
            stringResource(R.string.editor_menu_finger),
            supporting = stringResource(R.string.editor_menu_finger_hint),
            icon = R.drawable.ms_touch_app,
            onClick = whenRead(actions.onToggleFingerDrawing),
            trailing = { Switch(checked = fingerDrawing, onCheckedChange = null) },
        )
        if (compact) {
            actions.onSplit?.let { MenuRow(stringResource(R.string.editor_split_choose), icon = R.drawable.ms_splitscreen_right, onClick = whenRead(it)) }
        }
        if (paged && pageText) {
            MenuRow(stringResource(R.string.editor_menu_remove_page_text), icon = R.drawable.ms_format_clear, onClick = whenRead(actions.onRemovePageText))
        }
    }
}

/**
 * Bottom-corner pill: "3 / 24" for paged documents (tap opens the page overview), the zoom in
 * percent for whiteboards (tap fits the content).
 */
@Composable
internal fun PageIndicator(
    pageIndex: Int,
    pageCount: Int,
    zoom: Float,
    infinite: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The one of the resting half of the split view: its text steps back, the surface stays solid. */
    quiet: Boolean = false,
) {
    val label = if (infinite) {
        stringResource(R.string.editor_zoom_percent, (zoom * 100).toInt())
    } else {
        stringResource(R.string.editor_page_of, pageIndex + 1, pageCount.coerceAtLeast(1))
    }
    val action = stringResource(if (infinite) R.string.editor_menu_zoom_fit else R.string.editor_pages)
    val scheme = MaterialTheme.colorScheme
    val color by animateColorAsState(if (quiet) scheme.onSurfaceVariant else scheme.onSurface, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "indicator")
    BnFloatingSurface(modifier) {
        Box(
            Modifier
                .height(44.dp)
                .clip(CircleShape)
                .combinedClickable(onClickLabel = action, onClick = onClick)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = BnTheme.type.numeral.copy(fontSize = 15.sp, lineHeight = 20.sp),
                color = color,
                maxLines = 1,
            )
        }
    }
}

/** The tiny handle that brings the chrome back in focus mode. */
@Composable
internal fun FocusRestoreHandle(onClick: () -> Unit, modifier: Modifier = Modifier) {
    BnFloatingSurface(modifier) {
        BnIconButton(
            R.drawable.ms_fullscreen_exit,
            stringResource(R.string.editor_focus_exit),
            onClick,
            size = 40.dp,
            iconSize = 20.dp,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
