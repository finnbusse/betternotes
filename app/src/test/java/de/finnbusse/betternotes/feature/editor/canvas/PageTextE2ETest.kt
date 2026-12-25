package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Color
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.StateRestored
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextFlow
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.TextFormat
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.CanvasPageRasterizer
import de.finnbusse.betternotes.feature.editor.render.ListMarkerSpan
import de.finnbusse.betternotes.feature.editor.render.Pagination
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.feature.editor.render.RichText
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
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

/** Page text through the real editor: flowing across pages, pulling back, undo, lasso, export, links. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PageTextE2ETest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
        h = CanvasHarness(app, newNotebook(app, template = PaperTemplate.RULED).id)
    }

    @After
    fun tearDown() {
        h.close()
        app.db.close()
    }

    private val c get() = h.controller

    private fun editText(): EditText? = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<EditText>().firstOrNull()

    private fun pageCount() = c.pages.value.size

    /** Types [text] at the caret in chunks, like a fast typist. */
    private fun type(text: String, chunk: Int = 48) {
        var i = 0
        while (i < text.length) {
            val et = editText() ?: error("not editing")
            val part = text.substring(i, minOf(text.length, i + chunk))
            et.text.insert(et.selectionEnd, part)
            h.idle()
            waitUntil(message = "flow settled") { !waitingForPage() }
            i += chunk
        }
    }

    private fun waitingForPage(): Boolean = c.pageText.busy || c.pages.value.any { p -> c.pageText.wants(p.id) } ||
        c.slots.any { it.engine == null && c.pageText.wants(it.id) }

    /** Page-text frames per page (null where a page has none); loads every page. */
    private fun frames(): List<TextPayload?> {
        waitUntil(message = "pages loaded") { c.slots.size == pageCount() }
        return c.slots.map { ps ->
            val ep = c.loadNow(ps) ?: error("page ${ps.index} not loaded")
            BoxItem.parse(NativeEngine.elementsJson(ep.handle, NativeEngine.KIND_TEXT)).firstOrNull { it.text?.flow != null }?.text
        }
    }

    private fun story(): String = Pagination.joinAll(frames().filterNotNull()).text

    private fun frameItem(index: Int): BoxItem = c.slots[index].let { ps ->
        c.loadNow(ps)
        c.refreshBoxes(ps, force = true)
        ps.boxes.first { it.text?.flow != null }
    }

    private fun waitPages(n: Int) = waitUntil(message = "$n pages") { h.idle(); pageCount() == n && c.slots.size == n }

    private fun finish() {
        c.finishTextEditing()
        h.idle()
        waitUntil(message = "editing finished") { !waitingForPage() }
        h.idle()
    }

    private fun words(n: Int, seed: Int = 0): String {
        val vocab = listOf("paper", "ink", "notes", "quiet", "margin", "line", "story", "page", "pencil", "light", "morning", "thought", "draft", "chapter")
        return (0 until n).joinToString(" ") { vocab[(it * 7 + seed) % vocab.size] }
    }

    /** About three ruled A4 pages of text in paragraphs. */
    private val longText: String by lazy { (0 until 14).joinToString("\n") { words(60, it) } }

    private fun assertSlicesFit() {
        for ((i, ps) in c.slots.withIndex()) {
            val item = runCatching { frameItem(i) }.getOrNull() ?: continue
            val p = item.text!!
            val layout = RichText.layout(RichText.toSpannable(p), p, item.element.w)
            assertTrue("page $i fits (${layout.height} > ${item.element.h})", layout.height <= item.element.h + 0.5f)
            assertEquals("frame of page $i is on its page", ps.id, c.slots[i].id)
        }
    }

    /**
     * Writes one page-text story over the first [n] pages (full pages, as the flow leaves them)
     * and reopens the document on page 1, so the later pages are not open. Returns the story text.
     */
    private fun storyOn(n: Int): String {
        val docId = h.docId
        h.close()
        val slices = runBlocking {
            repeat(n - 1) { app.pages.addPage(docId) }
            val pages = app.pages.getPages(docId)
            val g = PageText.geometry(pages[0])
            val template = TextPayload(
                fontSize = g.fontSize,
                padding = 0f,
                flow = TextFlow(story = "story-$n", pitch = g.pitch, descent = g.descent),
            )
            val text = (0 until n * 6).joinToString("\n") { "p$it " + words(70, it) }
            val result = Pagination.paginate(template.copy(text = text), { g.h }, { _, p -> Pagination.Lines.of(RichText.layout(RichText.toSpannable(p), p, g.w)) })
            check(result.slices.size > n) { "story too short" }
            val slices = result.slices.take(n)
            for ((i, page) in pages.take(n).withIndex()) {
                app.pageStore.withPage(docId, page.id) { ep ->
                    NativeEngine.elementAdd(
                        ep.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, g.x, g.y), g.w, g.h,
                        ElementJson.encodeToString(TextPayload.serializer(), slices[i]), 0L,
                    )
                    NativeEngine.pageSave(ep.handle)
                }
            }
            app.pageStore.flushAll()
            slices
        }
        h = CanvasHarness(app, docId)
        waitUntil(message = "pages") { c.slots.size == n }
        return Pagination.joinAll(slices).text
    }

    private fun scrollTo(index: Int) {
        c.scrollToPage(index, animate = false)
        h.idle()
        waitUntil(message = "page $index open") { h.idle(); c.slots[index].engine != null }
    }

    // ------------------------------------------------------------------ flow

    @Test
    fun typingThreePagesFlowsOntoNewPagesAndTheCaretFollows() {
        c.startPageText()
        h.idle()
        assertTrue(c.textEdit.value?.pageText == true)
        type(longText)
        waitPages(3)
        // the caret is on the last page, at the end of the text
        assertEquals(2, c.textEditor.editingSlot?.index)
        assertEquals(editText()!!.text.length, editText()!!.selectionEnd)
        finish()
        assertEquals(3, pageCount())
        val f = frames()
        assertTrue(f.all { it != null })
        assertEquals(longText, story())
        assertFalse(f[0]!!.flow!!.ownsPage)
        assertTrue(f[1]!!.flow!!.ownsPage && f[2]!!.flow!!.ownsPage)
        assertSlicesFit()
        // ruled paper: the frame sits on the ruling (lines of the page's ruling distance)
        val item = frameItem(0)
        assertEquals(c.slots[0].entity.spacing, item.text!!.flow!!.pitch, 0.01f)
        val firstBaseline = item.m[5] + RichText.layout(RichText.toSpannable(item.text!!), item.text!!, item.element.w).getLineBaseline(0)
        assertEquals(3 * c.slots[0].entity.spacing, firstBaseline, 1f)
        // the same story in one undo step: undo removes all of it, redo brings it back
        c.undo()
        waitPages(1)
        assertNull(frames()[0])
        c.redo()
        waitPages(3)
        waitUntil(message = "frames restored") { frames().all { it != null } }
        assertEquals(longText, story())
    }

    /** Its page is far from what is in view, so only the text itself asks for it. */
    @Test
    fun aPageTheTextWaitsForIsTriedAgainWithTheNextSave() {
        runBlocking { repeat(11) { app.pages.addPage(h.docId) } }
        waitPages(12)
        val known = c.pages.value.map { it.id }
        c.startPageText()
        h.idle()
        var tries = 0
        c.beforeAcquire = { id -> if (id !in known && tries++ == 0) throw IllegalStateException("busy") }
        c.scrollToPage(11, animate = false)
        h.idle()
        editText()!!.text.insert(0, words(700))
        waitUntil(message = "the first try") { h.idle(); tries == 1 && c.slots.size == 13 && c.slots.none { it.loading } }
        assertTrue("the text waits", c.pageText.busy)
        assertEquals("out of view", 11, c.currentPageIndex.value)
        runBlocking { assertTrue(app.pageStore.flush(c.slots[0].id)) }
        waitUntil(message = "the text goes on") { !c.pageText.busy }
        c.beforeAcquire = null
        finish()
        assertEquals(words(700), story())
    }

    @Test
    fun deletingTextPullsLinesBackAndRemovesTheInsertedPages() {
        c.startPageText()
        type(longText)
        finish()
        waitPages(3)
        val first = frames()[0]!!.text
        // delete most of page 1: the rest of the story moves up, nothing is lost
        c.pageText.editAt(c.slots[0], frameItem(0).id, 0f, 0f)
        h.idle()
        val et = editText()!!
        et.text.delete(80, et.text.length)
        h.advance(PageText.IDLE_MS + 100)
        finish()
        val expected = longText.substring(0, 80) + longText.substring(first.length)
        waitPages(2)
        assertEquals(expected, story())
        assertSlicesFit()
        // clearing page 1: what was on page 2 moves up, the inserted page goes away
        val rest = expected.substring(frames()[0]!!.text.length)
        c.pageText.editAt(c.slots[0], frameItem(0).id, 0f, 0f)
        h.idle()
        editText()!!.text.clear()
        finish()
        waitPages(1)
        assertEquals(rest, story())
        // and clearing that too leaves no empty frame behind
        c.pageText.editAt(c.slots[0], frameItem(0).id, 0f, 0f)
        h.idle()
        editText()!!.text.clear()
        finish()
        assertNull(frames()[0])
        assertFalse(c.hasPageText.value)
    }

    @Test
    fun caretFollowsTypingAtTheBottomOfAPage() {
        c.startPageText()
        // fill page 1 almost completely with one-line paragraphs
        val item = frameItem(0)
        val lines = (item.element.h / item.text!!.flow!!.pitch).toInt()
        type((0 until lines).joinToString("\n") { "line $it" })
        assertEquals(1, pageCount())
        assertEquals(0, c.textEditor.editingSlot?.index)
        // Enter on the last line moves to a new page; typing continues there
        type("\nnext")
        waitPages(2)
        assertEquals(1, c.textEditor.editingSlot?.index)
        assertEquals("next", editText()!!.text.toString())
        assertEquals(4, editText()!!.selectionEnd)
        type(" page")
        assertEquals("next page", editText()!!.text.toString())
        // arrow left at the start goes back to the end of page 1
        editText()!!.setSelection(0)
        editText()!!.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_LEFT))
        h.idle()
        assertEquals(0, c.textEditor.editingSlot?.index)
        assertEquals(editText()!!.text.length, editText()!!.selectionEnd)
        // backspace at the start of page 2 joins it with page 1 (removes the paragraph break)
        editText()!!.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        h.idle()
        assertEquals(1, c.textEditor.editingSlot?.index)
        editText()!!.setSelection(0)
        editText()!!.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL))
        h.idle()
        finish()
        assertTrue(story().endsWith("line ${lines - 1}next page"))
    }

    @Test
    fun formattingAndNumberedListsSurviveThePageBreak() {
        c.startPageText()
        c.applyTextFormat(TextFormat.ListStyle(2))
        val item = frameItem(0)
        val lines = (item.element.h / item.text!!.flow!!.pitch).toInt()
        type((1..lines + 4).joinToString("\n") { "item $it" })
        type("\n")
        c.applyTextFormat(TextFormat.ListStyle(0))
        c.applyTextFormat(TextFormat.ToggleBold)
        type(words(120))
        finish()
        waitPages(2)
        val (p1, p2) = frames().let { it[0]!! to it[1]!! }
        // numbering continues on page 2 where page 1 stopped
        val n1 = Pagination.listNumbers(p1).filter { it > 0 }
        val n2 = Pagination.listNumbers(p2).filter { it > 0 }
        assertEquals((1..n1.size).toList(), n1)
        assertEquals("p2=${p2.text} ${p2.paragraphs} carry=${p2.flow}", (n1.size + 1..lines + 4).toList(), n2)
        assertEquals(n1.size, p2.flow!!.listCarry)
        val markers = RichText.toSpannable(p2).let { sp -> sp.getSpans(0, sp.length, ListMarkerSpan::class.java).map { it.number }.sorted() }
        assertEquals(n2, markers)
        // the bold paragraph is bold on both sides of the break
        val story = Pagination.joinAll(listOf(p1, p2))
        val bold = story.text.indexOf(words(120))
        assertTrue(story.spans.any { it.bold && it.start <= bold && it.end == story.text.length })
    }

    @Test
    fun aParagraphSplitAcrossPagesStaysOneParagraph() {
        c.startPageText()
        c.applyTextFormat(TextFormat.ListStyle(1))
        type(words(400))
        finish()
        waitPages(2)
        val (p1, p2) = frames().let { it[0]!! to it[1]!! }
        assertTrue(p2.flow!!.joined)
        // one paragraph: a bullet only where it starts, its text continues on page 2
        assertFalse(p1.text.contains('\n'))
        assertFalse(p2.text.contains('\n'))
        assertEquals(words(400), Pagination.join(p1, p2).text)
        assertEquals(1, Pagination.paragraphFormats(p2)[0][1])
    }

    @Test
    fun undoWhileEditingStepsThroughTheTyping() {
        c.startPageText()
        type("Hello world")
        h.advance(PageText.IDLE_MS + 100)
        type(" and more")
        assertTrue(c.canUndo.value)
        c.undo()
        h.idle()
        assertEquals("Hello world", editText()!!.text.toString())
        c.undo()
        h.idle()
        assertEquals("", editText()!!.text.toString())
        c.redo()
        h.idle()
        assertEquals("Hello world", editText()!!.text.toString())
        finish()
        assertEquals("Hello world", story())
    }

    @Test
    fun aPageWithInkIsNeverDeleted() {
        c.startPageText()
        type(longText)
        finish()
        waitPages(3)
        c.scrollToPage(1, animate = false)
        h.idle()
        h.stroke(trace(100f, 400f, 300f, 420f), index = 1)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 1))
        // removing the page text: page 3 (only text) is gone, page 2 keeps its ink but loses its frame
        c.scrollToPage(0, animate = false)
        h.idle()
        c.removePageText()
        waitPages(2)
        val f = frames()
        assertNull(f[0])
        assertNull(f[1])
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 1))
        // undo brings the removed page and every frame back, the ink is untouched
        c.undo()
        waitPages(3)
        waitUntil(message = "frames restored") { frames().all { it != null } }
        assertEquals(longText, story())
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 1))
    }

    @Test
    fun removedPageTextCanBeFoundWhenUndoIsGone() {
        c.startPageText()
        type(longText)
        finish()
        assertEquals(3, pageCount())
        val ids = c.slots.map { it.id }
        val written = frames().map { it!!.text }
        // the notebook was put away an hour ago, and is opened again now
        h.close()
        runBlocking { app.pageStore.awaitClosed() }
        ids.forEach { app.files.pageFile(h.docId, it).setLastModified(System.currentTimeMillis() - 3_600_000) }
        h = CanvasHarness(app, h.docId)
        waitPages(3)
        c.slots.forEach { c.loadNow(it) }
        c.removePageText()
        waitPages(1)
        val docId = h.docId
        h.close()
        runBlocking { app.pageStore.awaitClosed() }
        // pages 2 and 3 went into the trash; how they were is with them, and with page 1
        waitUntil(message = "both pages are in the trash") { h.idle(); app.trash.items.value.size == 2 }
        assertEquals(ids.drop(1).toSet(), app.trash.items.value.map { it.id }.toSet())
        runBlocking { app.trash.restore(app.trash.items.value) }
        for ((id, text) in ids.zip(written)) runBlocking {
            val state = app.pageHistory.of(docId, id).single()
            assertTrue(app.pageHistory.restore(state) is StateRestored.Done)
            val there = app.pageStore.withPage(docId, id) { BoxItem.parse(NativeEngine.elementsJson(it.handle, NativeEngine.KIND_TEXT)) }
            assertEquals(text, there.single().text!!.text)
        }
        assertEquals(ids, runBlocking { app.pages.getPages(docId).map { it.id } })
        h = CanvasHarness(app, docId)
    }

    @Test
    fun lassoAndSelectAllLeavePageTextAlone() {
        c.startPageText()
        type(words(80))
        finish()
        h.stroke(trace(100f, 150f, 400f, 170f))
        h.configure(tools = { it.copy(active = Tool.LASSO, lassoMode = LassoMode.FREEFORM) })
        h.stroke(trace(10f, 10f, 585f, 10f, 585f, 830f, 10f, 830f, 10f, 10f))
        val sel = c.selection.value
        assertNotNull(sel)
        assertEquals(1, sel!!.count)
        assertEquals(NativeEngine.KIND_STROKE, sel.kinds)
        c.clearSelection()
        c.selectAllOnCurrentPage()
        assertEquals(1, c.selection.value?.count)
        // a tap on the text (lasso tool) does not pick the frame up either
        c.clearSelection()
        h.tap(300f, 90f, PointerKind.STYLUS)
        assertNull(c.selection.value)
    }

    @Test
    fun thumbnailsAndExportShowPageText() {
        c.startPageText()
        type(longText)
        finish()
        waitPages(3)
        runBlocking { c.flush() }
        val raster = CanvasPageRasterizer(app)
        val page = c.pages.value[2]
        val bmp = runBlocking { raster.render(page, 595, RenderOptions()) }
        saveForInspection(bmp, "pagetext_thumb_p3")
        val item = frameItem(2)
        var dark = 0
        for (y in item.m[5].toInt() until (item.m[5] + 60f).toInt()) for (x in item.m[4].toInt() until (item.m[4] + item.element.w).toInt()) {
            if (isDark(bmp.getPixel(x, y))) dark++
        }
        assertTrue("text on page 3 ($dark)", dark > 200)
    }

    @Test
    fun darkPaperGetsLightPageTextAndInk() {
        h.close()
        h = CanvasHarness(app, newNotebook(app, paper = PaperColors.INK, template = PaperTemplate.RULED).id)
        c.startPageText()
        type("Readable on dark paper")
        finish()
        assertTrue(PaperColors.isDark(PaperColors.INK))
        val p = frames()[0]!!
        assertFalse("text colour contrasts", PaperColors.isDark(p.color))
        h.stroke(trace(100f, 200f, 300f, 200f))
        val bmp = h.renderPages().also { saveForInspection(it, "pagetext_dark") }
        val light = h.countPixels(bmp, 100f, 195f, 300f, 205f) { Color.red(it) > 170 && Color.green(it) > 170 }
        assertTrue("black ink is drawn light on dark paper ($light)", light > 100)
        // coloured ink stays as chosen
        h.configure(tools = { it.copy(pens = it.pens + (it.penStyle to it.pen.copy(color = 0xFFD9483B.toInt()))) })
        h.stroke(trace(100f, 280f, 300f, 280f))
        val red = h.countPixels(h.renderPages(), 100f, 275f, 300f, 285f) { Color.red(it) > 150 && Color.green(it) < 110 }
        assertTrue("red stays red ($red)", red > 100)
    }

    @Test
    fun tappingALinkInTextOpensIt() {
        val events = mutableListOf<EditorEvent>()
        c.scope.launch { c.events.collect { events += it } }
        h.idle()
        val payload = TextPayload(text = "Visit https://example.com/notes today")
        c.insertText(payload, androidx.compose.ui.geometry.Offset(h.sx(80f), h.sy(300f)))
        h.idle()
        c.finishTextEditing()
        h.idle()
        val item = c.slots[0].boxes.first { it.text != null }
        val p = item.text!!
        val layout = RichText.layout(RichText.toSpannable(p), p, item.element.w)
        val at = p.text.indexOf("example")
        val line = layout.getLineForOffset(at + 2)
        val x = item.m[4] + p.padding + layout.getPrimaryHorizontal(at + 2)
        val y = item.m[5] + p.padding + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
        h.tap(x, y)
        assertEquals(EditorEvent.OpenUri("https://example.com/notes"), events.filterIsInstance<EditorEvent.OpenUri>().singleOrNull())
        // a tap on the plain words does not open anything
        events.clear()
        c.clearSelection()
        val vx = item.m[4] + p.padding + layout.getPrimaryHorizontal(1)
        h.tap(vx, item.m[5] + p.padding + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f)
        assertTrue(events.none { it is EditorEvent.OpenUri })
    }

    @Test
    fun editingOverlayLaysOutLikeTheCanvas() {
        c.startPageText()
        c.applyTextFormat(TextFormat.ToggleBold)
        type("Bold start ")
        c.applyTextFormat(TextFormat.ToggleBold)
        type(words(90))
        h.idle()
        val et = editText()!!
        et.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(et.layoutParams.width, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
        )
        et.layout(0, 0, et.measuredWidth, et.measuredHeight)
        val p = c.textEditor.currentPayload()!!
        val canvasLayout = RichText.layout(RichText.toSpannable(p), p, frameItem(0).element.w)
        assertEquals(canvasLayout.lineCount, et.layout.lineCount)
        for (i in 0 until canvasLayout.lineCount) {
            assertEquals("line $i start", canvasLayout.getLineStart(i), et.layout.getLineStart(i))
            assertEquals("line $i baseline", canvasLayout.getLineBaseline(i), et.layout.getLineBaseline(i))
        }
        finish()
        // the stored payload carries real bold (rendered with the bundled bold cut)
        assertTrue(frames()[0]!!.spans.any { it.bold && it.start == 0 })
        assertTrue(ElementJson.encodeToString(TextPayload.serializer(), frames()[0]!!).contains("\"flow\""))
    }

    // ------------------------------------------------------------------ long stories (pages not open)

    @Test
    fun undoWhileEditingKeepsTheTextOfPagesOpenedLater() {
        val original = storyOn(8)
        assertNull("page 6 is not open", c.slots[5].engine)
        c.pageText.editAt(c.slots[0], frameItem(0).id, 0f, 0f)
        h.idle()
        type("Hello ")
        h.advance(PageText.IDLE_MS + 100)
        // the rest of the story is opened meanwhile (the flow, scrolling)
        for (i in 3 until 8) c.loadNow(c.slots[i])
        h.idle()
        type("again ")
        c.undo()
        h.idle()
        c.undo()
        h.idle()
        finish()
        waitPages(8)
        assertEquals(original, story())
        assertTrue(frames().all { it != null && it.text.isNotEmpty() })
    }

    @Test
    fun removingPageTextFromTheLastPageRemovesTheWholeStory() {
        val original = storyOn(12)
        scrollTo(11)
        assertNull("page 1 is not open", c.slots[0].engine)
        c.removePageText()
        h.idle()
        assertTrue(frames().all { it == null })
        assertFalse(c.hasPageText.value)
        // one undo step brings all of it back
        c.undo()
        h.idle()
        assertEquals(original, story())
    }

    @Test
    fun aFontChangeOnALaterPageReachesTheWholeStoryAndStays() {
        storyOn(10)
        scrollTo(9)
        assertNull("page 1 is not open", c.slots[0].engine)
        c.pageText.editAt(c.slots[9], frameItem(9).id, 0f, 0f)
        h.idle()
        c.applyTextFormat(TextFormat.Font(TextFont.SERIF))
        h.idle()
        finish()
        val after = frames().filterNotNull()
        assertTrue(after.size >= 10)
        assertTrue(after.map { it.font }.toString(), after.all { it.font == TextFont.SERIF })
        // editing page 1 later keeps the story in Serif
        scrollTo(0)
        c.pageText.editAt(c.slots[0], frameItem(0).id, 0f, 0f)
        h.idle()
        type("x")
        finish()
        assertTrue(frames().filterNotNull().all { it.font == TextFont.SERIF })
    }

    @Test
    fun aPauseOnAFullPageOpensNoFurtherPages() {
        storyOn(8)
        c.pageText.editAt(c.slots[0], frameItem(0).id, 0f, 0f)
        h.idle()
        val et = editText()!!
        // replace a word by one of the same length: nothing has to move
        et.text.replace(0, 2, "q0")
        h.advance(PageText.IDLE_MS + 100)
        assertNull("page 6 stays closed", c.slots[5].engine)
        finish()
    }

    // ------------------------------------------------------------------ review fixes

    @Test
    fun leavingAPageDuringThePauseStillPullsItsLinesBack() {
        val text = storyOn(3)
        c.pageText.editAt(c.slots[0], frameItem(0).id, 0f, 0f)
        h.idle()
        val et = editText()!!
        // delete a few lines on page 1, then leave it with the arrow key before the pause is over
        et.text.delete(0, 400)
        h.idle()
        val short = et.text.length
        et.setSelection(et.text.length)
        et.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        h.idle()
        h.advance(PageText.IDLE_MS + 100)
        assertTrue("page 1 pulled its lines back (${frames()[0]!!.text.length} > $short)", frames()[0]!!.text.length > short)
        // the caret is where it was: behind the text that was at the end of page 1
        assertEquals(0, c.textEditor.editingSlot?.index)
        assertEquals(short, editText()!!.selectionEnd)
        finish()
        assertEquals(text.substring(400), story())
        assertSlicesFit()
    }

    /** Page 1 ends with [a], page 2 continues the same paragraph with [b] (opened on page 2). */
    private fun joinedPages(a: String, b: String) {
        val docId = h.docId
        h.close()
        runBlocking {
            val pages = app.pages.getPages(docId).let { if (it.size < 2) { app.pages.addPage(docId); app.pages.getPages(docId) } else it }
            val g = PageText.geometry(pages[0])
            val flow = TextFlow(story = "joined", pitch = g.pitch, descent = g.descent)
            val template = TextPayload(fontSize = g.fontSize, padding = 0f, flow = flow)
            for ((i, page) in pages.take(2).withIndex()) {
                val payload = if (i == 0) template.copy(text = a) else template.copy(text = b, flow = flow.copy(joined = true, ownsPage = true))
                app.pageStore.withPage(docId, page.id) { ep ->
                    NativeEngine.elementsJson(ep.handle, NativeEngine.KIND_TEXT).let { json ->
                        BoxItem.parse(json).forEach { NativeEngine.elementRemove(ep.handle, it.id, FloatArray(4)) }
                    }
                    NativeEngine.elementAdd(
                        ep.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, g.x, g.y), g.w, g.h,
                        ElementJson.encodeToString(TextPayload.serializer(), payload), 0L,
                    )
                    NativeEngine.pageSave(ep.handle)
                }
            }
            app.pageStore.flushAll()
        }
        h = CanvasHarness(app, docId)
        waitUntil(message = "pages") { c.slots.size == 2 }
        scrollTo(1)
        c.pageText.editAt(c.slots[1], frameItem(1).id, 0f, 0f)
        h.idle()
        editText()!!.setSelection(0)
    }

    @Test
    fun backspaceAtTheStartOfAContinuationDeletesAWholeEmoji() {
        for (emoji in listOf("\uD83C\uDDE9\uD83C\uDDEA", "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67")) {
            joinedPages("Hallo $emoji", "Welt")
            editText()!!.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL))
            h.idle()
            finish()
            assertEquals("Hallo Welt", story())
        }
    }

    // ------------------------------------------------------------------ read mode

    @Test
    fun readModeOnlyReads() {
        val events = mutableListOf<EditorEvent>()
        c.scope.launch { c.events.collect { events += it } }
        h.idle()
        c.insertText(TextPayload(text = "Visit https://example.com/notes today"), androidx.compose.ui.geometry.Offset(h.sx(80f), h.sy(300f)))
        h.idle()
        c.finishTextEditing()
        h.idle()
        val item = c.slots[0].boxes.first { it.text != null }
        val p = item.text!!
        val layout = RichText.layout(RichText.toSpannable(p), p, item.element.w)
        val y = item.m[5] + p.padding + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
        val wordX = item.m[4] + p.padding + layout.getPrimaryHorizontal(1)
        val link = p.text.indexOf("example") + 2
        val linkLine = layout.getLineForOffset(link)
        val linkX = item.m[4] + p.padding + layout.getPrimaryHorizontal(link)
        val linkY = item.m[5] + p.padding + (layout.getLineTop(linkLine) + layout.getLineBottom(linkLine)) / 2f
        val boxes = { NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_TEXT) }
        val strokes = { NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_STROKE) }
        h.stroke(trace(100f, 500f, 300f, 500f))
        assertEquals(1, strokes())
        c.readOnly = true
        // a tap selects nothing, but links still open
        h.tap(wordX, y)
        assertNull(c.selection.value)
        h.tap(linkX, linkY)
        assertEquals(EditorEvent.OpenUri("https://example.com/notes"), events.filterIsInstance<EditorEvent.OpenUri>().singleOrNull())
        // a double tap zooms instead of opening the text
        c.input.onDoubleTap(h.sx(wordX), h.sy(y))
        h.idle()
        assertFalse(c.textEditor.isEditing)
        // no context menu (it offers paste)
        h.longPress(wordX, y)
        assertTrue(events.none { it is EditorEvent.ContextMenu })
        // a two-finger tap does not undo
        h.multiTap(listOf(400f to 400f, 600f to 400f))
        assertEquals(1, strokes())
        // the stylus, its eraser end included, only pans
        h.stroke(trace(200f, 450f, 200f, 550f), kind = PointerKind.ERASER)
        assertEquals(1, strokes())
        assertEquals(1, boxes())
        // back to writing: the same gestures edit again
        c.readOnly = false
        h.multiTap(listOf(400f to 400f, 600f to 400f))
        assertEquals(0, strokes())
    }
}
