package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.TransferStep
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.engine.PageUnreadableException
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** Page files without a row and rows without their file (`docs/DATA-SAFETY.md`, "Lost and found pages"). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LostAndFoundTest {
    private val library = SafeLibrary()

    @After
    fun tearDown() = library.close()

    private fun events() = library.app.integrity.pending.value

    private fun elements(docId: String, pageId: String): Int = runBlocking {
        library.app.pageStore.withPage(docId, pageId) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_ALL) }
    }

    private fun loseRow(pageId: String) = library.sql("DELETE FROM pages WHERE id = ?", pageId)

    @Test
    fun aPageWithoutARowComesBackToItsPlace() {
        library.start()
        val filled = library.fill()
        library.leave()
        val rows = library.rows("pages", "search_index")
        val pages = library.pageIds(filled.notes)
        val files = library.pageFiles()
        loseRow(pages[1])

        library.restart()
        assertEquals(pages, library.pageIds(filled.notes))
        library.assertRows(rows, "pages", "search_index")
        assertEquals("page files are not touched", files, library.pageFiles())
        assertEquals(listOf(IntegrityEvent.PagesFound(1)), events())
        assertTrue(elements(filled.notes, pages[1]) > 0)
    }

    @Test
    fun aPageNobodyRemembersComesAtTheEnd() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val pages = library.pageIds(filled.notes)
        library.restart { library.pageFile(filled.notes, pages[0]).let { ink -> scribbledCopy(ink, library.pageFile(filled.notes, "unknown")) } }
        assertEquals(pages + "unknown", library.pageIds(filled.notes))
        val page = library.app.pages.getPages(filled.notes).last()
        assertEquals("the paper of the notebook", 595f, page.width)
        assertEquals(6, library.app.library.getDocument(filled.notes)!!.pageCount)
    }

    /** A page file with one stroke more than [from]. */
    private fun scribbledCopy(from: File, to: File) {
        from.copyTo(to)
        val page = NativeEngine.pageOpen(to.path)
        de.finnbusse.betternotes.testing.RealInk.scribble(page, NativeEngine.BRUSH_BALLPOINT, -1, 1f, 50f, 90f, 500f)
        assertTrue(NativeEngine.pageSave(page))
        NativeEngine.pageClose(page)
        File(to.path + ".prev").delete()
    }

    @Test
    fun emptyLeftoversAndPagesInTheMakingStayAsTheyAre() = runBlocking {
        library.start()
        val filled = library.fill()
        val app = library.app
        val blank = app.library.createDocument(DocumentType.NOTEBOOK, "Leer")
        val page = library.pageIds(blank.id).single()
        app.pageStore.withPage(blank.id, page) { handle ->
            app.pageStore.markChanged(handle, 0)
            app.pageStore.flush(page)
        }
        library.leave()
        val pages = library.pageIds(filled.notes)
        library.pageFile(blank.id, page).takeIf { it.exists() }?.copyTo(library.pageFile(filled.notes, "empty"))
        app.files.busy += "copying"
        scribbledCopy(library.pageFile(filled.notes, pages[0]), library.pageFile(filled.notes, "copying"))

        app.librarySafety.lookForPages()
        assertEquals(pages, library.pageIds(filled.notes))
        assertTrue(library.pageFile(filled.notes, "copying").isFile)
        assertTrue(events().isEmpty())
    }

    @Test
    fun aCopyThatWasCutShortIsNoLostPage() {
        library.start()
        val filled = library.fill()
        library.leave()
        val rows = library.rows()
        val pages = library.pageIds(filled.notes)
        library.restart { library.pageFile(filled.notes, pages[0]).copyTo(library.pageFile(filled.board, "half")) }
        library.assertRows(rows)
        assertFalse(library.pageFile(filled.board, "half").exists())
        assertTrue(events().isEmpty())
    }

    @Test
    fun aSecondPageOfAWhiteboardBecomesAWhiteboard() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val page = library.pageIds(filled.board).single()
        library.restart { scribbledCopy(library.pageFile(filled.board, page), library.pageFile(filled.board, "second")) }
        assertEquals(listOf(page), library.pageIds(filled.board))
        val found = library.app.db.safetyDao().getDocuments().single { it.title == library.context.getString(R.string.safety_found_title) }
        assertEquals(DocumentType.WHITEBOARD, found.type)
        assertEquals(2, elements(found.id, library.pageIds(found.id).single()))
        assertFalse("it is there once", library.pageFile(filled.board, "second").exists())
    }

    @Test
    fun inkAMoveHadToLeaveBehindComesBackRightAfterThePage() = runBlocking {
        library.start()
        val filled = library.fill()
        val app = library.app
        val target = app.library.createDocument(DocumentType.NOTEBOOK, "Ziel")
        app.pages.addPage(target.id)
        val pages = library.pageIds(filled.notes)
        val pagesDir = app.files.pagesDir(filled.notes)
        val away = File(pagesDir.parentFile, "pages-away")
        app.pages.transferFault = { step ->
            if (step == TransferStep.COMMITTED) {
                // A last stroke, and the storage takes no more.
                val open = app.pageStore.acquire(filled.notes, pages[0])
                de.finnbusse.betternotes.testing.RealInk.scribble(open.handle, NativeEngine.BRUSH_BALLPOINT, -1, 1f, 60f, 300f, 700f)
                app.pageStore.markChanged(open, 0)
                assertTrue(pagesDir.renameTo(away))
                pagesDir.writeText("in the way")
                app.pageStore.release(open)
            }
        }
        val transfer = app.pages.transferPages(filled.notes, listOf(pages[0]), target.id, move = true, position = 0)
        app.pages.transferFault = null
        pagesDir.delete()
        assertTrue(away.renameTo(pagesDir))
        assertTrue(app.pageStore.flushAll())
        // Written on where it is now: the page there is the newer file, but does not have that stroke.
        library.ink(target.id, transfer.pageIds.single(), 400f)
        app.pageStore.flushAll()

        library.restart()
        val now = library.pageIds(target.id)
        assertEquals(4, now.size)
        assertEquals("right after the page that was moved", transfer.pageIds.single(), now[0])
        assertEquals("the page as it was with its last stroke", 2, elements(target.id, now[1]))
        assertEquals(2, elements(target.id, now[0]))
        assertEquals(pages.drop(1), library.pageIds(filled.notes))
        assertFalse(library.pageFile(filled.notes, pages[0]).exists())
        library.restart()
        assertEquals("only once", now, library.pageIds(target.id))
    }

    @Test
    fun aPageThatLostItsFileIsADamagedPageAndNoEmptyOne() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val pages = library.pageIds(filled.notes)
        val app = library.app
        // Under the open app, before any check: the page is asked about when it is opened.
        app.files.pageFiles(filled.notes, pages[3]).also { assertTrue(it.isNotEmpty()) }.forEach { assertTrue(it.delete()) }
        assertTrue(runCatching { app.pageStore.acquire(filled.notes, pages[3]) }.exceptionOrNull() is PageUnreadableException)
        val open = app.pageStore.acquire(filled.notes, pages[3], allowReadOnly = true)
        assertEquals(PageHealth.DAMAGED, open.health)
        app.pageStore.release(open)

        // A page nobody wrote on is still an empty page.
        app.files.pageFiles(filled.notes, pages[2]).forEach { it.delete() }
        app.pageStore.withPage(filled.notes, pages[2]) { assertFalse(it.readOnly) }
    }

    @Test
    fun aLostFileIsNoticedAtTheStartAndNotForgottenByTheDescription() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val lost = library.pageIds(filled.notes)[3]
        library.restart { library.app.files.pageFiles(filled.notes, lost).forEach { it.delete() } }
        assertEquals("an empty file stands for the lost one", 0L, library.pageFile(filled.notes, lost).length())
        library.app.library.renameDocument(filled.notes, "Neu")
        library.leave()
        val description = SafetyFile.read(library.app.files.descriptionFile(filled.notes), NotebookDescription.serializer())!!
        assertTrue(description.pages.single { it.id == lost }.content)

        // Even when nobody looked before the description is written anew.
        val other = library.pageIds(filled.notes).first { it != lost && library.pageFile(filled.notes, it).length() > 100 }
        library.app.files.pageFiles(filled.notes, other).forEach { it.delete() }
        library.app.library.renameDocument(filled.notes, "Noch neuer")
        library.leave()
        assertEquals(0L, library.pageFile(filled.notes, other).length())
    }
}
