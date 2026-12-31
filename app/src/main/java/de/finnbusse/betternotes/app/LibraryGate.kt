package de.finnbusse.betternotes.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnPane
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import kotlinx.coroutines.launch

/**
 * Shows [content] once the library may be opened ([AppContainer.libraryState]): at once, except
 * at a start after an interrupted restore. When the notes cannot be put back, it says so and
 * offers to try again; nothing can be written into the wrong library meanwhile.
 *
 * By then the settings have been read, too: everything lies where it was left from its first frame on.
 */
@Composable
fun LibraryGate(container: AppContainer, content: @Composable () -> Unit) {
    val state by container.libraryState.collectAsStateWithLifecycle()
    val knowsSettings by container.settings.isRead.collectAsStateWithLifecycle()
    if (state == LibraryState.READY && knowsSettings) {
        content()
        return
    }
    if (state != LibraryState.BLOCKED) {
        LoadingPane()
        return
    }
    GatePane {
        // Scrolls when large type does not fit: the button is the only way on.
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
            EmptyState(
                icon = R.drawable.ms_history,
                title = stringResource(R.string.safety_library_closed_title),
                message = stringResource(R.string.safety_library_closed),
                titleStyle = BnTheme.type.headlineSerif,
            ) {
                Button(
                    onClick = container::recoverLibrary,
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.settings_server_restore_retry)) }
            }
        }
    }
}

/** What is there as long as it is not known what comes: nothing at first, and after a moment that it takes a while. */
@Composable
internal fun LoadingPane() = GatePane { DelayedLoading(Modifier.fillMaxSize()) }

/** The same pane as that of the library that comes after it. */
@Composable
private fun GatePane(content: @Composable () -> Unit) = BnPane(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) { content() }

/** Tries again to put the notes back after a restore that was interrupted. */
internal fun AppContainer.recoverLibrary() {
    libraryState.value = LibraryState.RECOVERING
    scope.launch { BackupManager(this@recoverLibrary).recoverInterruptedRestore() }
}
