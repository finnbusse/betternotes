package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.OpenTab
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnTheme

/**
 * Top-left pill: back, the open documents as tabs (the active one carries the title – tap to
 * rename – and a close button) and "+" to open another document.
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
    maxTabWidth: Dp = 180.dp,
) {
    val haptics = rememberChromeHaptics()
    val others = tabs.any { it.docId != activeDocId }
    // The active document is always shown, even before its tab row arrives from the database.
    val entries = if (tabs.any { it.docId == activeDocId }) tabs else tabs + OpenTab(activeDocId, tabs.size, title, DocumentType.NOTEBOOK, 0)
    BnFloatingSurface(modifier) {
        Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
            BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack)
            Row(
                Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                entries.forEach { tab ->
                    key(tab.docId) {
                        val active = tab.docId == activeDocId
                        var bounds by remember { mutableStateOf(Rect.Zero) }
                        val label = if (active) title.ifBlank { stringResource(R.string.editor_untitled) } else tab.title.ifBlank { stringResource(R.string.editor_untitled) }
                        Row(
                            Modifier
                                .height(44.dp)
                                .onGloballyPositioned { bounds = it.boundsInRoot() }
                                .clip(CircleShape)
                                .background(if (active && others) BnTheme.cardSelected else androidx.compose.ui.graphics.Color.Transparent)
                                .combinedClickable(
                                    onClickLabel = stringResource(if (active) R.string.action_rename else R.string.editor_tab_switch),
                                    onLongClick = {
                                        haptics.longPress()
                                        onTabMenu(tab.docId, bounds)
                                    },
                                    onClick = { if (active) onRename() else onSwitch(tab.docId) },
                                )
                                .padding(start = 14.dp, end = if (active && others) 2.dp else 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                label,
                                style = if (active) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = maxTabWidth),
                            )
                            AnimatedVisibility(
                                visible = active && others,
                                enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) + expandHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()),
                                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) + shrinkHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()),
                            ) {
                                BnIconButton(
                                    R.drawable.ms_close,
                                    stringResource(R.string.editor_tab_close),
                                    { onClose(tab.docId) },
                                    size = 36.dp,
                                    iconSize = 18.dp,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            BnIconButton(R.drawable.ms_add, stringResource(R.string.editor_tab_open), onAdd)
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
                BnIconButton(R.drawable.ms_grid_view, stringResource(R.string.editor_pages), onPages)
            }
            BnIconButton(
                R.drawable.ms_more_vert,
                stringResource(R.string.action_more),
                { onOverflow(moreBounds) },
                Modifier.onGloballyPositioned { moreBounds = it.boundsInRoot() },
                selected = overflowOpen,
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
    val onPaperThisPage: () -> Unit,
    val onPaperAllPages: () -> Unit,
    val onToggleScrollMode: () -> Unit,
    val onZoomToFit: () -> Unit,
    val onToggleBookmark: () -> Unit,
    val onToggleFingerDrawing: () -> Unit,
    val onFocusMode: () -> Unit,
    val onNewWindow: () -> Unit,
)

@Composable
internal fun OverflowMenu(
    actions: OverflowActions,
    compact: Boolean,
    paged: Boolean,
    paperEditable: Boolean,
    scrollMode: ScrollMode,
    bookmarked: Boolean,
    fingerDrawing: Boolean,
) {
    PopoverMenu {
        BnListGroup {
            BnListRow(stringResource(R.string.editor_menu_export), icon = R.drawable.ms_ios_share, onClick = actions.onExport)
            BnListRow(stringResource(R.string.editor_menu_find), icon = R.drawable.ms_search, onClick = actions.onFind)
            if (compact) {
                BnListRow(stringResource(R.string.editor_audio), icon = R.drawable.ms_mic, onClick = actions.onAudio)
                BnListRow(stringResource(R.string.editor_pages), icon = R.drawable.ms_grid_view, onClick = actions.onPages)
            }
        }
        BnListGroup {
            if (paperEditable) {
                BnListRow(stringResource(R.string.editor_menu_paper_page), icon = R.drawable.ms_description, onClick = actions.onPaperThisPage)
            }
            if (paged) {
                BnListRow(stringResource(R.string.editor_menu_paper_all), icon = R.drawable.ms_docs, onClick = actions.onPaperAllPages)
                BnListRow(
                    stringResource(R.string.editor_menu_scroll),
                    supporting = stringResource(if (scrollMode == ScrollMode.VERTICAL) R.string.editor_scroll_vertical else R.string.editor_scroll_horizontal),
                    icon = if (scrollMode == ScrollMode.VERTICAL) R.drawable.ms_swap_vert else R.drawable.ms_swap_horiz,
                    onClick = actions.onToggleScrollMode,
                )
                BnListRow(
                    stringResource(if (bookmarked) R.string.editor_menu_bookmark_remove else R.string.editor_menu_bookmark_add),
                    icon = if (bookmarked) R.drawable.ms_bookmark_fill else R.drawable.ms_bookmark,
                    onClick = actions.onToggleBookmark,
                )
            }
            BnListRow(stringResource(R.string.editor_menu_zoom_fit), icon = R.drawable.ms_fit_width, onClick = actions.onZoomToFit)
        }
        BnListGroup {
            BnListRow(
                stringResource(R.string.editor_menu_finger),
                supporting = stringResource(R.string.editor_menu_finger_hint),
                icon = R.drawable.ms_touch_app,
                onClick = actions.onToggleFingerDrawing,
                trailing = { Switch(checked = fingerDrawing, onCheckedChange = null) },
            )
            BnListRow(stringResource(R.string.editor_menu_focus), icon = R.drawable.ms_fullscreen, onClick = actions.onFocusMode)
            BnListRow(stringResource(R.string.editor_menu_new_window), icon = R.drawable.ms_new_window, onClick = actions.onNewWindow)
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
) {
    val label = if (infinite) {
        stringResource(R.string.editor_zoom_percent, (zoom * 100).toInt())
    } else {
        stringResource(R.string.editor_page_of, pageIndex + 1, pageCount.coerceAtLeast(1))
    }
    val action = stringResource(if (infinite) R.string.editor_menu_zoom_fit else R.string.editor_pages)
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
                color = MaterialTheme.colorScheme.onSurface,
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

@Composable
internal fun HorizontalGap(width: Dp = ChromeDefaults.Gap) = Spacer(Modifier.size(width))
