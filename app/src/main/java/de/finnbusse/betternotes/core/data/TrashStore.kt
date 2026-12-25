package de.finnbusse.betternotes.core.data

import android.util.Log
import androidx.room.withTransaction
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.CommitDurability
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.safety.NotebookDescription
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.core.data.safety.sameBytes
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.PageSpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/**
 * What has to be known to put a deleted page or recording back, kept as `about.json` next to its
 * files. Exactly one of [page] and [recording] is set.
 */
@Serializable
data class TrashRecord(
    val docId: String,
    /** Date of the device at the deletion; how long ago that is says [RetentionClock]. */
    val deletedAt: Long,
    /** The notebook as it was, to make it again when it is gone by the time of the restore. */
    val document: DocumentEntity,
    val page: PageEntity? = null,
    val recording: RecordingEntity? = null,
    /** Ids of the pages in front of the page, nearest first, and of those behind it. */
    val before: List<String> = emptyList(),
    val after: List<String> = emptyList(),
    /** Files in the notebook's `assets` the page shows; null when they could not be told. */
    val assets: List<String>? = null,
    /** The blank page that was added because the notebook lost its last pages with this one. */
    val placeholder: String? = null,
) {
    val id: String get() = page?.id ?: recording?.id.orEmpty()
}

/** A deleted page or recording that can be put back. [folder] is null for an empty page, which has nothing to keep. */
data class TrashItem(val record: TrashRecord, val folder: File?) {
    val id: String get() = record.id
    val docId: String get() = record.docId
    val page: PageEntity? get() = record.page
    val recording: RecordingEntity? get() = record.recording
    val deletedAt: Long get() = record.deletedAt

    /** The page file and its previous generation, as they lie in the trash. */
    val pageFiles: List<File>
        get() = folder?.let { listOf(File(it, "$id${DocumentFiles.PAGE_EXTENSION}"), File(it, "$id${DocumentFiles.PAGE_EXTENSION}${DocumentFiles.PREVIOUS_SUFFIX}")) }
            ?.filter { it.isFile }.orEmpty()
}

/** Pages deleted together; [TrashStore.restore] of [items] takes the deletion back. */
data class PageDeletion(
    val docId: String,
    val items: List<TrashItem>,
    /** Pages that are still there: what is on them, or their way back, could not be written (storage full). */
    val kept: List<String> = emptyList(),
)

/** Outcome of [TrashStore.restore]. */
data class TrashRestored(
    val pageIds: List<String> = emptyList(),
    val recordingIds: List<String> = emptyList(),
    /** Items that are still in the trash because they could not be put back. */
    val failed: Int = 0,
)

/** Points of [TrashStore] where tests cut the power. */
internal enum class TrashStep { DESCRIBED, ROWS_GONE, FILES_BACK, ROWS_BACK }

/**
 * Deleted pages and recordings (`docs/DATA-SAFETY.md`, "Deleted pages and recordings"). Notebooks
 * have their own mark in the database; a page has none, and the database keeps its layout. So a
 * deleted page leaves the database and lies in a folder outside the notebooks:
 *
 * ```
 * <filesDir>/trash/<docId>/<pageId>/about.json      its row, its place, its notebook (TrashRecord)
 * <filesDir>/trash/<docId>/<pageId>/search.json     its search index, and the same record again (TrashedSearch)
 * <filesDir>/trash/<docId>/<pageId>/<pageId>.bnp…   every file the engine keeps for it, unchanged
 * <filesDir>/trash/<docId>/<recordingId>/<name>     a recording
 * <filesDir>/trash/<docId>/assets/<name>            images and PDFs of the above, once the notebook is gone
 * <filesDir>/trash/clock.json                       RetentionClock
 * ```
 *
 * **The row decides.** The description is on disk first, then the row goes, and only when that is
 * on disk the files are *renamed* into the trash (never copied, never deleted). A file is therefore
 * in exactly one of two known places at every instant, and whatever cuts the work short, [settle]
 * knows what is right: with a row the files belong to the notebook and a description without files
 * is left over; without a row they belong to the trash. Putting a page back is the same way
 * backwards: files, row, and when the row is on disk, the description goes.
 *
 * Items leave the trash after the retention period by the [clock], or when the user says so. Low
 * storage never removes them: they are the only copy.
 */
class TrashStore(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    private val pageStore: PageStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    val clock: RetentionClock = RetentionClock(files.trashClock),
    private val earlier: EarlierStates = EarlierStates(files, clock),
    /** Name of a notebook of which nothing is known but a page in the trash. */
    private val foundTitle: () -> String = { "" },
) {
    private val documents = db.documentDao()
    private val pages = db.pageDao()
    private val recordings = db.recordingDao()
    private val search = db.searchDao()
    private val lock = Mutex()

    /** Two that read the trash one after the other also say so in that order, see [refresh]. */
    private val reading = Mutex()

    private val _items = MutableStateFlow<List<TrashItem>>(emptyList())

    /** Everything that can be put back, newest first. Filled by [refresh] and kept up to date from then on. */
    val items: StateFlow<List<TrashItem>> = _items

    /** Test hook: called at each [TrashStep]; throwing simulates a crash at that point. */
    internal var fault: ((TrashStep) -> Unit)? = null

    // ---------------------------------------------------------------- deleting

    /**
     * Takes the pages [ids] out of [docId] and into the trash. Ids of other documents are left
     * alone. A page with nothing on it goes for good, but can still be put back with the result.
     *
     * Nothing is deleted that could not be put back: a page whose newest ink or whose description
     * cannot be written stays ([PageDeletion.kept]). With [leaveOne] a document that would be
     * empty gets one such blank page in the same transaction.
     */
    suspend fun deletePages(docId: String, ids: Collection<String>, leaveOne: PageSpec? = null): PageDeletion =
        withContext(NonCancellable) { lock.withLock { delete(docId, ids.toSet(), leaveOne) }.also { refreshQuietly() } }

    private suspend fun delete(docId: String, ids: Set<String>, leaveOne: PageSpec?): PageDeletion {
        val document = documents.get(docId) ?: return PageDeletion(docId, emptyList())
        // A page never changes its document (a move gives it a new id), so this stays true below.
        val all = pages.getForDocument(docId)
        val wanted = all.filter { it.id in ids }
        if (wanted.isEmpty()) return PageDeletion(docId, emptyList())
        withContext(io) { clock.observe() }
        val order = all.map { it.id }
        val blank = if (leaveOne != null && wanted.size == all.size) newId() else null
        val now = System.currentTimeMillis()

        val described = ArrayList<TrashItem>()
        for (page in wanted) {
            // What is on the page belongs into its file before the file is all there is.
            if (!pageStore.flush(page.id)) continue
            described += describe(document, page.id, order, blank, now) ?: continue
        }
        fault?.invoke(TrashStep.DESCRIBED)
        // Ink that was finished in the meantime (the page is open in a second window).
        val going = described.mapNotNull { item ->
            when {
                !pageStore.flush(item.id) -> null.also { withContext(io) { remove(item.folder) } }
                item.folder != null -> item
                // there was nothing on it, but now there may be something
                else -> describe(document, item.id, order, blank, now)
            }
        }
        val kept = wanted.map { it.id } - going.map { it.id }.toSet()
        if (going.isEmpty()) return PageDeletion(docId, emptyList(), kept)

        val gone = going.map { it.id }
        // Nothing lies in the trash of a page with nothing on it: only a note tells that it is gone on purpose.
        val empty = going.filter { it.folder == null }.map { it.id }
        if (empty.isNotEmpty()) withContext(io) { files.notes.deleting(pages = empty.associateWith { docId }) }
        // An open page must not write its file back after it was deleted (pending or closing save).
        gone.forEach(pageStore::discard)
        try {
            db.withTransaction {
                pages.delete(gone)
                gone.forEach { search.deletePage(it) }
                search.deleteIndexStateForPages(gone)
                if (blank != null && leaveOne != null && kept.isEmpty()) pages.insert(listOf(blankPage(blank, docId, leaveOne, now)))
                renumber(docId, pages.getForDocument(docId).map { it.id })
                documents.refreshPageCount(docId)
                documents.touch(docId, now)
            }
        } catch (e: Exception) {
            // Still there: whoever has them open goes on writing on them.
            gone.forEach(pageStore::revive)
            withContext(io) {
                files.notes.forget(pages = empty)
                going.forEach { remove(it.folder) }
            }
            throw e
        }
        fault?.invoke(TrashStep.ROWS_GONE)
        // A page that was released a moment ago has finished closing before its files go.
        pageStore.awaitClosed()
        withContext(io) {
            // Never before the deletion is on disk: a power cut would bring back the page without
            // its ink. Until then the files stay in the notebook; [settle] moves them later.
            if (!CommitDurability.committedToDisk(db)) return@withContext
            for (item in going) if (item.folder == null) files.deletePageFiles(docId, item.id) else moveIn(docId, item)
        }
        return PageDeletion(docId, going, kept)
    }

    /** Writes the way back of a page to disk; null when that is not possible. An empty page needs no folder. */
    private suspend fun describe(document: DocumentEntity, pageId: String, order: List<String>, blank: String?, now: Long): TrashItem? {
        val page = pages.get(pageId) ?: return null
        val at = order.indexOf(pageId)
        val rows = db.safetyDao().getSearchText(pageId)
        val index = search.getIndexState(pageId)
        return withContext(io) {
            val record = TrashRecord(
                docId = document.id,
                deletedAt = now,
                document = document,
                page = page,
                before = order.subList(0, at).asReversed().take(NEIGHBOURS),
                after = order.drop(at + 1).take(NEIGHBOURS),
                assets = assetsOf(page),
                placeholder = blank,
            )
            if (isEmpty(page)) return@withContext TrashItem(record, null)
            keep(record, TrashedSearch(rows, index?.indexedModifiedAt, index?.language))
        }
    }

    private fun keep(record: TrashRecord, index: TrashedSearch?): TrashItem? {
        val folder = freeFolder(record.docId, record.id)
        return try {
            TrashFolder.write(folder, record, index)
            TrashItem(record, folder)
        } catch (e: IOException) {
            Log.w(TAG, "a deleted page could not be described and stays: ${e.javaClass.simpleName}")
            remove(folder)
            null
        }
    }

    /**
     * Takes a recording out of its notebook and into the trash. Returns null, and leaves it alone,
     * when it does not exist or its way back cannot be written.
     */
    suspend fun deleteRecording(id: String): TrashItem? = withContext(NonCancellable) {
        lock.withLock {
            val recording = recordings.get(id) ?: return@withLock null
            val document = documents.get(recording.docId) ?: return@withLock null
            val item = withContext(io) {
                clock.observe()
                val record = TrashRecord(recording.docId, System.currentTimeMillis(), document, recording = recording)
                // Without a sound there is only the row to put back.
                if (soundOf(record) == null) TrashItem(record, null) else keep(record, null)
            } ?: return@withLock null
            try {
                recordings.delete(id)
            } catch (e: Exception) {
                withContext(io) { remove(item.folder) }
                throw e
            }
            fault?.invoke(TrashStep.ROWS_GONE)
            withContext(io) { if (CommitDurability.committedToDisk(db)) moveIn(recording.docId, item) }
            item
        }.also { refreshQuietly() }
    }

    /** Returns when no deletion and no way back is under way: what the library says about a page then is true. */
    suspend fun awaitDone() = lock.withLock { }

    /**
     * The elements [ids] of the deleted page [pageId] are on another page again: when it is put back it
     * comes without them, and when there was nothing else on it it is gone for good.
     */
    suspend fun leaveOut(pageId: String, ids: LongArray) = withContext(NonCancellable) {
        lock.withLock {
            val item = withContext(io) { read() }.firstOrNull { it.page?.id == pageId } ?: return@withLock
            if (withContext(io) { !leaveOut(item, ids) }) removeForever(listOf(item))
        }
        refreshQuietly()
    }

    /** False when nothing is left of the page of [item]. A file that cannot be read whole stays as it is. */
    private fun leaveOut(item: TrashItem, ids: LongArray): Boolean {
        val page = item.page ?: return true
        // [deletePages] may have left the files with the notebook
        val file = item.pageFiles.firstOrNull { it.name.endsWith(DocumentFiles.PAGE_EXTENSION) } ?: files.pageFile(item.docId, page.id).takeIf { it.isFile } ?: return true
        if (NativeEngine.pageFileCheck(file.path, true) != NativeEngine.FILE_VALID) return true
        val handle = NativeEngine.pageOpen(file.path)
        try {
            if (!NativeEngine.spreadApply(handle, LongArray(0), 0f, ids, FloatArray(4))) return true
            files.before.keep(listOf(file))
            if (page.pdfAsset == null && NativeEngine.pageElementCount(handle, NativeEngine.KIND_ALL) == 0 && !earlier.has(item.docId, page.id)) return false
            NativeEngine.pageSave(handle)
        } finally {
            NativeEngine.pageClose(handle)
        }
        // its picture and what can be found in it are those of before
        val folder = item.folder ?: return true
        TrashFolder.write(folder, item.record.copy(page = page.copy(modifiedAt = System.currentTimeMillis(), thumbVersion = page.thumbVersion + 1)), null)
        return true
    }

    // ---------------------------------------------------------------- putting back

    /**
     * Puts pages and recordings back where they were: into their notebook (out of the trash with it,
     * if it is there; made again if it is gone), pages between the neighbours they had. An item that
     * is not in the trash any more is skipped.
     */
    suspend fun restore(items: Collection<TrashItem>): TrashRestored = withContext(NonCancellable) {
        lock.withLock {
            var result = TrashRestored()
            for ((docId, group) in items.groupBy { it.docId }) {
                val done = try {
                    putBack(docId, group)
                } catch (e: IOException) {
                    Log.w(TAG, "putting back failed: ${e.javaClass.simpleName}")
                    null
                } catch (e: RuntimeException) {
                    // The database refused (storage full).
                    Log.w(TAG, "putting back failed: ${e.javaClass.simpleName}")
                    null
                }
                if (done == null) withContext(io) { group.forEach { settle(it) } }
                result = TrashRestored(
                    result.pageIds + done?.pageIds.orEmpty(),
                    result.recordingIds + done?.recordingIds.orEmpty(),
                    result.failed + if (done == null) group.size else 0,
                )
            }
            result
        }.also { refreshQuietly() }
    }

    private suspend fun putBack(docId: String, group: List<TrashItem>): TrashRestored {
        // As they lie there now: something may have been left out since the list was read ([leaveOut]).
        val there = withContext(io) {
            group.filter { it.folder == null || File(it.folder, TrashFolder.ABOUT).isFile || contentOf(it.folder).isNotEmpty() }
                .map { item -> item.folder?.let(TrashFolder::read) ?: item }
        }
        val pageItems = there.filter { it.page != null }.sortedBy { it.page!!.position }
        val soundItems = there.filter { it.recording != null }
        val taken = pages.getMany(pageItems.map { it.id }).mapTo(HashSet()) { it.id }
        val takenSound = soundItems.map { it.id }.filterTo(HashSet()) { recordings.get(it) != null }
        // An empty page has no folder that says whether it came back already.
        val back = pageItems.filter { it.folder != null || it.id !in taken }
        if (back.isEmpty() && soundItems.isEmpty()) return TrashRestored()
        // A page of the same id is in the notebook (an older backup was restored): both stay.
        val rows = back.associateWith { item -> item.page!!.let { if (it.id in taken) it.copy(id = newId()) else it } }
        val sounds = soundItems.associateWith { item -> item.recording!!.let { if (it.id in takenSound) it.copy(id = newId()) else it } }

        val indexes = HashMap<TrashItem, TrashedSearch>()
        withContext(io) {
            for (item in back) {
                item.folder?.let { folder -> TrashFolder.readSearch(folder)?.let { indexes[item] = it } }
                moveOut(docId, item, rows.getValue(item).id)
            }
            for ((item, row) in sounds) {
                val from = File(item.folder ?: continue, row.fileName)
                val to = files.audioFile(docId, row.fileName)
                // File names are unique, so a file of that name is the same recording.
                if (from.isFile && !to.exists()) rename(from, to)
            }
            bringAssets(docId, there)
            DurableFiles.syncDirectory(files.pagesDir(docId))
            if (sounds.isNotEmpty()) DurableFiles.syncDirectory(files.audioDir(docId))
            there.forEach { item -> item.folder?.let(DurableFiles::syncDirectory) }
        }
        fault?.invoke(TrashStep.FILES_BACK)

        val placeholders = back.mapNotNull { it.record.placeholder }.distinct().mapNotNull { pages.get(it) }.filter { it.docId == docId && isUntouched(it) }
        val now = System.currentTimeMillis()
        db.withTransaction {
            val document = documents.get(docId)
            if (document == null) {
                val old = there.first().record.document
                val folder = old.folderId?.takeIf { db.folderDao().get(it) != null }
                documents.insert(old.copy(folderId = folder, trashedAt = null, pageCount = 0))
                search.replace(docId, "", SearchKind.TITLE, old.title, null)
            } else if (document.trashedAt != null) {
                documents.setTrashed(listOf(docId), null)
            }
            if (rows.isNotEmpty() && placeholders.isNotEmpty()) {
                pages.delete(placeholders.map { it.id })
                placeholders.forEach { search.deletePage(it.id) }
                search.deleteIndexStateForPages(placeholders.map { it.id })
            }
            val order = pages.getForDocument(docId).mapTo(ArrayList()) { it.id }
            for ((item, row) in rows) {
                order.add(placeOf(item.record, order), row.id)
                pages.insert(listOf(row.copy(docId = docId, position = order.size)))
                val index = indexes[item] ?: continue
                index.rows.forEach { search.insert(docId, row.id, it.kind, it.text, it.regions) }
                if (index.indexedModifiedAt != null && index.language != null) {
                    search.upsertIndexState(PageIndexStateEntity(row.id, docId, index.indexedModifiedAt, index.language))
                }
            }
            sounds.values.forEach { recordings.upsert(it) }
            if (order.isEmpty()) {
                // A notebook that comes back with only a recording needs a page to be opened.
                val old = there.first().record.document
                val spec = PageSpec(old.defaultWidth, old.defaultHeight, old.defaultTemplate, old.defaultPaperColor, old.defaultSpacing)
                val page = blankPage(newId(), docId, spec, now)
                pages.insert(listOf(page))
                order += page.id
            }
            renumber(docId, order)
            documents.refreshPageCount(docId)
            documents.touch(docId, now)
            // Last, and before it is certain: a note next to a row is taken back at the next start, but a
            // note without one would have the files deleted that are in the notebook again.
            files.notes.forget(documents = listOf(docId), pages = rows.values.map { it.id })
        }
        rows.values.forEach { pageStore.revive(it.id) }
        placeholders.forEach { pageStore.discard(it.id) }
        fault?.invoke(TrashStep.ROWS_BACK)
        withContext(io) {
            // The description goes when the row is on disk; left over, [settle] removes it.
            if (CommitDurability.committedToDisk(db)) {
                there.forEach { remove(it.folder) }
                sweepAssets(docId)
            }
        }
        return TrashRestored(rows.values.map { it.id }, sounds.values.map { it.id })
    }

    /** Behind the nearest page that was in front of it, else before the nearest one behind it, else at its old number. */
    private fun placeOf(record: TrashRecord, order: List<String>): Int {
        for (id in record.before) order.indexOf(id).let { if (it >= 0) return it + 1 }
        for (id in record.after) order.indexOf(id).let { if (it >= 0) return it }
        return (record.page?.position ?: order.size).coerceIn(0, order.size)
    }

    /** True when nothing was ever written on [page], which was only added in the place of deleted ones. */
    private suspend fun isUntouched(page: PageEntity): Boolean {
        if (page.modifiedAt != page.createdAt || page.pdfAsset != null) return false
        if (withContext(io) { files.pageFiles(page.docId, page.id) }.isNotEmpty()) return false
        if (!pageStore.isOpen(page.id)) return true
        return try {
            pageStore.withPage(page.docId, page.id) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_ALL) == 0 && !NativeEngine.pageIsDirty(it.handle) }
        } catch (e: IllegalStateException) {
            false
        }
    }

    // ---------------------------------------------------------------- deleting for good

    /** Deletes items for good. */
    suspend fun deleteForever(items: Collection<TrashItem>) = withContext(NonCancellable) {
        lock.withLock { removeForever(items) }
        refreshQuietly()
    }

    private suspend fun removeForever(items: Collection<TrashItem>) {
        // An older backup may have brought the page itself back in the meantime.
        val there = pages.getMany(items.filter { it.page != null }.map { it.id }).mapTo(HashSet()) { it.id }
        withContext(io) {
            // First: from here on nothing else tells that the page is gone on purpose.
            val gone = items.filter { it.page != null && it.id !in there }
            if (gone.isNotEmpty()) files.notes.deleting(pages = gone.associate { it.id to it.docId })
            val going = items.mapNotNull { takeAway(it.folder) }
            // Otherwise a power cut would bring them back into the trash, after it was emptied.
            going.mapNotNull { it.parentFile }.distinct().forEach(DurableFiles::syncDirectory)
            going.forEach(::clear)
            items.forEach { if (it.page != null && it.id !in there) earlier.forget(it.docId, it.id) }
            items.map { it.docId }.distinct().forEach(::sweepAssets)
        }
    }

    /** Deletes everything for good. */
    suspend fun empty() = deleteForever(withContext(io) { read() })

    /**
     * Deletes for good what was deleted before the date [before] and, as far as the device can
     * tell, really lies here for [retentionMs] ([RetentionClock]).
     */
    suspend fun expire(before: Long, retentionMs: Long) {
        val expired = withContext(io) {
            clock.observe()
            read().filter { it.deletedAt < before && clock.age(it.deletedAt) >= retentionMs }
        }
        if (expired.isNotEmpty()) deleteForever(expired)
    }

    // ---------------------------------------------------------------- order

    /**
     * Reads the trash again. One at a time: of two pages that are deleted right after each other, a
     * list that was read before the second one must not come last and leave it out.
     */
    suspend fun refresh() = reading.withLock {
        _items.value = withContext(io) { read() }
    }

    private suspend fun refreshQuietly() = refresh()

    /**
     * Runs [block], which exchanges the whole library and the trash with it, while nobody deletes
     * or puts back anything. The other trash has its own clock.
     */
    internal suspend fun <T> exchange(block: suspend () -> T): T = lock.withLock {
        try {
            block()
        } finally {
            withContext(NonCancellable) {
                clock.reload()
                refreshQuietly()
            }
        }
    }

    /** Bytes of everything in the trash that is not part of a notebook any more. */
    fun sizeBytes(): Long = files.trashRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * The part of [settle] that cannot wait until the library is shown: a page that is in the
     * notebook although its files are in the trash (the storage lost the deletion) gets them back
     * before anybody can open it as an empty one. Normally one listing and one question to the database.
     */
    suspend fun settleReturned() = withContext(NonCancellable) {
        lock.withLock {
            withContext(io) {
                val folders = files.trashRoot.listFiles { f -> f.isDirectory }.orEmpty().flatMap { doc ->
                    doc.list().orEmpty().filter { it != ASSETS && !it.startsWith(GOING) }.map { File(doc, it) }
                }
                val present = folders.map { it.name }.chunked(SQL_CHUNK).flatMapTo(HashSet()) { ids -> db.safetyDao().getPagePlaces(ids).map { it.id } }
                folders.filter { it.name in present }.mapNotNull { readItem(it) }.forEach { settle(it) }
            }
        }
    }

    /**
     * Brings an interrupted deletion or restore to its end, see the class comment. Once per
     * process, before the library check looks for files that belong to nobody.
     */
    suspend fun settle() = withContext(NonCancellable) {
        lock.withLock {
            withContext(io) {
                files.trashRoot.listFiles { f -> f.isDirectory }?.forEach { doc ->
                    doc.listFiles { f -> f.isDirectory && f.name.startsWith(GOING) }?.forEach { DurableFiles.deleteTree(it) }
                    foldersOf(doc.name).forEach { mend(it) }
                }
                read().forEach { settle(it) }
                files.trashRoot.listFiles { f -> f.isDirectory }?.forEach { sweepAssets(it.name) }
            }
        }
        refresh()
    }

    /** Both copies of the record are there afterwards, and nothing that is not a deleted page or recording. */
    private suspend fun mend(folder: File) {
        if (TrashFolder.isWhole(folder) || TrashFolder.isOfLaterVersion(folder)) return
        val item = readItem(folder)
        if (item == null) {
            // Left by a deletion that was cut short before it began: the page is where it was.
            if (TrashFolder.contentOf(folder)?.isEmpty() == true) remove(folder)
            return
        }
        try {
            TrashFolder.write(folder, item.record, TrashFolder.readSearch(folder))
            Log.w(TAG, "the description of a deleted page was written again")
        } catch (e: IOException) {
            Log.w(TAG, "the description of a deleted page waits: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun settle(item: TrashItem) {
        val folder = item.folder ?: return
        val row = item.page?.let { pages.get(it.id)?.docId } ?: item.recording?.let { recordings.get(it.id)?.docId }
        if (row == null) {
            // Without a row the files belong here; the deletion may be younger than the last sync.
            val left = if (item.page != null) files.pageFiles(item.docId, item.id) else listOfNotNull(soundOf(item.record))
            if (left.isNotEmpty() && CommitDurability.flushLog(db)) moveIn(item.docId, item)
            return
        }
        if (row != item.docId) return
        val content = contentOf(folder)
        if (content.isEmpty()) {
            // The page is where it was (or back again), and its files are too.
            if (CommitDurability.flushLog(db)) remove(folder)
        } else if (item.page != null && files.pageFiles(item.docId, item.id).none { it.name == item.id + DocumentFiles.PAGE_EXTENSION }) {
            // The storage lost the deletion after all: the page must not stand there without its ink.
            moveOut(item.docId, item, item.id)
            bringAssets(item.docId, listOf(item))
            DurableFiles.syncDirectory(files.pagesDir(item.docId))
            remove(folder)
        }
    }

    /**
     * [docId] is about to be deleted for good and its rows are gone: what the trash holds of it
     * takes along the images and PDFs it needs, and the earlier states of all other pages go.
     * False when that failed; its folder must stay then. Blocking.
     */
    internal suspend fun detach(docId: String): Boolean = lock.withLock {
        val items = read(docId)
        takeAssets(docId, items).also { taken -> if (taken) earlier.forgetDocument(docId, except = items.mapTo(HashSet()) { it.id }) }
    }

    private suspend fun takeAssets(docId: String, items: List<TrashItem>): Boolean {
        if (items.isEmpty()) return true
        items.forEach { settle(it) }
        val stillInside = items.any { item -> if (item.page != null) files.pageFiles(docId, item.id).isNotEmpty() else soundOf(item.record) != null }
        if (stillInside) return false
        val assets = File(files.peekDocDir(docId), "assets")
        val names = items.map { neededBy(it) }
        val needed = if (null in names) assets.list().orEmpty().toList() else names.flatMap { it.orEmpty() }.distinct()
        val target = File(files.trashDir(docId), ASSETS)
        val present = needed.map { File(assets, it) }.filter { it.isFile }
        if (present.isEmpty()) return true
        DurableFiles.makeDirectory(target)
        val moved = present.all { from -> File(target, from.name).let { it.isFile || DurableFiles.rename(from, it) } }
        DurableFiles.syncDirectory(target)
        return moved
    }

    // ---------------------------------------------------------------- files

    /** Renames everything the notebook still has of [item] into the trash. What cannot be moved stays where it is. */
    private fun moveIn(docId: String, item: TrashItem) {
        val folder = item.folder ?: return
        val from = if (item.page != null) files.pageFiles(docId, item.id) else listOfNotNull(soundOf(item.record))
        if (from.isEmpty()) return
        for (file in from) {
            val to = File(folder, file.name)
            when {
                // Leftovers of interrupted saves are not worth keeping: a page file is only replaced by a complete one.
                DocumentFiles.TEMP_MARKER in file.name -> DurableFiles.delete(file)
                !to.exists() -> DurableFiles.rename(file, to)
                sameBytes(file, to) -> DurableFiles.delete(file)
                // Both stay; the one that comes second under the name of a file that was set aside.
                else -> DurableFiles.rename(file, freeName(File(folder, "${file.name}${DocumentFiles.DAMAGED_MARKER}${file.lastModified()}")))
            }
        }
        DurableFiles.syncDirectory(folder)
        DurableFiles.syncDirectory(from.first().parentFile!!)
    }

    /** Renames the page files of [item] back into the notebook, as page [pageId]. */
    private fun moveOut(docId: String, item: TrashItem, pageId: String) {
        val folder = item.folder ?: return
        val dir = files.pagesDir(docId)
        for (file in contentOf(folder)) {
            val to = File(dir, pageId + file.name.removePrefix(item.id))
            // Nothing belongs there; whatever it is, it is not overwritten.
            if (to.exists()) rename(to, freeName(File(dir, "$pageId${DocumentFiles.PAGE_EXTENSION}${DocumentFiles.DAMAGED_MARKER}${System.currentTimeMillis()}")))
            rename(file, to)
        }
    }

    private fun rename(from: File, to: File) {
        if (!DurableFiles.rename(from, to)) throw IOException("could not move ${from.name}")
    }

    /** Images and PDFs that went into the trash with their notebook come back with the first page that shows them. */
    private fun bringAssets(docId: String, items: List<TrashItem>) {
        val kept = File(files.trashDir(docId), ASSETS)
        val known = items.map { if (kept.isDirectory) neededBy(it) else it.record.assets ?: if (it.page != null) null else emptyList() }
        val names = if (null in known) kept.list().orEmpty().toList() else known.flatMap { it.orEmpty() }
        for (name in names.distinct()) {
            val to = files.assetFile(docId, name).let { if (it.parentFile == kept) File(files.assetsDir(docId), name) else it }
            if (to.isFile) continue
            val from = File(kept, name)
            if (from.isFile) rename(from, to) else files.ensureAsset(docId, name)
        }
        if (names.isNotEmpty()) DurableFiles.syncDirectory(files.assetsDir(docId))
    }

    /** The images and PDFs [item] and its earlier states show; null when they cannot be told. */
    private fun neededBy(item: TrashItem): Collection<String>? {
        if (item.page == null) return emptyList()
        return (item.record.assets ?: return null) + (earlier.assetsOf(item.docId, item.id) ?: return null)
    }

    /** Images and PDFs of a notebook that is gone go with the last thing that needed them. */
    private fun sweepAssets(docId: String) {
        val dir = files.trashDir(docId)
        val children = dir.listFiles() ?: return
        if (children.any { it.isDirectory && it.name != ASSETS }) return
        DurableFiles.deleteTree(dir)
    }

    /** The sound of a recording that is still in the folder of the notebook. */
    private fun soundOf(record: TrashRecord): File? =
        record.recording?.let { File(File(files.peekDocDir(record.docId), "audio"), it.fileName) }?.takeIf { it.isFile }

    /** Removes a folder of the trash in one step, so that no half of it is ever taken for a page. */
    private fun remove(folder: File?) {
        takeAway(folder)?.let(::clear)
    }

    /** The first half of [remove], after which it is no part of the trash any more. */
    private fun takeAway(folder: File?): File? {
        if (folder == null || !folder.isDirectory) return null
        val going = freeName(File(folder.parentFile, GOING + folder.name))
        return if (DurableFiles.rename(folder, going)) going else folder
    }

    private fun clear(folder: File) {
        DurableFiles.deleteTree(folder)
        folder.parentFile?.let { if (it.list().isNullOrEmpty()) DurableFiles.delete(it) }
    }

    private fun freeFolder(docId: String, id: String): File = freeName(File(files.trashDir(docId), id))

    /** [file], or the same name with a number when there is something already. */
    private fun freeName(file: File): File {
        if (!file.exists()) return file
        var n = 2
        while (true) {
            val next = File(file.parentFile, "${file.name}-${n++}")
            if (!next.exists()) return next
        }
    }

    private fun contentOf(folder: File): List<File> = TrashFolder.contentOf(folder).orEmpty()

    private suspend fun read(): List<TrashItem> =
        files.trashRoot.listFiles { f -> f.isDirectory }.orEmpty().flatMap { read(it.name) }.sortedByDescending { it.deletedAt }

    private suspend fun read(docId: String): List<TrashItem> = foldersOf(docId).mapNotNull { readItem(it) }

    private fun foldersOf(docId: String): List<File> =
        files.trashDir(docId).listFiles { f -> f.isDirectory && f.name != ASSETS && !f.name.startsWith(GOING) }.orEmpty().toList()

    /** What lies in [folder]; made from the files in it when no description can be read. */
    private suspend fun readItem(folder: File): TrashItem? {
        TrashFolder.read(folder)?.let { return it }
        if (contentOf(folder).isEmpty() || TrashFolder.isOfLaterVersion(folder)) return null
        val docId = folder.parentFile?.name ?: return null
        val document = documents.get(docId)
            ?: SafetyFile.read(files.descriptionFile(docId), NotebookDescription.serializer())?.takeIf { it.id == docId }?.document()
            ?: foldersOf(docId).firstNotNullOfOrNull { TrashFolder.read(it)?.record?.document }
        return TrashFolder.again(folder, document, foundTitle)
    }

    /** True when there is nothing on [page] that anybody could miss. Blocking. */
    private fun isEmpty(page: PageEntity): Boolean {
        // A page that was cleared before it was deleted: what was on it is in its earlier states.
        if (page.pdfAsset != null || earlier.has(page.docId, page.id)) return false
        val all = files.pageFiles(page.docId, page.id)
        if (all.isEmpty()) return true
        val file = all.firstOrNull { it.name == page.id + DocumentFiles.PAGE_EXTENSION } ?: return false
        if (all.any { DocumentFiles.DAMAGED_MARKER in it.name }) return false
        return try {
            NativeEngine.pageFileCheck(file.path, true) == NativeEngine.FILE_VALID && elementsIn(file) == 0
        } catch (e: IllegalStateException) {
            false
        } catch (e: LinkageError) {
            false
        }
    }

    private fun elementsIn(file: File): Int {
        val handle = NativeEngine.pageOpen(file.absolutePath)
        try {
            return NativeEngine.pageElementCount(handle, NativeEngine.KIND_ALL)
        } finally {
            NativeEngine.pageClose(handle)
        }
    }

    /** The assets [page] shows, in any file that is kept for it; null when one of them cannot be read. */
    private fun assetsOf(page: PageEntity): List<String>? = try {
        val names = LinkedHashSet<String>()
        page.pdfAsset?.let { names += it }
        var complete = true
        for (file in files.pageFiles(page.docId, page.id)) {
            // The log has nothing the page file does not have: the page was saved for this.
            if (DocumentFiles.TEMP_MARKER in file.name || file.name.endsWith(DocumentFiles.LOG_SUFFIX)) continue
            if (NativeEngine.pageFileCheck(file.path, true) == NativeEngine.FILE_VALID) names += imageAssetsOf(file) else complete = false
        }
        if (complete) names.toList() else null
    } catch (e: IllegalStateException) {
        null
    } catch (e: LinkageError) {
        null
    }

    private fun blankPage(id: String, docId: String, spec: PageSpec, now: Long) = PageEntity(
        id, docId, 0, spec.width, spec.height, spec.template, spec.paperColor, spec.spacing, createdAt = now, modifiedAt = now,
    )

    private suspend fun renumber(docId: String, order: List<String>) {
        val now = pages.getForDocument(docId).associate { it.id to it.position }
        order.forEachIndexed { index, id -> if (now[id] != index) pages.setPosition(id, index) }
    }

    internal companion object {
        private const val TAG = "TrashStore"
        const val ASSETS = "assets"

        /** In front of the name of a folder that is being deleted for good. */
        const val GOING = ".going-"

        /** Neighbours a page remembers on either side: enough to find its place when most of them are gone too. */
        private const val NEIGHBOURS = 50
        private const val SQL_CHUNK = 500
    }
}
