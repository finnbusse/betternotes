package de.finnbusse.betternotes.feature.editor.chrome

import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.DocumentThumbnail
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.theme.BnTheme

/** The editor's bottom sheet: neutral pane fill, 28dp top corners, always fully expanded. */
@Composable
internal fun EditorSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = BnTheme.pane,
        contentColor = MaterialTheme.colorScheme.onSurface,
        content = content,
    )
}

/** Serif headline of a sheet (the one serif line of the view) with optional actions at the end. */
@Composable
internal fun SheetHeader(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 24.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title,
            style = BnTheme.type.headlineSerif,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

/** The single main action of a sheet or dialog: an ink-filled button with the expressive press morph. */
@Composable
internal fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, shapes = ButtonDefaults.shapes(), modifier = modifier.heightIn(min = 48.dp), enabled = enabled) {
        Text(text, maxLines = 1)
    }
}

/** Short text input for the document title. */
@Composable
internal fun RenameDialog(current: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(current, TextRange(0, current.length))) }
    val focus = remember { FocusRequester() }
    val valid = value.text.isNotBlank()
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_rename_title), style = MaterialTheme.typography.headlineSmallEmphasized) },
        text = {
            TextField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true,
                placeholder = { Text(stringResource(R.string.editor_rename_hint)) },
                shape = RoundedCornerShape(16.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = BnTheme.card,
                    unfocusedContainerColor = BnTheme.card,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) onRename(value.text.trim()) }),
            )
        },
        confirmButton = { PrimaryButton(stringResource(R.string.action_save), { onRename(value.text.trim()) }, enabled = valid) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.floating,
    )
}

/** Confirmation for destructive actions; the confirm button is the only use of the error colour. */
@Composable
internal fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.headlineSmallEmphasized) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.floating,
    )
}

/** Sheet behind the "+" of the tab strip: recently used documents to open as a tab. */
@Composable
internal fun DocumentPickerSheet(openDocIds: Set<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val library = LocalAppContainer.current.library
    val recents by remember(library) { library.observeRecents(40) }.collectAsState(initial = null)
    val all by remember(library) { library.observeDocuments() }.collectAsState(initial = null)
    EditorSheet(onDismiss) {
        val documents = remember(recents, all) {
            val recentList = recents ?: return@remember null
            val rest = (all ?: return@remember null).filter { doc -> recentList.none { it.id == doc.id } }
            recentList + rest
        }
        DocumentPickerContent(documents, openDocIds, onPick)
    }
}

@Composable
internal fun DocumentPickerContent(
    documents: List<DocumentEntity>?,
    openDocIds: Set<String>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        SheetHeader(stringResource(R.string.editor_documents_title))
        when {
            documents == null -> DelayedLoading(Modifier.fillMaxWidth().heightIn(min = 160.dp))
            documents.isEmpty() -> Box(Modifier.fillMaxWidth(), Alignment.Center) {
                EmptyState(
                    icon = R.drawable.ms_docs,
                    title = stringResource(R.string.editor_documents_empty_title),
                    message = stringResource(R.string.editor_documents_empty_message),
                    titleStyle = MaterialTheme.typography.titleMediumEmphasized,
                )
            }
            else -> LazyColumn(
                modifier = Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(20.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(documents, key = { it.id }) { document ->
                    DocumentRow(document, open = document.id in openDocIds, onClick = { onPick(document.id) })
                }
            }
        }
    }
}

@Composable
private fun DocumentRow(document: DocumentEntity, open: Boolean, onClick: () -> Unit) {
    val type = stringResource(
        when (document.type) {
            DocumentType.NOTEBOOK -> R.string.type_notebook
            DocumentType.WHITEBOARD -> R.string.type_whiteboard
            DocumentType.PDF -> R.string.type_pdf
        },
    )
    val pages = pluralStringResource(R.plurals.page_count, document.pageCount, document.pageCount)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(BnTheme.card)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DocumentThumbnail(
            document.id,
            Modifier
                .size(width = 40.dp, height = 52.dp)
                .shadow(1.dp, RoundedCornerShape(8.dp), ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
                .clip(RoundedCornerShape(8.dp))
                .background(Color(document.defaultPaperColor)),
            widthPx = 160,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                document.title.ifBlank { stringResource(R.string.editor_untitled) },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (document.type == DocumentType.WHITEBOARD) type else "$type · $pages",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (open) {
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.editor_documents_open),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
