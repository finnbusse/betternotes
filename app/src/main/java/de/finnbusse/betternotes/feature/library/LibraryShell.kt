package de.finnbusse.betternotes.feature.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnPane
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.IntegrityNotices
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.DragLabel
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.feature.library.components.LocalNow
import de.finnbusse.betternotes.feature.library.components.LocalShellChrome
import de.finnbusse.betternotes.feature.library.components.ShellChrome
import de.finnbusse.betternotes.feature.library.components.laidOutAhead
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.components.rememberNameOrder
import de.finnbusse.betternotes.feature.library.create.PdfImportSheet
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImport
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportSheet
import de.finnbusse.betternotes.feature.library.home.HomeScreen
import de.finnbusse.betternotes.feature.library.importing.PickedFiles
import de.finnbusse.betternotes.feature.library.notes.NotesScreen
import de.finnbusse.betternotes.feature.library.sheets.LibraryOverlays
import de.finnbusse.betternotes.feature.library.shell.ColumnAndPane
import de.finnbusse.betternotes.feature.library.shell.CompactNavBar
import de.finnbusse.betternotes.feature.library.shell.NavCollapsedWidth
import de.finnbusse.betternotes.feature.library.shell.NavColumn
import de.finnbusse.betternotes.feature.library.shell.NavEdge
import de.finnbusse.betternotes.feature.library.shell.NavExpandedWidth
import de.finnbusse.betternotes.feature.library.shell.rememberNavEdge
import de.finnbusse.betternotes.feature.library.trash.TrashScreen
import de.finnbusse.betternotes.feature.news.NewsAfterUpdate
import de.finnbusse.betternotes.feature.news.NewsScreen
import de.finnbusse.betternotes.feature.search.SearchScreen
import de.finnbusse.betternotes.feature.settings.SettingsScreen
import de.finnbusse.betternotes.feature.settings.TabletCopySheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Top-level destination outside the editor: adaptive navigation (a column on the backdrop on
 * tablets, a bottom bar plus drawer on compact windows) with the places Start and Notizen, the
 * search at their top right, Papierkorb and Einstellungen.
 *
 * @param onOpenDocument open a notebook / whiteboard / PDF in the editor, optionally at a page
 * @param onOpenHit the same for a search hit, with the words that were searched for
 * @param importPdfUri a file handed to the app by another app (VIEW/SEND intent) to import, or null
 * @param request what a widget or a launcher shortcut asked for, or null
 */
@Composable
fun LibraryShell(
    onOpenDocument: (docId: String, pageId: String?) -> Unit,
    onOpenHit: (docId: String, pageId: String?, query: String?) -> Unit = { docId, pageId, _ -> onOpenDocument(docId, pageId) },
    importPdfUri: Uri? = null,
    onImportHandled: () -> Unit = {},
    modifier: Modifier = Modifier,
    request: LibraryRequest? = null,
    onRequestHandled: () -> Unit = {},
) {
    val nav = rememberSaveable(saver = LibraryNavigator.Saver) { LibraryNavigator() }
    LibraryShell(nav, onOpenDocument, onOpenHit, importPdfUri, onImportHandled, modifier, request, onRequestHandled)
}

/** The shell around a given [nav] state (tests start it in any section). */
@Composable
internal fun LibraryShell(
    nav: LibraryNavigator,
    onOpenDocument: (docId: String, pageId: String?) -> Unit,
    onOpenHit: (docId: String, pageId: String?, query: String?) -> Unit = { docId, pageId, _ -> onOpenDocument(docId, pageId) },
    importPdfUri: Uri? = null,
    onImportHandled: () -> Unit = {},
    modifier: Modifier = Modifier,
    request: LibraryRequest? = null,
    onRequestHandled: () -> Unit = {},
) {
    val app = LocalAppContainer.current
    val vm: LibraryViewModel = viewModel(factory = LibraryViewModel.factory(app))
    val library by vm.data.collectAsStateWithLifecycle()
    val nameOrder = rememberNameOrder()
    // Everywhere the tags stand in the order of the folders and the notebooks.
    val data = remember(library, nameOrder) { library.copy(tags = library.tags.sortedWith(compareBy(nameOrder) { it.name })) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    val snackbar = remember { SnackbarHostState() }
    // What the start-up check found, failing saves and low storage. Notices about one page wait
    // for the editor, where that page is in view.
    IntegrityNotices(snackbar, accepts = { it.showsInLibrary })
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources

    val clock = LocalLibraryClock.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(clock.millis(), clock, vm, lifecycle) {
        // Only while somebody sees it, and no more often than some label changes: with nothing
        // written today that is once an hour. Half a minute is close enough for "5 min ago".
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.data.collectLatest { data ->
                while (true) {
                    val at = clock.millis()
                    value = at
                    val next = LibraryLogic.nextTimeLabel(at, data.documents.map { it.modifiedAt }, data.trash.mapNotNull { it.trashedAt }, clock.zone)
                    delay((next - at).coerceAtLeast(30_000))
                }
            }
        }
    }

    // One import for every kind of file: from the picker and from other apps (share / open with).
    // The folder outlives the app being put aside while the picker is open.
    var importFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var importOpen by rememberSaveable { mutableStateOf(false) }
    var restoreFrom by remember { mutableStateOf<Uri?>(null) }
    fun import(uris: List<Uri>, folderId: String?) = vm.importFiles(
        uris,
        folderId,
        onImported = { onOpenDocument(it, null) },
        onBackground = { importOpen = true },
        onBackup = {
            restoreFrom = it
            nav.open(LibrarySection.SETTINGS)
        },
    )
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { import(it, importFolder) }
    LaunchedEffect(importPdfUri) {
        if (importPdfUri != null) {
            import(listOf(importPdfUri), null)
            onImportHandled()
        }
    }

    // The background import is created here so a run the process did not finish is cleaned up early.
    remember(app) { GoodNotesImport.of(app) }
    var copiesOpen by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val drag = remember(vm) {
        LibraryDragState(onDrop = vm::drop, onEnterTarget = haptics::tick, onLanded = haptics::confirm)
    }

    LaunchedEffect(drag, data) { drag.heard(data) }
    DisposableEffect(drag, nav.section, nav.folderId) { onDispose(drag::leaveList) }

    val actions = remember(vm, nav) {
        LibraryActions(
            vm = vm,
            nav = nav,
            show = { overlay = it },
            openDocument = { onOpenDocument(it.id, null) },
            importFiles = { folderId ->
                importFolder = folderId
                runCatching { filePicker.launch(PickedFiles.PICKER_TYPES) }
            },
            showImport = { importOpen = true },
            bringBackNotebooks = { copiesOpen = true },
            drag = drag,
        )
    }

    LaunchedEffect(request) {
        if (request == null) return@LaunchedEffect
        overlay = null
        when (request) {
            is LibraryRequest.Notes -> nav.openFolder(request.folderId)
            LibraryRequest.Import -> actions.importFiles(null)
            LibraryRequest.Search -> {
                nav.searchesAnew = true
                nav.open(LibrarySection.SEARCH)
            }
        }
        onRequestHandled()
    }

    LaunchedEffect(vm) {
        vm.events.collect { event ->
            // What flies into a folder is above everything: the message would come up under it.
            snapshotFlow { drag.carried?.landing }.first { it == null }
            snackbar.currentSnackbarData?.dismiss()
            launch {
                val undoable = event is LibraryEvent.Trashed || (event is LibraryEvent.Moved && event.undo != null) || event is LibraryEvent.FolderMoved
                val inCopy = (event as? LibraryEvent.DeletedForever)?.inCopy == true || (event as? LibraryEvent.TrashEmptied)?.inCopy == true
                val undo = if (undoable) resources.getString(R.string.action_undo) else if (inCopy) resources.getString(R.string.trash_bring_back) else null
                val result = snackbar.showSnackbar(
                    message = event.message(resources),
                    actionLabel = undo,
                    duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    if (event is LibraryEvent.Trashed) {
                        actions.touch(event.ids)
                        vm.restore(event.ids, announce = false)
                    }
                    if (event is LibraryEvent.Moved && event.undo != null) {
                        actions.touch(event.undo.keys)
                        vm.undoMove(event.undo)
                    }
                    if (event is LibraryEvent.FolderMoved) vm.moveFolder(event.id, event.from, announce = false)
                    if (inCopy) copiesOpen = true
                }
            }
        }
    }

    // A folder that was deleted elsewhere must not stay open.
    LaunchedEffect(data.loaded, data.foldersById, nav.folderId) {
        val folderId = nav.folderId
        if (data.loaded && folderId != null && folderId !in data.foldersById && nav.section == LibrarySection.NOTES) nav.openFolder(null)
    }

    BackHandler(enabled = nav.canGoBack) { nav.back(data.foldersById) }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(BnTheme.backdrop)
            .onPreviewKeyEvent { event ->
                // Ctrl+F jumps to the search from anywhere in the library.
                if (event.type == KeyEventType.KeyDown && event.isCtrlPressed && event.key == Key.F) {
                    nav.open(LibrarySection.SEARCH)
                    true
                } else {
                    false
                }
            },
    ) {
        val widthClass = when {
            maxWidth < 600.dp -> WidthClass.COMPACT
            maxWidth < 840.dp -> WidthClass.MEDIUM
            else -> WidthClass.EXPANDED
        }
        val drawer = rememberDrawerState(DrawerValue.Closed)
        // The column is open by default where there is room; the user's choice wins.
        var railChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
        val expanded = railChoice ?: (widthClass == WidthClass.EXPANDED)
        val edge = rememberNavEdge(expanded)
        val chrome = remember(widthClass, drawer, edge) {
            if (widthClass == WidthClass.COMPACT) {
                ShellChrome(widthClass, openDrawer = { scope.launch { drawer.open() } })
            } else {
                ShellChrome(widthClass, paneAhead = { edge.ahead }, overhang = NavExpandedWidth - NavCollapsedWidth, spare = { edge.spare })
            }
        }
        val places = rememberSaveableStateHolder()
        val pane: @Composable (Modifier) -> Unit = { paneModifier ->
            BnPane(paneModifier) {
                Box(Modifier.laidOutAhead(chrome).fillMaxSize()) {
                    StepContent(nav.section) { section ->
                        // Coming back, a place looks as it was left.
                        places.SaveableStateProvider(section.name) {
                            when (section) {
                                LibrarySection.HOME -> HomeScreen(data, actions)
                                LibrarySection.NOTES -> NotesScreen(data, actions)
                                LibrarySection.SEARCH -> SearchScreen(
                                    onOpenHit,
                                    onBack = { nav.back(data.foldersById) },
                                    open = nav.section == LibrarySection.SEARCH,
                                    anew = nav.searchesAnew,
                                    onAnew = { nav.searchesAnew = false },
                                )
                                LibrarySection.TRASH -> TrashScreen(data, actions)
                                LibrarySection.SETTINGS -> StepContent(nav.showsNews, depth = { if (it) 1 else 0 }) { news ->
                                    places.SaveableStateProvider(if (news) "news" else "settings") {
                                        if (news) {
                                            NewsScreen(onBack = { nav.back(data.foldersById) })
                                        } else {
                                            SettingsScreen(restoreFrom, onRestoreHandled = { restoreFrom = null }, onNews = nav::openNews)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // In narrow panes a message would cover the + button of the notes: it sits above it there,
                    // elsewhere its middle is as high as that of the button.
                    val aboveButton = nav.section == LibrarySection.NOTES && widthClass != WidthClass.EXPANDED
                    BnSnackbarHost(
                        snackbar,
                        Modifier
                            .align(Alignment.BottomCenter)
                            .offset { IntOffset(chrome.paneAhead() / 2, 0) }
                            .padding(bottom = if (aboveButton) 92.dp else 32.dp),
                    )
                }
            }
        }
        val navColumn: @Composable (Modifier, NavEdge?, () -> Unit) -> Unit = { navModifier, navEdge, onNavigated ->
            NavColumn(
                data = data,
                nav = nav,
                expanded = navEdge == null || expanded,
                edge = navEdge,
                onToggle = { railChoice = !expanded },
                onNewFolder = { overlay = Overlay.NewFolder(null) },
                onManageTags = { overlay = Overlay.ManageTags },
                // In the drawer nothing can be dragged to it.
                drag = drag.takeIf { widthClass != WidthClass.COMPACT },
                modifier = navModifier,
                onNavigated = onNavigated,
            )
        }

        CompositionLocalProvider(LocalNow provides now, LocalShellChrome provides chrome) {
            if (widthClass == WidthClass.COMPACT) {
                ModalNavigationDrawer(
                    drawerState = drawer,
                    drawerContent = {
                        ModalDrawerSheet(
                            drawerState = drawer, // closes it on back
                            modifier = Modifier.width(304.dp),
                            drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
                            drawerContainerColor = BnTheme.backdrop,
                            drawerTonalElevation = 0.dp,
                        ) {
                            navColumn(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), null) { scope.launch { drawer.close() } }
                        }
                    },
                ) {
                    val density = LocalDensity.current
                    var barHeight by remember { mutableStateOf(0.dp) }
                    Column(Modifier.fillMaxSize()) {
                        pane(
                            Modifier
                                .weight(1f)
                                // The keyboard covers the bar first: what is above it makes room only for the rest.
                                .consumeWindowInsets(PaddingValues(bottom = barHeight))
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                                .padding(start = 8.dp, top = 8.dp, end = 8.dp),
                        )
                        CompactNavBar(nav, Modifier.onSizeChanged { barHeight = with(density) { it.height.toDp() } })
                    }
                }
            } else {
                ColumnAndPane(
                    edge,
                    column = { navColumn(Modifier.padding(top = 4.dp), edge) {} },
                    pane = { pane(Modifier) },
                    modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                )
            }

            DragLabel(drag)
            PdfImportSheet(vm, onPickAnother = { actions.importFiles(importFolder) })
            SheetHost(Unit.takeIf { importOpen }) { GoodNotesImportSheet(onDismiss = { importOpen = false }) }
            SheetHost(Unit.takeIf { copiesOpen }) { TabletCopySheet(offer = true, onDismiss = { copiesOpen = false }) }
            NewsAfterUpdate(
                isUsed = if (library.loaded) library.documents.isNotEmpty() || library.trash.isNotEmpty() else null,
                quiet = nav.section.isPlace && request == null && importPdfUri == null && overlay == null && !importOpen && !copiesOpen &&
                    drawer.isClosed && drag.carried == null && snackbar.currentSnackbarData == null,
                onAll = nav::openNews,
            )
            LibraryOverlays(overlay, data, actions, onDismiss = { overlay = null }, onOpenDocument = { onOpenDocument(it, null) })
        }
    }
}

private fun LibraryEvent.message(resources: android.content.res.Resources): String = when (this) {
    is LibraryEvent.Trashed -> resources.getQuantityString(R.plurals.library_msg_trashed, ids.size, ids.size)
    is LibraryEvent.Restored -> resources.getQuantityString(R.plurals.library_msg_restored, count, count, title)
    is LibraryEvent.DeletedForever -> resources.getQuantityString(if (inCopy) R.plurals.trash_msg_in_copy else R.plurals.library_msg_deleted, count, count)
    is LibraryEvent.ItemsRestored -> when {
        failed -> resources.getString(R.string.trash_msg_restore_failed)
        pages > 0 -> resources.getQuantityString(R.plurals.trash_msg_pages_restored, pages, pages, title)
        else -> resources.getQuantityString(R.plurals.trash_msg_recordings_restored, recordings, recordings, title)
    }
    is LibraryEvent.ItemsDeleted -> resources.getString(R.string.trash_msg_deleted)
    is LibraryEvent.TrashEmptied -> resources.getString(R.string.trash_msg_emptied)
    is LibraryEvent.Moved -> if (folderName != null) {
        resources.getQuantityString(R.plurals.library_msg_moved_to, count, count, folderName)
    } else {
        resources.getQuantityString(R.plurals.library_msg_moved_root, count, count)
    }
    is LibraryEvent.FolderMoved -> if (targetName != null) {
        resources.getString(R.string.library_msg_folder_moved_to, name, targetName)
    } else {
        resources.getString(R.string.library_msg_folder_moved_root, name)
    }
    is LibraryEvent.Duplicated -> resources.getQuantityString(R.plurals.library_msg_duplicated, count, count)
    is LibraryEvent.FolderDeleted -> if (trashedDocuments > 0) {
        resources.getQuantityString(R.plurals.library_msg_folder_deleted_docs, trashedDocuments, name, trashedDocuments)
    } else {
        resources.getString(R.string.library_msg_folder_deleted, name)
    }
    LibraryEvent.NotCreated -> resources.getString(R.string.library_msg_not_created)
    LibraryEvent.ExportSaved -> resources.getString(R.string.editor_export_saved)
}

private val IntegrityEvent.showsInLibrary: Boolean
    get() = when (this) {
        is IntegrityEvent.PageRestored, is IntegrityEvent.PageDamaged, is IntegrityEvent.PageFromNewerVersion -> false
        else -> true
    }
