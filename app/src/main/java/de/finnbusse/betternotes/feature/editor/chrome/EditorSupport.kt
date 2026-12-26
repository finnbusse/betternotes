package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.material3.ButtonDefaults
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Schemes a link tapped on the page may open. Everything else (intent:, file:, content:, …) is refused. */
private val SafeSchemes = setOf("http", "https", "mailto", "tel")

/** An `ACTION_VIEW` intent for [uri] when it is a plain web, mail or phone link, else null. */
internal fun safeViewIntent(uri: String): Intent? {
    val scheme = safeScheme(uri) ?: return null
    val parsed = Uri.parse(uri.trim())
    if (parsed.scheme?.lowercase() != scheme) return null
    return Intent(Intent.ACTION_VIEW, parsed)
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** The lower-cased scheme of [uri] when it may be opened, else null. Pure, for tests. */
internal fun safeScheme(uri: String): String? {
    val trimmed = uri.trim()
    val end = trimmed.indexOf(':')
    if (end <= 0) return null
    val scheme = trimmed.substring(0, end).lowercase()
    return scheme.takeIf { it in SafeSchemes && trimmed.length > end + 1 }
}

/** Opens a link from the page; false when it was refused or no app can handle it. */
internal fun openLink(context: Context, uri: String): Boolean {
    val intent = safeViewIntent(uri) ?: return false
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** Writes [bitmap] into the shareable exports directory and opens the system share sheet. */
internal suspend fun shareBitmap(context: Context, files: DocumentFiles, bitmap: Bitmap): Boolean {
    val file = withContext(Dispatchers.IO) {
        runCatching {
            File(files.exportsDir, "selection_${System.currentTimeMillis()}.png").also { target ->
                target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }.getOrNull()
    } ?: return false
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** What a hardware-keyboard shortcut does in the editor. */
internal enum class EditorShortcut { UNDO, REDO, COPY, CUT, PASTE, DELETE, SELECT_ALL, DUPLICATE, FIND, ESCAPE }

/**
 * Maps a key press to an editor action. While a text box is being edited only Escape is taken;
 * everything else belongs to the text field.
 */
internal fun shortcutFor(key: Key, ctrl: Boolean, shift: Boolean, textEditing: Boolean): EditorShortcut? {
    if (key == Key.Escape) return EditorShortcut.ESCAPE
    if (textEditing) return null
    if (!ctrl) return if (key == Key.Delete || key == Key.Backspace) EditorShortcut.DELETE else null
    return when (key) {
        Key.Z -> if (shift) EditorShortcut.REDO else EditorShortcut.UNDO
        Key.Y -> EditorShortcut.REDO
        Key.C -> EditorShortcut.COPY
        Key.X -> EditorShortcut.CUT
        Key.V -> EditorShortcut.PASTE
        Key.A -> EditorShortcut.SELECT_ALL
        Key.D -> EditorShortcut.DUPLICATE
        Key.F -> EditorShortcut.FIND
        else -> null
    }
}

/** A short, self-dismissing note in a floating pill (stylus hint, running background work). */
@Composable
internal fun NoticePill(
    text: String,
    modifier: Modifier = Modifier,
    icon: Int? = null,
    busy: Boolean = false,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    BnFloatingSurface(modifier) {
        Row(
            Modifier.height(ChromeDefaults.PillHeight).padding(start = 20.dp, end = if (actionLabel != null) 8.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                if (LocalInspectionMode.current) {
                    // Previews and screenshot renderers must not wait for an endless animation.
                    LoadingIndicator(progress = { 0.35f }, modifier = Modifier.size(28.dp), color = MaterialTheme.colorScheme.onSurface)
                } else {
                    LoadingIndicator(Modifier.size(28.dp), color = MaterialTheme.colorScheme.onSurface)
                }
                Spacer(Modifier.width(12.dp))
            } else if (icon != null) {
                BnIcon(icon, null, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, modifier = Modifier.widthIn(max = 420.dp).weight(1f, fill = false))
            if (actionLabel != null) {
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onAction, shapes = ButtonDefaults.shapes()) { Text(actionLabel) }
            }
        }
    }
}

/**
 * Offers the one-time download of the handwriting model needed for "convert to text" and shows
 * its progress. [onReady] fires as soon as the model is usable.
 */
@Composable
internal fun HandwritingModelDialog(
    status: HwrModelStatus,
    onDownload: () -> Unit,
    onReady: () -> Unit,
    onDismiss: () -> Unit,
) {
    val currentOnReady by rememberUpdatedState(onReady)
    LaunchedEffect(status) { if (status == HwrModelStatus.READY) currentOnReady() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_hwr_title), style = BnTheme.type.headlineSerif) },
        text = {
            Column {
                Text(
                    stringResource(if (status == HwrModelStatus.FAILED) R.string.editor_hwr_failed else R.string.editor_hwr_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (status == HwrModelStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (status == HwrModelStatus.DOWNLOADING) {
                    Spacer(Modifier.height(20.dp))
                    Text(stringResource(R.string.editor_hwr_downloading), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (status != HwrModelStatus.DOWNLOADING) {
                PrimaryButton(stringResource(if (status == HwrModelStatus.FAILED) R.string.editor_export_retry else R.string.editor_hwr_download), onDownload)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) } },
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.pane,
        tonalElevation = 0.dp,
    )
}
