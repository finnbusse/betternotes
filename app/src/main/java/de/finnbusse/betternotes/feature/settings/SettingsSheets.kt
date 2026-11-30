package de.finnbusse.betternotes.feature.settings

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.PaperPicker
import de.finnbusse.betternotes.feature.handwriting.HwrLanguage
import de.finnbusse.betternotes.feature.library.components.ConfirmDialog
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import de.finnbusse.betternotes.feature.settings.backup.RestoreFailure
import java.util.Date
import kotlin.math.abs

/** Paper new notebooks start with: the shared paper picker plus the scroll direction. */
@Composable
internal fun DefaultPaperSheet(settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, onDismiss: () -> Unit) {
    val size = settings.defaultPaperSize
    val spec = if (settings.defaultLandscape) {
        PageSpec(size.height, size.width, settings.defaultTemplate, settings.defaultPaperColor)
    } else {
        PageSpec(size.width, size.height, settings.defaultTemplate, settings.defaultPaperColor)
    }
    LibrarySheet(stringResource(R.string.settings_paper_default), onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            PaperPicker(
                spec = spec,
                onSpecChange = { changed ->
                    update { current ->
                        val landscape = changed.width > changed.height
                        val (w, h) = if (landscape) changed.height to changed.width else changed.width to changed.height
                        val match = PaperSize.entries.firstOrNull { abs(it.width - w) < 0.5f && abs(it.height - h) < 0.5f }
                        current.copy(
                            defaultTemplate = changed.template,
                            defaultPaperColor = changed.paperColor,
                            defaultPaperSize = match ?: current.defaultPaperSize,
                            defaultLandscape = if (match != null) landscape else current.defaultLandscape,
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                showSize = true,
            )
            FieldLabel(stringResource(R.string.settings_scroll))
            ChoiceRow(
                options = listOf(
                    ScrollMode.VERTICAL to stringResource(R.string.settings_scroll_vertical),
                    ScrollMode.HORIZONTAL to stringResource(R.string.settings_scroll_horizontal),
                ),
                selected = settings.defaultScrollMode,
                onSelect = { mode -> update { it.copy(defaultScrollMode = mode) } },
            )
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = onDismiss, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.action_done))
        }
    }
}

@Composable
internal fun LanguageSheet(languages: List<HwrLanguage>, selected: String, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    LibrarySheet(stringResource(R.string.settings_hwr_language), onDismiss) {
        Text(
            stringResource(R.string.settings_hwr_language_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            BnListGroup {
                languages.forEach { language ->
                    val isSelected = language.tag == selected
                    BnListRow(
                        headline = language.displayName,
                        icon = if (isSelected) R.drawable.ms_check else R.drawable.ms_language,
                        selected = isSelected,
                        onClick = {
                            onSelect(language.tag)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

private data class License(val name: String, val license: String, val text: Int? = null)

private val Licenses = listOf(
    License("Google Sans Flex", "SIL Open Font License 1.1", R.raw.license_ofl_google_sans_flex),
    License("Newsreader", "SIL Open Font License 1.1", R.raw.license_ofl_newsreader),
    License("Material Symbols", "Apache License 2.0"),
    License("Jetpack Compose · Material 3", "Apache License 2.0"),
    License("AndroidX (Activity, Lifecycle, Navigation, Room, DataStore, Window)", "Apache License 2.0"),
    License("Kotlin · kotlinx.coroutines · kotlinx.serialization", "Apache License 2.0"),
    License("Coil", "Apache License 2.0"),
    License("MaterialKolor", "MIT License"),
    License("ML Kit Digital Ink Recognition", "Google APIs Terms of Service"),
)

@Composable
internal fun LicensesSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var showing by remember { mutableStateOf<License?>(null) }
    val current = showing
    if (current?.text != null) {
        val text = remember(current) { context.resources.openRawResource(current.text).bufferedReader().use { it.readText() } }
        LibrarySheet(current.name, onDismiss = { showing = null }) {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            )
        }
        return
    }
    LibrarySheet(stringResource(R.string.settings_licenses), onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            BnListGroup {
                Licenses.forEach { license ->
                    BnListRow(
                        headline = license.name,
                        supporting = license.license,
                        onClick = if (license.text != null) ({ showing = license }) else null,
                    )
                }
            }
        }
    }
}

/** Progress, confirmation and results of backup export and restore. */
@Composable
internal fun BackupDialogs(vm: SettingsViewModel) {
    val state by vm.backup.collectAsStateWithLifecycle()
    val context = LocalContext.current
    when (val current = state) {
        BackupState.Idle -> Unit
        is BackupState.Exporting -> ProgressSheet(R.string.settings_backup_exporting, R.string.settings_backup_exporting_text, current.progress)
        is BackupState.Restoring -> ProgressSheet(R.string.settings_backup_restoring, R.string.settings_backup_restoring_text, current.progress)
        BackupState.Exported -> InfoDialog(R.string.settings_backup_done_title, stringResource(R.string.settings_backup_done_text), vm::dismissBackup)
        BackupState.ExportFailed -> InfoDialog(R.string.settings_backup_failed_title, stringResource(R.string.settings_backup_failed_text), vm::dismissBackup)
        is BackupState.Confirm -> {
            val date = remember(current) { DateFormat.getMediumDateFormat(context).format(Date(current.manifest.createdAt)) }
            ConfirmDialog(
                title = stringResource(R.string.settings_restore_confirm_title),
                message = stringResource(
                    R.string.settings_restore_confirm_text,
                    date,
                    pluralStringResource(R.plurals.library_document_count, current.manifest.documents, current.manifest.documents),
                ),
                confirmLabel = stringResource(R.string.settings_restore_confirm_action),
                onDismiss = vm::dismissBackup,
                onConfirm = { vm.restoreBackup(current.uri) },
            )
        }
        is BackupState.Restored -> AlertDialog(
            onDismissRequest = {},
            shape = RoundedCornerShape(28.dp),
            containerColor = BnTheme.pane,
            tonalElevation = 0.dp,
            title = { Text(stringResource(R.string.settings_restore_done_title), style = BnTheme.type.headlineSerif) },
            text = {
                Text(
                    stringResource(R.string.settings_restore_done_text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(onClick = { restartApp(context) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.settings_restore_restart)) }
            },
        )
        is BackupState.RestoreFailed -> InfoDialog(
            title = R.string.settings_restore_failed_title,
            message = stringResource(
                when (current.reason) {
                    RestoreFailure.NOT_A_BACKUP -> R.string.settings_restore_failed_not_backup
                    RestoreFailure.NEWER_VERSION -> R.string.settings_restore_failed_newer
                    RestoreFailure.CORRUPT -> R.string.settings_restore_failed_corrupt
                    RestoreFailure.IO -> R.string.settings_restore_failed_io
                },
            ) + " " + stringResource(R.string.settings_restore_failed_safe),
            onDismiss = vm::dismissBackup,
        )
    }
}

@Composable
private fun ProgressSheet(title: Int, text: Int, progress: Float) {
    LibrarySheet(stringResource(title), onDismiss = {}, dismissible = false) {
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        if (progress > 0f) {
            LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        } else {
            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun InfoDialog(title: Int, message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.pane,
        tonalElevation = 0.dp,
        title = { Text(stringResource(title), style = BnTheme.type.headlineSerif) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        confirmButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_ok)) } },
    )
}

/** Restarts the process so every cache (open pages, thumbnails, renderers) starts from the restored data. */
private fun restartApp(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
    val component = launch?.component
    if (component != null) context.startActivity(Intent.makeRestartActivityTask(component))
    Runtime.getRuntime().exit(0)
}
