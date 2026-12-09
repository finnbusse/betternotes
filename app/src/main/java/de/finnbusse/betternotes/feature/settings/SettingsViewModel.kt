package de.finnbusse.betternotes.feature.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.feature.handwriting.HwrLanguage
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.BackupManifest
import de.finnbusse.betternotes.feature.settings.backup.RestoreFailure
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Where a backup export or restore currently stands. */
sealed interface BackupState {
    data object Idle : BackupState
    data class Exporting(val progress: Float) : BackupState
    /** [allSaved] = false: some changes could not be saved first; their pages are in the backup as last saved. */
    data class Exported(val allSaved: Boolean = true) : BackupState
    data object ExportFailed : BackupState

    /** A backup file was chosen; waiting for the user to confirm replacing the library. */
    data class Confirm(val uri: Uri, val manifest: BackupManifest) : BackupState
    data class Restoring(val progress: Float) : BackupState
    data class Restored(val manifest: BackupManifest) : BackupState
    data class RestoreFailed(val reason: RestoreFailure) : BackupState
}

/** Settings bound to `SettingsRepository`, plus handwriting model control and backup. */
class SettingsViewModel(private val app: AppContainer) : ViewModel() {
    private val backupManager = BackupManager(app)

    val settings: StateFlow<AppSettings> = app.settings.settings
    val modelStatus: StateFlow<HwrModelStatus> = app.handwriting.status
    val languages: List<HwrLanguage> get() = app.handwriting.languages

    private val _storage = MutableStateFlow<Long?>(null)

    /** Bytes used by the library, or null until measured. */
    val storage: StateFlow<Long?> = _storage.asStateFlow()

    /** Automatic backups: folder, switch and the outcome of the last run. */
    val autoBackup: StateFlow<AutoBackupState> = app.autoBackup.state

    fun setAutoBackupEnabled(enabled: Boolean) = app.autoBackup.setEnabled(enabled)

    fun holdOffAutoBackup(held: Boolean) = app.autoBackup.holdOff(held)

    fun setAutoBackupFolder(treeUri: Uri) {
        viewModelScope.launch { app.autoBackup.setFolder(treeUri) }
    }

    private val _backup = MutableStateFlow<BackupState>(BackupState.Idle)
    val backup: StateFlow<BackupState> = _backup.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        app.handwriting.refreshStatus()
        viewModelScope.launch { _storage.value = runCatching { backupManager.storageUsed() }.getOrNull() }
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { app.settings.update(transform) }
    }

    fun downloadModel() = app.handwriting.downloadModel()

    fun deleteModel() {
        viewModelScope.launch { app.handwriting.deleteModel() }
    }

    fun suggestedBackupName(): String = backupManager.suggestedFileName()

    fun exportBackup(destination: Uri) {
        if (_backup.value is BackupState.Exporting || _backup.value is BackupState.Restoring) return
        _backup.value = BackupState.Exporting(0f)
        viewModelScope.launch {
            val allSaved = backupManager.export(destination) { _backup.value = BackupState.Exporting(it) }
            _backup.value = if (allSaved != null) BackupState.Exported(allSaved) else BackupState.ExportFailed
        }
    }

    /** Looks at a chosen file and asks for confirmation, or reports that it is no backup. */
    fun inspectBackup(source: Uri) {
        viewModelScope.launch {
            val manifest = backupManager.inspect(source)
            _backup.value = if (manifest != null) BackupState.Confirm(source, manifest) else BackupState.RestoreFailed(RestoreFailure.NOT_A_BACKUP)
        }
    }

    fun restoreBackup(source: Uri) {
        _backup.value = BackupState.Restoring(0f)
        viewModelScope.launch {
            val result = backupManager.restore(source) { _backup.value = BackupState.Restoring(it) }
            _backup.value = when (result) {
                is RestoreResult.Success -> BackupState.Restored(result.manifest)
                is RestoreResult.Failed -> BackupState.RestoreFailed(result.reason)
            }
            refresh()
        }
    }

    fun dismissBackup() {
        _backup.value = BackupState.Idle
    }

    companion object {
        fun factory(app: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(app) }
        }
    }
}
