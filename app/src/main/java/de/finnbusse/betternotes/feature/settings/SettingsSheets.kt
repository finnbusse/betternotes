package de.finnbusse.betternotes.feature.settings

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.feature.library.components.LibrarySheetPadding
import android.content.Context
import android.content.Intent
import android.icu.text.ListFormatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.handwriting.HwrLanguage
import de.finnbusse.betternotes.feature.library.components.ConfirmDialog
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.sheetScroll
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import de.finnbusse.betternotes.feature.paper.OwnColour
import de.finnbusse.betternotes.feature.paper.PaperSettings
import de.finnbusse.betternotes.feature.paper.available
import de.finnbusse.betternotes.feature.settings.backup.BackupContent
import de.finnbusse.betternotes.feature.settings.backup.RestoreFailure
import de.finnbusse.betternotes.feature.settings.backup.RestoreGaps

/** The paper new notebooks begin with: the settings every paper has, and the direction in which its pages are turned. */
@Composable
internal fun DefaultPaperSheet(settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit, onDismiss: () -> Unit) {
    var colouring by remember { mutableStateOf(false) }
    val papers = LocalAppContainer.current.ownPapers
    // What is shown is what the next notebook gets.
    val paper = settings.paper.available(papers::has)
    val onChange = { changed: PaperStandards -> update { it.withPaper(changed) } }
    LibrarySheet(
        stringResource(if (colouring) R.string.paper_own_colour else R.string.settings_paper_default),
        onDismiss,
        onBack = { colouring = false }.takeIf { colouring },
    ) {
        StepContent(colouring, Modifier.weight(1f, fill = false), depth = { if (it) 1 else 0 }) { picking ->
            if (picking) {
                OwnColour(paper, onChange)
            } else {
                Column {
                    PaperSettings(paper, onChange, { colouring = true }, Modifier.weight(1f, fill = false)) {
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
                    MainAction(R.string.action_done, onClick = onDismiss)
                }
            }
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
        Column(Modifier.weight(1f, fill = false).sheetScroll()) {
            BnListGroup {
                languages.forEach { language ->
                    val isSelected = language.tag == selected
                    BnListRow(
                        headline = language.displayName,
                        modifier = Modifier.semantics { this.selected = isSelected },
                        selected = isSelected,
                        onClick = {
                            onSelect(language.tag)
                            onDismiss()
                        },
                        trailing = if (isSelected) ({ BnIcon(R.drawable.ms_check, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurface) }) else null,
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
    License("Google Sans Code", "SIL Open Font License 1.1", R.raw.license_ofl_google_sans_code),
    License("Caveat", "SIL Open Font License 1.1", R.raw.license_ofl_caveat),
    License("Material Symbols", "Apache License 2.0"),
    License("Jetpack Compose · Material 3", "Apache License 2.0"),
    License("AndroidX (Activity, Lifecycle, Navigation, Room, DataStore, Window, WorkManager)", "Apache License 2.0"),
    License("Kotlin · kotlinx.coroutines · kotlinx.serialization", "Apache License 2.0"),
    License("Coil", "Apache License 2.0"),
    License("MaterialKolor", "MIT License"),
    License("OkHttp · Okio", "Apache License 2.0"),
    License("ML Kit Digital Ink Recognition", "Google APIs Terms of Service"),
    License("ML Kit Document Scanner", "Google APIs Terms of Service"),
)

@Composable
internal fun LicensesSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var showing by remember { mutableStateOf<License?>(null) }
    val list = rememberScrollState()
    LibrarySheet(showing?.name ?: stringResource(R.string.settings_licenses), onDismiss, onBack = if (showing == null) null else ({ showing = null })) {
        StepContent(showing, Modifier.weight(1f, fill = false), depth = { if (it == null) 0 else 1 }) { license ->
            if (license == null) {
                BnListGroup(Modifier.sheetScroll(list)) {
                    Licenses.forEach { license ->
                        BnListRow(
                            headline = license.name,
                            supporting = license.license,
                            onClick = if (license.text != null) ({ showing = license }) else null,
                        )
                    }
                }
            } else {
                val text = remember(license) { license.text?.let { id -> context.resources.openRawResource(id).bufferedReader().use { it.readText() } } }
                Text(
                    text.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().sheetScroll(),
                )
            }
        }
    }
}

/** Progress, confirmation and results of backup export and restore. */
@Composable
internal fun BackupDialogs(vm: SettingsViewModel) {
    val state by vm.backup.collectAsStateWithLifecycle()
    // Done, it slides out behind the dialog that says so.
    SheetHost(state.takeIf { it is BackupState.Exporting || it is BackupState.Restoring }) { current ->
        when (current) {
            is BackupState.Exporting -> ProgressSheet(R.string.settings_backup_exporting, R.string.settings_backup_exporting_text, current.progress)
            is BackupState.Restoring -> ProgressSheet(
                if (current.back) R.string.copy_replaced_running else R.string.settings_backup_restoring,
                if (current.back) R.string.copy_replaced_running_text else R.string.settings_backup_restoring_text,
                current.progress,
            )
            else -> Unit
        }
    }
    when (val current = state) {
        BackupState.Idle, is BackupState.Exporting, is BackupState.Restoring -> Unit
        is BackupState.Exported -> InfoDialog(
            R.string.settings_backup_done_title,
            backupDoneText(current.content),
            vm::dismissBackup,
        )
        BackupState.ExportFailed -> InfoDialog(R.string.settings_backup_failed_title, stringResource(R.string.settings_backup_failed_text), vm::dismissBackup)
        is BackupState.Confirm -> ConfirmDialog(
            title = stringResource(R.string.settings_restore_confirm_title),
            message = restoreConfirmText(dateTime(current.manifest.createdAt), current.manifest.documents, current.replaced),
            confirmLabel = stringResource(R.string.settings_restore_confirm_action),
            onDismiss = vm::dismissBackup,
            onConfirm = { vm.restoreBackup(current.uri, current.replaced) },
        )
        is BackupState.Restored -> RestoredDialog(title = if (current.back) R.string.copy_replaced_done else R.string.settings_restore_done_title)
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

/** What to do with a finished backup, and what it lacks if anything. */
@Composable
internal fun backupDoneText(content: BackupContent): String {
    val text = stringResource(if (content.allSaved) R.string.settings_backup_done_text else R.string.settings_backup_done_unsaved_text)
    if (content.incomplete.isEmpty()) return text
    return text + " " + stringResource(R.string.settings_backup_done_incomplete, titleList(content.incomplete))
}

/** Titles in quotes for the middle of a sentence; after the third only how many there are. */
@Composable
internal fun titleList(titles: List<String>): String {
    val shown = titles.take(3).map { stringResource(R.string.settings_backup_title_quoted, it) }
    val more = titles.size - shown.size
    val rest = if (more > 0) listOf(pluralStringResource(R.plurals.settings_backup_titles_more, more, more)) else emptyList()
    return ListFormatter.getInstance(LocalConfiguration.current.locales[0]).format(shown + rest)
}

/** The library was replaced: the app restarts so every cache starts from the restored data. [gaps] are told first. */
@Composable
internal fun RestoredDialog(
    gaps: RestoreGaps = RestoreGaps(),
    title: Int = R.string.settings_restore_done_title,
    missing: Int = R.string.settings_restore_done_missing,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = {},
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.pane,
        tonalElevation = 0.dp,
        title = { Text(stringResource(title), style = BnTheme.type.headlineSerif) },
        text = {
            Text(
                listOfNotNull(
                    if (gaps.missing.isEmpty()) null else stringResource(missing, titleList(gaps.missing)),
                    if (gaps.older.isEmpty()) null else stringResource(R.string.settings_restore_done_older, titleList(gaps.older)),
                    stringResource(R.string.settings_restore_done_text),
                ).joinToString("\n\n"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(onClick = { restartApp(context) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.settings_restore_restart)) }
        },
    )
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
