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
 *   ([DeletionNotes.Page.carried]) comes back right after the page that was moved. What was carried
 *   along goes only when the page has arrived ([Arrival]): it may be the last good copy, and then
 *   the page gets it.
 * - A page whose file is gone although something was on it is marked ([LostPages]). What the
 *   descriptions say about it is asked once a day (`thorough`); a page is asked about before it is
 *   opened anyway.
 * - A deletion that was cut short is finished: only for what is noted as deleted *and* has no row in
 *   a database that is known to be whole and on disk. A note that a row contradicts is dropped.
 * - Pages in the trash are neither lost nor deleted for good and are left to it ([TrashIndex]).
 * - A notebook that has no page at all after that gets a blank one: its only page was moved or
 *   deleted when the database was lost, and the blank page in its place was known to nobody else.
 *
 * Every row is added in a transaction that asks again whether it is still missing. A page file is
 * not changed, except that it gets what its log has, and one that a move lost gets its content; one
 * is only deleted when it is noted or its bytes are in the library a second time.
 */
internal class LostAndFound(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    private val foundTitle: () -> String,
    /** Deletes the files of a document whose rows are gone; what the trash still holds of it takes along what it needs. */
    private val deleteFiles: suspend (docId: String) -> Unit,
    private val lost: LostPages = LostPages(files),
    /** Whether somebody has the page open; its file is left alone then. */
    private val isOpen: (pageId: String) -> Boolean = { false },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** [pages] came back, [marked] have lost their file. */
    data class Result(val pages: Int = 0, val marked: Int = 0)

    private class Orphan(val docId: String, val pageId: String)

    /** What became of the file a move carried along. */
    private enum class Arrival {
        /** The page is in its new place, as it was carried along or as it was saved since. */
        YES,

        /** It is gone or cannot be read there, and what lies behind it is not newer either. */
        NO,

        /** It can be read, but may be an older state: what was carried along could not be read once. */
        DOUBTFUL,

        /** That cannot be told now. */
        UNKNOWN,
    }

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
        for (document in documents.values) if (document.type != DocumentType.PDF && rows[document.id].isNullOrEmpty()) leaveOne(document.id)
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
        suspend fun twin(page: File): Boolean {
            // Of a copy that was cut short there may be only the previous generation.
            val previous = File(page.path + DocumentFiles.PREVIOUS_SUFFIX)
            val file = page.takeIf { it.isFile } ?: previous
            val pages = pagesByLength ?: db.safetyDao().getPageFileRefs().filter { it.docId in alive }.map { page(it.docId, it.id) }
                .flatMap { listOf(it, File(it.path + DocumentFiles.PREVIOUS_SUFFIX)) }.filter { it.isFile }.groupBy { it.length() }.also { pagesByLength = it }
            return pages[file.length()].orEmpty().any { it.path != page.path && it.path != previous.path && (file == previous || !it.name.endsWith(DocumentFiles.PREVIOUS_SUFFIX)) && sameBytes(it, file) }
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
                // Where the page is now: in its new notebook, or in the trash, from where it can still come back.
                val target = when {
                    note?.movedToPage == null -> null
                    moved != null -> page(moved.docId, moved.id)
                    note.movedToDocument != null -> TrashIndex.of(files, note.movedToDocument).placeOf(note.movedToPage)
                    else -> null
                }
                var arrival = target?.let { arrivalOf(file, it, note?.carried) }
                if (arrival == Arrival.UNKNOWN) continue
                if (arrival == Arrival.NO && !isOpen(note!!.movedToPage!!) && deliver(file, target!!)) arrival = Arrival.YES
                val superfluous = when {
                    note == null -> false
                    note.movedToPage == null -> true
                    // What was carried along is what is still here, and it has arrived. Anything else is ink that came later.
                    target != null -> arrival == Arrival.YES && (!file.exists() || (note.carried != null && stateOf(file) == note.carried) || sameBytes(file, target))
                    // The user deleted the page after it was moved, or the document it was moved to.
                    else -> notes.isPageGone(note.movedToPage) || (note.movedToDocument != null && notes.isDeleted(note.movedToDocument))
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

    /** Whether what a move carried along from [file] to [target] is there, and can be read. */
    private fun arrivalOf(file: File, target: File, carried: String?): Arrival {
        val before = File(file.path + DocumentFiles.PREVIOUS_SUFFIX)
        val previous = File(target.path + DocumentFiles.PREVIOUS_SUFFIX)
        return when (NativeEngine.pageFileCheck(target.path, true)) {
            NativeEngine.FILE_VALID -> when {
                (carried != null && stateOf(target) == carried) || sameBytes(file, target) -> Arrival.YES
                // Not what was carried along: saved since then, or what the engine found behind a file it could not read.
                sameBytes(target, before) || target.parentFile?.list().orEmpty().any { it.startsWith(target.name + DocumentFiles.DAMAGED_MARKER) } -> Arrival.DOUBTFUL
                else -> Arrival.YES
            }
            // The page was saved in its new place at least once: the state before is what was carried along, or newer.
            NativeEngine.FILE_DAMAGED, NativeEngine.FILE_MISSING ->
                if (NativeEngine.pageFileCheck(previous.path, true) == NativeEngine.FILE_VALID && !sameBytes(previous, before)) Arrival.YES else Arrival.NO
            else -> Arrival.UNKNOWN
        }
    }

    /**
     * Gives the page that was moved the content that did not arrive with it. What nobody can read
     * in its place is kept beside it, like everything the engine sets aside.
     */
    @Throws(IOException::class)
    private fun deliver(file: File, target: File): Boolean {
        if (NativeEngine.pageFileCheck(file.path, true) != NativeEngine.FILE_VALID || target.parentFile?.isDirectory != true) return false
        if (target.length() > 0) {
            var stamp = System.currentTimeMillis()
            while (File(target.path + DocumentFiles.DAMAGED_MARKER + stamp).exists()) stamp++
            if (!DurableFiles.rename(target, File(target.path + DocumentFiles.DAMAGED_MARKER + stamp))) return false
        }
        DurableFiles.copy(file, target)
        Log.w(TAG, "a page that was moved got its content after all")
        return sameBytes(file, target)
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

    /** The document gets a blank page unless it has one by now. */
    private suspend fun leaveOne(docId: String) = db.withTransaction {
        val document = db.documentDao().get(docId) ?: return@withTransaction
        if (db.pageDao().getFirst(docId) != null) return@withTransaction
        val now = System.currentTimeMillis()
        insert(
            PageEntity(
                newId(), docId, 0, document.defaultWidth, document.defaultHeight, document.defaultTemplate, document.defaultPaperColor,
                document.defaultSpacing, createdAt = now, modifiedAt = now,
            ),
        )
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
        for (suffix in listOf("", DocumentFiles.PREVIOUS_SUFFIX)) {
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
