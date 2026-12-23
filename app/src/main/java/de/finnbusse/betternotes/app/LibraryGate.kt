package de.finnbusse.betternotes.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.DelayedLoading
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import kotlinx.coroutines.launch

/**
 * Shows [content] once the library may be opened ([AppContainer.libraryState]): at once, except
 * at a start after an interrupted restore. When the notes cannot be put back, it says so and
 * offers to try again; nothing can be written into the wrong library meanwhile.
 */
@Composable
fun LibraryGate(container: AppContainer, content: @Composable () -> Unit) {
    val state by container.libraryState.collectAsStateWithLifecycle()
    when (state) {
        LibraryState.READY -> content()
        LibraryState.RECOVERING -> DelayedLoading(Modifier.fillMaxSize())
        LibraryState.BLOCKED -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(
                icon = R.drawable.ms_history,
                title = stringResource(R.string.safety_library_closed_title),
                message = stringResource(R.string.safety_library_closed),
            ) {
                Button(
                    onClick = {
                        container.libraryState.value = LibraryState.RECOVERING
                        container.scope.launch { BackupManager(container).recoverInterruptedRestore() }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.settings_server_restore_retry)) }
            }
        }
    }
}
