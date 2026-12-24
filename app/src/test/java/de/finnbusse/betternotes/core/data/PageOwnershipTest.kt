package de.finnbusse.betternotes.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.chrome.PageActions
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two notebooks can be open side by side: an operation on the pages of one never touches the
 * pages of the other, even when it is handed their ids.
 */
@RunWith(AndroidJUnit4::class)
class PageOwnershipTest {
    private val app: AppContainer = testContainer()

    @After
    fun tearDown() = app.db.close()

    /** A notebook with [pages] pages, each with real ink, search text and its previous generation on disk. */
    private suspend fun notebook(title: String, pages: Int): String {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
        repeat(pages - 1) { app.pages.addPage(doc.id) }
        app.pages.getPages(doc.id).forEach { page ->
            RealInk.fill(app, doc.id, page.id)
            app.search.setPageText(doc.id, page.id, SearchKind.TEXT, "$title Seite")
        }
        return doc.id
    }

    @Test
    fun pagesOfAnotherNotebookAreNeverDeleted() = runBlocking {
        val a = notebook("Mechanik", 3)
        val b = notebook("Vokabeln", 2)
        val mine = app.pages.getPages(a)
        val files = mine.map { app.files.pageFile(a, it.id) }
        val before = files.map { it.readBytes() }
        assertTrue(before.all { it.isNotEmpty() })
        val open = app.pageStore.acquire(a, mine[1].id)

        app.pages.deletePages(b, mine.map { it.id })
        PageActions(app, b).delete(mine.map { it.id })

        assertEquals(mine, app.pages.getPages(a))
        assertEquals(2, app.pages.getPages(b).size)
        files.zip(before).forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
        assertEquals(1, app.search.search("Mechanik", docId = a).map { it.document.id }.distinct().size)
        // The page open elsewhere was not given up either: what is written on it is still saved.
        assertTrue(app.pageStore.isOpen(mine[1].id))
        RealInk.line(open.handle, 0, 0xFF000000.toInt(), 2f, 50f, 700f, 400f, 700f)
        app.pageStore.markChanged(open)
        assertTrue(app.pageStore.flush(mine[1].id))
        assertFalse(before[1].contentEquals(files[1].readBytes()))
        app.pageStore.release(open)

        // Ids of both: only the own page goes.
        val own = app.pages.getPages(b)[0].id
        app.pages.deletePages(b, listOf(mine[0].id, own))
        assertEquals(mine.map { it.id }, app.pages.getPages(a).map { it.id })
        assertEquals(1, app.pages.getPages(b).size)
        assertFalse(app.files.pageFile(b, own).exists())
    }

    @Test
    fun paperBookmarkAndCopyStayInTheNotebookToo() = runBlocking {
        val a = notebook("Mechanik", 2)
        val b = notebook("Vokabeln", 2)
        val mine = app.pages.getPages(a)
        val ids = mine.map { it.id }
        val actions = PageActions(app, b)

        actions.changePaper(ids, PageSpec(400f, 400f, PaperTemplate.GRID, PaperColors.SLATE), resize = true)
        actions.setBookmarked(ids, true)
        actions.duplicate(ids)
        assertEquals(mine, app.pages.getPages(a))
        assertEquals(2, app.pages.getPages(b).size)

        // The same on the notebook's own pages does what it says.
        PageActions(app, a).changePaper(ids, PageSpec(400f, 400f, PaperTemplate.GRID, PaperColors.SLATE), resize = false)
        PageActions(app, a).setBookmarked(ids, true)
        assertTrue(app.pages.getPages(a).all { it.template == PaperTemplate.GRID && it.bookmarked && it.width == 595f })
    }
}
