package de.finnbusse.betternotes.feature.library.goodnotes

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.ImportResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Why one file of an export was not imported. */
enum class GoodNotesFailure { PASSWORD_PROTECTED, DAMAGED, NOT_A_PDF, GOODNOTES_FORMAT, OUT_OF_SPACE, UNSAFE_NAME }

/** A file that was not imported; [path] is its place inside the export. */
data class FailedFile(val path: String, val reason: GoodNotesFailure)

/** Outcome of an import run (also of a cancelled one, up to the cancel). */
data class ImportSummary(
    val imported: Int = 0,
    val skipped: Int = 0,
    val failed: List<FailedFile> = emptyList(),
)

/** What a run is doing right now. */
sealed interface ImportProgress {
    /** Listing the export (reading through the zip once). */
    data object Scanning : ImportProgress

    /** [done] of [total] PDFs handled; [current] is the file being imported. */
    data class Importing(val done: Int, val total: Int, val current: String?) : ImportProgress
}

/** Counts of a run so far; read after a cancel to report what was done. */
internal class ImportTally {
    var imported = 0
    var skipped = 0
    val failed = ArrayList<FailedFile>()

    fun summary() = ImportSummary(imported, skipped, failed.toList())
}

/**
 * Imports a GoodNotes PDF export: recreates its folders as library folders (reusing folders of
 * the same name at the same place) and imports each PDF as a PDF document named after the file.
 *
 * Safe by construction:
 * - files are streamed into the cache one at a time; nothing is loaded into memory;
 * - free space is checked before the run and before and while copying each file;
 * - one failing file is reported and the run goes on;
 * - a cancelled or killed run leaves only complete documents (see [ImportLedger]), and never
 *   removes one that is complete;
 * - a document already imported from the same path with the same size is skipped.
 */
internal class GoodNotesImporter(
    private val app: AppContainer,
    private val pdf: DefaultPdfImporter = DefaultPdfImporter(app),
    private val ledger: ImportLedger = ImportLedger(File(app.context.filesDir, LEDGER_FILE)),
    private val freeBytes: () -> Long = { app.context.filesDir.usableSpace },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val library = app.library
    private val staging = File(app.context.cacheDir, "goodnotes-import")

    /** Deletes documents a killed import left unfinished. Call while no import runs. */
    suspend fun recoverInterrupted() {
        val pending = ledger.pending
        if (pending.isEmpty()) return
        withContext(NonCancellable) {
            for (id in pending) {
                val doc = library.getDocument(id) ?: continue
                // Never touch a document the user has opened since (it could hold their notes), nor
                // one whose import finished without the ledger having noted it: only its entry is
                // made up for. When that cannot be told, it stays.
                val complete = doc.lastOpenedAt != null || runCatching { pdf.completeImport(id) }.getOrDefault(true)
                if (complete) withContext(io) { runCatching { ledger.completePending(id) } } else runCatching { library.deleteDocumentsPermanently(listOf(id)) }
            }
            withContext(io) {
                runCatching { ledger.clearPending(pending) }
                staging.listFiles()?.forEach { it.delete() }
            }
        }
    }

    /** Imports [source] into the folder [target] (null = top level); its own folders are made in there. */
    suspend fun run(source: ImportSource, tally: ImportTally, target: String? = null, onProgress: (ImportProgress) -> Unit) {
        recoverInterrupted()
        onProgress(ImportProgress.Scanning)
        val entries = withContext(io) { source.scan() }

        val queue = LinkedHashMap<String, SourceEntry>()
        for (entry in entries) {
            when (entry.kind) {
                EntryKind.UNSAFE -> tally.failed += FailedFile(entry.key, GoodNotesFailure.UNSAFE_NAME)
                EntryKind.GOODNOTES -> tally.failed += FailedFile(entry.key, GoodNotesFailure.GOODNOTES_FORMAT)
                EntryKind.OTHER -> tally.failed += FailedFile(entry.key, GoodNotesFailure.NOT_A_PDF)
                EntryKind.PDF -> when {
                    // The same path twice in one archive: the first one counts.
                    entry.key in queue -> tally.skipped++
                    entry.size > SourceNames.MAX_ENTRY_BYTES -> tally.failed += FailedFile(entry.key, GoodNotesFailure.DAMAGED)
                    !source.always && alreadyImported(entry) -> tally.skipped++
                    else -> queue[entry.key] = entry
                }
            }
        }
        val total = queue.size
        if (total == 0) return
        if (freeBytes() < RESERVE_BYTES) {
            queue.values.forEach { tally.failed += FailedFile(it.key, GoodNotesFailure.OUT_OF_SPACE) }
            return
        }

        val folders = Folders(target?.takeIf { id -> library.getFolders().any { it.id == id } })
        val visited = HashSet<String>()
        var done = 0
        onProgress(ImportProgress.Importing(0, total, queue.values.first().name))
        try {
            try {
                source.read(queue.keys) { got, input ->
                    val entry = queue[got.key] ?: return@read
                    if (!visited.add(entry.key)) return@read
                    onProgress(ImportProgress.Importing(done, total, entry.name))
                    importOne(entry, input, folders, tally)
                    done++
                    onProgress(ImportProgress.Importing(done, total, null))
                }
            } catch (e: SourceException) {
                // The archive broke off part-way; whatever was not reached is reported below.
            }
            // Files listed in the first pass that the second pass did not find (archive changed or damaged).
            for (entry in queue.values) {
                if (entry.key !in visited) tally.failed += FailedFile(entry.key, GoodNotesFailure.DAMAGED)
            }
        } finally {
            withContext(NonCancellable) { folders.removeUnused() }
        }
    }

    private suspend fun alreadyImported(entry: SourceEntry): Boolean {
        val docId = ledger.documentFor(ImportLedger.key(entry)) ?: return false
        return library.getDocument(docId) != null
    }

    private suspend fun importOne(entry: SourceEntry, input: InputStream, folders: Folders, tally: ImportTally) {
        fun fail(reason: GoodNotesFailure) {
            tally.failed += FailedFile(entry.key, reason)
        }
        if (freeBytes() < entry.size.coerceAtLeast(0) * 2 + RESERVE_BYTES) return fail(GoodNotesFailure.OUT_OF_SPACE)

        val temp = File(staging, "${newId()}.pdf")
        val copied = try {
            withContext(io) {
                staging.mkdirs()
                copy(input, temp)
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable + io) { temp.delete() }
            throw e
        }
        if (copied != null) {
            withContext(NonCancellable + io) { temp.delete() }
            return fail(copied)
        }

        val folderId = folders.idFor(entry.path)
        var created: String? = null
        val result = try {
            pdf.importStagedFile(
                staged = temp,
                title = SourceNames.title(entry.name),
                folderId = folderId,
                onCreated = { id ->
                    created = id
                    withContext(io) { ledger.addPending(id, ImportLedger.key(entry)) }
                },
            )
        } catch (e: CancellationException) {
            // The PDF importer has removed the unfinished document already.
            withContext(NonCancellable + io) { created?.let { runCatching { ledger.clearPending(listOf(it)) } } }
            throw e
        }
        when (result) {
            is ImportResult.Success -> {
                val time = entry.modifiedAt?.takeIf { it in 1..System.currentTimeMillis() }
                if (time != null) library.setDocumentTimes(result.docId, time, time)
                // The document is complete either way; a ledger that cannot be written only means
                // a later run may import this file again.
                withContext(NonCancellable + io) { runCatching { ledger.complete(ImportLedger.key(entry), result.docId) } }
                tally.imported++
            }
            is ImportResult.Failed -> {
                withContext(NonCancellable + io) { created?.let { runCatching { ledger.clearPending(listOf(it)) } } }
                fail(
                    when (result.reason) {
                        ImportFailure.PASSWORD_PROTECTED -> GoodNotesFailure.PASSWORD_PROTECTED
                        ImportFailure.UNREADABLE -> GoodNotesFailure.DAMAGED
                        ImportFailure.IO -> if (freeBytes() < RESERVE_BYTES) GoodNotesFailure.OUT_OF_SPACE else GoodNotesFailure.DAMAGED
                    },
                )
            }
        }
    }

    /**
     * Copies one file into [target]; returns null on success or why it cannot be imported.
     * Checks the PDF signature, the size limit and the free space while it goes.
     */
    private suspend fun copy(input: InputStream, target: File): GoodNotesFailure? {
        val buffer = ByteArray(COPY_BUFFER)
        var total = 0L
        var sinceCheck = 0L
        try {
            target.outputStream().use { out ->
                // The signature has to appear within the first KiB (PDF 1.7, 7.5.2 allows leading junk).
                var head = 0
                while (head < SIGNATURE_WINDOW) {
                    val read = input.read(buffer, head, SIGNATURE_WINDOW - head)
                    if (read < 0) break
                    head += read
                }
                if (!hasPdfSignature(buffer, head)) return GoodNotesFailure.NOT_A_PDF
                out.write(buffer, 0, head)
                total = head.toLong()
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    total += read
                    sinceCheck += read
                    if (total > SourceNames.MAX_ENTRY_BYTES) return GoodNotesFailure.DAMAGED
                    if (sinceCheck >= SPACE_CHECK_BYTES) {
                        sinceCheck = 0
                        currentCoroutineContext().ensureActive()
                        if (freeBytes() < RESERVE_BYTES) return GoodNotesFailure.OUT_OF_SPACE
                    }
                }
            }
        } catch (e: IOException) {
            return if (freeBytes() < RESERVE_BYTES) GoodNotesFailure.OUT_OF_SPACE else GoodNotesFailure.DAMAGED
        }
        return null
    }

    /** Library folders for export paths; folders made by this run that stay empty are removed again. */
    private inner class Folders(private val target: String?) {
        private var all: MutableList<FolderEntity>? = null
        private val cache = HashMap<List<String>, String>()
        private val created = ArrayList<String>()

        suspend fun idFor(path: List<String>): String? {
            if (path.isEmpty()) return target
            cache[path]?.let { return it }
            val parent = idFor(path.dropLast(1))
            val folders = all ?: library.getFolders().toMutableList().also { all = it }
            val name = path.last().trim()
            val id = folders.firstOrNull { it.parentId == parent && it.name.trim() == name }?.id
                ?: library.createFolder(name, parent).also {
                    folders += it
                    created += it.id
                }.id
            cache[path] = id
            return id
        }

        suspend fun removeUnused() {
            for (id in created.asReversed()) {
                runCatching {
                    val hasChildren = library.getFolders().any { it.parentId == id }
                    if (!hasChildren && library.countDocumentsInFolder(id) == 0) library.deleteFolder(id)
                }
            }
        }
    }

    internal companion object {
        const val LEDGER_FILE = "goodnotes-import.json"

        /** Space always left free so notes can still be saved while and after importing. */
        const val RESERVE_BYTES = 100L shl 20

        const val COPY_BUFFER = 64 * 1024
        const val SIGNATURE_WINDOW = 1024
        const val SPACE_CHECK_BYTES = 8L shl 20

        fun hasPdfSignature(bytes: ByteArray, length: Int): Boolean {
            val signature = "%PDF-".toByteArray()
            for (start in 0..length - signature.size) {
                var match = true
                for (i in signature.indices) {
                    if (bytes[start + i] != signature[i]) {
                        match = false
                        break
                    }
                }
                if (match) return true
            }
            return false
        }
    }
}
