package de.finnbusse.betternotes.core.data.safety

import android.util.Log
import androidx.room.withTransaction
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.TrashIndex
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.CommitDurability
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.imageAssetsOf
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Compares the pages of every document with its page files, once after the start and in the
 * background (`docs/DATA-SAFETY.md`):
 *
 * - A page file without a row that has something in it becomes a page again: at the place its
 *   document's description remembers, else at the end. Ink that a move had to leave behind
 *   ([DeletionNotes.Page.carried]) comes back right after the page that was moved.
 * - A page whose file is gone although something was on it is marked ([LostPages]). What the
 *   descriptions say about it is asked once a day (`thorough`); a page is asked about before it is
 *   opened anyway.
 * - A deletion that was cut short is finished: only for what is noted as deleted *and* has no row in
 *   a database that is known to be whole and on disk. A note that a row contradicts is dropped.
 * - Pages in the trash are neither lost nor deleted for good and are left to it ([TrashIndex]).
 *
 * Every row is added in a transaction that asks again whether it is still missing. A page file is
 * not changed, except that it gets what its log has; one is only deleted when it is noted or its
 * bytes are in the library a second time.
 */
internal class LostAndFound(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    private val foundTitle: () -> String,
    /** Deletes the files of a document whose rows are gone; what the trash still holds of it takes along what it needs. */
    private val deleteFiles: suspend (docId: String) -> Unit,
    private val lost: LostPages = LostPages(files),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** [pages] came back, [marked] have lost their file. */
    data class Result(val pages: Int = 0, val marked: Int = 0)

    private class Orphan(val docId: String, val pageId: String)

    suspend fun run(thorough: Boolean = true): Result = withContext(io) {
        val notes = files.notes.read()
        val documents = db.safetyDao().getDocuments().associateBy { it.id }
        val rows = db.safetyDao().getPageFileRefs().groupBy({ it.docId }, { it.id })
        var written: Set<String>? = null
        val orphans = ArrayList<Orphan>()
        var marked = 0
        for (docId in documents.keys) {
            val found = PageFiles.of(files, docId) ?: continue
            val known = rows[docId].orEmpty()
            val without = known.filterNot(found::hasAny)
            if (without.isNotEmpty()) {
                val indexed = written ?: db.safetyDao().getWrittenPageIds().toHashSet().also { written = it }
                for (pageId in without) {
                    // The row was read before the files: whoever deleted the page since is not to be bothered.
                    if ((thorough && lost.check(docId, pageId)) || (pageId in indexed && db.pageDao().get(pageId) != null && lost.mark(docId, pageId))) marked++
                }
            }
            val pages = known.toHashSet()
            val strangers = found.pageIds.filter { it !in pages && it !in files.busy }
            if (strangers.isEmpty()) continue
            // What the trash knows is not lost: it brings its files there itself (`TrashStore.settle`).
            val trash = TrashIndex.of(files, docId)
            strangers.filterNot(trash::names).mapTo(orphans) { Orphan(docId, it) }
        }
        finishDeletions(notes, documents.keys)
        // Read again: a page that was deleted since the first look is noted by now.
        val back = if (orphans.isEmpty()) 0 else bringBack(orphans, files.notes.read(), documents.values.filter { it.trashedAt == null }.mapTo(HashSet()) { it.id })
        if (back + marked > 0) Log.w(TAG, "$back pages came back, $marked have lost their file")
        Result(back, marked)
    }

    /** Clears away the documents whose deletion was interrupted after it was decided. */
    private suspend fun finishDeletions(notes: DeletionNotes.Content, present: Set<String>) {
        files.notes.forget(
            documents = notes.documents.keys.filter { it in present },
            pages = notes.pages.keys.chunked(SQL_CHUNK).flatMap { db.safetyDao().getPagePlaces(it) }.map { it.id },
        )
        val dirs = files.documentDirs().orEmpty()
        val left = notes.documents.keys.filter { it !in present && it in dirs }
        if (left.isEmpty() || !CommitDurability.flushLog(db)) return
        for (id in left) if (db.documentDao().get(id) == null) deleteFiles(id)
    }

    /** [alive] are the documents that are not in the trash: what is in one of them is not lost. */
    private suspend fun bringBack(orphans: List<Orphan>, notes: DeletionNotes.Content, alive: Set<String>): Int {
        // Only asked for when there is something to compare with.
        var pagesByLength: Map<Long, List<File>>? = null
        suspend fun twin(file: File): Boolean {
            val pages = pagesByLength ?: db.safetyDao().getPageFileRefs().filter { it.docId in alive }.map { page(it.docId, it.id) }.filter { it.isFile }.groupBy { it.length() }.also { pagesByLength = it }
            return pages[file.length()].orEmpty().any { it.path != file.path && sameBytes(it, file) }
        }

        var back = 0
        for (orphan in orphans) {
            try {
                if (db.pageDao().get(orphan.pageId) != null || db.documentDao().get(orphan.docId) == null) continue
                val file = page(orphan.docId, orphan.pageId)
                val note = notes.pages[orphan.pageId]
                val moved = note?.movedToPage?.let { db.pageDao().get(it) }
                // What was written last may be in its log only; from here on the file has everything.
                val deleted = note != null && note.movedToPage == null
                if (!deleted && !settleLog(file)) continue
                val inTrash = if (moved == null && note?.movedToPage != null && note.movedToDocument != null) TrashIndex.of(files, note.movedToDocument) else null
                fun carried(to: File?) = !file.exists() || (note?.carried != null && stateOf(file) == note.carried) || (to != null && sameBytes(file, to))
                val superfluous = when {
                    note == null -> false
                    note.movedToPage == null -> true
                    // The moved page lies in the trash: it can still come back from there, and is not asked to twice.
                    moved == null && inTrash?.names(note.movedToPage) == true -> carried(inTrash.pageFile(note.movedToPage))
                    // The user deleted the page after it was moved, or the document it was moved to.
                    moved == null -> notes.isPageGone(note.movedToPage) || (note.movedToDocument != null && notes.isDeleted(note.movedToDocument))
                    // What was carried along is what is still here. Anything else is ink that came later.
                    else -> carried(page(moved.docId, moved.id))
                }
                if (superfluous) {
                    if (CommitDurability.flushLog(db)) if (deleted) files.deletePageFiles(orphan.docId, orphan.pageId) else files.deleteCarriedPageFiles(orphan.docId, orphan.pageId)
                    continue
                }
                val found = FoundPage.of(files, orphan.docId, orphan.pageId) ?: continue
                if (twin(file) && files.pageFiles(orphan.docId, orphan.pageId).none { DocumentFiles.DAMAGED_MARKER in it.name }) {
                    // Left by a copy that was cut short; what is in it is on another page as well.
                    if (files.notes.deleting(pages = mapOf(orphan.pageId to orphan.docId))) files.deleteCarriedPageFiles(orphan.docId, orphan.pageId)
                    continue
                }
                withContext(NonCancellable) {
                    val document = db.documentDao().get(orphan.docId)
                    when {
                        document == null -> Unit
                        moved != null -> placeBehind(orphan, moved).also { back++ }
                        document.type == DocumentType.WHITEBOARD -> placeAlone(orphan, found).also { back++ }
                        else -> if (placeBack(orphan, found)) back++
                    }
                }
            } catch (e: IOException) {
                // Not now (full storage, for example): the file stays, the next start tries again.
                Log.w(TAG, "a page could not be brought back: ${e.javaClass.simpleName}")
            }
        }
        return back
    }

    /**
     * Brings what only the log of a page file has into the file, the way it is done when the page is
     * opened (nobody has a page without a row open). False when that is not possible now.
     */
    private fun settleLog(file: File): Boolean {
        if (!File(file.path + DocumentFiles.LOG_SUFFIX).isFile) return true
        return try {
            val page = NativeEngine.pageOpen(file.path)
            try {
                if (NativeEngine.pageRecovery(page) and NativeEngine.RECOVERY_RECOVERED != 0) NativeEngine.pageSave(page)
            } finally {
                NativeEngine.pageClose(page)
            }
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "a page log waits: ${e.javaClass.simpleName}")
            false
        }
    }

    /** The page becomes a page of its document again. */
    private suspend fun placeBack(orphan: Orphan, found: FoundPage): Boolean {
        val described = SafetyFile.read(files.descriptionFile(orphan.docId), NotebookDescription.serializer())?.pages.orEmpty()
        val index = described.indexOfFirst { it.id == orphan.pageId }
        return db.withTransaction {
            val document = db.documentDao().get(orphan.docId) ?: return@withTransaction false
            if (db.pageDao().get(orphan.pageId) != null) return@withTransaction false
            val pages = db.pageDao().getForDocument(orphan.docId)
            val before = described.take(maxOf(index, 0)).map { it.id }.lastOrNull { id -> pages.any { it.id == id } }
            val at = when {
                index < 0 -> pages.size
                before == null -> 0
                else -> pages.indexOfFirst { it.id == before } + 1
            }
            val page = if (index >= 0) described[index].row(orphan.docId, at) else foundPage(document, found, at)
            insert(page.copy(modifiedAt = maxOf(page.modifiedAt, found.modifiedAt), thumbVersion = page.thumbVersion + 1))
            true
        }
    }

    private fun foundPage(document: DocumentEntity, found: FoundPage, position: Int): PageEntity {
        val fits = found.width <= document.defaultWidth && found.height <= document.defaultHeight
        return PageEntity(
            id = found.id, docId = document.id, position = position,
            width = if (fits) document.defaultWidth else found.width,
            height = if (fits) document.defaultHeight else found.height,
            template = document.defaultTemplate, paperColor = document.defaultPaperColor, spacing = document.defaultSpacing,
            createdAt = found.time, modifiedAt = found.modifiedAt,
        )
    }

    /** What a move left behind becomes a page right after the one that was moved. */
    private suspend fun placeBehind(orphan: Orphan, moved: PageEntity) {
        val id = newId()
        copyPage(orphan, moved.docId, id)
        db.withTransaction {
            val now = db.pageDao().get(moved.id) ?: throw IOException("the page is gone")
            insert(now.copy(id = id, position = now.position + 1, modifiedAt = System.currentTimeMillis(), thumbVersion = 1, bookmarked = false))
        }
        clearAway(orphan, moved.docId, id)
    }

    /** A page more than a whiteboard can have becomes a whiteboard of its own. */
    private suspend fun placeAlone(orphan: Orphan, found: FoundPage) {
        val docId = newId()
        val id = newId()
        files.busy += docId
        copyPage(orphan, docId, id)
        db.withTransaction {
            val source = db.documentDao().get(orphan.docId) ?: throw IOException("the document is gone")
            val title = foundTitle()
            db.documentDao().insert(source.copy(id = docId, title = title, createdAt = found.time, modifiedAt = found.modifiedAt, lastOpenedAt = null, favorite = false, viewState = null))
            db.searchDao().replace(docId, "", SearchKind.TITLE, title, null)
            insert(
                PageEntity(
                    id, docId, 0, 0f, 0f, source.defaultTemplate, source.defaultPaperColor, source.defaultSpacing,
                    createdAt = found.time, modifiedAt = found.modifiedAt, thumbVersion = 1,
                ),
            )
        }
        clearAway(orphan, docId, id)
    }

    /** The files of the page with everything they need, durable in the other document before it has a row. */
    private fun copyPage(orphan: Orphan, docId: String, pageId: String) {
        files.busy += pageId
        for (suffix in listOf(DocumentFiles.PREVIOUS_SUFFIX, "")) {
            val from = File(page(orphan.docId, orphan.pageId).path + suffix)
            if (!from.isFile) continue
            DurableFiles.copy(from, File(files.pageFile(docId, pageId).path + suffix))
            if (NativeEngine.pageFileCheck(from.path, true) == NativeEngine.FILE_VALID) {
                for (asset in imageAssetsOf(from)) files.ensureAsset(docId, asset, from = orphan.docId)
            }
        }
    }

    /** The page is in the library again; the old file goes when that is certain. */
    private fun clearAway(orphan: Orphan, docId: String, pageId: String) {
        if (files.notes.moving(orphan.docId, docId, mapOf(orphan.pageId to pageId)) { stateOf(page(docId, it)) } && CommitDurability.committedToDisk(db)) {
            files.deleteCarriedPageFiles(orphan.docId, orphan.pageId)
        }
    }

    private suspend fun insert(page: PageEntity) {
        db.pageDao().shift(page.docId, page.position, 1)
        db.pageDao().insert(listOf(page))
        db.pageDao().getForDocument(page.docId).forEachIndexed { index, each -> if (each.position != index) db.pageDao().setPosition(each.id, index) }
        db.documentDao().refreshPageCount(page.docId)
    }

    private fun page(docId: String, pageId: String) = File(File(files.peekDocDir(docId), "pages"), pageId + DocumentFiles.PAGE_EXTENSION)

    private companion object {
        const val TAG = "LostAndFound"
        const val SQL_CHUNK = 500
    }
}
