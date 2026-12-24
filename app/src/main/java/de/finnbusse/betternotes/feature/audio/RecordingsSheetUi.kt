package de.finnbusse.betternotes.feature.audio

import de.finnbusse.betternotes.core.ui.LeavingSheetLetsTouchesThrough
import de.finnbusse.betternotes.core.ui.rememberLeavingSheetState
import de.finnbusse.betternotes.feature.editor.chrome.SheetHeader
import de.finnbusse.betternotes.feature.library.components.LibraryMenuItem
import de.finnbusse.betternotes.feature.library.components.LibraryMenu
import de.finnbusse.betternotes.core.ui.components.BnConfirmDialog
import de.finnbusse.betternotes.core.ui.components.BnTextInputDialog
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.key
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.EmptyState
import kotlinx.coroutines.launch

/** Callbacks of the recordings sheet; the stateless content only talks to this. */
internal class RecordingsActions(
    val onNewRecording: () -> Unit = {},
    val onStopRecording: () -> Unit = {},
    val onPlay: (RecordingEntity) -> Unit = {},
    val onRename: (RecordingEntity, String) -> Unit = { _, _ -> },
    val onShare: (RecordingEntity) -> Unit = {},
    val onDelete: (RecordingEntity) -> Unit = {},
)

private enum class PermissionDialog { Rationale, Settings }

/** Bottom sheet listing the recordings of [docId]: start a new one, play, rename, delete, share. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingsSheet(docId: String, currentPageId: String?, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val audio = container.audio
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recordings by remember(docId) { audio.observeRecordings(docId) }.collectAsStateWithLifecycle(emptyList())
    val audioState by remember(audio) { audio.state.withoutTicks() }.collectAsStateWithLifecycle(audio.state.value.withoutTicks())
    val snackbar = remember { SnackbarHostState() }
    val startFailed = stringResource(R.string.audio_start_failed)
    val shareTitle = stringResource(R.string.audio_share_chooser)
    val deleted = stringResource(R.string.undo_recording_deleted)
    val deleteFailed = stringResource(R.string.undo_not_deleted)
    val restoreFailed = stringResource(R.string.trash_msg_restore_failed)
    val undo = stringResource(R.string.action_undo)
    var dialog by remember { mutableStateOf<PermissionDialog?>(null) }
    val sheetState = rememberLeavingSheetState()

    fun startNow() {
        if (audio.startRecording(docId, currentPageId)) onDismiss() else scope.launch { snackbar.showSnackbar(startFailed) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        when {
            hasMicPermission(context) -> startNow()
            // Denied and the system will not ask again: the only way forward is the settings page.
            context.findActivity()?.let { !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO) } == true ->
                dialog = PermissionDialog.Settings
        }
    }

    // Without it the recording notification (timer, Stop) is hidden on Android 13+. Asked on its
    // own, without waiting: recording starts either way.
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    val actions = RecordingsActions(
        onNewRecording = {
            if (hasMicPermission(context)) {
                if (Build.VERSION.SDK_INT >= 33 && !hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                startNow()
            } else {
                dialog = PermissionDialog.Rationale
            }
        },
        onStopRecording = audio::stopRecording,
        onPlay = {
            val current = audio.state.value as? AudioState.Playing
            when {
                // The place in a long recording is kept: its row pauses it and goes on.
                current?.recording?.id != it.id -> {
                    audio.play(it.id, 0)
                    onDismiss()
                }
                current.playing -> audio.pause()
                else -> {
                    audio.resume()
                    onDismiss()
                }
            }
        },
        onRename = { rec, title -> scope.launch { audio.rename(rec.id, title) } },
        onShare = { rec -> shareRecording(context, container.files.audioFile(rec.docId, rec.fileName), rec.title, shareTitle) },
        onDelete = { rec ->
            scope.launch {
                audio.delete(rec.id)
                val item = container.trash.items.value.firstOrNull { it.id == rec.id }
                if (item == null) {
                    // Still in the list: its way back could not be written, so it was not deleted.
                    snackbar.showSnackbar(deleteFailed)
                } else if (snackbar.showSnackbar(deleted, actionLabel = undo, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                    if (container.trash.restore(listOf(item)).failed > 0) snackbar.showSnackbar(restoreFailed)
                }
            }
        },
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = BnTheme.pane,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        LeavingSheetLetsTouchesThrough()
        RecordingsSheetContent(recordings, audioState, docId, actions)
        BnSnackbarHost(snackbar, Modifier.padding(horizontal = 16.dp))
    }

    when (dialog) {
        PermissionDialog.Rationale -> BnConfirmDialog(
            title = stringResource(R.string.audio_permission_title),
            message = stringResource(R.string.audio_permission_message),
            confirmLabel = stringResource(R.string.audio_permission_continue),
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                val wanted = buildList {
                    add(Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }
                permissionLauncher.launch(wanted.toTypedArray())
            },
            destructive = false,
        )
        PermissionDialog.Settings -> BnConfirmDialog(
            title = stringResource(R.string.audio_permission_denied_title),
            message = stringResource(R.string.audio_permission_denied_message),
            confirmLabel = stringResource(R.string.audio_open_settings),
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                openAppSettings(context)
            },
            destructive = false,
        )
        null -> Unit
    }
}

/** Stateless sheet body (header, list or empty state). */
@Composable
internal fun RecordingsSheetContent(
    recordings: List<RecordingEntity>,
    audioState: AudioState,
    docId: String,
    actions: RecordingsActions,
    modifier: Modifier = Modifier,
) {
    val recordingHere = (audioState as? AudioState.Recording)?.takeIf { it.docId == docId }
    val playingId = (audioState as? AudioState.Playing)?.recording?.id
    var renameTarget by remember { mutableStateOf<RecordingEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<RecordingEntity?>(null) }

    Column(modifier.fillMaxWidth()) {
        if (recordings.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(bottom = 24.dp), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = R.drawable.ms_graphic_eq,
                    title = stringResource(R.string.audio_empty_title),
                    message = stringResource(R.string.audio_empty_message),
                    action = { NewRecordingButton(recordingHere != null, actions) },
                )
            }
        } else {
            SheetHeader(stringResource(R.string.audio_recordings), Modifier.padding(bottom = 12.dp)) { NewRecordingButton(recordingHere != null, actions) }
            BnListGroup(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            ) {
                recordings.forEach { rec ->
                    key(rec.id) {
                        RecordingRow(
                            rec = rec,
                            current = rec.id == playingId,
                            playing = rec.id == playingId && (audioState as? AudioState.Playing)?.playing == true,
                            // While one is made none is played: that would end it.
                            enabled = audioState !is AudioState.Recording,
                            actions = actions,
                            onRename = { renameTarget = rec },
                            onDelete = { deleteTarget = rec },
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    renameTarget?.let { rec ->
        RenameDialog(
            initial = rec.title,
            onDismiss = { renameTarget = null },
            onConfirm = {
                actions.onRename(rec, it)
                renameTarget = null
            },
        )
    }
    deleteTarget?.let { rec ->
        BnConfirmDialog(
            title = stringResource(R.string.audio_delete_title),
            message = stringResource(R.string.audio_delete_message, rec.title),
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = { deleteTarget = null },
            onConfirm = {
                actions.onDelete(rec)
                deleteTarget = null
            },
        )
    }
}

@Composable
private fun NewRecordingButton(recording: Boolean, actions: RecordingsActions) {
    if (recording) {
        FilledTonalButton(onClick = actions.onStopRecording, shapes = ButtonDefaults.shapes()) {
            BnIcon(R.drawable.ms_stop_fill, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.audio_stop_recording))
        }
    } else {
        Button(onClick = actions.onNewRecording, shapes = ButtonDefaults.shapes()) {
            BnIcon(R.drawable.ms_mic_fill, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.audio_new_recording))
        }
    }
}

@Composable
private fun RecordingRow(
    rec: RecordingEntity,
    current: Boolean,
    playing: Boolean,
    enabled: Boolean,
    actions: RecordingsActions,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    BnListRow(
        headline = rec.title,
        supporting = "${formatRecordedAt(rec.startedAt)} · ${formatClock(rec.durationMs)}",
        icon = R.drawable.ms_graphic_eq,
        selectedIcon = if (playing) R.drawable.ms_pause_fill else R.drawable.ms_play_arrow_fill,
        selected = current,
        onClick = if (enabled) ({ actions.onPlay(rec) }) else null,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current) {
                    Box(Modifier.padding(end = 4.dp).size(8.dp).background(MaterialTheme.colorScheme.tertiary, CircleShape))
                }
                Box {
                    BnIconButton(R.drawable.ms_more_vert, stringResource(R.string.audio_more_options), { menu = true })
                    LibraryMenu(expanded = menu, onDismiss = { menu = false }) {
                        LibraryMenuItem(stringResource(R.string.action_rename), R.drawable.ms_edit, {
                            menu = false
                            onRename()
                        })
                        LibraryMenuItem(stringResource(R.string.action_share), R.drawable.ms_ios_share, {
                            menu = false
                            actions.onShare(rec)
                        })
                        LibraryMenuItem(stringResource(R.string.action_delete), R.drawable.ms_delete, {
                            menu = false
                            onDelete()
                        }, destructive = true)
                    }
                }
            }
        },
    )
}

@Composable
private fun RenameDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) = BnTextInputDialog(
    title = stringResource(R.string.audio_rename_title),
    initial = initial,
    confirmLabel = stringResource(R.string.action_save),
    onDismiss = onDismiss,
    onConfirm = onConfirm,
    placeholder = stringResource(R.string.audio_title_label),
)

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun hasMicPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun shareRecording(context: Context, file: java.io.File, title: String, chooserTitle: String) {
    val uri = runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", file) }.getOrNull() ?: return
    val send = Intent(Intent.ACTION_SEND).apply {
        type = if (AdtsAudio.isAdts(file)) "audio/aac" else "audio/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(chooser) }
}
