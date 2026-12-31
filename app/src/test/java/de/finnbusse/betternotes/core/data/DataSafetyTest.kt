package de.finnbusse.betternotes.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.engine.PageUnreadableException
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * The guarantees of `docs/DATA-SAFETY.md` that involve the page store, the repositories and the
 * real engine: damaged page files, saves that fail, the library check and the trash.
 */
@RunWith(AndroidJUnit4::class)
class DataSafetyTest {
    private val app: AppContainer = testContainer()

    @After
    fun tearDown() {
        app.scope.cancel()
        app.db.close()
    }

    private fun notebook(title: String = "Notes"): Pair<String, String> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        doc.id to app.pages.getFirstPage(doc.id)!!.id
    }

    /** Writes one more stroke on the page, saves it and waits until the page is closed. */
    private fun writeStroke(docId: String, pageId: String, y: Float) {
        RealInk.fill(app, docId, pageId) { RealInk.scribble(it, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, y) }
        closed()
    }

    private fun closed() = runBlocking { withTimeout(10_000) { app.pageStore.awaitClosed() } }

    private fun strokes(handle: Long): Int = NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE)

    /** The number of strokes in [file] as a fresh read from disk shows it. */
    private fun strokesOnDisk(file: File): Int {
        val copy = File(app.context.cacheDir, "reread-${System.nanoTime()}.bnp")
        file.copyTo(copy)
        val handle = NativeEngine.pageOpen(copy.absolutePath)
        try {
            assertEquals(NativeEngine.HEALTH_OK, NativeEngine.pageHealth(handle))
            return strokes(handle)
        } finally {
            NativeEngine.pageClose(handle)
            copy.delete()
        }
    }

    private fun sha(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun snapshot(): Map<String, String> {
        val root = app.files.docsRoot
        return root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).invariantSeparatorsPath to sha(it) }
    }

    private fun pending(): List<IntegrityEvent> = app.integrity.pending.value

    // ------------------------------------------------------------------ damaged page files

    @Test
    fun aDamagedPageFileIsReplacedByItsPreviousGenerationAndKept() {
        val (docId, pageId) = notebook()
        writeStroke(docId, pageId, 100f)
        writeStroke(docId, pageId, 140f)
        val file = app.files.pageFile(docId, pageId)
        assertTrue("every save keeps the file it replaces", app.files.previousPageFile(docId, pageId).isFile)
        assertEquals(1, strokesOnDisk(app.files.previousPageFile(docId, pageId)))

        val broken = file.readBytes()
        broken[broken.size / 2] = (broken[broken.size / 2].toInt() xor 0x40).toByte()
        file.writeBytes(broken)

        val page = app.pageStore.acquire(docId, pageId)
        try {
            assertEquals(PageHealth.RESTORED, page.health)
            assertFalse(page.readOnly)
            assertEquals("the page shows its previous generation", 1, strokes(page.handle))
            assertTrue(IntegrityEvent.PageRestored(docId, pageId) in pending())
            val kept = app.files.pageFiles(docId, pageId).single { DocumentFiles.DAMAGED_MARKER in it.name }
            assertArrayEquals("the damaged file is kept as it was", broken, kept.readBytes())

            // The restored page is an ordinary page again: it can be written and saved.
            RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 180f)
            runBlocking {
                app.pageStore.markChanged(page, 0)
                assertTrue(app.pageStore.flush(pageId))
            }
        } finally {
            app.pageStore.release(page)
        }
        closed()
        assertEquals(2, strokesOnDisk(file))
    }

    @Test
    fun anUnreadablePageIsNeverAnEmptyWritablePageAndItsFileIsNeverOverwritten() {
        val (docId, pageId) = notebook()
        writeStroke(docId, pageId, 100f)
        val file = app.files.pageFile(docId, pageId)
        val garbage = "this is not a page file".toByteArray()
        file.writeBytes(garbage)
        assertFalse(app.files.previousPageFile(docId, pageId).exists())

        // A caller that does not know about damaged pages gets a failure, not an empty page.
        val refused = assertThrows(PageUnreadableException::class.java) { app.pageStore.acquire(docId, pageId) }
        assertEquals(PageHealth.DAMAGED, refused.health)
        assertTrue(IntegrityEvent.PageDamaged(docId, pageId) in pending())

        val page = app.pageStore.acquire(docId, pageId, allowReadOnly = true)
        try {
            assertEquals(PageHealth.DAMAGED, page.health)
            assertTrue(page.readOnly)
            assertEquals(0, strokes(page.handle))

            // The engine itself refuses every change, whatever the caller does.
            assertThrows(IllegalStateException::class.java) {
                NativeEngine.strokeBegin(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF000000.toInt(), 1f, 1f, 0, 0L)
            }
            assertEquals(0L, RealInk.text(page.handle, 10f, 10f, 100f, 30f, TextPayload(text = "must not be written")))
            runBlocking {
                app.pageStore.markChanged(page, 0)
                assertTrue("nothing to save, nothing failing", app.pageStore.flushAll())
            }
            assertArrayEquals("the unreadable file is untouched", garbage, file.readBytes())
            assertEquals(listOf(file.name), app.files.pageFiles(docId, pageId).map { it.name })

            // Only the user's explicit decision makes the page writable again, and even then the file is kept.
            assertTrue(runBlocking { app.pageStore.resetDamagedPage(docId, pageId) })
            assertEquals(PageHealth.OK, page.health)
            assertFalse(page.readOnly)
            val kept = app.files.pageFiles(docId, pageId).single { DocumentFiles.DAMAGED_MARKER in it.name }
            assertArrayEquals(garbage, kept.readBytes())
            assertFalse(IntegrityEvent.PageDamaged(docId, pageId) in pending())

            RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 100f)
            runBlocking {
                app.pageStore.markChanged(page, 0)
                assertTrue(app.pageStore.flush(pageId))
            }
        } finally {
            app.pageStore.release(page)
        }
        closed()
        assertEquals(NativeEngine.FILE_VALID, NativeEngine.pageFileCheck(file.absolutePath, true))
        assertEquals(1, strokesOnDisk(file))
    }

    @Test
    fun aPageOfANewerAppVersionIsReadOnlyAndCannotBeStartedOver() {
        val (docId, pageId) = notebook()
        writeStroke(docId, pageId, 100f)
        val file = app.files.pageFile(docId, pageId)
        val newer = file.readBytes()
        newer[4] = 9 // format version in the header
        file.writeBytes(newer)

        assertEquals(PageHealth.NEWER_VERSION, assertThrows(PageUnreadableException::class.java) { app.pageStore.acquire(docId, pageId) }.health)
        assertTrue(IntegrityEvent.PageFromNewerVersion(docId, pageId) in pending())
        assertFalse("only an update helps; the file is not set aside", runBlocking { app.pageStore.resetDamagedPage(docId, pageId) })
        closed()
        assertArrayEquals(newer, file.readBytes())
        assertEquals(listOf(file.name), app.files.pageFiles(docId, pageId).map { it.name })
    }

    // ------------------------------------------------------------------------- failing saves

    @Test
    fun aSaveThatFailsKeepsTheInkInMemoryIsReportedAndSucceedsLater() {
        val (docId, pageId) = notebook()
        val page = app.pageStore.acquire(docId, pageId)
        RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 100f)

        // Nothing can be written below a regular file: every save fails like on a broken or full disk.
        val pagesDir = app.files.pagesDir(docId)
        pagesDir.deleteRecursively()
        pagesDir.writeText("in the way")

        runBlocking {
            app.pageStore.markChanged(page, 0)
            assertFalse("the page is not on disk", app.pageStore.flushAll())
        }
        // Reported by whichever attempt failed first (the debounced save or the flush).
        runBlocking { withTimeout(10_000) { app.integrity.pending.first { list -> list.any { it is IntegrityEvent.SaveFailing && it.pageId == pageId } } } }
        assertEquals(1, app.pageStore.unsavedPageCount())
        assertTrue(app.pageStore.hasUnsavedChanges(docId))
        assertEquals("the ink is still there", 1, strokes(page.handle))
        runBlocking {
            assertNull("no copy without the latest ink", app.pages.duplicatePage(pageId))
            assertNull(app.library.duplicateDocument(docId, "Copy"))
        }

        // Closing the editor does not drop the page either: it stays open in the engine until it is safe.
        app.pageStore.release(page)
        runBlocking { assertFalse(app.pageStore.flushAll()) }
        assertEquals(1, app.pageStore.unsavedPageCount())
        assertTrue(app.pageStore.isDocumentOpen(docId))

        // The disk works again: the next attempt writes the page.
        pagesDir.delete()
        pagesDir.mkdirs()
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        assertEquals(0, app.pageStore.unsavedPageCount())
        assertFalse(app.pageStore.isDocumentOpen(docId))
        assertTrue(IntegrityEvent.SaveRecovered(docId, pageId) in pending())
        assertFalse(pending().any { it is IntegrityEvent.SaveFailing })
        assertEquals(1, strokesOnDisk(app.files.pageFile(docId, pageId)))
    }

    // ------------------------------------------------------------------------ library check

    @Test
    fun theLibraryCheckReportsWhatIsWrongAndChangesNothing() {
        val (docId, good) = notebook()
        val pages = runBlocking { (0 until 3).map { app.pages.addPage(docId).id } }
        val (damaged, restorable, empty) = pages
        writeStroke(docId, good, 100f)
        writeStroke(docId, damaged, 100f)
        writeStroke(docId, restorable, 100f)
        writeStroke(docId, restorable, 140f)
        app.files.pageFile(docId, damaged).writeBytes(ByteArray(64) { 7 })
        app.files.pageFile(docId, restorable).writeBytes(ByteArray(0))
        runBlocking {
            app.pages.addPage(docId, pdf = PdfBackground("lost.pdf", 0))
            app.db.recordingDao().upsert(RecordingEntity("rec", docId, good, "Lecture", "lost.m4a", 1L, 1000L, 10L))
        }
        // Files nobody refers to: kept and counted, never removed.
        File(app.files.pagesDir(docId), "no-such-page.bnp").writeBytes(byteArrayOf(1))
        File(app.files.docsRoot, "no-such-document/pages").mkdirs()
        File(app.files.docsRoot, "no-such-document/pages/p.bnp").writeBytes(byteArrayOf(1))

        val before = snapshot()
        val report = runBlocking { app.libraryCheck.run() }
        assertEquals("the check only looks", before, snapshot())

        assertEquals(listOf(PageRef(docId, damaged)), report.damagedPages)
        assertEquals(listOf(PageRef(docId, restorable)), report.restorablePages)
        assertTrue(report.newerPages.isEmpty() && report.unreadablePages.isEmpty())
        assertEquals(listOf(FileRef(docId, "lost.pdf")), report.missingPdfFiles)
        assertEquals(listOf(FileRef(docId, "lost.m4a")), report.missingRecordings)
        assertEquals(listOf("no-such-document"), report.orphanDocumentDirs)
        assertEquals(1, report.orphanPageFiles)
        assertEquals(1, report.documents)
        assertEquals(5, report.pages)
        assertEquals("pages nobody wrote on have no file", 3, report.pageFiles)
        assertFalse(PageRef(docId, empty) in report.damagedPages + report.restorablePages)
        assertTrue(report.hasProblems)
        assertSame(report, app.libraryCheck.report.value)
        assertEquals(IntegrityEvent.LibraryCheck(report), pending().single { it is IntegrityEvent.LibraryCheck })
    }

    private fun assertSame(expected: Any?, actual: Any?) = org.junit.Assert.assertSame(expected, actual)

    @Test
    fun aWrittenPageWhoseFileIsGoneIsNotPassedOverSilently() {
        val (docId, blank) = notebook()
        val (lost, imported, startedOver) = runBlocking { (0 until 3).map { app.pages.addPage(docId).id } }
        writeStroke(docId, lost, 100f)
        runBlocking {
            app.pageStore.awaitClosed()
            app.search.setPageText(docId, lost, SearchKind.HANDWRITING, "Impulserhaltung")
            // The text of a PDF says nothing about whether somebody wrote on the page.
            app.search.setPageText(docId, imported, SearchKind.PDF, "Aufgabe 1")
            app.search.setPageText(docId, startedOver, SearchKind.TEXT, "alt")
        }
        assertTrue(runBlocking { app.libraryCheck.run() }.missingPages.none { it.pageId == lost })
        // A page the user started over on keeps its old file under another name.
        File(app.files.pagesDir(docId), "$startedOver.bnp.damaged-1").writeBytes(byteArrayOf(1))
        app.files.deletePageFiles(docId, lost)

        val report = runBlocking { app.libraryCheck.run() }
        assertEquals(listOf(PageRef(docId, lost)), report.missingPages)
        assertFalse(PageRef(docId, blank) in report.missingPages)
        assertTrue(report.hasProblems)
        val event = pending().last { it is IntegrityEvent.LibraryCheck }
        assertEquals(IntegrityEvent.LibraryCheck(report), event)
        assertEquals("some files are missing", R.string.safety_check_missing, event.messageRes)
    }

    @Test
    fun aHealthyLibraryPassesTheCheckSilently() {
        val (docId, pageId) = notebook()
        writeStroke(docId, pageId, 100f)
        writeStroke(docId, pageId, 140f)
        val report = runBlocking { app.libraryCheck.run() }
        assertFalse(report.hasProblems)
        assertTrue(report.restorablePages.isEmpty() && report.orphanDocumentDirs.isEmpty())
        assertEquals(1, report.pageFiles)
        assertEquals("a page written just now is verified completely", 1, report.verifiedPageFiles)
        assertTrue(pending().none { it is IntegrityEvent.LibraryCheck })
    }

    // -------------------------------------------------------------------------------- trash

    /** Read a moment ago for its picture or an export: such a page is being closed, nobody has it open. */
    @Test
    fun aPageLetGoOfJustNowDoesNotKeepItsDocumentInTheTrash() = runBlocking {
        repeat(20) {
            val (doc, page) = notebook("Gone")
            app.library.trashDocuments(listOf(doc))
            app.pageStore.release(app.pageStore.acquire(doc, page))
            assertEquals(listOf(doc), app.library.deleteTrashedDocuments(listOf(doc)))
            assertFalse(app.files.peekDocDir(doc).exists())
        }
    }

    @Test
    fun theTrashKeepsEverythingAndDeletingFromItNeverHitsARestoredOrOpenDocument() = runBlocking {
        val (gone, gonePage) = notebook("Gone")
        val (restored, restoredPage) = notebook("Restored")
        val (open, openPage) = notebook("Open")
        val (fresh, freshPage) = notebook("Just trashed")
        for ((doc, page) in listOf(gone to gonePage, restored to restoredPage, open to openPage, fresh to freshPage)) writeStroke(doc, page, 100f)

        app.library.trashDocuments(listOf(gone, restored, open))
        for ((doc, page) in listOf(gone to gonePage, restored to restoredPage, open to openPage)) {
            assertNotNull("a document in the trash keeps its row", app.library.getDocument(doc)?.trashedAt)
            assertEquals("and its files", 1, strokesOnDisk(app.files.pageFile(doc, page)))
        }

        // Between the user's look at the trash and the deletion: one document is restored, one is opened.
        val seenAt = System.currentTimeMillis()
        app.library.restoreDocuments(listOf(restored))
        val held = app.pageStore.acquire(open, openPage)
        Thread.sleep(5)
        app.library.trashDocuments(listOf(fresh))

        assertEquals(listOf(gone), app.library.deleteTrashedDocuments(listOf(gone, restored, open, fresh, "unknown"), trashedBefore = seenAt))
        assertNull(app.library.getDocument(gone))
        assertFalse(app.files.peekDocDir(gone).exists())
        assertNull("restored: back in the library", app.library.getDocument(restored)!!.trashedAt)
        assertEquals(1, strokesOnDisk(app.files.pageFile(restored, restoredPage)))
        assertNotNull("open in a window: still in the trash", app.library.getDocument(open)!!.trashedAt)
        assertNotNull("trashed after the user looked: still in the trash", app.library.getDocument(fresh)!!.trashedAt)

        app.library.emptyTrash()
        assertNotNull("emptying the trash skips the open document too", app.library.getDocument(open))
        assertNull(app.library.getDocument(fresh))
        app.pageStore.release(held)
        closed()
        assertEquals(1, strokesOnDisk(app.files.pageFile(open, openPage)))

        app.library.emptyTrash()
        assertNull(app.library.getDocument(open))
        assertNotNull(app.library.getDocument(restored))
    }

    @Test
    fun aPageTheUserDeletesTakesItsOtherGenerationsWithIt() = runBlocking {
        val (docId, pageId) = notebook()
        val other = app.pages.addPage(docId).id
        writeStroke(docId, pageId, 100f)
        writeStroke(docId, pageId, 140f)
        writeStroke(docId, other, 100f)
        File(app.files.pagesDir(docId), "$pageId.bnp.damaged-1700000000000").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(3, app.files.pageFiles(docId, pageId).size)

        app.pages.deletePages(docId, listOf(pageId))
        assertTrue(app.files.pageFiles(docId, pageId).isEmpty())
        assertEquals("the neighbour is untouched", 1, strokesOnDisk(app.files.pageFile(docId, other)))
    }
}
