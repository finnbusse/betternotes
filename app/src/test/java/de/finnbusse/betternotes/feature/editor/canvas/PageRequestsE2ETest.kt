package de.finnbusse.betternotes.feature.editor.canvas

import android.widget.EditText
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.LibraryRepository
import de.finnbusse.betternotes.core.data.db.DocumentDao
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What the user asks for before the notebook or its page is there: a jump wins over the stored
 * place, and what is inserted on a page still loading comes in once, at its place, when it is open.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PageRequestsE2ETest {
    private lateinit var app: AppContainer
    private lateinit var doc: DocumentEntity
    private var h: CanvasHarness? = null
    private var gate = CountDownLatch(1)

    private val c get() = h!!.controller

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
        doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Physik", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, 0xFFFFFFFF.toInt()))
                .also { d -> repeat(11) { app.pages.addPage(d.id) } }
        }
    }

    @After
    fun tearDown() {
        gate.countDown()
        h?.close()
        app.db.close()
    }

    // ------------------------------------------------------------------ a jump wins

    /** The notebook was left on its page 3 (index 2). */
    private fun leftOnPageThree() = runBlocking {
        app.library.setViewState(doc.id, 2, ElementJson.encodeToString(ViewStateJson.serializer(), ViewStateJson(2, 297f, 400f, 1f)))
    }

    /** Closes the notebook. Its place is stored behind it: whoever writes another one waits for that. */
    private fun leave() {
        val before = app.scope.coroutineContext.job.children.toSet()
        h!!.close()
        val storing = app.scope.coroutineContext.job.children.toSet() - before
        waitUntil(message = "place stored") { storing.all { it.isCompleted } }
    }

    /** The document row arrives only when this is completed; the pages come at once. */
    private fun holdDocument(): CompletableDeferred<Unit> {
        val held = CompletableDeferred<Unit>()
        val field = LibraryRepository::class.java.getDeclaredField("documents").apply { isAccessible = true }
        val real = field.get(app.library) as DocumentDao
        field.set(app.library, object : DocumentDao by real {
            override fun observe(id: String) = real.observe(id).onStart { held.await() }
        })
        return held
    }

    private fun shown() = c.viewport.centerPage()

    @Test
    fun aJumpBeforeTheDocumentIsKnownIsNotOverwrittenByTheStoredPlace() {
        for (animate in listOf(false, true)) {
            leftOnPageThree()
            val document = holdDocument()
            h = CanvasHarness(app, doc.id, waitForPage = false)
            assertNull(c.document.value)
            c.scrollToPage(8, animate)
            if (!animate) assertEquals("at once", 8, shown())
            document.complete(Unit)
            waitUntil(message = "document") { c.document.value != null }
            repeat(30) { h!!.advance(16) }
            assertEquals("animate=$animate", 8, shown())
            assertEquals(8, c.currentPageIndex.value)
            leave()
        }
        // without a jump the stored place is shown
        leftOnPageThree()
        h = CanvasHarness(app, doc.id)
        waitUntil(message = "restored") { c.isOpened }
        assertEquals(2, shown())
    }

    @Test
    fun aJumpBeforeTheViewHasItsSizeOrTheNotebookScrollsSidewaysWins() {
        leftOnPageThree()
        runBlocking { app.library.setScrollMode(doc.id, ScrollMode.HORIZONTAL) }
        warmUpNativeGraphics()
        val controller = CanvasEditorController(app, doc.id, runBlocking { app.pages.getPages(doc.id)[1].id })
        try {
            controller.scrollToPage(8)
            waitUntil(message = "pages") { controller.slots.size == 12 && controller.document.value != null }
            controller.onSizeChanged(1280, 800)
            assertEquals(8, controller.viewport.centerPage())
        } finally {
            controller.dispose()
        }
    }

    // ------------------------------------------------------------------ inserting on a page still loading

    /** Opens the notebook and jumps to page [index], which stays loading until the gate opens. */
    private fun openAtLoadingPage(index: Int = 6) {
        h = CanvasHarness(app, doc.id)
        waitUntil(message = "restored") { c.isOpened }
        val g = gate
        c.beforeAcquire = { g.await(20, TimeUnit.SECONDS) }
        c.scrollToPage(index, animate = false)
        assertNull(h!!.slot(index).engine)
    }

    private fun arrive(index: Int = 6) {
        gate.countDown()
        waitUntil(message = "page $index") { h!!.slot(index).engine != null }
        h!!.idle()
    }

    private fun boxes(index: Int = 6) = h!!.slot(index).also { c.refreshBoxes(it, force = true) }.boxes

    private fun fields() = (0 until h!!.view.childCount).map { h!!.view.getChildAt(it) }.filterIsInstance<EditText>()

    private fun viewAt(px: Float, py: Float, index: Int = 6) = Offset(h!!.sx(px, index), h!!.sy(py, index))

    /** Copies a line of 100 pt length from the first page. */
    private fun copyALine() {
        val first = runBlocking { app.pages.getPages(doc.id)[0].id }
        RealInk.fill(app, doc.id, first) { RealInk.line(it, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 2f, 100f, 300f, 200f, 300f) }
        h = CanvasHarness(app, doc.id)
        waitUntil(message = "restored") { c.isOpened }
        c.selectAllOnCurrentPage()
        c.copySelection()
        h!!.close()
    }

    private fun strokes(index: Int) = NativeEngine.pageElementCount(h!!.slot(index).engine!!.handle, NativeEngine.KIND_STROKE)

    @Test
    fun aTextBoxOpensWhereItWasAskedForWhenThePageIsThere() {
        openAtLoadingPage()
        c.insertText(TextPayload(text = "Skizze"), viewAt(200f, 300f))
        h!!.idle()
        assertFalse("not before the page is there", c.textEditor.isEditing)
        // the view moves a little meanwhile: the box still belongs to the place on the page
        c.viewport.ty -= 40f
        c.onViewportChanged()
        arrive()
        assertTrue(c.textEditor.isEditing)
        assertEquals(1, fields().size)
        c.finishTextEditing()
        val box = boxes().single()
        assertEquals("Skizze", box.text!!.text)
        assertEquals(200f, box.m[4] + box.text!!.padding, 1f)
        assertEquals(300f, box.m[5] + box.element.h / 2f, 1f)
        // once: nothing comes a second time, and one step takes it back
        repeat(5) { h!!.idle() }
        assertEquals(1, boxes().size)
        c.undo()
        assertTrue(boxes().isEmpty())
    }

    @Test
    fun aTapWithTheTextToolTypesThere() {
        openAtLoadingPage()
        c.updateTools { it.copy(active = Tool.TEXT) }
        h!!.idle()
        for (kind in listOf(PointerKind.STYLUS, PointerKind.FINGER)) h!!.stroke(listOf(Pt(150f, 250f), Pt(150f, 250f)), kind = kind, index = 6)
        assertFalse(c.textEditor.isEditing)
        arrive()
        assertTrue(c.textEditor.isEditing)
        assertEquals("the second tap closed the empty box of the first", 1, fields().size)
        fields().single().text.append("Kraft")
        c.finishTextEditing()
        val box = boxes().single()
        assertEquals("Kraft", box.text!!.text)
        assertEquals(150f, box.m[4] + box.text!!.padding, 1.5f)
    }

    @Test
    fun whatIsPastedAndStuckArrivesOnceAndInOrder() {
        copyALine()
        openAtLoadingPage()
        c.paste(viewAt(250f, 200f))
        c.insertSticker(ImagePayload.STICKER_PREFIX + "star")
        c.selectAllOnCurrentPage()
        h!!.idle()
        assertNull(c.selection.value)
        arrive()
        assertEquals(1, strokes(6))
        assertEquals(1, boxes().size)
        assertEquals("everything was selected last", 2, c.selection.value!!.count)
        val b = FloatArray(4)
        c.clearSelection()
        NativeEngine.selectAll(h!!.slot(6).engine!!.handle, NativeEngine.KIND_STROKE, FloatArray(4))
        NativeEngine.selectionBounds(h!!.slot(6).engine!!.handle, b)
        assertEquals("pasted at its place", 250f, (b[0] + b[2]) / 2, 3f)
        assertEquals(200f, (b[1] + b[3]) / 2, 3f)
    }

    @Test
    fun nothingComesInOnAPageThatWasLeft() {
        copyALine()
        openAtLoadingPage()
        c.paste(null)
        c.insertText()
        c.scrollToPage(0, animate = false)
        arrive()
        assertEquals(0, strokes(6))
        assertTrue(boxes().isEmpty())
        assertFalse(c.textEditor.isEditing)
        // coming back later does not bring it either
        c.scrollToPage(6, animate = false)
        h!!.idle()
        assertEquals(0, strokes(6))
        assertFalse(c.canUndo.value)
    }

    @Test
    fun nothingComesInWhenTheEditorWasLeft() {
        copyALine()
        openAtLoadingPage()
        val page = h!!.slot(6).id
        c.paste(null)
        c.insertText()
        h!!.close()
        gate.countDown()
        waitUntil(message = "page released") { app.pageStore.acquire(doc.id, page).let { p -> (NativeEngine.pageElementCount(p.handle, NativeEngine.KIND_ALL) == 0).also { app.pageStore.release(p) } } }
        assertNull(c.textEdit.value)
    }

    @Test
    fun anotherToolOrUndoTakesBackWhatStillWaits() {
        copyALine()
        openAtLoadingPage()
        c.insertText()
        c.updateTools { it.copy(active = Tool.HIGHLIGHTER) }
        c.paste(null)
        c.undo()
        arrive()
        assertFalse("no box opens under the highlighter", c.textEditor.isEditing)
        assertEquals(0, strokes(6))
    }

    @Test
    fun aPageThatCannotBeOpenedSaysSo() {
        openAtLoadingPage()
        val g = gate
        c.scrollToPage(0, animate = false)
        c.beforeAcquire = { g.await(20, TimeUnit.SECONDS); throw IllegalStateException("unreadable") }
        c.scrollToPage(11, animate = false)
        val messages = ArrayList<String>()
        val job = c.scope.launch { c.events.collect { if (it is EditorEvent.Message) messages += it.text } }
        c.paste(null)
        c.insertText()
        gate.countDown()
        waitUntil(message = "load failed") { !h!!.slot(11).loading }
        h!!.idle()
        assertEquals(listOf(h!!.view.context.getString(R.string.canvas_page_load_failed)), messages)
        job.cancel()
    }

    @Test
    fun whatIsAskedForBeforeTheNotebookIsLaidOutGoesToThePageItOpensAt() {
        leftOnPageThree()
        val document = holdDocument()
        h = CanvasHarness(app, doc.id, waitForPage = false)
        c.insertText(TextPayload(text = "Notiz"))
        assertFalse(c.textEditor.isEditing)
        document.complete(Unit)
        waitUntil(message = "text box") { c.textEditor.isEditing }
        assertEquals(2, c.textEditor.editingSlot!!.index)
        assertNotNull(c.textEdit.value)
    }
}
