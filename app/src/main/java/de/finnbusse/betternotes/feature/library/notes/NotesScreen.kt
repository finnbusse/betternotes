package de.finnbusse.betternotes.feature.library.notes

import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibraryLayout
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.DocumentFilter
import de.finnbusse.betternotes.feature.library.FolderNode
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.Overlay
import de.finnbusse.betternotes.feature.library.components.ColorDot
import de.finnbusse.betternotes.feature.library.components.DocumentAction
import de.finnbusse.betternotes.feature.library.components.DocumentCard
import de.finnbusse.betternotes.feature.library.components.DocumentMenu
import de.finnbusse.betternotes.feature.library.components.DocumentRow
import de.finnbusse.betternotes.feature.library.components.FolderAction
import de.finnbusse.betternotes.feature.library.components.FolderMenu
import de.finnbusse.betternotes.feature.library.components.FolderTile
import de.finnbusse.betternotes.feature.library.components.LibraryMenu
import de.finnbusse.betternotes.feature.library.components.LibraryMenuItem
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneHeader
import de.finnbusse.betternotes.feature.library.components.PaneHeaderRow
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.DragLogic
import de.finnbusse.betternotes.feature.library.create.CreateFabMenu
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportRow
import de.finnbusse.betternotes.feature.library.sheets.onFolderAction
import de.finnbusse.betternotes.feature.library.sheets.rememberDocumentActionHandler
import java.text.Collator

/**
 * The notes browser: breadcrumb, sub folders, type and tag filters, and the documents as an
 * adaptive grid or a list, with a context menu per item and a multi-select mode.
 * With [favoritesOnly] it shows the favourites of the whole library instead.
 */
@Composable
fun NotesScreen(data: LibraryData, actions: LibraryActions, favoritesOnly: Boolean, modifier: Modifier = Modifier) {
    val nav = actions.nav
    val vm = actions.vm
    val chrome = LocalShellChrome.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val locale = LocalConfiguration.current.locales[0]
    val collator = remember(locale) { Collator.getInstance(locale).apply { strength = Collator.SECONDARY } }
    val nameOrder = remember(collator) { Comparator<String> { a, b -> collator.compare(a, b) } }

    val folderId = if (favoritesOnly) null else nav.folderId
    val filter = if (favoritesOnly) DocumentFilter() else nav.filter
    val documents = remember(data, folderId, filter, settings.librarySort, favoritesOnly, nameOrder) {
        if (favoritesOnly) {
            LibraryLogic.sort(data.documents.filter { it.favorite }, settings.librarySort, nameOrder)
        } else {
            LibraryLogic.visibleDocuments(data, folderId, filter, settings.librarySort, nameOrder)
        }
    }
    val subFolders: List<FolderNode> = remember(data.folders, data.documents, folderId, filter, favoritesOnly, nameOrder) {
        if (favoritesOnly || filter.isActive) {
            emptyList()
        } else {
            val tree = LibraryLogic.buildFolderTree(data.folders, data.documents, nameOrder)
            if (folderId == null) tree else LibraryLogic.findNode(tree, folderId)?.children.orEmpty()
        }
    }

    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable(stateSaver = listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })) { mutableStateOf(emptySet()) }
    val leaveSelection = {
        selecting = false
        selected = emptySet()
    }
    // Documents that vanished (trashed, moved by a filter) leave the selection.
    LaunchedEffect(documents) {
        val visible = documents.mapTo(HashSet()) { it.id }
        if (!visible.containsAll(selected)) selected = selected intersect visible
    }
    LaunchedEffect(folderId, favoritesOnly) { leaveSelection() }
    BackHandler(enabled = selecting) { leaveSelection() }

    var fabOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = fabOpen) { fabOpen = false }

    val onDocumentAction = rememberDocumentActionHandler(actions) { doc ->
        selecting = true
        selected = setOf(doc.id)
    }
    val showFolderNames = favoritesOnly || filter.isActive
    // Dragging onto folders needs the folder column or folder tiles beside the documents: tablets only.
    val drag = actions.drag.takeIf { !chrome.compact }
    val list = settings.libraryLayout == LibraryLayout.LIST

    val headerFade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = selecting,
                transitionSpec = { fadeIn(headerFade) togetherWith fadeOut(headerFade) },
                label = "header",
            ) { inSelection ->
                if (inSelection) {
                    SelectionBar(
                        documents = documents.filter { it.id in selected },
                        total = documents.size,
                        onClose = leaveSelection,
                        onSelectAll = { selected = documents.mapTo(LinkedHashSet()) { it.id } },
                        actions = actions,
                        onDone = leaveSelection,
                    )
                } else {
                    BrowserHeader(data, actions, favoritesOnly, folderId, settings.librarySort, list, canSelect = documents.isNotEmpty()) { selecting = true }
                }
            }
            if (data.loaded) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(if (chrome.compact) 150.dp else 196.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = chrome.contentPadding, end = chrome.contentPadding, top = 8.dp, bottom = 104.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!favoritesOnly) {
                        item(key = "goodnotes", span = { GridItemSpan(maxLineSpan) }, contentType = "goodnotes") {
                            GoodNotesImportRow(onOpen = actions.importGoodNotes, modifier = Modifier.padding(bottom = 12.dp))
                        }
                        item(key = "filters", span = { GridItemSpan(maxLineSpan) }, contentType = "filters") {
                            FilterRow(filter, data.tags, { nav.filter = it }, { actions.show(Overlay.ManageTags) }, Modifier.padding(bottom = 16.dp))
                        }
                    }
                    itemsIndexed(subFolders, key = { _, node -> "f:" + node.folder.id }, contentType = { _, _ -> "folder" }) { _, node ->
                        FolderTile(
                            folder = node.folder,
                            count = node.totalCount,
                            onClick = { nav.openFolder(node.folder.id) },
                            modifier = Modifier.animateItem().padding(bottom = 12.dp),
                            menu = { expanded, dismiss -> FolderMenu(expanded, dismiss) { actions.onFolderAction(it, node.folder) } },
                            drag = drag,
                        )
                    }
                    if (subFolders.isNotEmpty() && documents.isNotEmpty()) {
                        // Ends the folder rows so documents always start on a fresh line.
                        item(key = "gap", span = { GridItemSpan(maxLineSpan) }, contentType = "gap") { Spacer(Modifier.height(8.dp)) }
                    }
                    itemsIndexed(
                        documents,
                        key = { _, doc -> doc.id },
                        span = { _, _ -> if (list) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                        contentType = { _, _ -> if (list) "row" else "card" },
                    ) { index, doc ->
                        val isSelected = doc.id in selected
                        val onClick = {
                            if (selecting) {
                                haptics.tick()
                                selected = if (isSelected) selected - doc.id else selected + doc.id
                            } else {
                                actions.openDocument(doc)
                            }
                        }
                        val folderName = if (showFolderNames) data.foldersById[doc.folderId]?.name else null
                        val dragPayload = { DragLogic.payload(doc.id, selecting, selected, documents) }
                        val menu: @Composable (Boolean, () -> Unit) -> Unit = { expanded, dismiss ->
                            DocumentMenu(doc, expanded, dismiss, { onDocumentAction(it, doc) })
                        }
                        if (list) {
                            val shape = when {
                                documents.size == 1 -> RoundedCornerShape(20.dp)
                                index == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
                                index == documents.lastIndex -> RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 20.dp, bottomEnd = 20.dp)
                                else -> RoundedCornerShape(6.dp)
                            }
                            DocumentRow(
                                doc = doc,
                                tags = data.tagsOf(doc.id),
                                onClick = onClick,
                                modifier = Modifier.animateItem().padding(bottom = 2.dp).clip(shape),
                                selected = isSelected,
                                selecting = selecting,
                                folderName = folderName,
                                menu = menu,
                                drag = drag,
                                dragPayload = dragPayload,
                            )
                        } else {
                            DocumentCard(
                                doc = doc,
                                tags = data.tagsOf(doc.id),
                                onClick = onClick,
                                modifier = Modifier.animateItem().padding(bottom = 12.dp),
                                selected = isSelected,
                                selecting = selecting,
                                folderName = folderName,
                                menu = menu,
                                drag = drag,
                                dragPayload = dragPayload,
                            )
                        }
                    }
                    if (documents.isEmpty() && subFolders.isEmpty()) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                            Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                                EmptyNotes(favoritesOnly, filter, folderId, actions)
                            }
                        }
                    }
                }
            } else {
                DelayedLoading(Modifier.fillMaxSize())
            }
        }

        if (!favoritesOnly) {
            AnimatedVisibility(
                visible = fabOpen,
                enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(BnTheme.pane.copy(alpha = 0.8f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { fabOpen = false },
                )
            }
            AnimatedVisibility(
                visible = !selecting,
                modifier = Modifier.align(Alignment.BottomEnd),
                enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                CreateFabMenu(
                    expanded = fabOpen,
                    onExpandedChange = { fabOpen = it },
                    onNotebook = { actions.show(Overlay.NewNotebook(folderId)) },
                    onWhiteboard = { actions.show(Overlay.NewWhiteboard(folderId)) },
                    onImportPdf = { actions.importPdf(folderId) },
                    onFolder = { actions.show(Overlay.NewFolder(folderId)) },
                    onImportGoodNotes = actions.importGoodNotes,
                    // The button's edge lines up with the content edge, clear of the pane's corner.
                    modifier = Modifier.padding(end = chrome.contentPadding - 16.dp, bottom = chrome.contentPadding - 8.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Header
// ---------------------------------------------------------------------------------------------

@Composable
private fun BrowserHeader(
    data: LibraryData,
    actions: LibraryActions,
    favoritesOnly: Boolean,
    folderId: String?,
    sort: LibrarySort,
    list: Boolean,
    canSelect: Boolean,
    onSelect: () -> Unit,
) {
    val nav = actions.nav
    val path = remember(folderId, data.foldersById) { LibraryLogic.folderPath(folderId, data.foldersById) }
    val current = path.lastOrNull()
    val headerActions: @Composable () -> Unit = {
        var sortOpen by remember { mutableStateOf(false) }
        Box {
            BnIconButton(R.drawable.ms_sort, stringResource(R.string.library_sort), { sortOpen = true })
            LibraryMenu(sortOpen, { sortOpen = false }) {
                listOf(
                    LibrarySort.MODIFIED to R.string.library_sort_modified,
                    LibrarySort.CREATED to R.string.library_sort_created,
                    LibrarySort.TITLE to R.string.library_sort_title,
                ).forEach { (value, label) ->
                    LibraryMenuItem(
                        stringResource(label),
                        icon = null,
                        onClick = {
                            sortOpen = false
                            actions.vm.setSort(value)
                        },
                        selected = sort == value,
                    )
                }
            }
        }
        BnIconButton(
            icon = if (list) R.drawable.ms_grid_view else R.drawable.ms_view_agenda,
            label = stringResource(if (list) R.string.library_layout_grid else R.string.library_layout_list),
            onClick = { actions.vm.setLayout(if (list) LibraryLayout.GRID else LibraryLayout.LIST) },
        )
        BnIconButton(R.drawable.ms_checklist, stringResource(R.string.library_action_select), onSelect, enabled = canSelect)
        if (current != null) {
            var menuOpen by remember { mutableStateOf(false) }
            Box {
                BnIconButton(R.drawable.ms_more_vert, stringResource(R.string.library_folder_options), { menuOpen = true })
                FolderMenu(menuOpen, { menuOpen = false }) { actions.onFolderAction(it, current) }
            }
        }
    }
    if (favoritesOnly || current == null) {
        PaneHeader(
            title = stringResource(if (favoritesOnly) R.string.library_nav_favorites else R.string.library_nav_notes),
            actions = { headerActions() },
        )
    } else {
        PaneHeaderRow(
            navigation = {
                BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), { nav.openFolder(current.parentId) })
            },
            actions = { headerActions() },
        ) {
            Breadcrumb(path, onRoot = { nav.openFolder(null) }, onFolder = { nav.openFolder(it.id) })
        }
    }
}

/** "Notizen › Uni › Analysis": every step but the last is a quiet link. */
@Composable
private fun Breadcrumb(path: List<FolderEntity>, onRoot: () -> Unit, onFolder: (FolderEntity) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    LaunchedEffect(path) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun crumb(label: String, onClick: () -> Unit) {
            Text(
                label,
                style = MaterialTheme.typography.headlineSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 4.dp),
            )
            BnIcon(R.drawable.ms_chevron_right, null, Modifier.size(20.dp), scheme.onSurfaceVariant)
        }
        crumb(stringResource(R.string.library_nav_notes), onRoot)
        path.dropLast(1).forEach { folder -> crumb(folder.name) { onFolder(folder) } }
        Text(
            path.last().name,
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Filters
// ---------------------------------------------------------------------------------------------

@Composable
private fun FilterRow(
    filter: DocumentFilter,
    tags: List<TagEntity>,
    onFilterChange: (DocumentFilter) -> Unit,
    onManageTags: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BnChip(stringResource(R.string.library_filter_all), selected = filter.type == null, onClick = { onFilterChange(filter.copy(type = null)) })
        listOf(
            DocumentType.NOTEBOOK to R.string.library_filter_notebooks,
            DocumentType.WHITEBOARD to R.string.library_filter_whiteboards,
            DocumentType.PDF to R.string.library_filter_pdfs,
        ).forEach { (type, label) ->
            BnChip(
                stringResource(label),
                selected = filter.type == type,
                onClick = {
                    haptics.tick()
                    onFilterChange(filter.copy(type = if (filter.type == type) null else type))
                },
            )
        }
        if (tags.isNotEmpty()) Spacer(Modifier.width(4.dp))
        tags.forEach { tag ->
            val selected = tag.id in filter.tagIds
            TagChip(tag, selected) {
                haptics.tick()
                onFilterChange(filter.copy(tagIds = if (selected) filter.tagIds - tag.id else filter.tagIds + tag.id))
            }
        }
        BnIconButton(
            icon = if (tags.isEmpty()) R.drawable.ms_new_label else R.drawable.ms_tune,
            label = stringResource(R.string.library_tags_manage),
            onClick = onManageTags,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            size = 40.dp,
            iconSize = 20.dp,
        )
    }
}

/** Chip in the kit's style whose mark is the tag's colour dot. */
@Composable
fun TagChip(tag: TagEntity, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(tag.name, style = MaterialTheme.typography.labelLarge, maxLines = 1) },
        modifier = modifier,
        leadingIcon = { ColorDot(BnPalette.tone(tag.colorIndex).accent) },
        shape = CircleShape,
        border = null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = BnTheme.card,
            labelColor = scheme.onSurface,
            selectedContainerColor = scheme.primary,
            selectedLabelColor = scheme.onPrimary,
        ),
    )
}

// ---------------------------------------------------------------------------------------------
// Selection
// ---------------------------------------------------------------------------------------------

/** Contextual bar of the multi-select mode; replaces the header while documents are selected. */
@Composable
private fun SelectionBar(
    documents: List<DocumentEntity>,
    total: Int,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    actions: LibraryActions,
    onDone: () -> Unit,
) {
    val chrome = LocalShellChrome.current
    val ids = remember(documents) { documents.mapTo(LinkedHashSet()) { it.id } }
    val any = documents.isNotEmpty()
    val single = documents.singleOrNull()
    val allFavorite = any && documents.all { it.favorite }
    val copyFormat = stringResource(R.string.library_copy_title)
    Box(Modifier.fillMaxWidth().padding(top = chrome.topPadding).padding(horizontal = chrome.contentPadding - 8.dp)) {
        Surface(shape = CircleShape, color = BnTheme.cardSelected, contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                BnIconButton(R.drawable.ms_close, stringResource(R.string.library_selection_close), onClose)
                Text(
                    pluralStringResource(R.plurals.library_selected, documents.size, documents.size),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                )
                BnIconButton(
                    icon = if (allFavorite) R.drawable.ms_star_fill else R.drawable.ms_star,
                    label = stringResource(if (allFavorite) R.string.library_action_unfavorite else R.string.library_action_favorite),
                    onClick = { actions.vm.setFavorite(ids, !allFavorite) },
                    enabled = any,
                )
                if (!chrome.compact) {
                    BnIconButton(R.drawable.ms_label, stringResource(R.string.library_action_tags), { actions.show(Overlay.EditTags(ids)) }, enabled = any)
                }
                BnIconButton(
                    R.drawable.ms_drive_file_move,
                    stringResource(R.string.library_action_move),
                    { actions.show(Overlay.MoveDocuments(ids, documents.map { it.folderId }.distinct().singleOrNull())) },
                    enabled = any,
                )
                BnIconButton(
                    R.drawable.ms_delete,
                    stringResource(R.string.library_action_trash),
                    {
                        actions.vm.trash(ids)
                        onDone()
                    },
                    enabled = any,
                )
                var more by remember { mutableStateOf(false) }
                Box {
                    BnIconButton(R.drawable.ms_more_vert, stringResource(R.string.action_more), { more = true })
                    LibraryMenu(more, { more = false }) {
                        @Composable
                        fun item(label: Int, icon: Int, enabled: Boolean = any, onClick: () -> Unit) {
                            LibraryMenuItem(
                                stringResource(label),
                                icon,
                                onClick = {
                                    more = false
                                    onClick()
                                },
                                enabled = enabled,
                            )
                        }
                        item(R.string.library_select_all, R.drawable.ms_select_all, enabled = documents.size < total, onClick = onSelectAll)
                        if (chrome.compact) item(R.string.library_action_tags, R.drawable.ms_label) { actions.show(Overlay.EditTags(ids)) }
                        item(R.string.action_rename, R.drawable.ms_edit, enabled = single != null) { single?.let { actions.show(Overlay.RenameDocument(it)) } }
                        item(R.string.library_action_color, R.drawable.ms_palette) {
                            actions.show(Overlay.CoverColor(ids, documents.map { it.coverColor }.distinct().singleOrNull()))
                        }
                        item(R.string.action_duplicate, R.drawable.ms_content_copy) {
                            actions.vm.duplicate(ids) { copyFormat.format(it) }
                            onDone()
                        }
                        item(R.string.library_action_export, R.drawable.ms_ios_share, enabled = single != null) { single?.let { actions.show(Overlay.Export(it)) } }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Empty states
// ---------------------------------------------------------------------------------------------

@Composable
private fun EmptyNotes(favoritesOnly: Boolean, filter: DocumentFilter, folderId: String?, actions: LibraryActions) {
    when {
        favoritesOnly -> EmptyState(
            icon = R.drawable.ms_star,
            title = stringResource(R.string.library_empty_favorites_title),
            message = stringResource(R.string.library_empty_favorites_text),
        )
        filter.isActive -> EmptyState(
            icon = R.drawable.ms_filter_list,
            title = stringResource(R.string.library_empty_filter_title),
            message = stringResource(R.string.library_empty_filter_text),
            action = {
                TextButton(onClick = { actions.nav.filter = DocumentFilter() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.library_filter_reset))
                }
            },
        )
        else -> EmptyState(
            icon = if (folderId == null) R.drawable.ms_note_stack else R.drawable.ms_folder_open,
            title = stringResource(if (folderId == null) R.string.library_empty_notes_title else R.string.library_empty_folder_title),
            message = stringResource(R.string.library_empty_notes_text),
            action = {
                FilledTonalButton(onClick = { actions.show(Overlay.NewNotebook(folderId)) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.library_new_notebook))
                }
            },
        )
    }
}
