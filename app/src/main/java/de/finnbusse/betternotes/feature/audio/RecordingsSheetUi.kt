package de.finnbusse.betternotes.feature.audio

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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.style.TextOverflow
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
    val audioState by audio.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val startFailed = stringResource(R.string.audio_start_failed)
    val shareTitle = stringResource(R.string.audio_share_chooser)
    var dialog by remember { mutableStateOf<PermissionDialog?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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

    val actions = RecordingsActions(
        onNewRecording = { if (hasMicPermission(context)) startNow() else dialog = PermissionDialog.Rationale },
        onStopRecording = audio::stopRecording,
        onPlay = {
            audio.play(it.id, 0)
            onDismiss()
        },
        onRename = { rec, title -> scope.launch { audio.rename(rec.id, title) } },
        onShare = { rec -> shareRecording(context, container.files.audioFile(rec.docId, rec.fileName), rec.title, shareTitle) },
        onDelete = { rec -> scope.launch { audio.delete(rec.id) } },
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        RecordingsSheetContent(recordings, audioState, docId, actions)
        SnackbarHost(snackbar, Modifier.padding(horizontal = 16.dp))
    }

    when (dialog) {
        PermissionDialog.Rationale -> AlertDialog(
            onDismissRequest = { dialog = null },
            icon = { BnIcon(R.drawable.ms_mic_fill, null) },
            title = { Text(stringResource(R.string.audio_permission_title)) },
            text = { Text(stringResource(R.string.audio_permission_message)) },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    val wanted = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    permissionLauncher.launch(wanted.toTypedArray())
                }) { Text(stringResource(R.string.audio_permission_continue)) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
        PermissionDialog.Settings -> AlertDialog(
            onDismissRequest = { dialog = null },
            icon = { BnIcon(R.drawable.ms_mic, null) },
            title = { Text(stringResource(R.string.audio_permission_denied_title)) },
            text = { Text(stringResource(R.string.audio_permission_denied_message)) },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    openAppSettings(context)
                }) { Text(stringResource(R.string.audio_open_settings)) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.action_cancel)) } },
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
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.audio_recordings),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                NewRecordingButton(recordingHere != null, actions)
            }
            LazyColumn(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                itemsIndexed(recordings, key = { _, rec -> rec.id }) { index, rec ->
                    RecordingRow(
                        rec = rec,
                        index = index,
                        count = recordings.size,
                        current = rec.id == playingId,
                        actions = actions,
                        onRename = { renameTarget = rec },
                        onDelete = { deleteTarget = rec },
                    )
                }
            }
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
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.audio_delete_title)) },
            text = { Text(stringResource(R.string.audio_delete_message, rec.title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        actions.onDelete(rec)
                        deleteTarget = null
                    },
                ) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.action_cancel)) } },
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
    index: Int,
    count: Int,
    current: Boolean,
    actions: RecordingsActions,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    SegmentedListItem(
        selected = current,
        onClick = { actions.onPlay(rec) },
        shapes = ListItemDefaults.segmentedShapes(index, count),
        leadingContent = {
            Surface(
                shape = CircleShape,
                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                contentColor = if (current) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    BnIcon(
                        if (current) R.drawable.ms_play_arrow_fill else R.drawable.ms_graphic_eq,
                        null,
                        Modifier.size(24.dp),
                    )
                }
            }
        },
        supportingContent = {
            Text(
                "${formatRecordedAt(rec.startedAt)} · ${formatClock(rec.durationMs)}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Box {
                BarTooltip(stringResource(R.string.audio_more_options)) {
                    IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) {
                        BnIcon(R.drawable.ms_more_vert, stringResource(R.string.audio_more_options), Modifier.size(24.dp))
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_rename)) },
                        leadingIcon = { BnIcon(R.drawable.ms_edit, null, Modifier.size(20.dp)) },
                        onClick = {
                            menu = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_share)) },
                        leadingIcon = { BnIcon(R.drawable.ms_share, null, Modifier.size(20.dp)) },
                        onClick = {
                            menu = false
                            actions.onShare(rec)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_delete)) },
                        leadingIcon = { BnIcon(R.drawable.ms_delete, null, Modifier.size(20.dp)) },
                        onClick = {
                            menu = false
                            onDelete()
                        },
                    )
                }
            }
        },
    ) {
        Text(rec.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RenameDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.audio_rename_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.audio_title_label)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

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
        type = "audio/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(chooser) }
}
