package de.finnbusse.betternotes.feature.library.notes

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibraryLayout
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.MenuTile
import de.finnbusse.betternotes.feature.editor.chrome.TileRow
import de.finnbusse.betternotes.feature.editor.chrome.FadeEdge
import de.finnbusse.betternotes.feature.editor.chrome.fadingEdges
import de.finnbusse.betternotes.feature.library.DocumentFilter
import de.finnbusse.betternotes.feature.library.DragLogic
import de.finnbusse.betternotes.feature.library.FolderNode
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryDragState
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.Overlay
import de.finnbusse.betternotes.feature.library.components.CardGap
import de.finnbusse.betternotes.feature.library.components.ColorDot
import de.finnbusse.betternotes.feature.library.components.DocumentAction
import de.finnbusse.betternotes.feature.library.components.DocumentCard
import de.finnbusse.betternotes.feature.library.components.DocumentMenu
import de.finnbusse.betternotes.feature.library.components.DocumentRow
import de.finnbusse.betternotes.feature.library.components.FolderMenu
import de.finnbusse.betternotes.feature.library.components.FolderRow
import de.finnbusse.betternotes.feature.library.components.HeaderButton
import de.finnbusse.betternotes.feature.library.components.LibraryMenu
import de.finnbusse.betternotes.feature.library.components.LibraryMenuChoice
import de.finnbusse.betternotes.feature.library.components.LibraryMenuItem
import de.finnbusse.betternotes.feature.library.components.LibraryMenuLabel
import de.finnbusse.betternotes.feature.library.components.LibraryPopover
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.PaneEmptyState
import de.finnbusse.betternotes.feature.library.components.PaneHeaderRow
import de.finnbusse.betternotes.feature.library.components.PaneMiddleFoot
import de.finnbusse.betternotes.feature.library.components.PaneTitle
import de.finnbusse.betternotes.feature.library.components.SearchAndOptions
import de.finnbusse.betternotes.feature.library.components.atPaneEnd
import de.finnbusse.betternotes.feature.library.components.filterLabel
import de.finnbusse.betternotes.feature.library.components.folderCards
import de.finnbusse.betternotes.feature.library.components.overhanging
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.components.rememberNameOrder
import de.finnbusse.betternotes.feature.library.components.toPaneEnd
import de.finnbusse.betternotes.feature.library.create.CreateFabMenu
import de.finnbusse.betternotes.feature.library.dragScroll
import de.finnbusse.betternotes.feature.library.folderDropTarget
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportRow
import de.finnbusse.betternotes.feature.library.sheets.onFolderAction
import de.finnbusse.betternotes.feature.library.sheets.rememberDocumentActionHandler

/**
 * The notes browser: breadcrumb, type and tag filters, and folders and documents as cards of one
 * adaptive grid or rows of one list, with a context menu per item and a multi-select mode.
 */
@Composable
fun NotesScreen(data: LibraryData, actions: LibraryActions, modifier: Modifier = Modifier) {
    val nav = actions.nav
    val vm = actions.vm
    val chrome = LocalShellChrome.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val nameOrder = rememberNameOrder()

    val folderId = nav.folderId
    val filter = nav.filter
    val list = settings.libraryLayout == LibraryLayout.LIST
    val documents = remember(data, folderId, filter, settings.librarySort, nameOrder) {
        LibraryLogic.visibleDocuments(data, folderId, filter, settings.librarySort, nameOrder)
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
        if (!visible.containsAll(selected)) {
            selected = selected intersect visible
            // All of them are gone: what was to be done is done.
            if (selected.isEmpty()) selecting = false
        }
    }
    LaunchedEffect(folderId) { leaveSelection() }
    BackHandler(enabled = selecting) { leaveSelection() }

    var fabOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = fabOpen) { fabOpen = false }

    val onDocumentAction = rememberDocumentActionHandler(actions) { doc ->
        selecting = true
        selected = setOf(doc.id)
    }

    // Going into a folder and back, the list is where it was; a folder left upwards starts anew.
    val positions = rememberSaveableStateHolder()
    val stands = remember { HashMap<String?, Stand>() }
    var openPath by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(folderId, data.foldersById) {
        val path = LibraryLogic.folderPath(folderId, data.foldersById).map { it.id }
        for (left in openPath - path.toSet()) {
            positions.removeState(Place(left, list = false).key)
            positions.removeState(Place(left, list = true).key)
            stands -= left
        }
        openPath = path
    }

    val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val slow = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // The bar goes with what it says: once none of the chosen ones is here any more, the selection is over.
            val chosen = if (selecting) documents.filter { it.id in selected } else null
            StepContent(chosen?.takeIf { it.isNotEmpty() || selected.isEmpty() }, contentKey = { it != null }) { chosen ->
                if (chosen != null) {
                    SelectionBar(
                        documents = chosen,
                        total = documents.size,
                        onClose = leaveSelection,
                        onSelectAll = { selected = documents.mapTo(LinkedHashSet()) { it.id } },
                        actions = actions,
                        onDone = leaveSelection,
                    )
                } else {
                    BrowserHeader(data, actions, folderId, settings.librarySort, list, canSelect = documents.isNotEmpty()) { selecting = true }
                }
            }
            if (data.loaded) {
                StepContent(
                    Place(folderId, list, filter),
                    depth = { LibraryLogic.folderPath(it.folderId, data.foldersById).size },
                    contentKey = { it.key },
                ) { place ->
                    positions.SaveableStateProvider(place.key) {
                        NotesGrid(
                            data = data,
                            actions = actions,
                            place = place,
                            stands = stands,
                            selecting = selecting,
                            selected = selected,
                            onSelected = { selected = it },
                            onDocumentAction = onDocumentAction,
                        )
                    }
                }
            } else {
                DelayedLoading(Modifier.fillMaxSize())
            }
        }

        AnimatedVisibility(visible = fabOpen, enter = fadeIn(slow), exit = fadeOut(fast)) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(BnTheme.pane.copy(alpha = 0.8f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { fabOpen = false },
            )
        }
        AnimatedVisibility(
            // Out of the way while something is dragged: a folder may lie under it.
            visible = !selecting && actions.drag?.payload == null,
            modifier = Modifier.align(Alignment.BottomEnd).atPaneEnd(chrome),
            enter = fadeIn(slow),
            exit = fadeOut(fast),
        ) {
            CreateFabMenu(
                expanded = fabOpen,
                onExpandedChange = { fabOpen = it },
                onNotebook = { actions.show(Overlay.NewNotebook(folderId)) },
                onWhiteboard = { actions.show(Overlay.NewWhiteboard(folderId)) },
                onImport = { actions.importFiles(folderId) },
                onFolder = { actions.show(Overlay.NewFolder(folderId)) },
                // The button's edge lines up with the content edge, clear of the pane's corner.
                modifier = Modifier.padding(end = chrome.contentPadding - 16.dp, bottom = chrome.contentPadding - 8.dp),
            )
        }
    }
}

/** What a list shows: a folder (null = top level) as cards or as a [list], narrowed by [filter]. */
private data class Place(val folderId: String?, val list: Boolean, val filter: DocumentFilter = DocumentFilter()) {
    /** Another folder or layout is another list; a filter works in the one that is there. */
    val key: String get() = (if (list) "rows " else "cards ") + folderId.orEmpty()
}

/** Where the list of a folder stands, for its other layout to go on there. */
private class Stand(val list: Boolean, val grid: LazyGridState)

/** What is in [place]: pinned notebooks, folders, the other notebooks. */
@Composable
private fun NotesGrid(
    data: LibraryData,
    actions: LibraryActions,
    place: Place,
    stands: MutableMap<String?, Stand>,
    selecting: Boolean,
    selected: Set<String>,
    onSelected: (Set<String>) -> Unit,
    onDocumentAction: (DocumentAction, DocumentEntity) -> Unit,
) {
    val nav = actions.nav
    val chrome = LocalShellChrome.current
    val settings by actions.vm.settings.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val nameOrder = rememberNameOrder()
    val folderId = place.folderId
    val filter = place.filter
    val list = place.list
    val documents = remember(data, folderId, filter, settings.librarySort, nameOrder) {
        LibraryLogic.visibleDocuments(data, folderId, filter, settings.librarySort, nameOrder)
    }
    val folders: List<FolderNode> = remember(data.folders, data.documents, folderId, filter, nameOrder) {
        if (filter.isActive) {
            emptyList()
        } else {
            val tree = LibraryLogic.buildFolderTree(data.folders, data.documents, nameOrder)
            if (folderId == null) tree else LibraryLogic.findNode(tree, folderId)?.children.orEmpty()
        }
    }
    val pinned = remember(documents) { documents.takeWhile { it.favorite } }
    val others = remember(documents) { documents.drop(pinned.size) }
    val rows = documents.size + folders.size
    val drag = actions.drag

    val document: @Composable LazyGridItemScope.(DocumentEntity, Int) -> Unit = { doc, position ->
        val isSelected = doc.id in selected
        val onClick = {
            if (selecting) {
                haptics.tick()
                onSelected(if (isSelected) selected - doc.id else selected + doc.id)
            } else {
                actions.openDocument(doc)
            }
        }
        val folderName = if (filter.isActive) data.foldersById[doc.folderId]?.name else null
        val dragPayload = { DragLogic.payload(doc.id, selecting, selected, documents) }
        val menu: @Composable (Boolean, () -> Unit) -> Unit = { expanded, dismiss ->
            DocumentMenu(doc, expanded, dismiss, { onDocumentAction(it, doc) })
        }
        if (list) {
            DocumentRow(
                doc = doc,
                tags = data.tagsOf(doc.id),
                onClick = onClick,
                modifier = moving(actions.above(doc.id)).toPaneEnd(chrome).padding(bottom = 2.dp).clip(rowShape(position, rows)),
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
                modifier = moving(actions.above(doc.id)).padding(bottom = CardGap),
                selected = isSelected,
                selecting = selecting,
                folderName = folderName,
                menu = menu,
                drag = drag,
                dragPayload = dragPayload,
            )
        }
    }
    fun LazyGridScope.documents(part: List<DocumentEntity>, before: Int) = itemsIndexed(
        part,
        key = { _, doc -> doc.id },
        span = { _, _ -> if (list) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
        contentType = { _, _ -> if (list) "row" else "card" },
    ) { index, doc -> document(doc, before + index) }

    val grid = rememberLazyGridState()
    remember(grid) {
        // Cards and rows stand in the same order.
        val other = stands[folderId]?.takeIf { it.list != list }?.grid
        if (other != null) {
            Snapshot.withoutReadObservation { other.firstVisibleItemIndex to other.firstVisibleItemScrollOffset }.let { (index, offset) ->
                // What is above the notebooks looks the same in both.
                grid.requestScrollToItem(index, if (index < ItemsAbove) offset else 0)
            }
        }
        grid
    }
    LaunchedEffect(grid) { stands[folderId] = Stand(list, grid) }
    val rest = remember { Rest() }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(chrome.cardWidth),
        state = grid,
        modifier = Modifier.fillMaxSize().then(rest.ofList).overhanging(chrome).dragScroll(drag, grid),
        contentPadding = PaddingValues(start = chrome.contentPadding, end = chrome.contentPadding + chrome.overhang, bottom = ListFoot),
        horizontalArrangement = Arrangement.spacedBy(CardGap),
    ) {
        item(key = "goodnotes", span = { GridItemSpan(maxLineSpan) }, contentType = "goodnotes") {
            GoodNotesImportRow(onOpen = actions.showImport, modifier = Modifier.then(rest.underImport).toPaneEnd(chrome).padding(bottom = 12.dp))
        }
        item(key = "filters", span = { GridItemSpan(maxLineSpan) }, contentType = "filters") {
            FilterRow(filter, data.tags, { nav.filter = it }, { actions.show(Overlay.ManageTags) }, Modifier.then(rest.underFilters).toPaneEnd(chrome).padding(bottom = 16.dp))
        }
        documents(pinned, 0)
        if (list) {
            itemsIndexed(
                folders,
                key = { _, node -> "f:" + node.folder.id },
                span = { _, _ -> GridItemSpan(maxLineSpan) },
                contentType = { _, _ -> "folder row" },
            ) { index, node ->
                FolderRow(
                    node = node,
                    papers = data.folderPapers[node.folder.id].orEmpty(),
                    onClick = { nav.openFolder(node.folder.id) },
                    modifier = moving().toPaneEnd(chrome).padding(bottom = 2.dp).clip(rowShape(pinned.size + index, rows)),
                    menu = { expanded, dismiss -> FolderMenu(expanded, dismiss) { actions.onFolderAction(it, node.folder) } },
                    drag = drag,
                    folders = data.folders,
                    selecting = selecting,
                )
            }
        } else {
            folderCards(folders, data, actions, selecting)
        }
        documents(others, pinned.size + folders.size)
        item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
            // It comes up in its place, and gives way to the first notebook like the rest of the list.
            val way = if (rows == 0) Modifier.animateItem(placementSpec = null) else moving()
            StepContent(if (rows == 0) filter else null, way, contentKey = { it?.isActive }) { nothingFor ->
                // The list ends further down than the other screens, whose middle this is, and begins with the filters.
                if (nothingFor != null) EmptyNotes(nothingFor, data, folderId, actions, rest.taken.padding(bottom = 64.dp + PaneMiddleFoot - ListFoot))
            }
        }
    }
}

/** The running import and the filters. */
private const val ItemsAbove = 2

/** Room for the button at the end of the list. */
private val ListFoot = 104.dp

/** What the running import and the filters leave of the list, for what stands in the middle of it. */
private class Rest {
    private val list = mutableIntStateOf(0)
    private val import = mutableIntStateOf(0)
    private val filters = mutableIntStateOf(0)

    /** Known before anything in the list is measured. */
    val ofList = Modifier.layout { measurable, constraints ->
        list.intValue = constraints.maxHeight
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    val underImport = under(import)
    val underFilters = under(filters)

    /** At least as high as what is left. */
    val taken = Modifier.layout { measurable, constraints ->
        val height = (list.intValue - import.intValue - filters.intValue - ListFoot.roundToPx()).coerceAtLeast(0)
        val placeable = measurable.measure(constraints.copy(minHeight = height))
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    private fun under(height: MutableIntState) = Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        height.intValue = placeable.height
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}

/** The rows of the list look like one group: round at its ends, almost square between. */
private fun rowShape(position: Int, count: Int): Shape {
    val top = if (position == 0) 20.dp else 6.dp
    val bottom = if (position == count - 1) 20.dp else 6.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

// ---------------------------------------------------------------------------------------------
// Header
// ---------------------------------------------------------------------------------------------

@Composable
private fun BrowserHeader(
    data: LibraryData,
    actions: LibraryActions,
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
        var folderOpen by remember { mutableStateOf(false) }
        SearchAndOptions(onSearch = { nav.open(LibrarySection.SEARCH) }) { expanded, dismiss ->
            ListOptions(
                expanded = expanded,
                onDismiss = dismiss,
                sort = sort,
                list = list,
                canSelect = canSelect,
                onSelect = onSelect,
                actions = actions,
                onFolder = if (current != null) ({ folderOpen = true }) else null,
            )
            if (current != null) FolderMenu(folderOpen, { folderOpen = false }) { actions.onFolderAction(it, current) }
        }
    }
    val openDrawer = LocalShellChrome.current.openDrawer
    // Stands still from folder to folder. On a phone it takes the place of the menu button.
    val leading: @Composable () -> Unit = {
        StepContent(current, contentKey = { it != null }) { folder ->
            if (folder != null) {
                // The button leads out of the folder, also for what is dropped on it.
                HeaderButton(
                    R.drawable.ms_arrow_back,
                    stringResource(R.string.action_back),
                    { nav.openFolder(folder.parentId) },
                    Modifier.dropMark(actions.drag, folder.parentId, CircleShape),
                )
            } else if (openDrawer != null) {
                HeaderButton(R.drawable.ic_menu_short, stringResource(R.string.library_nav_open), openDrawer)
            }
        }
    }
    PaneHeaderRow(
        navigation = leading.takeIf { openDrawer != null },
        actions = {
            Spacer(Modifier.width(12.dp))
            headerActions()
        },
    ) {
        StepContent(path, depth = { it.size }, contentKey = { it.lastOrNull()?.id }) { steps ->
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                if (steps.isEmpty()) {
                    PaneTitle(stringResource(R.string.library_nav_notes))
                } else {
                    // Beside the button that is laid over it where the top level has none.
                    Box(Modifier.padding(start = if (openDrawer == null) 60.dp else 0.dp)) { Breadcrumb(steps, actions.drag, onOpen = nav::openFolder) }
                }
            }
        }
        if (openDrawer == null) leading()
    }
}

/** What can be done with the list as a whole: select, grid or list, the folder itself, and the order. */
@Composable
private fun ListOptions(
    expanded: Boolean,
    onDismiss: () -> Unit,
    sort: LibrarySort,
    list: Boolean,
    canSelect: Boolean,
    onSelect: () -> Unit,
    actions: LibraryActions,
    onFolder: (() -> Unit)?,
) {
    fun pick(action: () -> Unit): () -> Unit = {
        onDismiss()
        action()
    }
    LibraryPopover(expanded, onDismiss) {
        TileRow {
            MenuTile(R.drawable.ms_checklist, stringResource(R.string.library_action_select), pick(onSelect), enabled = canSelect)
            MenuTile(
                if (list) R.drawable.ms_grid_view else R.drawable.ms_view_agenda,
                stringResource(if (list) R.string.library_layout_grid_short else R.string.library_layout_list_short),
                pick { actions.vm.setLayout(if (list) LibraryLayout.GRID else LibraryLayout.LIST) },
                description = stringResource(if (list) R.string.library_layout_grid else R.string.library_layout_list),
            )
            if (onFolder != null) {
                MenuTile(
                    R.drawable.ms_folder,
                    stringResource(R.string.library_field_folder),
                    pick(onFolder),
                    description = stringResource(R.string.library_folder_options),
                )
            }
        }
        LibraryMenuLabel(stringResource(R.string.library_sort))
        BnListGroup {
            LibraryMenuChoice(stringResource(R.string.library_sort_modified), sort == LibrarySort.MODIFIED, pick { actions.vm.setSort(LibrarySort.MODIFIED) })
            LibraryMenuChoice(stringResource(R.string.library_sort_created), sort == LibrarySort.CREATED, pick { actions.vm.setSort(LibrarySort.CREATED) })
            LibraryMenuChoice(stringResource(R.string.library_sort_title), sort == LibrarySort.TITLE, pick { actions.vm.setSort(LibrarySort.TITLE) })
        }
    }
}

/** Takes what is dropped here into [folderId], and shows it while something is held above. */
@Composable
private fun Modifier.dropMark(drag: LibraryDragState?, folderId: String?, shape: Shape): Modifier {
    val over = drag?.isOver(folderId) == true
    val color by animateColorAsState(
        if (over) BnTheme.cardSelected else BnTheme.cardSelected.copy(alpha = 0f),
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "drop",
    )
    return folderDropTarget(drag, folderId).background(color, shape)
}

/** "Notizen › Uni › Analysis": every step but the last is a quiet link, and takes what is dropped on it. */
@Composable
private fun Breadcrumb(path: List<FolderEntity>, drag: LibraryDragState?, onOpen: (folderId: String?) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    // Opens at its end: the folder one is in is always to be read.
    val scroll = rememberScrollState(Int.MAX_VALUE)
    LaunchedEffect(path) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fadingEdges(scroll).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun crumb(label: String, folderId: String?) {
            Text(
                label,
                style = MaterialTheme.typography.headlineSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier
                    .dropMark(drag, folderId, RoundedCornerShape(12.dp))
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpen(folderId) }
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            )
            BnIcon(R.drawable.ms_chevron_right, null, Modifier.size(20.dp), scheme.onSurfaceVariant)
        }
        crumb(stringResource(R.string.library_nav_notes), null)
        path.dropLast(1).forEach { folder -> crumb(folder.name, folder.id) }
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
    val scroll = rememberScrollState()
    Row(
        modifier.fadingEdges(scroll).horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BnChip(stringResource(R.string.library_filter_all), selected = !filter.isActive, onClick = { onFilterChange(DocumentFilter()) })
        DocumentType.entries.forEach { type ->
            BnChip(
                stringResource(filterLabel(type)),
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
            // A tag opened from the menu must be in sight here, or the list below explains nothing.
            val sight = remember { BringIntoViewRequester() }
            LaunchedEffect(selected) { if (selected) sight.bringIntoView() }
            TagChip(tag, selected, Modifier.bringsIntoSight(sight)) {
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

/** What [sight] brings into view in a row with [fadingEdges] is clear of the fade. */
private fun Modifier.bringsIntoSight(sight: BringIntoViewRequester): Modifier = this
    .layout { measurable, constraints ->
        val fade = FadeEdge.roundToPx()
        val chip = measurable.measure(constraints.offset(horizontal = 2 * fade))
        layout(chip.width - 2 * fade, chip.height) { chip.place(-fade, 0) }
    }
    .bringIntoViewRequester(sight)
    .padding(horizontal = FadeEdge)

/** Chip in the kit's style whose mark is the tag's colour dot. */
@Composable
fun TagChip(tag: TagEntity, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(tag.name, style = MaterialTheme.typography.labelLarge, maxLines = 1) },
        modifier = modifier,
        leadingIcon = { ColorDot(BnPalette.tone(tag.colorIndex).accent, Modifier.padding(start = 4.dp)) },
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
    val allPinned = any && documents.all { it.favorite }
    val copyFormat = stringResource(R.string.library_copy_title)
    val haptics = rememberHaptics()
    Box(Modifier.toPaneEnd(chrome).padding(top = chrome.topPadding, bottom = chrome.headerGap).padding(horizontal = chrome.contentPadding - 8.dp)) {
        Surface(shape = CircleShape, color = BnTheme.cardSelected, contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                BnIconButton(R.drawable.ms_close, stringResource(R.string.library_selection_close), onClose)
                Text(
                    if (any) pluralStringResource(R.plurals.library_selected, documents.size, documents.size) else stringResource(R.string.library_action_select),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                BnIconButton(
                    icon = if (allPinned) R.drawable.ms_keep_fill else R.drawable.ms_keep,
                    label = stringResource(if (allPinned) R.string.library_action_unpin else R.string.library_action_pin),
                    onClick = {
                        haptics.toggle(!allPinned)
                        actions.setPinned(ids, !allPinned)
                    },
                    enabled = any,
                )
                if (!chrome.compact) {
                    BnIconButton(R.drawable.ms_label, stringResource(R.string.library_action_tags), { actions.show(Overlay.EditTags(ids)) }, enabled = any)
                }
                BnIconButton(
                    R.drawable.ms_drive_file_move,
                    stringResource(R.string.library_action_move),
                    {
                        val places = documents.map { it.folderId }.distinct()
                        actions.show(Overlay.MoveDocuments(ids, places.singleOrNull(), apart = places.size > 1))
                    },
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
                        item(R.string.action_duplicate, R.drawable.ms_library_add) {
                            actions.vm.duplicate(ids) { copyFormat.format(it) }
                            onDone()
                        }
                        item(R.string.action_share, R.drawable.ms_ios_share, enabled = single != null) { single?.let { actions.show(Overlay.Export(it)) } }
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
private fun EmptyNotes(filter: DocumentFilter, data: LibraryData, folderId: String?, actions: LibraryActions, modifier: Modifier) {
    // Only a tag was asked for, and it is not that the other notebooks are somewhere else.
    val unused = filter.type == null && filter.tagIds.size == 1 && data.documents.none { doc -> data.tagsOf(doc.id).any { it.id in filter.tagIds } }
    when {
        filter.isActive -> PaneEmptyState(
            modifier = modifier,
            icon = R.drawable.ms_filter_list,
            title = stringResource(R.string.library_empty_filter_title),
            message = stringResource(if (unused) R.string.library_empty_tag_text else R.string.library_empty_filter_text),
            action = {
                TextButton(onClick = { actions.nav.filter = DocumentFilter() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.library_filter_reset))
                }
            },
        )
        else -> PaneEmptyState(
            modifier = modifier,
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
