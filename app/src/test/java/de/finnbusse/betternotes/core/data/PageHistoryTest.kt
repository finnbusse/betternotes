package de.finnbusse.betternotes.core.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** A page goes back to an earlier state, and from there back again (`docs/DATA-SAFETY.md`, "Earlier states of a page"). */
@RunWith(AndroidJUnit4::class)
class PageHistoryTest {
    private val app: AppContainer = testContainer()
    private lateinit var docId: String
    private lateinit var pageId: String

    /** A page with 3 strokes written an hour ago, and 2 more written now. */
    @Before
    fun setUp() = runBlocking {
        docId = app.library.createDocument(DocumentType.NOTEBOOK, "Chemie").id
        pageId = app.pages.getFirstPage(docId)!!.id
        write(3)
        anHourPasses()
        write(2)
    }

    @After
    fun tearDown() {
        app.scope.cancel()
        app.db.close()
    }

    private fun write(count: Int, doc: String = docId, page: String = pageId) {
        RealInk.fill(app, doc, page) { handle ->
            val there = NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE)
            repeat(count) { RealInk.scribble(handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 60f + 30f * (there + it)) }
        }
        closed()
    }

    private fun closed() = runBlocking { withTimeout(10_000) { app.pageStore.awaitClosed() } }

    private fun anHourPasses(doc: String = docId, page: String = pageId) {
        files(doc, page).forEach { it.setLastModified(it.lastModified() - 3_600_000) }
    }

    private fun files(doc: String = docId, page: String = pageId) = app.files.pageFiles(doc, page)

    private fun strokes(doc: String = docId, page: String = pageId): Int = runBlocking {
        app.pageStore.withPage(doc, page) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) }.also { app.pageStore.awaitClosed() }
    }

    @Test
    fun thePageGoesBackAndForth() = runBlocking {
        val version = app.pages.getPage(pageId)!!.thumbVersion
        val present = app.files.pageFile(docId, pageId).readBytes()
        val state = app.pageHistory.of(docId, pageId).single()

        val done = app.pageHistory.restore(state) as StateRestored.Done
        closed()
        assertEquals(3, strokes())
        assertTrue("thumbnail and search follow", app.pages.getPage(pageId)!!.thumbVersion > version)
        assertArrayEquals("what was there is a state itself", present, done.before!!.file.readBytes())
        assertEquals(listOf(done.before!!.savedAt), app.pageHistory.of(docId, pageId).map { it.savedAt })

        app.pages.undoTransfer(PageTransfer.ofState(done.before!!))
        closed()
        assertEquals(5, strokes())
        assertEquals("the other one is still there", 1, app.pageHistory.of(docId, pageId).size)
    }

    @Test
    fun forAnOpenPageItIsOneStepThatUndoTakesBack() = runBlocking {
        val state = app.pageHistory.of(docId, pageId).single()
        val open = app.pageStore.acquire(docId, pageId)
        // Written a moment ago, not saved yet: part of the present state.
        RealInk.scribble(open.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 400f)
        app.pageStore.markChanged(open)
        val done = app.pageHistory.restore(state) as StateRestored.Done
        assertEquals(3, NativeEngine.pageElementCount(open.handle, NativeEngine.KIND_STROKE))
        assertTrue(NativeEngine.undo(open.handle, FloatArray(4)))
        assertEquals("with the last stroke", 6, NativeEngine.pageElementCount(open.handle, NativeEngine.KIND_STROKE))
        app.pageStore.markChanged(open)
        app.pageStore.release(open)
        closed()
        assertEquals(6, strokes())
        assertNotNull(done.before)
    }

    @Test
    fun aDamagedPageComesBackFromAnEarlierState() = runBlocking {
        val garbage = ByteArray(400) { 9 }
        files().forEach { it.writeBytes(garbage) }
        val state = app.pageHistory.of(docId, pageId).first()
        val done = app.pageHistory.restore(state) as StateRestored.Done
        closed()
        assertNull("there was nothing readable to keep", done.before)
        assertEquals(3, strokes())
        app.pageStore.withPage(docId, pageId) { assertEquals(PageHealth.OK, it.health) }
        assertTrue(
            "the unreadable file is set aside",
            app.files.pageFile(docId, pageId).parentFile!!.listFiles()!!.any { it.name != "$pageId.bnp" && it.readBytes().contentEquals(garbage) },
        )
    }

    @Test
    fun withoutRoomForThePresentNothingChanges() = runBlocking {
        val state = app.pageHistory.of(docId, pageId).single()
        val dir = app.files.earlierDir(docId, pageId)
        val aside = File(dir.parentFile, "aside")
        assertTrue(dir.renameTo(aside))
        dir.writeText("no room")
        assertEquals(StateRestored.NoRoom, app.pageHistory.restore(state.copy(file = File(aside, state.file.name))))
        closed()
        assertEquals(5, strokes())
    }

    @Test
    fun aStateThatIsGoneOrDamagedChangesNothing() = runBlocking {
        val state = app.pageHistory.of(docId, pageId).single()
        state.file.writeBytes(state.file.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        assertEquals(StateRestored.Failed, app.pageHistory.restore(state))
        state.file.delete()
        assertEquals(StateRestored.Failed, app.pageHistory.restore(state))
        closed()
        assertEquals(5, strokes())
    }

    // ---------------------------------------------------------------- pages that move

    private fun picture(doc: String, page: String, name: String) {
        app.files.assetFile(doc, name).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(64) { 3 })
        RealInk.fill(app, doc, page) { handle ->
            val payload = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = name))
            NativeEngine.elementAdd(handle, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 50f, 50f), 100f, 100f, payload, 1)
        }
        closed()
    }

    @Test
    fun aPageTakesItsStatesAndTheirPicturesAlong() = runBlocking {
        picture(docId, pageId, "photo.jpg")
        anHourPasses()
        // The picture goes; only the earlier state still shows it.
        RealInk.fill(app, docId, pageId) { handle ->
            NativeEngine.selectAll(handle, NativeEngine.KIND_IMAGE, FloatArray(4))
            assertTrue(NativeEngine.selectionDelete(handle, FloatArray(4)))
        }
        closed()
        val before = app.pageHistory.of(docId, pageId).map { it.savedAt }
        assertEquals(2, before.size)
        val other = app.library.createDocument(DocumentType.NOTEBOOK, "Bio").id
        val moved = app.pages.transferPages(docId, listOf(pageId), other, move = true)
        val there = moved.pageIds.single()
        assertEquals(before, app.pageHistory.of(other, there).map { it.savedAt })
        assertTrue("its picture too", app.files.assetFile(other, "photo.jpg").isFile)
        assertTrue(app.pageHistory.of(docId, pageId).isEmpty())

        app.pages.undoTransfer(moved)
        val back = app.pages.getPages(docId).single { it.id != moved.placeholderPageId }.id
        assertEquals("and back", before, app.pageHistory.of(docId, back).map { it.savedAt })
    }

    /** Whoever cleans up single images one day has to ask the earlier states and the trash first. */
    @Test
    fun aPictureStaysForAsLongAsAStateShowsIt() = runBlocking {
        picture(docId, pageId, "photo.jpg")
        anHourPasses()
        RealInk.fill(app, docId, pageId) { handle ->
            NativeEngine.selectAll(handle, NativeEngine.KIND_IMAGE, FloatArray(4))
            assertTrue(NativeEngine.selectionDelete(handle, FloatArray(4)))
        }
        closed()
        val other = app.pages.addPage(docId).id
        app.pages.deletePages(docId, listOf(pageId))
        app.trash.settle()
        app.earlierStates.tidy(setOf(other))
        app.libraryCheck.run()
        assertTrue(app.files.assetFile(docId, "photo.jpg").isFile)
        // Even when the notebook goes, as long as the page lies in the trash.
        app.library.deleteDocumentsPermanently(listOf(docId))
        app.trash.restore(app.trash.items.value)
        val state = app.pageHistory.of(docId, pageId).first()
        app.pageHistory.restore(state)
        assertEquals(1, app.pageStore.withPage(docId, pageId) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_IMAGE) })
        assertTrue(app.files.assetFile(docId, "photo.jpg").isFile)
    }

    @Test
    fun aCopyStartsWithoutAPast() = runBlocking {
        val copy = app.pages.duplicatePage(pageId)!!
        assertTrue(app.pageHistory.of(docId, copy.id).isEmpty())
        assertEquals(1, app.pageHistory.of(docId, pageId).size)
        val twin = app.library.duplicateDocument(docId, "Chemie 2")!!
        val page = app.pages.getFirstPage(twin)!!
        assertTrue(app.pageHistory.of(twin, page.id).isEmpty())
    }

    @Test
    fun aDeletedPageComesBackWithItsStates() = runBlocking {
        val other = app.pages.addPage(docId).id
        write(1, page = other)
        val before = app.pageHistory.of(docId, pageId).map { it.savedAt }
        app.pages.deletePages(docId, listOf(pageId))
        app.earlierStates.tidy(setOf(other))
        app.trash.refresh()
        app.trash.restore(app.trash.items.value)
        assertEquals(before, app.pageHistory.of(docId, pageId).map { it.savedAt })
        app.pages.deletePages(docId, listOf(pageId))
        app.trash.empty()
        assertTrue("deleted for good, with everything", !app.files.earlierDir(docId, pageId).exists())
    }
}
