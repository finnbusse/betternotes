package de.finnbusse.betternotes.feature.library.create

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.rememberUpdatedState
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.ColorSwatch
import de.finnbusse.betternotes.feature.editor.chrome.colorToHex
import de.finnbusse.betternotes.feature.library.components.LibrarySheetPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.PaperPicker
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.LibraryViewModel
import de.finnbusse.betternotes.feature.library.PdfImportState
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import de.finnbusse.betternotes.feature.library.components.PaletteSwatches
import de.finnbusse.betternotes.feature.library.components.SuggestedNameField
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.components.rememberSuggestedName
import de.finnbusse.betternotes.feature.library.sheets.FolderPickerSheet
import de.finnbusse.betternotes.feature.pdf.ImportFailure

/** Cover colour new documents start with: neutral, so nothing is colourful by default. */
const val DEFAULT_COVER_COLOR = NEUTRAL_COLOR

/**
 * The create menu of the notes browser: the ink-coloured FAB unfolds into the things that can be
 * made here.
 */
@Composable
fun CreateFabMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onNotebook: () -> Unit,
    onWhiteboard: () -> Unit,
    onImport: () -> Unit,
    onFolder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()
    val openLabel = stringResource(R.string.library_create)
    val closeLabel = stringResource(R.string.action_close)
    FloatingActionButtonMenu(
        expanded = expanded,
        modifier = modifier,
        button = {
            ToggleFloatingActionButton(
                checked = expanded,
                onCheckedChange = {
                    haptics.toggle(it)
                    onExpandedChange(it)
                },
                modifier = Modifier.semantics {
                    role = Role.Button
                    contentDescription = if (expanded) closeLabel else openLabel
                    stateDescription = ""
                },
                containerColor = ToggleFloatingActionButtonDefaults.containerColor(scheme.primary, scheme.primary),
                containerCornerRadius = { 28.dp },
            ) {
                Icon(
                    painter = painterResource(if (checkedProgress > 0.5f) R.drawable.ms_close else R.drawable.ms_add),
                    contentDescription = null,
                    modifier = Modifier.animateIcon(
                        checkedProgress = { checkedProgress },
                        color = ToggleFloatingActionButtonDefaults.iconColor(scheme.onPrimary, scheme.onPrimary),
                    ),
                )
            }
        },
    ) {
        @Composable
        fun entry(label: Int, icon: Int, onClick: () -> Unit) {
            FloatingActionButtonMenuItem(
                onClick = {
                    onExpandedChange(false)
                    onClick()
                },
                text = { Text(stringResource(label), style = MaterialTheme.typography.labelLarge) },
                icon = { BnIcon(icon, null, Modifier.size(22.dp)) },
                containerColor = BnTheme.cardSelected,
                contentColor = scheme.onSurface,
            )
        }
        entry(R.string.library_import, R.drawable.ms_upload_file, onImport)
        entry(R.string.library_field_folder, R.drawable.ms_create_new_folder, onFolder)
        entry(R.string.type_whiteboard, R.drawable.ms_draw_abstract, onWhiteboard)
        entry(R.string.type_notebook, R.drawable.ms_book, onNotebook)
    }
}

/** A row that shows where the new document goes and opens the folder picker. */
@Composable
private fun FolderField(data: LibraryData, actions: LibraryActions, folderId: String?, onPick: (String?) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val name = data.foldersById[folderId]?.name ?: stringResource(R.string.library_folder_root)
    BnListGroup {
        BnListRow(
            headline = name,
            icon = R.drawable.ms_folder,
            onClick = { picking = true },
            trailing = { BnIcon(R.drawable.ms_chevron_right, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant) },
        )
    }
    SheetHost(Unit.takeIf { picking }) {
        FolderPickerSheet(
            title = stringResource(R.string.library_folder_choose),
            data = data,
            currentId = folderId,
            excluded = emptySet(),
            onDismiss = { picking = false },
            onPick = {
                picking = false
                onPick(it)
            },
            onCreateFolder = { name ->
                picking = false
                actions.vm.createFolder(name, null, DEFAULT_COVER_COLOR) { onPick(it.id) }
            },
            createLabel = R.string.action_create,
        )
    }
}

/** [action] for the first call only: what a sheet creates it creates once, however often its button is tapped. */
@Composable
private fun rememberOnce(action: () -> Unit): () -> Unit {
    val latest by rememberUpdatedState(action)
    return remember {
        var done = false
        {
            if (!done) {
                done = true
                latest()
            }
        }
    }
}

/** "Neues Notizheft": title, cover colour, folder and paper; creates the notebook and opens it. */
@Composable
fun NewNotebookSheet(
    data: LibraryData,
    actions: LibraryActions,
    initialFolderId: String?,
    onDismiss: () -> Unit,
    onCreated: (docId: String) -> Unit,
) {
    val base = stringResource(R.string.type_notebook)
    val suggestion = remember(base) { LibraryLogic.nextTitle(base, data.documents.map { it.title } + data.trash.map { it.title }) }
    var title by rememberSuggestedName(suggestion)
    var cover by remember { mutableIntStateOf(DEFAULT_COVER_COLOR) }
    var folderId by remember { mutableStateOf(initialFolderId) }
    var spec by remember { mutableStateOf(actions.vm.defaultSpec()) }
    val create = rememberOnce {
        actions.vm.createNotebook(title.text.ifBlank { suggestion }, folderId, spec, cover) {
            onDismiss()
            onCreated(it)
        }
    }
    LibrarySheet(stringResource(R.string.library_new_notebook), onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            SuggestedNameField(title, { title = it }, suggestion, onDone = { create() })
            FieldLabel(stringResource(R.string.library_field_color))
            PaletteSwatches(cover, { cover = it })
            FieldLabel(stringResource(R.string.library_field_folder))
            FolderField(data, actions, folderId) { folderId = it }
            PaperPicker(
                spec = spec,
                onSpecChange = { spec = it },
                modifier = Modifier.fillMaxWidth(),
                showSize = true,
                contentPadding = 0.dp,
                bleed = LibrarySheetPadding,
                compactHeaders = true,
            )
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = { create() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.action_create))
        }
    }
}

/** "Neues Whiteboard": title, background and paper colour of the infinite canvas. */
@Composable
fun NewWhiteboardSheet(
    data: LibraryData,
    actions: LibraryActions,
    initialFolderId: String?,
    onDismiss: () -> Unit,
    onCreated: (docId: String) -> Unit,
) {
    val base = stringResource(R.string.type_whiteboard)
    val suggestion = remember(base) { LibraryLogic.nextTitle(base, data.documents.map { it.title } + data.trash.map { it.title }) }
    var title by rememberSuggestedName(suggestion)
    var template by remember { mutableStateOf(PaperTemplate.DOTTED) }
    var paper by remember { mutableIntStateOf(PaperColors.WHITE) }
    var folderId by remember { mutableStateOf(initialFolderId) }
    val haptics = rememberHaptics()
    val create = rememberOnce {
        actions.vm.createWhiteboard(title.text.ifBlank { suggestion }, folderId, template, paper, DEFAULT_COVER_COLOR) {
            onDismiss()
            onCreated(it)
        }
    }
    LibrarySheet(stringResource(R.string.library_new_whiteboard), onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            SuggestedNameField(title, { title = it }, suggestion, onDone = { create() })
            FieldLabel(stringResource(R.string.library_field_folder))
            FolderField(data, actions, folderId) { folderId = it }
            FieldLabel(stringResource(R.string.editor_paper_template))
            ChoiceRow(
                options = listOf(
                    PaperTemplate.BLANK to stringResource(R.string.template_blank),
                    PaperTemplate.DOTTED to stringResource(R.string.template_dotted),
                    PaperTemplate.GRID to stringResource(R.string.template_grid),
                ),
                selected = template,
                onSelect = { template = it },
            )
            FieldLabel(stringResource(R.string.library_field_paper_color))
            // The first colour, not the room around it, stands on the edge of the label above.
            FlowRow(Modifier.offset(x = (-9).dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PaperColors.all.forEach { argb ->
                    ColorSwatch(
                        color = argb,
                        selected = paper == argb,
                        onClick = {
                            haptics.tick()
                            paper = argb
                        },
                        label = stringResource(R.string.editor_color_value, colorToHex(argb)),
                        dotSize = 30.dp,
                        width = 48.dp,
                        height = 48.dp,
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = { create() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.action_create))
        }
    }
}

/**
 * Connected toggle buttons for a small set of exclusive options. The chosen one is the darker
 * tone of its surface, as in the editor (`ConnectedChoice`): ink belongs to the main action.
 */
@Composable
fun <T> ChoiceRow(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    /** True when the row sits on a card-toned surface: the idle segments are then paper-white. */
    onCard: Boolean = false,
) {
    val haptics = rememberHaptics()
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { index, (value, label) ->
            ToggleButton(
                checked = value == selected,
                onCheckedChange = {
                    if (value != selected) {
                        haptics.tick()
                        onSelect(value)
                    }
                },
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(
                    containerColor = if (onCard) BnTheme.pane else BnTheme.card,
                    contentColor = scheme.onSurfaceVariant,
                    checkedContainerColor = ChromeDefaults.wellSelectedColor,
                    checkedContentColor = scheme.onSurface,
                ),
            ) {
                Text(
                    label,
                    style = if (value == selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Progress and failure of the import of one document. Visible only while an import runs or after
 * it failed; a successful import opens the new document directly.
 */
@Composable
fun PdfImportSheet(vm: LibraryViewModel, onPickAnother: () -> Unit) {
    val state by vm.pdfImport.collectAsStateWithLifecycle()
    SheetHost(state.takeIf { it != PdfImportState.Idle }) { PdfImportSheet(it, vm, onPickAnother) }
}

@Composable
private fun PdfImportSheet(current: PdfImportState, vm: LibraryViewModel, onPickAnother: () -> Unit) {
    val (title, text) = when (current) {
        is PdfImportState.Failed -> when (current.reason) {
            ImportFailure.PASSWORD_PROTECTED -> R.string.library_import_locked_title to R.string.library_import_locked_text
            ImportFailure.UNREADABLE -> R.string.library_import_unreadable_title to R.string.library_import_unreadable_text
            ImportFailure.IO -> R.string.library_import_io_title to R.string.library_import_io_text
        }
        is PdfImportState.Unsupported if current.goodNotes -> R.string.library_import_goodnotes_title to R.string.library_import_goodnotes_text
        is PdfImportState.Unsupported -> R.string.library_import_unsupported_title to R.string.library_import_unsupported_text
        else -> R.string.library_import_running to R.string.library_import_running_text
    }
    val running = current as? PdfImportState.Running
    // One sheet for all of it: when something is wrong the running one says so.
    LibrarySheet(stringResource(title), onDismiss = vm::dismissImport, dismissible = running == null) {
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        if (running != null) {
            if (running.progress > 0f) {
                LinearWavyProgressIndicator(progress = { running.progress }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = vm::dismissImport, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.action_cancel))
            }
        } else {
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = vm::dismissImport, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_close)) }
                FilledTonalButton(
                    onClick = {
                        vm.dismissImport()
                        onPickAnother()
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.library_import_other)) }
            }
        }
    }
}
