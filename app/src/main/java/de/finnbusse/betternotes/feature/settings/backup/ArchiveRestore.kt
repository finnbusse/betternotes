package de.finnbusse.betternotes.feature.settings.backup

import android.database.sqlite.SQLiteDatabase
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.db.CommitDurability
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.DOCUMENT_FILES
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.TRASH_FILES
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.ZIP
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.Writer
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A sync or a restore cannot go on; [problem] is what the settings say about it. */
internal class SyncProblem(val problem: ServerProblem) : Exception(problem.name)

/** Where the archives of a [RemoteIndex] come from: a server or a folder on the tablet. */
internal fun interface ArchiveSource {
    /**
     * Copies the archive [version] of a [notebook], or of the library part, to [target]. Throws
     * [SyncProblem] with [ServerProblem.DAMAGED] when it is not there or not as long as it should be.
     */
    fun fetch(notebook: Boolean, version: RemoteVersion, target: File)
}

/**
 * Brings archives back into the library: all of an index as one backup ([assemble], then
 * [BackupManager.restoreFrom]), or a single notebook as a copy ([importCopy]). Shared by the
 * server backup and the copy on this tablet.
 */
internal class ArchiveRestore(private val app: AppContainer, private val manager: BackupManager) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    /**
     * [assemble] for a restore of everything that [remote] lists. [onGaps] is told about
     * notebooks that could not come back as they were. When one of those is in the library here,
     * nothing may be replaced: this may be the last place that has it.
     */
    suspend fun assembleAll(source: ArchiveSource, remote: RemoteBackup, work: File, target: File, onGaps: (RestoreGaps) -> Unit, onProgress: (Float) -> Unit): RemoteIndex {
        val found = assemble(source, remote.index, work, target, onProgress)
        // As listed, or as it was before its newest archive went missing.
        val wanted = remote.index.liveDocuments.associateBy { it.id } + remote.lost.associateBy { it.id }
        val restored = found.liveDocuments.associateBy { it.id }
        val gaps = wanted.values.filter { restored[it.id]?.archive != it.archive }
        if (restored.isEmpty() && gaps.isNotEmpty()) throw SyncProblem(ServerProblem.DAMAGED)
        val here = app.db.safetyDao().getDocumentIds().toSet()
        if (gaps.any { it.id in here }) throw SyncProblem(ServerProblem.DAMAGED)
        val (older, missing) = gaps.partition { it.id in restored }
        onGaps(RestoreGaps(missing.map { it.title }, older.map { it.title }))
        return found
    }

    /**
     * Fetches the archives of [index] one by one and merges them into one backup archive
     * [target]: manifest and settings of the library part first, then the files of every archive,
     * then the tables (library tables from the library part, document tables from each document).
     *
     * An archive that is missing or damaged is replaced by the version before it, and a notebook
     * or library part without any is left out; returns the index as it was really assembled.
     * Folders and tags of a notebook that the library part does not have (they were lost with a
     * database, or are another device's) come from older library parts and from the notebook's
     * own archive.
     */
    suspend fun assemble(source: ArchiveSource, index: RemoteIndex, work: File, target: File, onProgress: (Float) -> Unit): RemoteIndex {
        val total = index.size.coerceAtLeast(1)
        var done = 0L
        val tables = File(work, "tables").apply { mkdirs() }
        val rows = HashMap<String, Int>()
        val writers = LinkedHashMap<String, Writer>()
        fun writer(table: String) = writers.getOrPut(table) { File(tables, "$table.json").bufferedWriter().also { it.write("[") } }
        fun append(table: String, row: JsonObject) {
            val writer = writer(table)
            val count = rows[table] ?: 0
            if (count > 0) writer.write(",")
            rows[table] = count + 1
            writer.write(row.toString())
        }

        var library: RemoteVersion? = null
        val documents = ArrayList<RemoteDocument>()
        val folderIds = HashSet<String>()
        // By name, which only one tag can have; and by the id it has in some archive.
        val tagNames = HashMap<String, String>()
        val tagIds = HashMap<String, String>()
        fun addTag(row: JsonObject) {
            val id = row.text("id") ?: return
            if (id in tagIds) return
            tagIds[id] = tagNames.getOrPut(row.text("name").orEmpty()) {
                append("tags", row)
                id
            }
        }

        // Folders of older library parts, latest first; most restores never need them.
        val olderFolders by lazy {
            val found = LinkedHashMap<String, JsonObject>()
            val file = File(work, "older$ZIP")
            for (version in index.library.versions.filter { it.archive != library?.archive }) {
                if (fetch(source, notebook = false, version, file) == null) continue
                readArchive(file) { name, input ->
                    if (name == BackupManager.DB_DIR + "folders.json") eachRow(input) { row -> row.text("id")?.let { id -> found.getOrPut(id) { row } } }
                }
            }
            file.delete()
            found
        }

        /** True when the folder [id] is in the library that is restored, or can be with the folders around it. */
        fun hasFolder(id: String): Boolean {
            if (id in folderIds) return true
            val row = olderFolders[id] ?: return false
            folderIds += id
            val parent = row.text("parentId")
            append("folders", if (parent == null || hasFolder(parent)) row else JsonObject(row + ("parentId" to JsonNull)))
            return true
        }

        try {
            ZipOutputStream(BufferedOutputStream(target.outputStream())).use { out ->
                out.setLevel(Deflater.NO_COMPRESSION)
                val allTables = ArrayList<String>()

                /** The manifest is the first entry; it comes from the first archive there is. */
                fun begin(manifest: BackupManifest) {
                    if (allTables.isNotEmpty()) return
                    // Every table of this app version; tables no archive holds are written empty.
                    allTables += (manifest.tables + manager.userTables(app.db.openHelper.readableDatabase)).distinct()
                    out.putNextEntry(ZipEntry(BackupManager.MANIFEST))
                    out.write(json.encodeToString(manifest.copy(documents = index.liveDocuments.size, createdAt = index.createdAt, tables = allTables)).toByteArray())
                    out.closeEntry()
                }

                val libraryTables = hashSetOf("tags")
                val libraryFile = File(work, "library$ZIP")
                for (version in index.library.versions) {
                    begin(fetch(source, notebook = false, version, libraryFile) ?: continue)
                    library = version
                    readArchive(libraryFile) { name, input ->
                        when {
                            name == BackupManager.MANIFEST -> Unit
                            name.startsWith(BackupManager.DB_DIR) -> {
                                val table = name.removePrefix(BackupManager.DB_DIR).removeSuffix(".json")
                                libraryTables += table
                                writer(table)
                                eachRow(input) { row ->
                                    if (table == "folders") row.text("id")?.let(folderIds::add)
                                    if (table == "tags") addTag(row) else append(table, row)
                                }
                            }
                            else -> out.copyEntry(name, input)
                        }
                    }
                    break
                }
                libraryFile.delete()
                done += index.library.size
                onProgress((done.toFloat() / total).coerceAtMost(1f))

                val file = File(work, "doc$ZIP")
                for (doc in index.liveDocuments) {
                    for (version in doc.versions) {
                        currentCoroutineContext().ensureActive()
                        begin(fetch(source, notebook = true, version, file) ?: continue)
                        documents += if (version.archive == doc.archive) doc else ServerMerge.present(doc) { it.archive == version.archive }!!
                        val links = ArrayList<JsonObject>()
                        readArchive(file) { name, input ->
                            when {
                                name.startsWith(BackupManager.DB_DIR) -> {
                                    val table = name.removePrefix(BackupManager.DB_DIR).removeSuffix(".json")
                                    when {
                                        table == "tags" -> eachRow(input, ::addTag)
                                        table == "document_tags" -> eachRow(input) { links += it }
                                        table !in libraryTables -> {
                                            writer(table)
                                            eachRow(input) { row ->
                                                val folder = if (table == "documents") row.text("folderId") else null
                                                append(table, if (folder == null || hasFolder(folder)) row else JsonObject(row + ("folderId" to JsonNull)))
                                            }
                                        }
                                    }
                                }
                                name.startsWith("$DOCUMENT_FILES/${doc.id}/") || name.startsWith("$TRASH_FILES/${doc.id}/") -> out.copyEntry(name, input)
                            }
                        }
                        for (row in links) tagIds[row.text("tagId")]?.let { append("document_tags", JsonObject(row + ("tagId" to JsonPrimitive(it)))) }
                        break
                    }
                    file.delete()
                    done += doc.size
                    onProgress((done.toFloat() / total).coerceAtMost(1f))
                }
                if (allTables.isEmpty()) throw SyncProblem(ServerProblem.DAMAGED)
                allTables.forEach { writer(it) }
                writers.values.forEach { it.write("]"); it.close() }
                writers.clear()
                for (table in tables.listFiles().orEmpty().sortedBy { it.name }) {
                    table.inputStream().use { out.copyEntry(BackupManager.DB_DIR + table.name, it) }
                }
            }
        } finally {
            writers.values.forEach { runCatching { it.close() } }
        }
        return index.copy(
            library = library?.let { RemoteArchive(it.archive, it.fingerprint, it.size) } ?: RemoteArchive(),
            documents = documents,
        )
    }

    /** Fetches a complete archive of this app to [target] and returns its manifest; null when it is missing or damaged. */
    private fun fetch(source: ArchiveSource, notebook: Boolean, version: RemoteVersion, target: File): BackupManifest? = try {
        source.fetch(notebook, version, target)
        manifestOf(target)
    } catch (e: SyncProblem) {
        if (e.problem != ServerProblem.DAMAGED) throw e
        null
    }

    /**
     * Reads the archive in [file] to its end, so that nothing of a damaged one gets into the
     * library. Returns its manifest, null when it is not this app's; throws
     * [ServerProblem.DAMAGED] when it is not whole.
     */
    fun manifestOf(file: File): BackupManifest? {
        var manifest: BackupManifest? = null
        val buffer = ByteArray(64 * 1024)
        readArchive(file) { name, input ->
            if (name == BackupManager.MANIFEST) {
                manifest = runCatching { json.decodeFromString<BackupManifest>(input.readBytes().decodeToString()) }.getOrNull()
            } else {
                do { val read = input.read(buffer) } while (read >= 0)
            }
        }
        return manifest?.takeIf { it.app == BackupManager.APP_ID }
    }

    /** The row of the notebook that the archive read from [archive] holds; null when it is damaged. */
    fun documentRow(archive: InputStream): JsonObject? = try {
        val zip = ZipInputStream(BufferedInputStream(archive))
        generateSequence { zip.nextEntry }.firstOrNull { it.name == BackupManager.DB_DIR + "documents.json" }
            ?.let { json.decodeToSequence<JsonObject>(zip, DecodeSequenceMode.ARRAY_WRAPPED).firstOrNull() }
    } catch (e: ZipException) {
        null
    } catch (e: EOFException) {
        null
    } catch (e: IllegalArgumentException) { // SerializationException included
        null
    }

    /**
     * Calls [onEntry] for every entry of the ZIP [file]; the stream ends with the entry. An
     * archive that was cut off is damaged, also when it ends between two entries ([ArchiveInput]).
     */
    inline fun readArchive(file: File, onEntry: (String, InputStream) -> Unit) {
        try {
            val archive = ArchiveInput(file.inputStream())
            ZipInputStream(BufferedInputStream(archive)).use { zip ->
                val entryStream = object : FilterInputStream(zip) {
                    override fun close() = Unit
                }
                var entries = 0L
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    if (entry.isDirectory) continue
                    onEntry(entry.name, entryStream)
                }
                if (archive.declaredEntries() != entries) throw SyncProblem(ServerProblem.DAMAGED)
            }
        } catch (e: ZipException) {
            throw SyncProblem(ServerProblem.DAMAGED)
        } catch (e: EOFException) {
            throw SyncProblem(ServerProblem.DAMAGED)
        }
    }

    private inline fun eachRow(input: InputStream, onRow: (JsonObject) -> Unit) {
        try {
            for (row in json.decodeToSequence<JsonObject>(input, DecodeSequenceMode.ARRAY_WRAPPED)) onRow(row)
        } catch (e: SerializationException) {
            throw SyncProblem(ServerProblem.DAMAGED)
        } catch (e: IllegalArgumentException) {
            throw SyncProblem(ServerProblem.DAMAGED)
        }
    }

    private fun ZipOutputStream.copyEntry(name: String, input: InputStream) {
        putNextEntry(ZipEntry(name))
        input.copyTo(this, 64 * 1024)
        closeEntry()
    }

    /**
     * Adds the document in the archive [file] to the library with new ids (document, pages,
     * recordings), so it never collides with the notebook it was copied from.
     */
    suspend fun importCopy(file: File, work: File): String {
        val tables = LinkedHashMap<String, MutableList<JsonObject>>()
        val unpacked = File(work, "files").apply { mkdirs() }
        val root = unpacked.canonicalFile
        var manifest: BackupManifest? = null
        readArchive(file) { name, input ->
            when {
                name == BackupManager.MANIFEST -> manifest = runCatching { json.decodeFromString<BackupManifest>(input.readBytes().decodeToString()) }.getOrNull()
                name.startsWith(BackupManager.DB_DIR) -> {
                    val list = tables.getOrPut(name.removePrefix(BackupManager.DB_DIR).removeSuffix(".json")) { ArrayList() }
                    eachRow(input) { list += it }
                }
                name.startsWith("files/docs/") -> {
                    val out = File(root, name.removePrefix("files/docs/")).canonicalFile
                    if (!out.path.startsWith(root.path + File.separator)) throw SyncProblem(ServerProblem.DAMAGED)
                    out.parentFile?.mkdirs()
                    out.outputStream().use { input.copyTo(it) }
                }
            }
        }
        val found = manifest?.takeIf { it.app == BackupManager.APP_ID } ?: throw SyncProblem(ServerProblem.DAMAGED)
        if (found.dbVersion > app.db.openHelper.readableDatabase.version) throw SyncProblem(ServerProblem.DAMAGED)
        val document = tables["documents"]?.singleOrNull() ?: throw SyncProblem(ServerProblem.DAMAGED)
        val oldId = document["id"]?.jsonPrimitive?.content ?: throw SyncProblem(ServerProblem.DAMAGED)
        val newId = UUID.randomUUID().toString()
        val ids = HashMap<String, String>()
        ids[oldId] = newId
        tables["pages"].orEmpty().forEach { row -> row["id"]?.jsonPrimitive?.content?.let { ids[it] = UUID.randomUUID().toString() } }
        tables["recordings"].orEmpty().forEach { row -> row["id"]?.jsonPrimitive?.content?.let { ids[it] = UUID.randomUUID().toString() } }

        // Files first: docs/<new>/…, page files renamed after their new page ids.
        val source = File(root, oldId)
        app.files.busy += newId
        try {
            val destination = app.files.copyDir(newId)
            if (source.isDirectory) {
                source.walkTopDown().filter { it.isFile }.forEach { f ->
                    val relative = f.relativeTo(source).invariantSeparatorsPath
                    // Every file of a page (the page, its previous generation, a kept damaged
                    // file) follows the page to its new id and keeps its suffix.
                    val name = relative.removePrefix("pages/")
                    val pageId = if (relative.startsWith("pages/") && '/' !in name) DocumentFiles.pageIdOf(name) else null
                    val newPageId = pageId?.let { ids[it] }
                    val mapped = if (pageId != null && newPageId != null) "pages/$newPageId${name.substring(pageId.length)}" else relative
                    val out = File(destination, mapped)
                    out.parentFile?.mkdirs()
                    f.copyTo(out, overwrite = true)
                }
            }
            // On disk before the rows: a page that is there has its ink, whatever happens next.
            app.files.finishCopy(newId)
            val title = document["title"]?.jsonPrimitive?.content.orEmpty()
            insertCopy(tables, ids, newId, app.context.getString(R.string.settings_server_copy_title, title))
        } catch (e: Exception) {
            app.files.dropCopy(newId)
            // A commit that failed may come back with the next start, and then needs its files.
            if (CommitDurability.failedCommitIsGone(app.db) && !hasDocument(newId)) app.files.deleteDocument(newId)
            throw e
        }
        return newId
    }

    private fun hasDocument(id: String): Boolean =
        app.db.openHelper.readableDatabase.query("SELECT 1 FROM documents WHERE id = ?", arrayOf<Any?>(id)).use { it.moveToFirst() }

    private fun insertCopy(tables: Map<String, List<JsonObject>>, ids: Map<String, String>, newId: String, title: String) {
        val now = System.currentTimeMillis()
        app.db.runInTransaction {
            val db = app.db.openHelper.writableDatabase
            // Links may come before the rows they point to; references are checked at the end.
            db.execSQL("PRAGMA defer_foreign_keys = ON")
            val current = manager.userTables(db).toSet()
            val folders = HashSet<String>()
            db.query("SELECT id FROM folders").use { c -> while (c.moveToNext()) folders += c.getString(0) }
            // Tags: the local tag with the same id or name, else the archived one is added.
            val tagIds = HashMap<String, String>()
            for (tag in tables["tags"].orEmpty()) {
                val id = tag["id"]?.jsonPrimitive?.content ?: continue
                val name = tag["name"]?.jsonPrimitive?.content ?: continue
                val existing = db.query("SELECT id FROM tags WHERE id = ? OR name = ? LIMIT 1", arrayOf<Any?>(id, name)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                if (existing != null) {
                    tagIds[id] = existing
                } else {
                    db.insert("tags", SQLiteDatabase.CONFLICT_ABORT, manager.contentValues(tag, manager.columnsOf(db, "tags")))
                    tagIds[id] = id
                }
            }
            for ((table, rows) in tables) {
                if (table == "tags" || table == "open_tabs" || table !in current) continue
                val columns = manager.columnsOf(db, table)
                for (row in rows) {
                    val mapped = LinkedHashMap<String, JsonElement>(row.size)
                    for ((name, value) in row) {
                        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                        mapped[name] = when {
                            name == "tagId" && text != null -> JsonPrimitive(tagIds[text] ?: text)
                            text != null && text in ids -> JsonPrimitive(ids.getValue(text))
                            else -> value
                        }
                    }
                    if (table == "documents") {
                        mapped["title"] = JsonPrimitive(title)
                        mapped["trashedAt"] = JsonNull
                        mapped["lastOpenedAt"] = JsonNull
                        mapped["favorite"] = JsonPrimitive(0)
                        mapped["createdAt"] = JsonPrimitive(now)
                        val folder = (row["folderId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (folder != null && folder !in folders) mapped["folderId"] = JsonNull
                    }
                    if (table == "search_index" && (row["kind"] as? JsonPrimitive)?.content == "title") {
                        mapped["text"] = JsonPrimitive(title)
                    }
                    if (db.insert("`$table`", SQLiteDatabase.CONFLICT_ABORT, manager.contentValues(mapped, columns)) < 0) {
                        throw SyncProblem(ServerProblem.DAMAGED)
                    }
                }
            }
            db.query("PRAGMA foreign_key_check").use { if (it.moveToFirst()) throw SyncProblem(ServerProblem.DAMAGED) }
        }
        app.db.invalidationTracker.refreshVersionsAsync()
        check(newId.isNotEmpty())
    }
}
