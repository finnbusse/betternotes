package de.finnbusse.betternotes.core.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import de.finnbusse.betternotes.core.data.DurableFiles
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps a copy of the database file before anything is allowed to change or replace it
 * (`docs/ARCHITECTURE.md`, "Database schema changes"; `docs/DATA-SAFETY.md`).
 *
 * - Before Room opens a database written by an older schema version, the database files are
 *   copied to `<noBackupFilesDir>/db-safety/v<old>-<date>/`. The last [KEEP] copies of each of
 *   the last [KEEP] schema versions are kept, so an upgrade that fails at every start does not
 *   push out the copies of the one before.
 *   If the copy cannot be made the database is not opened: no migration runs without it.
 * - A database SQLite reports as corrupt is copied to `…/db-safety/damaged-<date>/` before the
 *   framework replaces it with an empty one (its default reaction is to delete the file).
 *
 * The copies live outside the folders that cloud backup and device transfer carry.
 */
object DatabaseSafety {
    private const val TAG = "DatabaseSafety"
    private const val DIR = "db-safety"

    /** Number of copies kept per kind (upgrade copies of one schema version, damaged copies). */
    const val KEEP = 2

    /** The schema version of the first release; nothing has to be migrated to it. */
    private const val FIRST_VERSION = 1

    /** SQLite keeps `PRAGMA user_version`, where Room stores the schema version, at this offset of the file. */
    private const val USER_VERSION_OFFSET = 60L
    private val SUFFIXES = listOf("", "-wal", "-shm", "-journal")
    private val UPGRADE_COPY = Regex("v(\\d+)-.*")
    private val COPY = Regex("^(v\\d+|damaged|unknown)-")
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    fun directory(context: Context): File = File(context.noBackupFilesDir, DIR)

    /** The copies of this kind that exist, oldest first. Those of the healthy database next to them are `DatabaseCopies`' own. */
    fun copies(context: Context): List<File> =
        directory(context).listFiles { file -> file.isDirectory && COPY.containsMatchIn(file.name) }?.sortedBy { it.name }.orEmpty()

    /**
     * The schema version stored in the database file [db]: null when there is no file, 0 for a
     * file Room has not initialised, -1 when the file is not an SQLite database.
     */
    fun storedVersion(db: File): Int? {
        if (!db.isFile) return null
        return try {
            RandomAccessFile(db, "r").use { file ->
                if (file.length() < USER_VERSION_OFFSET + 4) return if (file.length() == 0L) 0 else -1
                val magic = ByteArray(SQLITE_MAGIC.size)
                file.readFully(magic)
                if (!magic.contentEquals(SQLITE_MAGIC)) return -1
                file.seek(USER_VERSION_OFFSET)
                file.readInt()
            }
        } catch (e: IOException) {
            -1
        }
    }

    /**
     * Call before the database [name] is opened by code that expects schema [currentVersion].
     * Copies the database when it was written by an older version and returns the copy's folder
     * (null when no copy was needed).
     *
     * @throws IOException when a copy was needed and could not be made; the database must then
     * not be opened.
     */
    @Throws(IOException::class)
    fun copyBeforeUpgrade(context: Context, name: String, currentVersion: Int, now: Long = System.currentTimeMillis()): File? {
        val db = context.getDatabasePath(name)
        var stored = storedVersion(db) ?: return null
        // Room uses a write-ahead log: until it is checkpointed (a process killed early) the header
        // of a young database still says 0, and that of a database just migrated the old version.
        // The real version is then only in the log.
        val log = File(db.path + "-wal")
        if (stored < currentVersion && log.length() > 0) {
            val known = try {
                maxOf(stored, WriteAheadLog.userVersion(log) ?: stored)
            } catch (e: IOException) {
                versionThroughSqlite(context, db)
            }
            // There is no schema before the first: whatever the log says, no migration can be due,
            // and an app that cannot copy (full storage) must still open.
            if (known == null && currentVersion <= FIRST_VERSION) return null
            stored = known ?: run {
                // The version cannot be found out: copy rather than risk a migration without one.
                val copy = copy(context, db, "unknown-${stamp(now)}")
                prune(context, prefix = "unknown-")
                Log.i(TAG, "database of unknown schema copied before it is opened")
                return copy
            }
        }
        if (stored <= 0 || stored >= currentVersion) return null
        val copy = copy(context, db, "v$stored-${stamp(now)}")
        pruneUpgrades(context)
        Log.i(TAG, "database of schema $stored copied before the upgrade to $currentVersion")
        return copy
    }

    /**
     * The schema version of [db] as SQLite reads it, write-ahead log included; null when it cannot
     * be read. SQLite works on a scratch copy of the database and its log (it rebuilds the log's
     * index without the `-shm` file), so the files Room opens next are never touched.
     */
    internal fun versionThroughSqlite(context: Context, db: File): Int? {
        val probe = File(directory(context), "probe.part")
        return try {
            probe.deleteRecursively()
            if (!probe.mkdirs()) return null
            for (suffix in listOf("", "-wal")) {
                val source = File(db.path + suffix)
                if (source.isFile) source.copyTo(File(probe, source.name))
            }
            val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            SQLiteDatabase.openDatabase(File(probe, db.name).path, null, flags).use { it.version }
        } catch (e: Exception) {
            Log.w(TAG, "the schema version could not be read: ${e.javaClass.simpleName}")
            null
        } finally {
            probe.deleteRecursively()
        }
    }

    /** Copies a database SQLite reported as corrupt. Never throws: the caller is an error handler. */
    fun keepDamaged(context: Context, db: File, now: Long = System.currentTimeMillis()): File? = try {
        copy(context, db, "damaged-${stamp(now)}").also { prune(context, prefix = "damaged-") }
    } catch (e: IOException) {
        Log.e(TAG, "the damaged database could not be copied: ${e.javaClass.simpleName}")
        null
    }

    /**
     * Moves the files of the damaged database [db] into the folder of the copies: like
     * [keepDamaged], but the database is gone from its place afterwards and no storage is needed.
     * Returns the folder, or null when that failed (then [db] is still there). Never throws.
     */
    fun setAside(context: Context, db: File, now: Long = System.currentTimeMillis()): File? {
        val target = freshFolder(context, "damaged-${stamp(now)}")
        if (!DurableFiles.makeDirectory(target)) return null
        // The database first: a log that is left without one is dropped by SQLite, while a database
        // without its log would look like an older one.
        for (suffix in SUFFIXES) {
            val source = File(db.path + suffix)
            if (!source.exists()) continue
            if (!source.renameTo(File(target, source.name)) && suffix.isEmpty()) {
                target.delete()
                return null
            }
        }
        DurableFiles.syncDirectory(target)
        db.parentFile?.let(DurableFiles::syncDirectory)
        prune(context, prefix = "damaged-")
        return target
    }

    private fun freshFolder(context: Context, label: String): File {
        val root = directory(context)
        var target = File(root, label)
        var n = 1
        while (target.exists()) target = File(root, "$label-${n++}")
        return target
    }

    private fun copy(context: Context, db: File, label: String): File {
        val root = directory(context)
        val target = freshFolder(context, label)
        val staging = File(root, target.name + ".part")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("cannot create ${staging.name}")
        try {
            // The write-ahead log belongs to the database: without it the last changes are missing.
            for (suffix in SUFFIXES) {
                val source = File(db.path + suffix)
                if (!source.isFile) continue
                val out = File(staging, source.name)
                source.inputStream().use { input ->
                    out.outputStream().use { output ->
                        input.copyTo(output)
                        output.fd.sync()
                    }
                }
                if (out.length() != source.length()) throw IOException("copy of ${source.name} is incomplete")
            }
            if (!staging.renameTo(target)) throw IOException("cannot finish ${target.name}")
        } catch (e: IOException) {
            staging.deleteRecursively()
            throw e
        }
        return target
    }

    private fun prune(context: Context, prefix: String) {
        val mine = copies(context).filter { it.name.startsWith(prefix) && !it.name.endsWith(".part") }
        mine.dropLast(KEEP).forEach { it.deleteRecursively() }
    }

    private fun pruneUpgrades(context: Context) {
        val byVersion = copies(context).filterNot { it.name.endsWith(".part") }
            .groupBy { UPGRADE_COPY.matchEntire(it.name)?.groupValues?.get(1)?.toIntOrNull() }
        val versions = byVersion.keys.filterNotNull().sorted()
        for (version in versions) {
            val copies = byVersion.getValue(version)
            val kept = if (version in versions.takeLast(KEEP)) copies.takeLast(KEEP) else emptyList()
            (copies - kept.toSet()).forEach { it.deleteRecursively() }
        }
    }

    internal fun stamp(now: Long): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))

    /**
     * Opens databases like the framework does, except that every commit is synced to disk
     * ([CommitDurability]) and a corrupt database is copied ([keepDamaged]) before the framework's
     * handler deletes it. [beforeReplaced] is told before anybody can see the empty database that
     * takes its place, [onDamaged] afterwards; both on the thread that ran into the damage, which
     * goes on with an exception. Others use the new database from then on ([ReopeningHelper]).
     */
    class OpenHelperFactory(
        private val onDamaged: (copy: File?) -> Unit = {},
        private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
        private val beforeReplaced: () -> Unit = {},
    ) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
            val inner = configuration.callback
            val context = configuration.context
            val callback = object : SupportSQLiteOpenHelper.Callback(inner.version) {
                override fun onConfigure(db: SupportSQLiteDatabase) {
                    inner.onConfigure(db)
                    CommitDurability.configure(db)
                }
                override fun onCreate(db: SupportSQLiteDatabase) = inner.onCreate(db)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = inner.onUpgrade(db, oldVersion, newVersion)
                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = inner.onDowngrade(db, oldVersion, newVersion)
                override fun onOpen(db: SupportSQLiteDatabase) = inner.onOpen(db)
                override fun onCorruption(db: SupportSQLiteDatabase) {
                    beforeReplaced()
                    val path = db.path
                    val copy = if (path != null && path != ":memory:") keepDamaged(context, File(path)) ?: setAside(context, File(path)) else null
                    inner.onCorruption(db)
                    onDamaged(copy)
                }
            }
            val helper = delegate.create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(configuration.name)
                    .callback(callback)
                    .noBackupDirectory(configuration.useNoBackupDirectory)
                    .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
                    .build(),
            )
            return ReopeningHelper(helper)
        }
    }
}
