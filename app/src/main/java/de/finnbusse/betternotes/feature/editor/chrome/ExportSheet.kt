package de.finnbusse.betternotes.feature.editor.chrome

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.feature.pdf.ExportSupport
import de.finnbusse.betternotes.feature.pdf.TodaysPages
import de.finnbusse.betternotes.feature.pdf.printPdf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** What happens with the exported file. */
private enum class ExportTarget { SHARE, SAVE, PRINT }

/** Which pages an export covers. */
internal enum class ExportRange { ALL, CURRENT, TODAY, SELECTION }

/** Progress of one export through the sheet. */
internal sealed interface ExportStage {
    /** How far in it lies: what comes later comes from the end. */
    val depth: Int

    data object Options : ExportStage {
        override val depth get() = 0
    }
    data class Running(val progress: Float) : ExportStage {
        override val depth get() = 1
    }
    data class Failed(val message: String?) : ExportStage {
        override val depth get() = 2
    }
}

/** The page ids an [ExportRequest] should carry for [range] (null = whole document). */
internal fun exportPageIds(range: ExportRange, currentPageId: String?, selection: List<String>?, today: List<String> = emptyList()): List<String>? = when (range) {
    ExportRange.ALL -> null
    ExportRange.CURRENT -> listOfNotNull(currentPageId)
    ExportRange.TODAY -> today
    ExportRange.SELECTION -> selection.orEmpty()
}

/**
 * Export & share: format, page range and paper, and in the same row what is to happen with it:
 * print, "Save as…" or "Share". What was marked is what is meant, else everything; the pages of
 * today are a choice when there are some and they are not all. The file is called like the notebook,
 * and with the date when it holds the pages of today. A wavy progress indicator bridges the work,
 * which can be stopped, then the system's dialog opens. Failures end in a friendly message with a
 * way back. For a notebook that is not open ([fromLibrary]) the sheet says its name instead of
 * asking for pages.
 */
@Composable
internal fun ExportSheet(
    docId: String,
    title: String,
    currentPageId: String?,
    pageCount: Int,
    selection: List<String>?,
    onDismiss: () -> Unit,
    /** The file was written where the user wanted it; the sheet is closed. */
    onSaved: () -> Unit,
    fromLibrary: Boolean = false,
) {
    val app = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<ExportStage>(ExportStage.Options) }
    var format by remember { mutableStateOf(ExportFormat.PDF) }
    var range by remember { mutableStateOf(if (selection.isNullOrEmpty()) ExportRange.ALL else ExportRange.SELECTION) }
    /** Pages written on today, once they are found; none when that says no more than another choice. */
    var today by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(docId) {
        if (fromLibrary || !selection.isNullOrEmpty()) return@LaunchedEffect
        today = try {
            TodaysPages.of(app, docId).takeIf { it.size < pageCount }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val name = title.ifBlank { "BetterNotes" }.let { if (range == ExportRange.TODAY) TodaysPages.name(it, locale) else it }
    var includePaper by remember { mutableStateOf(true) }
    /** The file that waits for a place chosen in the system's picker. */
    var toSave by remember { mutableStateOf<ExportResult.Success?>(null) }
    val printUnavailable = stringResource(R.string.editor_print_unavailable)
    val mimeType = toSave?.mimeType ?: "application/pdf"
    val save = rememberLauncherForActivityResult(remember(mimeType) { ActivityResultContracts.CreateDocument(mimeType) }) { uri ->
        val result = toSave
        toSave = null
        if (uri == null || result == null) {
            // Nothing was chosen: back to the choices.
            stage = ExportStage.Options
        } else {
            scope.launch {
                if (app.exporter.saveTo(result, uri)) {
                    onDismiss()
                    onSaved()
                } else {
                    stage = ExportStage.Failed(null)
                }
            }
        }
    }
    LaunchedEffect(toSave) {
        val result = toSave ?: return@LaunchedEffect
        val extension = result.file.extension.ifEmpty { if (format == ExportFormat.PDF) "pdf" else "png" }
        try {
            save.launch(ExportSupport.fileName(name, extension))
        } catch (e: ActivityNotFoundException) {
            toSave = null
            stage = ExportStage.Failed(null)
        }
    }

    var work by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    fun stop() {
        work?.cancel()
        toSave = null
        stage = ExportStage.Options
    }

    fun export(target: ExportTarget) {
        work = scope.launch {
            progress = 0f
            stage = ExportStage.Running(0f)
            // Printing always goes through a PDF, whatever format is chosen for sharing.
            val request = ExportRequest(docId, exportPageIds(range, currentPageId, selection, today), if (target == ExportTarget.PRINT) ExportFormat.PDF else format, includePaper, name)
            val result = try {
                app.exporter.export(request) { progress = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            ensureActive()
            when (result) {
                is ExportResult.Success -> when (target) {
                    ExportTarget.SHARE -> try {
                        context.startActivity(app.exporter.shareIntent(result))
                        onDismiss()
                    } catch (e: ActivityNotFoundException) {
                        stage = ExportStage.Failed(null)
                    }
                    ExportTarget.SAVE -> toSave = result
                    ExportTarget.PRINT -> if (printPdf(context, result.file, name)) onDismiss() else stage = ExportStage.Failed(printUnavailable)
                }
                is ExportResult.Failed -> stage = ExportStage.Failed(result.message)
                null -> stage = ExportStage.Failed(null)
            }
        }
    }
    // Sent away while it works, the sheet has nothing to share any more.
    EditorSheet({ work?.cancel(); onDismiss() }) {
        ExportContent(
            stage = if (stage is ExportStage.Running) ExportStage.Running(progress) else stage,
            format = format,
            onFormat = { format = it },
            range = range,
            onRange = { range = it },
            includePaper = includePaper,
            onIncludePaper = { includePaper = it },
            pageCount = pageCount,
            selectionCount = selection?.size ?: 0,
            onShare = { export(ExportTarget.SHARE) },
            onSave = { export(ExportTarget.SAVE) },
            onPrint = { export(ExportTarget.PRINT) },
            onRetry = { stage = ExportStage.Options },
            onClose = onDismiss,
            todayCount = today.size,
            onStop = ::stop,
            name = title.takeIf { fromLibrary },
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
    onShare: () -> Unit,
    onSave: () -> Unit,
    /** Prints the chosen pages through the system dialog. */
    onPrint: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Pages written on today, if that is a choice; else 0. */
    todayCount: Int = 0,
    onStop: () -> Unit = {},
    /** Whose pages these are when no notebook is open: then all of them are meant. */
    name: String? = null,
) {
    Column(modifier) {
        SheetHeader(stringResource(R.string.action_share))
        if (name != null) {
            Text(
                name,
                Modifier.padding(horizontal = 24.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        StepContent(stage, depth = ExportStage::depth, contentKey = { it::class }, sized = true) { current ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
                when (current) {
                    ExportStage.Options -> {
                        FieldLabel(stringResource(R.string.editor_export_format))
                        ConnectedChoice(
                            choices = listOf(
                                Choice(ExportFormat.PDF, stringResource(R.string.editor_export_pdf), R.drawable.ms_picture_as_pdf),
                                Choice(ExportFormat.PNG, stringResource(R.string.editor_export_png), R.drawable.ms_image),
                            ),
                            selected = format,
                            onSelect = onFormat,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (name == null) {
                            FieldLabel(stringResource(R.string.editor_export_pages))
                            val ranges = buildList {
                                add(Choice(ExportRange.ALL, pluralStringResource(R.plurals.editor_export_all, pageCount, pageCount)))
                                add(Choice(ExportRange.CURRENT, stringResource(R.string.editor_export_current)))
                                if (todayCount > 0) add(Choice(ExportRange.TODAY, stringResource(R.string.editor_export_today, todayCount)))
                                if (selectionCount > 0) {
                                    add(Choice(ExportRange.SELECTION, pluralStringResource(R.plurals.editor_export_selection, selectionCount, selectionCount)))
                                }
                            }
                            ConnectedChoice(ranges, range, onRange, Modifier.fillMaxWidth())
                        }
                        Spacer(Modifier.height(12.dp))
                        SwitchRow(
                            title = stringResource(R.string.editor_export_paper),
                            supporting = stringResource(R.string.editor_export_paper_hint),
                            checked = includePaper,
                            onCheckedChange = onIncludePaper,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // The icon, not its touch area, stands on the edge of the text above.
                            BnIconButton(R.drawable.ms_print, stringResource(R.string.editor_print), onPrint, Modifier.offset(x = (-12).dp))
                            Spacer(Modifier.weight(1f))
                            FilledTonalButton(onClick = onSave, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.editor_export_save), maxLines = 1)
                            }
                            PrimaryButton(stringResource(R.string.action_share), onShare)
                        }
                    }
                    is ExportStage.Running -> {
                        Spacer(Modifier.height(16.dp))
                        ProgressLine(stringResource(R.string.editor_export_running, (current.progress * 100).toInt().coerceIn(0, 100)), current.progress)
                        Spacer(Modifier.height(16.dp))
                        TextButton(onClick = onStop, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.action_cancel)) }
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
                            TextButton(onClick = onClose, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_close)) }
                            PrimaryButton(stringResource(R.string.editor_export_retry), onRetry)
                        }
                    }
                }
            }
        }
    }
}
