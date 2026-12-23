package de.finnbusse.betternotes.core.data.db

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteTransactionListener
import android.os.CancellationSignal
import android.util.Pair
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import java.util.Locale

/**
 * Lets Room go on after SQLite found the database damaged while the app was using it. Android
 * closes and replaces the file then, but Room keeps the connection it opened first: every query
 * would fail with "connection is closed" until the process ends, and the library could not be
 * rebuilt (`docs/DATA-SAFETY.md`, "The library can be rebuilt").
 *
 * The one database this helper hands out always stands for the open one behind it. When that has
 * been closed underneath, the next call opens the database that took its place; Room prepares it
 * like a first one (`Callback.onOpen`), change tracking included. The call that ran into the damage
 * still fails, and so does the rest of its transaction. After [close] nothing is opened again.
 * [replace] does the same for a database only the app finds unreadable.
 */
internal class ReopeningHelper(private val inner: SupportSQLiteOpenHelper) : SupportSQLiteOpenHelper by inner {
    private val database = ReopeningDatabase()

    @Volatile
    private var closed = false

    override val writableDatabase: SupportSQLiteDatabase
        get() = database.also { it.current() }

    override val readableDatabase: SupportSQLiteDatabase get() = writableDatabase

    override fun close() {
        closed = true
        inner.close()
    }

    /**
     * Closes the database, lets [setAside] move its files away and opens an empty one with the next
     * call. For a database that SQLite itself does not find damaged.
     */
    @Synchronized
    fun replace(setAside: () -> Boolean): Boolean {
        inner.close()
        return setAside()
    }

    private inner class ReopeningDatabase : SupportSQLiteDatabase {
        @Volatile
        private var opened: SupportSQLiteDatabase? = null

        fun current(): SupportSQLiteDatabase {
            val now = opened
            if (now != null && (closed || now.isOpen)) return now
            return inner.writableDatabase.also { opened = it }
        }

        /** Closed means closed for good: a database that was replaced is opened by the next call. */
        override val isOpen: Boolean get() = !closed || opened?.isOpen == true

        override fun compileStatement(sql: String): SupportSQLiteStatement = current().compileStatement(sql)
        override fun beginTransaction() = current().beginTransaction()
        override fun beginTransactionNonExclusive() = current().beginTransactionNonExclusive()
        override fun beginTransactionReadOnly() = current().beginTransactionReadOnly()
        override fun beginTransactionWithListener(transactionListener: SQLiteTransactionListener) =
            current().beginTransactionWithListener(transactionListener)
        override fun beginTransactionWithListenerNonExclusive(transactionListener: SQLiteTransactionListener) =
            current().beginTransactionWithListenerNonExclusive(transactionListener)
        override fun beginTransactionWithListenerReadOnly(transactionListener: SQLiteTransactionListener) =
            current().beginTransactionWithListenerReadOnly(transactionListener)
        override fun endTransaction() = current().endTransaction()
        override fun setTransactionSuccessful() = current().setTransactionSuccessful()
        override fun inTransaction(): Boolean = current().inTransaction()
        override val isDbLockedByCurrentThread: Boolean get() = current().isDbLockedByCurrentThread
        override fun yieldIfContendedSafely(): Boolean = current().yieldIfContendedSafely()
        override fun yieldIfContendedSafely(sleepAfterYieldDelayMillis: Long): Boolean = current().yieldIfContendedSafely(sleepAfterYieldDelayMillis)
        override val isExecPerConnectionSQLSupported: Boolean get() = current().isExecPerConnectionSQLSupported
        override fun execPerConnectionSQL(sql: String, bindArgs: Array<out Any?>?) = current().execPerConnectionSQL(sql, bindArgs)
        override var version: Int
            get() = current().version
            set(value) { current().version = value }
        override val maximumSize: Long get() = current().maximumSize
        override fun setMaximumSize(numBytes: Long): Long = current().setMaximumSize(numBytes)
        override var pageSize: Long
            get() = current().pageSize
            set(value) { current().pageSize = value }
        override fun query(query: String): Cursor = current().query(query)
        override fun query(query: String, bindArgs: Array<out Any?>): Cursor = current().query(query, bindArgs)
        override fun query(query: SupportSQLiteQuery): Cursor = current().query(query)
        override fun query(query: SupportSQLiteQuery, cancellationSignal: CancellationSignal?): Cursor = current().query(query, cancellationSignal)
        override fun insert(table: String, conflictAlgorithm: Int, values: ContentValues): Long = current().insert(table, conflictAlgorithm, values)
        override fun delete(table: String, whereClause: String?, whereArgs: Array<out Any?>?): Int = current().delete(table, whereClause, whereArgs)
        override fun update(table: String, conflictAlgorithm: Int, values: ContentValues, whereClause: String?, whereArgs: Array<out Any?>?): Int =
            current().update(table, conflictAlgorithm, values, whereClause, whereArgs)
        override fun execSQL(sql: String) = current().execSQL(sql)
        override fun execSQL(sql: String, bindArgs: Array<out Any?>) = current().execSQL(sql, bindArgs)
        override val isReadOnly: Boolean get() = current().isReadOnly
        override fun needUpgrade(newVersion: Int): Boolean = current().needUpgrade(newVersion)
        override val path: String? get() = current().path
        override fun setLocale(locale: Locale) = current().setLocale(locale)
        override fun setMaxSqlCacheSize(cacheSize: Int) = current().setMaxSqlCacheSize(cacheSize)
        override fun setForeignKeyConstraintsEnabled(enabled: Boolean) = current().setForeignKeyConstraintsEnabled(enabled)
        override fun enableWriteAheadLogging(): Boolean = current().enableWriteAheadLogging()
        override fun disableWriteAheadLogging() = current().disableWriteAheadLogging()
        override val isWriteAheadLoggingEnabled: Boolean get() = current().isWriteAheadLoggingEnabled
        override val attachedDbs: List<Pair<String, String>>? get() = current().attachedDbs
        override val isDatabaseIntegrityOk: Boolean get() = current().isDatabaseIntegrityOk

        /** Room closes the helper; the framework closes a damaged database itself. */
        override fun close() = this@ReopeningHelper.close()
    }
}
