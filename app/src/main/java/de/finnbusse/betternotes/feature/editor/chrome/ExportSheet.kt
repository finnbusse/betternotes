package de.finnbusse.betternotes.feature.editor.chrome

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.feature.pdf.printPdf
import kotlinx.coroutines.launch

/** Which pages an export covers. */
internal enum class ExportRange { ALL, CURRENT, SELECTION }

/** Progress of one export through the sheet. */
internal sealed interface ExportStage {
    data object Options : ExportStage
    data class Running(val progress: Float) : ExportStage
    data class Done(val result: ExportResult.Success, val saved: Boolean = false) : ExportStage
    data class Failed(val message: String?) : ExportStage
}

/** The page ids an [ExportRequest] should carry for [range] (null = whole document). */
internal fun exportPageIds(range: ExportRange, currentPageId: String?, selection: List<String>?): List<String>? = when (range) {
    ExportRange.ALL -> null
    ExportRange.CURRENT -> listOfNotNull(currentPageId)
    ExportRange.SELECTION -> selection.orEmpty()
}

/**
 * Export & share: format, page range and paper, then a wavy progress indicator, then "Share" or
 * "Save as…". Failures end in a friendly message with a way back.
 */
@Composable
internal fun ExportSheet(
    docId: String,
    title: String,
    currentPageId: String?,
    pageCount: Int,
    selection: List<String>?,
    onDismiss: () -> Unit,
) {
    val app = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<ExportStage>(ExportStage.Options) }
    var format by remember { mutableStateOf(ExportFormat.PDF) }
    var range by remember { mutableStateOf(if (selection.isNullOrEmpty()) ExportRange.ALL else ExportRange.SELECTION) }
    var includePaper by remember { mutableStateOf(true) }
    val done = stage as? ExportStage.Done
    val printUnavailable = stringResource(R.string.editor_print_unavailable)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(done?.result?.mimeType ?: "application/pdf")) { uri ->
        val result = (stage as? ExportStage.Done)?.result
        if (uri != null && result != null) {
            scope.launch {
                stage = if (app.exporter.saveTo(result, uri)) ExportStage.Done(result, saved = true) else ExportStage.Failed(null)
            }
        }
    }
    EditorSheet(onDismiss) {
        ExportContent(
            stage = stage,
            format = format,
            onFormat = { format = it },
            range = range,
            onRange = { range = it },
            includePaper = includePaper,
            onIncludePaper = { includePaper = it },
            pageCount = pageCount,
            selectionCount = selection?.size ?: 0,
            onExport = {
                scope.launch {
                    stage = ExportStage.Running(0f)
                    val request = ExportRequest(docId, exportPageIds(range, currentPageId, selection), format, includePaper)
                    stage = when (val result = runCatching { app.exporter.export(request) { stage = ExportStage.Running(it) } }.getOrNull()) {
                        is ExportResult.Success -> ExportStage.Done(result)
                        is ExportResult.Failed -> ExportStage.Failed(result.message)
                        null -> ExportStage.Failed(null)
                    }
                }
            },
            onShare = { result ->
                try {
                    context.startActivity(app.exporter.shareIntent(result))
                } catch (e: ActivityNotFoundException) {
                    stage = ExportStage.Failed(null)
                }
            },
            onSave = { result ->
                val extension = result.file.extension.ifEmpty { if (format == ExportFormat.PDF) "pdf" else "png" }
                save.launch(title.ifBlank { "BetterNotes" } + "." + extension)
            },
            onRetry = { stage = ExportStage.Options },
            onDone = onDismiss,
            onPrint = {
                scope.launch {
                    stage = ExportStage.Running(0f)
                    // Printing always goes through a PDF, whatever format is chosen for sharing.
                    val request = ExportRequest(docId, exportPageIds(range, currentPageId, selection), ExportFormat.PDF, includePaper)
                    stage = when (val result = runCatching { app.exporter.export(request) { stage = ExportStage.Running(it) } }.getOrNull()) {
                        is ExportResult.Success -> if (printPdf(context, result.file, title)) {
                            onDismiss()
                            ExportStage.Options
                        } else {
                            ExportStage.Failed(printUnavailable)
                        }
                        is ExportResult.Failed -> ExportStage.Failed(result.message)
                        null -> ExportStage.Failed(null)
                    }
                }
            },
        )
    }
}

@Composable
internal fun ExportContent(
    stage: ExportStage,
    format: ExportFormat,
    onFormat: (ExportFormat) -> Unit,
    range: ExportRange,
    onRange: (ExportRange) -> Unit,
    includePaper: Boolean,
    onIncludePaper: (Boolean) -> Unit,
    pageCount: Int,
    selectionCount: Int,
    onExport: () -> Unit,
    onShare: (ExportResult.Success) -> Unit,
    onSave: (ExportResult.Success) -> Unit,
    onRetry: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** Prints the chosen pages through the system dialog; null hides "Print". */
    onPrint: (() -> Unit)? = null,
) {
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Column(modifier) {
        SheetHeader(stringResource(R.string.editor_export_title))
        AnimatedContent(
            targetState = stage,
            contentKey = { it::class },
            transitionSpec = { fadeIn(effects) togetherWith fadeOut(effects) },
            label = "exportStage",
        ) { current ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
                when (current) {
                    ExportStage.Options -> {
                        BnSectionHeader(stringResource(R.string.editor_export_format))
                        ConnectedChoice(
                            choices = listOf(
                                Choice(ExportFormat.PDF, stringResource(R.string.editor_export_pdf), R.drawable.ms_picture_as_pdf),
                                Choice(ExportFormat.PNG, stringResource(R.string.editor_export_png), R.drawable.ms_image),
                            ),
                            selected = format,
                            onSelect = onFormat,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(12.dp))
                        BnSectionHeader(stringResource(R.string.editor_export_pages))
                        val ranges = buildList {
                            add(Choice(ExportRange.ALL, pluralStringResource(R.plurals.editor_export_all, pageCount, pageCount)))
                            add(Choice(ExportRange.CURRENT, stringResource(R.string.editor_export_current)))
                            if (selectionCount > 0) {
                                add(Choice(ExportRange.SELECTION, pluralStringResource(R.plurals.editor_export_selection, selectionCount, selectionCount)))
                            }
                        }
                        ConnectedChoice(ranges, range, onRange, Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                        BnListGroup {
                            SwitchRow(
                                title = stringResource(R.string.editor_export_paper),
                                supporting = stringResource(R.string.editor_export_paper_hint),
                                checked = includePaper,
                                onCheckedChange = onIncludePaper,
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            if (onPrint != null) {
                                FilledTonalButton(onClick = onPrint, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                                    BnIcon(R.drawable.ms_print, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.editor_print), maxLines = 1)
                                }
                            }
                            PrimaryButton(stringResource(R.string.editor_export_start), onExport)
                        }
                    }
                    is ExportStage.Running -> {
                        Spacer(Modifier.height(24.dp))
                        ProgressLine(stringResource(R.string.editor_export_running, (current.progress * 100).toInt().coerceIn(0, 100)), current.progress)
                        Spacer(Modifier.height(40.dp))
                    }
                    is ExportStage.Done -> {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BnIcon(R.drawable.ms_task_alt, null, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    stringResource(if (current.saved) R.string.editor_export_saved else R.string.editor_export_done),
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                )
                                Text(
                                    current.result.file.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(24.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            TextButton(onClick = onDone) { Text(stringResource(R.string.action_done)) }
                            FilledTonalButton(onClick = { onSave(current.result) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.editor_export_save))
                            }
                            PrimaryButton(stringResource(R.string.action_share), { onShare(current.result) })
                        }
                    }
                    is ExportStage.Failed -> {
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.editor_export_failed), style = MaterialTheme.typography.titleMediumEmphasized)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            current.message?.takeIf { it.isNotBlank() } ?: stringResource(R.string.editor_export_failed_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(24.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            TextButton(onClick = onDone) { Text(stringResource(R.string.action_close)) }
                            PrimaryButton(stringResource(R.string.editor_export_retry), onRetry)
                        }
                    }
                }
            }
        }
    }
}
