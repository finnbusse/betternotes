package de.finnbusse.betternotes.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RepositoryHardeningTest {
    private val app: AppContainer = testContainer()

    @After
    fun tearDown() {
        app.db.close()
    }

    private suspend fun documentWithText(title: String, text: String): Pair<String, String> {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        val page = app.pages.getFirstPage(doc.id)!!
        app.search.setPageText(doc.id, page.id, SearchKind.TEXT, text)
        return doc.id to page.id
    }

    @Test
    fun findInADocumentIsNotCutOffByHitsInOtherDocuments() = runBlocking {
        repeat(12) { documentWithText("Heft $it", "Vektorraum Basis") }
        val (wanted, _) = documentWithText("Gesucht", "Vektorraum Dimension")
        val hits = app.search.search("Vektorraum", docId = wanted, limit = 5)
        assertEquals(listOf(wanted), hits.map { it.document.id })
    }

    @Test
    fun trashedHitsDoNotUseUpTheLimit() = runBlocking {
        val trashed = (0 until 8).map { documentWithText("Alt $it", "Eigenwert").first }
        app.db.documentDao().setTrashed(trashed, 5)
        val (live, _) = documentWithText("Neu", "Eigenwert")
        val hits = app.search.search("Eigenwert", limit = 3)
        assertEquals(listOf(live), hits.map { it.document.id })
    }

    @Test
    fun duplicateCopiesRecordingsAndPdfText() = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Skript")
        val page = app.pages.getFirstPage(doc.id)!!
        app.search.setPageText(doc.id, page.id, SearchKind.PDF, "Fourier Transformation")
        app.files.audioFile(doc.id, "rec.m4a").writeBytes(byteArrayOf(1, 2, 3))
        app.db.recordingDao().upsert(RecordingEntity("r1", doc.id, page.id, "Vorlesung", "rec.m4a", 1_000, 60_000, 3))

        val copyId = app.library.duplicateDocument(doc.id, "Skript (Kopie)")!!
        val copyPage = app.pages.getFirstPage(copyId)!!
        val recordings = app.db.recordingDao().getForDocument(copyId)
        assertEquals(1, recordings.size)
        assertTrue(recordings[0].id != "r1")
        assertEquals(copyPage.id, recordings[0].pageId)
        assertTrue(app.files.audioFile(copyId, "rec.m4a").isFile)
        assertEquals("Fourier Transformation", app.search.getPageText(copyPage.id, SearchKind.PDF))
        assertEquals(listOf(copyId), app.search.search("Fourier", docId = copyId).map { it.document.id })
        // The source keeps its own recording.
        assertEquals(listOf("r1"), app.db.recordingDao().getForDocument(doc.id).map { it.id })
    }

    @Test
    fun aCopyIsAsWellIndexedAsTheOriginal() = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft")
        val target = app.library.createDocument(DocumentType.NOTEBOOK, "Ziel")
        app.db.searchDao().upsertIndexState(app.pages.getFirstPage(target.id)!!.let { PageIndexStateEntity(it.id, target.id, it.modifiedAt, "de-DE") })
        val page = app.pages.getFirstPage(doc.id)!!
        suspend fun due(docId: String) = app.db.searchDao().pagesNeedingIndex("de-DE", true, 10, docId).size
        // Indexed as it is, before its last change, and by a clock that was ahead then.
        for ((offset, expected) in listOf(0L to 0, -5L to 1, 86_400_000L to 1)) {
            app.db.searchDao().upsertIndexState(PageIndexStateEntity(page.id, doc.id, page.modifiedAt + offset, "de-DE"))
            assertEquals("original, $offset", expected, due(doc.id))
            assertEquals("duplicate, $offset", expected, due(app.library.duplicateDocument(doc.id, "Kopie")!!))
            val before = due(target.id)
            app.pages.transferPages(doc.id, listOf(page.id), target.id, move = false)
            assertEquals("copied page, $offset", expected, due(target.id) - before)
        }
    }

    /** The words written right before a page is sent to another notebook are the newest in it. */
    @Test
    fun inkThatIsSavedByTheTransferItselfIsStillToBeIndexed() = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft")
        val target = app.library.createDocument(DocumentType.NOTEBOOK, "Ziel")
        val page = app.pages.getFirstPage(doc.id)!!
        app.db.searchDao().upsertIndexState(PageIndexStateEntity(page.id, doc.id, page.modifiedAt, "de-DE"))
        val copy = app.pageStore.withPage(doc.id, page.id) {
            RealInk.scribble(it.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 200f)
            app.pageStore.markChanged(it)
            app.pages.transferPages(doc.id, listOf(page.id), target.id, move = false).pageIds.single()
        }
        assertTrue(copy in app.db.searchDao().pagesNeedingIndex("de-DE", true, 10, target.id).map { it.id })
    }

    @Test
    fun deletingPagesRemovesTheirIndexState() = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft")
        val page = app.pages.getFirstPage(doc.id)!!
        app.db.searchDao().upsertIndexState(PageIndexStateEntity(page.id, doc.id, page.modifiedAt, "de-DE"))
        app.pages.deletePages(doc.id, listOf(page.id))
        assertNull(app.db.searchDao().getIndexState(page.id))
    }

    @Test
    fun updatePaperKeepsOtherColumns() = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft")
        val page = app.pages.getFirstPage(doc.id)!!
        app.db.pageDao().touch(page.id, 42)
        val before = app.pages.getPage(page.id)!!
        app.pages.updatePaper(listOf(page.id)) { it.paper().copy(paperColor = 0xFF112233.toInt()) }
        val after = app.pages.getPage(page.id)!!
        assertEquals(0xFF112233.toInt(), after.paperColor)
        assertEquals(before.position, after.position)
        assertEquals(before.thumbVersion + 1, after.thumbVersion)
    }
}
