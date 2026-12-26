package de.finnbusse.betternotes.feature.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.BackupManifest
import de.finnbusse.betternotes.feature.settings.backup.FoundCopy
import de.finnbusse.betternotes.feature.settings.backup.ReadableFolder
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteVersion
import de.finnbusse.betternotes.feature.settings.backup.ReplacedPlan
import de.finnbusse.betternotes.feature.settings.backup.RestoreGaps
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyStatus
import de.finnbusse.betternotes.feature.settings.backup.TreeFolder
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Which copies the user wants to see. */
internal enum class CopyOrigin {
    /** The one this installation keeps. */
    OWN,

    /** Those of installations before it. */
    EARLIER,

    /** All of them: the library is empty, and its notebooks may be in any. */
    ANY,
}

/** One copy that was found. [deletable]: it is an earlier one, and the app may delete it. */
internal class CopyChoice(val copy: FoundCopy, val deletable: Boolean)

/** Bringing notebooks back from a copy: looking for one, choosing it, and what happens with it. */
internal sealed interface CopyRestoreState {
    data object Looking : CopyRestoreState

    /** There is none that the app can see. [picked]: in the folder the user chose; [unreadable]: it cannot be read. */
    data class Nothing(val picked: Boolean = false, val unreadable: Boolean = false) : CopyRestoreState

    /** Several to choose from, the latest first. */
    data class Choose(val copies: List<CopyChoice>) : CopyRestoreState

    /** [state] goes on as with a backup on a server. */
    data class Open(val choice: CopyChoice, val state: ServerRestoreState, val deleteFailed: Boolean = false) : CopyRestoreState
}

/** The copy in the tablet's shared storage: its switch and state, and the way back. */
internal class TabletCopyViewModel(private val app: AppContainer, private val copies: TabletCopy = app.tabletCopy) : ViewModel() {
    val status: StateFlow<TabletCopyStatus> = copies.status

    private val _restore = MutableStateFlow<CopyRestoreState>(CopyRestoreState.Looking)
    val restore: StateFlow<CopyRestoreState> = _restore.asStateFlow()
    private var restoreJob: Job? = null

    /** What the user decides is written also when the settings are left meanwhile. */
    fun setEnabled(enabled: Boolean) {
        app.scope.launch { copies.setEnabled(enabled) }
    }

    fun confirmMissing() {
        app.scope.launch { copies.confirmMissing() }
    }

    fun refresh() {
        viewModelScope.launch { copies.refresh() }
    }

    // ------------------------------------------------------------------- looking

    /** Looks for the copies of [origin] that the app can see without asking. */
    fun look(origin: CopyOrigin) {
        // The sheet is back after the tablet was turned; what it started goes on.
        if (restoreJob?.isActive == true) return
        _restore.value = CopyRestoreState.Looking
        viewModelScope.launch {
            val own = if (origin == CopyOrigin.EARLIER) null else copies.ownCopy()
            val earlier = if (origin == CopyOrigin.OWN) emptyList() else copies.earlierCopies()
            show(listOfNotNull(own?.let { CopyChoice(it, deletable = false) }) + earlier.map { CopyChoice(it, deletable = true) }, CopyRestoreState.Nothing())
        }
    }

    /** The user chose a folder with the system's picker. */
    fun lookIn(treeUri: Uri) = lookIn(TreeFolder(app.context, treeUri))

    internal fun lookIn(folder: ReadableFolder) {
        _restore.value = CopyRestoreState.Looking
        viewModelScope.launch {
            val found = copies.copiesBelow(folder)
            show(found.orEmpty().map { CopyChoice(it, deletable = false) }, CopyRestoreState.Nothing(picked = true, unreadable = found == null))
        }
    }

    private fun show(found: List<CopyChoice>, none: CopyRestoreState) {
        val useful = found.filter { it.copy.index.documents.isNotEmpty() }.sortedByDescending { it.copy.writtenAt }
        _restore.value = when (useful.size) {
            0 -> none
            1 -> opened(useful.single())
            else -> CopyRestoreState.Choose(useful)
        }
    }

    private fun opened(choice: CopyChoice) = CopyRestoreState.Open(choice, ServerRestoreState.Ready(choice.copy.backup))

    fun open(choice: CopyChoice) {
        _restore.value = opened(choice)
    }

    // ----------------------------------------------------------------- restoring

    private fun set(choice: CopyChoice, state: ServerRestoreState) {
        _restore.value = CopyRestoreState.Open(choice, state)
    }

    fun confirmRestore(choice: CopyChoice) {
        viewModelScope.launch { set(choice, ServerRestoreState.Confirm(choice.copy.backup, BackupManager(app).planForReplaced(choice.copy.index.size))) }
    }

    fun restoreAll(choice: CopyChoice, replaced: ReplacedPlan) {
        set(choice, ServerRestoreState.Restoring(0f, cancellable = true))
        restoreJob = viewModelScope.launch {
            val steps = RestoreSteps(coroutineContext.job, _restore) { CopyRestoreState.Open(choice, it) }
            var gaps = RestoreGaps()
            val problem = copies.restoreAll(
                choice.copy,
                onProgress = steps::progress,
                onSwapping = steps::swapping,
                onGaps = { gaps = it },
                keepReplaced = replaced != ReplacedPlan.NO_ROOM,
            )
            val index = choice.copy.index
            set(
                choice,
                if (problem == null) {
                    ServerRestoreState.Restored(BackupManifest(createdAt = index.createdAt, documents = index.liveDocuments.size), gaps)
                } else {
                    ServerRestoreState.RestoreFailed(problem, choice.copy.backup)
                },
            )
        }
    }

    /** Stops a restore that is still being put together; the library stays as it is. */
    fun cancelRestore(choice: CopyChoice) {
        val state = (_restore.value as? CopyRestoreState.Open)?.state
        if (state is ServerRestoreState.Restoring && !state.cancellable) return
        restoreJob?.cancel()
        restoreJob = null
        open(choice)
    }

    fun pickVersion(choice: CopyChoice, document: RemoteDocument) = set(choice, ServerRestoreState.PickVersion(choice.copy.backup, document))

    /** One notebook comes back next to those that are here. */
    fun restoreNotebook(choice: CopyChoice, document: RemoteDocument, version: RemoteVersion) {
        val backup = choice.copy.backup
        set(choice, ServerRestoreState.CopyRunning(backup))
        restoreJob = viewModelScope.launch {
            val result = copies.restoreNotebook(choice.copy, version)
            set(choice, result.fold({ ServerRestoreState.CopyDone(backup, document.title) }, { ServerRestoreState.CopyFailed(backup, copies.problemOf(it)) }))
        }
    }

    /** The user does not need an earlier copy any more. */
    fun deleteEarlier(choice: CopyChoice) {
        viewModelScope.launch {
            if (copies.deleteEarlier(choice.copy)) look(CopyOrigin.EARLIER) else _restore.value = opened(choice).copy(deleteFailed = true)
        }
    }

    companion object {
        fun factory(app: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { TabletCopyViewModel(app) }
        }
    }
}
