package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import android.view.HapticFeedbackConstants
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.data.safety.ArrivalNotes
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.RealInk
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What is selected goes to the page it is let go over, and is never lost from sight. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SelectionToPageE2ETest : SelectionPages() {
    /** A letter N, 60 x 50 pt, with its upper left corner at ([l], [t]); on the first page. */
    private fun write(l: Float, t: Float) = h.stroke(trace(l, t + 50f, l, t, l + 60f, t + 50f, l + 60f, t))

    private fun openWithInk(pages: Int = 2, mode: ScrollMode = ScrollMode.VERTICAL, at: Pair<Float, Float> = 200f to 700f) {
        open(pages, mode)
        tools { it.withPen(PenConfig(0xFF1F1F1F.toInt(), 5f)) }
        lookBetween()
        write(at.first, at.second)
        lasso()
        h.advance(20_000)
        select()
    }

    @Test
    fun itLandsOnTheNextPageAndOneUndoBringsItBack() {
        openWithInk()
        val before = place()
        val time = NativeEngine.elementTime(h.handle, NativeEngine.elementIds(h.handle)[0])
        take()
        pullTo(0, 230f, 760f)
        assertNull("still its own page", travel.over.takeIf { travel.target !== h.slot(0) })
        assertEquals("nothing around its own page", 0, frame(1))
        pullTo(1, 330f, 140f)
        h.advance(200)
        assertSame(h.slot(1), travel.target)
        assertTrue("the page it would come to has a line around it: ${frame(1)}", frame(1) > 300)
        c.colors = c.colors.copy(inkOnLight = 0xFF3030FF.toInt(), ink = 0xFF3030FF.toInt())
        val ink = dark()
        h.lift()
        rest()
        assertEquals(listOf(0, 1), counts())
        assertSame("it is selected there", h.slot(1), sel.slot)
        assertEquals(1, c.selection.value?.count)
        assertPlace("where it was let go", 300f - 2.5f, 115f - 2.5f, 360f + 2.5f, 165f + 2.5f, 3f)
        assertEquals("written when it was", time, NativeEngine.elementTime(h.slot(1).engine!!.handle, NativeEngine.elementIds(h.slot(1).engine!!.handle)[0]))
        assertEquals("the line has gone", 0, frame(1))
        assertEquals("and looks as it did in the hand", ink.toFloat(), dark().toFloat(), ink * 0.2f)

        undo()
        assertEquals(listOf(1, 0), counts())
        assertNull(sel.slot)
        select()
        assertPlace("where it was", before[0], before[1], before[2], before[3], 0.01f)
        redo()
        assertEquals(listOf(0, 1), counts())
        undo()
        assertEquals("the stroke itself is the step before that", listOf(1, 0), counts())
        assertTrue(c.canUndo.value)
        c.undo()
        assertEquals(listOf(0, 0), counts())
        assertFalse(c.canUndo.value)
    }

    /** Pixels of the line around the page [index], a little beside its left edge. */
    private fun frame(index: Int): Int {
        val bmp = shot()
        val top = h.sy(4f, index).toInt().coerceIn(0, bmp.height - 1)
        val bottom = h.sy(838f, index).toInt().coerceIn(0, bmp.height - 1)
        val left = (h.sx(0f, index) - 2.75f * c.density).toInt()
        val line = c.colors.ink
        assertTrue("it is seen on this ground", abs(Color.luminance(line) - Color.luminance(c.colors.backdrop)) > 0.3f)
        return (left - 1..left + 1).sumOf { xx -> (top..bottom).count { yy -> abs(Color.red(bmp.getPixel(xx, yy)) - Color.red(line)) < 40 } }
    }

    /** The ink on the screen once everything is drawn. */
    private fun seen(): Int {
        screen()
        return dark()
    }

    /** Ink is made for paper: over a dark ground it would not be seen. */
    @Test
    fun besideThePagesItHasPaperUnderIt() {
        val ground = 0xFF12110F.toInt()
        openWithInk(pages = 3, mode = ScrollMode.HORIZONTAL, at = 480f to 300f)
        c.colors = c.colors.copy(backdrop = ground, pageShadow = 0)
        fun under(px: Float, py: Float, index: Int) = shot().getPixel(h.sx(px, index).toInt(), h.sy(py, index).toInt())
        take()
        // its middle is between the pages: a part of it is over each of them, and nothing of it is at -9
        pullTo(1, -9f, 325f)
        assertEquals(PaperColors.WHITE, under(-9f, 310f, 1))
        assertEquals("and no further than it is large", ground, under(-9f, 260f, 1))
        assertEquals("a page is left as it is", PaperColors.WHITE, under(12f, 310f, 1))
        h.cancel()
        rest()
        assertEquals("nothing stays behind", ground, under(-9f, 310f, 1))
    }

    /** In every frame, whatever the tiles, the disk and the picture in the hand are doing. */
    @Test
    fun itIsSeenAllTheWay() {
        openWithInk()
        // the frame is seen as well, so it is drawn in another colour
        c.colors = c.colors.copy(inkOnLight = 0xFF3030FF.toInt(), ink = 0xFF3030FF.toInt())
        val ink = seen()
        assertTrue("$ink px", ink > 300)
        for (index in listOf(1, 0, 1)) {
            take()
            pullTo(index, 300f, if (index == 1) 120f else 760f) { assertEquals(ink.toFloat(), dark().toFloat(), ink * 0.25f) }
            h.lift()
            watch(ink, "to page $index")
            assertEquals(index, sel.slot?.index)
            c.clearSelection()
            watch(ink, "not selected any more on page $index")
            select(index = index)
            c.undo()
            watch(ink, "back from page $index")
            c.redo()
            watch(ink, "again on page $index")
            select(index = index)
        }
    }

    /** A page full of ink is drawn slower than one it has gone from: undo and redo change both of them in one frame. */
    @Test
    fun howeverMuchComesBackItIsSeenAllTheWay() {
        open()
        lookBetween()
        page(0) { page -> for (i in 0 until 1_200) RealInk.line(page, NativeEngine.BRUSH_BALLPOINT, 0xFF000000.toInt(), 1.6f, 60f + i % 40 * 12f, 600f + i / 40 * 7f, 68f + i % 40 * 12f, 602f + i / 40 * 7f) }
        lasso()
        h.advance(20_000)
        select()
        take()
        pullTo(1, 300f, 200f)
        drop()
        assertEquals(listOf(0, 1_200), counts())
        c.clearSelection()
        screen()
        val ink = dark()
        repeat(4) {
            c.undo()
            watch(ink, "a lot back")
            assertEquals(listOf(1_200, 0), counts())
            c.redo()
            watch(ink, "a lot again")
            assertEquals(listOf(0, 1_200), counts())
        }
    }

    @Test
    fun itLiesInsideThePageWhereverItIsLetGo() {
        openWithInk()
        val w = place().let { it[2] - it[0] }
        val height = place().let { it[3] - it[1] }
        take()
        pullTo(1, -200f, 300f)
        drop()
        assertSame("beside the page", h.slot(1), sel.slot)
        assertPlace("at its edge", 0f, 300f - height / 2, w, 300f + height / 2, 1f)
        take()
        // just above it, in the gap
        pullTo(1, 300f, -4f)
        drop()
        assertSame(h.slot(1), sel.slot)
        assertEquals("not over the edge", 0f, place()[1], 0.2f)
        take()
        pullTo(0, 700f, 900f - 842f + 700f)
        drop()
        assertSame(h.slot(0), sel.slot)
        assertEquals(595f, place()[2], 0.2f)
        assertEquals(listOf(1, 0), counts())
        // and beside its own page
        take()
        pull(h.view.width - 10f, y)
        drop()
        assertSame(h.slot(0), sel.slot)
        assertEquals(595f, place()[2], 0.2f)
    }

    /** On its own page it stays where the finger leaves it, also half beside the page, as long as its middle is on it. */
    @Test
    fun onItsOwnPageItMayReachOverTheEdge() {
        open()
        lookBetween()
        val id = NativeEngine.elementAdd(h.handle, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 20f, 600f), 200f, 100f, ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "none.png")), 1L)
        c.applied(h.slot(), floatArrayOf(20f, 600f, 220f, 700f), 1)
        select(id)
        take()
        pull(x - 60f, y)
        h.lift()
        val lifted = place()
        rest()
        assertPlace("where it was let go", -40f, 600f, 160f, 700f, 0.5f)
        assertPlace("at once: nothing glides", lifted[0], lifted[1], lifted[2], lifted[3])
        take()
        pull(x - 100f, y)
        drop()
        assertPlace("as far as before, when its middle is not on the page any more", -40f, 600f, 160f, 700f, 0.5f)
        take()
        pullTo(1, 60f, 200f)
        drop()
        assertPlace("another page has it inside", 0f, 150f, 200f, 250f, 0.5f)
    }

    /** A page full of writing has no room beside it, and can be moved down a little all the same. */
    @Test
    fun aWholePageIsMovedAsFarAsThePullGoes() {
        open()
        lookBetween()
        HandwrittenPage.write(h.handle)
        c.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), 1)
        select()
        val before = place()
        take()
        pull(x, y + 120f)
        drop()
        assertPlace("no less", before[0], before[1] + 120f, before[2], before[3] + 120f, 0.5f)
    }

    /** The end of the notebook: there a finger that pulls the pages adds one. */
    @Test
    fun belowTheLastPageItLandsOnThat() {
        openWithInk()
        c.viewport.let { vp -> vp.place(1f, vp.layout.centerX(1), vp.layout.bottom(1), vp.focusX, vp.height * 0.6f) }
        c.onViewportChanged()
        h.advance(100)
        c.clearSelection()
        // onto the last page first
        val step = c.slots.size
        NativeEngine.pageCopyElements(h.handle, NativeEngine.elementIds(h.handle), h.slot(1).engine!!.handle, Affine.identity(), FloatArray(4))
        c.applied(h.slot(1), floatArrayOf(0f, 0f, 595f, 842f), 1)
        select(index = 1)
        take()
        pull(x, h.view.height - 60f)
        drop()
        assertEquals("no page was added", step, c.slots.size)
        assertSame(h.slot(1), sel.slot)
        assertEquals(842f, place()[3], 0.3f)
    }

    /** What is turned or drawn out so that its middle leaves the page comes back as well. */
    @Test
    fun turnedOffThePageItComesBack() {
        openWithInk(at = 520f to 700f)
        val m = Affine.rotate(Math.PI.toFloat(), 600f, 700f)
        assertTrue("it would be gone", Affine.mapX(m, 550f, 725f) > 595f)
        val back = travel.backOnto(h.slot(), m)
        val box = FloatArray(4)
        Affine.mapBounds(Affine.concat(back, m), sel.bounds[0], sel.bounds[1], sel.bounds[2], sel.bounds[3], box)
        assertEquals(595f, box[2], 0.1f)
        assertTrue(Affine.isIdentity(travel.backOnto(h.slot(), Affine.rotate(0.3f, 550f, 725f))))
    }

    @Test
    fun aDamagedPageTakesNothing() {
        open(wait = false) {
            val page = runBlocking { app.pages.getPages(docId)[1].id }
            app.files.pageFile(docId, page).also { it.parentFile!!.mkdirs() }.writeBytes("this is not a page file".toByteArray())
        }
        waitUntil(message = "both pages") { h.advance(16); c.slots.size == 2 && c.slots.all { it.engine != null } }
        lookBetween()
        write(200f, 700f)
        lasso()
        h.advance(20_000)
        select()
        val before = place()
        h.configure({ it.copy(hapticFeedback = true) })
        c.colors = c.colors.copy(inkOnLight = 0xFF3030FF.toInt(), ink = 0xFF3030FF.toInt())
        val ink = seen()
        take()
        pullTo(1, 300f, 200f)
        h.advance(200)
        assertEquals("no line around it: it would not come there", 0, frame(1))
        h.lift()
        assertEquals("the hand feels that", HapticFeedbackConstants.REJECT, shadowOf(h.view).lastHapticFeedbackPerformed())
        assertFalse("it flies", sel.transforming)
        watch(ink, "back from a damaged page")
        assertSame(h.slot(0), sel.slot)
        assertPlace("where it was", before[0], before[1], before[2], before[3], 0f)
        assertEquals("nothing to take back but the stroke", listOf(1, 0), counts())
        c.undo()
        assertEquals(listOf(0, 0), counts())
    }

    @Test
    fun aPageThatIsNotOpenYetIsOpenedForIt() {
        open(pages = 6)
        lookBetween()
        write(200f, 700f)
        lasso()
        h.advance(20_000)
        select()
        c.beforeAcquire = { Thread.sleep(400) }
        take()
        // so far that nobody has opened the page there yet
        c.viewport.ty -= 3 * 860f
        c.onViewportChanged()
        val target = c.slots.first { h.sy(400f, it.index) > 0f }
        assertNull("the page there is still opening", target.engine)
        pullTo(target.index, 300f, 420f, steps = 2)
        drop()
        assertSame(target, sel.slot)
        assertEquals(1, counts()[target.index])
        assertEquals(0, counts()[0])
    }

    @Test
    fun atAnEdgeThePagesMoveOnUnderTheFinger() {
        openWithInk(pages = 4)
        val vp = c.viewport
        take()
        pull(x, vp.height - vp.padBottom - 4f)
        val held = vp.ty
        h.advance(200)
        assertEquals("it waits", held, vp.ty, 0f)
        var last = vp.ty
        repeat(40) {
            h.advance(16)
            assertTrue("only onwards", vp.ty <= last && last - vp.ty <= 0.9f * 1000f * c.density * 0.016f + 1f)
            last = vp.ty
            val at = c.toScreenY(h.slot(), Affine.mapY(sel.live, 0f, (sel.bounds[1] + sel.bounds[3]) / 2))
            assertEquals("it stays under the finger", y - grip, at, 1f)
        }
        assertTrue("${held - last} px", held - last > 200f)
        do { last = vp.ty; h.advance(16) } while (vp.ty != last)
        assertSame("at the end of the notebook", h.slot(3), travel.target)
        h.advance(500)
        assertFalse("a finger that rests there asks for nothing", waitsForAFrame())
        pull(x, vp.padTop + 4f)
        h.advance(500)
        assertTrue("the other way they go again", vp.ty > last && waitsForAFrame())
        pull(x, vp.height - vp.padBottom - 4f)
        repeat(100) { h.advance(16) }
        assertEquals(last, vp.ty, 1f)
        drop()
        assertSame(h.slot(3), sel.slot)
        assertEquals(listOf(0, 0, 0, 1), counts())
        assertFalse("the page lies where it may", vp.isOutOfBounds())
        undo()
        assertEquals(listOf(1, 0, 0, 0), counts())
        assertTrue("and is shown again", c.isPageVisible(h.slot(0)))
    }

    @Test
    fun pagesSideBySideMoveSideways() {
        openWithInk(pages = 3, mode = ScrollMode.HORIZONTAL, at = 480f to 300f)
        val vp = c.viewport
        take()
        pullTo(1, 200f, 300f)
        assertSame(h.slot(1), travel.target)
        pull(vp.width - 5f, y)
        val held = vp.tx
        repeat(80) { h.advance(16) }
        assertTrue("${held - vp.tx} px", held - vp.tx > 200f)
        pull(vp.width / 2f, y)
        val index = travel.target!!.index
        drop()
        assertEquals(index, sel.slot?.index)
        assertEquals(1, counts()[index])
        h.advance(1_000)
        h.settle()
        assertFalse("no page is left half way", c.animator.isBetweenPages())
    }

    /** A board has no end: whatever is pulled there lies where it was let go. */
    @Test
    fun onAWhiteboardItLiesWhereItIsLetGo() {
        open(pages = 1, type = DocumentType.WHITEBOARD)
        h.advance(100)
        write(0f, 0f)
        lasso()
        h.advance(20_000)
        select()
        val before = place()
        take()
        pull(20f, 20f)
        val (dx, dy) = sel.live[4] to sel.live[5]
        repeat(60) { h.advance(16) }
        assertEquals("the board stands", dx, sel.live[4], 0f)
        drop()
        assertPlace("free", before[0] + dx, before[1] + dy, before[2] + dx, before[3] + dy)
        undo()
        select()
        assertPlace("one step", before[0], before[1], before[2], before[3])
    }

    /** Between two pages of a book, where the paper is a picture, and on a phone, where a page is wider than half the view. */
    @Test
    @Config(qualifiers = Devices.PHONE)
    fun inABookOnAPhone() {
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, index, canvas -> Backdrops.printedPage(canvas, bar = index == 1) })
        open(pages = 1) {
            runBlocking { repeat(2) { app.pages.addPage(docId, position = it + 1, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE), pdf = PdfBackground("buch.pdf", it)) } }
        }
        lookBetween(index = 2, scale = 0.6f)
        waitUntil(message = "the pages of the book") { h.advance(16); h.slot(1).engine != null && h.slot(2).engine != null }
        val id = page(1) { page -> RealInk.line(page, NativeEngine.BRUSH_BALLPOINT, 0xFFD02020.toInt(), 4f, 200f, 760f, 300f, 790f) }
        lasso()
        h.advance(20_000)
        select(id, index = 1)
        val time = NativeEngine.elementTime(h.slot(1).engine!!.handle, id)
        take()
        pullTo(2, 300f, 45f)
        assertSame(h.slot(2), travel.target)
        drop()
        assertEquals(listOf(0, 0, 1), counts())
        assertEquals("the ink it had", 0xFFD02020.toInt(), NativeEngine.selectionStrokeStyle(h.slot(2).engine!!.handle, FloatArray(4)))
        assertEquals(time, NativeEngine.elementTime(h.slot(2).engine!!.handle, NativeEngine.elementIds(h.slot(2).engine!!.handle)[0]))
        undo()
        assertEquals(listOf(0, 1, 0), counts())
    }

    private fun waitsForAFrame() = CanvasEditorController::class.java.getDeclaredField("frameScheduled").run { isAccessible = true; getBoolean(c) }

    /** Writes on the page [index]; the element that was made. */
    private fun page(index: Int, write: (Long) -> Unit): Long {
        val handle = h.slot(index).engine!!.handle
        write(handle)
        c.applied(h.slot(index), floatArrayOf(0f, 0f, 595f, 842f), 1)
        return NativeEngine.elementIds(handle).last()
    }

    /** On the disk it goes back to where it was, and so it does on the screen. */
    @Test
    fun whatCannotBeWrittenGoesBack() {
        openWithInk()
        c.colors = c.colors.copy(inkOnLight = 0xFF3030FF.toInt(), ink = 0xFF3030FF.toInt())
        val before = place()
        val ink = seen()
        runBlocking { app.pageStore.flushAll() }
        val messages = ArrayList<String>()
        c.scope.launch { c.events.collect { if (it is EditorEvent.Message) messages += it.text } }
        take()
        pullTo(1, 300f, 200f)
        // where the note of what is between two pages goes there is no room for a file
        val note = File(app.files.pageFile(docId, h.slot(1).id).parentFile!!.parentFile!!.parentFile!!, ArrivalNotes.FILE_NAME)
        assertFalse(note.exists())
        File(note, "in the way").mkdirs()
        h.lift()
        watch(ink, "not written")
        note.deleteRecursively()
        assertEquals(listOf(1, 0), counts())
        assertSame("selected as before", h.slot(0), sel.slot)
        assertPlace("where it was", before[0], before[1], before[2], before[3], 0f)
        assertEquals(listOf(c.context.getString(R.string.room_not_saved)), messages)
        take()
        pullTo(1, 300f, 200f)
        drop()
        assertEquals("and then it works", listOf(0, 1), counts())
    }

    /** Undo that is pressed while it is being written means this step. */
    @Test
    fun undoIsPressedAtOnce() {
        openWithInk()
        take()
        pullTo(1, 300f, 200f)
        h.lift()
        c.undo()
        rest()
        assertEquals(listOf(1, 0), counts())
        redo()
        assertEquals(listOf(0, 1), counts())
    }

    /** Somebody writes at once where it is about to land: the ink of the pen goes before a selection. */
    @Test
    fun thePenGoesOnWritingMeanwhile() {
        openWithInk()
        tools { it.copy(active = Tool.PEN) }
        select()
        take()
        pullTo(1, 300f, 200f)
        h.lift()
        h.stroke(trace(100f, 40f, 200f, 40f), index = 1)
        rest()
        assertEquals(listOf(0, 2), counts())
        c.undo()
        rest()
        c.undo()
        rest()
        assertEquals("both steps went back", listOf(1, 0), counts())
    }

    @Test
    fun whatIsSelectedKeepsWhatItIs() {
        open(papers = listOf(PaperColors.WHITE, 0xFF000000.toInt()))
        lookBetween()
        write(60f, 640f)
        tools { it.withPen(PenConfig(0xFF1F1F1F.toInt(), 5f)) }
        val adapts = NativeEngine.elementIds(h.handle)[0]
        write(160f, 640f)
        val exact = (NativeEngine.elementIds(h.handle).toList() - adapts).single()
        lasso()
        h.advance(20_000)
        select(exact)
        c.setSelectionAdapts(false)
        c.clearSelection()
        val picture = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00A050.toInt()) }
        Backdrops.save(app, docId, "bild.png", picture)
        val payload = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "bild.png", crop = listOf(0.25f, 0f, 1f, 0.5f)))
        box(NativeEngine.KIND_IMAGE, payload, 260f, 640f, 60f, 20f)
        text("Zug", 360f, 640f, 80f, 24f)
        screen()
        val json = NativeEngine.elementsJson(h.handle, NativeEngine.KIND_ALL)
        val times = NativeEngine.elementIds(h.handle).map { NativeEngine.elementTime(h.handle, it) }
        select()
        take()
        pullTo(1, 300f, 200f)
        h.lift()
        rest()
        assertEquals(listOf(0, 4), counts())
        val there = h.slot(1).engine!!.handle
        assertEquals("written when they were", times, NativeEngine.elementIds(there).map { NativeEngine.elementTime(there, it) })
        fun payloads(json: String) = Regex("\"payload\":(\".*?[^\\\\]\"|\\{.*?\\})").findAll(json).map { it.value }.toList()
        assertEquals("image and text as they were", payloads(json).sorted(), payloads(NativeEngine.elementsJson(there, NativeEngine.KIND_ALL)).sorted())
        c.clearSelection()
        val bmp = screen()
        fun ink(l: Float): Int = h.countPixels(bmp, l - 6f, 170f, l + 70f, 235f, 1) { it and 0xFF > 200 && it shr 16 and 0xFF > 200 }
        val left = 300f - (440f - 60f) / 2
        assertTrue("black ink is white on black paper", ink(left) > 100)
        assertEquals("exact black stays black", 0, ink(left + 100f))
    }

    /** Text of the page is part of the paper: what is written on it goes, and it stays. */
    @Test
    fun pageTextStaysWhereItIs() {
        open()
        c.startPageText()
        h.view.let { v -> (0 until v.childCount).map(v::getChildAt).filterIsInstance<EditText>().first() }.text.append("Der freie Fall")
        h.idle()
        c.finishTextEditing()
        rest()
        lookBetween()
        write(200f, 700f)
        lasso()
        h.advance(20_000)
        assertEquals(listOf(2, 0), counts())
        select()
        assertEquals("only the ink", 1, sel.count)
        take()
        pullTo(1, 300f, 200f)
        drop()
        assertEquals(listOf(1, 1), counts())
        assertEquals("the text is where it was", 1, NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_TEXT))
        undo()
        assertEquals(listOf(2, 0), counts())
    }
}
