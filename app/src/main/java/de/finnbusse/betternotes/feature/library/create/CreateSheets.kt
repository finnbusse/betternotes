package de.finnbusse.betternotes.feature.library.create

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.LibraryViewModel
import de.finnbusse.betternotes.feature.library.PdfImportState
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import de.finnbusse.betternotes.feature.library.components.SuggestedNameField
import de.finnbusse.betternotes.feature.library.components.Swatch
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.components.rememberSuggestedName
import de.finnbusse.betternotes.feature.library.components.sheetScroll
import de.finnbusse.betternotes.feature.library.sheets.FolderPickerSheet
import de.finnbusse.betternotes.feature.paper.DotReach
import de.finnbusse.betternotes.feature.paper.DotRow
import de.finnbusse.betternotes.feature.paper.OwnColour
import de.finnbusse.betternotes.feature.paper.PaperRow
import de.finnbusse.betternotes.feature.paper.PaperSettings
import de.finnbusse.betternotes.feature.paper.SideChoice
import de.finnbusse.betternotes.feature.paper.available
import de.finnbusse.betternotes.feature.paper.chosen
import de.finnbusse.betternotes.feature.paper.rememberPaperWords
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import kotlinx.coroutines.launch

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
                actions.vm.createFolder(name, folderId, DEFAULT_COVER_COLOR) { onPick(it.id) }
            },
            createLabel = R.string.action_create,
        )
    }
}

/** Something that happens once, however often its button is tapped; it can be tried [again] when it did not. */
@Stable
private class Once {
    private var done = false

    operator fun invoke(action: () -> Unit) {
        if (done) return
        done = true
        action()
    }

    fun again() {
        done = false
    }
}

/** What a sheet for something new shows: all of it, the settings of its paper, or the colour of that. */
private enum class NewStep { FORM, PAPER, COLOUR }

/** Less room than this for what is chosen, and the button that ends it scrolls along. */
private val RoomForForm = 240.dp

/**
 * The sheet for a new notebook or a whiteboard ([board]): [above] its paper and [below] it is what else there is to
 * say, [create] ends it. Everything about the paper that one does not want to choose each time lies one level deeper.
 */
@Composable
private fun NewDocumentSheet(
    @StringRes title: Int,
    board: Boolean,
    settings: AppSettings,
    onDismiss: () -> Unit,
    create: (PageSpec) -> Unit,
    above: @Composable ColumnScope.(onDone: () -> Unit) -> Unit,
    below: @Composable ColumnScope.() -> Unit,
) {
    val app = LocalAppContainer.current
    val focus = LocalFocusManager.current
    var step by remember { mutableStateOf(NewStep.FORM) }
    var paper by remember { mutableStateOf(settings.paper.available(app.ownPapers::has)) }
    val spec = paper.chosen(board)
    val own by app.ownPapers.papers.collectAsStateWithLifecycle()
    val onCreate = { create(spec) }
    val saveAsUsual: () -> Unit = { app.scope.launch { app.settings.update { it.withDefaultPaper(spec) } } }
    LibrarySheet(
        stringResource(
            when (step) {
                NewStep.FORM -> title
                NewStep.PAPER -> R.string.paper_adjust
                NewStep.COLOUR -> R.string.paper_own_colour
            },
        ),
        onDismiss,
        onBack = { step = NewStep.entries[(step.ordinal - 1).coerceAtLeast(0)] }.takeIf { step != NewStep.FORM },
    ) {
        StepContent(step, Modifier.weight(1f, fill = false), depth = { it.ordinal }) { shown ->
            when (shown) {
                NewStep.FORM -> BoxWithConstraints {
                    val button: @Composable ColumnScope.() -> Unit = { LastAction(R.string.action_create, onCreate) }
                    val stays = maxHeight >= RoomForForm + ButtonDefaults.MinHeight + 16.dp
                    Column {
                        Column(Modifier.weight(1f, fill = false).sheetScroll()) {
                            above(onCreate)
                            PaperLabel(spec, if (board) settings.paper.board(spec.template.pattern) else settings.paper.spec(spec.template.pattern))
                            PaperRow(
                                paper,
                                { paper = it },
                                onAdjust = {
                                    focus.clearFocus()
                                    step = NewStep.PAPER
                                },
                                own = own.firstOrNull { it.id == spec.own?.paper },
                                board = board,
                            )
                            if (spec.own == null) SideChoice(paper, { paper = it }, Modifier.padding(top = 8.dp), board)
                            below()
                            if (!stays) button()
                        }
                        if (stays) button()
                    }
                }
                NewStep.PAPER -> Column {
                    PaperSettings(
                        paper,
                        { paper = it },
                        onOwnColour = { step = NewStep.COLOUR },
                        Modifier.weight(1f, fill = false),
                        board = board,
                        onSaveAsUsual = saveAsUsual.takeIf { settings.paper.with(spec) != settings.paper },
                    )
                    LastAction(R.string.action_done) { step = NewStep.FORM }
                }
                NewStep.COLOUR -> OwnColour(paper, { paper = it }, board = board)
            }
        }
    }
}

/** What ends a step of the sheet, below all of it. */
@Composable
private fun ColumnScope.LastAction(@StringRes label: Int, onClick: () -> Unit) =
    Button(onClick = onClick, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End).padding(top = 16.dp)) { Text(stringResource(label)) }

/** The heading of the papers; at the end of its line what the chosen one has otherwise than [usual]. */
@Composable
private fun PaperLabel(spec: PageSpec, usual: PageSpec) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    FieldLabel(stringResource(R.string.editor_paper_title), Modifier.alignByBaseline())
    Text(
        rememberPaperWords().differences(spec, usual),
        Modifier.weight(1f).alignByBaseline(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal),
        textAlign = TextAlign.End,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The colours of a notebook from edge to edge, in rows that are all full. */
@Composable
private fun CoverColours(selected: Int, onSelect: (Int) -> Unit) {
    val haptics = rememberHaptics()
    DotRow(BnPalette.size, CoverDot, least = 33.dp) { index, width ->
        Swatch(
            color = BnPalette.tone(index).accent,
            selected = selected == index,
            label = stringResource(R.string.library_color_n, index + 1),
            onClick = {
                haptics.tick()
                onSelect(index)
            },
            width = width,
            height = DotReach,
        )
    }
}

/** The dot of a [Swatch]. */
private val CoverDot = 24.dp

/** "Neues Heft": name, colour, paper and folder; creates the notebook and opens it. */
@Composable
fun NewNotebookSheet(
    data: LibraryData,
    actions: LibraryActions,
    initialFolderId: String?,
    onDismiss: () -> Unit,
    onCreated: (docId: String) -> Unit,
) {
    val settings by actions.vm.settings.collectAsStateWithLifecycle()
    val base = stringResource(R.string.type_notebook)
    val suggestion = remember(base) { LibraryLogic.nextTitle(base, data.documents.map { it.title } + data.trash.map { it.title }) }
    var title by rememberSuggestedName(suggestion)
    var cover by remember { mutableIntStateOf(DEFAULT_COVER_COLOR) }
    var folderId by remember { mutableStateOf(initialFolderId) }
    val once = remember { Once() }
    NewDocumentSheet(
        R.string.library_new_notebook,
        board = false,
        settings = settings,
        onDismiss = onDismiss,
        create = { spec ->
            once {
                actions.vm.createNotebook(title.text.ifBlank { suggestion }, folderId, spec, cover, onFailed = once::again) {
                    onDismiss()
                    onCreated(it)
                }
            }
        },
        above = { onDone ->
            SuggestedNameField(title, { title = it }, suggestion, onDone)
            FieldLabel(stringResource(R.string.library_field_color))
            CoverColours(cover) { cover = it }
        },
        below = {
            FieldLabel(stringResource(R.string.library_field_folder))
            FolderField(data, actions, folderId) { folderId = it }
        },
    )
}

/** "Neues Whiteboard": as a new notebook, with the ground of the infinite canvas in place of the paper. */
@Composable
fun NewWhiteboardSheet(
    data: LibraryData,
    actions: LibraryActions,
    initialFolderId: String?,
    onDismiss: () -> Unit,
    onCreated: (docId: String) -> Unit,
) {
    val settings by actions.vm.settings.collectAsStateWithLifecycle()
    val base = stringResource(R.string.type_whiteboard)
    val suggestion = remember(base) { LibraryLogic.nextTitle(base, data.documents.map { it.title } + data.trash.map { it.title }) }
    var title by rememberSuggestedName(suggestion)
    var folderId by remember { mutableStateOf(initialFolderId) }
    val once = remember { Once() }
    NewDocumentSheet(
        R.string.library_new_whiteboard,
        board = true,
        settings = settings,
        onDismiss = onDismiss,
        create = { spec ->
            once {
                actions.vm.createWhiteboard(title.text.ifBlank { suggestion }, folderId, spec, DEFAULT_COVER_COLOR) {
                    onDismiss()
                    onCreated(it)
                }
            }
        },
        above = { onDone -> SuggestedNameField(title, { title = it }, suggestion, onDone) },
        below = {
            FieldLabel(stringResource(R.string.library_field_folder))
            FolderField(data, actions, folderId) { folderId = it }
        },
    )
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
    /** How an option is read aloud if not as it is written. */
    spoken: (T) -> String? = { null },
    /** Before the words of an option. */
    leading: (@Composable (T) -> Unit)? = null,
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
                modifier = Modifier.weight(1f).semantics {
                    role = Role.RadioButton
                    spoken(value)?.let { contentDescription = it }
                },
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
                // Several share the row: the words get the room.
                contentPadding = PaddingValues(horizontal = if (options.size >= 3) 4.dp else 12.dp),
            ) {
                if (leading != null) {
                    leading(value)
                    Spacer(Modifier.width(8.dp))
                }
                val style = if (value == selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge
                Text(
                    label,
                    style = style,
                    maxLines = 1,
                    // With large letters a word is rather a little smaller than cut.
                    autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = style.fontSize),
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
