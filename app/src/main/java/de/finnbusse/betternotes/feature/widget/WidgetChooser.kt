package de.finnbusse.betternotes.feature.widget

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.StartSort
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.moving
import de.finnbusse.betternotes.core.ui.rememberLeavingSheetState
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.feature.library.components.DocumentCard
import de.finnbusse.betternotes.feature.library.components.LibrarySearchField
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.LibrarySheetPadding
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.feature.library.components.LocalNow
import de.finnbusse.betternotes.feature.library.components.rememberNameOrder
import de.finnbusse.betternotes.feature.library.sheets.PickRow
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * The sheet that asks what a widget of [kind] shall show; [current] is what it shows now.
 *
 * @param onDismiss the user chose nothing
 */
@Composable
internal fun WidgetChooser(
    kind: WidgetKind,
    current: WidgetSource?,
    onChoose: (WidgetSource) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var chosen by remember { mutableStateOf(false) }
    val sheet = rememberLeavingSheetState { if (!chosen) onDismiss() }
    // The sheet goes while the widget is drawn; a second tap on the way chooses nothing.
    val choose = { source: WidgetSource ->
        if (!chosen) {
            chosen = true
            onChoose(source)
            scope.launch { sheet.hide() }
        }
    }
    LibrarySheet(stringResource(question(kind, foldersOnly = false)), onDismiss = { if (!chosen) onDismiss() }, state = sheet, toTheEdge = true) {
        WidgetChoice(kind, current, foldersOnly = false, choose)
    }
}

@StringRes
internal fun question(kind: WidgetKind, foldersOnly: Boolean): Int = when {
    kind == WidgetKind.NOTEBOOK -> R.string.widget_choose_notebook
    foldersOnly -> R.string.widget_choose_folder
    else -> R.string.widget_choose_shelf
}

/**
 * What a widget of [kind] can show; the content of a sheet that reaches the edge.
 *
 * @param foldersOnly a widget for a folder is about to be placed: only which one is the question
 */
@Composable
internal fun ColumnScope.WidgetChoice(kind: WidgetKind, current: WidgetSource?, foldersOnly: Boolean, onChoose: (WidgetSource) -> Unit) {
    val app = LocalAppContainer.current
    val data by remember(app) { libraryOnceReady(app) }.collectAsState(LibraryData())
    val scope = rememberCoroutineScope()
    // For someone without a notebook: the first one, and the widget shows it. Made to the end even when the sheet goes.
    var making by remember { mutableStateOf(false) }
    val make = {
        if (!making) {
            making = true
            scope.launch {
                val made = app.scope.async { runCatching { QuickCreate.create(app, DocumentType.NOTEBOOK) }.getOrNull() }.await()
                making = false
                if (made != null) onChoose(WidgetSource.Notebook(made))
            }
        }
    }
    val now = LocalLibraryClock.current.millis()
    CompositionLocalProvider(LocalNow provides now) {
        when {
            !data.loaded -> DelayedLoading(Modifier.fillMaxWidth().height(240.dp))
            kind == WidgetKind.NOTEBOOK -> NotebookChoice(data, (current as? WidgetSource.Notebook)?.docId, onCreate = { make() }) { onChoose(WidgetSource.Notebook(it.id)) }
            else -> ShelfChoice(data, current, foldersOnly, onChoose)
        }
    }
}

/** The notebooks as the library shows them, pinned ones first; with a search once there are many. */
@Composable
private fun ColumnScope.NotebookChoice(data: LibraryData, current: String?, onCreate: () -> Unit, onChoose: (DocumentEntity) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val all = remember(data) { LibraryLogic.pinnedFirst(LibraryLogic.startDocuments(data.documents, null, StartSort.OPENED)) }
    val foot = sheetFoot()
    val shown = remember(all, query) { all.filter { it.title.contains(query.trim(), ignoreCase = true) } }
    val many = all.size > SEARCH_FROM
    if (many) {
        LibrarySearchField(query, { query = it }, stringResource(R.string.editor_pages_picker_search), Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
    }
    when {
        all.isEmpty() -> EmptyState(
            icon = R.drawable.ms_book,
            title = stringResource(R.string.widget_no_notebooks),
            message = stringResource(R.string.widget_no_notebooks_text),
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = foot),
            titleStyle = MaterialTheme.typography.titleMediumEmphasized,
        ) {
            Button(onClick = onCreate, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.widget_new_notebook))
            }
        }
        shown.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) {
            Text(stringResource(R.string.editor_pages_picker_no_match), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else -> LazyVerticalGrid(
            columns = GridCells.Adaptive(148.dp),
            // The sheet keeps its height while the search narrows the notebooks down.
            modifier = Modifier.weight(1f, fill = many),
            contentPadding = PaddingValues(bottom = foot),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(shown, key = { it.id }) { doc ->
                DocumentCard(doc, data.tagsOf(doc.id), onClick = { onChoose(doc) }, modifier = moving(), selected = doc.id == current)
            }
        }
    }
}

/** The notebooks opened last, the pinned ones, or those of a folder; or a folder alone. */
@Composable
private fun ColumnScope.ShelfChoice(data: LibraryData, current: WidgetSource?, foldersOnly: Boolean, onChoose: (WidgetSource) -> Unit) {
    val nameOrder = rememberNameOrder()
    val folders = remember(data, nameOrder) { LibraryLogic.flatten(LibraryLogic.buildFolderTree(data.folders, data.documents, nameOrder)) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = sheetFoot())) {
        if (!foldersOnly) {
            BnListGroup {
                PickRow(stringResource(R.string.widget_recent), 0, current == WidgetSource.Recent, { onChoose(WidgetSource.Recent) }) {
                    BnIcon(R.drawable.ms_history, null, Modifier.size(22.dp), quiet)
                }
                PickRow(stringResource(R.string.widget_pinned), 0, current == WidgetSource.Pinned, { onChoose(WidgetSource.Pinned) }) {
                    BnIcon(R.drawable.ms_keep, null, Modifier.size(22.dp), quiet)
                }
            }
            if (folders.isNotEmpty()) Spacer(Modifier.height(12.dp))
        }
        if (folders.isNotEmpty()) {
            BnListGroup {
                folders.forEach { node ->
                    val source = WidgetSource.Folder(node.folder.id)
                    PickRow(node.folder.name, node.depth, current == source, { onChoose(source) }) {
                        BnIcon(R.drawable.ms_folder, null, Modifier.size(22.dp), BnPalette.tone(node.folder.colorIndex).accent)
                    }
                }
            }
        }
    }
}

/** What a list that reaches the edge of the sheet keeps free at its end. */
@Composable
internal fun sheetFoot(): Dp = LibrarySheetPadding + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** The library as soon as it may be opened; nothing is read before. */
private fun libraryOnceReady(app: AppContainer): Flow<LibraryData> = flow {
    app.awaitLibrary()
    val library = app.library
    emitAll(
        combine(library.observeFolders(), library.observeDocuments(), library.observeTags(), library.observeDocumentTags()) { folders, documents, tags, documentTags ->
            LibraryData(loaded = true, folders = folders, documents = documents, tags = tags, documentTags = documentTags)
        },
    )
}

/** More notebooks than fit on the first look. */
private const val SEARCH_FROM = 12
