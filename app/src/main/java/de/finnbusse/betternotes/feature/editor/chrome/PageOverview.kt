package de.finnbusse.betternotes.feature.editor.chrome

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.ui.PageThumbnail
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.pdf.TocEntry
import de.finnbusse.betternotes.feature.pdf.currentTocEntry
import de.finnbusse.betternotes.feature.pdf.tableOfContents
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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

/** Page management behind the overview: thin, main-safe wrappers around the repositories. */
@Stable
internal class PageActions(private val app: AppContainer, private val docId: String) {
    suspend fun add(position: Int, spec: PageSpec? = null): PageEntity = app.pages.addPage(docId, position, spec)

    suspend fun duplicate(ids: List<String>) {
        // Back to front so earlier copies do not shift the positions of later sources.
        app.pages.getPages(docId).filter { it.id in ids }.sortedByDescending { it.position }.forEach { app.pages.duplicatePage(it.id) }
    }

    /** Deletes pages; a notebook never ends up empty – a fresh blank page takes their place. */
    suspend fun delete(ids: List<String>) {
        val pages = app.pages.getPages(docId)
        val spec = if (deletionLeavesEmpty(pages, ids)) app.pages.defaultSpec(docId, pages.size) else null
        app.pages.deletePages(docId, ids)
        if (spec != null) app.pages.addPage(docId, 0, spec)
    }

    suspend fun move(from: Int, to: Int) = app.pages.movePage(docId, from, to)

    suspend fun setBookmarked(ids: List<String>, bookmarked: Boolean) = ids.forEach { app.pages.setBookmarked(it, bookmarked) }

    suspend fun changePaper(ids: List<String>, spec: PageSpec, resize: Boolean) = app.pages.updatePaper(
        ids = ids,
        template = spec.template,
        paperColor = spec.paperColor,
        spacing = spec.spacing,
        width = spec.width.takeIf { resize },
        height = spec.height.takeIf { resize },
    )

    suspend fun importPdf(position: Int, uri: Uri, onProgress: (Float) -> Unit): ImportResult =
        app.pdfImporter.insertIntoDocument(docId, position, uri, onProgress)
}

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
) {
    EditorSheet(onDismiss) {
        PageOverviewContent(docId, pages, currentIndex, onJump, onExport)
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
) {
    val app = LocalAppContainer.current
    val actions = remember(app, docId) { PageActions(app, docId) }
    val scope = rememberCoroutineScope()
    val haptics = rememberChromeHaptics()
    var mode by remember { mutableStateOf<OverviewMode>(if (initialContents) OverviewMode.Contents else OverviewMode.Grid) }
    val toc by produceState(contents.orEmpty(), docId, pages, contents) {
        if (contents != null) {
            value = contents
            return@produceState
        }
        val assets = pages.mapNotNull { it.pdfAsset }.distinct()
        value = if (assets.isEmpty()) emptyList() else tableOfContents(assets.associateWith { app.pdfSource.outline(docId, it) }, pages)
    }
    var selection by remember { mutableStateOf(initialSelection) }
    var bookmarksOnly by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var importProgress by remember { mutableStateOf<Float?>(null) }
    var importError by remember { mutableStateOf<ImportFailure?>(null) }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                importProgress = 0f
                val result = actions.importPdf(pages.size, uri) { importProgress = it }
                importProgress = null
                importError = (result as? ImportResult.Failed)?.reason
            }
        }
    }
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    AnimatedContent(
        targetState = mode,
        modifier = modifier,
        transitionSpec = { fadeIn(effects) togetherWith fadeOut(effects) },
        label = "overviewMode",
    ) { current ->
        when (current) {
            OverviewMode.Grid -> Box {
                Column {
                    // On narrow sheets "Contents" is an icon, so the title and the other chips keep their room.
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
                        BnChip(
                            label = stringResource(R.string.editor_pages_bookmarks),
                            selected = bookmarksOnly,
                            onClick = { bookmarksOnly = !bookmarksOnly },
                            icon = R.drawable.ms_bookmark,
                        )
                        BnChip(
                            label = stringResource(R.string.editor_pages_select),
                            selected = selection != null,
                            onClick = { selection = if (selection == null) emptySet() else null },
                        )
                        if (selection == null) AddPageButton(
                            onAddBlank = {
                                scope.launch {
                                    val page = actions.add(pages.size)
                                    haptics.confirm()
                                    onJump(page.position)
                                }
                            },
                            onPickPaper = { mode = OverviewMode.NewPagePaper },
                            onImportPdf = { pickPdf.launch(arrayOf("application/pdf")) },
                        )
                    }
                    importProgress?.let { progress ->
                        ProgressLine(stringResource(R.string.editor_pdf_importing), progress, Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                    }
                    importError?.let { reason ->
                        Text(
                            importFailureMessage(reason),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                    val shown = if (bookmarksOnly) pages.filter { it.bookmarked } else pages
                    if (shown.isEmpty()) {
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
                            pages = shown,
                            currentPageId = pages.getOrNull(currentIndex)?.id,
                            selection = selection,
                            reorderEnabled = !bookmarksOnly && selection == null,
                            filtered = bookmarksOnly,
                            onTap = { page ->
                                val selected = selection
                                if (selected == null) {
                                    onJump(page.position)
                                } else {
                                    haptics.tick()
                                    selection = if (page.id in selected) selected - page.id else selected + page.id
                                }
                            },
                            onMove = { from, to -> scope.launch { actions.move(from, to) } },
                        )
                    }
                }
                val selected = selection.orEmpty()
                AnimatedVisibility(
                    visible = selection != null,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                    enter = fadeIn(effects) + scaleIn(MaterialTheme.motionScheme.fastSpatialSpec(), initialScale = 0.9f),
                    exit = fadeOut(effects) + scaleOut(MaterialTheme.motionScheme.fastSpatialSpec(), targetScale = 0.9f),
                ) {
                    SelectionActionsPill(
                        count = selected.size,
                        allBookmarked = selected.isNotEmpty() && pages.filter { it.id in selected }.all { it.bookmarked },
                        onDuplicate = {
                            scope.launch {
                                actions.duplicate(selected.toList())
                                selection = null
                            }
                        },
                        onBookmark = { bookmark -> scope.launch { actions.setBookmarked(selected.toList(), bookmark) } },
                        onPaper = { mode = OverviewMode.ChangePaper(selected.toList()) },
                        onExport = { onExport(pages.filter { it.id in selected }.map { it.id }) },
                        onDelete = { confirmDelete = true },
                    )
                }
            }
            OverviewMode.Contents -> ContentsPanel(
                entries = toc,
                currentIndex = currentIndex,
                onBack = { mode = OverviewMode.Grid },
                onJump = onJump,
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
                        scope.launch {
                            val page = actions.add(pages.size, spec)
                            mode = OverviewMode.Grid
                            onJump(page.position)
                        }
                    },
                )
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
                        scope.launch {
                            actions.changePaper(current.ids.filter { id -> pages.firstOrNull { it.id == id }?.pdfAsset == null }, spec, resize = false)
                            selection = null
                            mode = OverviewMode.Grid
                        }
                    },
                )
            }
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
                scope.launch { actions.delete(ids) }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/**
 * The table of contents of the document's PDF pages: an indented list, the section of the current
 * page marked; a tap jumps to the section's page.
 */
@Composable
private fun ContentsPanel(entries: List<TocEntry>, currentIndex: Int, onBack: () -> Unit, onJump: (Int) -> Unit) {
    val current = currentTocEntry(entries, currentIndex)
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        // Bring the current section into view, but only when it is not visible already.
        val info = snapshotFlow { listState.layoutInfo }.first { it.totalItemsCount > 0 }
        val shown = info.visibleItemsInfo.any { it.index == current && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset }
        if (current > 0 && !shown) listState.scrollToItem((current - 2).coerceAtLeast(0))
    }
    Column {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack)
            SheetHeader(stringResource(R.string.editor_contents), Modifier.weight(1f))
        }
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
private fun SelectionActionsPill(
    count: Int,
    allBookmarked: Boolean,
    onDuplicate: () -> Unit,
    onBookmark: (Boolean) -> Unit,
    onPaper: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val enabled = count > 0
    BnFloatingSurface {
        Row(Modifier.padding(ChromeDefaults.PillPadding), verticalAlignment = Alignment.CenterVertically) {
            Text(
                pluralStringResource(R.plurals.editor_pages_selected, count, count),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            BnIconButton(R.drawable.ms_content_copy, stringResource(R.string.action_duplicate), onDuplicate, enabled = enabled)
            BnIconButton(
                if (allBookmarked) R.drawable.ms_bookmark_fill else R.drawable.ms_bookmark,
                stringResource(if (allBookmarked) R.string.editor_menu_bookmark_remove else R.string.editor_menu_bookmark_add),
                { onBookmark(!allBookmarked) },
                enabled = enabled,
            )
            BnIconButton(R.drawable.ms_description, stringResource(R.string.editor_pages_paper), onPaper, enabled = enabled)
            BnIconButton(R.drawable.ms_ios_share, stringResource(R.string.editor_menu_export), onExport, enabled = enabled)
            BnIconButton(R.drawable.ms_delete, stringResource(R.string.action_delete), onDelete, enabled = enabled)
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
    Column(modifier.verticalScroll(rememberScrollState())) {
        Row(Modifier.padding(start = if (onBack != null) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack)
            SheetHeader(title, Modifier.weight(1f))
        }
        header()
        PaperPicker(spec, { spec = it }, showSize = showSize)
        Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.End) {
            PrimaryButton(confirmLabel, { onConfirm(spec) })
        }
    }
}

// ------------------------------------------------------------------------------------------ grid

/** Long-press drag-and-drop for the page grid: the lifted cell follows the finger, others make room. */
@Stable
private class GridReorderState(private val grid: LazyGridState, private val onSwap: (Int, Int) -> Unit) {
    var draggingIndex by mutableStateOf<Int?>(null)
        private set
    private var dragged by mutableStateOf(Offset.Zero)
    private var initialOffset by mutableStateOf(Offset.Zero)

    private val draggingItem: LazyGridItemInfo?
        get() = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == draggingIndex }

    /** Translation of the lifted cell relative to the slot it currently occupies. */
    val draggingOffset: Offset
        get() = draggingItem?.let { initialOffset + dragged - it.offset.toOffset() } ?: Offset.Zero

    fun start(position: Offset): Boolean {
        val item = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.contains(position) } ?: return false
        draggingIndex = item.index
        initialOffset = item.offset.toOffset()
        dragged = Offset.Zero
        return true
    }

    fun drag(amount: Offset) {
        dragged += amount
        val item = draggingItem ?: return
        val size = item.size.toSize()
        val centre = item.offset.toOffset() + draggingOffset + Offset(size.width / 2f, size.height / 2f)
        val target = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index != item.index && it.contains(centre) } ?: return
        onSwap(item.index, target.index)
        draggingIndex = target.index
    }

    fun end() {
        draggingIndex = null
        dragged = Offset.Zero
        initialOffset = Offset.Zero
    }

    private fun LazyGridItemInfo.contains(point: Offset): Boolean =
        point.x >= offset.x && point.x <= offset.x + size.width && point.y >= offset.y && point.y <= offset.y + size.height
}

@Composable
private fun PageGrid(
    pages: List<PageEntity>,
    currentPageId: String?,
    selection: Set<String>?,
    reorderEnabled: Boolean,
    filtered: Boolean,
    onTap: (PageEntity) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
) {
    val haptics = rememberChromeHaptics()
    val gridState = rememberLazyGridState()
    // Optimistic order while dragging; the database order replaces it when it arrives.
    var order by remember(pages) { mutableStateOf(pages) }
    var dragStart by remember { mutableStateOf<Int?>(null) }
    val reorder = remember(gridState) {
        GridReorderState(gridState) { from, to ->
            order = order.moved(from, to)
            haptics.tick()
        }
    }
    val currentOnMove by rememberUpdatedState(onMove)
    val enabled by rememberUpdatedState(reorderEnabled)
    LaunchedEffect(currentPageId) {
        val index = pages.indexOfFirst { it.id == currentPageId }
        if (index > 0) gridState.scrollToItem(index)
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(136.dp),
        state = gridState,
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { position ->
                        if (enabled && reorder.start(position)) {
                            dragStart = reorder.draggingIndex
                            haptics.longPress()
                        }
                    },
                    onDrag = { change, amount ->
                        if (reorder.draggingIndex != null) {
                            change.consume()
                            reorder.drag(amount)
                        }
                    },
                    onDragEnd = {
                        val from = dragStart
                        val to = reorder.draggingIndex
                        reorder.end()
                        dragStart = null
                        if (from != null && to != null && from != to) currentOnMove(from, to)
                    },
                    onDragCancel = {
                        reorder.end()
                        dragStart = null
                        order = pages
                    },
                )
            },
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 88.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(order, key = { _, page -> page.id }) { index, page ->
            val dragging = reorder.draggingIndex == index
            val lift by animateFloatAsState(if (dragging) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "lift")
            PageCell(
                page = page,
                number = if (filtered) page.position + 1 else index + 1,
                current = page.id == currentPageId,
                selected = selection?.contains(page.id),
                onClick = { onTap(page) },
                modifier = Modifier
                    .zIndex(if (dragging) 1f else 0f)
                    .then(if (dragging) Modifier else Modifier.animateItem())
                    .graphicsLayer {
                        val offset = if (dragging) reorder.draggingOffset else Offset.Zero
                        translationX = offset.x
                        translationY = offset.y
                        scaleX = 1f + 0.05f * lift
                        scaleY = 1f + 0.05f * lift
                        shadowElevation = 12.dp.toPx() * lift
                        shape = RoundedCornerShape(20.dp)
                    },
            )
        }
    }
}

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
    val aspect = if (page.isInfinite) 4f / 3f else (page.width / page.height).coerceIn(0.5f, 2f)
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (current || selected == true) BnTheme.cardSelected else BnTheme.card)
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
            if (selected != null) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(24.dp)
                        .background(if (selected) scheme.primary else BnTheme.floating, CircleShape),
                    Alignment.Center,
                ) {
                    if (selected) BnIcon(R.drawable.ms_check, null, Modifier.size(16.dp), scheme.onPrimary)
                }
            }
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
    val page = pages.getOrNull(currentIndex) ?: pages.firstOrNull()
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
                if (pages.size > 1) {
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
