package de.finnbusse.betternotes.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.feature.library.components.ConfirmDialog
import de.finnbusse.betternotes.feature.library.components.LibrarySheet
import de.finnbusse.betternotes.feature.library.components.sheetScroll
import de.finnbusse.betternotes.feature.settings.backup.ReplacedLibrary
import de.finnbusse.betternotes.feature.settings.backup.ReplacedPlan

/** What the user confirms before a restore, wherever it comes from: what replaces the library, and whether that can be taken back. */
@Composable
internal fun restoreConfirmText(date: String, notebooks: Int, replaced: ReplacedPlan): String = listOfNotNull(
    stringResource(R.string.settings_restore_confirm_text, date, withNotebooks(notebooks)),
    when (replaced) {
        ReplacedPlan.KEPT -> stringResource(R.string.copy_replaced_kept)
        ReplacedPlan.NO_ROOM -> stringResource(R.string.copy_replaced_not_kept)
        ReplacedPlan.NOTHING -> null
    },
).joinToString("\n\n")

/** How many notebooks it has; the size when that is not known any more. */
@Composable
private fun contents(library: ReplacedLibrary) =
    if (library.notebooks > 0) pluralStringResource(R.plurals.copy_notebooks, library.notebooks, library.notebooks)
    else dataSize(LocalContext.current, library.bytes)

/** Settings › Backup & data, below "Restore backup": only there while a replaced library is kept. */
@Composable
internal fun ReplacedLibraryRow(libraries: List<ReplacedLibrary>, onClick: () -> Unit) {
    val latest = libraries.firstOrNull() ?: return
    BnListRow(
        headline = stringResource(R.string.copy_replaced),
        supporting = stringResource(R.string.copy_replaced_row, dateTime(latest.replacedAt), contents(latest)),
        icon = R.drawable.ms_undo,
        onClick = onClick,
    )
}

/** The libraries that restores replaced: tap one to have it again. */
@Composable
internal fun ReplacedLibrarySheet(
    libraries: List<ReplacedLibrary>,
    onRestore: (ReplacedLibrary) -> Unit,
    onDelete: (ReplacedLibrary) -> Unit,
    onDismiss: () -> Unit,
) {
    var restoring by remember { mutableStateOf<ReplacedLibrary?>(null) }
    var deleting by remember { mutableStateOf<ReplacedLibrary?>(null) }
    LibrarySheet(stringResource(R.string.copy_replaced), onDismiss) {
        Column(Modifier.weight(1f, fill = false).sheetScroll()) {
            ReplacedLibraryList(libraries, onRestore = { restoring = it }, onDelete = { deleting = it })
        }
        MainAction(R.string.action_done, onClick = onDismiss)
    }
    restoring?.let { library ->
        ConfirmDialog(
            title = stringResource(R.string.copy_replaced_confirm_title),
            message = stringResource(
                R.string.copy_replaced_confirm_text,
                dateTime(library.replacedAt),
                contents(library),
            ),
            confirmLabel = stringResource(R.string.copy_replaced_confirm),
            onDismiss = { restoring = null },
            onConfirm = {
                restoring = null
                onRestore(library)
            },
            destructive = false,
        )
    }
    deleting?.let { library ->
        ConfirmDialog(
            title = stringResource(R.string.copy_replaced_delete_title),
            message = stringResource(
                R.string.copy_replaced_delete_text,
                dateTime(library.replacedAt),
                dataSize(LocalContext.current, library.bytes),
            ),
            confirmLabel = stringResource(R.string.action_delete),
            onDismiss = { deleting = null },
            onConfirm = {
                deleting = null
                onDelete(library)
            },
        )
    }
}

@Composable
internal fun ReplacedLibraryList(libraries: List<ReplacedLibrary>, onRestore: (ReplacedLibrary) -> Unit, onDelete: (ReplacedLibrary) -> Unit) {
    val context = LocalContext.current
    Explainer(R.string.copy_replaced_text)
    BnListGroup {
        libraries.forEach { library ->
            BnListRow(
                headline = stringResource(R.string.copy_replaced_before, dateTime(library.replacedAt)),
                supporting = if (library.notebooks > 0) stringResource(R.string.copy_summary, contents(library), dataSize(context, library.bytes)) else contents(library),
                icon = R.drawable.ms_history,
                onClick = { onRestore(library) },
                trailing = { BnIconButton(R.drawable.ms_delete, stringResource(R.string.copy_replaced_delete), onClick = { onDelete(library) }) },
            )
        }
    }
}
