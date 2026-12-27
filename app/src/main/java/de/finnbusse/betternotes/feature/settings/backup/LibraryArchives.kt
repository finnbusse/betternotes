package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.safety.FilesBefore
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.DOCUMENT_FILES
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.LIBRARY_PREFIX
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.SKIP_TABLES
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.VOLATILE_COLUMNS
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.ZIP
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.documentRows
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.libraryRows
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The library as archives: one for every notebook and one for the library part (folders, tags,
 * stickers, settings), each named after a fingerprint of its content. The copy on a server
 * ([ServerBackup]) and the one on this tablet ([TabletCopy]) are made of the same archives.
 *
 * [onFileRead] is told the name of every library file that goes into an archive; [onBytes] is
 * called for every piece of it and may throw to give up (nothing but the target file is written).
 * What the indexer makes from the pages does not make a notebook a changed one ([isMadeFromPages]).
 */
internal class LibraryArchives(
    private val app: AppContainer,
    private val manager: BackupManager,
    private val onFileRead: (String) -> Unit = {},
    private val onBytes: () -> Unit = {},
) {
    /**
     * The library as it would be on the server. [unsaved] are notebooks with ink that is only in
     * memory, [bytes] says how large the files of each archive are together, by its name.
     */
    class Plan(
        val notebooks: List<RemoteDocument>,
        val library: RemoteArchive,
        val folders: List<RemoteFolder>,
        val tags: List<RemoteTag>,
        val unsaved: Set<String>,
        val bytes: Map<String, Long>,
    )

    /** Fingerprints of every notebook and of the library part; only files that changed are read ([LibraryScan]). */
    suspend fun localPlan(scan: LibraryScan): Plan = LibraryMoment(app).use { moment ->
        val db = app.db.openHelper.readableDatabase
        val ids = ArrayList<String>()
        db.query("SELECT id FROM documents ORDER BY id").use { c -> while (c.moveToNext()) ids += c.getString(0) }
        val folders = ArrayList<RemoteFolder>()
        db.query("SELECT id, parentId, name FROM folders ORDER BY id").use { c -> while (c.moveToNext()) folders += RemoteFolder(c.getString(0), c.getString(1), c.getString(2)) }
        val tags = ArrayList<RemoteTag>()
        db.query("SELECT id, name FROM tags ORDER BY id").use { c -> while (c.moveToNext()) tags += RemoteTag(c.getString(0), c.getString(1)) }

        val bytes = HashMap<String, Long>()
        val notebooks = ids.mapNotNull { id ->
            val (fingerprinter, content) = moment.look {
                val rows = Fingerprinter()
                manager.observeRows(documentSelection(id, emptyList()), rows)
                rows to scan.lookAtNotebook(app.files, id, moment.files)
            }
            content.items.forEach { fingerprinter.addFile(it.name, it.hash) }
            fingerprinter.document?.let { notebookOf(it, fingerprinter.finish(), damaged = content.damaged + lostFiles(scan, id, fingerprinter)) }
                ?.also { bytes[it.archive] = content.bytes }
        }
        val rows = Fingerprinter()
        manager.observeRows(librarySelection(emptyList()), rows)
        val stickers = scan.lookAtStickers(app.files)
        stickers.items.forEach { rows.addFile(it.name, it.hash) }
        val library = libraryOf(rows.finish(manager.settingsJson()), stickers.damaged)
        bytes[library.archive] = stickers.bytes
        scan.retainSeen()
        val unsaved = if (moment.isSaved) emptySet() else ids.filterTo(HashSet(), app.pageStore::hasUnsavedChanges)
        Plan(notebooks, library, folders, tags, unsaved, bytes)
    }

    /**
     * Files of the notebook that were there and are gone while its rows still need them. A
     * library whose folder was emptied counts as damaged that way, not as changed by the user:
     * the archives that have the pages stay.
     */
    private fun lostFiles(scan: LibraryScan, id: String, rows: Fingerprinter) = scan.lost(File(app.files.docsRoot, id), "$DOCUMENT_FILES/$id", rows.neededFiles)

    /** Writes the archive of one notebook to [target]. Returns null when the notebook is gone. */
    suspend fun buildNotebook(id: String, target: File, scan: LibraryScan): RemoteDocument? {
        val built = build(target, scan, look = { before -> scan.lookAtNotebook(app.files, id, before) }) { files -> documentSelection(id, files) }
        return built.rows.document?.let { notebookOf(it, built.fingerprint, damaged = built.damaged + lostFiles(scan, id, built.rows)) }
    }

    suspend fun buildLibrary(target: File, scan: LibraryScan): RemoteArchive {
        val settings = manager.settingsJson()
        val built = build(target, scan, look = { scan.lookAtStickers(app.files) }, settings, ::librarySelection)
        return libraryOf(built.fingerprint, built.damaged)
    }

    private class Built(val fingerprint: String, val rows: Fingerprinter, val damaged: List<String>)

    /** What goes into an archive, before it is written; [observer] has seen the [rows]. */
    private class Found(val content: LibraryScan.Content, val selection: BackupManager.ArchiveSelection, val rows: BackupManager.Rows, val observer: Fingerprinter)

    /**
     * Writes an archive of what [look] finds. When a file cannot be read, or its bytes are not
     * those that were seen before, everything is looked at again and the archive is built once more.
     */
    private suspend fun build(
        target: File,
        scan: LibraryScan,
        look: (FilesBefore.Session) -> LibraryScan.Content,
        settings: String? = null,
        select: (List<Pair<String, File>>) -> BackupManager.ArchiveSelection,
    ): Built = LibraryMoment(app).use { moment ->
        var failure: IOException? = null
        repeat(2) {
            val found = moment.look(drop = { it.rows.drop() }) {
                val content = look(moment.files)
                val selection = select(content.files)
                val observer = Fingerprinter(onFileRead, onBytes)
                Found(content, selection, manager.readRows(selection, observer), observer)
            }
            try {
                Meter.spend(Count.ARCHIVE_BYTES) { target.outputStream().use { manager.writeArchive(it, found.selection, found.rows, found.observer, before = moment.files) } }
                Meter.sink?.add(Count.ARCHIVE_BYTES, target.length())
                val fingerprint = found.observer.finish(settings)
                if (scan.agrees(found.content, found.observer.fileHashes)) return@use Built(fingerprint, found.observer, found.content.damaged)
            } catch (e: IOException) {
                failure = e
                found.rows.drop()
            }
            scan.distrust(found.content)
        }
        throw failure ?: IOException("files keep changing")
    }

    /** The version of a notebook that its database [row] and [fingerprint] describe. */
    fun notebookOf(row: JsonObject, fingerprint: String, size: Long = 0, damaged: List<String> = emptyList()): RemoteDocument {
        fun text(name: String) = row.text(name)
        val id = text("id").orEmpty()
        return RemoteDocument(
            id = id,
            title = text("title").orEmpty(),
            type = text("type").orEmpty(),
            folderId = text("folderId"),
            trashed = text("trashedAt") != null,
            modifiedAt = text("modifiedAt")?.toLongOrNull() ?: 0,
            fingerprint = fingerprint,
            size = size,
            archive = "$id-$fingerprint$ZIP",
            damaged = damaged,
        )
    }

    private fun libraryOf(fingerprint: String, damaged: List<String>) =
        RemoteArchive(archive = "$LIBRARY_PREFIX$fingerprint$ZIP", fingerprint = fingerprint, damaged = damaged)

    private fun documentSelection(docId: String, files: List<Pair<String, File>>) =
        BackupManager.ArchiveSelection(tables = { table, columns -> documentRows(table, columns, docId) }, files = files, settings = false)

    private fun librarySelection(files: List<Pair<String, File>>) =
        BackupManager.ArchiveSelection(tables = ::libraryRows, files = files, settings = true)
}

/** Sees an archive being written (or its rows and cached file hashes) and condenses it to a fingerprint. */
internal class Fingerprinter(
    private val onFile: (String) -> Unit = {},
    private val onBytes: () -> Unit = {},
) : BackupManager.ArchiveObserver {
    private val digest = MessageDigest.getInstance("SHA-256")
    private var file: MessageDigest? = null
    private var fileName: String? = null

    /** Hashes of the files that went into the archive. */
    val fileHashes = HashMap<String, String>()

    /** The row of the notebook itself. */
    var document: JsonObject? = null
        private set

    /** Files the rows refer to, relative to the folder of the notebook. A page nobody wrote on has none. */
    val neededFiles = ArrayList<String>()

    override fun row(table: String, row: JsonObject) {
        when (table) {
            "documents" -> document = row
            "pages" -> {
                row.text("id")?.let { neededFiles += "pages/$it${DocumentFiles.PAGE_EXTENSION}" }
                row.text("pdfAsset")?.let { neededFiles += "assets/$it" }
            }
            "recordings" -> row.text("fileName")?.let { neededFiles += "audio/$it" }
        }
        if (table in SKIP_TABLES || isMadeFromPages(table, row)) return
        val content = if (table == "documents") JsonObject(row - VOLATILE_COLUMNS) else row
        digest.update("R:$table:$content\n".toByteArray())
    }

    override fun fileStart(name: String) {
        endFile()
        onFile(name)
        fileName = name
        file = MessageDigest.getInstance("SHA-256")
    }

    override fun fileBytes(buffer: ByteArray, length: Int) {
        onBytes()
        file?.update(buffer, 0, length)
    }

    fun addFile(name: String, hash: String) {
        endFile()
        digest.update("F:$name:$hash\n".toByteArray())
    }

    private fun endFile() {
        val current = file ?: return
        val name = fileName.orEmpty()
        val hex = current.digest().toHex()
        fileHashes[name] = hex
        digest.update("F:$name:$hex\n".toByteArray())
        file = null
    }

    /** Ends the archive and returns its fingerprint. */
    fun finish(extra: String? = null): String {
        endFile()
        if (extra != null) digest.update("S:$extra".toByteArray())
        return digest.digest().toHex().take(24)
    }
}

/**
 * The search index is made from the pages, mostly after a notebook was closed, and does not make a
 * notebook another one that would have to be stored again. Except for the text of a PDF: it is only
 * read during the import, and nothing makes it a second time.
 */
private fun isMadeFromPages(table: String, row: JsonObject): Boolean = table == "search_index" && row.text("kind") != SearchKind.PDF

internal fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
