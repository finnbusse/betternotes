package de.finnbusse.betternotes.feature.editor.chrome

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.EarlierState
import de.finnbusse.betternotes.core.data.PageDeletion
import de.finnbusse.betternotes.core.data.PageRepository
import de.finnbusse.betternotes.core.data.PageTransfer
import de.finnbusse.betternotes.core.data.PaperBefore
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.ui.PageThumbnail
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.library.components.SelectionMark
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.pdf.TocEntry
import de.finnbusse.betternotes.feature.pdf.currentTocEntry
import de.finnbusse.betternotes.feature.pdf.tableOfContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [pages] without [ids]; never empty: deleting everything leaves room for one fresh page. */
internal fun deletionLeavesEmpty(pages: List<PageEntity>, ids: Collection<String>): Boolean = pages.all { it.id in ids }

/** Moves the element at [from] to [to] (both clamped). */
internal fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    if (from !in indices) return this
    val list = toMutableList()
    val item = list.removeAt(from)
    list.add(to.coerceIn(0, list.size), item)
    return list
}

/**
 * Page management of one notebook behind the overview: thin, main-safe wrappers around the
 * repositories. Ids of pages that are not in this notebook are left alone, whatever asked for them.
 */
@Stable
internal class PageActions(private val app: AppContainer, private val docId: String) {
    suspend fun add(position: Int, spec: PageSpec? = null): PageEntity = app.pages.addPage(docId, position, spec)

    suspend fun duplicate(ids: List<String>) {
        // Back to front so earlier copies do not shift the positions of later sources.
        app.pages.getPages(docId).filter { it.id in ids }.sortedByDescending { it.position }.forEach { app.pages.duplicatePage(it.id) }
    }

    /**
     * Moves pages to the trash; a notebook never ends up empty – a fresh blank page takes their
     * place. [PageRepository.restorePages] takes it back.
     */
    suspend fun delete(ids: List<String>): PageDeletion {
        // Text that is just being typed on one of them is part of what goes into the trash.
        SharedPages.finishTyping(docId, ids)
        return app.pages.deletePages(docId, ids, leaveOne = app.pages.defaultSpec(docId, app.pages.getPages(docId).size))
    }

    suspend fun move(id: String, to: Int) {
        val from = app.pages.getPages(docId).indexOfFirst { it.id == id }
        if (from >= 0) app.pages.movePage(docId, from, to)
    }

    suspend fun setBookmarked(ids: List<String>, bookmarked: Boolean) = ids.forEach { app.pages.setBookmarked(it, bookmarked, docId) }

    /** Returns the pages as they were. */
    suspend fun changePaper(ids: List<String>, spec: PageSpec, resize: Boolean): List<PageEntity> = app.pages.updatePaper(
        ids = ids,
        template = spec.template,
        paperColor = spec.paperColor,
        spacing = spec.spacing,
        width = spec.width.takeIf { resize },
        height = spec.height.takeIf { resize },
        docId = docId,
    )

    suspend fun importPdf(position: Int, uri: Uri, onProgress: (Float) -> Unit): ImportResult =
        app.pdfImporter.insertIntoDocument(docId, position, uri, onProgress)

    /** Moves or copies [ids] (in their order) to the end of [targetDocId]. */
    suspend fun transfer(ids: List<String>, targetDocId: String, move: Boolean): PageTransfer {
        SharedPages.finishTyping(docId, ids)
        return app.pages.transferPages(docId, ids, targetDocId, move)
    }
}

/**
 * Shows [message] about a finished transfer with an undo action; undoing a move brings the pages
 * back to their old places, undoing a copy removes the copies.
 */
internal suspend fun offerTransferUndo(
    snackbar: SnackbarHostState,
    pages: PageRepository,
    transfer: PageTransfer,
    message: String,
    undoLabel: String,
    failedMessage: String,
) {
    snackbar.currentSnackbarData?.dismiss()
    val result = snackbar.showSnackbar(message, actionLabel = undoLabel, duration = SnackbarDuration.Long)
    if (result != SnackbarResult.ActionPerformed) return
    try {
        pages.undoTransfer(transfer)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        snackbar.showSnackbar(failedMessage)
    }
}

/** How the overview is presented. */
internal sealed interface OverviewLayout {
    /** The bottom sheet of narrow windows. */
    data object Sheet : OverviewLayout

    /** The side panel of wide windows: a narrow strip of thumbnails, or a grid when [expanded]; [place] says how wide it is. */
    data class Panel(val expanded: Boolean, val place: PagePanelLayout? = null, val onToggleExpanded: () -> Unit) : OverviewLayout
}

/** One action on the selected pages. */
internal class SelectionAction(@DrawableRes val icon: Int, val label: String, val destructive: Boolean = false, val onClick: () -> Unit)

/** Splits [actions] into those shown as buttons in [slots] places and those behind a "more" button. */
internal fun <T> splitForSlots(actions: List<T>, slots: Int): Pair<List<T>, List<T>> {
    if (actions.size <= slots) return actions to emptyList()
    val inline = (slots - 1).coerceAtLeast(0)
    return actions.take(inline) to actions.drop(inline)
}

/** The range of grid items that are completely visible, or null before the first layout. */
internal fun fullyVisibleItems(info: LazyGridLayoutInfo): IntRange? {
    val end = info.viewportEndOffset - info.afterContentPadding
    val start = info.viewportStartOffset + info.beforeContentPadding
    val items = info.visibleItemsInfo.filter { it.offset.y >= start - 1 && it.offset.y + it.size.height <= end + 1 }
    if (items.isEmpty()) return null
    return items.first().index..items.last().index
}

/** Where the overview scrolls so the current item [index] can be seen; null = it already is (or there is none). */
internal fun currentItemScrollTarget(index: Int, fullyVisible: IntRange?): Int? =
    if (index < 0 || (fullyVisible != null && index in fullyVisible)) null else index

@Composable
internal fun importFailureMessage(reason: ImportFailure): String = stringResource(
    when (reason) {
        ImportFailure.PASSWORD_PROTECTED -> R.string.editor_pdf_failed_password
        ImportFailure.UNREADABLE -> R.string.editor_pdf_failed_unreadable
        ImportFailure.IO -> R.string.editor_pdf_failed_io
    },
)

private sealed interface OverviewMode {
    data object Grid : OverviewMode
    data object NewPagePaper : OverviewMode
    data class ChangePaper(val ids: List<String>) : OverviewMode

    /** The table of contents of the PDF pages. */
    data object Contents : OverviewMode

    data class EarlierStates(val pageId: String) : OverviewMode
}

/**
 * The page overview: adaptive grid of thumbnails with page numbers and bookmark flags. Tap
 * jumps, long-press drags to reorder, "Select" switches to multi-select with duplicate / paper /
 * export / delete. Pages are added from the split button (blank, with chosen paper, from a PDF).
 */
@Composable
internal fun PageOverviewSheet(
    docId: String,
    pages: List<PageEntity>,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onJump: (Int) -> Unit,
    onExport: (List<String>) -> Unit,
    onTransferred: (PageTransfer, String) -> Unit = { _, _ -> },
) {
    EditorSheet(onDismiss) {
        PageOverviewContent(docId, pages, currentIndex, onJump, onExport, onTransferred = onTransferred)
    }
}

@Composable
internal fun PageOverviewContent(
    docId: String,
    pages: List<PageEntity>,
    currentIndex: Int,
    onJump: (Int) -> Unit,
    onExport: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    initialSelection: Set<String>? = null,
    /** The table of contents to show; null = read it from the PDFs behind [pages]. */
    contents: List<TocEntry>? = null,
    initialContents: Boolean = false,
    layout: OverviewLayout = OverviewLayout.Sheet,
    /** Pages were moved or copied to another notebook; the message describes it. */
    onTransferred: (PageTransfer, String) -> Unit = { _, _ -> },
    /** The current view needs more width than the narrow panel (paper chooser, contents). */
    onNeedsRoom: (Boolean) -> Unit = {},
    /** Whose pages these are, where two notebooks are in sight. */
    name: String? = null,
) {
    // Outside the key: the picker is still open when the other pane becomes the active one, and
    // its PDF goes into the notebook that asked for it.
    val pickPdf = rememberPdfPagesPicker(PdfInserts.of(LocalAppContainer.current))
    // One name makes way for the other: it is the same place, whichever notebook has the panel.
    val heading = remember { movableContentOf { of: String? -> PanelName(of) } }
    // Selection, dialogs and inner views belong to one notebook: the other pane of the split view
    // starts with none of them.
    key(docId) {
        NotebookOverview(docId, pages, currentIndex, onJump, onExport, modifier, initialSelection, contents, initialContents, layout, onTransferred, onNeedsRoom, pickPdf) { heading(name) }
    }
}

/** Picks a PDF whose pages go to a place in a notebook; returns what asks for one. */
@Composable
private fun rememberPdfPagesPicker(inserts: PdfInserts): (docId: String, position: Int) -> Unit {
    var askedBy by rememberSaveable { mutableStateOf<String?>(null) }
    var askedAt by rememberSaveable { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val docId = askedBy
        askedBy = null
        if (uri != null && docId != null) inserts.add(docId, askedAt, uri)
    }
    return remember(launcher) {
        { docId, position ->
            askedBy = docId
            askedAt = position
            launcher.launch(arrayOf("application/pdf"))
        }
    }
}

/** The overview of the one notebook [docId]; everything remembered here is about it. */
@Composable
private fun NotebookOverview(
    docId: String,
    pages: List<PageEntity>,
    currentIndex: Int,
    onJump: (Int) -> Unit,
    onExport: (List<String>) -> Unit,
    modifier: Modifier,
    initialSelection: Set<String>?,
    contents: List<TocEntry>?,
    initialContents: Boolean,
    layout: OverviewLayout,
    onTransferred: (PageTransfer, String) -> Unit,
    onNeedsRoom: (Boolean) -> Unit,
    onPickPdf: (docId: String, position: Int) -> Unit,
    name: @Composable () -> Unit,
) {
    val app = LocalAppContainer.current
    val actions = remember(app, docId) { PageActions(app, docId) }
    // What was confirmed for the notebook runs to its end, even when the overview closes or turns
    // to the other notebook meanwhile.
    fun change(block: suspend CoroutineScope.() -> Unit) = app.scope.launch(Dispatchers.Main.immediate, block = block)
    val haptics = rememberChromeHaptics()
    val resources = LocalContext.current.resources
    val panel = layout as? OverviewLayout.Panel
    /** What takes the whole panel instead of the pages. */
    val inPanel = Modifier.atTargetWidth(panel?.place)
    var mode by remember { mutableStateOf<OverviewMode>(if (initialContents) OverviewMode.Contents else OverviewMode.Grid) }
    val toc by produceState(contents.orEmpty(), docId, pages, contents) {
        if (contents != null) {
            value = contents
            return@produceState
        }
        val assets = pages.mapNotNull { it.pdfAsset }.distinct()
        value = if (assets.isEmpty()) emptyList() else tableOfContents(assets.associateWith { app.pdfSource.outline(docId, it) }, pages)
    }
    val documentType by produceState<DocumentType?>(null, docId) { value = app.library.getDocument(docId)?.type }
    var selection by remember { mutableStateOf(initialSelection) }
    var bookmarksOnly by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val inserts = remember(app) { PdfInserts.of(app) }
    val importProgress = inserts.progress[docId]
    val importError = inserts.failures[docId]
    DisposableEffect(inserts, docId) { onDispose { inserts.failures -= docId } }
    // The sheet covers the editor's snackbar: it has its own, so it can stay open after a deletion.
    val sheetSnackbar = remember { SnackbarHostState() }
    val undoScope = rememberCoroutineScope()
    val undoLabel = stringResource(R.string.action_undo)
    val undoFailed = stringResource(R.string.trash_msg_restore_failed)
    val notDeleted = stringResource(R.string.undo_not_deleted)
    val stateFailed = stringResource(R.string.undo_state_failed)
    val paperChanged = stringResource(R.string.undo_paper_changed)

    fun delete(ids: List<String>) = change {
        val deletion = actions.delete(ids)
        if (deletion.items.isNotEmpty()) {
            val text = resources.getQuantityString(R.plurals.undo_pages_deleted, deletion.items.size, deletion.items.size)
            val undo = PageTransfer.ofDeletion(deletion)
            if (panel != null) onTransferred(undo, text) else undoScope.launch { offerTransferUndo(sheetSnackbar, app.pages, undo, text, undoLabel, undoFailed) }
        }
        if (deletion.kept.isNotEmpty()) undoScope.launch { sheetSnackbar.showSnackbar(notDeleted) }
    }

    /** The page whose earlier states lie in a sheet over the panel. */
    var statesOf by remember { mutableStateOf<String?>(null) }

    fun restored(before: EarlierState?, message: String) {
        selection = null
        val undo = before?.let(PageTransfer::ofState)
        when {
            undo == null -> undoScope.launch { sheetSnackbar.showSnackbar(message) }
            panel != null -> onTransferred(undo, message)
            else -> undoScope.launch { offerTransferUndo(sheetSnackbar, app.pages, undo, message, undoLabel, stateFailed) }
        }
    }

    /** Pages waiting for a target notebook, and whether they are moved (else copied). */
    var picking by remember { mutableStateOf<Pair<List<String>, Boolean>?>(null) }
    var transferring by remember { mutableStateOf(false) }
    var transferFailed by remember { mutableStateOf(false) }
    LaunchedEffect(mode) { onNeedsRoom(mode != OverviewMode.Grid) }
    // Back first leaves the inner views and the selection, then closes the overview.
    BackHandler(enabled = mode != OverviewMode.Grid || selection != null) {
        if (mode != OverviewMode.Grid) mode = OverviewMode.Grid else selection = null
    }

    fun transfer(target: DocumentEntity) {
        val (ids, move) = picking ?: return
        picking = null
        if (transferring) return
        transferring = true
        transferFailed = false
        change {
            try {
                // In document order, whatever order they were selected in.
                val ordered = pages.filter { it.id in ids }.map { it.id }
                val transfer = actions.transfer(ordered, target.id, move)
                selection = null
                haptics.confirm()
                val title = target.title.ifBlank { resources.getString(R.string.editor_untitled) }
                val plural = if (move) R.plurals.editor_pages_moved else R.plurals.editor_pages_copied
                onTransferred(transfer, resources.getQuantityString(plural, ordered.size, ordered.size, title))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                transferFailed = true
            } finally {
                transferring = false
            }
        }
    }

    // What is about the selection keeps showing it while it goes.
    val selected = rememberLastNonNull(selection).orEmpty()
    val allBookmarked = selected.isNotEmpty() && pages.filter { it.id in selected }.all { it.bookmarked }
    val canTransfer = documentType != null && documentType != DocumentType.WHITEBOARD
    val hasStates = hasEarlierStates(pages.singleOrNull { it.id in selected })
    val selectionActions = buildList {
        add(SelectionAction(R.drawable.ms_library_add, stringResource(R.string.action_duplicate)) {
            change {
                actions.duplicate(selected.toList())
                selection = null
            }
        })
        add(
            SelectionAction(
                if (allBookmarked) R.drawable.ms_bookmark_fill else R.drawable.ms_bookmark,
                stringResource(if (allBookmarked) R.string.editor_menu_bookmark_remove else R.string.editor_menu_bookmark_add),
            ) { change { actions.setBookmarked(selected.toList(), !allBookmarked) } },
        )
        add(SelectionAction(R.drawable.ms_ios_share, stringResource(R.string.editor_menu_export)) { onExport(pages.filter { it.id in selected }.map { it.id }) })
        add(SelectionAction(R.drawable.ms_description, stringResource(R.string.editor_pages_paper)) { mode = OverviewMode.ChangePaper(selected.toList()) })
        if (canTransfer) {
            add(SelectionAction(R.drawable.ms_drive_file_move, stringResource(R.string.editor_pages_move_to)) { picking = selected.toList() to true })
            add(SelectionAction(R.drawable.ms_folder_copy, stringResource(R.string.editor_pages_copy_to)) { picking = selected.toList() to false })
        }
        if (hasStates) {
            add(SelectionAction(R.drawable.ms_history, stringResource(R.string.undo_states)) {
                if (panel != null) statesOf = selected.single() else mode = OverviewMode.EarlierStates(selected.single())
            })
        }
        add(SelectionAction(R.drawable.ms_delete, stringResource(R.string.action_delete), destructive = true) { confirmDelete = true })
    }
    val actionsEnabled = selected.isNotEmpty() && !transferring
    // Where the "+" of the editor puts new pages, too.
    val behindCurrent = (currentIndex + 1).coerceIn(0, pages.size)
    val addBlank = {
        change {
            val page = actions.add(behindCurrent)
            haptics.confirm()
            onJump(page.position)
        }
        Unit
    }

    val all = remember { PagesView() }
    val marked = remember { PagesView() }
    StepContent(mode, modifier, depth = { if (it == OverviewMode.Grid) 0 else 1 }, sized = panel == null) { current ->
        when (current) {
            OverviewMode.Grid -> Box {
                Column {
                    if (panel != null) {
                        PanelHeader(
                            selecting = selection != null,
                            selected = selected.size,
                            expanded = panel.expanded,
                            onToggleExpanded = panel.onToggleExpanded,
                            name = name,
                        )
                        PanelTools(
                            modifier = Modifier.atWidthAs(panel.expanded, panel.place),
                            selecting = selection != null,
                            onToggleSelect = { selection = if (selection == null) emptySet() else null },
                            bookmarksOnly = bookmarksOnly,
                            onToggleBookmarks = { bookmarksOnly = !bookmarksOnly },
                            onContents = if (toc.isNotEmpty()) ({ mode = OverviewMode.Contents }) else null,
                            onAddBlank = addBlank,
                            onPickPaper = { mode = OverviewMode.NewPagePaper },
                            onImportPdf = { onPickPdf(docId, behindCurrent) },
                            selectionActions = selectionActions,
                            actionsEnabled = actionsEnabled,
                        )
                    } else {
                        // On a phone the tools are icons, as in the side panel: chips would push the title out.
                        val narrowHeader = LocalWindowInfo.current.containerSize.width < with(LocalDensity.current) { 600.dp.roundToPx() }
                        SheetHeader(stringResource(R.string.editor_pages)) {
                            if (toc.isNotEmpty() && selection == null) {
                                if (narrowHeader) {
                                    BnIconButton(R.drawable.ms_toc, stringResource(R.string.editor_contents), { mode = OverviewMode.Contents })
                                } else {
                                    BnChip(
                                        label = stringResource(R.string.editor_contents),
                                        selected = false,
                                        onClick = { mode = OverviewMode.Contents },
                                        icon = R.drawable.ms_toc,
                                    )
                                }
                            }
                            val toggleBookmarks = { bookmarksOnly = !bookmarksOnly }
                            val toggleSelect = { selection = if (selection == null) emptySet() else null }
                            if (narrowHeader) {
                                BookmarksButton(bookmarksOnly, toggleBookmarks)
                                SelectButton(selection != null, toggleSelect)
                            } else {
                                BnChip(
                                    label = stringResource(R.string.editor_pages_bookmarks),
                                    selected = bookmarksOnly,
                                    onClick = toggleBookmarks,
                                    icon = R.drawable.ms_bookmark,
                                )
                                BnChip(label = stringResource(R.string.editor_pages_select), selected = selection != null, onClick = toggleSelect)
                            }
                            if (selection == null) {
                                val pickPaper = { mode = OverviewMode.NewPagePaper }
                                val importPdf = { onPickPdf(docId, behindCurrent) }
                                if (narrowHeader) AddPageMenuButton(addBlank, pickPaper, importPdf) else AddPageButton(addBlank, pickPaper, importPdf)
                            }
                        }
                    }
                    val messagePadding = Modifier.padding(horizontal = if (panel != null) 16.dp else 24.dp, vertical = 8.dp)
                    importProgress?.let { progress ->
                        ProgressLine(stringResource(R.string.editor_pdf_importing), progress, messagePadding)
                    }
                    val error = importError?.let { importFailureMessage(it) }
                        ?: if (transferFailed) stringResource(R.string.editor_pages_transfer_failed) else null
                    error?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = messagePadding,
                        )
                    }
                    // Strip and grid, all pages and those with a bookmark: one goes, the other comes, and each has its own columns all the time.
                    val none = bookmarksOnly && pages.none { it.bookmarked }
                    StepContent(PagesForm(expanded = panel?.expanded == true, bookmarksOnly, none)) { form ->
                        if (form.none) {
                            Box(Modifier.fillMaxWidth().height(280.dp), Alignment.Center) {
                                EmptyState(
                                    icon = R.drawable.ms_bookmark,
                                    title = stringResource(R.string.editor_pages_no_bookmarks_title),
                                    message = stringResource(R.string.editor_pages_no_bookmarks_message),
                                    titleStyle = MaterialTheme.typography.titleMediumEmphasized,
                                )
                            }
                        } else {
                            PageGrid(
                                pages = if (form.bookmarksOnly) pages.filter { it.bookmarked } else pages,
                                currentPageId = pages.getOrNull(currentIndex)?.id,
                                selection = selection,
                                reorderEnabled = !bookmarksOnly && selection == null,
                                filtered = form.bookmarksOnly,
                                view = if (form.bookmarksOnly) marked else all,
                                columns = when {
                                    panel == null -> GridCells.Adaptive(136.dp)
                                    form.expanded -> GridCells.Adaptive(PagePanelDefaults.GridCell)
                                    else -> GridCells.Adaptive(PagePanelDefaults.NarrowCell)
                                },
                                contentPadding = if (panel == null) PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 88.dp) else PanelGridPadding,
                                modifier = Modifier.atWidthAs(form.expanded, panel?.place),
                                compact = panel != null,
                                onTap = { page ->
                                    val current = selection
                                    if (current == null) {
                                        onJump(page.position)
                                    } else {
                                        haptics.tick()
                                        selection = if (page.id in current) current - page.id else current + page.id
                                    }
                                },
                                onMove = { id, to -> change { actions.move(id, to) } },
                                onHold = { id -> selection = setOf(id) },
                            )
                        }
                    }
                }
                if (panel == null) {
                    FloatingVisibility(selection != null, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp), origin = Alignment.BottomCenter) {
                        val wide = LocalWindowInfo.current.containerSize.width >= with(LocalDensity.current) { 600.dp.roundToPx() }
                        SelectionActionsPill(count = selected.size, actions = selectionActions, slots = if (wide) 7 else 5, enabled = actionsEnabled)
                    }
                }
                BnSnackbarHost(sheetSnackbar, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 12.dp))
            }
            OverviewMode.Contents -> ContentsPanel(
                entries = toc,
                currentIndex = currentIndex,
                onBack = { mode = OverviewMode.Grid },
                onJump = onJump,
                modifier = inPanel,
            )
            OverviewMode.NewPagePaper -> {
                val base = pages.getOrNull(currentIndex) ?: pages.lastOrNull()
                PaperPanel(
                    title = stringResource(R.string.editor_pages_new_with_paper),
                    initial = base?.toSpec() ?: PageSpec(595f, 842f, app.settings.settings.value.defaultTemplate, app.settings.settings.value.defaultPaperColor),
                    showSize = base?.isInfinite != true,
                    confirmLabel = stringResource(R.string.editor_pages_add),
                    onBack = { mode = OverviewMode.Grid },
                    onConfirm = { spec ->
                        change {
                            val page = actions.add(behindCurrent, spec)
                            mode = OverviewMode.Grid
                            onJump(page.position)
                        }
                    },
                    modifier = inPanel,
                )
            }
            is OverviewMode.EarlierStates -> {
                val page = pages.firstOrNull { it.id == current.pageId }
                if (page != null) {
                    EarlierStatesContent(
                        page = page,
                        onBack = { mode = OverviewMode.Grid },
                        onRestored = { before, message ->
                            mode = OverviewMode.Grid
                            restored(before, message)
                        },
                    )
                } else {
                    // Deleted in another window meanwhile.
                    LaunchedEffect(Unit) { mode = OverviewMode.Grid }
                }
            }
            is OverviewMode.ChangePaper -> {
                val first = pages.firstOrNull { it.id in current.ids } ?: pages.firstOrNull()
                PaperPanel(
                    title = pluralStringResource(R.plurals.editor_pages_change_paper, current.ids.size, current.ids.size),
                    initial = first?.toSpec() ?: PageSpec(595f, 842f, app.settings.settings.value.defaultTemplate, app.settings.settings.value.defaultPaperColor),
                    showSize = false,
                    confirmLabel = stringResource(R.string.editor_paper_apply),
                    onBack = { mode = OverviewMode.Grid },
                    onConfirm = { spec ->
                        change {
                            val before = actions.changePaper(current.ids.filter { id -> pages.firstOrNull { it.id == id }?.pdfAsset == null }, spec, resize = false)
                            val undo = PageTransfer.ofPaper(docId, PaperBefore(before))
                            if (panel != null) onTransferred(undo, paperChanged) else undoScope.launch { offerTransferUndo(sheetSnackbar, app.pages, undo, paperChanged, undoLabel, stateFailed) }
                            selection = null
                            mode = OverviewMode.Grid
                        }
                    },
                    modifier = inPanel,
                )
            }
        }
    }
    val statesPage = statesOf?.let { id -> pages.firstOrNull { it.id == id } }
    if (statesPage == null) statesOf = null
    SheetHost(statesPage) { page ->
        EarlierStatesSheet(page, onDismiss = { statesOf = null }) { before, message ->
            statesOf = null
            restored(before, message)
        }
    }
    if (confirmDelete) {
        val ids = selection.orEmpty().toList()
        ConfirmDialog(
            title = pluralStringResource(R.plurals.editor_pages_delete_title, ids.size, ids.size),
            message = stringResource(
                if (deletionLeavesEmpty(pages, ids)) R.string.editor_pages_delete_all_message else R.string.editor_pages_delete_message,
            ),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = {
                confirmDelete = false
                selection = null
                delete(ids)
            },
            onDismiss = { confirmDelete = false },
        )
    }
    picking?.let { (ids, move) ->
        NotebookPickerDialog(
            count = ids.size,
            move = move,
            excludeDocId = docId,
            onDismiss = { picking = null },
            onPick = ::transfer,
        )
    }
}

/** How the pages are shown: a strip or the [expanded] grid of the panel, all or the marked ones, or a word about there being [none]. */
private data class PagesForm(val expanded: Boolean, val bookmarksOnly: Boolean, val none: Boolean)

/** What the grid of the pages leaves to the one that comes after it. */
private class PagesView {
    /** Where it was scrolled to. */
    var first = 0

    /** The page the notebook was at, and whether that could be seen. */
    var current: String? = null
    var currentSeen = true
}

/** Whose pages the panel shows; nothing while there is only one notebook. */
@Composable
private fun PanelName(name: String?) = StepContent(name.orEmpty(), sized = true) { shown ->
    if (shown.isEmpty()) {
        Spacer(Modifier.fillMaxWidth())
    } else {
        Text(
            shown,
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Header of the side panel: the title and below it whose pages these are ([name]), or the size of the selection, and the density switch. */
@Composable
private fun PanelHeader(selecting: Boolean, selected: Int, expanded: Boolean, onToggleExpanded: () -> Unit, name: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 20.dp, end = 8.dp, top = 8.dp),
    ) {
        StepContent(selecting, Modifier.weight(1f)) { counts ->
            // The title has one place, with a name below it or without.
            Column(Modifier.heightIn(min = 44.dp).padding(top = if (counts) 10.dp else 4.dp)) {
                Text(
                    if (counts) pluralStringResource(R.plurals.editor_pages_selected, selected, selected) else stringResource(R.string.editor_pages),
                    // The size of the selection is a state, not a title: quieter, and it fits the narrow strip.
                    style = if (counts) MaterialTheme.typography.titleMediumEmphasized else BnTheme.type.headlineSerif,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!counts) name()
            }
        }
        BnIconButton(
            if (expanded) R.drawable.ms_view_agenda else R.drawable.ms_grid_view,
            stringResource(if (expanded) R.string.editor_pages_panel_strip else R.string.editor_pages_panel_grid),
            onToggleExpanded,
        )
    }
}

/**
 * Tools of the side panel in one row of icon buttons: add, bookmark filter, select, contents.
 * While selecting, the select button stays (it ends the selection) and the actions on the
 * selection follow; those that do not fit wait behind "more".
 */
@Composable
private fun PanelTools(
    modifier: Modifier,
    selecting: Boolean,
    onToggleSelect: () -> Unit,
    bookmarksOnly: Boolean,
    onToggleBookmarks: () -> Unit,
    onContents: (() -> Unit)?,
    onAddBlank: () -> Unit,
    onPickPaper: () -> Unit,
    onImportPdf: () -> Unit,
    selectionActions: List<SelectionAction>,
    actionsEnabled: Boolean,
) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 4.dp)) {
        val slots = (maxWidth / ChromeDefaults.ButtonSize).toInt().coerceAtLeast(2)
        StepContent(selecting) { selects ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selects) {
                    SelectButton(true, onToggleSelect)
                    SelectionActionButtons(selectionActions, slots - 1, actionsEnabled)
                } else {
                    AddPageMenuButton(onAddBlank, onPickPaper, onImportPdf)
                    BookmarksButton(bookmarksOnly, onToggleBookmarks)
                    SelectButton(false, onToggleSelect)
                    if (onContents != null) BnIconButton(R.drawable.ms_toc, stringResource(R.string.editor_contents), onContents)
                }
            }
        }
    }
}

@Composable
private fun BookmarksButton(on: Boolean, onClick: () -> Unit) =
    BnIconButton(R.drawable.ms_bookmark, stringResource(R.string.editor_pages_bookmarks), onClick, selected = on, selectedIcon = R.drawable.ms_bookmark_fill)

@Composable
private fun SelectButton(on: Boolean, onClick: () -> Unit) =
    BnIconButton(R.drawable.ms_checklist, stringResource(R.string.editor_pages_select), onClick, selected = on, selectedIcon = R.drawable.ms_checklist_fill)

/** "Add page" where room is short: one icon button whose menu offers a blank page, a chosen paper or PDF pages. */
@Composable
private fun AddPageMenuButton(onAddBlank: () -> Unit, onPickPaper: () -> Unit, onImportPdf: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        BnIconButton(R.drawable.ms_add, stringResource(R.string.editor_pages_add), { menuOpen = true })
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            shape = RoundedCornerShape(20.dp),
            containerColor = BnTheme.floating,
        ) {
            MenuItem(R.drawable.ms_add, stringResource(R.string.editor_pages_blank)) {
                menuOpen = false
                onAddBlank()
            }
            MenuItem(R.drawable.ms_description, stringResource(R.string.editor_pages_add_paper)) {
                menuOpen = false
                onPickPaper()
            }
            MenuItem(R.drawable.ms_picture_as_pdf, stringResource(R.string.editor_pages_add_pdf)) {
                menuOpen = false
                onImportPdf()
            }
        }
    }
}

@Composable
private fun MenuItem(@DrawableRes icon: Int, label: String, destructive: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    DropdownMenuItem(
        text = { Text(label, color = if (destructive) scheme.error else scheme.onSurface) },
        onClick = onClick,
        leadingIcon = { BnIcon(icon, null, Modifier.size(22.dp), if (destructive) scheme.error else scheme.onSurfaceVariant) },
    )
}

/** [actions] as icon buttons in [slots] places; the rest are offered in the menu of a "more" button. */
@Composable
private fun SelectionActionButtons(actions: List<SelectionAction>, slots: Int, enabled: Boolean) {
    val (inline, rest) = splitForSlots(actions, slots)
    inline.forEach { BnIconButton(it.icon, it.label, it.onClick, enabled = enabled) }
    if (rest.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        Box {
            BnIconButton(R.drawable.ms_more_vert, stringResource(R.string.action_more), { open = true }, enabled = enabled)
            DropdownMenu(
                expanded = open && enabled,
                onDismissRequest = { open = false },
                shape = RoundedCornerShape(20.dp),
                containerColor = BnTheme.floating,
            ) {
                rest.forEach { action ->
                    MenuItem(action.icon, action.label, destructive = action.destructive) {
                        open = false
                        action.onClick()
                    }
                }
            }
        }
    }
}

/**
 * The table of contents of the document's PDF pages: an indented list, the section of the current
 * page marked; a tap jumps to the section's page.
 */
@Composable
private fun ContentsPanel(entries: List<TocEntry>, currentIndex: Int, onBack: () -> Unit, onJump: (Int) -> Unit, modifier: Modifier) {
    val current = currentTocEntry(entries, currentIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        // Bring the current section into view, but only when it is not visible already.
        val info = snapshotFlow { listState.layoutInfo }.first { it.totalItemsCount > 0 }
        val shown = info.visibleItemsInfo.any { it.index == current && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset }
        if (current > 0 && !shown) listState.scrollToItem((current - 2).coerceAtLeast(0))
    }
    Column(modifier) {
        SheetHeader(stringResource(R.string.editor_contents), onBack = onBack)
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .clip(RoundedCornerShape(20.dp)),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(entries) { index, entry ->
                val pageLabel = stringResource(R.string.editor_contents_page, entry.pageIndex + 1)
                BnListRow(
                    headline = entry.title,
                    modifier = Modifier
                        .padding(start = (entry.level * 20).dp)
                        .semantics(mergeDescendants = true) { stateDescription = pageLabel },
                    selected = index == current,
                    onClick = { onJump(entry.pageIndex) },
                    trailing = {
                        Text(
                            (entry.pageIndex + 1).toString(),
                            style = BnTheme.type.numeral.copy(fontSize = 15.sp, lineHeight = 20.sp),
                            color = if (index == current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }
    }
}

internal fun PageEntity.toSpec(): PageSpec = PageSpec(width, height, template, paperColor, spacing)

/** A labelled wavy progress line for long tasks. The wave stands still in previews and screenshots. */
@Composable
internal fun ProgressLine(label: String, progress: Float, modifier: Modifier = Modifier) {
    val still = LocalInspectionMode.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LinearWavyProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            waveSpeed = if (still) 0.dp else WavyProgressIndicatorDefaults.LinearDeterminateWavelength,
        )
    }
}

/** Split button: the leading part adds a blank page at once, the trailing part offers the other ways. */
@Composable
private fun AddPageButton(onAddBlank: () -> Unit, onPickPaper: () -> Unit, onImportPdf: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(Rect.Zero) }
    Box {
        SplitButtonLayout(
            leadingButton = {
                SplitButtonDefaults.LeadingButton(onClick = onAddBlank) {
                    BnIcon(R.drawable.ms_add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.editor_pages_add_short), maxLines = 1)
                }
            },
            trailingButton = {
                SplitButtonDefaults.TrailingButton(
                    checked = menuOpen,
                    onCheckedChange = { menuOpen = it },
                    modifier = Modifier.onGloballyPositioned { anchor = it.boundsInRoot() },
                ) {
                    val rotation by animateFloatAsState(if (menuOpen) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "chevron")
                    BnIcon(
                        R.drawable.ms_keyboard_arrow_down,
                        stringResource(R.string.editor_pages_add_more),
                        Modifier.size(18.dp).graphicsLayer { rotationZ = rotation },
                    )
                }
            },
        )
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            shape = RoundedCornerShape(20.dp),
            containerColor = BnTheme.floating,
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_pages_add_paper)) },
                onClick = {
                    menuOpen = false
                    onPickPaper()
                },
                leadingIcon = { BnIcon(R.drawable.ms_description, null, Modifier.size(22.dp)) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_pages_add_pdf)) },
                onClick = {
                    menuOpen = false
                    onImportPdf()
                },
                leadingIcon = { BnIcon(R.drawable.ms_picture_as_pdf, null, Modifier.size(22.dp)) },
            )
        }
    }
}

@Composable
private fun SelectionActionsPill(count: Int, actions: List<SelectionAction>, slots: Int, enabled: Boolean) {
    BnFloatingSurface {
        Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
            Text(
                pluralStringResource(R.plurals.editor_pages_selected, count, count),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            SelectionActionButtons(actions, slots, enabled)
        }
    }
}

/** Paper chooser shown inside a sheet with a back arrow and one confirming action. */
@Composable
internal fun PaperPanel(
    title: String,
    initial: PageSpec,
    showSize: Boolean,
    confirmLabel: String,
    onBack: (() -> Unit)?,
    onConfirm: (PageSpec) -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit = {},
) {
    var spec by remember { mutableStateOf(initial) }
    Column(modifier) {
        SheetHeader(title, onBack = onBack)
        // The choices scroll; the button that ends them is always in sight.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            header()
            PaperPicker(spec, { spec = it }, showSize = showSize)
        }
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp), horizontalArrangement = Arrangement.End) {
            PrimaryButton(confirmLabel, { onConfirm(spec) })
        }
    }
}

// ------------------------------------------------------------------------------------------ grid

/** Around the pages in the side panel. */
private val PanelGridPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp)

@Composable
private fun PageGrid(
    pages: List<PageEntity>,
    currentPageId: String?,
    selection: Set<String>?,
    reorderEnabled: Boolean,
    filtered: Boolean,
    /** It goes on where the last one was. */
    view: PagesView,
    columns: GridCells,
    contentPadding: PaddingValues,
    modifier: Modifier,
    compact: Boolean,
    onTap: (PageEntity) -> Unit,
    onMove: (id: String, to: Int) -> Unit,
    /** A page was held and let go where it was. */
    onHold: (id: String) -> Unit,
) {
    val haptics = rememberChromeHaptics()
    val gridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState(view.first) }
    // Somebody has scrolled away from the current page: another grid of the same pages stays there.
    val away = remember(gridState) { view.current == currentPageId && !view.currentSeen }
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo }.collect { seen ->
            if (seen.isEmpty()) return@collect
            view.first = seen.first().index
            view.currentSeen = seen.any { it.key == view.current }
        }
    }
    val carry = remember(gridState) { PageCarry(gridState) }
    val shown = remember(pages, carry.order) { pages.arranged(carry.order) }
    val currentShown by rememberUpdatedState(shown)
    SideEffect { carry.onArranged() }
    LaunchedEffect(pages) { carry.onStored(pages.map { it.id }) }
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnHold by rememberUpdatedState(onHold)
    val enabled by rememberUpdatedState(reorderEnabled)
    LaunchedEffect(currentPageId) {
        // Keep the current page in view as the document scrolls; jumps are instant, also in long notebooks.
        val info = snapshotFlow { gridState.layoutInfo }.first { it.totalItemsCount > 0 }
        val stays = carry.held != null || (away && view.current == currentPageId)
        view.current = currentPageId
        if (stays) return@LaunchedEffect
        val index = currentShown.indexOfFirst { it.id == currentPageId }
        // On the main thread whatever dispatcher the composition uses: scrolling lays out at once.
        currentItemScrollTarget(index, fullyVisibleItems(info))?.let { withContext(Dispatchers.Main.immediate) { gridState.scrollToItem(it) } }
    }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    carry.corner = with(density) { Offset(contentPadding.calculateStartPadding(direction).toPx(), contentPadding.calculateTopPadding().toPx()) }
    LaunchedEffect(carry, density) { with(density) { carry.scrollAtEdges(edge = 56.dp.toPx(), fastest = 900.dp.toPx()) } }
    val scope = rememberCoroutineScope()
    val motion = MaterialTheme.motionScheme
    LazyVerticalGrid(
        columns = columns,
        state = gridState,
        modifier = modifier
            .fillMaxWidth()
            .then(
                carry.onGrid(
                    enabled = { enabled },
                    ids = { currentShown.map { it.id } },
                    onTaken = haptics::longPress,
                    onSwap = haptics::tick,
                    onLetGo = { velocity, kept ->
                        // Decided now, not when the page has landed.
                        val move = carry.letGo(velocity, scope, motion.fastSpatialSpec(), kept)
                        if (move != null) {
                            if (!move.still) haptics.snap()
                            if (move.from != move.to) currentOnMove(move.id, move.to) else if (move.still) currentOnHold(move.id)
                        }
                    },
                ),
            ),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
    ) {
        itemsIndexed(shown, key = { _, page -> page.id }) { index, page ->
            val held = carry.held == page.id
            val flies = carry.flies(page.id)
            val lift = animateFloatAsState(if (held) 1f else 0f, motion.fastSpatialSpec(), label = "lift")
            PageCell(
                page = page,
                number = if (filtered) page.position + 1 else index + 1,
                current = page.id == currentPageId,
                selected = selection?.contains(page.id),
                onClick = { onTap(page) },
                modifier = Modifier
                    .zIndex(if (held) 2f else if (flies) 1f else 0f)
                    .then(if (held) Modifier else moving())
                    .then(if (held || flies) carry.onCard(page.id) else Modifier)
                    .graphicsLayer {
                        scaleX = 1f + 0.05f * lift.value
                        scaleY = 1f + 0.05f * lift.value
                        shadowElevation = 12.dp.toPx() * lift.value.coerceAtLeast(0f)
                        shape = RoundedCornerShape(20.dp)
                    },
            )
        }
    }
}

/** Tag of a card in the grid, followed by the id of its page. */
internal const val PAGE_CARD_TAG = "page:"

@Composable
private fun PageCell(
    page: PageEntity,
    number: Int,
    current: Boolean,
    selected: Boolean?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val aspect = if (page.isInfinite) 4f / 3f else (page.width / page.height).coerceIn(0.5f, 2f)
    val ground = animateColorAsState(if (selected ?: current) BnTheme.cardSelected else BnTheme.card, motion.fastEffectsSpec(), label = "card")
    Column(
        modifier
            .testTag(PAGE_CARD_TAG + page.id)
            .clip(RoundedCornerShape(20.dp))
            .drawBehind { drawRect(ground.value) }
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.74f), Alignment.Center) {
            PageThumbnail(
                page,
                Modifier
                    .aspectRatio(aspect)
                    .shadow(1.dp, RoundedCornerShape(12.dp), ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
                    .clip(RoundedCornerShape(12.dp)),
                widthPx = 360,
            )
            // The mark goes as it was.
            val marked = rememberLastNonNull(selected)
            androidx.compose.animation.AnimatedVisibility(
                selected != null,
                Modifier.align(Alignment.TopEnd).padding(8.dp),
                enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.4f),
                exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.4f),
            ) { SelectionMark(marked == true) }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().height(20.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                number.toString(),
                style = BnTheme.type.numeral.copy(fontSize = 14.sp, lineHeight = 20.sp),
                color = if (current) scheme.onSurface else scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (page.bookmarked) {
                BnIcon(R.drawable.ms_bookmark_fill, stringResource(R.string.editor_pages_bookmarked), Modifier.size(18.dp), scheme.tertiary)
            }
        }
    }
}

/** Sheet for "paper of this page / all pages" from the overflow menu. */
@Composable
internal fun PaperSheet(
    pages: List<PageEntity>,
    currentIndex: Int,
    allPages: Boolean,
    onDismiss: () -> Unit,
    onApply: (ids: List<String>, spec: PageSpec, resize: Boolean, all: Boolean) -> Unit,
) {
    val current = pages.getOrNull(currentIndex) ?: pages.firstOrNull()
    // An imported PDF page has no paper to change: start from the first page that has one.
    val page = current?.takeIf { it.pdfAsset == null } ?: pages.firstOrNull { it.pdfAsset == null } ?: current
    if (page == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    EditorSheet(onDismiss) {
        var all by remember { mutableStateOf(allPages) }
        val editable = pages.filter { it.pdfAsset == null }
        PaperPanel(
            title = stringResource(R.string.editor_paper_title),
            initial = page.toSpec(),
            showSize = !page.isInfinite,
            confirmLabel = stringResource(R.string.editor_paper_apply),
            onBack = null,
            onConfirm = { spec ->
                val ids = if (all) editable.map { it.id } else listOf(page.id)
                onApply(ids, spec, !page.isInfinite, all)
            },
            header = {
                // "Only this page" makes no sense on an imported PDF page.
                if (pages.size > 1 && current?.pdfAsset == null) {
                    BnListGroup(Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp)) {
                        BnListRow(
                            headline = stringResource(R.string.editor_paper_all_pages),
                            supporting = pluralStringResource(R.plurals.page_count, editable.size, editable.size),
                            onClick = { all = !all },
                            trailing = { Switch(checked = all, onCheckedChange = null) },
                        )
                    }
                }
            },
        )
    }
}
