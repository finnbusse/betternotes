package de.finnbusse.betternotes.core.data.safety

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import de.finnbusse.betternotes.core.data.db.LibraryReading
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/**
 * Copies of the healthy library database (`docs/DATA-SAFETY.md`, "The library can be rebuilt"),
 * next to the other safety copies in `<noBackupFilesDir>/db-safety`: one per day of use
 * (`daily-…`, the last [KEEP_DAILY] are kept) and one before a new version of the app opens the
 * database (`update-…`, the last [KEEP_UPDATES]).
 *
 * SQLite makes the copy itself from a connection of its own while the app goes on, so it is one
 * consistent state. It counts only after `PRAGMA integrity_check` has read it completely; until
 * then it has a `.part` name that nobody uses. An older copy goes only after a newer one is
 * complete. With little storage no copy is made and only the newest stays ([relieve]).
 *
 * The copies are optional in every respect: nothing waits for one, and no failure here keeps the
 * app from starting.
 */
class DatabaseCopies(
    private val context: Context,
    private val files: DocumentFiles,
    private val name: String = AppDatabase.NAME,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    /** Free bytes; replaced in tests. */
    private val freeBytes: () -> Long = files::freeBytes,
) {
    enum class Kind(internal val prefix: String, internal val keep: Int) { DAILY("daily-", KEEP_DAILY), UPDATE("update-", KEEP_UPDATES) }

    /** What the app knows about a copy, stored next to it. */
    @Serializable
    internal data class Info(
        /** Grows with every copy: the newest is the one with the highest, whatever the clock said. */
        val sequence: Long,
        /** Name of the library it is of ([DeletionNotes.Content.library]). */
        val library: String,
        /** Number of the last deletion note when it was made. */
        val notes: Long,
        val schema: Int,
        val documents: Int,
        /** The last description written before it was made ([NotebookDescription.revision]). */
        val described: Long = 0,
        /** When it was made: page files that are newer were written after it. */
        val madeAt: Long = 0,
    )

    internal class Copy(val folder: File, val info: Info, name: String) {
        val database: File = File(folder, name)
    }

    private val root: File get() = DatabaseSafety.directory(context)
    private val live: File get() = context.getDatabasePath(name)

    /** The finished copies, newest first. */
    internal fun list(): List<Copy> = root.listFiles { file -> file.isDirectory && !file.name.endsWith(PART) && kindOf(file) != null }.orEmpty()
        .mapNotNull { folder -> SafetyFile.read(File(folder, INFO), Info.serializer())?.let { Copy(folder, it, name) } }
        .sortedByDescending { it.info.sequence }

    private fun kindOf(folder: File): Kind? = Kind.entries.firstOrNull { folder.name.startsWith(it.prefix) }

    /** Bytes everything in the folder of the copies takes, also the damaged databases that were kept. */
    fun size(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Reads the whole database file [file] and checks it. False when SQLite finds something wrong
     * with it; null when that cannot be said (it is busy or cannot be opened). Never changes it.
     *
     * What the check says about the inverted index of the full text search does not count: newer
     * versions of SQLite look at it, too, and complain on a connection that must not write
     * ("unable to validate the inverted index for FTS4 table"), although nothing is wrong. That
     * index holds nothing that is not in the pages.
     */
    internal fun isIntact(file: File): Boolean? = try {
        open(file, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("PRAGMA integrity_check($MAX_MESSAGES)", null).use { c ->
                val messages = buildList { while (c.moveToNext()) add(c.getString(0).orEmpty()) }
                messages.isNotEmpty() && messages.all { it.equals("ok", ignoreCase = true) || INDEX_MESSAGE in it }
            }
        }
    } catch (e: android.database.sqlite.SQLiteDatabaseCorruptException) {
        false
    } catch (e: SQLException) {
        if (e.message.orEmpty().contains("not a database")) false else null
    }

    /** So much must be free for [take]: room for the copy and for SQLite to make it, and [RESERVE_BYTES] besides. */
    internal fun needs(): Long = RESERVE_BYTES + 2 * (live.length() + File(live.path + "-wal").length())

    /**
     * Makes a copy of the live database; [described] is [LibraryDescriber.lastRevision]. Returns
     * false when there is nothing worth a copy, too little storage or the copy did not turn out
     * well; what was there before stays then.
     */
    suspend fun take(kind: Kind, described: () -> Long): Boolean = withContext(io) {
        val source = live
        if (!source.isFile) return@withContext false
        if (freeBytes() < needs()) {
            relieve()
            return@withContext false
        }
        val staging = File(root, "${kind.prefix}$PART")
        try {
            // Before the rows are read: what is deleted from here on has a higher number.
            val notes = files.notes.read()
            val before = described()
            val madeAt = now()
            staging.deleteRecursively()
            if (!DurableFiles.makeDirectory(staging)) return@withContext false
            val copy = File(staging, name)
            copyLive(source, copy)
            val (schema, documents) = open(copy, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.version to if (hasLibrary(db)) db.rawQuery("SELECT COUNT(*) FROM documents", null).use { it.moveToFirst(); it.getInt(0) } else 0
            }
            // An empty library is not worth a copy, and must not push out one that holds something.
            if (documents == 0 || isIntact(copy) != true || (schema == AppDatabase.VERSION && LibraryReading.isBroken(context, copy))) return@withContext false
            val sequence = (list().maxOfOrNull { it.info.sequence } ?: 0) + 1
            SafetyFile.write(File(staging, INFO), Info.serializer(), Info(sequence, notes.library, notes.number, schema, documents, before, madeAt))
            DurableFiles.syncTree(staging)
            val target = freshFolder("${kind.prefix}${DatabaseSafety.stamp(now())}")
            if (!staging.renameTo(target)) return@withContext false
            DurableFiles.syncDirectory(root)
            Log.i(TAG, "the library database was copied")
            prune(kind)
            true
        } catch (e: IOException) {
            Log.w(TAG, "the library database could not be copied: ${e.javaClass.simpleName}")
            false
        } catch (e: SQLException) {
            Log.w(TAG, "the library database could not be copied: ${e.javaClass.simpleName}")
            false
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Older copies of [kind] than the ones that are kept; only called after a newer one is complete. */
    private fun prune(kind: Kind) {
        list().filter { kindOf(it.folder) == kind }.drop(kind.keep).forEach { it.folder.deleteRecursively() }
    }

    /** With little storage left the oldest copies go until there is [enough]; the newest stays, whatever its kind. */
    fun relieve(enough: () -> Boolean = { false }) {
        for (copy in list().drop(1).asReversed()) {
            if (enough()) return
            copy.folder.deleteRecursively()
        }
    }

    /** The lowest note number of all copies: what was noted as deleted before is in none of them. Null without copies. */
    internal fun oldestNote(): Long? = list().minOfOrNull { it.info.notes }

    /**
     * Opens the newest intact copy that belongs to [library] (any, when the library has lost its
     * name) for [block]. Reads a scratch copy, so that the copy itself stays what it is and one of
     * an older schema is migrated on the way; a tablet too full for that reads the copy itself,
     * without changing it. [block] gets null when there is none that can be read.
     */
    internal suspend fun <T> withNewest(library: String, block: suspend (AppDatabase?, Info?) -> T): T {
        val scratch = File(root, "reading$PART")
        try {
            for (copy in withContext(io) { list() }) {
                val info = copy.info
                if (library.isNotEmpty() && info.library.isNotEmpty() && info.library != library) continue
                if (info.schema > AppDatabase.VERSION || withContext(io) { isIntact(copy.database) } != true) continue
                val file = withContext(io) {
                    scratch.deleteRecursively()
                    runCatching { File(scratch, name).also { copy.database.copyTo(it) } }.getOrNull()
                } ?: copy.database.takeIf { info.schema == AppDatabase.VERSION } ?: continue
                // Without a log of its own, only reading changes nothing in the file.
                val opened = Room.databaseBuilder(context, AppDatabase::class.java, file.absolutePath)
                    .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                    .build()
                try {
                    if (runCatching { LibraryReading.read(opened) }.isSuccess) return block(opened, info)
                } finally {
                    opened.close()
                }
            }
        } finally {
            withContext(io) { scratch.deleteRecursively() }
        }
        return block(null, null)
    }

    /** `VACUUM INTO` where SQLite has it (3.27, Android 11), else the files while nobody can write. */
    private fun copyLive(source: File, copy: File) {
        try {
            open(source, SQLiteDatabase.OPEN_READONLY).use { it.execSQL("VACUUM INTO ?", arrayOf(copy.path)) }
        } catch (e: SQLException) {
            copy.delete()
            copyFiles(source, copy)
        }
    }

    internal fun copyFiles(source: File, copy: File) {
        open(source, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).use { db ->
            // Nobody can commit meanwhile, and so nobody moves the log into the database either.
            db.beginTransactionNonExclusive()
            try {
                for (suffix in listOf("", "-wal")) {
                    val from = File(source.path + suffix)
                    if (from.isFile) from.copyTo(File(copy.path + suffix), overwrite = true)
                }
            } finally {
                db.endTransaction()
            }
        }
        // One file from here on: opening without the log mode moves the log into the database.
        open(copy, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            db.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
        }
        if (File(copy.path + "-wal").length() > 0) throw IOException("the log of the copy could not be folded in")
        File(copy.path + "-wal").delete()
        File(copy.path + "-shm").delete()
    }

    private fun hasLibrary(db: SQLiteDatabase): Boolean =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'documents'", null).use { it.moveToFirst() }

    /** The document ids in the database [file], as far as they can be read; null when they cannot. */
    internal fun documentsIn(file: File): List<String>? = try {
        open(file, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT id FROM documents NOT INDEXED", null).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }
        }
    } catch (e: SQLException) {
        null
    }

    private fun freshFolder(label: String): File {
        var target = File(root, label)
        var n = 1
        while (target.exists()) target = File(root, "$label-${n++}")
        return target
    }

    companion object {
        private const val TAG = "DatabaseCopies"
        private const val PART = ".part"
        internal const val INFO = "copy.json"
        private const val MAX_MESSAGES = 100
        private const val INDEX_MESSAGE = "inverted index for FTS"

        const val KEEP_DAILY = 3
        const val KEEP_UPDATES = 2

        /** So much storage must stay free besides a copy; with less, all copies but the newest go. */
        const val RESERVE_BYTES = 100L * 1024 * 1024

        /** The framework's own handler deletes a database it finds damaged: never here. */
        private val KEEP_DAMAGED = DatabaseErrorHandler { Log.w(TAG, "a database is damaged; it is kept") }

        private fun open(file: File, flags: Int): SQLiteDatabase =
            SQLiteDatabase.openDatabase(file.path, null, flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS, KEEP_DAMAGED)
    }
}
