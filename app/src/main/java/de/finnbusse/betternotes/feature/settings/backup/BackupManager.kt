package de.finnbusse.betternotes.feature.settings.backup

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Base64
import androidx.sqlite.db.SupportSQLiteDatabase
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ToolState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.time.format.DateTimeFormatter
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Describes a backup archive; stored as its first entry (`manifest.json`). */
@Serializable
data class BackupManifest(
    val app: String = BackupManager.APP_ID,
    val format: Int = BackupManager.FORMAT,
    val appVersion: String = "",
    val dbVersion: Int = 0,
    val createdAt: Long = 0,
    val documents: Int = 0,
    val tables: List<String> = emptyList(),
)

enum class RestoreFailure {
    /** The file is not a BetterNotes backup. */
    NOT_A_BACKUP,

    /** The backup was written by a newer app version this one cannot read. */
    NEWER_VERSION,

    /** The archive is incomplete or damaged. */
    CORRUPT,

    /** Reading or writing failed (for example: storage full). */
    IO,
}

sealed interface RestoreResult {
    data class Success(val manifest: BackupManifest) : RestoreResult
    data class Failed(val reason: RestoreFailure) : RestoreResult
}

/**
 * Full backup and restore of the library.
 *
 * A backup is one ZIP: `manifest.json`, `settings.json`, a JSON dump of every database table
 * (`db/<table>.json`, independent of SQLite file internals) and the user files (`files/docs/…`,
 * `files/stickers/…`).
 *
 * Restoring never puts existing data at risk: the archive is unpacked and validated in a staging
 * directory first; only then are the file trees swapped by rename and the tables replaced in a
 * single transaction. If anything fails the previous library is put back, and a journal file
 * lets [recoverInterruptedRestore] do the same after a process death.
 */
class BackupManager(
    private val app: AppContainer,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    private val filesDir: File get() = app.files.docsRoot.parentFile!!
    private val stagingDir: File get() = File(filesDir, "restore-staging")
    private val journalFile: File get() = File(filesDir, "restore.journal")
    private val docsBackup: File get() = File(filesDir, "docs.bak")
    private val stickersBackup: File get() = File(filesDir, "stickers.bak")

    @Serializable
    private data class SettingsFile(val app: AppSettings = AppSettings(), val tools: ToolState = ToolState())

    /**
     * Written before the file trees are swapped. [token] is also written into the database in the
     * same transaction that replaces the tables, so recovery can tell a committed restore from an
     * interrupted one even when the backup holds the same ids as the live library.
     */
    @Serializable
    private data class Journal(val token: String = "")

    /** `BetterNotes-Backup-2026-11-30.zip` */
    fun suggestedFileName(now: Long = System.currentTimeMillis()): String {
        val date = DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()))
        return "BetterNotes-Backup-$date.zip"
    }

    /** Bytes used by documents, stickers and the database. */
    suspend fun storageUsed(): Long = withContext(io) {
        val files = sequenceOf(app.files.docsRoot, app.files.stickersDir)
            .flatMap { it.walkTopDown() }
            .filter { it.isFile }
            .sumOf { it.length() }
        val db = app.context.getDatabasePath(AppDatabase.NAME)
        val database = sequenceOf(db, File(db.path + "-wal"), File(db.path + "-shm")).filter { it.exists() }.sumOf { it.length() }
        files + database
    }

    // ------------------------------------------------------------------- export

    /**
     * Writes a backup to [destination]. Returns null when writing failed, otherwise whether every
     * change was saved before (see [exportTo]).
     */
    suspend fun export(destination: Uri, onProgress: (Float) -> Unit = {}): Boolean? = withContext(io) {
        try {
            val output = app.context.contentResolver.openOutputStream(destination, "wt") ?: return@withContext null
            output.use { exportTo(it, onProgress) }
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalStateException) {
            null
        }
    }

    /** Writes the backup archive to [output] (not closed). */
    /**
     * Writes the backup archive to [output] (not closed). Returns false when some changes could
     * not be saved first (`PageStore.flushAll`): the archive is complete and consistent, but
     * holds those pages as they were last saved.
     */
    suspend fun exportTo(output: OutputStream, onProgress: (Float) -> Unit = {}): Boolean {
        val allSaved = app.pageStore.flushAll()
        withContext(io) {
            val files = listOf("docs" to app.files.docsRoot, "stickers" to app.files.stickersDir).flatMap { (name, root) ->
                BackupFiles.select(root).map { "files/$name/${it.relativeTo(root).invariantSeparatorsPath}" to it }
            }
            writeArchive(output, ArchiveSelection(tables = { _, _ -> RowFilter.ALL }, files = files, settings = true), onProgress = onProgress)
        }
        return allSaved
    }

    /** Which rows of a table go into an archive: `SELECT * FROM t WHERE [where]` (null = all rows). */
    internal class RowFilter(val where: String?, val args: Array<Any?> = emptyArray()) {
        companion object {
            val ALL = RowFilter(null)
        }
    }

    /**
     * What an archive holds. [tables] picks the rows of each user table by its name and columns
     * (null = the table is left out); [files] are archive paths (`files/docs/…`) with their sources.
     */
    internal class ArchiveSelection(
        val tables: (table: String, columns: Set<String>) -> RowFilter?,
        val files: List<Pair<String, File>>,
        val settings: Boolean,
    )

    /** Sees everything that goes into an archive, in order (content fingerprints). */
    internal interface ArchiveObserver {
        fun row(table: String, row: JsonObject)
        fun fileStart(name: String)
        fun fileBytes(buffer: ByteArray, length: Int)
    }

    /**
     * Writes an archive in the backup format holding the rows and files of [selection] to
     * [output] (not closed). All rows are read in one transaction, so they describe one moment.
     * Blocking; save open pages first (`PageStore.flushAll`).
     */
    internal fun writeArchive(
        output: OutputStream,
        selection: ArchiveSelection,
        observer: ArchiveObserver? = null,
        onProgress: (Float) -> Unit = {},
    ): BackupManifest {
        val files = selection.files
        val totalBytes = files.sumOf { it.second.length() }.coerceAtLeast(1L)
        val zip = ZipOutputStream(BufferedOutputStream(output))
        zip.setLevel(Deflater.BEST_SPEED)

        val dump = File.createTempFile("backup-db", null, app.context.cacheDir)
        val manifest: BackupManifest
        try {
            manifest = app.db.runInTransaction<BackupManifest> {
                val db = app.db.openHelper.writableDatabase
                val tables = userTables(db)
                var documents = 0
                val written = ArrayList<String>()
                ZipOutputStream(BufferedOutputStream(dump.outputStream())).use { tableZip ->
                    for (table in tables) {
                        val filter = selection.tables(table, columnsOf(db, table)) ?: continue
                        written += table
                        tableZip.putNextEntry(ZipEntry(table))
                        val rows = dumpTable(db, table, filter, tableZip) { row -> observer?.row(table, row) }
                        if (table == "documents") documents = rows
                        tableZip.closeEntry()
                    }
                }
                BackupManifest(
                    appVersion = BuildConfig.VERSION_NAME,
                    dbVersion = db.version,
                    createdAt = System.currentTimeMillis(),
                    documents = documents,
                    tables = written,
                )
            }
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(json.encodeToString(manifest).toByteArray())
            zip.closeEntry()

            if (selection.settings) {
                zip.putNextEntry(ZipEntry(SETTINGS))
                zip.write(settingsJson().toByteArray())
                zip.closeEntry()
            }

            ZipInputStream(BufferedInputStream(dump.inputStream())).use { tableZip ->
                while (true) {
                    val entry = tableZip.nextEntry ?: break
                    zip.putNextEntry(ZipEntry("$DB_DIR${entry.name}.json"))
                    tableZip.copyTo(zip)
                    zip.closeEntry()
                }
            }
        } finally {
            dump.delete()
        }

        var written = 0L
        val buffer = ByteArray(64 * 1024)
        for ((name, file) in files) {
            zip.putNextEntry(ZipEntry(name))
            observer?.fileStart(name)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    zip.write(buffer, 0, read)
                    observer?.fileBytes(buffer, read)
                    written += read
                    onProgress((written.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f))
                }
            }
            zip.closeEntry()
        }
        zip.finish()
        zip.flush()
        onProgress(1f)
        return manifest
    }

    /** Shows [observer] the rows [writeArchive] would write for [selection], without writing anything. */
    internal fun observeRows(selection: ArchiveSelection, observer: ArchiveObserver) {
        val discard = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }
        app.db.runInTransaction {
            val db = app.db.openHelper.writableDatabase
            for (table in userTables(db)) {
                val filter = selection.tables(table, columnsOf(db, table)) ?: continue
                dumpTable(db, table, filter, discard) { row -> observer.row(table, row) }
            }
        }
    }

    /** The preferences as stored in `settings.json`. */
    internal fun settingsJson(): String = json.encodeToString(SettingsFile(app.settings.settings.value, app.settings.toolState.value))

    // ------------------------------------------------------------------ restore

    /** Reads only the manifest of a backup (to describe it before the user confirms). */
    suspend fun inspect(source: Uri): BackupManifest? = withContext(io) {
        try {
            app.context.contentResolver.openInputStream(source)?.use { readManifest(it) }
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }
    }

    /** Replaces the whole library with the backup at [source]. */
    suspend fun restore(source: Uri, onProgress: (Float) -> Unit = {}): RestoreResult {
        val resolver = app.context.contentResolver
        val size = withContext(io) {
            runCatching { resolver.openAssetFileDescriptor(source, "r")?.use { it.length } }.getOrNull() ?: -1L
        }
        val input = try {
            withContext(io) { resolver.openInputStream(source) }
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } ?: return RestoreResult.Failed(RestoreFailure.IO)
        return input.use { restoreFrom(it, size, onProgress) }
    }

    /**
     * Replaces the whole library with the backup read from [input] ([totalBytes] = archive size
     * for progress, or -1). On any failure the current library stays exactly as it was.
     */
    suspend fun restoreFrom(input: InputStream, totalBytes: Long = -1, onProgress: (Float) -> Unit = {}): RestoreResult =
        // One restore per process at a time; recovery (another window) waits or skips meanwhile.
        app.restoreLock.withLock { restoreLocked(input, totalBytes, onProgress) }

    private suspend fun restoreLocked(input: InputStream, totalBytes: Long, onProgress: (Float) -> Unit): RestoreResult {
        app.pageStore.flushAll()
        return withContext(io) {
            recoverInterruptedRestoreBlocking()
            val staging = stagingDir
            staging.deleteRecursively()
            try {
                // 1. Unpack and validate; the live library is not touched yet.
                val manifest = try {
                    unpack(input, staging, totalBytes) { onProgress(it * 0.8f) }
                } catch (e: BackupFormatException) {
                    return@withContext RestoreResult.Failed(e.reason)
                } catch (e: IOException) {
                    return@withContext RestoreResult.Failed(if (e is java.util.zip.ZipException) RestoreFailure.CORRUPT else RestoreFailure.IO)
                }
                val currentTables = userTables(app.db.openHelper.readableDatabase)
                val tableFiles = LinkedHashMap<String, File>()
                try {
                    for (table in manifest.tables) {
                        if (table !in currentTables) continue
                        val file = File(staging, "$DB_DIR$table.json")
                        if (!file.isFile) throw BackupFormatException(RestoreFailure.CORRUPT)
                        // Parse once now, so a damaged table fails before anything is swapped.
                        readRows(file) { }
                        tableFiles[table] = file
                    }
                } catch (e: BackupFormatException) {
                    return@withContext RestoreResult.Failed(e.reason)
                } catch (e: Exception) {
                    return@withContext RestoreResult.Failed(RestoreFailure.CORRUPT)
                }

                // 2. Swap files, then replace the tables in one transaction.
                val stagedDocs = File(staging, "files/docs").apply { mkdirs() }
                val stagedStickers = File(staging, "files/stickers").apply { mkdirs() }
                val docs = app.files.docsRoot
                val stickers = app.files.stickersDir
                // Open pages hold the old content and would write it over the restored files.
                app.pageStore.invalidateAll()
                val token = UUID.randomUUID().toString()
                journalFile.writeText(json.encodeToString(Journal(token)))
                try {
                    move(docs, docsBackup)
                    move(stickers, stickersBackup)
                    move(stagedDocs, docs)
                    move(stagedStickers, stickers)
                    replaceTables(currentTables, tableFiles, token)
                } catch (e: Exception) {
                    // A commit that failed half-way must not leave a transaction open on the connection.
                    runCatching { app.db.openHelper.writableDatabase.execSQL("ROLLBACK") }
                    rollBackFiles()
                    return@withContext RestoreResult.Failed(if (e is IOException) RestoreFailure.IO else RestoreFailure.CORRUPT)
                }
                finishRestore()
                // Notebooks on the server that the restored library lacks were not deleted here.
                runCatching { app.serverBackup.onLibraryReplaced() }
                onProgress(0.95f)

                // 3. Preferences travel with the backup.
                val settings = File(staging, SETTINGS)
                if (settings.isFile) {
                    runCatching { json.decodeFromString<SettingsFile>(settings.readText()) }.getOrNull()?.let { saved ->
                        app.settings.update { saved.app }
                        app.settings.updateToolState { saved.tools }
                    }
                }
                onProgress(1f)
                RestoreResult.Success(manifest)
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    /**
     * Completes or reverts a restore that was cut short (process death between the file swap and
     * the end of the database transaction). Safe to call at any time.
     */
    suspend fun recoverInterruptedRestore() {
        // A restore running in this process (for example in another window) is not interrupted.
        if (!app.restoreLock.tryLock()) return
        try {
            withContext(io) { recoverInterruptedRestoreBlocking() }
        } finally {
            app.restoreLock.unlock()
        }
    }

    private fun recoverInterruptedRestoreBlocking() {
        val journal = journalFile
        if (!journal.exists()) {
            // No restore was in flight; a stale staging directory is just leftovers.
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            return
        }
        val token = runCatching { json.decodeFromString<Journal>(journal.readText()).token }.getOrNull().orEmpty()
        val committed = token.isNotEmpty() && committedToken(app.db.openHelper.readableDatabase) == token && File(filesDir, "docs").isDirectory
        if (committed) finishRestore() else rollBackFiles()
        stagingDir.deleteRecursively()
    }

    /** The transaction committed: drop the previous files and derived caches. */
    private fun finishRestore() {
        docsBackup.deleteRecursively()
        stickersBackup.deleteRecursively()
        File(app.context.cacheDir, "thumbs").deleteRecursively()
        journalFile.delete()
    }

    /** The transaction did not commit: put the previous files back. */
    private fun rollBackFiles() {
        val docs = File(filesDir, "docs")
        val stickers = File(filesDir, "stickers")
        if (docsBackup.exists()) {
            docs.deleteRecursively()
            docsBackup.renameTo(docs)
        }
        if (stickersBackup.exists()) {
            stickers.deleteRecursively()
            stickersBackup.renameTo(stickers)
        }
        journalFile.delete()
    }

    private fun replaceTables(currentTables: List<String>, tableFiles: Map<String, File>, token: String) {
        app.db.runInTransaction {
            val db = app.db.openHelper.writableDatabase
            // Commits together with the tables: recovery reads it to decide finish or roll back.
            db.execSQL("CREATE TABLE IF NOT EXISTS `$MARKER_TABLE` (token TEXT NOT NULL)")
            db.execSQL("DELETE FROM `$MARKER_TABLE`")
            db.execSQL("INSERT INTO `$MARKER_TABLE` (token) VALUES (?)", arrayOf<Any>(token))
            // Check foreign keys once at commit, so the insert order does not matter.
            db.execSQL("PRAGMA defer_foreign_keys = ON")
            for (table in currentTables) db.execSQL("DELETE FROM `$table`")
            for ((table, file) in tableFiles) {
                val columns = columnsOf(db, table)
                readRows(file) { row ->
                    val values = contentValues(row, columns)
                    if (db.insert("`$table`", SQLiteDatabase.CONFLICT_REPLACE, values) < 0) {
                        throw BackupFormatException(RestoreFailure.CORRUPT)
                    }
                }
            }
            // Verify references while the transaction can still be rolled back cleanly (a deferred
            // violation would only surface at commit, when it is too late for that).
            db.query("PRAGMA foreign_key_check").use { violations ->
                if (violations.moveToFirst()) throw BackupFormatException(RestoreFailure.CORRUPT)
            }
        }
        app.db.invalidationTracker.refreshVersionsAsync()
    }

    /** A dumped row as values for an insert; columns the table does not have are left out. */
    internal fun contentValues(row: Map<String, kotlinx.serialization.json.JsonElement>, columns: Set<String>): ContentValues {
        val values = ContentValues(row.size)
        for ((name, value) in row) {
            if (name !in columns) continue
            when {
                value is JsonNull -> values.putNull(name)
                value is JsonObject -> values.put(name, Base64.decode(value[BLOB]?.jsonPrimitive?.content.orEmpty(), Base64.NO_WRAP))
                value is JsonPrimitive && value.isString -> values.put(name, value.content)
                value is JsonPrimitive -> {
                    val text = value.content
                    val integer = text.toLongOrNull()
                    if (integer != null) values.put(name, integer) else values.put(name, text.toDouble())
                }
                else -> throw BackupFormatException(RestoreFailure.CORRUPT)
            }
        }
        return values
    }

    // ------------------------------------------------------------------ archive

    internal class BackupFormatException(val reason: RestoreFailure) : Exception(reason.name)

    /** Reads the manifest of an archive; null when it is no BetterNotes archive. */
    internal fun readManifest(input: InputStream): BackupManifest? {
        ZipInputStream(BufferedInputStream(input)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                if (entry.name == MANIFEST) {
                    return runCatching { json.decodeFromString<BackupManifest>(zip.readBytes().decodeToString()) }
                        .getOrNull()?.takeIf { it.app == APP_ID }
                }
            }
        }
    }

    /** Unpacks the archive into [target] and returns its validated manifest. */
    private fun unpack(input: InputStream, target: File, totalBytes: Long, onProgress: (Float) -> Unit): BackupManifest {
        target.mkdirs()
        val root = target.canonicalFile
        val counting = CountingInputStream(input)
        var manifest: BackupManifest? = null
        val buffer = ByteArray(64 * 1024)
        val zip = ZipInputStream(BufferedInputStream(counting))
        while (true) {
            val entry = zip.nextEntry ?: break
            // The manifest comes first; anything else is not ours and is not unpacked at all.
            if (manifest == null && entry.name != MANIFEST) throw BackupFormatException(RestoreFailure.NOT_A_BACKUP)
            val out = File(root, entry.name).canonicalFile
            // Never write outside the staging directory ("zip slip").
            if (!out.path.startsWith(root.path + File.separator)) throw BackupFormatException(RestoreFailure.CORRUPT)
            if (entry.isDirectory) {
                out.mkdirs()
                continue
            }
            out.parentFile?.mkdirs()
            out.outputStream().use { sink ->
                while (true) {
                    val read = zip.read(buffer)
                    if (read < 0) break
                    sink.write(buffer, 0, read)
                    if (totalBytes > 0) onProgress((counting.count.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f))
                }
            }
            if (entry.name == MANIFEST) {
                // Fail fast, before unpacking gigabytes this version cannot use.
                manifest = validate(runCatching { json.decodeFromString<BackupManifest>(out.readText()) }.getOrNull())
            }
        }
        return validate(manifest)
    }

    private fun validate(manifest: BackupManifest?): BackupManifest {
        if (manifest == null || manifest.app != APP_ID) throw BackupFormatException(RestoreFailure.NOT_A_BACKUP)
        val dbVersion = app.db.openHelper.readableDatabase.version
        if (manifest.format > FORMAT || manifest.dbVersion > dbVersion) throw BackupFormatException(RestoreFailure.NEWER_VERSION)
        if (manifest.dbVersion < dbVersion) {
            // Older table layouts would need migrating; there is only one layout so far.
            throw BackupFormatException(RestoreFailure.CORRUPT)
        }
        return manifest
    }

    internal inline fun readRows(file: File, onRow: (JsonObject) -> Unit) {
        file.inputStream().buffered().use { stream ->
            for (row in json.decodeToSequence<JsonObject>(stream, DecodeSequenceMode.ARRAY_WRAPPED)) onRow(row)
        }
    }

    private fun move(from: File, to: File) {
        if (to.exists()) to.deleteRecursively()
        if (!from.exists()) from.mkdirs()
        if (from.renameTo(to)) return
        if (!from.copyRecursively(to, overwrite = true)) throw IOException("Could not move ${from.name}")
        from.deleteRecursively()
    }

    private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
        var count = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }

    // ----------------------------------------------------------------- database

    /** All tables holding user data (no SQLite/Room bookkeeping, no FTS shadow tables). */
    internal fun userTables(db: SupportSQLiteDatabase): List<String> {
        val all = ArrayList<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").use { cursor ->
            while (cursor.moveToNext()) all += cursor.getString(0)
        }
        val virtual = ArrayList<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND sql LIKE 'CREATE VIRTUAL TABLE%'").use { cursor ->
            while (cursor.moveToNext()) virtual += cursor.getString(0)
        }
        return all.filter { name ->
            name != "android_metadata" && name != "room_master_table" && name != MARKER_TABLE && !name.startsWith("sqlite_") &&
                virtual.none { name.startsWith("${it}_") }
        }
    }

    internal fun columnsOf(db: SupportSQLiteDatabase, table: String): Set<String> {
        val columns = LinkedHashSet<String>()
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) columns += cursor.getString(name)
        }
        return columns
    }

    private fun countRows(db: SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM `$table`").use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** The token of the last restore whose tables committed, or null. */
    private fun committedToken(db: SupportSQLiteDatabase): String? {
        val exists = db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = '$MARKER_TABLE'").use { it.moveToFirst() }
        if (!exists) return null
        return db.query("SELECT token FROM `$MARKER_TABLE` LIMIT 1").use { if (it.moveToFirst()) it.getString(0) else null }
    }

    /** Streams the rows of [table] selected by [filter] as a JSON array of objects; returns the count. */
    private inline fun dumpTable(db: SupportSQLiteDatabase, table: String, filter: RowFilter, out: OutputStream, onRow: (JsonObject) -> Unit): Int {
        val writer = out.writer()
        writer.write("[")
        var count = 0
        val sql = "SELECT * FROM `$table`" + (filter.where?.let { " WHERE $it" } ?: "")
        db.query(sql, filter.args).use { cursor ->
            val names = cursor.columnNames
            while (cursor.moveToNext()) {
                if (count > 0) writer.write(",")
                count++
                val row = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(names.size)
                for (i in names.indices) {
                    row[names[i]] = when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> JsonNull
                        Cursor.FIELD_TYPE_INTEGER -> JsonPrimitive(cursor.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> JsonPrimitive(cursor.getDouble(i))
                        Cursor.FIELD_TYPE_BLOB -> JsonObject(mapOf(BLOB to JsonPrimitive(Base64.encodeToString(cursor.getBlob(i), Base64.NO_WRAP))))
                        else -> JsonPrimitive(cursor.getString(i))
                    }
                }
                val json = JsonObject(row)
                onRow(json)
                writer.write(json.toString())
            }
        }
        writer.write("]")
        writer.flush()
        return count
    }

    companion object {
        const val APP_ID = "BetterNotes"
        const val FORMAT = 1
        const val MIME_TYPE = "application/zip"
        internal const val MANIFEST = "manifest.json"
        internal const val SETTINGS = "settings.json"
        internal const val DB_DIR = "db/"
        private const val BLOB = "\$blob"
        private const val MARKER_TABLE = "restore_marker"
    }
}
