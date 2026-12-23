package de.finnbusse.betternotes.core.data.db

import android.util.Log
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Makes sure that what a transaction changed is on disk before files it no longer needs are
 * deleted (`docs/DATA-SAFETY.md`, "Commits and power loss").
 *
 * Android syncs the write-ahead log only now and then (`synchronous = NORMAL`): after a power cut
 * the last transactions can be undone. If page files were deleted in the meantime, their rows come
 * back without them. The library therefore syncs the log at every commit ([configure]). Its
 * transactions are few and small and never on the drawing path, a sync costs less than writing one
 * page file, and unlike a checkpoint it cannot be blocked by a reader.
 *
 * Whoever deletes files still asks [committedToDisk] first, and keeps them when the answer is no.
 */
object CommitDurability {
    private const val TAG = "CommitDurability"
    private const val FULL = 2L

    /** For `onConfigure`: from now on every commit is on disk when it returns. */
    fun configure(db: SupportSQLiteDatabase) = db.execSQL("PRAGMA synchronous = FULL")

    /**
     * True when everything this process committed to [database] is on disk. False (keep the files)
     * when that cannot be said. Blocking; call it after the transaction, never inside one.
     */
    @Synchronized
    fun committedToDisk(database: RoomDatabase): Boolean = ask(database) { db ->
        // The framework may have replaced the connection since it was configured.
        syncsEveryCommit(db) || flush(db)
    }

    /** Like [committedToDisk], also for what an earlier process (or an older version of the app) committed. */
    @Synchronized
    fun flushLog(database: RoomDatabase): Boolean = ask(database, ::flush)

    private inline fun ask(database: RoomDatabase, test: (SupportSQLiteDatabase) -> Boolean): Boolean = try {
        val db = database.openHelper.writableDatabase
        (!db.inTransaction() && test(db)).also { if (!it) Log.w(TAG, "the last commit may not be on disk yet; files are kept") }
    } catch (e: RuntimeException) {
        // An SQLException, or an IllegalStateException when the database was closed.
        Log.w(TAG, "the log could not be synced: ${e.javaClass.simpleName}")
        false
    }

    /** Whether the connection that writes syncs every commit (a plain query could ask another connection). */
    private fun syncsEveryCommit(db: SupportSQLiteDatabase): Boolean {
        db.beginTransactionNonExclusive()
        try {
            return db.query("PRAGMA synchronous").use { it.moveToFirst() && it.getLong(0) >= FULL }
        } finally {
            db.endTransaction()
        }
    }

    /** Moves the whole log into the database file and syncs both. False when a reader is in the way. */
    private fun flush(db: SupportSQLiteDatabase): Boolean {
        configure(db)
        var done = false
        try {
            done = db.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() && it.getInt(0) == 0 }
        } finally {
            // Commits from before are still only in the log: the next caller has to ask again.
            if (!done) db.execSQL("PRAGMA synchronous = NORMAL")
        }
        return done
    }
}
