package de.finnbusse.betternotes.core.data

import android.util.Log
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.engine.NativeEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

/** A page the library check has something to say about. */
data class PageRef(val docId: String, val pageId: String)

/** A file of a document that the database refers to ([name] inside the document's `assets` or `audio` folder). */
data class FileRef(val docId: String, val name: String)

/**
 * What [LibraryCheck] found. The check only looks: nothing is repaired, moved or deleted by it.
 * A page that is listed here is handled when it is opened (`PageStore`, `docs/DATA-SAFETY.md`).
 */
data class IntegrityReport(
    val checkedAt: Long,
    /** Document rows, including the trash. */
    val documents: Int,
    /** Page rows. Pages nobody wrote on have no file; that is normal. */
    val pages: Int,
    /** Page files found for those rows. */
    val pageFiles: Int,
    /** How many of them were read and verified completely (the others: header and size only). */
    val verifiedPageFiles: Int,
    /** Pages whose file cannot be read and that have no readable previous generation: they open read-only. */
    val damagedPages: List<PageRef>,
    /** Pages whose file is damaged or gone but whose previous generation is intact: restored when opened. */
    val restorablePages: List<PageRef>,
    /** Pages written by a newer version of the app: read-only until the app is updated. */
    val newerPages: List<PageRef>,
    /** Pages whose file exists but an I/O error kept it from being read just now. */
    val unreadablePages: List<PageRef>,
    /** PDF files that pages use as their background and that are not in the document's assets. */
    val missingPdfFiles: List<FileRef>,
    /** Recordings whose audio file is gone. */
    val missingRecordings: List<FileRef>,
    /** Folders below `docs/` without a document row (kept; left by an interrupted import or deletion). */
    val orphanDocumentDirs: List<String>,
    /** Page files of existing documents without a page row (kept). */
    val orphanPageFiles: Int,
    /** Damaged page files that were set aside earlier (`*.damaged-<time>`) and are still kept. */
    val keptDamagedFiles: Int,
    /** Free bytes on the volume of the library. */
    val freeBytes: Long,
    /**
     * Pages without any file although the search index still holds what was written on them: they
     * open empty. A page the index does not know cannot be told from one nobody wrote on.
     */
    val missingPages: List<PageRef> = emptyList(),
) {
    /** What the user should be told about, by kind. */
    internal val problems: List<List<Any>>
        get() = listOf(damagedPages, newerPages, unreadablePages, missingPages, missingPdfFiles, missingRecordings)

    /** True when the user should be told ([IntegrityEvent.LibraryCheck]). */
    val hasProblems: Boolean get() = problems.any { it.isNotEmpty() }
}

/**
 * The check of the library that runs once after the app started (`BetterNotesApp`) and after every
 * file was read on the charger (`Upkeep`), off the main thread: compares the database with the
 * files and looks at every page file.
 *
 * - Every page file gets the quick test (header and size: finds empty, cut off and foreign
 *   files). Files changed during the last [FULL_VERIFY_DAYS] days, the newest [FULL_VERIFY_MAX]
 *   at most, are read and verified completely (checksum), because the last writes are the ones a
 *   crash or power loss can have hit. What was read since is not read again ([suspects]).
 * - It reports and never repairs or deletes: findings go to [report] and, when the user should
 *   know, to [IntegrityEvents] as [IntegrityEvent.LibraryCheck]; little free storage is reported
 *   as [IntegrityEvent.StorageLow].
 */
class LibraryCheck(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    private val integrity: IntegrityEvents,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** `NativeEngine.pageFileCheck`; replaced in tests. */
    private val checkFile: (path: String, full: Boolean) -> Int = { path, full -> NativeEngine.pageFileCheck(path, full) },
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * Sees to it that all page files which are [PageFile.due] are read completely, and returns the
     * paths of those it cannot vouch for, also of others it knows to be damaged: this looks closely
     * at them. Alone it knows nothing and reads them all itself.
     */
    private val suspects: (List<PageFile>) -> Set<String> = { files -> files.filter { it.due }.mapTo(HashSet()) { it.file.path } },
) {
    /** The file of a page; [due]: it is new enough to be verified completely. */
    class PageFile(val docId: String, val file: File, val due: Boolean)

    private val _report = MutableStateFlow<IntegrityReport?>(null)

    /** The result of the last [run]; null until the first check has finished. */
    val report: StateFlow<IntegrityReport?> = _report

    /** Checks the library and publishes the result. Safe to call again at any time. */
    suspend fun run(): IntegrityReport = withContext(io) {
        val report = inspect()
        val before = _report.value
        _report.value = report
        // What was told since the app was started is not told again.
        if (report.hasProblems && report.problems != before?.problems) integrity.report(IntegrityEvent.LibraryCheck(report))
        if (report.freeBytes in 0 until LOW_STORAGE_BYTES) integrity.report(IntegrityEvent.StorageLow(report.freeBytes))
        if (report.hasProblems || report.restorablePages.isNotEmpty()) {
            Log.w(
                TAG,
                "library check: ${report.damagedPages.size} damaged, ${report.restorablePages.size} restorable, " +
                    "${report.newerPages.size} newer, ${report.unreadablePages.size} unreadable pages; " +
                    "${report.missingPages.size} pages, ${report.missingPdfFiles.size} PDF files and ${report.missingRecordings.size} recordings missing",
            )
        }
        report
    }

    private suspend fun inspect(): IntegrityReport {
        val docIds = db.safetyDao().getDocumentIds().toSet()
        val pageRows = db.safetyDao().getPageFileRefs()
        val recordings = db.safetyDao().getRecordings()
        val started = now()

        // One directory listing per document; the page files of each page id.
        val namesByDoc = HashMap<String, Map<String, List<String>>>()
        fun names(docId: String): Map<String, List<String>> = namesByDoc.getOrPut(docId) {
            File(files.peekDocDir(docId), "pages").list().orEmpty().groupBy { DocumentFiles.pageIdOf(it).orEmpty() }
        }

        // Which page files are verified completely: the most recently written ones.
        val recentLimit = started - FULL_VERIFY_DAYS * DAY_MS
        val mainFiles = pageRows.mapNotNull { row ->
            val name = row.id + DocumentFiles.PAGE_EXTENSION
            if (names(row.docId)[row.id]?.contains(name) == true) row.docId to File(File(files.peekDocDir(row.docId), "pages"), name) else null
        }
        val recent = mainFiles.map { it.second to it.second.lastModified() }
            .filter { it.second >= recentLimit }
            .sortedByDescending { it.second }
            .take(FULL_VERIFY_MAX)
            .mapTo(HashSet()) { it.first.path }
        val suspects = suspects(mainFiles.map { (docId, file) -> PageFile(docId, file, due = file.path in recent) })

        val damaged = ArrayList<PageRef>()
        val restorable = ArrayList<PageRef>()
        val newer = ArrayList<PageRef>()
        val unreadable = ArrayList<PageRef>()
        var verified = recent.count { it !in suspects }
        var engineMissing = false
        fun check(file: File, full: Boolean): Int {
            if (engineMissing) return NativeEngine.FILE_VALID
            return try {
                checkFile(file.path, full).also { if (full) verified++ }
            } catch (e: LinkageError) {
                // Without the engine no page can be opened either; the editor reports that.
                Log.w(TAG, "page files not checked: ${e.javaClass.simpleName}")
                engineMissing = true
                NativeEngine.FILE_VALID
            }
        }

        val missing = ArrayList<PageRef>()
        val written = if (mainFiles.size < pageRows.size) db.safetyDao().getWrittenPageIds().toHashSet() else emptySet()
        var keptDamaged = 0
        for (row in pageRows) {
            val pageNames = names(row.docId)[row.id].orEmpty()
            if (pageNames.isEmpty()) {
                // Normal for a page nobody wrote on.
                if (row.id in written) missing += PageRef(row.docId, row.id)
                continue
            }
            val dir = File(files.peekDocDir(row.docId), "pages")
            val mainName = row.id + DocumentFiles.PAGE_EXTENSION
            val previous = File(dir, mainName + DocumentFiles.PREVIOUS_SUFFIX).takeIf { it.name in pageNames }
            // Page files and logs that were set aside.
            keptDamaged += pageNames.count { DocumentFiles.DAMAGED_MARKER in it }
            val ref = PageRef(row.docId, row.id)
            val main = File(dir, mainName)
            val state = if (mainName in pageNames) check(main, main.path in suspects) else NativeEngine.FILE_MISSING
            when (state) {
                NativeEngine.FILE_VALID -> Unit
                NativeEngine.FILE_NEWER -> newer += ref
                NativeEngine.FILE_UNREADABLE -> unreadable += ref
                // Damaged or gone: the engine falls back on the previous generation when the page is opened.
                else -> when (if (previous != null) check(previous, true) else NativeEngine.FILE_MISSING) {
                    NativeEngine.FILE_VALID -> restorable += ref
                    // No previous generation next to a missing page file: an empty page, or one the user started over.
                    NativeEngine.FILE_MISSING -> if (state == NativeEngine.FILE_DAMAGED) damaged += ref
                    else -> damaged += ref
                }
            }
        }

        val missingPdf = pageRows.asSequence()
            .filter { it.pdfAsset != null }
            .map { FileRef(it.docId, it.pdfAsset!!) }
            .distinct()
            .filterNot { File(File(files.peekDocDir(it.docId), "assets"), it.name).isFile }
            .toList()
        val missingAudio = recordings
            .filterNot { File(File(files.peekDocDir(it.docId), "audio"), it.fileName).isFile }
            .map { FileRef(it.docId, it.fileName) }

        val rowIds = pageRows.groupBy({ it.docId }, { it.id }).mapValues { it.value.toHashSet() }
        var orphanPages = 0
        for (docId in docIds) {
            val known = rowIds[docId].orEmpty()
            for ((pageId, pageNames) in names(docId)) {
                if (pageId.isEmpty() || pageId in known) continue
                orphanPages += pageNames.count { it.endsWith(DocumentFiles.PAGE_EXTENSION) }
                keptDamaged += pageNames.count { DocumentFiles.DAMAGED_MARKER in it }
            }
        }
        val orphanDirs = files.documentDirs().orEmpty().filter { it !in docIds }.sorted()

        return IntegrityReport(
            checkedAt = started,
            documents = docIds.size,
            pages = pageRows.size,
            pageFiles = mainFiles.size,
            verifiedPageFiles = verified,
            damagedPages = damaged,
            restorablePages = restorable,
            newerPages = newer,
            unreadablePages = unreadable,
            missingPdfFiles = missingPdf,
            missingRecordings = missingAudio,
            orphanDocumentDirs = orphanDirs,
            orphanPageFiles = orphanPages,
            keptDamagedFiles = keptDamaged,
            freeBytes = files.freeBytes(),
            missingPages = missing,
        )
    }

    companion object {
        private const val TAG = "LibraryCheck"
        private const val DAY_MS = 24L * 60 * 60 * 1000

        /** Page files changed within this many days are verified completely at start-up. */
        const val FULL_VERIFY_DAYS = 14L

        /** Upper bound of completely verified page files per check (keeps the check short on huge libraries). */
        const val FULL_VERIFY_MAX = 300

        /** Below this much free storage the user is told ([IntegrityEvent.StorageLow]). */
        const val LOW_STORAGE_BYTES = 50L * 1024 * 1024
    }
}
