package de.finnbusse.betternotes.core.data

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** Pages on an own paper: its PDF is in the notebook before a page names it, and stays the notebook's. */
@RunWith(AndroidJUnit4::class)
class OwnPaperPagesTest {
    private val app: AppContainer = testContainer()
    private val sheet = OwnSheet("ab12", 2, 420f, 595f)
    private val bytes = ByteArray(5000) { (it % 251).toByte() }

    @After
    fun tearDown() {
        app.db.close()
    }

    private fun collect(sheet: OwnSheet = this.sheet) = app.files.paperFile(sheet.paper).run { parentFile!!.mkdirs(); writeBytes(bytes) }
    private fun assetIn(docId: String, sheet: OwnSheet = this.sheet) = File(app.files.peekDocDir(docId), "assets/${OwnPaper.asset(sheet.paper)}")
    private fun assertOnSheet(page: PageEntity) {
        assertEquals(sheet.spec(), page.paper())
        assertEquals(OwnPaper.asset(sheet.paper) to sheet.page, page.pdfAsset to page.pdfPageIndex)
        assertFalse(page.isImported)
        assertArrayEquals(bytes, assetIn(page.docId).readBytes())
    }

    @Test
    fun aNotebookOnAnOwnPaperKeepsItWhenItLeavesTheCollection() = runBlocking {
        collect()
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft", spec = sheet.spec())
        assertOnSheet(app.pages.getFirstPage(doc.id)!!)

        assertTrue(app.files.paperFile(sheet.paper).delete())
        assertEquals(sheet.spec(), app.pages.defaultSpec(doc.id, 1))
        assertOnSheet(app.pages.addPage(doc.id))
        // Another notebook gets it from this one.
        val other = app.library.createDocument(DocumentType.NOTEBOOK, "Heft 2")
        assertOnSheet(app.pages.addPage(other.id, spec = sheet.spec()))
    }

    @Test
    fun withoutThePdfNothingIsMadeAndNothingChanges() = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft")
        val before = app.pages.getPages(doc.id)
        val attempts = listOf<suspend () -> Unit>(
            { app.library.createDocument(DocumentType.NOTEBOOK, "Heft 2", spec = sheet.spec()) },
            { app.pages.addPage(doc.id, spec = sheet.spec()) },
            { app.pages.updatePaper(before.map { it.id }) { sheet.spec() } },
        )
        for (attempt in attempts) {
            try {
                attempt()
                fail("nobody noticed that the paper is not there")
            } catch (expected: IOException) {
            }
        }
        assertEquals(before, app.pages.getPages(doc.id))
        assertEquals(listOf("Heft"), app.db.documentDao().observeAll().first().map { it.title })
        assertEquals("no folder of a notebook that is none", emptyList<String>(), app.files.documentDirs().orEmpty() - doc.id)
    }

    @Test
    fun pagesGetAnOwnPaperAndGiveItBack() = runBlocking {
        collect()
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft", spec = PaperStandards().spec(PaperPattern.SQUARED))
        app.pages.addPage(doc.id)
        // The second one is a page of an imported PDF.
        val (first, second) = app.pages.getPages(doc.id)
        app.db.pageDao().delete(listOf(second.id))
        app.db.pageDao().insert(listOf(second.copy(pdfAsset = "pdf-skript.pdf", pdfPageIndex = 4)))
        val pages = app.pages.getPages(doc.id)

        val before = app.pages.updatePaper(pages.map { it.id }, doc.id) { sheet.spec() }
        assertEquals(listOf(pages[0]), before)
        assertOnSheet(app.pages.getPage(first.id)!!)
        assertEquals(pages[1], app.pages.getPage(second.id))
        // Behind an imported page follows the paper that was written on last.
        assertEquals(sheet.spec(), app.pages.defaultSpec(doc.id, 2))

        app.pages.undoTransfer(PageTransfer.ofPaper(doc.id, PaperBefore(before)))
        val back = app.pages.getPage(first.id)!!
        assertEquals(pages[0].paper(), back.paper())
        assertNull(back.pdfAsset)
        assertTrue("the picture of the page is made again", back.thumbVersion > pages[0].thumbVersion)

        // And from an own paper to a printed pattern.
        app.pages.updatePaper(listOf(first.id)) { sheet.spec() }
        val lines = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.IVORY)
        app.pages.updatePaper(listOf(first.id)) { lines }
        assertEquals(lines, app.pages.getPage(first.id)!!.paper())
        assertNull(app.pages.getPage(first.id)!!.pdfAsset)
    }

    /** The app may end at any moment: what has no row yet must not come back as a notebook that was lost. */
    @Test
    fun aHalfMadeNotebookIsNotedAsNone() = runBlocking {
        collect()
        val held = CompletableDeferred<Unit>()
        val inside = CompletableDeferred<Unit>()
        val other = launch(Dispatchers.Default) { app.db.withTransaction { inside.complete(Unit); held.await() } }
        inside.await()
        val making = async(Dispatchers.Default) { app.library.createDocument(DocumentType.NOTEBOOK, "Heft", spec = sheet.spec(), id = "halb") }
        withTimeout(10_000) { while (!assetIn("halb").isFile) delay(5) }
        assertTrue(app.files.notes.read().isDeleted("halb"))

        held.complete(Unit)
        other.join()
        assertEquals("halb", making.await().id)
        assertFalse(app.files.notes.read().isDeleted("halb"))
    }

    /** Writing goes on, also on a paper whose PDF was lost. */
    @Test
    fun aLostPdfDoesNotKeepPagesFromBeingAdded() = runBlocking {
        collect()
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft", spec = sheet.spec())
        assertTrue(assetIn(doc.id).delete() && app.files.paperFile(sheet.paper).delete())
        assertEquals(sheet.spec(), app.pages.addPage(doc.id).paper())
        assertEquals(2, app.pages.getPages(doc.id).size)
    }

    @Test
    fun aWhiteboardStaysEndless() = runBlocking {
        collect()
        val board = app.library.createDocument(DocumentType.WHITEBOARD, "Tafel", spec = sheet.spec())
        val page = app.pages.getFirstPage(board.id)!!
        assertTrue(page.isInfinite && page.pdfAsset == null)
        assertEquals(emptyList<PageEntity>(), app.pages.updatePaper(listOf(page.id)) { sheet.spec() })
        app.pages.updatePaper(listOf(page.id)) { PageSpec(595f, 842f, PaperTemplate.GRID, PaperColors.INK) }
        assertEquals(PageSpec(0f, 0f, PaperTemplate.GRID, PaperColors.INK), app.pages.getPage(page.id)!!.paper())
    }

    @Test
    fun whatIsLeftOfAnEmptiedNotebookHasItsPaper() = runBlocking {
        collect()
        val source = app.library.createDocument(DocumentType.NOTEBOOK, "Quelle", spec = sheet.spec())
        val target = app.library.createDocument(DocumentType.NOTEBOOK, "Ziel")
        app.pages.transferPages(source.id, app.pages.getPages(source.id).map { it.id }, target.id, move = true)
        assertOnSheet(app.pages.getPages(source.id).single())
        assertOnSheet(app.pages.getPages(target.id).last())

        val last = app.pages.getPages(source.id)
        app.pages.deletePages(source.id, last.map { it.id }, leaveOne = app.pages.defaultSpec(source.id, last.size))
        assertOnSheet(app.pages.getPages(source.id).single().also { assertTrue(it.id != last.single().id) })
    }
}
