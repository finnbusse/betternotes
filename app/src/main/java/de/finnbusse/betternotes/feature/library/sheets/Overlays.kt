package de.finnbusse.betternotes.feature.library.sheets

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.ui.LocalSheetLeave
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.ExportState
import de.finnbusse.betternotes.feature.library.LibraryActions
import de.finnbusse.betternotes.feature.library.LibraryData
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.LibraryViewModel
import de.finnbusse.betternotes.feature.library.Overlay
import de.finnbusse.betternotes.feature.library.components.ActionBelow
import de.finnbusse.betternotes.feature.library.components.ColorDot
import de.finnbusse.betternotes.feature.library.components.ConfirmDialog
import de.finnbusse.betternotes.feature.library.components.DocumentAction
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.FolderAction
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.LibraryTextField
import de.finnbusse.betternotes.feature.library.components.PaletteSwatches
import de.finnbusse.betternotes.feature.library.components.ShortListGroup
import de.finnbusse.betternotes.feature.library.components.TextInputDialog
import de.finnbusse.betternotes.feature.library.components.asLongAsOpen
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.components.rememberNameOrder
import de.finnbusse.betternotes.feature.library.components.sheetScroll
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import de.finnbusse.betternotes.feature.library.create.DEFAULT_COVER_COLOR
import de.finnbusse.betternotes.feature.library.create.NewNotebookSheet
import de.finnbusse.betternotes.feature.library.create.NewWhiteboardSheet
import de.finnbusse.betternotes.feature.library.notes.TagChip
import de.finnbusse.betternotes.feature.library.trash.deleteItemsTitle
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.widget.WidgetSource

/** Maps a context-menu choice to its effect. [onSelect] enters the multi-select mode, where offered. */
@Composable
fun rememberDocumentActionHandler(
    actions: LibraryActions,
    onSelect: ((DocumentEntity) -> Unit)? = null,
): (DocumentAction, DocumentEntity) -> Unit {
    val copyFormat = stringResource(R.string.library_copy_title)
    val haptics = rememberHaptics()
    val select by rememberUpdatedState(onSelect)
    return remember(actions, copyFormat, haptics) {
        { action, doc ->
            when (action) {
                DocumentAction.SELECT -> select?.invoke(doc)
                DocumentAction.PIN -> {
                    haptics.toggle(!doc.favorite)
                    actions.setPinned(listOf(doc.id), !doc.favorite)
                }
                DocumentAction.RENAME -> actions.show(Overlay.RenameDocument(doc))
                DocumentAction.TAGS -> actions.show(Overlay.EditTags(setOf(doc.id)))
                DocumentAction.COLOR -> actions.show(Overlay.CoverColor(setOf(doc.id), doc.coverColor))
                DocumentAction.MOVE -> actions.show(Overlay.MoveDocuments(setOf(doc.id), doc.folderId))
                DocumentAction.DUPLICATE -> actions.vm.duplicate(listOf(doc.id)) { copyFormat.format(it) }
                DocumentAction.HOME_SCREEN -> actions.vm.addToHomeScreen(WidgetSource.Notebook(doc.id))
                DocumentAction.EXPORT -> actions.show(Overlay.Export(doc))
                DocumentAction.DELETE -> actions.vm.trash(listOf(doc.id))
            }
            Unit
        }
    }
}

fun LibraryActions.onFolderAction(action: FolderAction, folder: FolderEntity) = when (action) {
    FolderAction.RENAME -> show(Overlay.RenameFolder(folder))
    FolderAction.COLOR -> show(Overlay.FolderColor(folder))
    FolderAction.MOVE -> show(Overlay.MoveFolder(folder))
    FolderAction.HOME_SCREEN -> vm.addToHomeScreen(WidgetSource.Folder(folder.id))
    FolderAction.DELETE -> show(Overlay.DeleteFolder(folder))
}

/** Renders the sheet or dialog for [overlay]; a sheet that is closed slides out. */
@Composable
fun LibraryOverlays(
    overlay: Overlay?,
    data: LibraryData,
    actions: LibraryActions,
    onDismiss: () -> Unit,
    onOpenDocument: (docId: String) -> Unit,
) = SheetHost(overlay, which = { it }) { LibraryOverlay(it, data, actions, onDismiss, onOpenDocument) }

@Composable
private fun LibraryOverlay(
    overlay: Overlay,
    data: LibraryData,
    actions: LibraryActions,
    onDismiss: () -> Unit,
    onOpenDocument: (docId: String) -> Unit,
) {
    val vm = actions.vm
    when (overlay) {
        is Overlay.NewNotebook -> NewNotebookSheet(data, actions, overlay.folderId, onDismiss, onOpenDocument)
        is Overlay.NewWhiteboard -> NewWhiteboardSheet(data, actions, overlay.folderId, onDismiss, onOpenDocument)
        is Overlay.NewFolder -> NewFolderDialog(onDismiss) { name, color ->
            vm.createFolder(name, overlay.parentId, color)
            onDismiss()
        }
        is Overlay.RenameDocument -> TextInputDialog(
            title = stringResource(R.string.library_rename_document),
            initial = overlay.doc.title,
            confirmLabel = stringResource(R.string.action_save),
            onDismiss = onDismiss,
            onConfirm = {
                vm.renameDocument(overlay.doc.id, it)
                onDismiss()
            },
        )
        is Overlay.RenameFolder -> TextInputDialog(
            title = stringResource(R.string.library_rename_folder),
            initial = overlay.folder.name,
            confirmLabel = stringResource(R.string.action_save),
            onDismiss = onDismiss,
            onConfirm = {
                vm.renameFolder(overlay.folder.id, it)
                onDismiss()
            },
        )
        is Overlay.MoveDocuments -> FolderPickerSheet(
            title = stringResource(R.string.library_move_title),
            data = data,
            currentId = overlay.currentFolderId,
            nowhere = overlay.apart,
            excluded = emptySet(),
            onDismiss = onDismiss,
            onPick = {
                vm.moveDocuments(overlay.ids, it)
                onDismiss()
            },
            onCreateFolder = { name ->
                vm.createFolder(name, overlay.currentFolderId, DEFAULT_COVER_COLOR) { folder -> vm.moveDocuments(overlay.ids, folder.id) }
                onDismiss()
            },
        )
        is Overlay.MoveFolder -> FolderPickerSheet(
            title = stringResource(R.string.library_move_title),
            data = data,
            currentId = overlay.folder.parentId,
            excluded = remember(overlay, data.folders) { LibraryLogic.descendantIds(overlay.folder.id, data.folders) },
            onDismiss = onDismiss,
            onPick = {
                vm.moveFolder(overlay.folder.id, it)
                onDismiss()
            },
            onCreateFolder = { name ->
                vm.createFolder(name, overlay.folder.parentId, DEFAULT_COVER_COLOR) { folder -> vm.moveFolder(overlay.folder.id, folder.id) }
                onDismiss()
            },
        )
        is Overlay.EditTags -> TagAssignSheet(overlay.ids, data, actions, onDismiss)
        Overlay.ManageTags -> TagManagerSheet(data, actions, onDismiss)
        is Overlay.CoverColor -> ColorSheet(overlay.current, onDismiss) { vm.setCoverColor(overlay.ids, it) }
        is Overlay.FolderColor -> ColorSheet(overlay.folder.colorIndex, onDismiss) { vm.setFolderColor(overlay.folder.id, it) }
        is Overlay.Export -> ExportSheet(overlay.doc, actions, onDismiss)
        is Overlay.DeleteFolder -> ConfirmDialog(
            title = stringResource(R.string.library_delete_folder_title, overlay.folder.name),
            message = folderGoes(overlay.folder, data),
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = onDismiss,
            onConfirm = {
                vm.deleteFolder(overlay.folder)
                onDismiss()
            },
        )
        is Overlay.DeleteForever -> ConfirmDialog(
            title = pluralStringResource(
                R.plurals.library_delete_forever_title,
                overlay.ids.size,
                overlay.ids.size,
                data.trash.firstOrNull { it.id in overlay.ids }?.title.orEmpty(),
            ),
            message = if (inCopy(vm, overlay.ids)) {
                pluralStringResource(R.plurals.trash_forever_in_copy, overlay.ids.size)
            } else {
                stringResource(R.string.library_delete_forever_text)
            },
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = onDismiss,
            onConfirm = {
                vm.deleteForever(overlay.ids)
                onDismiss()
            },
        )
        is Overlay.DeleteItems -> ConfirmDialog(
            title = deleteItemsTitle(overlay.items),
            message = stringResource(R.string.library_delete_forever_text),
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = onDismiss,
            onConfirm = {
                vm.deleteItems(overlay.items)
                onDismiss()
            },
        )
        Overlay.EmptyTrash -> ConfirmDialog(
            title = stringResource(R.string.library_trash_empty_title),
            message = if (inCopy(vm, data.trash.map { it.id })) {
                if (data.deleted.isEmpty()) pluralStringResource(R.plurals.trash_empty_in_copy, data.trash.size, data.trash.size) else stringResource(R.string.trash_empty_all_in_copy)
            } else if (data.deleted.isEmpty()) {
                pluralStringResource(R.plurals.library_trash_empty_text, data.trash.size, data.trash.size)
            } else {
                stringResource(R.string.trash_empty_all_text)
            },
            confirmLabel = stringResource(R.string.library_trash_empty_confirm),
            onDismiss = onDismiss,
            onConfirm = {
                vm.emptyTrash()
                onDismiss()
            },
        )
    }
}

/** What goes with [folder]; null when nothing is in it. */
@Composable
private fun folderGoes(folder: FolderEntity, data: LibraryData): String? {
    val all = remember(folder, data.folders) { LibraryLogic.descendantIds(folder.id, data.folders) }
    return listOfNotNull(
        if (all.size > 1) stringResource(R.string.library_delete_folder_folders) else null,
        if (data.documents.any { it.folderId in all }) stringResource(R.string.library_delete_folder_notebooks) else null,
    ).takeIf { it.isNotEmpty() }?.joinToString(" ")
}

/** Whether the copy on the tablet has all of [notebooks]; no until that was looked up, which takes a moment. */
@Composable
private fun inCopy(vm: LibraryViewModel, notebooks: Collection<String>): Boolean =
    produceState(false, notebooks) { value = vm.inCopy(notebooks) }.value

@Composable
private fun NewFolderDialog(onDismiss: () -> Unit, onCreate: (name: String, colorIndex: Int) -> Unit) {
    var color by remember { mutableIntStateOf(DEFAULT_COVER_COLOR) }
    TextInputDialog(
        title = stringResource(R.string.library_new_folder),
        initial = "",
        placeholder = stringResource(R.string.library_field_name),
        confirmLabel = stringResource(R.string.action_create),
        onDismiss = onDismiss,
        onConfirm = { onCreate(it, color) },
        extra = {
            FieldLabel(stringResource(R.string.library_field_color))
            PaletteSwatches(color, { color = it })
        },
    )
}

// ---------------------------------------------------------------------------------------------
// Folder picker
// ---------------------------------------------------------------------------------------------

/**
 * Chooses a destination folder. A tap picks immediately. Folders in [excluded] are not offered
 * (a folder cannot move into itself). [onCreateFolder] makes a folder with the given name in
 * [currentId], where one is, and picks it; [createLabel] says what that does. With [nowhere] what
 * is moved lies at different places, and none of them is marked.
 */
@Composable
fun FolderPickerSheet(
    title: String,
    data: LibraryData,
    currentId: String?,
    excluded: Set<String>,
    onDismiss: () -> Unit,
    onPick: (folderId: String?) -> Unit,
    onCreateFolder: (name: String) -> Unit,
    @StringRes createLabel: Int = R.string.library_move_create,
    nowhere: Boolean = false,
) {
    val nameOrder = rememberNameOrder()
    val rows = remember(data.folders, data.documents, excluded, nameOrder) {
        LibraryLogic.flatten(LibraryLogic.buildFolderTree(data.folders, data.documents, nameOrder)).filter { it.folder.id !in excluded }
    }
    var creating by remember { mutableStateOf(false) }
    LibrarySheet(title, onDismiss) {
        Column(Modifier.weight(1f, fill = false).sheetScroll()) {
            BnListGroup {
                PickRow(stringResource(R.string.library_folder_root), 0, currentId == null && !nowhere, { onPick(null) }) {
                    BnIcon(R.drawable.ms_note_stack, null, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                }
                rows.forEach { node ->
                    PickRow(node.folder.name, node.depth + 1, node.folder.id == currentId, { onPick(node.folder.id) }) {
                        BnIcon(R.drawable.ms_folder, null, Modifier.size(22.dp), BnPalette.tone(node.folder.colorIndex).accent)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { creating = true }, shapes = ButtonDefaults.shapes()) {
            BnIcon(R.drawable.ms_create_new_folder, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.library_new_folder))
        }
    }
    if (creating) {
        TextInputDialog(
            title = stringResource(R.string.library_new_folder),
            initial = "",
            placeholder = stringResource(R.string.library_field_name),
            confirmLabel = stringResource(createLabel),
            onDismiss = { creating = false },
            onConfirm = {
                creating = false
                onCreateFolder(it)
            },
        )
    }
}

/** Row of a [BnListGroup] that offers a place, [depth] steps below the top; [selected] is where one is. */
@Composable
internal fun PickRow(label: String, depth: Int, selected: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) BnTheme.cardSelected else BnTheme.card)
            .clickable(onClick = onClick)
            .semantics { this.selected = selected }
            .heightIn(min = 56.dp)
            .padding(start = 16.dp + 20.dp * depth.coerceAtMost(5), end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(16.dp))
        Text(
            label,
            style = if (selected) MaterialTheme.typography.titleSmallEmphasized else MaterialTheme.typography.titleSmall,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) BnIcon(R.drawable.ms_check, null, Modifier.size(20.dp), scheme.onSurface)
    }
}

// ---------------------------------------------------------------------------------------------
// Tags
// ---------------------------------------------------------------------------------------------

@Composable
private fun NewTagField(data: LibraryData, onCreate: (name: String, colorIndex: Int) -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue("")) }
    val submit = {
        val clean = name.text.trim()
        if (clean.isNotEmpty()) {
            onCreate(clean, data.tags.size % BnPalette.size)
            name = TextFieldValue("")
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LibraryTextField(name, { name = it }, Modifier.weight(1f), placeholder = stringResource(R.string.library_tags_new), onDone = submit)
        FilledTonalButton(onClick = submit, enabled = name.text.isNotBlank(), shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.action_add))
        }
    }
}

/** Assigns tags to one or several documents; a tag counts as set when every document has it. */
@Composable
private fun TagAssignSheet(ids: Set<String>, data: LibraryData, actions: LibraryActions, onDismiss: () -> Unit) {
    val vm = actions.vm
    LibrarySheet(stringResource(R.string.library_action_tags), onDismiss) {
        if (data.tags.isEmpty()) {
            Text(
                stringResource(R.string.library_tags_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
        } else {
            FlowRow(
                Modifier.weight(1f, fill = false).sheetScroll(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                data.tags.forEach { tag ->
                    val assigned = ids.all { id -> data.tagsOf(id).any { it.id == tag.id } }
                    TagChip(tag, assigned) { vm.setTagAssigned(ids, tag.id, !assigned) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        NewTagField(data) { name, color -> vm.createTag(name, color) { vm.setTagAssigned(ids, it.id, true) } }
        Spacer(Modifier.height(20.dp))
        Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (data.tags.isNotEmpty()) {
                TextButton(onClick = { actions.show(Overlay.ManageTags) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.library_tags_manage))
                }
            }
            Button(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_done)) }
        }
    }
}

/** Create, rename, recolour and delete tags. */
@Composable
private fun TagManagerSheet(data: LibraryData, actions: LibraryActions, onDismiss: () -> Unit) {
    val vm = actions.vm
    var editing by remember { mutableStateOf<TagEntity?>(null) }
    var deleting by remember { mutableStateOf<TagEntity?>(null) }
    val counts = remember(data.documentTags) {
        val map = HashMap<String, Int>()
        data.documentTags.values.forEach { tags -> tags.forEach { map[it.id] = (map[it.id] ?: 0) + 1 } }
        map
    }
    LibrarySheet(stringResource(R.string.library_tags_manage), onDismiss) {
        if (data.tags.isEmpty()) {
            Text(
                stringResource(R.string.library_tags_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Column(Modifier.weight(1f, fill = false).sheetScroll()) {
                ShortListGroup(data.tags, key = { it.id }) { tag ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(BnTheme.card)
                            .clickable { editing = tag }
                            .heightIn(min = 56.dp)
                            .padding(start = 16.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(22.dp), Alignment.Center) { ColorDot(BnPalette.tone(tag.colorIndex).accent) }
                        Spacer(Modifier.width(16.dp))
                        Text(
                            tag.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            (counts[tag.id] ?: 0).toString(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        BnIconButton(R.drawable.ms_edit, stringResource(R.string.library_tags_edit), { editing = tag }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        NewTagField(data) { name, color -> vm.createTag(name, color) }
    }
    editing?.let { tag ->
        var color by remember(tag.id) { mutableIntStateOf(tag.colorIndex) }
        TextInputDialog(
            title = stringResource(R.string.library_tags_edit),
            initial = tag.name,
            confirmLabel = stringResource(R.string.action_save),
            onDismiss = { editing = null },
            problem = { name ->
                if (data.tags.any { it.id != tag.id && it.name.equals(name, ignoreCase = true) }) stringResource(R.string.library_tags_exists) else null
            },
            onConfirm = {
                vm.updateTag(tag.copy(name = it, colorIndex = color))
                editing = null
            },
            extra = {
                FieldLabel(stringResource(R.string.library_field_color))
                PaletteSwatches(color, { color = it })
                Spacer(Modifier.height(8.dp))
                // Removes the tag from every document: confirm first.
                ActionBelow(
                    stringResource(R.string.library_tags_delete),
                    {
                        deleting = tag
                        editing = null
                    },
                    R.drawable.ms_delete,
                    MaterialTheme.colorScheme.error,
                )
            },
        )
    }
    deleting?.let { tag ->
        val count = counts[tag.id] ?: 0
        ConfirmDialog(
            title = stringResource(R.string.library_tags_delete_title, tag.name),
            message = pluralStringResource(R.plurals.library_tags_delete_message, count, count),
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = { deleting = null },
            onConfirm = {
                vm.deleteTag(tag.id)
                deleting = null
            },
            destructive = true,
        )
    }
}

@Composable
private fun ColorSheet(current: Int?, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    LibrarySheet(stringResource(R.string.library_action_color), onDismiss) {
        PaletteSwatches(current, {
            onPick(it)
            onDismiss()
        })
    }
}

// ---------------------------------------------------------------------------------------------
// Export
// ---------------------------------------------------------------------------------------------

private enum class ExportTarget { SHARE, SAVE }

/** Exports one document as PDF or images, then shares it or saves it to a chosen place. */
@Composable
private fun ExportSheet(doc: DocumentEntity, actions: LibraryActions, onDismiss: () -> Unit) {
    val vm = actions.vm
    val exporter = LocalAppContainer.current.exporter
    val context = LocalContext.current
    val export by vm.export.collectAsStateWithLifecycle()
    val state = asLongAsOpen(export)
    var format by remember { mutableStateOf(ExportFormat.PDF) }
    var includePaper by remember { mutableStateOf(true) }
    var target by remember { mutableStateOf<ExportTarget?>(null) }
    val close = {
        target = null
        vm.resetExport()
        onDismiss()
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val ready = vm.export.value as? ExportState.Ready
        if (uri != null && ready != null) vm.saveExport(ready.result, uri)
        close()
    }
    // Closed, it has done so already, and by the time it has slid out the next one may be exporting.
    val leave = LocalSheetLeave.current
    DisposableEffect(Unit) { onDispose { if (leave?.leaving != true) vm.resetExport() } }
    LaunchedEffect(export, target) {
        val ready = export as? ExportState.Ready ?: return@LaunchedEffect
        when (target) {
            ExportTarget.SHARE -> {
                runCatching { context.startActivity(exporter.shareIntent(ready.result)) }
                close()
            }
            ExportTarget.SAVE -> runCatching { saver.launch(ready.result.file.name) }
            null -> Unit
        }
        target = null
    }
    val running = state is ExportState.Running
    LibrarySheet(stringResource(R.string.library_export_title), onDismiss = close, dismissible = !running) {
        Text(doc.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (running) {
            val progress = (state as ExportState.Running).progress
            Spacer(Modifier.height(20.dp))
            if (progress > 0f) {
                LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.library_export_running), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = close, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.action_cancel))
            }
        } else {
            FieldLabel(stringResource(R.string.library_export_format))
            ChoiceRow(
                options = listOf(
                    ExportFormat.PDF to stringResource(R.string.type_pdf),
                    ExportFormat.PNG to stringResource(R.string.library_export_images),
                ),
                selected = format,
                onSelect = { format = it },
            )
            Spacer(Modifier.height(12.dp))
            BnListGroup {
                BnListRow(
                    headline = stringResource(R.string.library_export_paper),
                    supporting = stringResource(R.string.library_export_paper_text),
                    onClick = { includePaper = !includePaper },
                    trailing = { Switch(checked = includePaper, onCheckedChange = { includePaper = it }) },
                )
            }
            if (state is ExportState.Failed) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.library_export_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = {
                        target = ExportTarget.SAVE
                        vm.export(doc.id, format, includePaper)
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.library_export_save)) }
                Button(
                    onClick = {
                        target = ExportTarget.SHARE
                        vm.export(doc.id, format, includePaper)
                    },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    BnIcon(R.drawable.ms_ios_share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_share))
                }
            }
        }
    }
}
