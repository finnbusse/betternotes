package de.finnbusse.betternotes.feature.editor.chrome

import de.finnbusse.betternotes.core.ui.LeavingSheetLetsTouchesThrough
import de.finnbusse.betternotes.core.ui.LocalSheetLeave
import de.finnbusse.betternotes.core.ui.SheetHandle
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.core.ui.components.BnConfirmDialog
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnTextInputDialog
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.serifCentred
import de.finnbusse.betternotes.core.ui.heldSheet
import de.finnbusse.betternotes.core.ui.intoHandleFoot
import de.finnbusse.betternotes.core.ui.rememberLeavingSheetState
import de.finnbusse.betternotes.core.ui.theme.BnTheme

/**
 * The editor's bottom sheet: neutral pane fill, 28dp top corners, always fully expanded. In a
 * [SheetHost] it slides out by itself. When there is more or less in it its height [glides];
 * content that brings a movement for that itself says no.
 */
@Composable
internal fun EditorSheet(onDismiss: () -> Unit, glides: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val leave = LocalSheetLeave.current
    ModalBottomSheet(
        // Material says so once the sheet is gone; in a host it was closed when it started to go.
        onDismissRequest = { if (leave?.leaving != true) onDismiss() },
        modifier = Modifier.heldSheet(),
        sheetState = rememberLeavingSheetState(onLeave = onDismiss),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = BnTheme.pane,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { SheetHandle() },
    ) {
        LeavingSheetLetsTouchesThrough()
        Column(Modifier.intoHandleFoot().then(if (glides) Modifier.animateContentSize(MaterialTheme.motionScheme.slowEffectsSpec()) else Modifier), content = content)
    }
}

/** Below a [SheetHeader] in an [EditorSheet]: title and content then stand where they do in a `LibrarySheet`. */
internal val SheetHeaderFoot = 10.dp

/**
 * Serif headline of a sheet (the one serif line of the view) with optional actions at the end and
 * the way [onBack] to the level above it. What follows starts under the title, at 24dp, and ends with
 * the last of the actions, 24dp before the other edge. Outside a sheet, or over something that brings
 * room of its own, the [foot] is another one.
 */
@Composable
internal fun SheetHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    foot: Dp = SheetHeaderFoot,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.padding(bottom = foot).fillMaxWidth().heightIn(min = 48.dp).padding(start = if (onBack != null) 8.dp else 24.dp, end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onBack != null) BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), onBack, Modifier.padding(end = 4.dp))
        Text(
            title,
            style = BnTheme.type.headlineSerif,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // Beside a page there is less room than in a sheet: a title gets smaller before it is cut.
            autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = BnTheme.type.headlineSerif.fontSize),
            modifier = Modifier.weight(1f).serifCentred(BnTheme.type.headlineSerif.fontSize),
        )
        actions()
    }
}

/** The single main action of a sheet or dialog: an ink-filled button with the expressive press morph. */
@Composable
internal fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick = onClick, shapes = ButtonDefaults.shapes(), modifier = modifier, enabled = enabled) {
        Text(text, maxLines = 1)
    }
}

/** Short text input for the document title. */
@Composable
internal fun RenameDialog(current: String, onDismiss: () -> Unit, onRename: (String) -> Unit) = BnTextInputDialog(
    title = stringResource(R.string.editor_rename_title),
    initial = current,
    confirmLabel = stringResource(R.string.action_save),
    onDismiss = onDismiss,
    onConfirm = onRename,
    placeholder = stringResource(R.string.editor_rename_hint),
)

/** Confirmation for destructive actions; the confirm button is the only use of the error colour. */
@Composable
internal fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) = BnConfirmDialog(title, message, confirmLabel, onDismiss, onConfirm, destructive = true)
