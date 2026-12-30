package de.finnbusse.betternotes.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PageTransferTest {
    private val app: AppContainer = testContainer()

    @After
    fun tearDown() {
        app.db.close()
    }

    /** A notebook with [count] pages; page 1 has ink, an image, a PDF background, a bookmark and indexed text. */
    private fun notebook(title: String, count: Int = 3): Pair<String, List<PageEntity>> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        repeat(count - 1) { app.pages.addPage(doc.id) }
        doc.id to app.pages.getPages(doc.id)
    }

    private fun decorate(docId: String, page: PageEntity): PageEntity = runBlocking {
        app.files.assetFile(docId, "photo.png").writeBytes(byteArrayOf(1, 2, 3, 4))
        app.files.assetFile(docId, "pdf-skript.pdf").writeBytes(byteArrayOf(5, 6, 7))
        RealInk.fill(app, docId, page.id) { handle ->
            RealInk.lectureNotes(handle)
            val image = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "photo.png"))
            NativeEngine.elementAdd(handle, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 300f, 500f), 100f, 80f, image, 0L)
        }
        // Turn it into a PDF page: same row, PDF background.
        app.db.pageDao().delete(listOf(page.id))
        val pdfPage = page.copy(pdfAsset = "pdf-skript.pdf", pdfPageIndex = 4, bookmarked = true)
        app.db.pageDao().insert(listOf(pdfPage))
        app.search.setPageText(docId, page.id, SearchKind.PDF, "Fourier Transformation")
        app.db.searchDao().upsertIndexState(PageIndexStateEntity(page.id, docId, Long.MAX_VALUE / 2, "de-DE"))
        pdfPage
    }

    private fun docsHolding(pageContent: String): List<String> = runBlocking {
        app.search.search(pageContent).map { it.document.id }
    }

    @Test
    fun moveCarriesEverythingAndLeavesNoTrace() = runBlocking {
        val (source, sourcePages) = notebook("Physik")
        val (target, targetPages) = notebook("Mathe", 2)
        val page = decorate(source, sourcePages[1])
        val transfer = app.pages.transferPages(source, listOf(page.id), target, move = true)

        val moved = app.pages.getPages(target)
        assertEquals(3, moved.size)
        assertEquals(targetPages.map { it.id }, moved.take(2).map { it.id })
        val copy = moved[2]
        assertEquals(transfer.pageIds, listOf(copy.id))
        assertEquals("pdf-skript.pdf", copy.pdfAsset)
        assertEquals(4, copy.pdfPageIndex)
        assertTrue(copy.bookmarked)
        assertTrue(app.files.pageFile(target, copy.id).isFile)
        assertTrue(app.files.assetFile(target, "pdf-skript.pdf").isFile)
        assertTrue(app.files.assetFile(target, "photo.png").isFile)
        assertEquals("Fourier Transformation", app.search.getPageText(copy.id, SearchKind.PDF))
        assertNotNull(app.db.searchDao().getIndexState(copy.id))
        assertEquals(listOf(target), docsHolding("Fourier"))
        // The ink is really there.
        val elements = app.pageStore.withPage(target, copy.id) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_ALL) }
        assertTrue(elements > 5)

        val left = app.pages.getPages(source)
        assertEquals(listOf(0, 1), left.map { it.position })
        assertFalse(page.id in left.map { it.id })
        assertFalse(app.files.pageFile(source, page.id).exists())
        assertNull(app.db.searchDao().getIndexState(page.id))
        assertEquals(2, app.library.getDocument(source)!!.pageCount)
        assertEquals(3, app.library.getDocument(target)!!.pageCount)
    }

    @Test
    fun copyKeepsTheSource() = runBlocking {
        val (source, sourcePages) = notebook("Physik")
        val (target, _) = notebook("Mathe", 1)
        val page = decorate(source, sourcePages[0])
        app.pages.transferPages(source, listOf(page.id, sourcePages[2].id), target, move = false, position = 0)
        val pages = app.pages.getPages(target)
        assertEquals(3, pages.size)
        assertEquals("pdf-skript.pdf", pages[0].pdfAsset)
        assertEquals(3, app.pages.getPages(source).size)
        assertTrue(app.files.pageFile(source, page.id).isFile)
        assertEquals(setOf(source, target), docsHolding("Fourier").toSet())
    }

    @Test
    fun movingTheLastPageLeavesOneBlankPageAndUndoRestoresIt() = runBlocking {
        val (source, sourcePages) = notebook("Physik", 1)
        val (target, _) = notebook("Mathe", 1)
        RealInk.fill(app, source, sourcePages[0].id)
        val transfer = app.pages.transferPages(source, listOf(sourcePages[0].id), target, move = true)
        val left = app.pages.getPages(source)
        assertEquals(1, left.size)
        assertEquals(transfer.placeholderPageId, left[0].id)

        app.pages.undoTransfer(transfer)
        val back = app.pages.getPages(source)
        assertEquals(1, back.size)
        assertTrue(app.files.pageFile(source, back[0].id).isFile)
        assertEquals(1, app.pages.getPages(target).size)
    }

    @Test
    fun undoPutsPagesBackInPlace() = runBlocking {
        val (source, pages) = notebook("Physik", 5)
        val (target, _) = notebook("Mathe", 2)
        val ids = listOf(pages[1].id, pages[3].id)
        app.pages.updatePaper(ids) { it.paper().copy(template = PaperTemplate.GRID) }
        val transfer = app.pages.transferPages(source, ids, target, move = true)
        assertEquals(3, app.pages.getPages(source).size)
        app.pages.undoTransfer(transfer)
        val back = app.pages.getPages(source)
        assertEquals(5, back.size)
        assertEquals(listOf(PaperTemplate.GRID), back.filter { it.position == 1 || it.position == 3 }.map { it.template }.distinct())
        assertEquals(listOf(pages[0].id, pages[2].id, pages[4].id), back.filter { it.template != PaperTemplate.GRID }.map { it.id })
        assertEquals(2, app.pages.getPages(target).size)
    }

    @Test
    fun aFailureAtAnyStepLeavesEveryPageInExactlyOneNotebook() = runBlocking {
        for (step in TransferStep.entries) {
            val (source, sourcePages) = notebook("Quelle $step")
            val (target, _) = notebook("Ziel $step", 1)
            val page = decorate(source, sourcePages[1])
            app.pages.transferFault = { if (it == step) throw IllegalStateException("crash at $it") }
            try {
                app.pages.transferPages(source, listOf(page.id), target, move = true)
                fail("no failure at $step")
            } catch (e: IllegalStateException) {
                // expected
            } finally {
                app.pages.transferFault = null
            }
            val inSource = app.pages.getPages(source)
            val inTarget = app.pages.getPages(target)
            val holders = listOf(inSource.any { it.pdfAsset != null }, inTarget.any { it.pdfAsset != null }).count { it }
            assertEquals("page lives in exactly one notebook after a crash at $step", 1, holders)
            val holder = if (inSource.any { it.pdfAsset != null }) source else target
            val survivor = (inSource + inTarget).first { it.pdfAsset != null }
            assertTrue("the page file of the survivor exists ($step)", app.files.pageFile(holder, survivor.id).isFile)
            assertEquals(listOf(holder), docsHolding("Fourier").filter { it == source || it == target })
            if (step != TransferStep.COMMITTED) {
                assertEquals(3, inSource.size)
                assertEquals(1, inTarget.size)
                // Nothing half-copied is left in the target.
                assertTrue(app.files.pagesDir(target).list()!!.all { it == inTarget[0].id + ".bnp" })
                assertFalse(app.files.assetFile(target, "pdf-skript.pdf").exists())
            } else {
                assertEquals(2, inSource.size)
                assertEquals(2, inTarget.size)
            }
        }
    }

    /** Flips one byte in the body of [file]: length, header and modification time stay. */
    private fun flipBodyByte(file: java.io.File) {
        val bytes = file.readBytes()
        val at = bytes.size * 3 / 4
        bytes[at] = (bytes[at].toInt() xor 0x10).toByte()
        val modified = file.lastModified()
        file.writeBytes(bytes)
        file.setLastModified(modified)
        assertEquals(NativeEngine.FILE_DAMAGED, NativeEngine.pageFileCheck(file.path, true))
    }

    @Test
    fun aDamagedPageMovesWithItsGoodPreviousGeneration() = runBlocking {
        val (source, sourcePages) = notebook("Physik")
        val (target, _) = notebook("Mathe", 1)
        val page = decorate(source, sourcePages[0])
        val file = app.files.pageFile(source, page.id)
        val previous = app.files.previousPageFile(source, page.id)
        file.copyTo(previous, overwrite = true)
        val good = previous.readBytes()
        flipBodyByte(file)

        val transfer = app.pages.transferPages(source, listOf(page.id), target, move = true)
        val moved = transfer.pageIds.single()
        val movedPrevious = app.files.previousPageFile(target, moved)
        assertTrue(movedPrevious.isFile)
        assertTrue(good.contentEquals(movedPrevious.readBytes()))
        // Opening the moved page brings the ink back from that generation.
        val opened = NativeEngine.pageOpen(app.files.pageFile(target, moved).absolutePath)
        try {
            assertTrue(NativeEngine.pageElementCount(opened, NativeEngine.KIND_STROKE) > 0)
        } finally {
            NativeEngine.pageClose(opened)
        }
        assertFalse(file.exists())
        assertFalse(previous.exists())
    }

    @Test
    fun aDamagedPageWithoutAGoodGenerationIsNotMoved() = runBlocking {
        val (source, sourcePages) = notebook("Physik")
        val (target, _) = notebook("Mathe", 1)
        val page = decorate(source, sourcePages[0])
        val file = app.files.pageFile(source, page.id)
        flipBodyByte(file)
        val damaged = file.readBytes()
        try {
            app.pages.transferPages(source, listOf(page.id), target, move = true)
            fail("a damaged page was moved")
        } catch (e: IllegalStateException) {
            // expected
        }
        assertEquals(3, app.pages.getPages(source).size)
        assertEquals(1, app.pages.getPages(target).size)
        assertTrue(damaged.contentEquals(file.readBytes()))
    }

    @Test
    fun whiteboardsAndSameDocumentAreRefused() = runBlocking {
        val (source, pages) = notebook("Physik", 2)
        val board = app.library.createDocument(DocumentType.WHITEBOARD, "Tafel")
        for (call in listOf<suspend () -> Unit>(
            { app.pages.transferPages(source, listOf(pages[0].id), board.id, move = true) },
            { app.pages.transferPages(board.id, listOf(app.pages.getFirstPage(board.id)!!.id), source, move = false) },
            { app.pages.transferPages(source, listOf(pages[0].id), source, move = true) },
        )) {
            try {
                call()
                fail("transfer was allowed")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
        assertEquals(2, app.pages.getPages(source).size)
    }

    @Test
    fun restoredOrderInsertsAtOldPositions() {
        assertEquals(listOf("a", "x", "b", "y", "c"), restoredOrder(listOf("a", "b", "c"), listOf("y" to 3, "x" to 1)))
        assertEquals(listOf("a", "x"), restoredOrder(listOf("a"), listOf("x" to 9)))
    }

    @Test
    fun copyOfAPagelessSpecKeepsPaper() = runBlocking {
        val (source, _) = notebook("Physik", 1)
        val page = app.pages.addPage(source, spec = PageSpec(400f, 600f, PaperTemplate.DOTTED, 0xFFFFFFF0.toInt()))
        val (target, _) = notebook("Mathe", 1)
        app.pages.transferPages(source, listOf(page.id), target, move = false)
        val copy = app.pages.getPages(target).last()
        assertEquals(PaperTemplate.DOTTED, copy.template)
        assertEquals(400f, copy.width)
    }

    private fun elementsIn(file: java.io.File): Int {
        val handle = NativeEngine.pageOpen(file.absolutePath)
        try {
            return NativeEngine.pageElementCount(handle, NativeEngine.KIND_ALL)
        } finally {
            NativeEngine.pageClose(handle)
        }
    }

    @Test
    fun inkThatCannotBeSavedAfterTheMoveIsKeptAndReported() = runBlocking {
        val (source, sourcePages) = notebook("Physik")
        val (target, _) = notebook("Mathe", 1)
        val page = decorate(source, sourcePages[1])
        val before = elementsIn(app.files.pageFile(source, page.id))
        val pagesDir = app.files.pagesDir(source)
        val away = java.io.File(pagesDir.parentFile, "pages-away")
        var open: de.finnbusse.betternotes.core.engine.EnginePage? = null
        // Right after the commit a stroke arrives and the disk stops taking writes.
        app.pages.transferFault = { step ->
            if (step == TransferStep.COMMITTED) {
                val ep = app.pageStore.acquire(source, page.id)
                RealInk.scribble(ep.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 900f)
                open = ep
                assertTrue(pagesDir.renameTo(away))
                pagesDir.writeText("in the way")
            }
        }
        val transfer = try {
            app.pages.transferPages(source, listOf(page.id), target, move = true)
        } finally {
            app.pages.transferFault = null
        }
        val moved = transfer.pageIds.single()
        assertEquals(before, elementsIn(app.files.pageFile(target, moved)))
        assertTrue(
            "the move is reported",
            IntegrityEvent.MovedPageKeptBehind(source, page.id, target, moved) in app.integrity.pending.value,
        )
        // The stroke is still in memory, not thrown away with the source page.
        assertTrue(app.pageStore.hasUnsavedChanges(source))
        assertEquals(before + 1, NativeEngine.pageElementCount(open!!.handle, NativeEngine.KIND_ALL))

        // The disk works again: the stroke reaches the kept source file, which the library check counts.
        pagesDir.delete()
        assertTrue(away.renameTo(pagesDir))
        app.pageStore.release(open!!)
        assertTrue(app.pageStore.flushAll())
        assertFalse(app.pageStore.hasUnsavedChanges(source))
        assertEquals(before + 1, elementsIn(app.files.pageFile(source, page.id)))
        assertFalse(page.id in app.pages.getPages(source).map { it.id })
        assertEquals(1, app.libraryCheck.run().orphanPageFiles)
    }

    /** Every page of [docIds] with a PDF background has its page file and its asset. */
    private fun assertComplete(vararg docIds: String) = runBlocking {
        for (page in docIds.flatMap { app.pages.getPages(it) }.filter { it.pdfAsset != null }) {
            assertTrue("the ink of ${page.id}", app.files.pageFile(page.docId, page.id).isFile)
            assertTrue("the PDF of ${page.id}", app.files.assetFile(page.docId, page.pdfAsset!!).isFile)
        }
    }

    @Test
    fun aCallerThatGoesAwayDuringTheCommitLosesNothing() = runBlocking {
        val (source, sourcePages) = notebook("Physik")
        val (target, _) = notebook("Mathe", 1)
        val page = decorate(source, sourcePages[1])
        val screen = CoroutineScope(Dispatchers.Default + Job())
        app.pages.transferFault = { if (it == TransferStep.IN_TRANSACTION) screen.cancel() }
        screen.launch { app.pages.transferPages(source, listOf(page.id), target, move = true) }.join()
        app.pages.transferFault = null
        assertEquals(1, (app.pages.getPages(source) + app.pages.getPages(target)).count { it.pdfAsset != null })
        assertComplete(source, target)
    }

    @Test
    fun anUndoRunsToItsEndWhenTheEditorIsLeft() = runBlocking {
        val (source, sourcePages) = notebook("Physik")
        val (target, _) = notebook("Mathe", 1)
        val page = decorate(source, sourcePages[0])
        val transfer = app.pages.transferPages(source, listOf(page.id), target, move = true)
        val screen = CoroutineScope(Dispatchers.Default + Job())
        app.pages.transferFault = { if (it == TransferStep.IN_TRANSACTION) screen.cancel() }
        screen.launch { app.pages.undoTransfer(transfer) }.join()
        app.pages.transferFault = null
        assertComplete(source, target)
        val back = app.pages.getPages(source)
        assertEquals("in its old place", 0, back.indexOfFirst { it.pdfAsset != null })
        assertEquals(3, back.size)
        assertEquals(1, app.pages.getPages(target).size)
    }
}
