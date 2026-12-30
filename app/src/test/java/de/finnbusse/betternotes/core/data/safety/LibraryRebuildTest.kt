package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.testing.RealInk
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
import java.io.RandomAccessFile

/** The library is there again, whatever happens to its database (`docs/DATA-SAFETY.md`, "The library can be rebuilt"). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LibraryRebuildTest {
    private val library = SafeLibrary()

    @After
    fun tearDown() = library.close()

    private fun events() = library.app.integrity.pending.value

    @Test
    fun aLostDatabaseIsRebuiltAsItWas() {
        library.start()
        library.fill()
        library.leave()
        val rows = library.rows()
        val files = library.pageFiles()

        library.restart { library.deleteDatabase() }

        library.assertRows(rows)
        assertEquals("page files are not touched", files, library.pageFiles())
        assertEquals(listOf(IntegrityEvent.LibraryRebuilt(wholeLibrary = true, withFound = false)), events())
    }

    @Test
    fun theDescriptionsAloneAreEnough() {
        library.start()
        library.fill()
        library.leave()
        // Tabs and the search index are only in the copies; the index is made again by itself.
        val rows = library.rows("open_tabs", "search_index")

        library.restart {
            library.deleteDatabase()
            library.deleteCopies()
        }
        library.assertRows(rows, "open_tabs", "search_index")
        val titles = library.rows()["search_index"]!!.filter { "kind=title" in it }
        assertEquals("the titles can be found", 3, titles.size)
    }

    @Test
    fun aCopyAloneIsEnough() {
        library.start()
        library.fill()
        library.leave()
        val rows = library.rows()

        library.restart {
            library.deleteDatabase()
            library.deleteDescriptions()
        }
        library.assertRows(rows)
    }

    @Test
    fun whatChangedAfterTheLastCopyComesFromTheDescriptions() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val app = library.app
        app.library.renameDocument(filled.notes, "Analysis III")
        app.pages.movePage(filled.notes, 0, 3)
        val folder = app.library.createFolder("Neu")
        app.library.moveDocuments(listOf(filled.board), folder.id)
        val later = app.library.createDocument(DocumentType.NOTEBOOK, "Nach der Kopie", folder.id)
        library.ink(later.id, library.pageIds(later.id).single())
        app.library.restoreDocuments(listOf(filled.trashed))
        library.leave()
        val rows = library.rows("open_tabs")

        library.restart { library.deleteDatabase() }
        library.assertRows(rows, "open_tabs")
    }

    @Test
    fun anUnreadableDatabaseIsKeptAndRebuilt() {
        library.start()
        library.fill()
        library.leave()
        val rows = library.rows()
        library.restart {
            library.deleteDatabase()
            library.database.writeBytes(ByteArray(40_000) { (it * 31).toByte() })
        }
        library.assertRows(rows)
        assertEquals("one calm notice", listOf(IntegrityEvent.LibraryRebuilt(wholeLibrary = true, withFound = false)), events())
        assertTrue(DatabaseSafety.copies(library.context).any { it.name.startsWith("damaged-") })
    }

    @Test
    fun aDatabaseThatOpensButFailsTheCheckIsReplacedAtTheNextStart() {
        library.start()
        library.fill()
        library.leave()
        library.restart {
            library.damageAnIndex()
            library.changeState { it.copy(day = "", checked = "") }
        }
        library.leave()
        assertEquals("the damaged database is not copied over the good ones", 1, library.app.librarySafety.copies.list().size)
        assertTrue("found in the background", library.app.librarySafety.state().damaged)
        val rows = library.rows()

        library.restart()
        library.assertRows(rows)
        assertFalse(library.app.librarySafety.state().damaged)
        assertEquals(true, library.app.librarySafety.copies.isIntact(library.database))
        assertTrue(DatabaseSafety.copies(library.context).any { it.name.startsWith("damaged-") })
    }

    @Test
    fun pagesNobodyKnowsBecomeANotebookInTheOrderTheyWereWritten() = runBlocking {
        library.start()
        val app = library.app
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Physik")
        repeat(3) { app.pages.addPage(doc.id) }
        val ids = library.pageIds(doc.id)
        for (index in listOf(2, 0, 3)) {
            library.ink(doc.id, ids[index])
            Thread.sleep(5)
        }
        app.pageStore.flushAll()
        val files = library.pageFiles()
        library.restart {
            library.deleteDatabase()
            library.deleteCopies()
            library.deleteDescriptions()
        }
        val found = library.app.db.safetyDao().getDocuments().single()
        assertEquals(library.context.getString(de.finnbusse.betternotes.R.string.safety_found_title), found.title)
        assertEquals(listOf(ids[2], ids[0], ids[3]), library.pageIds(found.id))
        assertEquals(files, library.pageFiles())
        assertEquals(listOf(IntegrityEvent.LibraryRebuilt(wholeLibrary = true, withFound = true)), events())
        library.app.pageStore.withPage(found.id, ids[0]) { assertFalse(it.readOnly) }
    }

    @Test
    fun aRebuildThatIsInterruptedStartsAgain() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        val rows = library.rows()
        library.stop()
        library.deleteDatabase()
        // The new, empty database exists, and then the process ends in the middle of the transaction.
        library.restart(background = false) {
        }
        library.sql("DELETE FROM documents")
        library.sql("DELETE FROM folders")
        library.sql("DELETE FROM tags")
        library.changeState { it.copy(rebuild = true) }
        library.restart()
        library.assertRows(rows)
    }

    @Test
    fun aDocumentThatIsOnlyMissingInTheDatabaseComesBack() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val rows = library.rows("open_tabs")
        library.sql("DELETE FROM search_index WHERE doc_id = ?", filled.notes)
        library.sql("DELETE FROM documents WHERE id = ?", filled.notes)
        library.sql("DELETE FROM folders WHERE name = 'Mathe'")

        library.restart()
        library.assertRows(rows, "open_tabs")
        assertEquals(listOf(IntegrityEvent.LibraryRebuilt(wholeLibrary = false, withFound = false)), events())
    }

    @Test
    fun theNoticeStaysUntilItWasSeen() {
        library.start()
        library.fill()
        library.leave()
        library.restart { library.deleteDatabase() }
        val event = events().single()
        library.restart()
        assertEquals(listOf(event), events())
        library.app.integrity.acknowledge(event)
        val end = System.currentTimeMillis() + 10_000
        while (library.app.librarySafety.state().notice != null && System.currentTimeMillis() < end) Thread.sleep(10)
        library.restart()
        assertTrue(events().isEmpty())
    }

    @Test
    fun aDatabaseDamagedWhileTheAppRunsIsRebuiltAtOnce() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        val rows = library.rows()
        // The storage loses the database under the open app.
        library.app.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        RandomAccessFile(library.database, "rw").use { file ->
            file.seek(0)
            file.write(ByteArray(file.length().toInt()) { 0x55 })
        }
        File(library.database.path + "-wal").delete()
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) {
            runCatching { library.app.db.safetyDao().getDocumentIds() }
            if (events().any { it is IntegrityEvent.LibraryRebuilt } && library.app.libraryState.value == LibraryState.READY) break
            Thread.sleep(50)
        }
        library.assertRows(rows)
    }

    @Test
    fun anEmptyDatabaseNeverOverwritesTheDescriptions() = runBlocking {
        library.start()
        library.fill()
        library.leave()
        val shelf = File(library.context.filesDir, "library.json").readText()
        library.app.librarySafety.beforeDatabaseIsReplaced()
        library.sql("DELETE FROM folders")
        library.sql("DELETE FROM documents")
        library.app.librarySafety.describer.flush()
        assertEquals(shelf, File(library.context.filesDir, "library.json").readText())
    }

    @Test
    fun anOrdinaryStartChangesNothing() {
        library.start()
        library.fill()
        library.leave()
        val rows = library.rows()
        val files = library.docs.walkTopDown().filter { it.isFile }.associate { it.path to it.lastModified() }
        library.restart()
        library.assertRows(rows)
        assertEquals(files, library.docs.walkTopDown().filter { it.isFile }.associate { it.path to it.lastModified() })
        assertEquals("nothing is described again", 0, library.app.librarySafety.describer.writes)
        assertTrue(events().isEmpty())
    }

    @Test
    fun aPdfIsAPdfAgain() = runBlocking {
        library.start()
        val app = library.app
        val doc = app.library.createDocument(DocumentType.PDF, "Skript")
        val asset = "pdf-1.pdf"
        app.files.assetFile(doc.id, asset).writeText("%PDF-1.4 not read here")
        app.pages.addPages(doc.id, 0, List(3) { de.finnbusse.betternotes.core.data.NewPage(de.finnbusse.betternotes.core.model.PageSpec(500f, 700f, de.finnbusse.betternotes.core.model.PaperTemplate.BLANK, -1), de.finnbusse.betternotes.core.data.PdfBackground(asset, it)) })
        library.leave()
        val rows = library.rows("search_index")
        library.restart {
            library.deleteDatabase()
            library.deleteCopies()
        }
        library.assertRows(rows, "search_index")
        assertEquals(listOf(0, 1, 2), library.app.pages.getPages(doc.id).map { it.pdfPageIndex })
    }

    /** What was written on is no document: a paper of 300 pages must not come back as 300 empty pages. */
    @Test
    fun anOwnPaperIsNoDocumentWhenNobodyKnowsThePages() = runBlocking {
        library.start()
        val app = library.app
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Briefe")
        app.files.assetFile(doc.id, OwnPaper.asset("ab12")).writeText("%PDF-1.4 not read here")
        val page = app.pages.addPage(doc.id).id
        library.ink(doc.id, page)
        val empty = app.library.createDocument(DocumentType.NOTEBOOK, "Leer")
        app.files.assetFile(empty.id, OwnPaper.asset("ab12")).writeText("%PDF-1.4 not read here")
        app.pageStore.flushAll()
        library.restart {
            library.deleteDatabase()
            library.deleteCopies()
            library.deleteDescriptions()
        }
        val found = library.app.db.safetyDao().getDocuments().single()
        assertEquals(listOf(page), library.pageIds(found.id))
    }

    /** Only the database that was lost could tell it from a copy that was cut short: it stays. */
    @Test
    fun aDuplicateThatWasJustMadeSurvivesTheLossOfTheDatabase() = runBlocking {
        library.start()
        val ids = library.fill()
        library.leave()
        val copy = library.app.library.duplicateDocument(ids.notes, "Analysis II, Kopie")!!
        val files = library.pageFiles().filterKeys { it.startsWith(copy) }
        assertTrue(files.isNotEmpty())
        library.restart { library.deleteDatabase() }
        assertNotNull(library.app.library.getDocument(copy))
        assertEquals(files, library.pageFiles().filterKeys { it.startsWith(copy) })
        assertEquals("every page with something on it", files.keys.count { it.endsWith(".bnp") }, library.pageIds(copy).size)
    }

    @Test
    fun aNotebookWhoseOnlyPageWasMovedAwayStillHasAPage() = runBlocking {
        library.start()
        val from = library.app.library.createDocument(DocumentType.NOTEBOOK, "Mathe").id
        val to = library.app.library.createDocument(DocumentType.NOTEBOOK, "Physik").id
        val page = library.pageIds(from).single()
        library.ink(from, page)
        library.leave()
        library.app.pages.transferPages(from, listOf(page), to, move = true)
        val moved = library.pageIds(to).last()
        library.restart { library.deleteDatabase() }
        assertEquals("a blank one", 1, library.pageIds(from).size)
        assertTrue(moved in library.pageIds(to))
    }

    @Test
    fun aDuplicateThatWasCutShortDoesNotComeBack() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val rows = library.rows()
        library.restart {
            // Files of a copy, no row, no description: what the user has is in the original.
            File(library.docs, "copy/pages").mkdirs()
            library.pageFile(filled.board, library.docs.resolve("${filled.board}/pages").list()!!.single { it.endsWith(".bnp") }.removeSuffix(".bnp"))
                .copyTo(library.pageFile("copy", "new"))
        }
        library.assertRows(rows)
        assertFalse(File(library.docs, "copy").exists())
        assertTrue(events().isEmpty())
    }

    @Test
    fun copiesOfALibraryThatWasReplacedAreNotUsed() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val archive = java.io.ByteArrayOutputStream()
        de.finnbusse.betternotes.feature.settings.backup.BackupManager(library.app).exportTo(archive)
        // After the backup the notebook gets another title, and that state is in the newest copy.
        library.app.library.renameDocument(filled.notes, "Neuer Titel")
        library.deleteCopies()
        library.changeState { it.copy(day = "", checked = "") }
        library.leave()
        assertEquals(1, library.app.librarySafety.copies.list().size)

        de.finnbusse.betternotes.feature.settings.backup.BackupManager(library.app).restoreFrom(archive.toByteArray().inputStream())
        assertEquals("Analysis II", library.app.library.getDocument(filled.notes)?.title)
        val rows = library.rows("open_tabs", "search_index")
        library.leave()
        library.restart { library.deleteDatabase() }
        library.assertRows(rows, "open_tabs", "search_index")
        assertNotNull(library.app.library.getDocument(filled.notes))
    }

    @Test
    fun aDescriptionIsReadOnlyWhole() {
        val text = SafetyFile.encode(LibraryDescription.serializer(), LibraryDescription(tags = listOf(TagLine("a", "Klausur"))))
        assertNotNull(SafetyFile.decode(LibraryDescription.serializer(), text))
        for (i in text.indices) {
            val damaged = StringBuilder(text).also { it.setCharAt(i, if (it[i] == 'x') 'y' else 'x') }.toString()
            val read = SafetyFile.decode(LibraryDescription.serializer(), damaged)
            assertTrue("damage at $i goes unnoticed", read == null || i == text.length - 1)
        }
        assertNull(SafetyFile.decode(LibraryDescription.serializer(), text.dropLast(12)))
    }

    @Test
    fun aPageWithNothingOnItIsSmallerThanAnyOther() = runBlocking {
        library.start()
        val doc = library.app.library.createDocument(DocumentType.NOTEBOOK, "A")
        val page = library.pageIds(doc.id).single()
        RealInk.fill(library.app, doc.id, page) { handle ->
            de.finnbusse.betternotes.core.engine.NativeEngine.strokeBegin(handle, 0, -1, 1f, 1f, 0, 1L).let { stroke ->
                de.finnbusse.betternotes.core.engine.NativeEngine.strokeAdd(stroke, floatArrayOf(1f, 1f, 0.5f, 0f, 0f), 1, null, 0)
                de.finnbusse.betternotes.core.engine.NativeEngine.strokeEnd(stroke, FloatArray(4))
            }
        }
        val dot = library.pageFile(doc.id, page).length()
        assertTrue("a single dot takes $dot bytes", dot > PageFiles.EMPTY_PAGE_BYTES)
        library.app.pageStore.withPage(doc.id, page) {
            de.finnbusse.betternotes.core.engine.NativeEngine.undo(it.handle, FloatArray(4))
            de.finnbusse.betternotes.core.engine.NativeEngine.selectAll(it.handle, 15, FloatArray(4))
            de.finnbusse.betternotes.core.engine.NativeEngine.selectionDelete(it.handle, FloatArray(4))
            library.app.pageStore.markChanged(it, 0)
            library.app.pageStore.flush(page)
        }
        assertTrue("empty: ${library.pageFile(doc.id, page).length()}", library.pageFile(doc.id, page).length() in 1..PageFiles.EMPTY_PAGE_BYTES)
    }
}
