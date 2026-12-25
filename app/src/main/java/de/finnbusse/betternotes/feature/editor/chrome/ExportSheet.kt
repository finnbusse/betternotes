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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnSectionHeader
import de.finnbusse.betternotes.core.ui.components.BnTextField
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.feature.pdf.ExportSupport
import de.finnbusse.betternotes.feature.pdf.TodaysPages
import de.finnbusse.betternotes.feature.pdf.printPdf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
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
 * Export & share: format, page range, paper and name, and in the same row what is to happen with
 * it: print, "Save as…" or "Share". What was marked is what is meant, else what was written today,
 * else everything. A wavy progress indicator bridges the work, then the system's dialog opens.
 * Failures end in a friendly message with a way back.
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
) {
    val app = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<ExportStage>(ExportStage.Options) }
    var format by remember { mutableStateOf(ExportFormat.PDF) }
    /** Pages written on today. Offered when nothing was marked and that says more than "all". */
    var today by remember { mutableStateOf(emptyList<String>()) }
    // The sheet comes with this chosen. An answer that comes later adds the choice and changes nothing that is chosen.
    var range by remember { mutableStateOf(if (selection.isNullOrEmpty()) null else ExportRange.SELECTION) }
    LaunchedEffect(docId) {
        if (!selection.isNullOrEmpty()) return@LaunchedEffect
        val written = try {
            TodaysPages.of(app, docId).takeIf { it.size < pageCount }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        today = written
        if (range == null) range = if (written.isEmpty()) ExportRange.ALL else ExportRange.TODAY
    }
    LaunchedEffect(Unit) {
        delay(WAIT_MS)
        if (range == null) range = ExportRange.ALL
    }
    val chosen = range ?: return
    val locale = LocalConfiguration.current.locales[0]
    val suggestion = remember(title, chosen, locale) { title.ifBlank { "BetterNotes" }.let { if (chosen == ExportRange.TODAY) TodaysPages.name(it, locale) else it } }
    var field by remember { mutableStateOf(TextFieldValue()) }
    /** The name in the field is one the user has typed, and does not follow the pages any more. */
    var isTyped by remember { mutableStateOf(false) }
    val shownName = if (isTyped || field.text == suggestion) field else TextFieldValue(suggestion, TextRange(suggestion.length))
    val name = shownName.text.trim().ifEmpty { suggestion }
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

    fun export(target: ExportTarget) {
        scope.launch {
            stage = ExportStage.Running(0f)
            // Printing always goes through a PDF, whatever format is chosen for sharing.
            val request = ExportRequest(docId, exportPageIds(chosen, currentPageId, selection, today), if (target == ExportTarget.PRINT) ExportFormat.PDF else format, includePaper, name)
            when (val result = runCatching { app.exporter.export(request) { stage = ExportStage.Running(it) } }.getOrNull()) {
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
    EditorSheet(onDismiss) {
        ExportContent(
            stage = stage,
            format = format,
            onFormat = { format = it },
            range = chosen,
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
            name = shownName,
            onName = {
                if (it.text != shownName.text) isTyped = true
                field = it
            },
            suggestion = suggestion,
        )
    }
}

/** So long the sheet waits to know what was written today. */
private const val WAIT_MS = 300L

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
    name: TextFieldValue = TextFieldValue(),
    onName: (TextFieldValue) -> Unit = {},
    /** The name when none is typed. */
    suggestion: String = "",
) {
    Column(modifier) {
        SheetHeader(stringResource(R.string.action_share))
        StepContent(stage, Modifier.weight(1f, fill = false), depth = ExportStage::depth, contentKey = { it::class }, sized = true) { current ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
                when (current) {
                    ExportStage.Options -> {
                        // With the keyboard there is not room for all of it; what is to be done stays in sight.
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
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
                                if (todayCount > 0) add(Choice(ExportRange.TODAY, stringResource(R.string.editor_export_today, todayCount)))
                                if (selectionCount > 0) {
                                    add(Choice(ExportRange.SELECTION, pluralStringResource(R.plurals.editor_export_selection, selectionCount, selectionCount)))
                                }
                            }
                            ConnectedChoice(ranges, range, onRange, Modifier.fillMaxWidth())
                            Spacer(Modifier.height(12.dp))
                            SwitchRow(
                                title = stringResource(R.string.editor_export_paper),
                                supporting = stringResource(R.string.editor_export_paper_hint),
                                checked = includePaper,
                                onCheckedChange = onIncludePaper,
                            )
                            Spacer(Modifier.height(12.dp))
                            BnSectionHeader(stringResource(R.string.library_field_name))
                            BnTextField(name, onName, placeholder = suggestion)
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // The icon, not its touch area, stands on the edge of the text above.
                            BnIconButton(R.drawable.ms_print, stringResource(R.string.editor_print), onPrint, Modifier.offset(x = (-12).dp))
                            Spacer(Modifier.weight(1f))
                            FilledTonalButton(onClick = onSave, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.editor_export_save), maxLines = 1)
                            }
                            PrimaryButton(stringResource(R.string.action_share), onShare)
                        }
                    }
                    is ExportStage.Running -> {
                        Spacer(Modifier.height(24.dp))
                        ProgressLine(stringResource(R.string.editor_export_running, (current.progress * 100).toInt().coerceIn(0, 100)), current.progress)
                        Spacer(Modifier.height(40.dp))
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
                            TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
                            PrimaryButton(stringResource(R.string.editor_export_retry), onRetry)
                        }
                    }
                }
            }
        }
    }
}
