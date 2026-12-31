package de.finnbusse.betternotes.feature.settings

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.components.FieldPlaceholder
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.ActionBelow
import de.finnbusse.betternotes.feature.library.components.ConfirmDialog
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.asLongAsOpen
import de.finnbusse.betternotes.feature.library.components.sheetScroll
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupError
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.feature.settings.backup.RemoteBackup
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteVersion
import de.finnbusse.betternotes.feature.settings.backup.ServerBackupStatus
import de.finnbusse.betternotes.feature.settings.backup.ServerMerge
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------
// Settings › Backup & data: one row per backup destination
// ---------------------------------------------------------------------------------------------

/** A size as it is read: the number and its unit stay on one line. */
internal fun dataSize(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes).replace(' ', '\u00A0')

/** A point in time in the middle of a text: its date stays on one line, and only the time may go to the next one. */
@Composable
internal fun dateTime(time: Long): String = DateUtils.formatDateTime(
    LocalContext.current,
    time,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
).replace(WithinDateOrTime, "\u00A0")

/** Every space but the one after the last comma. */
private val WithinDateOrTime = Regex("(?<!,) | (?=.*,)")

/** The status line of the folder backup. */
@Composable
internal fun folderBackupStatus(state: AutoBackupState): String = when {
    !state.enabled -> stringResource(R.string.settings_backup_off)
    state.running -> stringResource(R.string.settings_auto_backup_running)
    state.lastError == AutoBackupError.FOLDER_UNAVAILABLE -> stringResource(R.string.settings_auto_backup_folder_gone)
    state.lastError == AutoBackupError.WRITE_FAILED -> stringResource(R.string.settings_auto_backup_failed, dateTime(state.lastAttemptAt ?: 0L))
    state.lastSuccessAt != null && state.incomplete.isNotEmpty() ->
        stringResource(R.string.settings_auto_backup_incomplete, dateTime(state.lastSuccessAt), titleList(state.incomplete))
    state.lastSuccessAt != null -> stringResource(R.string.settings_auto_backup_last, dateTime(state.lastSuccessAt))
    else -> stringResource(R.string.settings_auto_backup_pending)
}

/** “Analysis II”, or “Analysis II” and 2 more. */
@Composable
internal fun namesOf(titles: List<String>): String =
    if (titles.size == 1) stringResource(R.string.settings_server_name, titles[0])
    else pluralStringResource(R.plurals.settings_server_names, titles.size - 1, titles[0], titles.size - 1)

/** The status line of the server backup: off, running, what is wrong or asked in plain words, or the last backup. */
@Composable
internal fun serverBackupStatus(status: ServerBackupStatus): String = when {
    !status.config.configured -> stringResource(R.string.settings_backup_off)
    status.running -> status.progress?.let { stringResource(R.string.settings_server_running, (it * 100).roundToInt()) }
        ?: stringResource(R.string.settings_server_running_plain)
    status.passwordUnreadable -> stringResource(R.string.settings_server_problem_password)
    !status.config.enabled -> stringResource(R.string.settings_backup_off)
    // Only here, with the backup on, the next attempt comes by itself.
    status.problem in PassingProblems -> stringResource(R.string.settings_server_again, stringResource(problemText(status.problem!!)))
    status.problem != null -> stringResource(problemText(status.problem))
    status.missing > 0 -> pluralStringResource(R.plurals.settings_server_missing, status.missing, status.missing)
    status.waiting.isNotEmpty() -> stringResource(R.string.settings_server_waiting, namesOf(status.waiting))
    status.damaged.isNotEmpty() -> stringResource(R.string.settings_server_damaged, namesOf(status.damaged))
    status.lastSuccessAt != null -> stringResource(R.string.settings_server_last, dateTime(status.lastSuccessAt))
    else -> stringResource(R.string.settings_server_pending)
}

/** True when [serverBackupStatus] tells or asks more than the last backup: it is then shown in full, never cut. */
internal fun serverStatusIsProblem(status: ServerBackupStatus): Boolean =
    status.config.configured && !status.running &&
        (status.passwordUnreadable || (status.config.enabled && (status.problem != null || status.missing > 0 || status.waiting.isNotEmpty() || status.damaged.isNotEmpty())))

/** What may be over at the next attempt, without anybody doing anything. */
internal val PassingProblems = setOf(ServerProblem.NO_CONNECTION, ServerProblem.LOCKED, ServerProblem.SERVER_ERROR)

internal fun problemText(problem: ServerProblem): Int = when (problem) {
    ServerProblem.PASSWORD_NEEDED -> R.string.settings_server_problem_password
    ServerProblem.WRONG_PASSWORD -> R.string.settings_server_problem_wrong_password
    ServerProblem.ADDRESS_NOT_FOUND -> R.string.settings_server_problem_address
    ServerProblem.NO_CONNECTION -> R.string.settings_server_problem_connection
    ServerProblem.CERTIFICATE -> R.string.settings_server_problem_certificate
    ServerProblem.INSECURE -> R.string.settings_server_problem_insecure
    ServerProblem.NO_WEBDAV -> R.string.settings_server_problem_webdav
    ServerProblem.NO_PERMISSION -> R.string.settings_server_problem_permission
    ServerProblem.QUOTA -> R.string.settings_server_problem_quota
    ServerProblem.LOCKED -> R.string.settings_server_problem_locked
    ServerProblem.OTHER_DEVICE -> R.string.settings_server_problem_other_device
    ServerProblem.EMPTY_LIBRARY -> R.string.settings_server_problem_empty
    ServerProblem.INDEX_LOST -> R.string.settings_server_problem_index_lost
    ServerProblem.LOCAL_STORAGE -> R.string.settings_server_problem_storage
    ServerProblem.NO_BACKUP -> R.string.settings_server_problem_no_backup
    ServerProblem.DAMAGED -> R.string.settings_server_problem_damaged
    ServerProblem.SERVER_ERROR -> R.string.settings_server_problem_server
}

/** The two backup destinations of Settings › Backup & data, each one row that opens its sheet. */
@Composable
internal fun BackupDestinationRows(folder: AutoBackupState, server: ServerBackupStatus, onFolder: () -> Unit, onServer: () -> Unit) {
    val folderUnavailable = folder.enabled && folder.lastError == AutoBackupError.FOLDER_UNAVAILABLE
    BnListRow(
        headline = stringResource(R.string.settings_folder_backup),
        supporting = folderBackupStatus(folder),
        // Which notebooks a backup lacks must be readable in full.
        supportingMaxLines = if (folder.incomplete.isNotEmpty()) 4 else 2,
        icon = if (folderUnavailable) R.drawable.ms_folder_off else R.drawable.ms_history,
        onClick = onFolder,
    )
    val serverTrouble = server.config.configured && (server.passwordUnreadable || (server.config.enabled && server.problem != null && !server.running))
    BnListRow(
        headline = stringResource(R.string.settings_server_backup),
        supporting = serverBackupStatus(server),
        supportingMaxLines = if (serverStatusIsProblem(server)) Int.MAX_VALUE else 2,
        icon = if (serverTrouble) R.drawable.ms_cloud_off else R.drawable.ms_dns,
        onClick = onServer,
    )
}

// ---------------------------------------------------------------------------------------------
// Folder backup sheet
// ---------------------------------------------------------------------------------------------

@Composable
internal fun FolderBackupSheet(state: AutoBackupState, onToggle: (Boolean) -> Unit, onChooseFolder: () -> Unit, onDismiss: () -> Unit) {
    LibrarySheet(stringResource(R.string.settings_folder_backup), onDismiss) {
        FolderBackupContent(state, onToggle, onChooseFolder)
        Spacer(Modifier.height(20.dp))
        Button(onClick = onDismiss, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.action_done))
        }
    }
}

@Composable
internal fun FolderBackupContent(state: AutoBackupState, onToggle: (Boolean) -> Unit, onChooseFolder: () -> Unit) {
    Explainer(R.string.settings_folder_backup_text)
    BnListGroup { AutoBackupRows(state, onToggle, onChooseFolder) }
}

@Composable
internal fun Explainer(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(16.dp))
}

// ---------------------------------------------------------------------------------------------
// Server backup sheet
// ---------------------------------------------------------------------------------------------

private enum class ServerPage(val depth: Int) { OVERVIEW(0), ACCOUNT(1), RESTORE(1), VERSIONS(2) }

/** [page] with the notebook it is about, which it keeps while it goes. */
private data class ShownServerPage(val page: ServerPage, val picking: ServerRestoreState.PickVersion?)

/** The server backup: switches and status, the account form, and restore – pages of one sheet. */
@Composable
internal fun ServerBackupSheet(
    onDismiss: () -> Unit,
    vm: ServerBackupViewModel = viewModel(factory = ServerBackupViewModel.factory(LocalAppContainer.current)),
) {
    // Signed out it is closed, and leaves as it was.
    val status = asLongAsOpen(vm.status.collectAsStateWithLifecycle().value)
    val test by vm.test.collectAsStateWithLifecycle()
    val restore by vm.restore.collectAsStateWithLifecycle()
    val needsAccount = !status.config.configured
    var page by remember { mutableStateOf(if (needsAccount) ServerPage.ACCOUNT else ServerPage.OVERVIEW) }
    var form by remember(status.config) { mutableStateOf(AccountForm.of(status.config)) }
    val restoring = restore is ServerRestoreState.Restoring || restore is ServerRestoreState.CopyRunning
    // What the last attempt said is of no use on the next page or the next time.
    DisposableEffect(page) { onDispose { vm.resetTest() } }

    val picking = (restore as? ServerRestoreState.PickVersion)?.takeIf { page == ServerPage.RESTORE }
    val shown = ShownServerPage(if (picking != null) ServerPage.VERSIONS else page, picking)
    val title = when (shown.page) {
        ServerPage.OVERVIEW -> stringResource(R.string.settings_server_backup)
        ServerPage.ACCOUNT -> stringResource(if (needsAccount) R.string.settings_server_backup else R.string.settings_server_account)
        ServerPage.RESTORE -> stringResource(R.string.settings_server_restore)
        ServerPage.VERSIONS -> picking?.document?.title.orEmpty()
    }
    val back = { if (picking != null) vm.backToList(picking.remote) else page = ServerPage.OVERVIEW }
    // Back from one notebook the list stands where it was.
    val notebooks = rememberScrollState()
    var removing by remember { mutableStateOf(false) }
    val saveAccount = { vm.testAccount(form, save = true) { page = ServerPage.OVERVIEW } }
    val canSave = form.complete && test != ConnectionTestState.Testing &&
        (form.password.isNotEmpty() || (status.config.passwordData != null && !status.passwordUnreadable))
    // Pulled down the sheet is closed, whatever page it shows; back goes one page back.
    LibrarySheet(title, onDismiss = onDismiss, dismissible = !restoring, onBack = if (shown.page == ServerPage.OVERVIEW || needsAccount) null else back) {
        StepContent(shown, Modifier.weight(1f, fill = false), depth = { it.page.depth }, contentKey = { it.page }) { mine ->
            Column(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f, fill = false).sheetScroll(if (mine.page == ServerPage.RESTORE) notebooks else rememberScrollState())) {
                    when (mine.page) {
                        ServerPage.OVERVIEW -> ServerOverview(
                            status = status,
                            onEnabled = vm::setEnabled,
                            onWifiOnly = vm::setWifiOnly,
                            onAccount = { page = ServerPage.ACCOUNT },
                            onRestore = {
                                vm.loadRemote()
                                page = ServerPage.RESTORE
                            },
                            onResolve = vm::resolve,
                        )
                        ServerPage.ACCOUNT -> ServerAccountForm(
                            form = form,
                            onFormChange = {
                                form = it
                                vm.resetTest()
                            },
                            explain = needsAccount,
                            passwordStored = status.config.passwordData != null && !status.passwordUnreadable,
                            test = test,
                            onSave = { if (canSave) saveAccount() },
                            onRemove = if (needsAccount) null else ({ removing = true }),
                        )
                        ServerPage.RESTORE -> ServerRestoreContent(
                            state = restore,
                            onRetry = vm::loadRemote,
                            onRestoreAll = vm::confirmRestore,
                            onPick = vm::pickVersion,
                            onBack = vm::backToList,
                            onCancel = vm::cancelRestore,
                        )
                        ServerPage.VERSIONS -> mine.picking?.let { picked ->
                            VersionList(picked.document) { version -> vm.restoreCopy(picked.remote, picked.document, version) }
                        }
                    }
                }
                // The single main action of the page, on the right.
                if (mine.page == ServerPage.OVERVIEW) {
                    MainAction(R.string.settings_server_now, enabled = status.config.enabled && !status.running && !status.passwordUnreadable, vm::backUpNow)
                } else if (mine.page == ServerPage.ACCOUNT) {
                    MainAction(R.string.action_save, enabled = canSave, saveAccount)
                }
            }
        }
    }

    if (removing) {
        ConfirmDialog(
            title = stringResource(R.string.settings_server_remove_title),
            message = stringResource(R.string.settings_server_remove_text),
            confirmLabel = stringResource(R.string.settings_server_remove),
            onDismiss = { removing = false },
            onConfirm = {
                removing = false
                vm.signOut()
                onDismiss()
            },
        )
    }

    when (val current = restore) {
        is ServerRestoreState.Confirm -> if (page == ServerPage.RESTORE) {
            ConfirmDialog(
                title = stringResource(R.string.settings_restore_confirm_title),
                message = restoreConfirmText(dateTime(current.remote.index.createdAt), current.remote.index.liveDocuments.size, current.replaced),
                confirmLabel = stringResource(R.string.settings_restore_confirm_action),
                onDismiss = { vm.backToList(current.remote) },
                onConfirm = { vm.restoreAll(current.remote, current.replaced) },
            )
        }
        is ServerRestoreState.Restored -> RestoredDialog(current.gaps)
        else -> Unit
    }
}

/** The button a page of a sheet ends with. */
@Composable
internal fun ColumnScope.MainAction(label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    Spacer(Modifier.height(20.dp))
    Button(onClick = onClick, enabled = enabled, shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End)) { Text(stringResource(label)) }
}

/** Settings and status of the server backup. */
@Composable
internal fun ServerOverview(
    status: ServerBackupStatus,
    onEnabled: (Boolean) -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onAccount: () -> Unit,
    onRestore: () -> Unit,
    /** The action that answers what the status line asks (see [ServerBackupViewModel.resolve]). */
    onResolve: () -> Unit,
) {
    val context = LocalContext.current
    BnListGroup {
        SwitchRow(
            headline = stringResource(R.string.settings_server_auto),
            supporting = serverBackupStatus(status),
            checked = status.config.enabled,
            supportingMaxLines = if (serverStatusIsProblem(status)) Int.MAX_VALUE else 2,
            keepsIconPlace = true,
            onChange = onEnabled,
        )
        SwitchRow(
            headline = stringResource(R.string.settings_server_wifi),
            supporting = stringResource(R.string.settings_server_wifi_text),
            checked = status.config.wifiOnly,
            keepsIconPlace = true,
            onChange = onWifiOnly,
        )
        BnListRow(
            headline = stringResource(R.string.settings_server_account),
            supporting = stringResource(
                R.string.settings_server_summary,
                status.config.user,
                status.config.address.removePrefix("https://").trimEnd('/') + "/" + status.config.folder,
            ),
            icon = R.drawable.ms_dns,
            onClick = onAccount,
        )
        BnListRow(
            headline = stringResource(R.string.settings_server_restore),
            supporting = if (status.documents > 0) {
                stringResource(
                    R.string.settings_server_summary,
                    pluralStringResource(R.plurals.settings_server_notebook_count, status.documents, status.documents),
                    dataSize(context, status.bytes),
                )
            } else {
                stringResource(R.string.settings_server_restore_text)
            },
            icon = R.drawable.ms_cloud_download,
            onClick = onRestore,
        )
    }
    val resolve = when (status.problem) {
        ServerProblem.OTHER_DEVICE -> R.string.settings_server_take_over
        ServerProblem.INDEX_LOST -> R.string.settings_server_rebuild_index
        null -> if (status.missing > 0) R.string.settings_server_confirm_missing else null
        else -> null
    }
    if (resolve != null && status.config.enabled && !status.running) {
        Spacer(Modifier.height(8.dp))
        ActionBelow(stringResource(resolve), onResolve)
    }
}

/** Address, user, password: with an IServ shortcut that derives the address from the school's domain. */
@Composable
internal fun ServerAccountForm(
    form: AccountForm,
    onFormChange: (AccountForm) -> Unit,
    explain: Boolean,
    passwordStored: Boolean,
    test: ConnectionTestState,
    /** "Done" on the keyboard in the last field. */
    onSave: () -> Unit = {},
    /** Forgets the server; null while there is none. */
    onRemove: (() -> Unit)? = null,
) {
    if (explain) Explainer(R.string.settings_server_backup_text)
    ChoiceRow(
        options = listOf(
            true to stringResource(R.string.settings_server_kind_iserv),
            false to stringResource(R.string.settings_server_kind_webdav),
        ),
        selected = form.iserv,
        onSelect = { onFormChange(form.copy(iserv = it)) },
    )
    if (form.iserv) {
        FieldLabel(stringResource(R.string.settings_server_domain))
        CredentialField(R.string.settings_server_domain, form.domain, { onFormChange(form.copy(domain = it)) }, stringResource(R.string.settings_server_domain_hint), KeyboardType.Uri)
    } else {
        FieldLabel(stringResource(R.string.settings_server_address))
        CredentialField(R.string.settings_server_address, form.address, { onFormChange(form.copy(address = it)) }, stringResource(R.string.settings_server_address_hint), KeyboardType.Uri)
    }
    FieldLabel(stringResource(R.string.settings_server_user))
    CredentialField(R.string.settings_server_user, form.user, { onFormChange(form.copy(user = it)) }, null, KeyboardType.Text)
    FieldLabel(stringResource(R.string.settings_server_password))
    CredentialField(
        R.string.settings_server_password,
        form.password,
        { onFormChange(form.copy(password = it)) },
        if (passwordStored) stringResource(R.string.settings_server_password_keep) else null,
        KeyboardType.Password,
        secret = true,
        onDone = if (form.iserv) onSave else null,
    )
    if (!form.iserv) {
        FieldLabel(stringResource(R.string.settings_server_folder))
        CredentialField(R.string.settings_server_folder, form.folder, { onFormChange(form.copy(folder = it)) }, null, KeyboardType.Uri, onDone = onSave)
    }
    Spacer(Modifier.height(12.dp))
    val line = when (test) {
        ConnectionTestState.Idle -> stringResource(R.string.settings_server_password_note)
        ConnectionTestState.Testing -> stringResource(R.string.settings_server_testing)
        is ConnectionTestState.Result -> test.problem?.let { stringResource(problemText(it)) } ?: stringResource(R.string.settings_server_test_ok)
    }
    val failed = test is ConnectionTestState.Result && test.problem != null
    Text(
        line,
        style = MaterialTheme.typography.bodySmall,
        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (onRemove != null) {
        Spacer(Modifier.height(8.dp))
        ActionBelow(stringResource(R.string.settings_server_remove), onRemove, R.drawable.ms_delete, MaterialTheme.colorScheme.error)
    }
}

/** A single-line field for addresses and credentials: no autocorrect, no capitals, the password hidden. */
@Composable
private fun CredentialField(label: Int, value: String, onValueChange: (String) -> Unit, placeholder: String?, type: KeyboardType, secret: Boolean = false, onDone: (() -> Unit)? = null) {
    val name = stringResource(label)
    TextField(
        value = value,
        onValueChange = { onValueChange(it.replace("\n", "")) },
        // The label stands above it, where only the eye finds it.
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = name },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = placeholder?.let { { FieldPlaceholder(it, MaterialTheme.typography.bodyLarge, maxLines = 2) } },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next),
        keyboardActions = if (onDone != null) KeyboardActions { onDone() } else KeyboardActions.Default,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = BnTheme.card,
            unfocusedContainerColor = BnTheme.card,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
    )
}

/** What differs between the places a library is brought back from. */
internal class RestoreTexts(
    val loading: Int = R.string.settings_server_restore_loading,
    val restoring: Int = R.string.settings_server_restoring_text,
    val icon: Int = R.drawable.ms_cloud_download,
    val problem: (ServerProblem) -> Int = ::problemText,
)

/** What the server (or the copy on this tablet) holds: summary, "restore everything", and each notebook. */
@Composable
internal fun ServerRestoreContent(
    state: ServerRestoreState,
    onRetry: () -> Unit,
    onRestoreAll: (RemoteBackup) -> Unit,
    onPick: (RemoteBackup, RemoteDocument) -> Unit,
    onBack: (RemoteBackup) -> Unit,
    onCancel: (RemoteBackup?) -> Unit,
    texts: RestoreTexts = RestoreTexts(),
) {
    val context = LocalContext.current
    var lastRemote by remember { mutableStateOf<RemoteBackup?>(null) }
    val remote = when (state) {
        is ServerRestoreState.Ready -> state.remote
        is ServerRestoreState.Confirm -> state.remote
        is ServerRestoreState.RestoreFailed -> state.remote
        is ServerRestoreState.PickVersion -> state.remote
        is ServerRestoreState.CopyRunning -> state.remote
        is ServerRestoreState.CopyDone -> state.remote
        is ServerRestoreState.CopyFailed -> state.remote
        else -> null
    }
    LaunchedEffect(remote) { if (remote != null) lastRemote = remote }
    when (state) {
        ServerRestoreState.Loading -> Busy(stringResource(texts.loading))
        is ServerRestoreState.Failed -> {
            Message(stringResource(texts.problem(state.problem)), error = true)
            ActionBelow(stringResource(R.string.settings_server_restore_retry), onRetry)
        }
        is ServerRestoreState.Restoring -> {
            Message(stringResource(texts.restoring))
            Spacer(Modifier.height(8.dp))
            if (state.progress > 0f) {
                LinearWavyProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(8.dp))
            if (state.cancellable) {
                ActionBelow(stringResource(R.string.action_cancel), { onCancel(lastRemote) })
            }
        }
        is ServerRestoreState.Restored -> Unit
        else -> if (remote != null) {
            val index = remote.index
            val count = index.liveDocuments.size
            when (state) {
                is ServerRestoreState.RestoreFailed -> Message(stringResource(R.string.settings_server_restore_failed, stringResource(texts.problem(state.problem))), error = true)
                is ServerRestoreState.CopyDone -> Message(stringResource(R.string.settings_server_copy_done, stringResource(R.string.settings_server_copy_title, state.title)))
                is ServerRestoreState.CopyFailed -> Message(stringResource(R.string.settings_server_copy_failed, stringResource(texts.problem(state.problem))), error = true)
                is ServerRestoreState.CopyRunning -> Busy(stringResource(texts.loading))
                else -> Unit
            }
            BnListGroup {
                BnListRow(
                    headline = stringResource(R.string.settings_server_restore_all),
                    supporting = stringResource(
                        R.string.settings_server_restore_summary,
                        dateTime(index.createdAt),
                        pluralStringResource(R.plurals.settings_server_notebook_count, count, count),
                        dataSize(context, index.size),
                    ),
                    icon = texts.icon,
                    onClick = if (state is ServerRestoreState.CopyRunning) null else ({ onRestoreAll(remote) }),
                )
            }
            if (index.documents.isNotEmpty()) {
                FieldLabel(stringResource(R.string.settings_server_restore_notebooks))
                BnListGroup {
                    index.restorable.forEach { doc ->
                        BnListRow(
                            headline = doc.title,
                            supporting = describe(doc),
                            icon = R.drawable.ms_description,
                            onClick = if (state is ServerRestoreState.CopyRunning) null else ({ onPick(remote, doc) }),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LoadingIndicator(Modifier.size(36.dp), color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.size(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
internal fun Message(text: String, error: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 12.dp),
    )
}

/** When a version was last changed, and its size. */
@Composable
private fun describe(version: RemoteVersion): String {
    val size = dataSize(LocalContext.current, version.size)
    return if (version.modifiedAt > 0) stringResource(R.string.settings_server_summary, dateTime(version.modifiedAt), size) else size
}

/** The same for the current version of a notebook, and whether it is in the trash or deleted. */
@Composable
private fun describe(document: RemoteDocument): String {
    val gone = when {
        document.deletedAt != null -> stringResource(
            R.string.settings_server_deleted_until,
            DateUtils.formatDateTime(LocalContext.current, document.deletedAt + ServerMerge.RETENTION_MS, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH).replace(' ', '\u00A0'),
        )
        document.deleted -> stringResource(R.string.settings_server_deleted)
        document.trashed -> stringResource(R.string.settings_server_trashed)
        else -> return describe(document.current)
    }
    return stringResource(R.string.settings_server_summary, describe(document.current), gone)
}

/** Restore one notebook as a copy: its current version, the one before, or one that is kept. */
@Composable
internal fun VersionList(document: RemoteDocument, onPick: (RemoteVersion) -> Unit) {
    Explainer(R.string.settings_server_copy_text)
    BnListGroup {
        document.versions.forEach { version ->
            val current = version.archive == document.archive
            BnListRow(
                headline = stringResource(
                    when {
                        current -> R.string.settings_server_copy_current
                        version.archive == document.previous -> R.string.settings_server_copy_previous
                        else -> R.string.settings_server_copy_kept
                    },
                ),
                supporting = describe(version),
                icon = if (current) R.drawable.ms_description else R.drawable.ms_history,
                onClick = { onPick(version) },
            )
        }
    }
}
