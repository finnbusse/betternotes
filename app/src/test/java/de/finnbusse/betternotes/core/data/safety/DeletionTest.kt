package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** What the user deletes for good stays deleted, and nothing else counts as deleted (`docs/DATA-SAFETY.md`, "Deleted stays deleted"). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class DeletionTest {
    private val library = SafeLibrary()

    @After
    fun tearDown() = library.close()

    private fun documents() = runBlocking { library.app.db.safetyDao().getDocumentIds().toSet() }

    /** Does [change] and puts back what it deleted in the [folder]: the process ended before the files went. */
    private fun withoutDeletingFiles(folder: File, change: suspend () -> Unit) {
        val kept = File(library.context.cacheDir, "kept").apply { deleteRecursively() }
        folder.copyRecursively(kept)
        runBlocking { change() }
        kept.walkTopDown().filter { it.isFile }.forEach { file ->
            val target = File(folder, file.relativeTo(kept).path)
            if (!target.exists()) file.copyTo(target)
        }
    }

    @Test
    fun aDocumentDeletedForGoodDoesNotComeBack() {
        library.start()
        val filled = library.fill()
        // It is in the copy of the database and has its description.
        library.leave()
        val folder = File(library.docs, filled.trashed)
        withoutDeletingFiles(folder) { library.app.library.emptyTrash() }
        assertTrue(File(folder, "notebook.json").isFile)

        library.restart { library.deleteDatabase() }
        assertEquals(setOf(filled.notes, filled.board), documents())
        assertFalse("the interrupted deletion is finished", folder.exists())

        library.restart { library.deleteDatabase() }
        assertEquals("nor from the copy alone", setOf(filled.notes, filled.board), documents())
    }

    @Test
    fun aPageThatWasDeletedDoesNotComeBack() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val pages = library.pageIds(filled.notes)
        val folder = File(library.docs, filled.notes)
        withoutDeletingFiles(File(folder, "pages")) { library.app.pages.deletePages(filled.notes, listOf(pages[0])) }
        assertTrue(library.pageFile(filled.notes, pages[0]).isFile)

        library.restart { library.deleteDatabase() }
        assertEquals(pages.drop(1), library.pageIds(filled.notes))
        assertFalse(library.pageFile(filled.notes, pages[0]).exists())
        library.restart()
        assertEquals(pages.drop(1), library.pageIds(filled.notes))
    }

    @Test
    fun aDeletionThatWasNotCommittedIsNone() {
        library.start()
        val filled = library.fill()
        library.leave()
        val rows = library.rows("open_tabs")
        val page = library.pageIds(filled.notes)[0]
        // Noted, and then the process ended before the transaction did.
        library.restart { library.app.files.notes.deleting(listOf(filled.board), mapOf(page to filled.notes)) }
        library.assertRows(rows, "open_tabs")
        val notes = library.app.files.notes.read()
        assertTrue("the notes are taken back", notes.documents.isEmpty() && notes.pages.isEmpty())

        library.leave()
        library.restart { library.deleteDatabase() }
        library.assertRows(rows, "open_tabs")
    }

    @Test
    fun aDeletionThatFailsIsNone() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val before = library.app.files.notes.read().number
        library.sql("CREATE TRIGGER refuse BEFORE DELETE ON documents BEGIN SELECT RAISE(ABORT, 'full'); END")
        library.sql("CREATE TRIGGER refuse_pages BEFORE DELETE ON pages BEGIN SELECT RAISE(ABORT, 'full'); END")
        val page = library.pageIds(filled.notes)[0]
        assertTrue(runCatching { library.app.library.emptyTrash() }.isFailure)
        assertTrue(runCatching { library.app.pages.deletePages(filled.notes, listOf(page)) }.isFailure)
        val notes = library.app.files.notes.read()
        assertTrue("noted before the rows went", notes.number > before)
        assertFalse(notes.isDeleted(filled.trashed))
        assertFalse(notes.isPageGone(page))
        assertNotNull(library.app.library.getDocument(filled.trashed))
        assertTrue(library.pageFile(filled.notes, page).isFile)
    }

    @Test
    fun withoutANoteTheDocumentComesBack() {
        library.start()
        val filled = library.fill()
        library.leave()
        withoutDeletingFiles(File(library.docs, filled.trashed)) { library.app.library.emptyTrash() }
        library.restart { File(library.docs, DeletionNotes.FILE_NAME).delete() }
        assertEquals("rather too much than too little", setOf(filled.notes, filled.board, filled.trashed), documents())
    }

    @Test
    fun aNoteThatCannotBeWrittenStopsNothing() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val note = File(library.docs, DeletionNotes.FILE_NAME)
        note.delete()
        // Nothing can be renamed onto a folder that is not empty.
        File(note, "x").mkdirs()
        library.app.library.emptyTrash()
        assertNull(library.app.library.getDocument(filled.trashed))
        assertFalse(File(library.docs, filled.trashed).exists())
    }

    @Test
    fun deletingEverythingIsNotALostLibrary() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val app = library.app
        app.library.deleteDocumentsPermanently(listOf(filled.notes, filled.board, filled.trashed))
        for (folder in app.db.folderDao().getAll().filter { it.parentId == null }) app.library.deleteFolder(folder.id)
        library.restart()
        assertTrue(documents().isEmpty())
        assertTrue("not even the folders come back", library.app.db.folderDao().getAll().isEmpty())
        assertTrue(library.app.integrity.pending.value.isEmpty())
    }

    @Test
    fun aPageMovedElsewhereDoesNotComeBackWhereItWas() = runBlocking {
        library.start()
        val filled = library.fill()
        val other = library.app.library.createDocument(DocumentType.NOTEBOOK, "Ziel")
        library.leave()
        val pages = library.pageIds(filled.notes)
        withoutDeletingFiles(File(library.docs, "${filled.notes}/pages")) {
            library.app.pages.transferPages(filled.notes, listOf(pages[0]), other.id, move = true)
        }
        val moved = library.pageIds(other.id).last()
        // The page is written on where it is now: the old file is of an earlier state, and superfluous.
        library.ink(other.id, moved, 500f)
        library.app.pageStore.flushAll()
        library.leave()
        val rows = library.rows("open_tabs")
        library.restart()
        library.assertRows(rows, "open_tabs")
        assertFalse(library.pageFile(filled.notes, pages[0]).exists())

        library.restart { library.deleteDatabase() }
        assertEquals(pages.drop(1), library.pageIds(filled.notes))
        assertEquals(moved, library.pageIds(other.id).last())
    }

    @Test
    fun oldNotesAreForgottenOnceNothingKnowsTheDocumentAnyMore() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        library.app.library.emptyTrash()
        repeat(DatabaseCopies.KEEP_DAILY) {
            assertEquals("copy $it still lists it", 1, library.app.files.notes.read().documents.size)
            library.changeState { it.copy(day = "", checked = "") }
            library.leave()
        }
        assertTrue(library.app.files.notes.read().documents.isEmpty())
    }

    /** By the note the copies elsewhere tell a deletion from a loss: it stays until they have been told. */
    @Test
    fun aNoteStaysWhileACopyElsewhereStillHasTheNotebook() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val tablet = File(library.context.noBackupFilesDir, TabletCopy.STATE_FILE)
        val server = File(library.context.noBackupFilesDir, "server_backup_state.json")
        tablet.writeText("""{"deviceId":"a","notes":{"${filled.trashed}-00.zip":{"size":1,"sha256":"00","verifiedAt":0}}}""")
        server.writeText("""{"deviceId":"a","base":{"${filled.trashed}":"${filled.trashed}-00.zip"}}""")
        library.app.library.emptyTrash()
        suspend fun days(count: Int) = repeat(count) {
            library.changeState { it.copy(day = "", checked = "") }
            library.leave()
        }
        days(DatabaseCopies.KEEP_DAILY + 1)
        assertTrue(library.app.files.notes.read().isDeleted(filled.trashed))
        tablet.writeText("""{"deviceId":"a"}""")
        days(1)
        assertTrue(library.app.files.notes.read().isDeleted(filled.trashed))
        server.writeText("""{"deviceId":"a"}""")
        days(1)
        assertTrue(library.app.files.notes.read().documents.isEmpty())
    }
}
