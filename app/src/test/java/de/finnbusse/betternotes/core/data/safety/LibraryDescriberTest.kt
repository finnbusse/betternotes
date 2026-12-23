package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The files the library can be rebuilt from follow the database, and cost next to nothing (`docs/DATA-SAFETY.md`). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LibraryDescriberTest {
    private val library = SafeLibrary()
    private val describer get() = library.app.librarySafety.describer

    @After
    fun tearDown() = library.close()

    private fun description(docId: String) = SafetyFile.read(library.app.files.descriptionFile(docId), NotebookDescription.serializer())!!

    @Test
    fun aLibraryOfAnOlderVersionGetsItsDescriptionsQuietly() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val rows = library.rows()
        library.restart {
            library.deleteDescriptions()
            library.deleteCopies()
            library.docs.listFiles()!!.filter { it.name.startsWith(".") }.forEach { it.delete() }
            DatabaseSafetyFiles.forget(library)
        }
        // Nobody left the app: the first look after the start is enough.
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end && listOf(filled.notes, filled.board, filled.trashed).any { !library.app.files.descriptionFile(it).isFile }) Thread.sleep(50)
        assertEquals(5, description(filled.notes).pages.size)
        assertEquals("Alt", description(filled.trashed).title)
        library.assertRows(rows)
        assertTrue(library.app.integrity.pending.value.isEmpty())
    }

    @Test
    fun aDescriptionSaysWhatTheFilesOfTheNotebookDoNot() {
        library.start()
        val filled = library.fill()
        library.leave()
        val notes = description(filled.notes)
        assertEquals(listOf("Uni", "Mathe"), notes.folders.map { it.name })
        assertEquals(listOf("Klausur"), notes.tags.map { it.name })
        assertEquals(listOf("Vorlesung 4" to 90_000L), notes.recordings.map { it.title to it.durationMs })
        assertEquals(library.pageIds(filled.notes), notes.pages.map { it.id })
        for (page in notes.pages) {
            val file = library.pageFile(filled.notes, page.id)
            assertEquals(file.exists() && file.length() > PageFiles.EMPTY_PAGE_BYTES, page.content)
            assertEquals(file.length(), page.size)
        }
        assertEquals(3, notes.pages.count { it.content })
        assertEquals(listOf(false, true, false, false, false), notes.pages.map { it.bookmark })
        assertTrue(description(filled.trashed).trashedAt != null)
    }

    @Test
    fun writingWithThePenIsDescribedWhenTheAppIsLeft() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val before = describer.writes
        val page = library.pageIds(filled.notes)[0]
        repeat(3) { stroke ->
            library.ink(filled.notes, page, 400f + 20 * stroke)
            describer.look()
        }
        assertEquals("a save is no reason to write a description", before, describer.writes)
        // What must not be lost is written at the next look, and only for its notebook.
        library.app.pages.setBookmarked(page, true)
        describer.look()
        assertEquals(before + 1, describer.writes)
        library.ink(filled.board, library.pageIds(filled.board).single())
        library.leave()
        assertEquals(before + 2, describer.writes)
        library.leave()
        assertEquals("nothing changed", before + 2, describer.writes)
        val file = library.pageFile(filled.notes, page)
        assertEquals(file.length(), description(filled.notes).pages.single { it.id == page }.size)
    }

    @Test
    fun whileChangesKeepComingTheTablesAreLeftAlone() = runBlocking {
        library.start(background = false)
        val app = library.app
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Mitschrift")
        val following = LibraryDescriber(app.db, app.files, app.restoreLock, File(library.context.cacheDir, "described.json"), quiet = 1_500, busy = 5_000)
        following.trusted = true
        val watching = app.scope.launch { following.watch() }
        kotlinx.coroutines.delay(200)
        // As a pen that rests less than the quiet time between its saves.
        repeat(20) {
            app.library.renameDocument(doc.id, "Mitschrift $it")
            kotlinx.coroutines.delay(50)
        }
        assertEquals("not while it goes on", 0, following.looks)
        val end = System.currentTimeMillis() + 10_000
        while (following.looks == 0 && System.currentTimeMillis() < end) kotlinx.coroutines.delay(20)
        kotlinx.coroutines.delay(500)
        assertEquals("one look for all of them", 1, following.looks)
        assertEquals("Mitschrift 19", description(doc.id).title)

        // Without any rest it is described all the same.
        val start = System.currentTimeMillis()
        while (following.looks == 1 && System.currentTimeMillis() - start < 30_000) {
            app.library.renameDocument(doc.id, "Ohne Pause ${System.currentTimeMillis()}")
            kotlinx.coroutines.delay(50)
        }
        assertEquals(2, following.looks)
        watching.cancel()
    }

    @Test
    fun aDescriptionNeverBringsADeletedNotebookBack() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val app = library.app
        repeat(20) { round ->
            val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Kurz $round")
            library.ink(doc.id, library.pageIds(doc.id).single())
            val describing = app.scope.launch { describer.flush() }
            app.library.deleteDocumentsPermanently(listOf(doc.id))
            describing.join()
            assertFalse("round $round", File(library.docs, doc.id).exists())
        }
        assertTrue(File(library.docs, filled.notes).isDirectory)
    }

    @Test
    fun everyOrderOfThePagesLooksDifferent() = runBlocking {
        library.start(background = false)
        val doc = library.app.library.createDocument(DocumentType.NOTEBOOK, "A")
        repeat(5) { library.app.pages.addPage(doc.id) }
        val ids = library.pageIds(doc.id)
        val seen = HashSet<Long>()
        var orders = 0
        fun permute(rest: List<String>, done: List<String>): List<List<String>> =
            if (rest.isEmpty()) listOf(done) else rest.flatMap { permute(rest - it, done + it) }
        for (order in permute(ids, emptyList())) {
            order.forEachIndexed { index, id -> library.app.db.pageDao().setPosition(id, index) }
            seen += library.app.db.safetyDao().getPageSums().single { it.docId == doc.id }.order
            orders++
        }
        assertEquals(720, orders)
        assertEquals(orders, seen.size)
    }

    @Test
    fun descriptionsAreNumberedAlsoWhenTheDateGoesBack() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val first = description(filled.notes).revision
        val last = describer.lastRevision()
        assertTrue(last >= first)
        assertTrue(library.app.librarySafety.copies.list().single().info.described >= first)
        library.restart()
        assertEquals("remembered over a restart", last, library.app.librarySafety.describer.lastRevision())
        library.app.library.renameDocument(filled.notes, "Neu")
        library.leave()
        assertTrue(description(filled.notes).revision > last)
        // The date of the change is long ago, and still it is the newer one.
        library.sql("UPDATE documents SET modifiedAt = 5, title = 'Noch neuer' WHERE id = ?", filled.notes)
        library.leave()
        library.restart { library.deleteDatabase() }
        assertEquals("Noch neuer", library.app.library.getDocument(filled.notes)!!.title)
    }

    /** The copy was made while the date was far ahead, and what the app remembers of its numbers is lost. */
    @Test
    fun aDescriptionIsNewerThanTheCopyAlsoWhenTheNumbersWereForgotten() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val copy = library.app.librarySafety.copies.list().single()
        val info = File(copy.folder, DatabaseCopies.INFO)
        SafetyFile.write(info, DatabaseCopies.Info.serializer(), copy.info.copy(described = System.currentTimeMillis() + 1_000_000_000_000))
        library.restart { File(copy.folder.parentFile, "described.json").delete() }
        library.app.library.renameDocument(filled.notes, "Neu")
        library.leave()
        library.restart { library.deleteDatabase() }
        assertEquals("Neu", library.app.library.getDocument(filled.notes)!!.title)
    }
}

private object DatabaseSafetyFiles {
    /** As if this version of the app had never run. */
    fun forget(library: SafeLibrary) {
        de.finnbusse.betternotes.core.data.db.DatabaseSafety.directory(library.context).deleteRecursively()
    }
}
