package de.finnbusse.betternotes.core.data.safety

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LibrarySafety
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.core.data.PageRef
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import java.io.File
import java.nio.file.Files

/** A library on disk that a test starts, stops and damages like a tablet does. */
internal class SafeLibrary : AutoCloseable {
    init {
        org.robolectric.shadows.ShadowLog.stream = System.out
    }

    val context: Context = ApplicationProvider.getApplicationContext()
    var app: AppContainer = AppContainer(context)
        private set
    val database: File get() = context.getDatabasePath(AppDatabase.NAME)
    val docs: File get() = File(context.filesDir, "docs")

    /** What `BetterNotesApp` does when the process starts, up to the end of the first background round. */
    fun start(background: Boolean = true) = runBlocking {
        app.libraryState.value = LibraryState.RECOVERING
        BackupManager(app).recoverInterruptedRestore()
        assertEquals(LibraryState.READY, app.libraryState.value)
        if (background) {
            app.librarySafety.settleLeftovers()
            app.librarySafety.afterStart(settle = 0)
        }
    }

    fun leave() = runBlocking {
        app.pageStore.flushAll()
        app.librarySafety.describe()
        app.librarySafety.upkeep()
    }

    /** The process ends without another word and starts again. [between] is what happens to the files meanwhile. */
    fun restart(background: Boolean = true, between: () -> Unit = {}) {
        stop()
        between()
        app = AppContainer(context)
        start(background)
    }

    fun stop() {
        // The engine outlives the app here: a page that was let go of but not closed yet would be
        // what the next start finds at this path, instead of the file.
        runBlocking { app.pageStore.awaitClosed() }
        app.scope.cancel()
        // The system takes back a transaction that was on its way. Closed under it, the database would stay locked for every later start.
        val writes = System.nanoTime() + 3_000_000_000
        while (!app.scope.coroutineContext.job.isCompleted && System.nanoTime() < writes) Thread.sleep(2)
        runCatching { app.db.close() }
        // A process that ends lets go of the database at once. Here a query that is still on its way holds it a moment longer, and
        // files that are put in its place meanwhile would be read with what it still knows of the old ones.
        val until = System.nanoTime() + 5_000_000_000
        while (isHeld() && System.nanoTime() < until) Thread.sleep(5)
    }

    private fun isHeld() = File("/proc/self/fd").listFiles().orEmpty().any { file ->
        runCatching { Files.readSymbolicLink(file.toPath()).toString().startsWith(database.path) }.getOrDefault(false)
    }

    override fun close() = stop()

    fun deleteDatabase() {
        for (suffix in listOf("", "-wal", "-shm", "-journal")) File(database.path + suffix).delete()
    }

    fun deleteCopies() {
        DatabaseSafety.directory(context).listFiles().orEmpty().filter { it.isDirectory }.forEach { it.deleteRecursively() }
    }

    fun deleteDescriptions() {
        File(context.filesDir, "library.json").delete()
        docs.listFiles().orEmpty().forEach { File(it, "notebook.json").delete() }
    }

    fun ink(docId: String, pageId: String, y: Float = 100f) = RealInk.fill(app, docId, pageId) { page ->
        RealInk.scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, y)
    }

    fun pageFile(docId: String, pageId: String) = File(docs, "$docId/pages/$pageId.bnp")

    fun pageIds(docId: String): List<String> = runBlocking { app.pages.getPages(docId).map { it.id } }

    /** Folders in folders, notebooks with written and blank pages, a whiteboard, a PDF, tags, a recording, trash and tabs. */
    fun fill(): Filled = runBlocking {
        val library = app.library
        val uni = library.createFolder("Uni", colorIndex = 3)
        val math = library.createFolder("Mathe", uni.id, 2)
        library.createFolder("Leer")
        val tag = library.createTag("Klausur", 2)
        library.createTag("Unbenutzt", 1)

        val notes = library.createDocument(DocumentType.NOTEBOOK, "Analysis II", math.id, PageSpec(595f, 842f, PaperTemplate.GRID, 0xFFFBF7EC.toInt()), 4)
        app.pages.addPages(notes.id, 1, List(4) { de.finnbusse.betternotes.core.data.NewPage(PageSpec(842f, 595f, PaperTemplate.DOTTED, -1)) })
        var ids = pageIds(notes.id)
        ink(notes.id, ids[0])
        ink(notes.id, ids[2], 200f)
        ink(notes.id, ids[4], 300f)
        app.pages.movePage(notes.id, 4, 1)
        ids = pageIds(notes.id)
        app.pages.setBookmarked(ids[1], true)
        library.setFavorite(notes.id, true)
        library.setDocumentTags(notes.id, listOf(tag.id))
        library.setViewState(notes.id, 1, """{"zoom":1.5}""")
        app.search.setPageText(notes.id, ids[0], SearchKind.HANDWRITING, "Grenzwert")

        val sound = app.files.audioFile(notes.id, "a.m4a").apply { writeBytes(ByteArray(2000) { 7 }) }
        app.db.recordingDao().upsert(RecordingEntity("rec", notes.id, ids[0], "Vorlesung 4", sound.name, 1_700_000_000_000, 90_000, sound.length()))

        val board = library.createDocument(DocumentType.WHITEBOARD, "Ideen", null, PageSpec(0f, 0f, PaperTemplate.DOTTED, -1), 1)
        ink(board.id, pageIds(board.id).single(), -400f)
        val trashed = library.createDocument(DocumentType.NOTEBOOK, "Alt", uni.id)
        ink(trashed.id, pageIds(trashed.id).single())
        library.trashDocuments(listOf(trashed.id))
        library.openTab(notes.id)
        library.openTab(board.id)
        app.pageStore.flushAll()
        Filled(notes.id, board.id, trashed.id)
    }

    class Filled(val notes: String, val board: String, val trashed: String)

    /** Everything in the tables the user can see, row by row. */
    fun rows(vararg without: String): Map<String, List<String>> {
        val db = app.db.openHelper.readableDatabase
        val tables = listOf(
            "folders" to "*", "documents" to "*", "pages" to "*", "tags" to "*", "document_tags" to "*", "recordings" to "*",
            "open_tabs" to "docId, position", "search_index" to "doc_id, page_id, kind, text",
        )
        return tables.filter { it.first !in without }.associate { (table, columns) ->
            table to db.query("SELECT $columns FROM $table").use { c ->
                buildList {
                    while (c.moveToNext()) add((0 until c.columnCount).joinToString { "${c.getColumnName(it)}=${if (c.isNull(it)) null else c.getString(it)}" })
                }.sorted()
            }
        }
    }

    /** Fails with the rows that differ, not with all of them. */
    fun assertRows(expected: Map<String, List<String>>, vararg without: String) {
        val now = rows(*without)
        val missing = expected.flatMap { (table, rows) -> (rows - now[table].orEmpty().toSet()).map { "- $table: $it" } }
        val extra = now.flatMap { (table, rows) -> (rows - expected[table].orEmpty().toSet()).map { "+ $table: $it" } }
        assertEquals("", (missing + extra).joinToString("\n"))
        assertEquals(expected, now)
    }

    fun pageFiles(): Map<String, Long> = docs.walkTopDown().filter { it.isFile && it.name.contains(".bnp") }.associate { it.relativeTo(docs).path to it.readBytes().contentHashCode().toLong() }

    fun sql(statement: String, vararg args: Any?) = app.db.openHelper.writableDatabase.execSQL(statement, args)

    /** Changes the database file while the app is not running. */
    fun offline(block: (SQLiteDatabase) -> Unit) =
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    fun offlineRows(query: String): List<String> {
        val rows = ArrayList<String>()
        offline { db -> db.rawQuery(query, null).use { c -> while (c.moveToNext()) rows += (0 until c.columnCount).joinToString { c.getString(it).orEmpty() } } }
        return rows
    }

    /** An index that misses a row: every query works, and some do not find everything. */
    fun damageAnIndex() {
        var definition = emptyList<String>()
        offline { db ->
            db.rawQuery("SELECT type, name, tbl_name, rootpage, sql FROM sqlite_master WHERE name = 'index_documents_folderId'", null).use { c ->
                c.moveToFirst()
                definition = (0 until c.columnCount).map(c::getString)
            }
            db.execSQL("PRAGMA writable_schema = ON")
            db.execSQL("DELETE FROM sqlite_master WHERE name = 'index_documents_folderId'")
        }
        offline { db ->
            db.execSQL("UPDATE documents SET folderId = NULL WHERE folderId IS NOT NULL")
            db.execSQL("PRAGMA writable_schema = ON")
            db.execSQL("INSERT INTO sqlite_master (type, name, tbl_name, rootpage, sql) VALUES (?, ?, ?, CAST(? AS INTEGER), ?)", definition.toTypedArray())
        }
    }

    fun changeState(change: (LibrarySafety.State) -> LibrarySafety.State) = SafetyFile.write(
        File(DatabaseSafety.directory(context), LibrarySafety.STATE), LibrarySafety.State.serializer(), change(app.librarySafety.state()),
    )

    fun ref(docId: String, pageId: String) = PageRef(docId, pageId)
}
