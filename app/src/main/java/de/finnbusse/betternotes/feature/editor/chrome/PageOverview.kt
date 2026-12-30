package de.finnbusse.betternotes.feature.editor.chrome

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrainWidth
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
import de.finnbusse.betternotes.core.data.isImported
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.ui.PageThumbnail
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.components.makeWay
import de.finnbusse.betternotes.core.ui.components.serifCentred
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.feature.library.components.LibraryMenu
import de.finnbusse.betternotes.feature.library.components.LibraryMenuItem
import de.finnbusse.betternotes.feature.library.components.chosen
import de.finnbusse.betternotes.feature.library.components.rememberChosen
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import de.finnbusse.betternotes.feature.paper.OwnColour
import de.finnbusse.betternotes.feature.paper.PaperSettings
import de.finnbusse.betternotes.feature.paper.chosen
import de.finnbusse.betternotes.feature.paper.isSheet
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.pdf.TocEntry
import de.finnbusse.betternotes.feature.pdf.currentTocEntry
import de.finnbusse.betternotes.feature.pdf.tableOfContents
import java.io.IOException
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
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

    /**
     * Gives pages the paper [spec], with its size only when [resize] or when it is an own paper.
     * Returns the pages as they were.
     */
    suspend fun changePaper(ids: List<String>, spec: PageSpec, resize: Boolean): List<PageEntity> =
        app.pages.updatePaper(ids, docId) { page -> if (resize || spec.own != null) spec else spec.copy(width = page.width, height = page.height) }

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
    snackbar.makeWay()
    val result = snackbar.showSnackbar(message, actionLabel = undoLabel, duration = SnackbarDuration.Long)
    if (result != SnackbarResult.ActionPerformed) return
    try {
        // The offer stands for a while, and by now somebody may be typing on one of the pages.
        SharedPages.finishTyping(transfer.targetDocId, transfer.pageIds)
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

/** One action on the selected pages. When it is not possible for these it is not [enabled], but keeps its place. */
internal class SelectionAction(
    @DrawableRes val icon: Int,
    val label: String,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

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
 * jumps, long-press drags to reorder, "Select" chooses pages, for which duplicate, paper, export,
 * delete and others then lie in a pill. Pages are added from the "+" (blank, with chosen paper, from
 * a PDF).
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
    EditorSheet(onDismiss, glides = false) {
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
    /** What Back does in here is something else now; null: nothing, it is about the whole overview. */
    onBackChange: ((() -> Unit)?) -> Unit = {},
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
        NotebookOverview(docId, pages, currentIndex, onJump, onExport, modifier, initialSelection, contents, initialContents, layout, onTransferred, onNeedsRoom, onBackChange, pickPdf) { heading(name) }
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
    onBackChange: ((() -> Unit)?) -> Unit,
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
    /** What takes the whole panel instead of the pages; its title is on the line of theirs. */
    val inPanel = if (panel != null) Modifier.atTargetWidth(panel.place).padding(top = 4.dp) else Modifier
    val paperFoot = if (panel != null) 4.dp else SheetHeaderFoot
    val paperGround = if (panel != null) BnTheme.floating else BnTheme.pane
    val paperMargin = if (panel != null) 16.dp else 24.dp
    var mode by remember { mutableStateOf<OverviewMode>(if (initialContents) OverviewMode.Contents else OverviewMode.Grid) }
    val toc by produceState(contents.orEmpty(), docId, pages, contents) {
        if (contents != null) {
            value = contents
            return@produceState
        }
        val assets = pages.filter { it.isImported }.mapNotNull { it.pdfAsset }.distinct()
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

    val paperNotChanged = stringResource(R.string.paper_not_changed)

    /** An own paper is copied into the notebook first; without room for it nothing has happened, and that is said over the pages. */
    suspend fun withRoom(block: suspend () -> Unit) = try {
        block()
    } catch (_: IOException) {
        mode = OverviewMode.Grid
        undoScope.launch { sheetSnackbar.showSnackbar(paperNotChanged) }
        Unit
    }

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
    // Only what is seen is chosen: pages that were deleted elsewhere, or have lost their bookmark
    // while only those are shown, leave the selection.
    LaunchedEffect(pages, bookmarksOnly) {
        val chosen = selection ?: return@LaunchedEffect
        val seen = pages.mapNotNullTo(HashSet()) { page -> page.id.takeIf { !bookmarksOnly || page.bookmarked } }
        if (seen.containsAll(chosen)) return@LaunchedEffect
        selection = (chosen intersect seen).ifEmpty { null }
        // All of them are gone: what was to be done with them is done, and nobody is asked about it.
        if (selection == null) {
            confirmDelete = false
            picking = null
            if (mode is OverviewMode.ChangePaper) mode = OverviewMode.Grid
        }
    }
    LaunchedEffect(mode) { onNeedsRoom(mode != OverviewMode.Grid) }
    // Back first leaves the inner views and the selection, then closes the overview.
    val hasInside = mode != OverviewMode.Grid || selection != null
    val goBack = { if (mode != OverviewMode.Grid) mode = OverviewMode.Grid else selection = null }
    BackHandler(enabled = hasInside, goBack)
    DisposableEffect(hasInside) {
        onBackChange(goBack.takeIf { hasInside })
        onDispose { onBackChange(null) }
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
    // The one page of a whiteboard goes on for ever: there is nothing to add, to choose or to put in order.
    val board = pages.firstOrNull()?.isInfinite == true
    val canTransfer = documentType != null && documentType != DocumentType.WHITEBOARD
    val single = pages.singleOrNull { it.id in selected }
    val hasStates = hasEarlierStates(single)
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
        add(
            SelectionAction(R.drawable.ms_history, stringResource(R.string.undo_states), enabled = single != null && hasStates) {
                if (panel != null) statesOf = single?.id else single?.let { mode = OverviewMode.EarlierStates(it.id) }
            },
        )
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
    // The first pages come as they are: what a panel that opens with its notebook shows before is no shape to change from.
    val shape = key(pages.isEmpty()) { animateFloatAsState(remember(pages) { pictureShape(pages) }, MaterialTheme.motionScheme.fastSpatialSpec(), label = "card shape") }
    // The pill lies over the end of the list, which goes on for as much as that takes; messages rise
    // above it. A sheet is as high as its list and has that room from the start.
    val pillShare = animateFloatAsState(if (selection != null) 1f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "pill")
    val pillMargin = if (panel != null) PanelPillMargin else ChromeDefaults.Margin
    val panelPadding = remember { AbovePill(PanelPagesPadding) { (ChromeDefaults.PillHeight + PanelPillMargin) * pillShare.value } }
    StepContent(mode, modifier, depth = { if (it == OverviewMode.Grid) 0 else 1 }, sized = panel == null) { current ->
        when (current) {
            OverviewMode.Grid -> Box {
                val selecting = selection != null
                val inHead = rememberToolsInHead(panel, pages)
                val tools = @Composable { atEnd: Boolean ->
                    OverviewTools(
                        atEnd = atEnd,
                        hasContents = toc.isNotEmpty(),
                        onContents = { mode = OverviewMode.Contents },
                        bookmarksOnly = bookmarksOnly,
                        onBookmarks = { bookmarksOnly = !bookmarksOnly },
                        selecting = selecting,
                        onSelect = { selection = if (selection == null) emptySet() else null },
                    ) {
                        AddPageMenuButton(addBlank, { mode = OverviewMode.NewPagePaper }, { onPickPdf(docId, behindCurrent) }, enabled = !selecting)
                    }
                }
                Column {
                    OverviewHead(
                        selected = if (selecting) selected.size else null,
                        panel = panel,
                        tools = if (!board && inHead && panel?.expanded != false) (if (toc.isEmpty()) 3 else 4) else 0,
                        switches = !board || panel?.expanded == true,
                        name = name,
                    ) { tools(true) }
                    // Where neither form has room for them in the head, both have the same row of tools, and it stands still.
                    if (panel != null && !inHead && !board) Box(Modifier.atTargetWidth(panel.place).padding(horizontal = 12.dp)) { tools(false) }
                    // Strip and grid: one goes, the other comes, each with its own columns.
                    StepContent(panel?.expanded == true, if (panel != null) Modifier.weight(1f) else Modifier) { expanded ->
                        Box(Modifier.atWidthAs(expanded, panel?.place).then(if (panel != null) Modifier.fillMaxHeight() else Modifier)) {
                            Column {
                                if (panel != null && inHead && !expanded && !board) Box(Modifier.padding(horizontal = 12.dp)) { tools(false) }
                                // What scrolls ends a little below the tools.
                                if (panel != null) Spacer(Modifier.height(4.dp))
                                val messagePadding = Modifier.padding(horizontal = if (panel != null) 22.dp else 24.dp, vertical = 8.dp)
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
                                // The same for all pages and those with a bookmark.
                                val none = bookmarksOnly && pages.none { it.bookmarked }
                                StepContent(PagesShown(bookmarksOnly, none)) { shown ->
                                    if (shown.none) {
                                        NoBookmarks()
                                    } else if (pages.isNotEmpty()) {
                                        PageGrid(
                                            pages = if (shown.bookmarksOnly) pages.filter { it.bookmarked } else pages,
                                            currentPageId = pages.getOrNull(currentIndex)?.id,
                                            selection = selection,
                                            reorderEnabled = !bookmarksOnly && selection == null && !board,
                                            filtered = shown.bookmarksOnly,
                                            view = if (shown.bookmarksOnly) marked else all,
                                            smallestCell = if (panel == null) SheetCell else if (expanded) PagePanelDefaults.GridCell else PagePanelDefaults.NarrowCell,
                                            shape = shape,
                                            contentPadding = if (panel != null) panelPadding else SheetPadding,
                                            pillRoom = ChromeDefaults.PillHeight + pillMargin,
                                            inPanel = panel != null,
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
                                            onHold = { id -> if (!board) selection = setOf(id) },
                                        )
                                    }
                                }
                            }
                            SelectionPill(
                                visible = selecting,
                                actions = selectionActions,
                                enabled = actionsEnabled,
                                modifier = Modifier.align(Alignment.BottomCenter).padding(pillMargin),
                            )
                        }
                    }
                }
                // As wide as the cards; a message brings 12dp around itself.
                BnSnackbarHost(
                    sheetSnackbar,
                    Modifier
                        .align(Alignment.BottomCenter)
                        .offset { IntOffset(0, -(ChromeDefaults.PillHeight * pillShare.value).roundToPx()) }
                        .padding(horizontal = if (panel != null) 0.dp else 12.dp, vertical = 12.dp),
                )
            }
            OverviewMode.Contents -> CardsOn(panel) {
                ContentsPanel(
                    entries = toc,
                    currentIndex = currentIndex,
                    onBack = { mode = OverviewMode.Grid },
                    onJump = onJump,
                    foot = if (panel != null) 8.dp else SheetHeaderFoot,
                    modifier = inPanel,
                )
            }
            OverviewMode.NewPagePaper -> CardsOn(panel) {
                val base = pages.getOrNull(currentIndex) ?: pages.lastOrNull()
                PaperPanel(
                    title = stringResource(R.string.editor_pages_new_with_paper),
                    initial = base?.paper() ?: QuickCreate.specFor(DocumentType.NOTEBOOK, app.settings.settings.value, app.ownPapers::has),
                    showSize = base?.isInfinite != true,
                    confirmLabel = stringResource(R.string.editor_pages_add),
                    onBack = { mode = OverviewMode.Grid },
                    onConfirm = { spec ->
                        change {
                            withRoom {
                                val page = actions.add(behindCurrent, spec)
                                mode = OverviewMode.Grid
                                onJump(page.position)
                            }
                        }
                    },
                    modifier = inPanel,
                    foot = paperFoot,
                    ground = paperGround,
                    margin = paperMargin,
                    docId = docId,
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
            is OverviewMode.ChangePaper -> CardsOn(panel) {
                val first = pages.firstOrNull { it.id in current.ids && !it.isImported } ?: pages.firstOrNull()
                PaperPanel(
                    title = pluralStringResource(R.plurals.editor_pages_change_paper, current.ids.size, current.ids.size),
                    initial = first?.paper() ?: QuickCreate.specFor(DocumentType.NOTEBOOK, app.settings.settings.value, app.ownPapers::has),
                    showSize = false,
                    confirmLabel = stringResource(R.string.editor_paper_apply),
                    onBack = { mode = OverviewMode.Grid },
                    onConfirm = { spec ->
                        change {
                            withRoom {
                                val before = actions.changePaper(current.ids.toList(), spec, resize = false)
                                val undo = PageTransfer.ofPaper(docId, PaperBefore(before))
                                if (panel != null) onTransferred(undo, paperChanged) else undoScope.launch { offerTransferUndo(sheetSnackbar, app.pages, undo, paperChanged, undoLabel, stateFailed) }
                                selection = null
                                mode = OverviewMode.Grid
                            }
                        }
                    },
                    modifier = inPanel,
                    foot = paperFoot,
                    ground = paperGround,
                    margin = paperMargin,
                    docId = docId,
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

/**
 * For [content] made of cards: in the dark a card has the colour of what floats, so in the [panel]
 * its cards are wells, like all controls on floating chrome.
 */
@Composable
private fun CardsOn(panel: OverviewLayout.Panel?, content: @Composable () -> Unit) {
    if (panel == null || !BnTheme.isDark) return content()
    val scheme = MaterialTheme.colorScheme
    val well = ChromeDefaults.wellColor
    val chosen = ChromeDefaults.wellSelectedColor
    MaterialExpressiveTheme(remember(scheme, well, chosen) { scheme.copy(surfaceContainerHigh = well, surfaceBright = chosen) }, content = content)
}

@Composable
private fun NoBookmarks() = Box(Modifier.fillMaxWidth().height(280.dp), Alignment.Center) {
    EmptyState(
        icon = R.drawable.ms_bookmark,
        title = stringResource(R.string.editor_pages_no_bookmarks_title),
        message = stringResource(R.string.editor_pages_no_bookmarks_message),
        titleStyle = MaterialTheme.typography.titleMediumEmphasized,
    )
}

/** Which pages are shown: all or the marked ones, or a word about there being [none]. */
private data class PagesShown(val bookmarksOnly: Boolean, val none: Boolean)

/** What the grid of the pages leaves to the one that comes after it. */
private class PagesView {
    /** Where it was scrolled to. */
    var first = 0

    /** The page the notebook was at, and whether that could be seen. */
    var current: String? = null
    var currentSeen = true
}

/** From the edge of the panel to its title, which stands above the picture of the first page. */
private val HeadStart = 22.dp
private val HeadEnd = 8.dp

/**
 * Whether the grid of the [panel] has room for title, tools and switch in one row; what may come
 * later (the contents of a PDF, a number instead of the title) counts from the start. The strip has
 * two rows, a sheet always one.
 */
@Composable
private fun rememberToolsInHead(panel: OverviewLayout.Panel?, pages: List<PageEntity>): Boolean {
    val place = panel?.place ?: return true
    val title = stringResource(R.string.editor_pages)
    val number = pluralStringResource(R.plurals.editor_pages_selected, 88, 88)
    val titleStyle = BnTheme.type.headlineSerif
    val numberStyle = MaterialTheme.typography.titleMediumEmphasized
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val words = remember(title, number, titleStyle, numberStyle, density) {
        with(density) { maxOf(measurer.measure(title, titleStyle).size.width, measurer.measure(number, numberStyle).size.width).toDp() }
    }
    val tools = remember(pages) { if (pages.any { it.isImported }) 4 else 3 }
    return HeadStart + words + ChromeDefaults.ButtonSize * (tools + 1) + HeadEnd <= place.widthAs(true)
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

/**
 * What stands above the pages: the title or, while pages are chosen, how many ([selected]); in a
 * [panel] below it whose pages these are ([name]); at the end the [content], which is so many [tools] (none: they stand elsewhere), and in a [panel] the
 * switch between strip and grid if it [switches]. That one and the title stand still whatever else changes. While the
 * panel widens the tools come out from behind the title and never lie on it.
 */
@Composable
private fun OverviewHead(selected: Int?, panel: OverviewLayout.Panel?, tools: Int, switches: Boolean, name: @Composable () -> Unit, content: @Composable () -> Unit) {
    val count = rememberLastNonNull(selected) ?: 0
    // As high as the title at any size of the font: the pages below stay where they are.
    val line = with(LocalDensity.current) { BnTheme.type.headlineSerif.lineHeight.toDp() }.coerceAtLeast(ChromeDefaults.ButtonSize)
    Layout(
        contents = listOf(
            {
                StepContent(selected != null) { counts ->
                    Box(Modifier.height(line), Alignment.CenterStart) {
                        Text(
                            if (counts) pluralStringResource(R.plurals.editor_pages_selected, count, count) else stringResource(R.string.editor_pages),
                            // The size of the selection is a state, not a title: quieter, and it fits the narrow strip.
                            style = if (counts) MaterialTheme.typography.titleMediumEmphasized else BnTheme.type.headlineSerif,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .then(if (counts) Modifier else Modifier.serifCentred(BnTheme.type.headlineSerif.fontSize))
                                .semantics { if (counts) liveRegion = LiveRegionMode.Polite else heading() },
                        )
                    }
                }
            },
            { StepContent(tools > 0, Modifier.cutAtStart()) { if (it) content() } },
            {
                if (panel != null && switches) {
                    BnIconButton(
                        if (panel.expanded) R.drawable.ms_view_agenda else R.drawable.ms_grid_view,
                        stringResource(if (panel.expanded) R.string.editor_pages_panel_strip else R.string.editor_pages_panel_grid),
                        panel.onToggleExpanded,
                    )
                }
            },
            { if (panel != null) name() },
        ),
        // In the panel its buttons stand on the line of the pill with the actions beside it.
        modifier = Modifier.fillMaxWidth().padding(top = if (panel != null) ChromeDefaults.PillPadding else 0.dp, bottom = 2.dp),
    ) { (titles, toolRows, switches, names), constraints ->
        val start = (if (panel != null) HeadStart else 24.dp).roundToPx()
        val loose = Constraints(maxWidth = constraints.maxWidth, maxHeight = constraints.maxHeight)
        val switch = switches.firstOrNull()?.measure(loose)
        // In a sheet the last icon, not the room around it, ends with the cards.
        val ends = constraints.maxWidth - (if (panel != null) HeadEnd else 13.dp).roundToPx() - (switch?.width ?: 0)
        // The title has the room it is going to have; the tools have what is there just now.
        val wider = panel?.place?.let { maxOf(it.targetWidth, it.width).roundToPx() - constraints.maxWidth }?.coerceAtLeast(0) ?: 0
        val title = titles.first().measure(loose.copy(maxWidth = (ends + wider - start - (ChromeDefaults.ButtonSize * tools).roundToPx()).coerceAtLeast(0)))
        val row = toolRows.first().measure(loose.copy(maxWidth = (ends - start - title.width).coerceAtLeast(0)))
        val height = line.roundToPx()
        // Right below the title, which keeps its place with a name and without.
        val whose = names.firstOrNull()?.measure(loose.copy(maxWidth = (constraints.maxWidth - start - HeadStart.roundToPx()).coerceAtLeast(0)))
        val below = (height + title.height) / 2
        layout(constraints.maxWidth, if (whose == null || whose.height == 0) height else maxOf(height, below + whose.height)) {
            whose?.placeRelative(start, below)
            title.placeRelative(start, (height - title.height) / 2)
            row.placeRelative(ends - row.width, (height - row.height) / 2)
            switch?.placeRelative(ends, (height - switch.height) / 2)
        }
    }
}

/** Of what does not fit the end is seen. */
private fun Modifier.cutAtStart(): Modifier = clipToBounds().layout { measurable, constraints ->
    val whole = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
    val width = constraints.constrainWidth(whole.width)
    layout(width, whole.height) { whole.placeRelative(width - whole.width, 0) }
}

/**
 * The tools of the overview; they stand where they are also while pages are chosen, but then only the
 * one that ends it can be used: the others would hide pages that are chosen, or lead away from them.
 * The contents of a PDF are read first and come later than the others, on the free side of their row,
 * so that none of them moves: before them when the row is [atEnd], else behind them.
 */
@Composable
private fun OverviewTools(
    atEnd: Boolean,
    hasContents: Boolean,
    onContents: () -> Unit,
    bookmarksOnly: Boolean,
    onBookmarks: () -> Unit,
    selecting: Boolean,
    onSelect: () -> Unit,
    add: @Composable () -> Unit,
) {
    val contents = @Composable {
        StepContent(hasContents) { if (it) BnIconButton(R.drawable.ms_toc, stringResource(R.string.editor_contents), onContents, enabled = !selecting) }
    }
    Row {
        if (atEnd) contents()
        add()
        // Neutral when they are on, like the buttons of the pill beside the panel: the ink belongs to the active tool.
        val switch = Modifier.semantics { role = Role.Checkbox }
        QuietToggleButton(R.drawable.ms_bookmark, stringResource(R.string.editor_pages_bookmarks), bookmarksOnly, onBookmarks, switch, R.drawable.ms_bookmark_fill, enabled = !selecting)
        QuietToggleButton(R.drawable.ms_checklist, stringResource(R.string.editor_pages_select), selecting, onSelect, switch, R.drawable.ms_checklist_fill)
        if (!atEnd) contents()
    }
}

/** What can be done with the chosen pages, in a pill over the lower edge; as much of it as fits stands there directly. */
@Composable
private fun SelectionPill(visible: Boolean, actions: List<SelectionAction>, enabled: Boolean, modifier: Modifier) {
    FloatingVisibility(visible, modifier, origin = Alignment.BottomCenter) {
        BoxWithConstraints {
            val slots = ((maxWidth - ChromeDefaults.PillPadding * 2) / ChromeDefaults.ButtonSize).toInt().coerceAtLeast(2)
            BnFloatingSurface {
                Row(Modifier.padding(ChromeDefaults.PillPadding)) { SelectionActionButtons(actions, slots, enabled) }
            }
        }
    }
}

/** "Add page": the menu of the button offers a blank page, a chosen paper or PDF pages. */
@Composable
private fun AddPageMenuButton(onAddBlank: () -> Unit, onPickPaper: () -> Unit, onImportPdf: () -> Unit, enabled: Boolean) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        BnIconButton(R.drawable.ms_add, stringResource(R.string.editor_pages_add), { menuOpen = true }, enabled = enabled)
        LibraryMenu(menuOpen, { menuOpen = false }) {
            fun pick(action: () -> Unit) = {
                menuOpen = false
                action()
            }
            LibraryMenuItem(stringResource(R.string.editor_pages_blank), R.drawable.ms_add, pick(onAddBlank))
            LibraryMenuItem(stringResource(R.string.editor_pages_add_paper), R.drawable.ms_description, pick(onPickPaper))
            LibraryMenuItem(stringResource(R.string.editor_pages_add_pdf), R.drawable.ms_picture_as_pdf, pick(onImportPdf))
        }
    }
}

/** [actions] as icon buttons in [slots] places; the rest are offered in the menu of a "more" button. */
@Composable
private fun SelectionActionButtons(actions: List<SelectionAction>, slots: Int, enabled: Boolean) {
    val (inline, rest) = splitForSlots(actions, slots)
    inline.forEach { BnIconButton(it.icon, it.label, it.onClick, enabled = enabled && it.enabled) }
    if (rest.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        Box {
            BnIconButton(R.drawable.ms_more_vert, stringResource(R.string.action_more), { open = true }, enabled = enabled)
            LibraryMenu(open && enabled, { open = false }) {
                rest.forEach { action ->
                    LibraryMenuItem(
                        action.label,
                        action.icon,
                        onClick = {
                            open = false
                            action.onClick()
                        },
                        destructive = action.destructive,
                        enabled = action.enabled,
                    )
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
private fun ContentsPanel(entries: List<TocEntry>, currentIndex: Int, onBack: () -> Unit, onJump: (Int) -> Unit, foot: Dp, modifier: Modifier) {
    val current = currentTocEntry(entries, currentIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        // Bring the current section into view, but only when it is not visible already.
        val info = snapshotFlow { listState.layoutInfo }.first { it.totalItemsCount > 0 }
        val shown = info.visibleItemsInfo.any { it.index == current && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset }
        if (current > 0 && !shown) listState.scrollToItem((current - 2).coerceAtLeast(0))
    }
    Column(modifier) {
        SheetHeader(stringResource(R.string.editor_contents), onBack = onBack, foot = foot)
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

/**
 * The settings of a paper, in a sheet or in the panel beside the pages, with the one action that ends them.
 * [initial] is the paper to begin with; what is set for other patterns are the standards of the user.
 */
@Composable
internal fun PaperPanel(
    title: String,
    initial: PageSpec,
    showSize: Boolean,
    confirmLabel: String,
    onBack: (() -> Unit)?,
    onConfirm: (PageSpec) -> Unit,
    modifier: Modifier = Modifier,
    foot: Dp = SheetHeaderFoot,
    ground: Color = BnTheme.pane,
    /** Around the settings. */
    margin: Dp = 24.dp,
    /** The document of these pages. */
    docId: String? = null,
    /** Which pages it is about, beside the action where there is room. */
    whichPages: (@Composable () -> Unit)? = null,
) {
    val app = LocalAppContainer.current
    val board = !initial.isSheet
    var paper by remember { mutableStateOf(app.settings.settings.value.paper.with(initial)) }
    var colouring by remember { mutableStateOf(false) }
    BackHandler(enabled = colouring) { colouring = false }
    val depth = { deeper: Boolean -> if (deeper) 1 else 0 }
    CardsOn(ground, modifier) {
        StepContent(colouring, depth = depth) { picking ->
            SheetHeader(
                if (picking) stringResource(R.string.paper_own_colour) else title,
                onBack = if (picking) ({ colouring = false }) else onBack,
                foot = foot,
            )
        }
        StepContent(colouring, Modifier.weight(1f, fill = false), depth) { picking ->
            if (picking) {
                OwnColour(paper, { paper = it }, Modifier.padding(start = margin, end = margin, bottom = margin), board, ground)
            } else {
                Column {
                    // The choices scroll; the button that ends them is always in sight.
                    PaperSettings(paper, { paper = it }, { colouring = true }, Modifier.weight(1f, fill = false).padding(horizontal = margin), board, showSize, ground, docId)
                    ChoiceWithAction(Modifier.padding(start = margin, end = margin, top = 16.dp, bottom = margin), whichPages) {
                        PrimaryButton(confirmLabel, { onConfirm(paper.chosen(board)) })
                    }
                }
            }
        }
    }
}

/** A column on [ground]. In the dark the panel beside the pages has the tone of cards: those in it are one step lighter. */
@Composable
private fun CardsOn(ground: Color, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val lighter = if (ground == BnTheme.card) scheme.copy(surfaceContainerHigh = scheme.surfaceContainerHighest) else scheme
    MaterialTheme(lighter) { Column(modifier, content = content) }
}

/** [action] at the end with the [choice] it is about before it, or above it where both have no room beside each other. */
@Composable
private fun ChoiceWithAction(modifier: Modifier, choice: (@Composable () -> Unit)?, action: @Composable () -> Unit) =
    Layout({
        action()
        choice?.invoke()
    }, modifier.fillMaxWidth()) { parts, constraints ->
        val gap = 12.dp.roundToPx()
        val button = parts[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val pages = parts.getOrNull(1)
        val beside = constraints.maxWidth - button.width - gap
        val fits = pages == null || pages.maxIntrinsicWidth(Constraints.Infinity) <= beside
        val width = (if (fits) beside else constraints.maxWidth).coerceAtMost(340.dp.roundToPx()).coerceAtLeast(0)
        val row = pages?.measure(Constraints.fixedWidth(width))
        val height = if (fits) maxOf(button.height, row?.height ?: 0) else row!!.height + gap + button.height
        layout(constraints.maxWidth, height) {
            row?.placeRelative(0, if (fits) (height - row.height) / 2 else 0)
            button.placeRelative(constraints.maxWidth - button.width, if (fits) (height - button.height) / 2 else height - button.height)
        }
    }

// ------------------------------------------------------------------------------------------ grid

/** Smallest cell of the sheet; those of the panel are in [PagePanelDefaults]. */
private val SheetCell = 136.dp

/** Around the pages in the panel and in the sheet. */
private val PanelPagesPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp)
private val SheetPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 88.dp)

/** Around the pill with the actions on the chosen pages. */
private val PanelPillMargin = 12.dp

/** [base] and below it the [room] of the pill. Read while laying out: the list follows it without composing anything. */
private class AbovePill(private val base: PaddingValues, private val room: () -> Dp) : PaddingValues by base {
    override fun calculateBottomPadding(): Dp = base.calculateBottomPadding() + room().coerceAtLeast(0.dp)
}

/**
 * Lifts the item at [index] over what covers the lowest [covered] px of the list, but not beyond its
 * upper end. The list may still be growing for that: what does not go yet is made up for on the way.
 */
private suspend fun LazyGridState.lift(index: Int, covered: Float, spec: AnimationSpec<Float>) {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val way = min(item.offset.y + item.size.height + covered - layoutInfo.viewportEndOffset, item.offset.y.toFloat())
    if (way <= 0f) return
    var gone = 0f
    scroll { animate(0f, way, animationSpec = spec) { at, _ -> gone += scrollBy(at - gone) } }
}

/** As many equal columns as have at least [smallest] each; [narrowest] is what all cards have in common when some are a pixel wider. */
@Stable
private class PageColumns(private val smallest: Dp) : GridCells {
    var narrowest by mutableIntStateOf(0)
        private set

    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val count = ((availableSize + spacing) / (smallest.roundToPx() + spacing)).coerceAtLeast(1)
        val room = availableSize - spacing * (count - 1)
        narrowest = room / count
        return List(count) { narrowest + if (it < room % count) 1 else 0 }
    }
}

/** Corners of a card and the paper-wide border around its picture, whose corners have the same centre. */
private val CardRadius = 20.dp
private val CardBorder = 10.dp
private val PictureShape = RoundedCornerShape(CardRadius - CardBorder)

/** Width to height of the picture of a page. */
internal val PageEntity.shape: Float get() = if (isInfinite) 4f / 3f else (width / height).coerceIn(0.5f, 2f)

/**
 * Width to height of the pictures on all cards of a notebook: the tallest shape its pages have, not
 * counting a few that are out of the ordinary (one in ten). Those are fitted into it; an upright page
 * among slides is still two fifths as wide as they are.
 */
internal fun pictureShape(pages: List<PageEntity>): Float {
    if (pages.isEmpty()) return PaperSize.A4.run { width / height }
    val shapes = pages.map { it.shape }.sorted()
    return min(shapes[shapes.size / 10], shapes.first() * 2.5f)
}

@Composable
private fun PageGrid(
    pages: List<PageEntity>,
    currentPageId: String?,
    selection: Set<String>?,
    reorderEnabled: Boolean,
    filtered: Boolean,
    /** It goes on where the last one was. */
    view: PagesView,
    smallestCell: Dp,
    /** Width to height of the pictures ([pictureShape]). */
    shape: State<Float>,
    contentPadding: PaddingValues,
    /** What the pill covers of the lower edge once pages are chosen. */
    pillRoom: Dp,
    inPanel: Boolean,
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
    val columns = remember(smallestCell) { PageColumns(smallestCell) }
    LazyVerticalGrid(
        columns = columns,
        state = gridState,
        modifier = Modifier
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
                            if (move.from != move.to) {
                                currentOnMove(move.id, move.to)
                            } else if (move.still) {
                                currentOnHold(move.id)
                                // The pill comes over the last row: what was held stays in sight.
                                scope.launch { gridState.lift(move.to, with(density) { (pillRoom + 8.dp).toPx() }, motion.defaultSpatialSpec()) }
                            }
                        }
                    },
                ),
            ),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(if (inPanel) 8.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (inPanel) 8.dp else 12.dp),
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
                inPanel = inPanel,
                pictures = Modifier.asHighAsAll(columns, shape),
                onClick = { onTap(page) },
                modifier = Modifier
                    .zIndex(if (held) 2f else if (flies) 1f else 0f)
                    .then(if (held) Modifier else moving())
                    .then(if (held || flies) carry.onCard(page.id) else Modifier)
                    .graphicsLayer {
                        scaleX = 1f + 0.05f * lift.value
                        scaleY = 1f + 0.05f * lift.value
                        shadowElevation = 12.dp.toPx() * lift.value.coerceAtLeast(0f)
                        this.shape = RoundedCornerShape(CardRadius)
                    },
            )
        }
    }
}

/** The place of the pictures on the cards: as wide as the card and on all of them equally high. */
private fun Modifier.asHighAsAll(columns: PageColumns, shape: State<Float>): Modifier = layout { measurable, constraints ->
    val height = ((columns.narrowest - 2 * CardBorder.roundToPx()) / shape.value).roundToInt().coerceAtLeast(1)
    val picture = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
    layout(picture.width, picture.height) { picture.place(0, 0) }
}

/** A picture of this [shape] in the room it has. One that is almost of the shape of that room fills it to the pixel. */
private fun Modifier.fitted(shape: Float): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val wider = shape * height / width
    val picture = measurable.measure(
        when {
            abs(wider - 1f) < 0.02f -> Constraints.fixed(width, height)
            wider > 1f -> Constraints.fixed(width, (width / shape).roundToInt())
            else -> Constraints.fixed((height * shape).roundToInt(), height)
        },
    )
    layout(picture.width, picture.height) { picture.place(0, 0) }
}

/** Tag of a card in the grid, followed by the id of its page. */
internal const val PAGE_CARD_TAG = "page:"

/** Tag of the picture on it. */
internal const val PAGE_PICTURE_TAG = "picture:"

@Composable
private fun PageCell(
    page: PageEntity,
    number: Int,
    current: Boolean,
    selected: Boolean?,
    inPanel: Boolean,
    /** Makes the room for the picture. */
    pictures: Modifier,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val chosen = selected ?: current
    // A card is one tone away from what it lies on: the floating panel or the sheet.
    val tone = if (inPanel) {
        if (chosen) ChromeDefaults.wellSelectedColor else ChromeDefaults.wellColor
    } else {
        if (chosen) BnTheme.cardSelected else BnTheme.card
    }
    val ground = animateColorAsState(tone, motion.fastEffectsSpec(), label = "card")
    val name = stringResource(R.string.editor_contents_page, number)
    val here = stringResource(R.string.editor_pages_current)
    Column(
        modifier
            .testTag(PAGE_CARD_TAG + page.id)
            .clip(RoundedCornerShape(CardRadius))
            .drawBehind { drawRect(ground.value) }
            .clickable(role = if (selected == null) Role.Button else Role.Checkbox, onClick = onClick)
            .semantics {
                contentDescription = name
                if (selected != null) toggleableState = ToggleableState(selected) else if (current) stateDescription = here
            }
            .padding(CardBorder),
    ) {
        Box(pictures, Alignment.Center) {
            Box(Modifier.fitted(page.shape).testTag(PAGE_PICTURE_TAG + page.id)) {
                PageThumbnail(
                    page,
                    Modifier
                        .fillMaxSize()
                        .shadow(1.dp, PictureShape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
                        .clip(PictureShape),
                    // On a phone the cards are wide and the pixels small.
                    widthPx = if (inPanel) 360 else 480,
                    contentScale = if (page.isInfinite) ContentScale.Fit else ContentScale.Crop,
                )
                // The mark goes as it was.
                val marked = rememberLastNonNull(selected)
                androidx.compose.animation.AnimatedVisibility(
                    selected != null,
                    Modifier.align(Alignment.TopEnd).padding(6.dp),
                    enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.4f),
                    exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.4f),
                ) { PageMark(marked == true, page.paperColor) }
            }
        }
        Spacer(Modifier.height(8.dp))
        // The bookmark is drawn 3dp inside its box: it ends as far from the edge as the number begins.
        Row(Modifier.fillMaxWidth().heightIn(min = 20.dp).padding(start = 4.dp, end = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                number.toString(),
                style = BnTheme.type.numeral.copy(fontSize = 14.sp, lineHeight = 20.sp),
                color = if (chosen) scheme.onSurface else scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (page.bookmarked) {
                BnIcon(R.drawable.ms_bookmark_fill, stringResource(R.string.editor_pages_bookmarked), Modifier.size(18.dp), scheme.tertiary)
            }
        }
    }
}

/**
 * Says on a page of this [paper] whether it is chosen. It is drawn with ink on that paper, dark on a
 * light one and light on a dark one, whatever the theme: a ring when it is not, full of ink when it
 * is, and the tick is paper that was left out. A rim of paper parts it from what is on the page.
 */
@Composable
internal fun PageMark(chosen: Boolean, paper: Int) {
    val ground = Color(paper)
    val ink = BnTheme.paperInk(paper)
    val state = rememberChosen(chosen)
    Box(
        Modifier.size(25.dp).drawBehind {
            drawCircle(ground, alpha = 0.72f)
            val line = 1.5.dp.toPx()
            drawCircle(ink, size.minDimension / 2f - 1.5.dp.toPx() - line / 2f, alpha = 0.5f, style = Stroke(line))
        },
        Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().chosen(state).drawBehind {
                drawCircle(ground)
                drawCircle(ink, size.minDimension / 2f - 1.5.dp.toPx())
            },
            Alignment.Center,
        ) {
            BnIcon(R.drawable.ms_check, null, Modifier.size(16.dp), ground)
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
    val page = current?.takeIf { !it.isImported } ?: pages.firstOrNull { !it.isImported } ?: current
    if (page == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    EditorSheet(onDismiss) {
        var all by remember { mutableStateOf(allPages) }
        val editable = pages.filter { !it.isImported }
        PaperPanel(
            title = stringResource(R.string.editor_paper_title),
            initial = page.paper(),
            showSize = !page.isInfinite,
            confirmLabel = stringResource(R.string.editor_paper_apply),
            onBack = null,
            docId = page.docId,
            onConfirm = { spec ->
                val ids = if (all) editable.map { it.id } else listOf(page.id)
                onApply(ids, spec, !page.isInfinite, all)
            },
            // "Only this page" makes no sense on an imported PDF page.
            whichPages = if (editable.size > 1 && current?.isImported != true) {
                {
                    val pagesSpoken = pluralStringResource(R.plurals.paper_all_pages_spoken, editable.size, editable.size)
                    ChoiceRow(
                        options = listOf(false to stringResource(R.string.paper_this_page), true to pluralStringResource(R.plurals.paper_all_pages, editable.size, editable.size)),
                        selected = all,
                        onSelect = { all = it },
                        spoken = { if (it) pagesSpoken else null },
                    )
                }
            } else {
                null
            },
        )
    }
}
