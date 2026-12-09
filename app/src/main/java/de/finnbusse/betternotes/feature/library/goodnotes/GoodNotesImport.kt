package de.finnbusse.betternotes.feature.library.goodnotes

import android.content.Intent
import android.net.Uri
import de.finnbusse.betternotes.app.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.WeakHashMap

/** State of the GoodNotes import, shared by the sheet and the library's progress row. */
sealed interface GoodNotesImportState {
    data object Idle : GoodNotesImportState

    data class Running(val progress: ImportProgress) : GoodNotesImportState

    /**
     * The run ended. [problem] is set when the export itself could not be read; [cancelled] when
     * the user stopped it ([summary] then covers what was done until then).
     */
    data class Finished(
        val summary: ImportSummary,
        val cancelled: Boolean = false,
        val problem: SourceProblem? = null,
    ) : GoodNotesImportState
}

/**
 * Runs GoodNotes imports in the application scope: leaving the screen or rotating does not stop
 * them. One import at a time; get the instance with [GoodNotesImport.of].
 */
class GoodNotesImport internal constructor(
    private val app: AppContainer,
    private val importer: GoodNotesImporter = GoodNotesImporter(app),
) {
    private val _state = MutableStateFlow<GoodNotesImportState>(GoodNotesImportState.Idle)
    val state: StateFlow<GoodNotesImportState> = _state.asStateFlow()

    private var job: Job? = null

    init {
        // A run the process did not live to finish may have left an unfinished document.
        job = app.scope.launch { runCatching { importer.recoverInterrupted() } }
    }

    /** Imports the "Export All" zip at [uri] (picked with `OpenDocument`). */
    fun importZip(uri: Uri) = start(uri) {
        ZipSource { app.context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open") }
    }

    /** Imports the export folder at [treeUri] (picked with `OpenDocumentTree`). */
    fun importFolder(treeUri: Uri) = start(treeUri) { DocumentTreeSource(app.context.contentResolver, treeUri) }

    /** Runs an import from any source (tests). */
    internal fun start(source: ImportSource) = start(null) { source }

    /** Stops the running import; documents finished so far stay, the unfinished one is removed. */
    fun cancel() {
        job?.cancel()
    }

    /** Clears a finished run's summary. */
    fun dismiss() {
        if (_state.value is GoodNotesImportState.Finished) _state.value = GoodNotesImportState.Idle
    }

    /** Waits for the current run (tests). */
    internal suspend fun join() {
        job?.join()
    }

    private fun start(uri: Uri?, source: () -> ImportSource) {
        if (_state.value is GoodNotesImportState.Running) return
        _state.value = GoodNotesImportState.Running(ImportProgress.Scanning)
        val previous = job
        job = app.scope.launch {
            previous?.join()
            val held = uri?.let(::holdPermission) ?: false
            val tally = ImportTally()
            try {
                importer.run(source(), tally) { _state.value = GoodNotesImportState.Running(it) }
                _state.value = GoodNotesImportState.Finished(tally.summary())
            } catch (e: CancellationException) {
                _state.value = GoodNotesImportState.Finished(tally.summary(), cancelled = true)
                throw e
            } catch (e: SourceException) {
                _state.value = GoodNotesImportState.Finished(tally.summary(), problem = e.reason)
            } catch (e: Exception) {
                _state.value = GoodNotesImportState.Finished(tally.summary(), problem = SourceProblem.UNREADABLE)
            } finally {
                if (held && uri != null) withContext(NonCancellable) { releasePermission(uri) }
            }
        }
    }

    /**
     * Keeps read access to [uri] for the whole run even if the picking activity goes away.
     * Returns true when this call took a grant that it has to give back afterwards.
     */
    private fun holdPermission(uri: Uri): Boolean {
        val resolver = app.context.contentResolver
        val already = runCatching { resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission } }.getOrDefault(true)
        if (already) return false
        return runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
    }

    private fun releasePermission(uri: Uri) {
        runCatching { app.context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    companion object {
        private val instances = WeakHashMap<AppContainer, GoodNotesImport>()

        /** The import of [app]'s process. */
        fun of(app: AppContainer): GoodNotesImport = synchronized(instances) {
            instances.getOrPut(app) { GoodNotesImport(app) }
        }
    }
}
