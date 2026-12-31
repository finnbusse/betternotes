package de.finnbusse.betternotes.feature.settings

import android.Manifest
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.feature.library.components.ActionBelow
import de.finnbusse.betternotes.feature.library.components.ConfirmDialog
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.sheetScroll
import de.finnbusse.betternotes.feature.settings.backup.CopyProblem
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import de.finnbusse.betternotes.feature.settings.backup.SharedFolder
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// ---------------------------------------------------------------------------------------------
// Settings › Backup & data: "Copy on this tablet"
// ---------------------------------------------------------------------------------------------

@Composable
private fun notebooks(count: Int) = pluralStringResource(R.plurals.copy_notebooks, count, count)

/** "mit 23 Heften": as it stands in the middle of a sentence. */
@Composable
internal fun withNotebooks(count: Int) = pluralStringResource(R.plurals.copy_with_notebooks, count, count)

/** "today, 14:32", as it stands in the middle of a sentence. */
@Composable
internal fun dayAndTime(time: Long): String {
    val clock = DateUtils.formatDateTime(LocalContext.current, time, DateUtils.FORMAT_SHOW_TIME)
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    return when (Instant.ofEpochMilli(time).atZone(zone).toLocalDate()) {
        today -> stringResource(R.string.copy_today, clock)
        today.minusDays(1) -> stringResource(R.string.copy_yesterday, clock)
        else -> dateTime(time)
    }
}

/** How the copy is doing, in one sentence: what is wrong or asked first, otherwise when it was made and of what. */
@Composable
internal fun tabletCopyStatus(status: TabletCopyStatus): String = when {
    !status.allowed -> stringResource(R.string.copy_not_allowed)
    !status.enabled -> stringResource(R.string.copy_off)
    status.running -> stringResource(R.string.copy_running)
    status.problem == CopyProblem.SPACE && status.copied == 0 -> stringResource(R.string.copy_problem_space_none)
    status.problem == CopyProblem.SPACE -> stringResource(R.string.copy_problem_space, status.copied, status.notebooks)
    status.problem == CopyProblem.UNAVAILABLE -> stringResource(R.string.copy_problem_unavailable)
    status.problem != null -> stringResource(R.string.copy_problem_failed)
    status.missing > 0 -> pluralStringResource(R.plurals.copy_missing, status.missing, status.missing)
    status.waiting.isNotEmpty() -> stringResource(R.string.copy_waiting, namesOf(status.waiting))
    status.damaged.isNotEmpty() -> stringResource(R.string.copy_damaged, namesOf(status.damaged))
    status.lastSuccessAt == null -> stringResource(R.string.copy_pending)
    else -> stringResource(if (status.verified) R.string.copy_summary_checked else R.string.copy_summary, stringResource(R.string.copy_last, dayAndTime(status.lastSuccessAt)), notebooks(status.copied))
}

/** True when [tabletCopyStatus] says more than when the last copy was made: it is then shown in full, never cut. */
private fun tellsMore(status: TabletCopyStatus) = status.enabled && !status.running &&
    (status.problem != null || status.missing > 0 || status.waiting.isNotEmpty() || status.damaged.isNotEmpty())

@Composable
internal fun TabletCopyRow(status: TabletCopyStatus, onClick: () -> Unit) {
    BnListRow(
        headline = stringResource(R.string.copy_title),
        supporting = tabletCopyStatus(status),
        supportingMaxLines = if (tellsMore(status)) Int.MAX_VALUE else 2,
        icon = R.drawable.ms_folder_copy,
        onClick = onClick,
    )
}

// ---------------------------------------------------------------------------------------------
// The sheet
// ---------------------------------------------------------------------------------------------

/**
 * The copy in the tablet's shared storage: what it is, its switch, and bringing notebooks back.
 * [offer]: opened from the empty library, straight at the notebooks that may be waiting for it.
 */
@Composable
internal fun TabletCopySheet(offer: Boolean = false, onUseFolder: (() -> Unit)? = null, onDismiss: () -> Unit) {
    val app = LocalAppContainer.current
    val vm: TabletCopyViewModel = viewModel(factory = TabletCopyViewModel.factory(app))
    val status by vm.status.collectAsStateWithLifecycle()
    val restore by vm.restore.collectAsStateWithLifecycle()
    var origin by rememberSaveable { mutableStateOf(if (offer) CopyOrigin.ANY else null) }
    val current = (restore as? CopyRestoreState.Open)?.state
    val restoring = current is ServerRestoreState.Restoring || current is ServerRestoreState.CopyRunning

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.setEnabled(true) else vm.refresh()
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        app.autoBackup.holdOff(false)
        if (uri != null) vm.lookIn(uri)
    }
    val pickFolder = {
        // Opening the picker sends the app to the background: nothing is copied then.
        app.autoBackup.holdOff(true)
        runCatching { folderPicker.launch(CopyFolderUri) }.onFailure { app.autoBackup.holdOff(false) }
        Unit
    }
    LaunchedEffect(Unit) {
        vm.refresh()
        origin?.let(vm::look)
    }
    val open = (restore as? CopyRestoreState.Open)?.takeIf { origin != null }
    val picking = open?.state as? ServerRestoreState.PickVersion
    val shown = CopyPage(origin, open?.choice?.takeIf { picking != null }, picking?.document)
    val title = shown.document?.title ?: stringResource(if (origin == null) R.string.copy_title else R.string.copy_restore)
    val back = { if (shown.choice != null) vm.open(shown.choice) else origin = null }
    // Back from one notebook the list stands where it was.
    val notebooks = rememberScrollState()

    // Pulled down the sheet is closed, whatever page it shows; back goes one page back.
    LibrarySheet(title, onDismiss, dismissible = !restoring, onBack = if (shown.depth == 0 || offer && shown.depth == 1) null else back) {
        StepContent(shown, Modifier.weight(1f, fill = false), depth = CopyPage::depth, contentKey = CopyPage::depth) { mine ->
            Column(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f, fill = false).sheetScroll(if (mine.depth == 1) notebooks else rememberScrollState())) {
                    if (mine.origin == null) {
                        TabletCopyOverview(
                            status = status,
                            onEnabled = { on -> if (on && !status.allowed) permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else vm.setEnabled(on) },
                            onUseFolder = onUseFolder,
                            onConfirmMissing = vm::confirmMissing,
                            onRestore = {
                                origin = it
                                vm.look(it)
                            },
                        )
                    } else if (mine.choice != null && mine.document != null) {
                        VersionList(mine.document) { version -> vm.restoreNotebook(mine.choice, mine.document, version) }
                    } else {
                        CopyRestoreContent(restore, vm, own = mine.origin == CopyOrigin.OWN, pickFolder)
                    }
                }
                val nothing = restore as? CopyRestoreState.Nothing
                if (mine.depth == 1 && mine.origin != CopyOrigin.OWN && nothing != null) {
                    MainAction(if (nothing.picked) R.string.copy_pick_again else R.string.copy_pick, onClick = pickFolder)
                } else if (mine.depth == 0 || mine.depth == 1 && offer && !restoring) {
                    MainAction(R.string.action_done, onClick = onDismiss)
                }
            }
        }
    }
    CopyRestoreDialogs(restore, vm)
}

/** A page of the sheet: the overview, what there is to bring back, or the versions of one notebook. */
private data class CopyPage(val origin: CopyOrigin?, val choice: CopyChoice?, val document: RemoteDocument?) {
    val depth get() = if (origin == null) 0 else if (document == null) 1 else 2
}

/** Where the picker starts: the folder the copies are in. */
private val CopyFolderUri: Uri by lazy { DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/${SharedFolder.NAME}") }

/** What the copy is and is not, its switch with its state, and the ways back. */
@Composable
internal fun TabletCopyOverview(
    status: TabletCopyStatus,
    onEnabled: (Boolean) -> Unit,
    /** Offered while the app may not use the shared storage: the backup to a folder instead. */
    onUseFolder: (() -> Unit)?,
    onConfirmMissing: () -> Unit,
    onRestore: (CopyOrigin) -> Unit,
) {
    val context = LocalContext.current
    val on = status.enabled && status.allowed
    Explainer(R.string.copy_text)
    Explainer(R.string.copy_limits)
    BnListGroup {
        SwitchRow(
            headline = stringResource(R.string.copy_switch),
            supporting = tabletCopyStatus(status),
            checked = on,
            supportingMaxLines = if (tellsMore(status)) Int.MAX_VALUE else 3,
            keepsIconPlace = true,
            onChange = onEnabled,
        )
        BnListRow(
            headline = stringResource(R.string.copy_restore),
            supporting = if (status.bytes > 0) {
                stringResource(R.string.copy_restore_size, notebooks(status.copied), dataSize(context, status.bytes))
            } else {
                stringResource(R.string.copy_restore_text)
            },
            icon = R.drawable.ms_history,
            onClick = { onRestore(CopyOrigin.OWN) },
        )
        BnListRow(
            headline = stringResource(R.string.copy_earlier),
            supporting = stringResource(R.string.copy_earlier_text),
            icon = R.drawable.ms_folder_open,
            onClick = { onRestore(CopyOrigin.EARLIER) },
        )
    }
    if (!status.allowed) {
        Spacer(Modifier.height(16.dp))
        Message(stringResource(R.string.copy_not_allowed_text))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { onEnabled(true) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.copy_allow)) }
            if (onUseFolder != null) TextButton(onClick = onUseFolder, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.copy_use_folder)) }
        }
    } else if (on && status.problem == null && status.missing > 0 && !status.running) {
        Spacer(Modifier.height(8.dp))
        ActionBelow(stringResource(R.string.copy_confirm_missing), onConfirmMissing)
    }
}

// ---------------------------------------------------------------------------------------------
// Bringing notebooks back
// ---------------------------------------------------------------------------------------------

private val CopyTexts = RestoreTexts(
    loading = R.string.copy_loading,
    restoring = R.string.copy_restoring_text,
    icon = R.drawable.ms_unarchive,
    problem = { if (it == ServerProblem.LOCAL_STORAGE) R.string.copy_problem_restore_space else R.string.copy_problem_restore_damaged },
)

@Composable
private fun CopyRestoreContent(state: CopyRestoreState, vm: TabletCopyViewModel, own: Boolean, onPickFolder: () -> Unit) {
    when (state) {
        CopyRestoreState.Looking -> Busy(stringResource(R.string.copy_looking))
        is CopyRestoreState.Nothing -> if (own) Message(stringResource(R.string.copy_none_own)) else NothingFound(state)
        is CopyRestoreState.Choose -> CopyChoices(state.copies.map { it.copy.index }, onPickFolder) { vm.open(state.copies[it]) }
        is CopyRestoreState.Open -> {
            val choice = state.choice
            ServerRestoreContent(
                state = state.state,
                onRetry = { vm.open(choice) },
                onRestoreAll = { vm.confirmRestore(choice) },
                onPick = { _, document -> vm.pickVersion(choice, document) },
                onBack = { vm.open(choice) },
                onCancel = { vm.cancelRestore(choice) },
                texts = CopyTexts,
            )
            val busy = state.state is ServerRestoreState.Restoring || state.state is ServerRestoreState.CopyRunning
            if (choice.deletable && !busy) DeleteEarlier(choice.copy.index, state.deleteFailed) { vm.deleteEarlier(choice) }
        }
    }
}

/** Nothing the app can see by itself: the user shows it the folder (the main action of the sheet). */
@Composable
internal fun NothingFound(state: CopyRestoreState.Nothing) {
    if (state.picked) Message(stringResource(if (state.unreadable) R.string.copy_unreadable else R.string.copy_none), error = true)
    Message(stringResource(R.string.copy_pick_text))
}

/** Several copies, the latest first. */
@Composable
internal fun CopyChoices(copies: List<RemoteIndex>, onPickFolder: () -> Unit, onOpen: (Int) -> Unit) {
    val context = LocalContext.current
    Message(stringResource(R.string.copy_found_text))
    BnListGroup {
        copies.forEachIndexed { i, index ->
            BnListRow(
                headline = stringResource(R.string.copy_state_of, dateTime(index.createdAt)),
                supporting = stringResource(R.string.copy_summary, notebooks(index.liveDocuments.size), dataSize(context, index.size)),
                icon = R.drawable.ms_folder_copy,
                onClick = { onOpen(i) },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    ActionBelow(stringResource(R.string.copy_pick_again), onPickFolder)
}

/** An earlier copy stays until the user does not want it any more. */
@Composable
private fun DeleteEarlier(index: RemoteIndex, failed: Boolean, onDelete: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    Spacer(Modifier.height(16.dp))
    if (failed) Message(stringResource(R.string.copy_delete_failed), error = true) else Message(stringResource(R.string.copy_earlier_stays))
    ActionBelow(stringResource(R.string.copy_delete_earlier), { asking = true }, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (asking) {
        ConfirmDialog(
            title = stringResource(R.string.copy_delete_earlier_title),
            message = stringResource(R.string.copy_delete_earlier_text, dateTime(index.createdAt), withNotebooks(index.liveDocuments.size)),
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = { asking = false },
            onConfirm = {
                asking = false
                onDelete()
            },
        )
    }
}

@Composable
private fun CopyRestoreDialogs(restore: CopyRestoreState, vm: TabletCopyViewModel) {
    val open = restore as? CopyRestoreState.Open ?: return
    val choice = open.choice
    when (val state = open.state) {
        is ServerRestoreState.Confirm -> ConfirmDialog(
            title = stringResource(R.string.settings_restore_confirm_title),
            message = restoreConfirmText(dateTime(choice.copy.writtenAt), choice.copy.index.liveDocuments.size, state.replaced),
            confirmLabel = stringResource(R.string.settings_restore_confirm_action),
            onDismiss = { vm.open(choice) },
            onConfirm = { vm.restoreAll(choice, state.replaced) },
        )
        is ServerRestoreState.Restored -> RestoredDialog(state.gaps, missing = R.string.copy_restore_missing)
        else -> Unit
    }
}
