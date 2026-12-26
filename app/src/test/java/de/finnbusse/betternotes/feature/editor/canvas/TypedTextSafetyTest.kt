package de.finnbusse.betternotes.feature.editor.canvas

import android.widget.EditText
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.PageTransfer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextFlow
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.editor.chrome.offerTransferUndo
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.Pagination
import de.finnbusse.betternotes.feature.editor.render.RichText
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Text that is being typed survives the end of the app (`docs/DATA-SAFETY.md`). What a new
 * process would find is looked at by opening a copy of the files as they are on the disk.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class TypedTextSafetyTest {
    private val app: AppContainer = testContainer()
    private var h: CanvasHarness? = null
    private val c get() = h!!.controller

    @After
    fun tearDown() {
        h?.close()
        app.scope.cancel()
        app.db.close()
    }

    private fun open(docId: String = newNotebook(app).id) {
        resetSettings(app)
        h = CanvasHarness(app, docId)
    }

    private fun editText(): EditText = (0 until h!!.view.childCount).map { h!!.view.getChildAt(it) }.filterIsInstance<EditText>().first()

    private fun type(text: String) {
        val et = editText()
        et.text.insert(et.selectionEnd, text)
        h!!.idle()
    }

    /** The texts of page [index] as a process finds them that starts now. */
    private fun onDisk(index: Int = 0): List<TextPayload> = c.slots[index].let { textsIn(copyOf(app, h!!.docId, it.id)) }

    private fun onPage(): List<TextPayload> =
        BoxItem.parse(NativeEngine.elementsJson(h!!.handle, NativeEngine.KIND_TEXT)).mapNotNull { it.text }

    private fun waitForDisk(what: String, condition: (List<TextPayload>) -> Boolean) = waitUntil(message = what) { condition(onDisk()) }

    // ------------------------------------------------------------------ boxes

    @Test
    fun whatIsTypedIsSafeWithinASecondWithoutTouchingThePage() {
        open()
        c.insertText(TextPayload(text = "Photo"), Offset(400f, 400f))
        h!!.idle()
        type("synthese")
        val revision = NativeEngine.pageRevision(h!!.handle)
        h!!.advance(750)
        waitForDisk("the typed text") { texts -> texts.map { it.text } == listOf("Photosynthese") }
        assertEquals("the page itself has not changed", listOf("Photo"), onPage().map { it.text })
        assertEquals(revision, NativeEngine.pageRevision(h!!.handle))
        assertTrue("the box is still open", c.textEditor.isEditing)

        // somebody who types without a pause is no worse off
        repeat(20) {
            type("x")
            h!!.advance(100)
        }
        waitForDisk("while typing") { texts -> texts.single().text.count { it == 'x' } >= 12 }

        c.finishTextEditing()
        h!!.idle()
        waitForDisk("the finished text") { texts -> texts.single().text == "Photosynthese" + "x".repeat(20) }
        // one undo step, as before: the whole box
        c.undo()
        h!!.idle()
        assertTrue(onPage().isEmpty())
        waitForDisk("undone") { it.isEmpty() }
    }

    @Test
    fun aFinishedBoxLooksTheSameWhetherItWasFinishedOrTheAppEnded() {
        open()
        c.insertText(TextPayload(text = ""), Offset(400f, 400f))
        h!!.idle()
        type("Eine Zeile\nnoch eine\nund die dritte")
        h!!.advance(750)
        waitForDisk("typed") { it.size == 1 }
        val died = boxesIn(copyOf(app, h!!.docId, h!!.slot().id)).single().element
        c.finishTextEditing()
        h!!.idle()
        val finished = BoxItem.parse(NativeEngine.elementsJson(h!!.handle, NativeEngine.KIND_TEXT)).single().element
        assertEquals(finished.payload, died.payload)
        assertEquals(finished.w, died.w, 0.01f)
        assertEquals("tall enough for its lines", finished.h, died.h, 0.6f)
    }

    @Test
    fun anEmptyBoxNobodyTypedIntoLeavesNothingBehind() {
        open()
        c.insertText(TextPayload(text = ""), Offset(400f, 400f))
        h!!.idle()
        h!!.advance(3_000)
        runBlocking { app.pageStore.flushAll() }
        assertTrue(c.textEditor.isEditing)
        assertEquals(emptyList<String>(), onDisk().map { it.text })
        type("a")
        h!!.advance(750)
        waitForDisk("typed") { texts -> texts.map { it.text } == listOf("a") }
        editText().text.clear()
        h!!.advance(750)
        waitForDisk("emptied again") { it.isEmpty() }
    }

    @Test
    fun goingBackToTheOldTextLeavesNoTraceOfWhatWasTyped() {
        open()
        c.insertText(TextPayload(text = "alt"), Offset(400f, 400f))
        h!!.idle()
        c.finishTextEditing()
        h!!.idle()
        c.refreshBoxes(c.slots[0], force = true)
        val box = c.slots[0].boxes.single()
        c.textEditor.edit(c.slots[0], box.id, 3)
        h!!.idle()
        type(" und neu")
        h!!.advance(750)
        waitForDisk("typed") { texts -> texts.map { it.text } == listOf("alt und neu") }
        editText().setText("alt")
        h!!.idle()
        c.finishTextEditing()
        h!!.idle()
        waitForDisk("the old text") { texts -> texts.map { it.text } == listOf("alt") }
        assertFalse(c.textEditor.isEditing)
    }

    // ------------------------------------------------------------------ and what happens to the page meanwhile

    /** Offers to take [transfer] back as the editor does, types into a box on page [index] while the offer stands, and takes it. */
    private fun typeAndTakeBack(transfer: PageTransfer, index: Int = 0) {
        val snackbar = SnackbarHostState()
        val offer = CoroutineScope(Dispatchers.Main).launch { offerTransferUndo(snackbar, app.pages, transfer, "Moved", "Undo", "failed") }
        waitUntil(message = "the offer") { snackbar.currentSnackbarData != null }
        c.insertText(TextPayload(text = ""), Offset(h!!.sx(200f, index), h!!.sy(200f, index)))
        h!!.idle()
        assertEquals(c.slots[index].id, c.textEditor.editingSlot?.id)
        type("Merksatz")
        snackbar.currentSnackbarData!!.performAction()
        waitUntil(message = "taken back") { offer.isCompleted }
        assertNull("it worked", snackbar.currentSnackbarData)
        assertFalse(c.textEditor.isEditing)
    }

    @Test
    fun aPageThatGoesHomeTakesAlongWhatIsBeingTypedOnIt() {
        val physics = newNotebook(app).id
        val maths = newNotebook(app).id
        val transfer = runBlocking {
            app.pages.addPage(physics, 1, PageSpec(595f, 842f, PaperTemplate.BLANK, 0xFFFFFFFF.toInt()))
            app.pages.transferPages(physics, listOf(app.pages.getPages(physics)[0].id), maths, move = true)
        }
        open(maths)
        c.scrollToPage(1, animate = false)
        waitUntil(message = "the moved page") { h!!.idle(); c.slots.size == 2 && c.slots[1].engine != null }
        typeAndTakeBack(transfer, index = 1)
        val home = runBlocking { app.pages.getPages(physics) }
        assertEquals(2, home.size)
        assertEquals(listOf("Merksatz"), textsIn(copyOf(app, physics, home[0].id)).map { it.text })
    }

    @Test
    fun whatIsBeingTypedOnAnEarlierStateIsKeptWithIt() {
        open()
        val page = h!!.slot().id
        c.insertText(TextPayload(text = "alt"), Offset(400f, 400f))
        h!!.idle()
        c.finishTextEditing()
        runBlocking { app.pageStore.flushAll() }
        val before = app.earlierStates.keepPresent(h!!.docId, page)!!
        typeAndTakeBack(PageTransfer.ofState(before))
        assertEquals(listOf("alt"), onPage().map { it.text })
        val kept = runBlocking { app.pageHistory.of(h!!.docId, page) }.first()
        assertEquals(setOf("alt", "Merksatz"), textsIn(kept.file).map { it.text }.toSet())
    }

    // ------------------------------------------------------------------ page text

    /**
     * Lines of page text move from page to page while somebody types, and every page has a file and
     * a log of its own. Ends the app after every single write and looks for every word.
     */
    @Test
    fun noWordIsMissingWhileLinesMoveBetweenPages() {
        val disk = RecordedDisk()
        replacePageStore(disk)
        val doc = newNotebook(app, template = PaperTemplate.RULED)
        val words = storyOverThreePages(doc.id)
        open(doc.id)
        waitUntil(message = "pages") { c.slots.size == 3 }
        c.refreshBoxes(c.slots[0], force = true)
        val frame = c.slots[0].boxes.first { it.text?.flow != null }
        c.textEditor.edit(c.slots[0], frame.id, 0)
        h!!.idle()

        disk.after = { copies(doc.id) }
        // pushes lines from the first page to the second and from there to the third
        repeat(6) {
            type("neu ".repeat(40))
            settled()
        }
        val pushed = disk.seen.size
        // and pulls them back
        val et = editText()
        val end = et.text.lastIndexOf("neu ") + 4
        et.text.delete(0, end)
        h!!.advance(3_000)
        settled()
        c.finishTextEditing()
        settled()
        val pulled = disk.seen.size
        // all of it at once back and forth
        repeat(2) {
            c.undo()
            settled()
            c.redo()
            settled()
        }
        runBlocking { app.pageStore.flushAll() }
        disk.after = null

        assertTrue("$pushed writes while pushing", pushed > 6)
        assertTrue("$pulled writes in all while typing", pulled > pushed + 3)
        assertTrue("${disk.seen.size} writes in all", disk.seen.size > pulled + 3)
        for ((i, copy) in disk.seen.withIndex()) {
            val found = copy.flatMap { page -> textsIn(page) }.flatMap { it.text.split(' ', '\n') }.toHashSet()
            assertEquals("missing after write $i of ${disk.seen.size}", emptyList<String>(), words.filter { it !in found })
        }
        // nothing twice in the end
        val story = Pagination.joinAll(c.slots.indices.flatMap { onDisk(it) }).text
        assertEquals(words, story.split(' ', '\n').filter { it.isNotEmpty() })
    }

    @Test
    fun ofTwoPagesFirstTheOneThatGotLines() {
        fun page(from: Int, to: Int) = (from until to).joinToString("\n") { "Zeile $it mit ein paar Worten" }
        // pushed on, page by page
        assertEquals(listOf(2, 1, 0), PageText.safeOrder(listOf(page(0, 12), page(12, 20), page(20, 24)), listOf(page(0, 10), page(10, 18), page(18, 24))))
        // pulled back
        assertEquals(listOf(0, 1, 2), PageText.safeOrder(listOf(page(0, 8), page(8, 18), page(18, 24)), listOf(page(0, 10), page(10, 20), page(20, 24))))
        // the last page gave everything it had
        assertEquals(listOf(0, 1), PageText.safeOrder(listOf(page(0, 8), page(8, 9)), listOf(page(0, 9), "")))
        // onto a page that was empty
        assertEquals(listOf(1, 0), PageText.safeOrder(listOf(page(0, 12), ""), listOf(page(0, 10), page(10, 12))))
        // more than a page: what the second page had is on the third
        assertEquals(listOf(2, 1, 0), PageText.safeOrder(listOf(page(0, 24), page(24, 26), ""), listOf(page(0, 10), page(10, 20), page(20, 26))))
        // undone: the first page loses what was typed there and gets its lines back, the second one gets back what was deleted there
        assertEquals(
            listOf(0, 1),
            PageText.safeOrder(listOf("neu\n" + page(0, 9), page(9, 14)), listOf(page(0, 10), page(10, 20))),
        )
    }

    private fun settled() {
        waitUntil(message = "flow settled") { h!!.idle(); !c.pageText.busy && c.pages.value.none { p -> c.pageText.wants(p.id) } }
        // the disk has its own time: what has moved is written before anything else does
        runBlocking { app.pageStore.awaitMoved() }
        h!!.advance(800)
        Thread.sleep(30)
    }

    /** Fills three pages; every word is there once. */
    private fun storyOverThreePages(docId: String): List<String> = runBlocking {
        repeat(2) { app.pages.addPage(docId) }
        val pages = app.pages.getPages(docId)
        val g = PageText.geometry(pages[0])
        val words = ArrayList<String>()
        val text = (0 until 9).joinToString("\n") { p -> (0 until 60).joinToString(" ") { "w${p}x$it".also(words::add) } }
        val template = TextPayload(text = text, fontSize = g.fontSize, padding = 0f, flow = TextFlow(story = "story", pitch = g.pitch, descent = g.descent))
        val slices = Pagination.paginate(template, { g.h }, { _, p -> Pagination.Lines.of(RichText.layout(RichText.toSpannable(p), p, g.w)) }).slices
        check(slices.size in 2..3) { "${slices.size} pages" }
        for ((i, page) in pages.withIndex()) {
            val slice = slices.getOrNull(i) ?: slices[0].copy(text = "", spans = emptyList(), paragraphs = emptyList(), flow = slices[0].flow!!.copy(joined = true))
            app.pageStore.withPage(docId, page.id) { ep ->
                NativeEngine.elementAdd(
                    ep.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, g.x, g.y), g.w, g.h,
                    ElementJson.encodeToString(TextPayload.serializer(), slice), 0L,
                )
                NativeEngine.pageSave(ep.handle)
            }
        }
        app.pageStore.flushAll()
        words
    }

    private fun copies(docId: String): List<File> = c.pages.value.map { copyOf(app, docId, it.id) }

    /** The real engine, one write at a time; [after] runs when a write is done and before the next one starts. */
    private class RecordedDisk : PageStore.Engine {
        @Volatile var after: (() -> List<File>)? = null
        val seen = ArrayList<List<File>>()

        private fun <T> write(block: () -> T): T = synchronized(seen) { block().also { after?.let { seen += it() } } }

        override fun open(path: String): Long = NativeEngine.pageOpen(path)
        override fun close(handle: Long) = NativeEngine.pageClose(handle)
        override fun save(handle: Long): Boolean = write { NativeEngine.pageSave(handle) }
        override fun isDirty(handle: Long): Boolean = NativeEngine.pageIsDirty(handle)
        override fun log(handle: Long, sync: Boolean) = write { NativeEngine.pageLog(handle, sync) }
        override fun draft(handle: Long, id: Long, payload: String?, height: Float) = NativeEngine.pageDraft(handle, id, payload, height)
        override fun recovery(handle: Long): Int = NativeEngine.pageRecovery(handle)
        override fun moveBegin(handle: Long) = NativeEngine.pageMoveBegin(handle)
        override fun moveEnd(handle: Long) = NativeEngine.pageMoveEnd(handle)
        override fun moveDone(handle: Long) = NativeEngine.pageMoveDone(handle)
    }

    private fun replacePageStore(engine: PageStore.Engine) {
        val store = PageStore(app.files, app.db.pageDao(), app.db.documentDao(), app.scope, engine = engine)
        AppContainer::class.java.getDeclaredField("pageStore\$delegate").apply { isAccessible = true }.set(app, lazyOf(store))
    }

    private companion object {
        /** A copy of the files of a page, as a process finds them that starts now. */
        fun copyOf(app: AppContainer, docId: String, pageId: String): File {
            val page = app.files.pageFile(docId, pageId)
            val folder = File(app.context.cacheDir, "disk-${System.nanoTime()}").apply { mkdirs() }
            page.parentFile!!.listFiles { f -> f.name.startsWith(page.name) }!!.forEach { f ->
                runCatching { f.copyTo(File(folder, f.name)) } // a temporary file may be gone already
            }
            return File(folder, page.name)
        }

        fun boxesIn(page: File): List<BoxItem> {
            if (page.parentFile!!.listFiles()!!.isEmpty()) return emptyList()
            // Opening writes; every look gets files of its own.
            val mine = File(page.parentFile!!.parentFile, "look-${System.nanoTime()}")
            page.parentFile!!.copyRecursively(mine)
            val handle = NativeEngine.pageOpen(File(mine, page.name).absolutePath)
            try {
                return BoxItem.parse(NativeEngine.elementsJson(handle, NativeEngine.KIND_TEXT))
            } finally {
                NativeEngine.pageClose(handle)
                mine.deleteRecursively()
            }
        }

        fun textsIn(page: File): List<TextPayload> = boxesIn(page).mapNotNull { it.text }
    }
}
