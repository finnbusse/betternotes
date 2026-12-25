package de.finnbusse.betternotes.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.RetentionClock
import de.finnbusse.betternotes.core.data.TrashItem
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LibraryLayout
import de.finnbusse.betternotes.core.model.LibrarySort
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.StartSort
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImport
import de.finnbusse.betternotes.feature.library.importing.FileFormat
import de.finnbusse.betternotes.feature.library.importing.ImagePdf
import de.finnbusse.betternotes.feature.library.importing.PickedFile
import de.finnbusse.betternotes.feature.library.importing.PickedFiles
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.widget.WidgetSource
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Progress of the import of one document, shown in the import sheet. */
sealed interface PdfImportState {
    data object Idle : PdfImportState
    data class Running(val progress: Float) : PdfImportState
    data class Failed(val reason: ImportFailure) : PdfImportState

    /** The file is of a kind BetterNotes cannot read; [goodNotes]: it only has to be exported differently. */
    data class Unsupported(val goodNotes: Boolean) : PdfImportState
}

/** Progress of a document export shown in the export sheet. */
sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val progress: Float) : ExportState
    data class Ready(val result: ExportResult.Success) : ExportState
    data object Failed : ExportState
}

/**
 * State and actions of the library shell: one [LibraryData] snapshot for all sections plus every
 * mutation the screens offer. Results worth telling the user about are sent through [events].
 */
class LibraryViewModel(
    private val app: AppContainer,
    private val now: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val library = app.library

    val settings: StateFlow<AppSettings> = app.settings.settings

    val data: StateFlow<LibraryData> = combine(
        library.observeFolders(),
        library.observeDocuments(),
        // The clock looks at the time whenever the trash changes: what is shown is of today then.
        library.observeTrash().distinctUntilChanged().onEach { app.trash.clock.observe() }.flowOn(Dispatchers.IO),
        library.observeTags(),
        library.observeDocumentTags(),
    ) { folders, documents, trash, tags, documentTags ->
        LibraryData(true, folders, documents, trash, tags, documentTags)
    }.combine(app.trash.items) { library, deleted -> library.copy(deleted = deleted) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryData())

    private val eventChannel = Channel<LibraryEvent>(Channel.BUFFERED)
    val events: Flow<LibraryEvent> = eventChannel.receiveAsFlow()

    private val _pdfImport = MutableStateFlow<PdfImportState>(PdfImportState.Idle)
    val pdfImport: StateFlow<PdfImportState> = _pdfImport.asStateFlow()

    private val _export = MutableStateFlow<ExportState>(ExportState.Idle)
    val export: StateFlow<ExportState> = _export.asStateFlow()

    private var importJob: Job? = null
    private var exportJob: Job? = null

    init {
        viewModelScope.launch {
            val now = now()
            app.trash.refresh()
            app.trash.expire(before = LibraryLogic.trashLimit(now), retentionMs = LibraryLogic.TRASH_RETENTION_MS)
            // Not by the date alone: with a wrong one everything would look overdue.
            val expired = LibraryLogic.expiredTrash(library.observeTrash().first(), now).filter { id ->
                val trashedAt = library.getDocument(id)?.trashedAt
                trashedAt != null && app.trash.clock.age(trashedAt) >= LibraryLogic.TRASH_RETENTION_MS
            }
            // Re-checked in one transaction: still trashed, trashed before the limit, not open.
            if (expired.isNotEmpty()) library.deleteTrashedDocuments(expired, trashedBefore = LibraryLogic.trashLimit(now))
        }
    }

    // ------------------------------------------------------------------- create

    /** The paper new notebooks start with, taken from the user's defaults. */
    fun defaultSpec(): PageSpec {
        return settings.value.defaultPageSpec()
    }

    fun createNotebook(
        title: String,
        folderId: String?,
        spec: PageSpec,
        coverColor: Int,
        onCreated: (docId: String) -> Unit,
    ) = launch {
        val doc = library.createDocument(DocumentType.NOTEBOOK, title, folderId, spec, coverColor, settings.value.defaultScrollMode)
        onCreated(doc.id)
    }

    fun createWhiteboard(
        title: String,
        folderId: String?,
        template: PaperTemplate,
        paperColor: Int,
        coverColor: Int,
        onCreated: (docId: String) -> Unit,
    ) = launch {
        val spec = PageSpec(0f, 0f, template, paperColor)
        val doc = library.createDocument(DocumentType.WHITEBOARD, title, folderId, spec, coverColor, ScrollMode.VERTICAL)
        onCreated(doc.id)
    }

    fun createFolder(name: String, parentId: String?, colorIndex: Int, onCreated: (FolderEntity) -> Unit = {}) = launch {
        onCreated(library.createFolder(name, parentId, colorIndex))
    }

    // ---------------------------------------------------------------- documents

    fun renameDocument(id: String, title: String) = launch { library.renameDocument(id, title) }

    /** Pinned documents come first wherever they are shown. */
    fun setPinned(ids: Collection<String>, pinned: Boolean) = launch {
        ids.forEach { library.setFavorite(it, pinned) }
    }

    /** Asks the launcher to place a widget that shows [source]. */
    fun addToHomeScreen(source: WidgetSource) = launch { app.widgets.pin(source) }

    fun setCoverColor(ids: Collection<String>, coverColor: Int) = launch {
        ids.forEach { library.setCoverColor(it, coverColor) }
    }

    /**
     * Moves documents into [folderId], or out of all folders (those already there stay), and
     * reports it with an undo in the snackbar.
     */
    fun moveDocuments(ids: Collection<String>, folderId: String?) = launch {
        val moves = DragLogic.moves(ids, ids.mapNotNull { library.getDocument(it) }, folderId)
        if (moves.isEmpty()) return@launch
        library.moveDocuments(moves.keys.toList(), folderId)
        val name = folderId?.let { library.getFolder(it)?.name }
        eventChannel.send(LibraryEvent.Moved(moves.size, name, undo = moves))
    }

    /** What was dragged was let go over the folder [folderId], or over the top level (null). */
    fun drop(payload: DragPayload, folderId: String?) {
        if (payload.folder != null) moveFolder(payload.folder.id, folderId) else moveDocuments(payload.ids, folderId)
    }

    /** Puts documents back into the folders they came from (undo of [moveDocuments]). */
    fun undoMove(moves: Map<String, String?>) = launch {
        DragLogic.undo(moves).forEach { (folderId, ids) -> library.moveDocuments(ids, folderId) }
    }

    /** Copies the documents; [copyTitle] turns an original title into the title of its copy. */
    fun duplicate(ids: Collection<String>, copyTitle: (String) -> String) = launch {
        var count = 0
        for (id in ids) {
            val source = library.getDocument(id) ?: continue
            if (library.duplicateDocument(id, copyTitle(source.title)) != null) count++
        }
        if (count > 0) eventChannel.send(LibraryEvent.Duplicated(count))
    }

    fun trash(ids: Collection<String>) = launch {
        if (ids.isEmpty()) return@launch
        library.trashDocuments(ids.toList())
        eventChannel.send(LibraryEvent.Trashed(ids.toList()))
    }

    /** Takes documents out of the trash. [announce] = false for the snackbar's own undo. */
    fun restore(ids: Collection<String>, announce: Boolean = true) = launch {
        if (ids.isEmpty()) return@launch
        library.restoreDocuments(ids.toList())
        if (announce) eventChannel.send(LibraryEvent.Restored(ids.size, library.getDocument(ids.first())?.title.orEmpty()))
    }

    fun deleteForever(ids: Collection<String>) = launch {
        if (ids.isEmpty()) return@launch
        val deleted = library.deleteTrashedDocuments(ids.toList())
        if (deleted.isNotEmpty()) eventChannel.send(LibraryEvent.DeletedForever(deleted.size, inCopy(deleted)))
    }

    fun emptyTrash() = launch {
        val notebooks = data.value.trash.map { it.id }
        val items = data.value.deleted.size
        library.emptyTrash()
        if (items > 0) eventChannel.send(LibraryEvent.TrashEmptied(inCopy(notebooks))) else if (notebooks.isNotEmpty()) eventChannel.send(LibraryEvent.DeletedForever(notebooks.size, inCopy(notebooks)))
    }

    /** Whether the copy on the tablet has all of these notebooks, so that "deleted for good" is not the last word. */
    suspend fun inCopy(notebooks: Collection<String>): Boolean = app.tabletCopy.holds(notebooks)

    /** Puts deleted pages and recordings of one notebook back. */
    fun restoreItems(items: List<TrashItem>) = launch {
        val done = app.trash.restore(items)
        val docId = items.firstOrNull()?.docId ?: return@launch
        val title = library.getDocument(docId)?.title.orEmpty()
        eventChannel.send(LibraryEvent.ItemsRestored(done.pageIds.size, done.recordingIds.size, title, failed = done.failed > 0))
    }

    fun deleteItems(items: List<TrashItem>) = launch {
        app.trash.deleteForever(items)
        eventChannel.send(LibraryEvent.ItemsDeleted(items.size))
    }

    /** How long something trashed at the date [stamp] lies there, in ms, as [RetentionClock] sees it. */
    fun trashAge(stamp: Long, now: Long): Long = minOf(now - stamp, app.trash.clock.age(stamp)).coerceAtLeast(0)

    // ------------------------------------------------------------------ folders

    fun renameFolder(id: String, name: String) = launch { library.updateFolder(id, name = name) }
    fun setFolderColor(id: String, colorIndex: Int) = launch { library.updateFolder(id, colorIndex = colorIndex) }

    /** Moves a folder with all it holds. [announce] = false for the snackbar's own undo. */
    fun moveFolder(id: String, parentId: String?, announce: Boolean = true) = launch {
        val folder = library.getFolder(id) ?: return@launch
        if (folder.parentId == parentId) return@launch
        library.moveFolder(id, parentId)
        if (announce) eventChannel.send(LibraryEvent.FolderMoved(id, folder.name, parentId?.let { library.getFolder(it)?.name }, folder.parentId))
    }

    fun deleteFolder(folder: FolderEntity) = launch {
        val snapshot = data.value
        val doomed = LibraryLogic.descendantIds(folder.id, snapshot.folders)
        val documents = snapshot.documents.count { it.folderId in doomed }
        library.deleteFolder(folder.id)
        eventChannel.send(LibraryEvent.FolderDeleted(folder.name, documents))
    }

    // --------------------------------------------------------------------- tags

    fun createTag(name: String, colorIndex: Int, onCreated: (TagEntity) -> Unit = {}) = launch {
        if (name.isBlank()) return@launch
        onCreated(library.createTag(name, colorIndex))
    }

    fun updateTag(tag: TagEntity) = launch {
        val clean = tag.copy(name = tag.name.trim())
        // Names are unique; renaming onto an existing tag is ignored instead of failing.
        val clash = data.value.tags.any { it.id != clean.id && it.name.equals(clean.name, ignoreCase = true) }
        if (clean.name.isNotEmpty() && !clash) library.updateTag(clean)
    }

    fun deleteTag(id: String) = launch { library.deleteTag(id) }

    /** Adds [tagId] to or removes it from every document in [docIds]. */
    fun setTagAssigned(docIds: Collection<String>, tagId: String, assigned: Boolean) = launch {
        val current = data.value.documentTags
        for (docId in docIds) {
            val own = current[docId].orEmpty().mapTo(LinkedHashSet()) { it.id }
            val changed = if (assigned) own.add(tagId) else own.remove(tagId)
            if (changed) library.setDocumentTags(docId, own)
        }
    }

    // ----------------------------------------------------------------- settings

    fun setSort(sort: LibrarySort) = launch { app.settings.update { it.copy(librarySort = sort) } }
    fun setLayout(layout: LibraryLayout) = launch { app.settings.update { it.copy(libraryLayout = layout) } }
    fun setStartSort(sort: StartSort) = launch { app.settings.update { it.copy(startSort = sort) } }

    // ------------------------------------------------------------------- import

    /**
     * Imports whatever was picked, judged by its content. One PDF, or pictures only, become a new
     * document in [folderId] that [onImported] receives at once. An archive or a mix of files runs
     * in the background ([onBackground]); a backup is handed to [onBackup], which asks first.
     */
    fun importFiles(
        uris: List<Uri>,
        folderId: String?,
        onImported: (docId: String) -> Unit,
        onBackground: () -> Unit,
        onBackup: (Uri) -> Unit,
    ) {
        if (uris.isEmpty() || importJob?.isActive == true) return
        importJob = viewModelScope.launch {
            // A file in a cloud folder may have to be fetched first: say that something happens.
            val waiting = launch {
                delay(300)
                _pdfImport.value = PdfImportState.Running(0f)
            }
            val files = try {
                withContext(Dispatchers.IO) { uris.distinct().map { PickedFiles.look(app.context, it) } }
            } finally {
                waiting.cancelAndJoin()
            }
            val single = files.singleOrNull()
            when {
                single?.format == FileFormat.PDF -> importDocument(onImported) { progress ->
                    app.pdfImporter.importAsDocument(single.uri, folderId, progress)
                }
                files.all { it.format == FileFormat.IMAGE } -> importDocument(onImported) { progress -> importPictures(files, folderId, progress) }
                single?.format == FileFormat.UNREADABLE -> _pdfImport.value = PdfImportState.Failed(ImportFailure.IO)
                single?.format == FileFormat.OTHER || single?.format == FileFormat.GOODNOTES ->
                    _pdfImport.value = PdfImportState.Unsupported(goodNotes = single.format == FileFormat.GOODNOTES)
                single?.format == FileFormat.BACKUP -> {
                    _pdfImport.value = PdfImportState.Idle
                    onBackup(single.uri)
                }
                else -> {
                    _pdfImport.value = PdfImportState.Idle
                    GoodNotesImport.of(app).importFiles(files, folderId)
                    onBackground()
                }
            }
        }
    }

    private suspend fun importPictures(files: List<PickedFile>, folderId: String?, onProgress: (Float) -> Unit): ImportResult {
        val work = File(app.context.cacheDir, "import-${newId()}")
        try {
            val pdf = File(work, "pictures.pdf")
            val written = withContext(Dispatchers.IO) {
                work.mkdirs()
                ImagePdf.write(app.context, files.map { it.uri }, pdf, work) { onProgress(it * 0.6f) }
            }
            if (!written) return ImportResult.Failed(ImportFailure.IO)
            return DefaultPdfImporter(app).importStagedFile(pdf, files.first().title, folderId) { onProgress(0.6f + it * 0.4f) }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { work.deleteRecursively() }
        }
    }

    private suspend fun importDocument(onImported: (docId: String) -> Unit, import: suspend (onProgress: (Float) -> Unit) -> ImportResult) {
        _pdfImport.value = PdfImportState.Running(0f)
        val result = try {
            import { progress -> _pdfImport.value = PdfImportState.Running(progress.coerceIn(0f, 1f)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImportResult.Failed(ImportFailure.IO)
        }
        when (result) {
            is ImportResult.Success -> {
                _pdfImport.value = PdfImportState.Idle
                onImported(result.docId)
            }
            is ImportResult.Failed -> _pdfImport.value = PdfImportState.Failed(result.reason)
        }
    }

    fun dismissImport() {
        importJob?.cancel()
        _pdfImport.value = PdfImportState.Idle
    }

    // ------------------------------------------------------------------- export

    fun export(docId: String, format: ExportFormat, includePaper: Boolean) {
        exportJob?.cancel()
        _export.value = ExportState.Running(0f)
        exportJob = viewModelScope.launch {
            val result = try {
                app.pageStore.flushAll()
                app.exporter.export(ExportRequest(docId, null, format, includePaper)) { progress ->
                    _export.value = ExportState.Running(progress.coerceIn(0f, 1f))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ExportResult.Failed(e.message.orEmpty())
            }
            _export.value = when (result) {
                is ExportResult.Success -> ExportState.Ready(result)
                is ExportResult.Failed -> ExportState.Failed
            }
        }
    }

    /** Copies a finished export to a location the user picked. */
    fun saveExport(result: ExportResult.Success, destination: Uri) = launch {
        val ok = runCatching { app.exporter.saveTo(result, destination) }.getOrDefault(false)
        eventChannel.send(if (ok) LibraryEvent.ExportSaved else LibraryEvent.ExportFailed)
    }

    fun resetExport() {
        exportJob?.cancel()
        _export.value = ExportState.Idle
    }

    private fun launch(block: suspend () -> Unit): Job = viewModelScope.launch { block() }

    companion object {
        fun factory(app: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { LibraryViewModel(app) }
        }
    }
}
