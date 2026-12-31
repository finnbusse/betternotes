package de.finnbusse.betternotes.core.data.db

import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteAccessPermException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOutOfMemoryException
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Tells a database that is broken from one that cannot be read just now
 * (`docs/DATA-SAFETY.md`, "The library can be rebuilt").
 *
 * SQLite notices damage only in the structure of its file. A part of it that was overwritten with
 * something of the right form gives rows without a name, a kind of paper that does not exist, or a
 * database that Room does not take for its own. The library would run into that at every start.
 */
internal object LibraryReading {
    /** What the library is made of: the columns that must hold text ([key] of them finds a row), and those with a fixed set of names. */
    private enum class Table(val table: String, val required: List<String>, val names: Map<String, List<String>> = emptyMap(), val key: List<String> = required.take(1)) {
        FOLDERS("folders", listOf("id", "name")),
        DOCUMENTS(
            "documents", listOf("id", "title"),
            mapOf("type" to namesOf<DocumentType>(), "scrollMode" to namesOf<ScrollMode>(), "defaultTemplate" to namesOf<PaperTemplate>()),
        ),
        PAGES("pages", listOf("id", "docId"), mapOf("template" to namesOf<PaperTemplate>())),
        TAGS("tags", listOf("id", "name")),
        DOCUMENT_TAGS("document_tags", listOf("docId", "tagId"), key = listOf("docId", "tagId")),
        TABS("open_tabs", listOf("docId")),
        RECORDINGS("recordings", listOf("id", "docId", "title", "fileName")),
        ;

        /**
         * Counts the rows that cannot become an object. Not `IS NULL`: SQLite knows that these
         * columns are never null and does not look.
         */
        val unreadable: String = "SELECT COUNT(*) FROM $table WHERE " + (
            required.map { "typeof($it) = 'null'" } +
                names.map { (column, names) -> "typeof($column) = 'null' OR $column NOT IN (${names.joinToString { "'$it'" }})" }
            ).joinToString(" OR ")
    }

    /**
     * Counts the rows that are not found by their id, and the pages a notebook does not show,
     * although they are in the table: an index that lost a row answers as if there were none.
     */
    private val notFound: List<String> = (
        Table.entries.map { Triple(it.table, "sqlite_autoindex_${it.table}_1", it.key) } +
            Triple("pages", "index_pages_docId_position", listOf("docId", "position"))
        ).map { (table, index, columns) ->
        "SELECT COUNT(*) FROM $table AS a NOT INDEXED WHERE NOT EXISTS (SELECT 1 FROM $table AS b INDEXED BY $index WHERE " +
            columns.joinToString("") { "b.$it = a.$it AND " } + "b.rowid = a.rowid)"
    }

    /**
     * Goes through all of [index] and finds nothing: none of these columns holds a blob. In the order
     * of the index: an older SQLite (3.31 still, 3.33 not any more, so Android 8 to 11) takes an index
     * that narrows nothing down only for the order, and refuses the question without it ("no query
     * solution").
     */
    internal fun throughAll(table: String, index: String, columns: List<String>): String =
        "SELECT 1 FROM `$table` INDEXED BY `$index` WHERE ${columns.joinToString(" OR ") { "typeof(`$it`) = 'blob'" }} ORDER BY ${columns.joinToString { "`$it`" }}"

    private inline fun <reified T : Enum<T>> namesOf(): List<String> = enumValues<T>().map { it.name }

    /**
     * Reads once what the library shows first, and looks through everything else that is about
     * notes. Some milliseconds for thousands of pages: no row but those of the library itself
     * becomes an object. The whole check of the file is made once a day (`DatabaseCopies`).
     *
     * @throws Exception when something of it cannot be read, whatever the reason ([isBroken]).
     */
    suspend fun read(db: AppDatabase) {
        db.folderDao().getAll()
        db.safetyDao().getDocuments()
        db.safetyDao().getTags()
        db.safetyDao().getDocumentTags()
        withContext(Dispatchers.IO) {
            val connection = db.openHelper.readableDatabase
            for (question in listOf(Table.PAGES, Table.TABS, Table.RECORDINGS).map { it.unreadable } + notFound) {
                val rows = connection.query(question).use { it.moveToFirst(); it.getInt(0) }
                check(rows == 0) { "$rows rows: $question" }
            }
            // An index is a tree of its own, which nobody looks at before a notebook is opened.
            val tables = Table.entries.joinToString { "'${it.table}'" }
            val indexes = connection.query("SELECT name, tbl_name FROM sqlite_master WHERE type = 'index' AND tbl_name IN ($tables)")
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
            for ((index, table) in indexes) {
                val columns = connection.query("PRAGMA index_info(`$index`)").use { c -> buildList { while (c.moveToNext()) add(c.getString(2)) } }
                connection.query(throughAll(table, index, columns)).use { it.moveToFirst() }
            }
        }
    }

    /**
     * True only when the database [file] itself proves that this version of the app will never be
     * able to read it as its library. Not for one that belongs to a later version, nor when it
     * cannot be looked at now (the storage is full, somebody is busy with it). Never changes it.
     */
    fun isBroken(context: Context, file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        return try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS) { }.use { db ->
                val known = identityOf(db) == identity(context)
                when {
                    db.version in AppDatabase.VERSION + 1..AppDatabase.VERSION + LATER_VERSIONS && !known -> false
                    !known || db.version != AppDatabase.VERSION -> true
                    else -> (Table.entries.map { it.unreadable } + notFound).any { question ->
                        db.rawQuery(question, null).use { !it.moveToFirst() || it.getInt(0) > 0 }
                    }
                }
            }
        } catch (e: SQLException) {
            when (e) {
                is SQLiteFullException, is SQLiteDiskIOException, is SQLiteCantOpenDatabaseException, is SQLiteDatabaseLockedException,
                is SQLiteAccessPermException, is SQLiteReadOnlyDatabaseException, is SQLiteOutOfMemoryException -> false
                // Damaged, or a table or a column is not there.
                else -> true
            }
        }
    }

    /** What Room recognises its own database by. Null when that is missing or cannot be read. */
    private fun identityOf(db: SQLiteDatabase): String? = try {
        db.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null).use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: SQLiteDatabaseCorruptException) {
        null
    }

    private fun identity(context: Context): String? {
        val fresh = AppDatabase.inMemory(context)
        try {
            return fresh.openHelper.readableDatabase.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use { if (it.moveToFirst()) it.getString(0) else null }
        } finally {
            fresh.close()
        }
    }

    private const val LATER_VERSIONS = 1000
}
