package de.finnbusse.betternotes.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.BackupManifest
import de.finnbusse.betternotes.feature.settings.backup.ConnectionResult
import de.finnbusse.betternotes.feature.settings.backup.IServ
import de.finnbusse.betternotes.feature.settings.backup.RemoteBackup
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteVersion
import de.finnbusse.betternotes.feature.settings.backup.ReplacedPlan
import de.finnbusse.betternotes.feature.settings.backup.RestoreGaps
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.ServerBackupStatus
import de.finnbusse.betternotes.feature.settings.backup.ServerConfig
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Test connection" / "Save" in the account form. */
sealed interface ConnectionTestState {
    data object Idle : ConnectionTestState
    data object Testing : ConnectionTestState
    data class Result(val problem: ServerProblem?) : ConnectionTestState
}

/** Restore from the server: list, confirmation, progress, outcome. */
sealed interface ServerRestoreState {
    data object Loading : ServerRestoreState
    data class Failed(val problem: ServerProblem) : ServerRestoreState
    data class Ready(val remote: RemoteBackup) : ServerRestoreState

    /** [replaced]: what happens to the library that is here now. */
    data class Confirm(val remote: RemoteBackup, val replaced: ReplacedPlan = ReplacedPlan.KEPT) : ServerRestoreState
    data class Restoring(val progress: Float, val cancellable: Boolean) : ServerRestoreState
    data class Restored(val manifest: BackupManifest, val gaps: RestoreGaps = RestoreGaps()) : ServerRestoreState
    data class RestoreFailed(val problem: ServerProblem, val remote: RemoteBackup) : ServerRestoreState

    /** A notebook was chosen: one of its versions comes back as a copy. */
    data class PickVersion(val remote: RemoteBackup, val document: RemoteDocument) : ServerRestoreState
    data class CopyRunning(val remote: RemoteBackup) : ServerRestoreState
    data class CopyDone(val remote: RemoteBackup, val title: String) : ServerRestoreState
    data class CopyFailed(val remote: RemoteBackup, val problem: ServerProblem) : ServerRestoreState
}

/**
 * What [shown] says while the whole library comes back. Two things happen elsewhere or later than
 * one thinks: the thread that puts the library together reports once more although the user has
 * cancelled, and before the library is replaced there may be a wait without any progress. So a
 * [job] that was cancelled shows nothing any more, and cancelling is over in the moment the
 * library is about to be replaced.
 */
internal class RestoreSteps<S>(private val job: Job, private val shown: MutableStateFlow<S>, private val asState: (ServerRestoreState.Restoring) -> S) {
    private var cancellable = true
    private var reached = 0f

    fun progress(progress: Float) {
        reached = progress
        val next = asState(ServerRestoreState.Restoring(progress, cancellable))
        shown.update { if (job.isActive) next else it }
    }

    /** Called on the main thread, as cancelling is: one of the two comes first. */
    fun swapping() {
        cancellable = false
        progress(reached)
    }
}

/** The server backup's sheet: settings, account form and restore. */
class ServerBackupViewModel(private val app: AppContainer, private val server: ServerBackup = app.serverBackup) : ViewModel() {
    val status: StateFlow<ServerBackupStatus> = server.status

    private val _test = MutableStateFlow<ConnectionTestState>(ConnectionTestState.Idle)
    val test: StateFlow<ConnectionTestState> = _test.asStateFlow()

    private val _restore = MutableStateFlow<ServerRestoreState>(ServerRestoreState.Loading)
    val restore: StateFlow<ServerRestoreState> = _restore.asStateFlow()
    private var restoreJob: Job? = null

    /**
     * What the user decides is written to disk, behind a lock a running sync may hold: off the
     * main thread, one after the other, and to its end also when the settings are left meanwhile.
     */
    private val storage = Dispatchers.IO.limitedParallelism(1)
    private fun store(change: () -> Unit) {
        app.scope.launch(storage) { change() }
    }

    fun setEnabled(enabled: Boolean) = store { server.setEnabled(enabled) }
    fun setWifiOnly(wifiOnly: Boolean) = store { server.setWifiOnly(wifiOnly) }
    fun backUpNow() = store { server.backUpNow() }
    fun signOut() = store { server.signOut() }

    /** Answers what the server backup asks: take over the folder, rebuild its index, or confirm missing notebooks. */
    fun resolve() {
        val status = server.status.value
        when (status.problem) {
            ServerProblem.OTHER_DEVICE -> viewModelScope.launch {
                if (server.takeOver() == null) backUpNow()
            }
            ServerProblem.INDEX_LOST -> store {
                server.rebuildIndex()
                server.backUpNow()
            }
            null -> if (status.missing > 0) store {
                server.confirmMissing()
                server.backUpNow()
            }
            else -> Unit
        }
    }

    fun resetTest() {
        _test.value = ConnectionTestState.Idle
    }

    /**
     * Tests the account and, with [save], stores it when the server answered (or is only
     * unreachable right now). [onSaved] runs after storing.
     */
    fun testAccount(form: AccountForm, save: Boolean, onSaved: () -> Unit = {}) {
        if (_test.value == ConnectionTestState.Testing) return
        _test.value = ConnectionTestState.Testing
        viewModelScope.launch {
            val password = form.password.takeIf { it.isNotEmpty() }
            val result: ConnectionResult = server.testConnection(
                address = form.address,
                user = form.user,
                password = password,
                folder = form.effectiveFolder,
                iservDomain = form.domain.takeIf { form.iserv },
            )
            _test.value = ConnectionTestState.Result(result.problem)
            if (save && (result.problem == null || result.problem.transient)) {
                val address = if (form.iserv) result.address else form.address
                withContext(storage) { server.saveAccount(address, form.user, form.effectiveFolder, password) }
                _test.value = ConnectionTestState.Idle
                onSaved()
            }
        }
    }

    fun loadRemote() {
        _restore.value = ServerRestoreState.Loading
        viewModelScope.launch {
            val result = server.loadRemote()
            _restore.value = result.fold({ ServerRestoreState.Ready(it) }, { ServerRestoreState.Failed(server.problemOf(it)) })
        }
    }

    fun confirmRestore(remote: RemoteBackup) {
        viewModelScope.launch { _restore.value = ServerRestoreState.Confirm(remote, BackupManager(app).planForReplaced(remote.index.size)) }
    }

    fun backToList(remote: RemoteBackup) {
        _restore.value = ServerRestoreState.Ready(remote)
    }

    fun restoreAll(remote: RemoteBackup, replaced: ReplacedPlan) {
        _restore.value = ServerRestoreState.Restoring(0f, cancellable = true)
        restoreJob = viewModelScope.launch {
            val steps = RestoreSteps(coroutineContext.job, _restore) { it }
            var gaps = RestoreGaps()
            val problem = server.restoreAll(
                remote,
                onProgress = steps::progress,
                onSwapping = steps::swapping,
                onGaps = { gaps = it },
                keepReplaced = replaced != ReplacedPlan.NO_ROOM,
            )
            _restore.value = if (problem == null) {
                ServerRestoreState.Restored(BackupManifest(createdAt = remote.index.createdAt, documents = remote.index.liveDocuments.size), gaps)
            } else {
                ServerRestoreState.RestoreFailed(problem, remote)
            }
        }
    }

    /** Stops a restore that is still downloading; the library stays as it is. */
    fun cancelRestore(remote: RemoteBackup?) {
        val state = _restore.value
        if (state is ServerRestoreState.Restoring && !state.cancellable) return
        restoreJob?.cancel()
        restoreJob = null
        if (remote != null) _restore.value = ServerRestoreState.Ready(remote) else loadRemote()
    }

    fun pickVersion(remote: RemoteBackup, document: RemoteDocument) {
        _restore.value = ServerRestoreState.PickVersion(remote, document)
    }

    fun restoreCopy(remote: RemoteBackup, document: RemoteDocument, version: RemoteVersion) {
        _restore.value = ServerRestoreState.CopyRunning(remote)
        viewModelScope.launch {
            val result = server.restoreCopy(version)
            _restore.value = result.fold(
                { ServerRestoreState.CopyDone(remote, document.title) },
                { ServerRestoreState.CopyFailed(remote, server.problemOf(it)) },
            )
        }
    }

    companion object {
        fun factory(app: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { ServerBackupViewModel(app) }
        }
    }
}

/** What the account form holds. */
data class AccountForm(
    val iserv: Boolean = true,
    val domain: String = "",
    val address: String = "",
    val user: String = "",
    val password: String = "",
    val folder: String = ServerConfig.DEFAULT_FOLDER,
) {
    /** IServ keeps the user's own files in "Files". */
    val effectiveFolder: String get() = if (iserv) "${IServ.FILES}/${ServerConfig.DEFAULT_FOLDER}" else folder

    val complete: Boolean get() = user.isNotBlank() && (if (iserv) domain.isNotBlank() else address.isNotBlank())

    companion object {
        /** The form for a stored configuration (IServ when it lives in "Files/…"). */
        fun of(config: ServerConfig): AccountForm {
            if (!config.configured) return AccountForm()
            val iserv = config.folder.startsWith(IServ.FILES + "/")
            val host = config.address.removePrefix("https://").substringBefore('/')
            return AccountForm(
                iserv = iserv,
                domain = if (iserv) host.removePrefix("webdav.") else "",
                address = config.address,
                user = config.user,
                folder = config.folder,
            )
        }
    }
}
