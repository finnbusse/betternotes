package de.finnbusse.betternotes.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.usedFor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/** Deleted pages and recordings can be put back (`docs/DATA-SAFETY.md`, "Deleted pages and recordings"). */
@RunWith(AndroidJUnit4::class)
class DeletedPagesTest {
    private val app: AppContainer = testContainer()

    @After
    fun tearDown() {
        app.scope.cancel()
        app.db.close()
    }

    /** A notebook with [count] pages, each with its number of strokes on it, and their ids. */
    private fun notebook(count: Int, title: String = "Physik"): Pair<String, List<String>> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        repeat(count - 1) { app.pages.addPage(doc.id) }
        val ids = app.pages.getPages(doc.id).map { it.id }
        ids.forEachIndexed { index, id -> repeat(index + 1) { write(doc.id, id, 100f + 40 * it) } }
        doc.id to ids
    }

    private fun write(docId: String, pageId: String, y: Float) {
        RealInk.fill(app, docId, pageId) { RealInk.scribble(it, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, y) }
        closed()
    }

    private fun closed() = runBlocking { withTimeout(10_000) { app.pageStore.awaitClosed() } }

    private fun strokes(docId: String, pageId: String): Int = runBlocking {
        app.pageStore.withPage(docId, pageId) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) }.also { app.pageStore.awaitClosed() }
    }

    private fun ids(docId: String) = runBlocking { app.pages.getPages(docId).map { it.id } }

    /** Sets back the date of a deletion. */
    private fun deletedDaysAgo(pageId: String, days: Long) {
        val item = trash().first { it.id == pageId }
        TrashFolder.write(item.folder!!, item.record.copy(deletedAt = item.deletedAt - days * 86_400_000L), TrashFolder.readSearch(item.folder!!))
    }

    private fun assertDense(docId: String) = runBlocking {
        val pages = app.pages.getPages(docId)
        assertEquals(pages.indices.toList(), pages.map { it.position })
        assertEquals(pages.size, app.library.getDocument(docId)!!.pageCount)
    }

    private fun trash(): List<TrashItem> = runBlocking { app.trash.refresh(); app.trash.items.value }

    private fun bytesOf(docId: String, pageId: String) = app.files.pageFiles(docId, pageId).associate { it.name to it.readBytes() }

    /** The process dies at [step]; what a new one finds is brought in order. */
    private fun dieAt(step: TrashStep, work: suspend () -> Unit) = runBlocking {
        app.trash.fault = { if (it == step) throw PowerCut() }
        try {
            work()
            fail("nothing happened at $step")
        } catch (e: PowerCut) {
            // as intended
        } finally {
            app.trash.fault = null
        }
    }

    private class PowerCut : Error()

    // ---------------------------------------------------------------- the list

    @Test
    fun aListThatWasReadEarlierNeverComesLast() = runBlocking {
        val (docId, ids) = notebook(3)
        app.pages.deletePages(docId, listOf(ids[1]))

        // Somebody reads the trash and gets to say what is in it only after the next page was deleted.
        val held = LinkedBlockingQueue<Runnable>()
        val slow = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = held.put(block)
        }
        var reader: Job
        do { // again when the list was there before the reader had to wait for it
            reader = launch(slow) { app.trash.refresh() }
            withContext(Dispatchers.IO) { held.take() }.run()
        } while (reader.isCompleted)
        val list = withContext(Dispatchers.IO) { held.take() }
        val deletion = async(Dispatchers.Default) { app.pages.deletePages(docId, listOf(ids[2])) }
        withTimeoutOrNull(1_000) { deletion.join() }
        list.run()
        withContext(Dispatchers.IO) { while (!reader.isCompleted) held.poll(10, TimeUnit.MILLISECONDS)?.run() }

        withTimeout(10_000) { assertEquals(listOf(ids[2]), deletion.await().items.map { it.id }) }
        assertEquals(setOf(ids[1], ids[2]), app.trash.items.value.map { it.id }.toSet())
    }

    // ---------------------------------------------------------------- right after deleting

    @Test
    fun undoBringsEverythingBackExactlyWhereItWas() = runBlocking {
        val (docId, ids) = notebook(5)
        app.pages.setBookmarked(ids[2], true)
        val search = app.db.searchDao()
        search.insert(docId, ids[2], SearchKind.PDF, "Impulserhaltung", """[{"s":"Impulserhaltung","l":1,"t":2,"r":3,"b":4}]""")
        search.insert(docId, ids[2], SearchKind.HANDWRITING, "Stoss", null)
        search.upsertIndexState(PageIndexStateEntity(ids[2], docId, app.pages.getPage(ids[2])!!.modifiedAt, "de"))
        app.db.recordingDao().upsert(RecordingEntity("rec", docId, ids[2], "Stunde", "rec.m4a", 1, 2))
        val before = app.pages.getPages(docId)
        val files = ids.associateWith { bytesOf(docId, it) }
        val texts = app.db.safetyDao().getSearchText(ids[2])

        val deletion = app.pages.deletePages(docId, listOf(ids[1], ids[2]))
        assertEquals(listOf(ids[0], ids[3], ids[4]), ids(docId))
        assertDense(docId)
        assertTrue("not in the notebook any more", app.files.pageFiles(docId, ids[2]).isEmpty())
        assertTrue(app.search.search("Impulserhaltung").isEmpty())

        app.pages.undoTransfer(PageTransfer.ofDeletion(deletion))
        assertEquals("rows as before, bookmark and all", before, app.pages.getPages(docId))
        assertDense(docId)
        for (id in ids) {
            val now = bytesOf(docId, id)
            assertEquals(files.getValue(id).keys, now.keys)
            files.getValue(id).forEach { (name, bytes) -> assertArrayEquals(name, bytes, now.getValue(name)) }
        }
        assertEquals(texts.toSet(), app.db.safetyDao().getSearchText(ids[2]).toSet())
        assertEquals("de", search.getIndexState(ids[2])!!.language)
        assertEquals(ids[2], app.db.recordingDao().get("rec")!!.pageId)
        assertTrue(app.search.search("Impulserhaltung").isNotEmpty())
        assertTrue(trash().isEmpty())
        assertFalse(app.files.trashDir(docId).exists())
        assertEquals(3, strokes(docId, ids[2]))
    }

    @Test
    fun inkThatIsNotSavedYetGoesAlongAndAPageThatIsOpenGoesOnAfterwards() = runBlocking {
        val (docId, ids) = notebook(2)
        val page = app.pageStore.acquire(docId, ids[0])
        try {
            RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 400f)
            app.pageStore.markChanged(page, 60_000)
            val deletion = app.pages.deletePages(docId, listOf(ids[0]))
            assertEquals(2, strokesIn(deletion.items.single().pageFiles.first()))
            // Another window still shows the page, and a stroke ends after the deletion.
            RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 440f)
            app.pages.restorePages(deletion)
            assertTrue(app.pageStore.flush(ids[0]))
            assertEquals("nothing of it is lost", 3, strokesIn(app.files.pageFile(docId, ids[0])))
        } finally {
            app.pageStore.release(page)
        }
        closed()
    }

    /** Nothing lies in the trash of a page with nothing on it; but somebody writes on it in this moment, in a second window. */
    @Test
    fun aPageThatWasEmptyAMomentAgoGoesWithItsInk() = runBlocking {
        val (docId, _) = notebook(1)
        val id = app.pages.addPage(docId).id
        val page = app.pageStore.acquire(docId, id)
        try {
            app.trash.fault = {
                if (it == TrashStep.DESCRIBED) {
                    RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 400f)
                    app.pageStore.markChanged(page, 60_000)
                }
            }
            val deletion = app.pages.deletePages(docId, listOf(id))
            app.trash.fault = null
            assertTrue(id !in ids(docId))
            assertEquals("it is in the trash", 1, strokesIn(trash().single().pageFiles.first()))
            app.pages.restorePages(deletion)
            assertEquals(1, strokesIn(app.files.pageFile(docId, id)))
        } finally {
            app.pageStore.release(page)
        }
        closed()
    }

    private fun strokesIn(file: File): Int {
        val copy = File(app.context.cacheDir, "look-${System.nanoTime()}.bnp").also { file.copyTo(it) }
        val handle = NativeEngine.pageOpen(copy.path)
        try {
            return NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE)
        } finally {
            NativeEngine.pageClose(handle)
            copy.delete()
        }
    }

    @Test
    fun whenAllPagesGoTheBlankOneInTheirPlaceGoesAgainUnlessItWasUsed() = runBlocking {
        val (docId, ids) = notebook(2)
        val spec = PageSpec(595f, 842f, PaperTemplate.DOTTED, 0xFFFFFFFF.toInt())
        val deletion = app.pages.deletePages(docId, ids, leaveOne = spec)
        val blank = app.pages.getPages(docId).single()
        assertEquals(PaperTemplate.DOTTED, blank.template)
        val held = app.pageStore.acquire(docId, blank.id) // the editor shows it
        app.pages.restorePages(deletion)
        assertEquals(ids, ids(docId))
        app.pageStore.release(held)

        val again = app.pages.deletePages(docId, ids, leaveOne = spec)
        val used = ids(docId).single()
        write(docId, used, 100f)
        app.pages.restorePages(again)
        assertEquals("somebody wrote on it", (ids + used).toSet(), ids(docId).toSet())
        assertEquals(ids, ids(docId).filter { it != used })
    }

    @Test
    fun anEmptyPageDoesNotLitterTheTrashButComesBackToo() = runBlocking {
        val (docId, _) = notebook(1)
        val empty = app.pages.addPage(docId)
        // Opened and saved with nothing on it.
        val untouched = app.pages.addPage(docId)
        RealInk.fill(app, docId, untouched.id) {
            RealInk.scribble(it, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 100f)
            assertTrue(NativeEngine.undo(it, FloatArray(4)))
        }
        closed()
        val dot = app.pages.addPage(docId)
        write(docId, dot.id, 100f)
        val before = app.pages.getPages(docId)

        val deletion = app.pages.deletePages(docId, listOf(empty.id, untouched.id))
        assertTrue(trash().isEmpty())
        app.pages.restorePages(deletion)
        app.pages.restorePages(deletion) // tapped twice
        assertEquals(before, app.pages.getPages(docId))
        // What is not empty is in the trash however little it is.
        app.pages.deletePages(docId, listOf(dot.id))
        assertEquals(dot.id, trash().single().id)
    }

    /** Cleared, saved, deleted: the page looks empty, but what was on it can still be brought back. */
    @Test
    fun aPageThatWasClearedBeforeIsNotAnEmptyPage() = runBlocking {
        val (docId, ids) = notebook(2)
        repeat(4) { write(docId, ids[1], 300f + 40 * it) }
        RealInk.fill(app, docId, ids[1]) {
            assertEquals(6, NativeEngine.selectAll(it, NativeEngine.KIND_ALL, FloatArray(4)))
            assertTrue(NativeEngine.selectionDelete(it, FloatArray(4)))
        }
        closed()
        app.pages.deletePages(docId, listOf(ids[1]))
        app.trash.restore(trash().filter { it.id == ids[1] })
        val state = app.pageHistory.of(docId, ids[1]).first()
        assertTrue(app.pageHistory.restore(state) is StateRestored.Done)
        assertEquals(6, strokes(docId, ids[1]))
    }

    @Test
    fun aDamagedPageIsKeptWithAllItsFiles() = runBlocking {
        val (docId, ids) = notebook(2)
        val file = app.files.pageFile(docId, ids[0])
        file.writeBytes("not a page".toByteArray())
        File(file.path + ".damaged-1700000000000").writeBytes(byteArrayOf(1, 2, 3))
        val before = bytesOf(docId, ids[0])
        val deletion = app.pages.deletePages(docId, listOf(ids[0]))
        assertTrue(app.files.pageFiles(docId, ids[0]).isEmpty())
        assertEquals(1, trash().size)
        app.pages.restorePages(deletion)
        val after = bytesOf(docId, ids[0])
        assertEquals(before.keys, after.keys)
        before.forEach { (name, bytes) -> assertArrayEquals(bytes, after.getValue(name)) }
    }

    // ---------------------------------------------------------------- later

    @Test
    fun aPageFindsItsPlaceAmongTheOnesThatAreLeft() = runBlocking {
        val (docId, ids) = notebook(6)
        // one after the other, first to last
        for (id in listOf(ids[0], ids[1], ids[4])) app.pages.deletePages(docId, listOf(id))
        app.pages.movePage(docId, 0, 2) // 2 3 5 -> 3 5 2
        assertEquals(listOf(ids[3], ids[5], ids[2]), ids(docId))
        app.trash.restore(trash().filter { it.id == ids[4] })
        assertEquals("behind the page it followed", listOf(ids[3], ids[4], ids[5], ids[2]), ids(docId))
        app.trash.restore(trash().filter { it.id == ids[1] })
        app.trash.restore(trash().filter { it.id == ids[0] })
        assertEquals(listOf(ids[3], ids[4], ids[5], ids[0], ids[1], ids[2]), ids(docId))
        assertDense(docId)
        assertTrue(trash().isEmpty())
    }

    @Test
    fun aPageTakesItsNotebookOutOfTheTrash() = runBlocking {
        val (docId, ids) = notebook(2)
        app.pages.deletePages(docId, listOf(ids[1]))
        app.library.trashDocuments(listOf(docId))
        app.trash.restore(trash())
        assertNull(app.library.getDocument(docId)!!.trashedAt)
        assertEquals(ids, ids(docId))
    }

    @Test
    fun aPageOutlivesItsNotebookWithItsImages() = runBlocking {
        val (docId, ids) = notebook(2, "Bio")
        val folder = app.library.createFolder("Schule")
        app.library.moveDocuments(listOf(docId), folder.id)
        val image = app.files.assetFile(docId, "bild.png").apply { writeBytes(ByteArray(500) { it.toByte() }) }.readBytes()
        app.files.assetFile(docId, "anderes.png").writeBytes(ByteArray(9))
        app.files.assetFile(docId, "blatt.pdf").writeBytes(ByteArray(70) { 7 })
        RealInk.fill(app, docId, ids[1]) {
            NativeEngine.elementAdd(it, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 10f, 10f), 100f, 80f, ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload("bild.png")), 1)
        }
        val pdf = app.pages.addPage(docId, pdf = PdfBackground("blatt.pdf", 3))
        app.pages.deletePages(docId, listOf(ids[1], pdf.id))
        app.library.trashDocuments(listOf(docId))
        app.library.deleteTrashedDocuments(listOf(docId))
        app.library.deleteFolder(folder.id)
        assertNull(app.library.getDocument(docId))
        assertFalse("nothing of the notebook is left", app.files.peekDocDir(docId).exists())
        assertArrayEquals("an image of a page in the trash can still be shown", image, app.files.assetFile(docId, "bild.png").readBytes())
        assertFalse("what no page needs is gone", app.files.assetFile(docId, "anderes.png").exists())
        assertFalse(app.files.peekDocDir(docId).exists())

        app.trash.restore(trash().filter { it.id == pdf.id })
        val doc = app.library.getDocument(docId)!!
        assertEquals("Bio", doc.title)
        assertNull("its folder is gone", doc.folderId)
        assertTrue(app.search.search("Bio").isNotEmpty())
        assertEquals(3, app.pages.getPages(docId).single().pdfPageIndex)
        assertTrue(File(app.files.peekDocDir(docId), "assets/blatt.pdf").isFile)
        app.trash.restore(trash())
        assertEquals(listOf(ids[1], pdf.id), ids(docId))
        assertArrayEquals(image, File(app.files.peekDocDir(docId), "assets/bild.png").readBytes())
        assertEquals(2, strokes(docId, ids[1]))
        assertFalse(app.files.trashDir(docId).exists())
        assertDense(docId)
    }

    @Test
    fun anOlderCopyOfThePageInTheNotebookIsNotReplaced() = runBlocking {
        val (docId, ids) = notebook(1)
        val old = app.pages.getPage(ids[0])!!
        val oldInk = app.files.pageFile(docId, ids[0]).readBytes()
        write(docId, ids[0], 300f)
        app.pages.deletePages(docId, ids)
        // A backup from before is restored: the page is there again as it was then.
        app.db.pageDao().insert(listOf(old))
        app.files.pageFile(docId, ids[0]).writeBytes(oldInk)
        app.trash.settle()
        assertEquals("both are kept", 1, trash().size)
        app.trash.restore(trash())
        val now = ids(docId)
        assertEquals(2, now.size)
        assertEquals(setOf(1, 2), now.map { strokes(docId, it) }.toSet())
        assertDense(docId)
    }

    @Test
    fun theTrashIsEmptiedByTimeAndByHand() = runBlocking {
        val (docId, ids) = notebook(3)
        app.pages.deletePages(docId, listOf(ids[0]))
        app.pages.deletePages(docId, listOf(ids[1]))
        val month = 30 * 86_400_000L
        app.usedFor(days = 40)
        val now = System.currentTimeMillis()
        app.trash.expire(now - month, month)
        assertEquals("nothing is old enough", 2, trash().size)
        // The date jumps to next year: by the date everything would be overdue.
        app.trash.expire(now + 335 * 86_400_000L, month)
        assertEquals("the trash does not believe that", 2, trash().size)
        // A page that has really been here for a month.
        deletedDaysAgo(ids[0], 31)
        app.trash.expire(now - month, month)
        assertEquals(listOf(ids[1]), trash().map { it.id })
        app.library.emptyTrash()
        assertTrue(trash().isEmpty())
        assertFalse(app.files.trashDir(docId).exists())
        assertEquals("the notebook is as it was", listOf(ids[2]), ids(docId))
    }

    @Test
    fun aCopyThatIsTakenBackGoesIntoTheTrash() = runBlocking {
        val (source, ids) = notebook(1)
        val (target, _) = notebook(1, "Ziel")
        val copy = app.pages.transferPages(source, ids, target, move = false)
        write(target, copy.pageIds.single(), 500f)
        app.pages.undoTransfer(copy)
        assertEquals(1, ids(target).size)
        assertEquals("what was written on it is not lost", copy.pageIds.single(), trash().single().id)
        assertEquals("Ziel", trash().single().record.document.title)
    }

    // ---------------------------------------------------------------- recordings

    @Test
    fun aRecordingGoesIntoTheTrashAndComesBack() = runBlocking {
        val (docId, ids) = notebook(1)
        val rec = RecordingEntity("rec", docId, ids[0], "Stunde 4", "rec.m4a", 1000, 2000, 5)
        app.db.recordingDao().upsert(rec)
        app.files.audioFile(docId, "rec.m4a").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        app.trash.deleteRecording("rec")
        assertNull(app.db.recordingDao().get("rec"))
        assertFalse(app.files.audioFile(docId, "rec.m4a").exists())
        assertEquals("Stunde 4", trash().single().recording!!.title)

        app.library.trashDocuments(listOf(docId))
        app.library.deleteTrashedDocuments(listOf(docId))
        app.trash.restore(trash())
        assertEquals(rec, app.db.recordingDao().get("rec"))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), app.files.audioFile(docId, "rec.m4a").readBytes())
        assertEquals("the notebook can be opened", 1, ids(docId).size)
        assertDense(docId)
        assertTrue(trash().isEmpty())
    }

    // ---------------------------------------------------------------- power cuts

    @Test
    fun aDeletionCutShortNeverLosesThePage() = runBlocking {
        for (step in listOf(TrashStep.DESCRIBED, TrashStep.ROWS_GONE)) {
            val (docId, ids) = notebook(2)
            val files = bytesOf(docId, ids[1])
            dieAt(step) { app.pages.deletePages(docId, listOf(ids[1])) }
            assertEquals("$step: the files are still where they were", files.keys, bytesOf(docId, ids[1]).keys)
            app.trash.settle()
            if (step == TrashStep.DESCRIBED) {
                assertEquals("$step: nothing happened", ids, ids(docId))
                assertTrue(trash().isEmpty())
            } else {
                assertEquals("$step: the deletion is brought to its end", listOf(ids[0]), ids(docId))
                assertTrue(app.files.pageFiles(docId, ids[1]).isEmpty())
                app.trash.restore(trash())
            }
            assertEquals(ids, ids(docId))
            bytesOf(docId, ids[1]).forEach { (name, bytes) -> assertArrayEquals("$step $name", files.getValue(name), bytes) }
            assertEquals(2, strokes(docId, ids[1]))
        }
    }

    @Test
    fun aRestoreCutShortNeverLosesThePage() = runBlocking {
        for (step in listOf(TrashStep.FILES_BACK, TrashStep.ROWS_BACK)) {
            val (docId, ids) = notebook(2)
            app.pages.deletePages(docId, listOf(ids[1]))
            dieAt(step) { app.trash.restore(trash()) }
            app.trash.settle()
            if (step == TrashStep.FILES_BACK) {
                assertEquals("$step: it is in the trash as before", ids[1], trash().single().id)
                assertTrue(app.files.pageFiles(docId, ids[1]).isEmpty())
                app.trash.restore(trash())
            }
            assertTrue(trash().isEmpty())
            assertEquals(ids, ids(docId))
            assertEquals(2, strokes(docId, ids[1]))
        }
    }

    @Test
    fun aDeletionTheStorageLostBringsTheInkBack() = runBlocking {
        val (docId, ids) = notebook(2)
        val row = app.pages.getPage(ids[1])!!
        app.pages.deletePages(docId, listOf(ids[1]))
        // The files were moved, but the row is back (storage that lies about what is written).
        app.db.pageDao().insert(listOf<PageEntity>(row))
        app.trash.settle()
        assertEquals(2, strokes(docId, ids[1]))
        assertTrue(trash().isEmpty())
    }

    @Test
    fun aPageThatCannotBeDescribedStays() = runBlocking {
        val (docId, ids) = notebook(2)
        // No folder can be made where the trash belongs.
        app.files.trashRoot.deleteRecursively()
        app.files.trashRoot.writeText("in the way")
        val deletion = app.pages.deletePages(docId, listOf(ids[1]))
        assertEquals(listOf(ids[1]), deletion.kept)
        assertTrue(deletion.items.isEmpty())
        assertEquals(ids, ids(docId))
        assertEquals(2, strokes(docId, ids[1]))
        // The page goes on as if nothing had happened.
        write(docId, ids[1], 500f)
        assertEquals(3, strokes(docId, ids[1]))
        app.files.trashRoot.delete()
        assertNotNull(app.pages.getPage(ids[1]))
    }
}
