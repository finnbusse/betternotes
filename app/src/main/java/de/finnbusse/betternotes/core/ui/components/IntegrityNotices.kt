package de.finnbusse.betternotes.core.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.IntegrityEvent

/**
 * Shows the data layer's [IntegrityEvent]s (`AppContainer.integrity`) that [accepts] takes, one
 * at a time, as calm snackbars in [snackbar]. Each event is acknowledged once it was shown, so
 * an event reported before the screen existed (the start-up check) still appears, and nothing
 * appears twice.
 *
 * [onStartOver] adds "Start over" to the notice of a damaged page (`IntegrityEvent.PageDamaged`)
 * and is called when the user picks it.
 */
@Composable
fun IntegrityNotices(
    snackbar: SnackbarHostState,
    accepts: (IntegrityEvent) -> Boolean,
    onStartOver: (suspend (IntegrityEvent.PageDamaged) -> Unit)? = null,
) {
    val integrity = LocalAppContainer.current.integrity
    val pending by integrity.pending.collectAsState()
    val accept by rememberUpdatedState(accepts)
    val startOver by rememberUpdatedState(onStartOver)
    val resources = LocalContext.current.resources
    val next = pending.firstOrNull { accept(it) } ?: return
    LaunchedEffect(next) {
        val damaged = next as? IntegrityEvent.PageDamaged
        val action = when {
            damaged != null && startOver != null -> resources.getString(R.string.safety_action_start_over)
            next.important -> resources.getString(R.string.action_ok)
            else -> null
        }
        val result = snackbar.showSnackbar(
            message = resources.getString(next.messageRes),
            actionLabel = action,
            withDismissAction = damaged != null && action != null,
            duration = when {
                next is IntegrityEvent.DatabaseReplaced -> SnackbarDuration.Indefinite
                next.important -> SnackbarDuration.Long
                else -> SnackbarDuration.Short
            },
        )
        integrity.acknowledge(next)
        if (result == SnackbarResult.ActionPerformed && damaged != null) startOver?.invoke(damaged)
    }
}

/** Notices that ask for attention or an action; the others (a restored page, a recovered save) are only told. */
private val IntegrityEvent.important: Boolean
    get() = when (this) {
        is IntegrityEvent.PageRestored, is IntegrityEvent.SaveRecovered -> false
        else -> true
    }

/** True for events about one page of [docId]. */
fun IntegrityEvent.isAbout(docId: String): Boolean = when (this) {
    is IntegrityEvent.PageRestored -> this.docId == docId
    is IntegrityEvent.PageDamaged -> this.docId == docId
    is IntegrityEvent.PageFromNewerVersion -> this.docId == docId
    is IntegrityEvent.SaveFailing -> this.docId == docId
    is IntegrityEvent.SaveRecovered -> this.docId == docId
    is IntegrityEvent.PageChangesKept -> this.docId == docId
    is IntegrityEvent.MovedPageKeptBehind -> sourceDocId == docId || targetDocId == docId
    else -> false
}
