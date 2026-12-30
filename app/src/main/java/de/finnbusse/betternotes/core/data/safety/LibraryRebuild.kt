package de.finnbusse.betternotes.core.data.safety

import android.util.Log
import androidx.room.withTransaction
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.data.TrashIndex
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.DocumentTagCrossRef
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.OpenTabEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.db.TagEntity
import de.finnbusse.betternotes.core.data.isImported
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.PaperTemplate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Brings back what the database does not know although its files are there
 * (`docs/DATA-SAFETY.md`, "The library can be rebuilt").
 *
 * A document whose folder holds something, that has no row and that the user did not delete
 * ([DeletionNotes]) is put together from what is known about it: its own description
 * ([NotebookDescription]) and the newest copy of the database ([DatabaseCopies]), whichever is
 * newer, the other one adding what is missing. When neither knows it, its page files become a
 * notebook of their own with the pages in the order they were written in. When the whole database
 * was lost, notebooks nobody wrote on yet (they have no files) come from the copy as well.
 *
 * Everything is added in one transaction, so it happens completely or not at all and can be
 * repeated; rows that exist and files are never changed or removed.
 */
internal class LibraryRebuild(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    private val copies: DatabaseCopies?,
    /** Name of a notebook that is made of bare page files. */
    private val foundTitle: () -> String,
    /** The pages of a PDF file as notebook pages; empty when it cannot be read. */
    private val pdfPages: (File) -> List<NewPage>,
    /**
     * Told the documents that are about to come back, before they do: whoever keeps versions of
     * them elsewhere must not take what is known now for a change the user made.
     */
    private val announce: (Set<String>) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** [documents] came back as they were, [found] had to be made of bare files. [withoutPdfText]: their PDF text is not searchable yet. */
    data class Result(
        val documents: Int = 0,
        val found: Int = 0,
        val folders: Int = 0,
        /** The database had lost everything, not only some documents. */
        val wholeLibrary: Boolean = false,
        val withoutPdfText: List<String> = emptyList(),
    ) {
        val isEmpty: Boolean get() = documents + found + folders == 0
    }

    private class Rebuilt(
        val document: DocumentEntity,
        val path: List<FolderEntity>,
        val pages: List<PageEntity>,
        val tags: List<TagEntity>,
        val recordings: List<RecordingEntity>,
        val bare: Boolean,
    )

    /**
     * Adds every document that is missing. [lostDatabase]: the database is known to be a new one
     * because the library's was lost, so all folders, tags and tabs are missing, too. One that is
     * empty although there are documents is taken for lost as well.
     *
     * @throws Exception when it could not be done; nothing was changed then.
     */
    suspend fun run(lostDatabase: Boolean): Result {
        val rows = db.safetyDao().getDocumentIds().toHashSet()
        val dirs = withContext(io) { files.documentDirs() } ?: throw java.io.IOException("the documents cannot be listed")
        val candidates = dirs.filter { it !in rows && it !in files.busy }
        if (candidates.isEmpty() && !lostDatabase) return Result()
        val notes = files.notes.read()
        val missing = withContext(io) { candidates.filter(::holdsSomething) }
        if (missing.isEmpty() && !lostDatabase) return Result()
        val lost = lostDatabase || (rows.isEmpty() && missing.any { !notes.isDeleted(it) } && db.folderDao().getAll().isEmpty())
        val shelf = withContext(io) { SafetyFile.read(files.libraryDescriptionFile, LibraryDescription.serializer()) }
            ?.takeIf { it.library == notes.library || it.library.isEmpty() || notes.library.isEmpty() }
        suspend fun from(old: AppDatabase?, info: DatabaseCopies.Info?) = rebuild(missing, rows, notes, shelf, old, info, lost)
        val result = copies?.withNewest(notes.library) { old, info -> from(old, info) } ?: from(null, null)
        if (!result.isEmpty) Log.w(TAG, "library rebuilt: ${result.documents} documents, ${result.found} from bare files, ${result.folders} folders")
        return result
    }

    private suspend fun rebuild(
        missing: List<String>,
        rows: Set<String>,
        notes: DeletionNotes.Content,
        shelf: LibraryDescription?,
        old: AppDatabase?,
        info: DatabaseCopies.Info?,
        lostDatabase: Boolean,
    ): Result {
        val oldNotes = info?.notes ?: -1
        val oldDocuments = old?.safetyDao()?.getDocuments().orEmpty().associateBy { it.id }
        val oldFolders = old?.folderDao()?.getAll().orEmpty()
        val oldTags = old?.safetyDao()?.getTags().orEmpty()
        val shelfFolders = (shelf?.folders?.map { it.row() } ?: oldFolders).associateBy { it.id }
        val currentFolders = db.folderDao().getAll().associateBy { it.id }

        val rebuilt = ArrayList<Rebuilt>()
        withContext(io) {
            val unknown = ArrayList<String>()
            // Only from a copy that is of this library for certain: their folders may be gone on purpose.
            val withoutFiles = if (!lostDatabase || notes.library.isEmpty() || info?.library != notes.library) emptyList() else {
                val withFiles = missing.toHashSet()
                oldDocuments.keys.filter { it !in withFiles && it !in rows && it !in files.busy }
            }
            for (id in missing + withoutFiles) {
                val trash = TrashIndex.of(files, id)
                val description = SafetyFile.read(files.descriptionFile(id), NotebookDescription.serializer())?.takeIf { it.id == id }
                val copied = oldDocuments[id]
                val known = maxOf(description?.notes ?: -1, if (copied != null) oldNotes else -1)
                if (notes.isDeleted(id, known)) continue
                if (description != null || copied != null) {
                    rebuilt += rebuilt(id, description, copied, old, info, notes, trash, currentFolders + shelfFolders)
                } else {
                    unknown += id
                }
            }
            // What is only in the trash as well does not count: it may be deleted from there.
            val known = if (unknown.isEmpty()) emptySet() else {
                (db.safetyDao().getDocuments() + rebuilt.map { it.document }).filter { it.trashedAt == null }.mapTo(HashSet()) { it.id }
            }
            for (id in unknown) {
                if (!lostDatabase && unfinishedCopy(id, known)) {
                    // Everything in it is in a document of the library, too: a copy that was being made
                    // when the app was stopped. Noted like a deletion, so that it is cleared away.
                    // Only the library's own database can tell: a lost one may have known the copy.
                    files.notes.deleting(documents = listOf(id))
                } else {
                    bare(id)?.let { rebuilt += it }
                }
            }
        }

        // Folders: all of a lost library, otherwise those the documents are in.
        val folders = LinkedHashMap<String, FolderEntity>()
        if (lostDatabase) folders += shelfFolders
        for (document in rebuilt) for (folder in document.path) folders.putIfAbsent(folder.id, folder)
        folders.keys -= currentFolders.keys

        val tags = LinkedHashMap<String, TagEntity>()
        if (lostDatabase) (shelf?.tags?.map { it.row() } ?: oldTags).associateByTo(tags) { it.id }
        for (document in rebuilt) for (tag in document.tags) tags.putIfAbsent(tag.id, tag)

        if (rebuilt.isNotEmpty()) announce(rebuilt.mapTo(HashSet()) { it.document.id })
        val oldTabs = if (lostDatabase) old?.tabDao()?.getAll().orEmpty() else emptyList()
        val withoutText = ArrayList<String>()
        var added = 0
        var found = 0
        db.withTransaction {
            val safety = db.safetyDao()
            safety.addFolders(folders.values.toList())
            // A tag name exists once: a tag of the same name takes the place of the missing one.
            val tagIds = HashMap<String, String>()
            for (tag in tags.values) {
                val existing = db.tagDao().findByName(tag.name)
                if (existing == null) safety.addTags(listOf(tag))
                tagIds[tag.id] = existing?.id ?: tag.id
            }
            val titles = safety.getDocuments().mapTo(HashSet()) { it.title }
            for (each in rebuilt) {
                if (db.documentDao().get(each.document.id) != null) continue
                val title = if (each.bare) free(each.document.title, titles) else each.document.title
                titles += title
                val document = each.document.copy(title = title, folderId = each.path.lastOrNull()?.id, pageCount = each.pages.size)
                db.documentDao().insert(document)
                // A page id is unique in the whole library: one that is elsewhere already stays there.
                val taken = each.pages.map { it.id }.chunked(SQL_CHUNK).flatMap { safety.getPagePlaces(it) }.mapTo(HashSet()) { it.id }
                db.pageDao().insert(each.pages.filter { it.id !in taken }.mapIndexed { index, page -> page.copy(position = index) })
                if (taken.isNotEmpty()) db.documentDao().refreshPageCount(document.id)
                db.tagDao().addCrossRefs(each.tags.map { DocumentTagCrossRef(document.id, tagIds.getValue(it.id)) }.distinct())
                safety.addRecordings(each.recordings)
                // The full text index has no foreign key: rows of a document that was missing may be left.
                db.searchDao().deleteDocument(document.id)
                db.searchDao().replace(document.id, "", SearchKind.TITLE, document.title, null)
                if (!index(document.id, each.pages.filter { it.id !in taken }, old)) withoutText += document.id
                if (each.bare) found++ else added++
            }
            val present = rebuilt.filter { it.document.trashedAt == null }.mapTo(HashSet()) { it.document.id }
            safety.addTabs(oldTabs.filter { it.docId in present }.mapIndexed { index, tab -> OpenTabEntity(tab.docId, index, tab.openedAt) })
        }
        // Pictures of the pages are made again: the version they are kept under may be older now.
        withContext(io) { rebuilt.forEach { files.thumbsDir(it.document.id).deleteRecursively() } }
        return Result(added, found, folders.size, lostDatabase, withoutText)
    }

    /** Copies what the search index of [old] knows about [pages]. Returns false when the text of PDF pages is missing. */
    private suspend fun index(docId: String, pages: List<PageEntity>, old: AppDatabase?): Boolean {
        val byId = pages.associateBy { it.id }
        val withText = HashSet<String>()
        if (old != null) {
            for (row in old.safetyDao().getSearchRows(docId)) {
                if (row.kind == SearchKind.TITLE || row.pageId !in byId) continue
                db.searchDao().insert(docId, row.pageId, row.kind, row.text, row.regions)
                if (row.kind == SearchKind.PDF) withText += row.pageId
            }
            for (state: PageIndexStateEntity in old.searchDao().getIndexStatesForDocument(docId)) {
                // Only an index of what is on the page now is still right; the others are made again.
                if (state.indexedModifiedAt >= (byId[state.pageId]?.modifiedAt ?: Long.MAX_VALUE)) db.searchDao().upsertIndexState(state)
            }
        }
        val pdf = pages.filter { it.isImported }
        return pdf.isEmpty() || withText.isNotEmpty()
    }

    /** A document its [description], its rows in the copy of the database ([copied]) or both know. */
    private suspend fun rebuilt(
        id: String,
        description: NotebookDescription?,
        copied: DocumentEntity?,
        old: AppDatabase?,
        info: DatabaseCopies.Info?,
        notes: DeletionNotes.Content,
        trash: TrashIndex,
        folders: Map<String, FolderEntity>,
    ): Rebuilt {
        fun inTrash(page: PageEntity) = trash.holds(page.id, files.peekPageFile(id, page.id))
        val copiedPages = if (copied != null) old!!.pageDao().getForDocument(id) else emptyList()
        // By number, not by date: the clock of a tablet can go backwards.
        val described = description != null && (copied == null || info == null || description.revision > info.described)
        val document = if (described) description.document() else copied!!
        val describedPages = description?.let { each -> each.pageRows().filterNot { notes.isPageGone(it.id, each.notes) || inTrash(it) } }.orEmpty()
        val keptPages = copiedPages.filterNot { notes.isPageGone(it.id, info?.notes ?: -1) || inTrash(it) }
        val (main, other) = if (described) describedPages to keptPages else keptPages to describedPages

        // The newer source has the order; a page only the older one knows comes back when it has files.
        val pages = main.toMutableList()
        val present = pages.mapTo(HashSet()) { it.id }
        for ((index, page) in other.withIndex()) {
            if (page.id in present || files.pageFiles(id, page.id).isEmpty()) continue
            val before = other.subList(0, index).lastOrNull { it.id in present }?.id
            pages.add(if (before == null) 0 else pages.indexOfFirst { it.id == before } + 1, page)
            present += page.id
        }
        // A file that was written after what is known about it: its index and its picture are old.
        val knownAt = if (described) files.descriptionFile(id).lastModified() else info?.madeAt ?: 0
        val current = pages.map { page ->
            val written = files.pageFiles(id, page.id).firstOrNull { it.name.endsWith(DocumentFiles.PAGE_EXTENSION) }?.lastModified() ?: 0
            page.copy(
                docId = id,
                modifiedAt = if (written > knownAt) maxOf(page.modifiedAt, written) else page.modifiedAt,
                thumbVersion = if (written > 0) maxOf(page.thumbVersion, 1) else page.thumbVersion,
            )
        }

        val path = if (described) {
            // The folders as the library knows them, else by the names the document remembers.
            val steps = description.folders
            steps.mapIndexed { index, step ->
                folders[step.id] ?: FolderEntity(step.id, steps.getOrNull(index - 1)?.id, step.name, step.color, document.createdAt, document.modifiedAt)
            }
        } else {
            LibraryDescriber.pathOf(document.folderId, folders)
        }
        val tags = if (described) description.tags.map { it.row() } else old!!.tagDao().getForDocument(id)
        val recordings = (if (described) description.recordings.map { it.row(id) } else emptyList()) +
            (if (copied != null) old!!.recordingDao().getForDocument(id) else emptyList()) +
            (if (!described) description?.recordings.orEmpty().map { it.row(id) } else emptyList())
        return Rebuilt(
            document,
            path,
            current,
            tags,
            // Of recordings only one source knows, those whose sound is there.
            recordings.distinctBy { it.id }.filterIndexed { index, recording ->
                (described && index < description.recordings.size) || audio(id, recording.fileName).isFile
            }.filterNot { trash.names(it.id) },
            bare = false,
        )
    }

    /** A document nothing is known about but its files. Null when they hold nothing. */
    private fun bare(id: String): Rebuilt? {
        val trash = TrashIndex.of(files, id)
        val ink = PageFiles.of(files, id)?.pageIds.orEmpty().filterNot { trash.holds(it, files.peekPageFile(id, it)) }.mapNotNull { FoundPage.of(files, id, it) }.sortedWith(compareBy({ it.time }, { it.id }))
        val dir = files.peekDocDir(id)
        // An own paper is no document: nobody knows any more which pages were written on it.
        val pdfs = File(dir, "assets").listFiles { file -> file.name.endsWith(".pdf", ignoreCase = true) && file.length() > 0 && OwnPaper.of(file.name) == null }.orEmpty().sortedBy { it.lastModified() }
        val sounds = File(dir, "audio").listFiles { file -> file.isFile && !file.name.startsWith(".") && file.length() > 0 && !trash.namesSound(file) }.orEmpty().sortedBy { it.lastModified() }
        if (ink.isEmpty() && pdfs.isEmpty() && sounds.isEmpty()) return null

        val board = ink.size == 1 && pdfs.isEmpty() && ink.single().isBoard
        val pages = ArrayList<PageEntity>()
        for (page in ink) {
            pages += PageEntity(
                id = page.id, docId = id, position = pages.size,
                width = if (board) 0f else page.width, height = if (board) 0f else page.height,
                template = PaperTemplate.BLANK, paperColor = WHITE, spacing = 0f,
                createdAt = page.time, modifiedAt = page.modifiedAt, thumbVersion = 1,
            )
        }
        for (file in pdfs) for (page in pdfPages(file)) {
            pages += PageEntity(
                id = newId(), docId = id, position = pages.size,
                width = page.spec.width, height = page.spec.height, template = page.spec.template,
                paperColor = page.spec.paperColor, spacing = page.spec.spacing,
                pdfAsset = file.name, pdfPageIndex = page.pdf?.pageIndex ?: 0,
                createdAt = file.lastModified(), modifiedAt = file.lastModified(),
            )
        }
        val now = System.currentTimeMillis()
        if (pages.isEmpty()) {
            pages += PageEntity(newId(), id, 0, A4_WIDTH, A4_HEIGHT, PaperTemplate.BLANK, WHITE, 0f, createdAt = now, modifiedAt = now)
        }
        val title = foundTitle()
        val document = DocumentEntity(
            id = id, folderId = null, type = if (board) DocumentType.WHITEBOARD else DocumentType.NOTEBOOK, title = title, coverColor = 0,
            createdAt = pages.minOf { it.createdAt }, modifiedAt = pages.maxOf { it.modifiedAt }, lastOpenedAt = null,
            defaultTemplate = PaperTemplate.BLANK, defaultSpacing = 0f,
            defaultWidth = if (board) 0f else A4_WIDTH, defaultHeight = if (board) 0f else A4_HEIGHT,
        )
        val recordings = sounds.map { file ->
            RecordingEntity(newId(), id, null, title, file.name, startedAt = file.lastModified(), durationMs = 0, sizeBytes = file.length())
        }
        return Rebuilt(document, emptyList(), pages, emptyList(), recordings, bare = true)
    }

    /** Whether a folder is worth a closer look. Empty folders are normal: they are made before the first file. */
    private fun holdsSomething(id: String): Boolean {
        if (files.descriptionFile(id).isFile) return true
        val dir = files.peekDocDir(id)
        val pages = PageFiles.of(files, id) ?: return true
        fun files(name: String) = File(dir, name).listFiles { file -> !file.name.startsWith(".") && file.length() > 0 }.orEmpty()
        // A notebook that is gone and of which something was just being put back when the app ended:
        // that goes back into the trash, where it can be put back again.
        val trash = TrashIndex.of(files, id)
        if (!trash.isEmpty && pages.pageIds.all { trash.holds(it, files.peekPageFile(id, it)) } && files("audio").all(trash::namesSound)) return false
        return pages.pageIds.isNotEmpty() || files("assets").isNotEmpty() || files("audio").isNotEmpty()
    }

    /** True when every page, picture and recording in folder [id] is also in one of the [documents] of the library. */
    private fun unfinishedCopy(id: String, documents: Set<String>): Boolean {
        val dir = files.peekDocDir(id)
        val mine = dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.toList()
        if (mine.isEmpty()) return false
        // Pages get new names in a copy, pictures and recordings keep theirs.
        val sizes = mine.mapTo(HashSet()) { it.length() }
        val candidates = documents.flatMap { other -> listOf("pages", "assets", "audio").flatMap { File(files.peekDocDir(other), it).listFiles().orEmpty().toList() } }
            .filter { it.length() in sizes }.groupBy { it.length() }
        return mine.all { file -> candidates[file.length()].orEmpty().any { it.parentFile?.name == file.parentFile?.name && sameBytes(file, it) } }
    }

    private fun audio(docId: String, name: String) = File(File(files.peekDocDir(docId), "audio"), name)

    private fun free(title: String, taken: Set<String>): String {
        if (title !in taken) return title
        var n = 2
        while ("$title $n" in taken) n++
        return "$title $n"
    }

    private companion object {
        const val TAG = "LibraryRebuild"
        const val SQL_CHUNK = 500
    }
}
