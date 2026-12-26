package de.finnbusse.betternotes.feature.library.goodnotes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.asLongAsOpen
import de.finnbusse.betternotes.feature.library.components.sheetScroll

/** MIME types document providers use for zip archives. */
private val ZIP_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "application/x-zip", "application/octet-stream")

/**
 * "Import from GoodNotes": explains how to get the export out of GoodNotes, lets the user pick
 * the zip or the backup folder, then shows progress and the summary. The import itself runs in
 * the application scope; closing the sheet does not stop it.
 *
 * This is the entry point for every place that offers the import (library create menu, Settings).
 */
@Composable
fun GoodNotesImportSheet(onDismiss: () -> Unit) {
    val import = GoodNotesImport.of(LocalAppContainer.current)
    GoodNotesImportSheet(import, onDismiss)
}

@Composable
internal fun GoodNotesImportSheet(import: GoodNotesImport, onDismiss: () -> Unit) {
    val state by import.state.collectAsStateWithLifecycle()
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) import.importZip(uri)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) import.importFolder(uri)
    }
    GoodNotesImportSheetLayout(
        // Closing it acknowledges a summary; it still says so while it slides out.
        state = asLongAsOpen(state),
        onPickZip = { runCatching { zipPicker.launch(ZIP_TYPES) } },
        onPickFolder = { runCatching { folderPicker.launch(null) } },
        onCancel = import::cancel,
        onClose = {
            // Closing a summary acknowledges it; a running import goes on in the background.
            import.dismiss()
            onDismiss()
        },
    )
}

/** The sheet for a given [state] (screenshots render every state through this). */
@Composable
internal fun GoodNotesImportSheetLayout(
    state: GoodNotesImportState,
    onPickZip: () -> Unit,
    onPickFolder: () -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    val title = when (state) {
        GoodNotesImportState.Idle -> R.string.library_goodnotes_entry
        is GoodNotesImportState.Running -> R.string.library_goodnotes_running_title
        is GoodNotesImportState.Finished -> when {
            state.problem != null -> R.string.library_goodnotes_problem_title
            state.cancelled -> R.string.library_goodnotes_cancelled_title
            else -> R.string.library_goodnotes_done_title
        }
    }
    LibrarySheet(stringResource(title), onDismiss = onClose) {
        GoodNotesImportContent(state, onPickZip, onPickFolder, onCancel, onClose)
    }
}

/** The sheet's body for [state] (separate so screenshots can show every state). */
@Composable
internal fun ColumnScope.GoodNotesImportContent(
    state: GoodNotesImportState,
    onPickZip: () -> Unit,
    onPickFolder: () -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    when (state) {
        GoodNotesImportState.Idle -> {
            Text(stringResource(R.string.library_goodnotes_intro), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            BnListGroup {
                BnListRow(
                    headline = stringResource(R.string.library_goodnotes_pick_zip),
                    supporting = stringResource(R.string.library_goodnotes_pick_zip_text),
                    icon = R.drawable.ms_folder_zip,
                    onClick = onPickZip,
                )
                BnListRow(
                    headline = stringResource(R.string.library_goodnotes_pick_folder),
                    supporting = stringResource(R.string.library_goodnotes_pick_folder_text),
                    icon = R.drawable.ms_folder_open,
                    onClick = onPickFolder,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.Top) {
                BnIcon(R.drawable.ms_stylus_note, null, Modifier.padding(top = 1.dp).size(18.dp), scheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.library_goodnotes_ink_note), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
        is GoodNotesImportState.Running -> {
            val progress = state.progress
            Text(
                progressLine(progress),
                style = MaterialTheme.typography.bodyLarge,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(16.dp))
            if (progress is ImportProgress.Importing && progress.total > 0) {
                LinearWavyProgressIndicator(progress = { progress.done.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.library_goodnotes_background), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onCancel, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) }
                TextButton(onClick = onClose, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_close)) }
            }
        }
        is GoodNotesImportState.Finished -> {
            val summary = state.summary
            val lines = buildList {
                when (state.problem) {
                    SourceProblem.UNREADABLE -> add(stringResource(R.string.library_goodnotes_problem_unreadable))
                    SourceProblem.TOO_MANY_ENTRIES -> add(stringResource(R.string.library_goodnotes_problem_too_many))
                    null -> Unit
                }
                if (state.cancelled) add(stringResource(R.string.library_goodnotes_cancelled_text))
            }
            lines.forEach {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
            }
            if (state.problem == null) {
                Text(summaryLine(summary), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
            }
            if (summary.failed.isNotEmpty()) {
                FieldLabel(stringResource(R.string.library_goodnotes_failed_header))
                Column(Modifier.weight(1f, fill = false).heightIn(max = 360.dp).sheetScroll()) {
                    BnListGroup {
                        summary.failed.forEach { file ->
                            BnListRow(
                                headline = file.path.substringAfterLast('/'),
                                supporting = failureText(file),
                                icon = R.drawable.ms_description,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onClose, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.action_close))
            }
        }
    }
}

/**
 * The quiet row the library shows while an import runs in the background (and until its summary
 * was seen). Tapping it opens the sheet. Shows nothing when no import is going on.
 */
@Composable
fun GoodNotesImportRow(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val import = GoodNotesImport.of(LocalAppContainer.current)
    val state by import.state.collectAsStateWithLifecycle()
    val shown = remember { arrayOf<GoodNotesImportState>(GoodNotesImportState.Idle) }
    if (state != GoodNotesImportState.Idle) shown[0] = state
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        state != GoodNotesImportState.Idle,
        enter = expandVertically(motion.slowEffectsSpec(), Alignment.Top) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.slowEffectsSpec(), Alignment.Top) + fadeOut(motion.fastEffectsSpec()),
        label = "import",
    ) {
        GoodNotesImportRow(shown[0], onOpen, modifier, import::dismiss)
    }
}

/** What it does stands above what is being read. One that is done is put away here, or tapped for its summary. */
@Composable
internal fun GoodNotesImportRow(state: GoodNotesImportState, onOpen: () -> Unit, modifier: Modifier = Modifier, onClose: () -> Unit = {}) {
    if (state == GoodNotesImportState.Idle) return
    val scheme = MaterialTheme.colorScheme
    val running = state as? GoodNotesImportState.Running
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(BnTheme.card)
            .clickable(onClick = onOpen),
    ) {
        Row(Modifier.heightIn(min = 64.dp).padding(start = 16.dp, end = if (running != null) 16.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BnIcon(R.drawable.ms_move_to_inbox, null, Modifier.size(22.dp), scheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(
                    stringResource(if (running != null) R.string.library_goodnotes_row_running else R.string.library_goodnotes_row_done),
                    style = MaterialTheme.typography.titleSmall,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when (state) {
                        is GoodNotesImportState.Running -> progressLine(state.progress)
                        is GoodNotesImportState.Finished -> if (state.problem != null) stringResource(R.string.library_goodnotes_problem_title) else summaryLine(state.summary)
                        GoodNotesImportState.Idle -> ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            if (running != null) {
                BnIcon(R.drawable.ms_chevron_right, null, Modifier.size(20.dp), scheme.onSurfaceVariant)
            } else {
                BnIconButton(R.drawable.ms_close, stringResource(R.string.action_close), onClose, tint = scheme.onSurfaceVariant)
            }
        }
        if (running != null) {
            val progress = running.progress
            val line = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp).fillMaxWidth()
            if (progress is ImportProgress.Importing && progress.total > 0) {
                LinearWavyProgressIndicator(progress = { progress.done.toFloat() / progress.total }, modifier = line, amplitude = { 0f })
            } else {
                LinearWavyProgressIndicator(modifier = line, amplitude = 0f)
            }
        }
    }
}

@Composable
private fun progressLine(progress: ImportProgress): String = when (progress) {
    ImportProgress.Scanning -> stringResource(R.string.library_goodnotes_scanning)
    is ImportProgress.Importing -> {
        val shown = (progress.done + 1).coerceAtMost(progress.total)
        val name = progress.current?.let(SourceNames::title)
        if (name != null) {
            stringResource(R.string.library_goodnotes_progress_current, name, shown, progress.total)
        } else {
            stringResource(R.string.library_goodnotes_progress, progress.done, progress.total)
        }
    }
}

@Composable
private fun summaryLine(summary: ImportSummary): String {
    val parts = buildList {
        if (summary.imported > 0 || (summary.skipped == 0 && summary.failed.isEmpty())) {
            add(pluralStringResource(R.plurals.library_goodnotes_imported, summary.imported, summary.imported))
        }
        if (summary.skipped > 0) add(pluralStringResource(R.plurals.library_goodnotes_skipped, summary.skipped, summary.skipped))
        if (summary.failed.isNotEmpty()) add(pluralStringResource(R.plurals.library_goodnotes_failed, summary.failed.size, summary.failed.size))
    }
    if (summary.imported == 0 && summary.skipped == 0 && summary.failed.isEmpty()) return stringResource(R.string.library_goodnotes_nothing)
    // The dot stays with the part before it: a line never begins with one.
    return remember(parts) { parts.joinToString("\u00A0· ") }
}

@Composable
private fun failureText(file: FailedFile): String {
    val folder = file.path.substringBeforeLast('/', "").replace("/", " › ")
    val reason = stringResource(
        when (file.reason) {
            GoodNotesFailure.PASSWORD_PROTECTED -> R.string.library_goodnotes_reason_password
            GoodNotesFailure.DAMAGED -> R.string.library_goodnotes_reason_damaged
            GoodNotesFailure.NOT_A_PDF -> R.string.library_goodnotes_reason_not_pdf
            GoodNotesFailure.GOODNOTES_FORMAT -> R.string.library_goodnotes_reason_goodnotes
            GoodNotesFailure.OUT_OF_SPACE -> R.string.library_goodnotes_reason_space
            GoodNotesFailure.UNSAFE_NAME -> R.string.library_goodnotes_reason_unsafe
        },
    )
    return if (folder.isEmpty()) reason else "$reason\u00A0· $folder"
}
