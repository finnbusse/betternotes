package de.finnbusse.betternotes.core.data.db

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Files whose rows are gone are deleted only when that is on disk (`docs/DATA-SAFETY.md`,
 * "Commits and power loss"). On the real database file, whose log a power cut can shorten.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class CommitDurabilityTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app = AppContainer(context)
    private val dbFile: File get() = context.getDatabasePath(AppDatabase.NAME)
    private var reader: SQLiteDatabase? = null

    @After
    fun tearDown() {
        letGo()
        app.scope.cancel()
        app.db.close()
    }

    private fun synchronousOfTheWriter(): Int {
        val db = app.db.openHelper.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            return db.query("PRAGMA synchronous").use { it.moveToFirst(); it.getInt(0) }
        } finally {
            db.endTransaction()
        }
    }

    /** What a framework that reopened the connection leaves behind: commits are not synced. */
    private fun commitsAreNotSynced() = app.db.openHelper.writableDatabase.execSQL("PRAGMA synchronous = NORMAL")

    /** Somebody reads the library as it is now: the log cannot be moved into the file. */
    private fun holdSnapshot() {
        reader = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).also { db ->
            db.beginTransactionReadOnly()
            db.rawQuery("SELECT COUNT(*) FROM documents", null).use { it.moveToFirst() }
        }
    }

    private fun letGo() {
        reader?.run { endTransaction(); close() }
        reader = null
    }

    /** Titles in the database file alone: what is left when the log is lost. */
    private fun titlesWithoutTheLog(): List<String> {
        val copy = File(context.cacheDir, "without-log.db")
        SQLiteDatabase.deleteDatabase(copy)
        dbFile.copyTo(copy, overwrite = true)
        return SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.rawQuery("SELECT title FROM documents ORDER BY title", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        }
    }

    private suspend fun notebook(title: String): Pair<String, String> {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        val page = app.pages.getFirstPage(doc.id)!!
        RealInk.fill(app, doc.id, page.id) { RealInk.scribble(it, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 100f) }
        app.pageStore.awaitClosed()
        return doc.id to page.id
    }

    @Test
    fun everyCommitOfTheLibraryIsSynced() = runBlocking {
        notebook("Physik")
        assertEquals("PRAGMA synchronous = FULL", 2, synchronousOfTheWriter())
        // A reader is no obstacle: nothing has to be moved out of the log.
        holdSnapshot()
        app.library.createDocument(DocumentType.NOTEBOOK, "Mathe")
        assertTrue(CommitDurability.committedToDisk(app.db))
        letGo()
        app.db.close()
        val again = AppContainer(context)
        again.db.openHelper.writableDatabase.run {
            beginTransactionNonExclusive()
            try {
                assertEquals("after a restart too", 2, query("PRAGMA synchronous").use { it.moveToFirst(); it.getInt(0) })
            } finally {
                endTransaction()
            }
        }
        again.scope.cancel()
        again.db.close()
    }

    @Test
    fun aConnectionThatDoesNotSyncIsCheckpointedAndSyncsFromThenOn() = runBlocking {
        commitsAreNotSynced()
        app.library.createDocument(DocumentType.NOTEBOOK, "Physik")
        assertTrue(CommitDurability.committedToDisk(app.db))
        assertEquals("the commit is in the database file itself", listOf("Physik"), titlesWithoutTheLog())
        assertEquals(2, synchronousOfTheWriter())
    }

    @Test
    fun aCommitThatMayBeLostIsNotCalledDurable() = runBlocking {
        app.library.createDocument(DocumentType.NOTEBOOK, "Physik")
        assertTrue(CommitDurability.flushLog(app.db))
        holdSnapshot()
        commitsAreNotSynced()
        app.library.createDocument(DocumentType.NOTEBOOK, "Mathe")
        assertFalse("a reader blocks the checkpoint", CommitDurability.committedToDisk(app.db))
        assertFalse("and asking again does not make it durable", CommitDurability.committedToDisk(app.db))
        letGo()
        assertTrue(CommitDurability.committedToDisk(app.db))
        assertEquals(listOf("Mathe", "Physik"), titlesWithoutTheLog())
        // Inside a transaction nothing is committed yet.
        app.db.withTransaction { assertFalse(CommitDurability.committedToDisk(app.db)) }
    }

    @Test
    fun filesStayWhileTheirDeletionCouldBeUndoneByAPowerCut() = runBlocking {
        val (source, movedPage) = notebook("Quelle")
        val (target, _) = notebook("Ziel")
        val (pages, deletedPage) = notebook("Seiten")
        val (trashed, trashedPage) = notebook("Papierkorb")
        val (failed, failedPage) = notebook("Import")
        app.library.trashDocuments(listOf(trashed))
        val files = listOf(source to movedPage, pages to deletedPage, trashed to trashedPage, failed to failedPage).map { (doc, page) -> app.files.pageFile(doc, page) }
        assertTrue(CommitDurability.flushLog(app.db))

        // From here on every commit is only in the memory of the system.
        holdSnapshot()
        commitsAreNotSynced()
        val moved = app.pages.transferPages(source, listOf(movedPage), target, move = true)
        app.pages.deletePages(pages, listOf(deletedPage))
        assertEquals(listOf(trashed), app.library.deleteTrashedDocuments(listOf(trashed)))
        app.library.deleteDocumentsPermanently(listOf(failed))

        for (file in files) assertEquals("${file.name} is still there", NativeEngine.FILE_VALID, NativeEngine.pageFileCheck(file.path, true))
        assertEquals("the operations themselves went through", 2, app.pages.getPages(target).size)
        assertTrue(app.files.pageFile(target, moved.pageIds.single()).exists())

        // The power goes: everything after the last checkpoint is lost, and no page lost its ink.
        letGo()
        val rows = SQLiteDatabase.openDatabase(copyWithoutLog().path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.rawQuery("SELECT docId, id FROM pages", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
        }
        assertEquals(5, rows.size)
        for ((doc, page) in rows) assertTrue(app.files.pageFile(doc, page).isFile)
    }

    private fun copyWithoutLog(): File = File(context.cacheDir, "cut.db").also { dbFile.copyTo(it, overwrite = true) }

    @Test
    fun filesGoAtOnceWhenTheirDeletionIsOnDisk() = runBlocking {
        val (source, movedPage) = notebook("Quelle")
        val (target, _) = notebook("Ziel")
        val (trashed, _) = notebook("Papierkorb")
        app.library.trashDocuments(listOf(trashed))
        holdSnapshot() // must not matter
        app.pages.transferPages(source, listOf(movedPage), target, move = true)
        app.library.deleteTrashedDocuments(listOf(trashed))
        assertFalse(app.files.pageFile(source, movedPage).exists())
        assertFalse(app.files.peekDocDir(trashed).exists())
    }
}
