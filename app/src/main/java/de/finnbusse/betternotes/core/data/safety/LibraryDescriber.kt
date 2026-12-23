package de.finnbusse.betternotes.core.data.safety

import android.util.Log
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.TagEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/**
 * Writes the descriptions the library can be rebuilt from: `docs/<id>/notebook.json` for every
 * document ([NotebookDescription]) and `library.json` for folders and tags ([LibraryDescription]).
 * It is the only one who writes them, always from the database, and nobody reads them in normal
 * operation.
 *
 * - [watch] follows the database: when it has been quiet for [QUIET_MS], or after [BUSY_MS] if it
 *   never is, the documents that changed are described anew. What a save changes with every stroke
 *   (times, sizes) waits up to [SOFT_MS], or for [flush] when the app leaves the screen, so that
 *   writing with the pen causes a look at the tables now and then, one small file every few minutes
 *   and nothing else.
 * - What was described is remembered in [memory], so that a start of the app reads and writes
 *   nothing for a library that did not change. A library of an older version of the app has no
 *   descriptions: the first pass writes them all, one after the other with pauses ([PACE_MS]).
 * - It writes only while the database is known to be the library's ([trusted]): never from one that
 *   is empty because the real one was damaged. And it never brings back the folder of a document
 *   that is being deleted.
 *
 * A description that cannot be written (full storage) is tried again with the next change.
 */
class LibraryDescriber(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    /** Held while a restore exchanges the library. */
    private val restoreLock: Mutex,
    /** Remembers what was described (outside the library, only to save work). */
    private val memory: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val lost: LostPages = LostPages(files),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val quiet: Long = QUIET_MS,
    private val busy: Long = BUSY_MS,
    /** A number no description is below when [memory] is lost: the highest anybody else knows of. */
    private val floor: () -> Long = { 0 },
) {
    /** What a document looked like when it was described: [hard] must not be lost, [soft] is worth less. */
    @Serializable
    internal data class Seen(val hard: Long, val soft: Long)

    @Serializable
    internal data class Memory(val library: String, val shelf: Long, val documents: Map<String, Seen>, val revision: Long = 0)

    /** True once the database is known to hold the library, see [LibrarySafety]. */
    @Volatile
    var trusted: Boolean = false

    private val pass = Mutex()
    private var seen: MutableMap<String, Seen>? = null
    private var shelf: Long? = null
    private var library = ""
    private val writtenAt = HashMap<String, Long>()
    private var remembered: Memory? = null

    /** The last number given to a description ([NotebookDescription.revision]). */
    @Volatile
    private var revision = 0L

    /** Descriptions written since the start of the process, and looks at the tables (measured in tests). */
    @Volatile
    internal var writes = 0
        private set

    @Volatile
    internal var looks = 0
        private set

    /** Follows the database until it is cancelled. */
    suspend fun watch() = coroutineScope {
        val changes = Channel<Unit>(Channel.CONFLATED)
        launch {
            db.invalidationTracker.createFlow("folders", "documents", "pages", "tags", "document_tags", "recordings").collect { changes.trySend(Unit) }
        }
        for (change in changes) {
            // One look for everything that comes in a row: while the pen writes, each save is a change.
            withTimeoutOrNull(busy) {
                while (withTimeoutOrNull(quiet) { changes.receive() } != null) Unit
            }
            look()
        }
    }

    /** Describes what must not be lost; the small things of a document only now and then. */
    internal suspend fun look() = describe(force = false)

    /** Describes everything that changed, also the small things: the app may be gone in a moment. */
    suspend fun flush() = describe(force = true)

    /** Every description written so far has this number or a lower one, every later one a higher. Reads one small file at most. */
    fun lastRevision(): Long = revision.takeIf { it > 0 } ?: SafetyFile.read(memory, Memory.serializer())?.revision ?: floor()

    private suspend fun describe(force: Boolean) = withContext(io) {
        pass.withLock {
            if (!trusted) return@withLock
            try {
                describeChanges(force)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "the library could not be described: ${e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun describeChanges(force: Boolean) {
        // Read first: whatever is deleted from here on has a higher number than the descriptions.
        val notes = files.notes.read()
        val name = notes.library.ifEmpty { files.notes.library().orEmpty() }
        val first = seen == null || name != library
        looks++
        if (first) recall(name)
        val known = seen!!

        val folders = db.folderDao().getAll()
        val tags = db.safetyDao().getTags()
        val now = shelfOf(name, folders, tags)
        if (now != shelf || (first && !files.libraryDescriptionFile.isFile)) {
            restoreLock.withLock {
                if (trusted && writeShelf(LibraryDescription(folders.map(::folderLine), tags.map(::tagLine), name, notes.number))) shelf = now
            }
        }

        val folderById = folders.associateBy { it.id }
        val tagById = tags.associateBy { it.id }
        val tagsOf = db.safetyDao().getDocumentTags().groupBy({ it.docId }, { tagById[it.tagId] }).mapValues { (_, list) -> list.filterNotNull().sortedBy { it.id } }
        val recordings = db.safetyDao().getRecordings().groupBy { it.docId }
        val sums = db.safetyDao().getPageSums().associateBy { it.docId }
        val documents = db.safetyDao().getDocuments()
        for (document in documents) {
            val path = pathOf(document.folderId, folderById)
            val pages = sums[document.id]
            val state = Seen(
                hard = hash(
                    document.copy(modifiedAt = 0, lastOpenedAt = null, lastPageIndex = 0, viewState = null).toString(),
                    path.joinToString("/") { it.id + it.name + it.colorIndex },
                    tagsOf[document.id].orEmpty().toString(),
                    recordings[document.id].orEmpty().sortedBy { it.id }.toString(),
                    pages?.copy(modified = 0, versions = 0).toString(),
                ),
                soft = hash(document.modifiedAt, document.lastOpenedAt, document.lastPageIndex, document.viewState, pages?.modified, pages?.versions),
            )
            val before = known[document.id]
            val missing = first && !files.descriptionFile(document.id).isFile
            val due = when {
                before == null || missing || before.hard != state.hard -> true
                before.soft == state.soft -> false
                else -> force || clock() - (writtenAt[document.id] ?: -SOFT_MS) >= SOFT_MS
            }
            if (!due) continue
            val done = restoreLock.withLock { trusted && write(document, path, tagsOf[document.id].orEmpty(), notes.number) }
            if (done) {
                known[document.id] = state
                writtenAt[document.id] = clock()
            }
            // The many of a first pass leave the storage to the user in between.
            if (!force) delay(PACE_MS)
        }
        if (documents.size < known.size) known.keys.retainAll(documents.mapTo(HashSet()) { it.id })
        if (force || first) remember()
    }

    /** Returns false when [document] is gone meanwhile or its description could not be written. */
    private suspend fun write(document: DocumentEntity, path: List<FolderEntity>, tags: List<TagEntity>, notes: Long): Boolean {
        val pages = db.pageDao().getForDocument(document.id)
        val recordings = db.recordingDao().getForDocument(document.id)
        val found = PageFiles.of(files, document.id) ?: return false
        val target = files.descriptionFile(document.id)
        if (pages.any { !found.hasAny(it.id) }) {
            // A page that had something on it and has no file any more is remembered as such, not forgotten.
            val before = SafetyFile.read(target, NotebookDescription.serializer())
            before?.pages?.filter { it.content && !found.hasAny(it.id) }?.forEach { page ->
                // Asked again after the look at the files: they go only after the row of a deleted page.
                if (db.pageDao().get(page.id)?.docId == document.id && lost.mark(document.id, page.id)) found.add(page.id)
            }
        }
        val number = maxOf(revision + 1, System.currentTimeMillis())
        val description = describe(document, pages, path, tags, recordings, notes, number) { found.content(it) }
        // Whoever deletes a document's folder holds the same lock, after its row is gone.
        synchronized(files) {
            if (!trusted || !exists(document.id)) return false
            return try {
                SafetyFile.write(target, NotebookDescription.serializer(), description)
                revision = number
                writes++
                true
            } catch (e: IOException) {
                Log.w(TAG, "a description could not be written: ${e.javaClass.simpleName}")
                false
            }
        }
    }

    private fun exists(docId: String): Boolean = db.query("SELECT 1 FROM documents WHERE id = ?", arrayOf<Any?>(docId)).use { it.moveToFirst() }

    private fun writeShelf(description: LibraryDescription): Boolean = try {
        SafetyFile.write(files.libraryDescriptionFile, LibraryDescription.serializer(), description)
        true
    } catch (e: IOException) {
        Log.w(TAG, "folders and tags could not be described: ${e.javaClass.simpleName}")
        false
    }

    private fun recall(name: String) {
        val kept = SafetyFile.read(memory, Memory.serializer())
        revision = maxOf(revision, kept?.revision ?: floor())
        val before = kept?.takeIf { it.library == name && name.isNotEmpty() }
        library = name
        remembered = before
        shelf = before?.shelf
        seen = before?.documents.orEmpty().toMutableMap()
        writtenAt.clear()
    }

    private fun remember() {
        val now = Memory(library, shelf ?: 0, seen.orEmpty().toMap(), revision)
        if (now == remembered) return
        try {
            SafetyFile.write(memory, Memory.serializer(), now)
            remembered = now
        } catch (e: IOException) {
            Log.w(TAG, "what was described could not be remembered: ${e.javaClass.simpleName}")
        }
    }

    private fun shelfOf(name: String, folders: List<FolderEntity>, tags: List<TagEntity>): Long =
        hash(name, folders.sortedBy { it.id }, tags.sortedBy { it.id })

    companion object {
        private const val TAG = "LibraryDescriber"

        /** A change is described this long after it, together with everything that came with it. */
        const val QUIET_MS = 5_000L

        /** And after this long when the changes do not end, as while writing without a pause. */
        const val BUSY_MS = 60_000L

        /** Changed times and sizes alone wait this long at most while the app is used. */
        const val SOFT_MS = 5 * 60_000L

        /** Pause after each description that is written while the app is used. */
        const val PACE_MS = 25L

        internal fun folderLine(folder: FolderEntity) =
            FolderLine(folder.id, folder.parentId, folder.name, folder.colorIndex, folder.createdAt, folder.modifiedAt)

        /** The folders [folderId] lies in with itself, outermost first. */
        internal fun pathOf(folderId: String?, all: Map<String, FolderEntity>): List<FolderEntity> {
            val path = ArrayDeque<FolderEntity>()
            var next = folderId?.let(all::get)
            while (next != null && next !in path) {
                path.addFirst(next)
                next = next.parentId?.let(all::get)
            }
            return path
        }

        /** The same for the same values in every process (FNV-1a over what they print). */
        internal fun hash(vararg parts: Any?): Long {
            var h = -0x340d631b7bdddcdbL
            for (part in parts) {
                for (c in part.toString()) h = (h xor c.code.toLong()) * 0x100000001b3L
                h = (h xor 0x1f) * 0x100000001b3L
            }
            return h
        }
    }
}
