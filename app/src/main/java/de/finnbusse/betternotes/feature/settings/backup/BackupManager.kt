package de.finnbusse.betternotes.feature.settings.backup

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Base64
import androidx.sqlite.db.SupportSQLiteDatabase
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.CommitDurability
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
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.time.format.DateTimeFormatter
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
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
    /**
     * How many user files (`files/…`) the archive holds at least (since 1.2; null before). An
     * archive with fewer is incomplete. The archive a server restore puts together keeps the
     * number of its first part and holds more.
     */
    val files: Int? = null,
)

/** What a backup that was written holds. */
data class BackupContent(
    /** False: some changes could not be saved first; their pages are in the backup as last saved. */
    val allSaved: Boolean = true,
    /**
     * Titles of the notebooks with files the storage did not give back. Everything that can be
     * read is in the backup; those pages are missing, damaged or from before their last save.
     */
    val incomplete: List<String> = emptyList(),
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
 * lets [recoverInterruptedRestore] do the same after a process death or a power cut: each step is
 * on disk before the next one relies on it, and the previous files go last.
 */
class BackupManager(
    private val app: AppContainer,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    private val filesDir: File get() = app.files.docsRoot.parentFile!!
    private val stagingDir: File get() = File(filesDir, "restore-staging")
    private val journalFile: File get() = File(filesDir, "restore.journal")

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
     * Writes a backup to [destination]. Returns null when writing failed, otherwise what it holds
     * (see [exportTo]).
     */
    suspend fun export(destination: Uri, onProgress: (Float) -> Unit = {}): BackupContent? = withContext(io) {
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

    /**
     * Writes the backup archive to [output] (not closed).
     *
     * One bad file must not cost the backup of everything else. A page file the storage does not
     * give back is left out and its previous generation taken; without a good one an empty page
     * file goes in, so a restore shows the page as damaged and not as an empty healthy one. The
     * notebooks concerned are in [BackupContent.incomplete].
     */
    suspend fun exportTo(output: OutputStream, onProgress: (Float) -> Unit = {}): BackupContent {
        val allSaved = app.pageStore.flushAll()
        return withContext(io) {
            val files = listOf("docs" to app.files.docsRoot, "stickers" to app.files.stickersDir).flatMap { (name, root) ->
                BackupFiles.select(root).map { "files/$name/${it.relativeTo(root).invariantSeparatorsPath}" to it }
            }
            val unreadable = LinkedHashSet<File>()
            val everything = ArchiveSelection(tables = { _, _ -> RowFilter.ALL }, files = files, settings = true)
            writeArchive(output, everything, onUnreadable = { unreadable += it }, onProgress = onProgress)
            // On disk before anybody relies on it (or deletes an older one). A provider that takes
            // the bytes through a pipe has nothing to sync.
            if (output is FileOutputStream) runCatching { output.fd.sync() }
            BackupContent(allSaved, unreadable.mapNotNull { ownerOf(it) }.distinct())
        }
    }

    /** What the user knows the library file [file] as part of; null when it belongs to nothing any more. */
    private suspend fun ownerOf(file: File): String? {
        val path = file.relativeTo(filesDir).invariantSeparatorsPath.split('/')
        if (path.first() == "stickers") return app.context.getString(R.string.editor_stickers_title)
        val pageId = DocumentFiles.pageIdOf(file.name)
        // The page may have been deleted while the backup was written.
        if (pageId != null && app.db.pageDao().get(pageId) == null) return null
        return path.getOrNull(1)?.let { app.db.documentDao().get(it) }?.title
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
     *
     * With [onUnreadable] a file that cannot be read is not the end of the archive: it is told
     * about and handled as [exportTo] says. Without it, reading errors are thrown.
     */
    internal fun writeArchive(
        output: OutputStream,
        selection: ArchiveSelection,
        observer: ArchiveObserver? = null,
        onUnreadable: ((File) -> Unit)? = null,
        onProgress: (Float) -> Unit = {},
    ): BackupManifest {
        val files = if (onUnreadable == null) selection.files else readable(selection.files, onUnreadable)
        val totalBytes = files.sumOf { it.second?.length() ?: 0L }.coerceAtLeast(1L)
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
                    files = files.size,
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
            if (file != null) {
                val whole = read(file, buffer, tolerant = onUnreadable != null) { read ->
                    zip.write(buffer, 0, read)
                    observer?.fileBytes(buffer, read)
                    written += read
                    onProgress((written.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f))
                }
                if (!whole) onUnreadable?.invoke(file)
            }
            zip.closeEntry()
        }
        zip.finish()
        zip.flush()
        onProgress(1f)
        return manifest
    }

    /**
     * Reads [file] into [buffer] piece by piece. Returns false when reading fails and [tolerant]
     * is set (what was read before that has been passed on); errors of [onRead] are always thrown.
     */
    private inline fun read(file: File, buffer: ByteArray, tolerant: Boolean, onRead: (Int) -> Unit): Boolean {
        val input = try {
            file.inputStream()
        } catch (e: IOException) {
            if (tolerant) return false else throw e
        }
        input.use {
            while (true) {
                val read = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    if (tolerant) return false else throw e
                }
                if (read < 0) return true
                onRead(read)
            }
        }
    }

    /**
     * [files] as they can be archived: [onUnreadable] is told of every page file that is damaged
     * or cannot be read and of every other file that cannot be read. Null in place of a file: an
     * empty entry (see [exportTo]).
     */
    private fun readable(files: List<Pair<String, File>>, onUnreadable: (File) -> Unit): List<Pair<String, File?>> {
        return files.mapNotNull { entry ->
            val (name, file) = entry
            val opens = try {
                file.inputStream().use { it.read() }
                true
            } catch (e: IOException) {
                false
            }
            val page = DocumentFiles.pageIdOf(file.name) != null && file.name.endsWith(DocumentFiles.PAGE_EXTENSION)
            if (!opens || (page && BackupFiles.isDamagedPage(file))) onUnreadable(file)
            when {
                opens -> entry
                !page -> null
                BackupFiles.isReadable(File(file.path + DocumentFiles.PREVIOUS_SUFFIX)) -> null
                else -> name to null
            }
        }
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
            // An earlier restore that cannot be finished or taken back yet still needs its files.
            if (!settleRestore()) return@withContext RestoreResult.Failed(RestoreFailure.IO)
            val staging = stagingDir
            staging.deleteRecursively()
            try {
                // 1. Unpack and validate; the live library is not touched yet.
                val manifest = try {
                    unpack(input, staging, totalBytes) { onProgress(it * 0.7f) }
                } catch (e: BackupFormatException) {
                    return@withContext RestoreResult.Failed(e.reason)
                } catch (e: IOException) {
                    // An archive that ends in the middle of an entry is damaged, too.
                    val damaged = e is ZipException || e is EOFException
                    return@withContext RestoreResult.Failed(if (damaged) RestoreFailure.CORRUPT else RestoreFailure.IO)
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

                // 2. The new files are on disk before anything moves, the journal before the first
                // rename, the renames before the tables that rely on them.
                val token = UUID.randomUUID().toString()
                try {
                    trees.forEach { it.staged.mkdirs() }
                    var synced = 0
                    val files = File(staging, "files")
                    val total = files.walk().count { it.isFile }.coerceAtLeast(1)
                    DurableFiles.syncTree(files) { onProgress(0.7f + 0.1f * ++synced / total) }
                    // Leftovers must not be taken for the library of this restore.
                    if (!trees.all { it.backup.deleteRecursively() }) throw IOException("leftovers cannot be deleted")
                    DurableFiles.write(journalFile, json.encodeToString(Journal(token)))
                } catch (e: IOException) {
                    return@withContext RestoreResult.Failed(RestoreFailure.IO)
                }
                // Open pages hold the old content and would write it over the restored files.
                app.pageStore.invalidateAll()

                // 3. Swap files, then replace the tables in one transaction.
                try {
                    swapFiles()
                    replaceTables(currentTables, tableFiles, token)
                } catch (e: Exception) {
                    // A commit that failed half-way must not leave a transaction open on the connection.
                    runCatching { app.db.openHelper.writableDatabase.execSQL("ROLLBACK") }
                    rollBackFiles()
                    return@withContext RestoreResult.Failed(if (e is IOException) RestoreFailure.IO else RestoreFailure.CORRUPT)
                }
                finishRestore { CommitDurability.committedToDisk(app.db) }
                onProgress(0.95f)

                // 4. Preferences travel with the backup.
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
     * the end of the database transaction). Safe to call at any time: a restore that is running in
     * this process (for example in another window) is waited for, and so is anybody else who is
     * busy with the library. Returns false when it cannot be brought to an end now: the library
     * may be between two states, and nobody may back it up.
     */
    suspend fun recoverInterruptedRestore(): Boolean = app.restoreLock.withLock { settleRestore() }

    /** [recoverInterruptedRestore] for those who hold the restore lock already. */
    internal suspend fun settleRestore(): Boolean = withContext(io) {
        recoverInterruptedRestoreBlocking()
        !restorePending
    }

    /** True from the first change a restore makes to the library until it is over (or taken back). */
    internal val restorePending: Boolean get() = journalFile.exists()

    private fun recoverInterruptedRestoreBlocking() {
        val journal = journalFile
        if (!journal.exists()) {
            // No restore was in flight; a stale staging directory is just leftovers.
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            return
        }
        val token = runCatching { json.decodeFromString<Journal>(journal.readText()).token }.getOrNull().orEmpty()
        val committed = token.isNotEmpty() && committedToken(app.db.openHelper.readableDatabase) == token
        if (committed) {
            // Restored files that are still staged: a power cut took their renames back.
            if (runCatching { swapFiles() }.isFailure) return
        }
        if (committed && trees.first().live.isDirectory) {
            // The commit is an earlier process's (or an older version's): make sure of it here.
            finishRestore { CommitDurability.flushLog(app.db) }
        } else {
            rollBackFiles()
        }
        if (!journal.exists()) stagingDir.deleteRecursively()
    }

    /** One of the file trees a restore replaces: the live one, the previous one, the restored one. */
    private class Tree(val live: File, val backup: File, val staged: File)

    private val trees: List<Tree>
        get() = listOf("docs", "stickers").map { Tree(File(filesDir, it), File(filesDir, "$it.bak"), File(stagingDir, "files/$it")) }

    /**
     * Puts the staged files in place and keeps the current ones next to them. Can be repeated: a
     * tree that is not staged any more is in place already.
     */
    private fun swapFiles() {
        for (tree in trees) {
            if (!tree.staged.isDirectory) continue
            // With the previous files set aside, whatever is live is not the library.
            if (tree.backup.exists()) tree.live.deleteRecursively() else move(tree.live, tree.backup)
            move(tree.staged, tree.live)
        }
        DurableFiles.syncDirectory(File(stagingDir, "files"))
        DurableFiles.syncDirectory(filesDir)
    }

    /**
     * The transaction committed: drop the previous files and derived caches. While the commit
     * could still be lost ([onDisk] says no) the previous files and the journal stay, and the
     * next start decides again. The journal also stays until the server backup knows of the restore.
     */
    private fun finishRestore(onDisk: () -> Boolean) {
        val done = onDisk()
        if (done) trees.forEach { it.backup.deleteRecursively() }
        File(app.context.cacheDir, "thumbs").deleteRecursively()
        // Notebooks on the server that the restored library lacks were not deleted here.
        val told = runCatching { app.serverBackup.onLibraryReplaced() }.isSuccess
        if (done && told) journalFile.delete()
    }

    /** The transaction did not commit: put the previous files back. */
    private fun rollBackFiles() {
        for (tree in trees) {
            if (!tree.backup.exists()) continue
            tree.live.deleteRecursively()
            tree.backup.renameTo(tree.live)
        }
        DurableFiles.syncDirectory(filesDir)
        // While previous files are not back in place, the next start has to try again.
        if (trees.none { it.backup.exists() }) journalFile.delete()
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
        val archive = ArchiveInput(input)
        var manifest: BackupManifest? = null
        var entries = 0L
        var files = 0
        val buffer = ByteArray(64 * 1024)
        val zip = ZipInputStream(BufferedInputStream(archive))
        while (true) {
            val entry = zip.nextEntry ?: break
            entries++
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
                    if (totalBytes > 0) onProgress((archive.count.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f))
                }
            }
            if (entry.name == MANIFEST) {
                // Fail fast, before unpacking gigabytes this version cannot use.
                manifest = validate(runCatching { json.decodeFromString<BackupManifest>(out.readText()) }.getOrNull())
            } else if (entry.name.startsWith(FILES_DIR)) {
                files++
            }
        }
        val valid = validate(manifest)
        // Cut off between two entries, or an entry in the middle that cannot be found any more.
        if (archive.declaredEntries() != entries || files < (valid.files ?: 0)) throw BackupFormatException(RestoreFailure.CORRUPT)
        return valid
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
        DurableFiles.syncTree(to)
        from.deleteRecursively()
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
        private const val FILES_DIR = "files/"
        private const val BLOB = "\$blob"
        private const val MARKER_TABLE = "restore_marker"
    }
}
