package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.Figures
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What the pen does without another tool: it scribbles ink out, and what it goes around it selects. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class PenGesturesE2ETest : PenGesturesBase() {
    /** The notebook is closed and opened again: what is there now has been read from its files. */
    private fun reopen() {
        ShadowChoreographer.setPaused(false)
        val page = h.slot().id
        h.close()
        waitUntil(message = "the page is given back") { h.advance(16); !app.pageStore.isOpen(page) }
        runBlocking { app.pageStore.awaitClosed() }
        harness = null
        harness = CanvasHarness(app, docId)
        beat()
    }

    /** A page farther down with the word (or [content]) on it is shown, and [act] happens before the page is there. */
    private fun whileItLoads(content: (Long) -> Unit = { PenHand.write(it, word, 100f, 220f, SIZE) }, act: (y: Float) -> Unit): PageSlot {
        val last = runBlocking {
            repeat(7) { app.pages.addPage(docId) }
            app.pages.getPages(docId)[6]
        }
        RealInk.fill(app, docId, last.id, content)
        waitUntil(message = "pages") { h.advance(16); h.controller.slots.size == 8 }
        val gate = CountDownLatch(1)
        try {
            h.controller.beforeAcquire = { gate.await(20, TimeUnit.SECONDS) }
            h.controller.scrollToPage(6, animate = false)
            // the pen writes in pt of the first page
            act(h.controller.toPageY(h.slot(), h.sy(0f, 6)))
            assertNull("still loading", h.slot(6).engine)
        } finally {
            gate.countDown()
        }
        waitUntil(message = "the page is there") { h.slot(6).engine != null }
        return h.slot(6)
    }

    private fun down(pts: List<Pt>, by: Float) = pts.map { it.copy(y = it.y + by) }

    // ------------------------------------------------------------------ scribbling out

    @Test
    fun aWordIsScribbledOutAndComesBackInTwoSteps() {
        open()
        h.configure(settings = { it.copy(hapticFeedback = true) })
        write()
        assertEquals(letters, h.count())
        go(scratch)
        lift(scratch.last())
        assertEquals("the word and the scratch are gone", 0, h.count())
        assertEquals(Tick.SNAP.constant(), felt())
        assertEquals(0, h.countPixels(h.renderPages(), 90f, 190f, 200f, 240f) { isDark(it) })

        h.controller.undo()
        assertEquals("the word is back, and the scratch lies on it as ink", letters + 1, h.count())
        h.controller.undo()
        assertEquals("the scratch has gone as well", letters, h.count())
        assertTrue(h.countPixels(h.renderPages(), 90f, 190f, 200f, 240f) { isDark(it) } > 50)
        h.controller.redo()
        assertEquals(letters + 1, h.count())
        h.controller.redo()
        assertEquals(0, h.count())
        assertFalse(h.controller.canRedo.value)
    }

    /** A rectangle with a rest at every corner: each side of it stays, and the last rest is about all of them. */
    @Test
    fun aRestOnTheWaySwallowsNothing() {
        open()
        val corners = listOf(Pt(300f, 300f), Pt(480f, 300f), Pt(480f, 420f), Pt(300f, 420f), Pt(300f, 300f))
        fun assertAllOfIt() {
            val b = FloatArray(4).also { NativeEngine.pageContentBounds(h.handle, it) }
            assertArrayEquals("all of its sides", floatArrayOf(300f, 300f, 480f, 420f), b, 4f)
        }
        for (isHeldAtTheEnd in listOf(false, true)) {
            for ((a, b) in corners.zipWithNext()) {
                val side = trace(a.x, a.y, b.x, b.y, step = 1f / glass)
                if (a === corners[0]) go(side) else side.drop(1).forEach(::move)
                if (b !== corners.last() || isHeldAtTheEnd) h.advance(600)
            }
            lift(corners.last())
            assertEquals(1, h.count())
            assertAllOfIt()
            h.controller.undo()
            if (isHeldAtTheEnd) {
                assertEquals("the line as it was drawn", 1, h.count())
                assertAllOfIt()
                h.controller.undo()
            }
            assertEquals(0, h.count())
            h.advance(1000)
        }
    }

    @Test
    fun aScribbleTakesTheWordAlsoWhenThePenRestsAtItsEnd() {
        open()
        write()
        go(scratch)
        h.advance(700)
        lift(scratch.last())
        assertEquals(0, h.count())
        h.controller.undo()
        assertEquals("it was ink and never a shape", letters + 1, h.count())
        assertEquals(0L, scratch.last().let { NativeEngine.figureAt(h.handle, it.x, it.y, 5f) })
    }

    @Test
    fun itIsOnTheDiskWithoutAnythingElseHappening() {
        open()
        write()
        reopen()
        assertEquals(letters, h.count())
        go(scratch)
        lift(scratch.last())
        reopen()
        assertEquals("the word does not come back", 0, h.count())
    }

    @Test
    fun itIsExplainedTheFirstTimeOnly() {
        open()
        write()
        go(scratch)
        lift(scratch.last())
        assertEquals(1, events.count { it is EditorEvent.ScratchedOut })
        assertEquals(h.controller.history.next(undo = true)!!.number, (events.single { it is EditorEvent.ScratchedOut } as EditorEvent.ScratchedOut).step)
        waitUntil(message = "it is remembered") { app.settings.settings.value.scratchExplained }
        h.advance(1000)
        write()
        go(scratch)
        lift(scratch.last())
        assertEquals(0, h.count())
        assertEquals(1, events.count { it is EditorEvent.ScratchedOut })
    }

    @Test
    fun itStaysInkWhereItIsNotMeant() {
        open()
        write()
        fun stays(what: String) {
            val before = h.count()
            go(scratch)
            lift(scratch.last())
            assertEquals(what, before + 1, h.count())
            h.controller.undo()
            assertEquals(what, before, h.count())
            h.advance(1000)
        }
        tools { it.copy(scratchToErase = false) }
        stays("it is switched off")
        tools { it.copy(scratchToErase = true, penStyle = PenStyle.PENCIL) }
        stays("a pencil shades")
        tools { it.copy(penStyle = PenStyle.BALLPOINT, active = Tool.HIGHLIGHTER) }
        stays("a highlighter goes over words")
        tools { it.copy(active = Tool.SHAPE, shapeKind = ShapeKind.LINE) }
        stays("a line is a line")
        tools { it.copy(active = Tool.PEN) }
        for (style in listOf(PenStyle.BALLPOINT, PenStyle.FOUNTAIN, PenStyle.FELT)) {
            tools { it.copy(penStyle = style) }
            go(scratch)
            lift(scratch.last())
            assertEquals("$style", 0, h.count())
            h.controller.undo()
            h.controller.undo()
            h.advance(1000)
        }
    }

    @Test
    fun nothingIsScribbledOutWhileReading() {
        open()
        write()
        h.controller.readOnly = true
        go(scratch)
        lift(scratch.last())
        assertEquals(letters, h.count())
    }

    @Test
    fun aScratchThatWasDrawnBeforeItsPageWasThere() {
        open()
        val page = whileItLoads { y ->
            go(down(scratch, y))
            lift(down(scratch, y).last())
        }
        assertEquals(0, h.count(index = page.index))
        assertFalse("nothing is shown of what the hand did a while ago", h.controller.effects.isRunning)
        h.controller.undo()
        assertEquals(letters + 1, h.count(index = page.index))
    }

    @Test
    fun aFigureIsTappedBeforeItsPageIsThere() {
        open()
        h.configure(settings = { it.withFingersDrawing(true) })
        val page = whileItLoads({ Figures.put(it, NativeEngine.SHAPE_LINE, black, 100f, 220f, 300f, 220f) }) { y ->
            h.press(h.sx(200f), h.sy(y + 220f))
            h.advance(40)
            h.lift()
        }
        h.advance(100)
        assertEquals("no dot", 1, h.count(index = page.index))
        assertSame(page, h.controller.selectionState.slot)
        assertFalse(h.controller.canUndo.value)
    }

    @Test
    fun thePenMayRestSinceBeforeThePageWasThere() {
        open()
        lateinit var end: Pt
        val page = whileItLoads { y ->
            go(down(loop(), y))
            end = down(loop(), y).last()
        }
        h.advance(1100)
        assertEquals(letters, h.controller.selectionState.count)
        lift(end)
        assertEquals("no ink", letters, h.count(index = page.index))
    }

    /** Four lines of words, and a scribble through all of them. */
    private fun much(): List<Pt> {
        val width = HandLettering.width(word, SIZE)
        for (line in 0 until 4) for (k in 0 until 7) PenHand.write(h.handle, word, 60f + k * (width + 8f), 220f + 26f * line, SIZE)
        h.controller.applied(h.slot(), floatArrayOf(50f, 180f, 595f, 320f), 28 * letters)
        h.renderPages()
        assertEquals(28 * letters, h.count())
        assertTrue("more than is decided at once", 28 * HandLettering.strokes(word, 100f, 220f, SIZE).sumOf { it.xs.size } > 4000)
        val r = 60f + 7 * (width + 8f)
        val corners = FloatArray(26) { i -> if (i % 2 == 0) (if (i % 4 == 0) 56f else r) else 194f + 106f * (i / 2) / 12 }
        return trace(*corners, step = 5f / glass)
    }

    /** Whatever is decided beside the main thread waits until [act] is done. */
    private fun beforeItIsDecided(act: () -> Unit) {
        val gate = CountDownLatch(1)
        val threads = maxOf(2, Runtime.getRuntime().availableProcessors())
        val taken = CountDownLatch(threads)
        repeat(threads) {
            CoroutineScope(Dispatchers.Default).launch {
                taken.countDown()
                gate.await(20, TimeUnit.SECONDS)
            }
        }
        assertTrue(taken.await(20, TimeUnit.SECONDS))
        try {
            act()
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun moreInkThanCanBeLookedAtBetweenTwoFramesGoesAMomentLater() {
        open()
        val all = much()
        val ink = h.count()
        go(all)
        beforeItIsDecided {
            lift(all.last())
            assertEquals("all of it stays until then", ink + 1, h.count())
        }
        waitUntil(message = "it is decided") { h.advance(8); h.count() == 0 }
        assertEquals(1, events.count { it is EditorEvent.ScratchedOut })
        waitUntil(message = "it fades") { h.renderPages(); h.controller.isRenderIdle }
        h.controller.undo()
        assertEquals("as everywhere", ink + 1, h.count())
        h.controller.undo()
        assertEquals(ink, h.count())
    }

    @Test
    fun thePenWritesOnWhileItIsDecided() {
        open()
        val all = much()
        val ink = h.count()
        go(all)
        h.pen(MotionEvent.ACTION_UP, all.last())
        val line = trace(100f, 500f, 180f, 500f)
        h.pen(MotionEvent.ACTION_DOWN, line.first())
        waitUntil(message = "it is decided") { h.idle(); h.count() == 0 }
        assertFalse("nothing runs beside the pen", h.controller.effects.isRunning)
        for (p in line.drop(1)) move(p)
        lift(line.last())
        assertEquals(1, h.count())
        h.controller.undo()
        h.controller.undo()
        assertEquals("the line, and then the scratch", ink + 1, h.count())
    }

    @Test
    fun whatWasTakenBackMeanwhileStays() {
        open()
        val all = much()
        val ink = h.count()
        go(all)
        beforeItIsDecided {
            h.pen(MotionEvent.ACTION_UP, all.last())
            h.controller.undo()
            assertEquals("the scribble is gone", ink, h.count())
        }
        waitUntil(message = "it is decided") { h.idle(); h.controller.gestures.isIdle }
        assertEquals(ink, h.count())
        assertTrue(h.controller.canRedo.value)
    }

    /** The system takes the pen away, or calls it a mistake afterwards: what is drawn stays, and nothing goes for it. */
    @Test
    fun aScribbleTheSystemTakesAwayDeletesNothing() {
        open()
        val ends = listOf<Pair<String, (Pt) -> Unit>>(
            "taken away" to { p -> h.pen(MotionEvent.ACTION_CANCEL, p) },
            "a mistake" to { p -> h.pen(MotionEvent.ACTION_UP, p, flags = MotionEvent.FLAG_CANCELED) },
        )
        for ((what, end) in ends) {
            write()
            val before = NativeEngine.elementIds(h.handle).toList()
            go(scratch)
            end(scratch.last())
            waitUntil(message = "nothing is decided any more") { h.idle(); h.controller.gestures.isIdle }
            assertTrue("$what: ${h.count()}", NativeEngine.elementIds(h.handle).toList().containsAll(before))
            while (h.controller.canUndo.value) h.controller.undo()
            assertEquals(0, h.count())
            h.advance(1000)
        }
        write()
        go(scratch)
        lift(scratch.last())
        assertEquals("the next one is one again", 0, h.count())
    }

    @Test
    fun undoUnderAScribbleTakesTheScribble() {
        open()
        write()
        go(scratch)
        h.controller.undo()
        h.idle()
        assertEquals("the word stays", letters, h.count())
        lift(scratch.last())
        h.advance(800)
        assertEquals(letters, h.count())
        while (h.controller.canUndo.value) h.controller.undo()
        assertEquals(0, h.count())
    }

    /** What was selected in the moment in which it was decided about it leaves no frame around nothing. */
    @Test
    fun whatIsSelectedWhileItIsDecidedIsSelectedNoMore() {
        open()
        val all = much()
        go(all)
        beforeItIsDecided {
            h.pen(MotionEvent.ACTION_UP, all.last())
            h.controller.selectAllOnCurrentPage()
            assertTrue(h.controller.selectionState.count > 0)
        }
        waitUntil(message = "it is decided") { h.idle(); h.controller.gestures.isIdle }
        assertEquals(0, h.count())
        assertNull(h.controller.selectionState.slot)
        assertNull(h.controller.selection.value)
    }

    @Test
    fun zoomedInItFadesWithoutAJump() {
        open()
        write()
        h.pinch(h.sx(130f), h.sy(212f), 200f, 700f)
        h.advance(600)
        h.renderPages()
        val close = PenHand.scratch(98f, end, 205f, 220f, glass, runs = 7)
        h.advance(1000)
        go(close)
        val whole = ink(101f, 200f, end - 1f, 225f)
        lift(close.last())
        assertEquals(0, h.count())
        val seen = ArrayList<Long>()
        while (h.controller.effects.isRunning || seen.isEmpty()) {
            seen += ink(101f, 200f, end - 1f, 225f)
            h.advance(16)
            Thread.sleep(3)
            assertTrue("it comes to an end", seen.size < 200)
        }
        for (k in 1 until seen.size) assertTrue("it only goes: $seen", seen[k] <= seen[k - 1] + whole / 100)
        assertEquals("all of it is there at first: $seen", whole.toFloat(), seen.first().toFloat(), 0.03f * whole)
    }

    @Test
    fun onAWhiteboardItIsTheSame() {
        open {
            docId = runBlocking { app.library.createDocument(DocumentType.WHITEBOARD, "Tafel", spec = PageSpec(0f, 0f, PaperTemplate.BLANK, PaperColors.WHITE)) }.id
            harness = CanvasHarness(app, docId)
        }
        val r = -150f + HandLettering.width(word, SIZE)
        write(-150f, -60f)
        val loop = loop(l = -162f, t = -90f, r = r + 12f, b = -46f)
        go(loop)
        h.advance(1070)
        assertEquals(letters, h.controller.selectionState.count)
        lift(loop.last())
        assertEquals("no ink", letters, h.count())
        h.controller.clearSelection()
        h.advance(1000)
        val scratch = PenHand.scratch(-154f, r, -85f, -59f, glass)
        go(scratch)
        lift(scratch.last())
        assertEquals(0, h.count())
        h.controller.undo()
        assertEquals(letters + 1, h.count())
    }

    // ------------------------------------------------------------------ how it goes

    /** What is dark in the area of the word on the screen, from 0 (paper) on. */
    private fun ink(l: Float = 90f, t: Float = 195f, r: Float = 200f, b: Float = 230f): Long {
        val bmp = h.screenNow()
        var sum = 0L
        for (y in h.sy(t).toInt()..h.sy(b).toInt()) for (x in h.sx(l).toInt()..h.sx(r).toInt()) sum += 255 - Color.green(bmp.getPixel(x, y))
        return sum
    }

    /** What is on the screen in the area of the word and is not in the picture [empty]. */
    private fun unlike(empty: Bitmap): Long {
        val bmp = h.screenNow()
        var sum = 0L
        for (y in h.sy(195f).toInt()..h.sy(230f).toInt()) for (x in h.sx(90f).toInt()..h.sx(200f).toInt()) {
            sum += abs(Color.green(bmp.getPixel(x, y)) - Color.green(empty.getPixel(x, y)))
        }
        return sum
    }

    @Test
    fun onASheetThatIsDarkInPartsItFadesInItsTwoColours() {
        open { openPdf { it.drawRect(130f, 0f, 595f, 842f, Paint().apply { color = 0xFF202020.toInt() }) } }
        screen()
        val empty = h.screenNow()
        write()
        screen()
        go(scratch)
        val whole = unlike(empty)
        assertTrue("dark ink on the light half", isDark(at(h.screenNow(), 97f, 203f)))
        lift(scratch.last())
        val seen = ArrayList<Long>()
        while (h.controller.effects.isRunning || seen.isEmpty()) {
            seen += unlike(empty)
            h.advance(16)
            Thread.sleep(3)
            assertTrue("it comes to an end", seen.size < 200)
        }
        assertEquals(0L, unlike(empty))
        for (k in 1 until seen.size) {
            assertTrue("it only goes: $seen", seen[k] <= seen[k - 1] + whole / 100)
            assertTrue("nothing goes at once: $seen", seen[k - 1] - seen[k] < whole / 3)
        }
        assertEquals("all of it is there at first: $seen", whole.toFloat(), seen.first().toFloat(), 0.03f * whole)
    }

    @Test
    fun wordAndScratchFadeAsOne() {
        open()
        write()
        h.stroke(trace(300f, 203f, 330f, 221f))
        h.renderPages()
        val before = ink()
        val beside = ink(290f, 195f, 340f, 230f)
        go(scratch)
        val whole = ink()
        assertTrue("$whole > $before", whole > before)
        lift(scratch.last())
        val seen = ArrayList<Pair<Long, Long>>()
        val start = android.os.SystemClock.uptimeMillis()
        while (h.controller.effects.isRunning || seen.isEmpty()) {
            seen += android.os.SystemClock.uptimeMillis() - start to ink()
            assertEquals("what stays is not touched", beside, ink(290f, 195f, 340f, 230f))
            h.advance(16)
            Thread.sleep(3)
            assertTrue("it comes to an end", seen.size < 200)
        }
        assertEquals(0L, ink())
        assertEquals("all of it is there at first", whole.toFloat(), seen.first().second.toFloat(), 0.02f * whole)
        for (k in 1 until seen.size) assertTrue("it only goes: $seen", seen[k].second <= seen[k - 1].second + whole / 100)
        val steps = seen.map { it.second }.distinct()
        assertTrue("in many small steps: $seen", steps.size >= 7)
        for (k in 1 until seen.size) assertTrue("nothing goes at once: $seen", seen[k - 1].second - seen[k].second < whole / 3)
    }

    @Test
    fun thePenThatComesBackEndsTheFade() {
        open()
        write()
        go(scratch)
        lift(scratch.last())
        waitUntil(message = "it fades") { h.renderPages(); h.controller.effects.isRunning && h.controller.isRenderIdle }
        h.advance(48)
        val line = trace(100f, 215f, 180f, 215f)
        h.pen(MotionEvent.ACTION_DOWN, line.first())
        assertFalse("nothing runs beside the pen", h.controller.effects.isRunning)
        for (p in line.drop(1)) move(p)
        lift(line.last())
        assertEquals(1, h.count())
        val b = FloatArray(4)
        NativeEngine.pageContentBounds(h.handle, b)
        assertEquals("from its first point on", 100f, b[0], 1.5f)
    }

    @Test
    fun undoWhileItFadesShowsTheWord() {
        open()
        write()
        val whole = ink()
        go(scratch)
        lift(scratch.last())
        h.advance(48)
        h.controller.undo()
        h.controller.undo()
        assertFalse(h.controller.effects.isRunning)
        h.renderPages()
        assertEquals("the word is as it was", whole, ink())
    }

    @Test
    fun withoutMotionItIsGoneAtOnce() {
        open()
        h.controller.motionAllowed = { false }
        write()
        go(scratch)
        lift(scratch.last())
        assertFalse(h.controller.effects.isRunning)
        h.renderPages()
        assertEquals(0L, ink())
    }

    // ------------------------------------------------------------------ circle and hold

    @Test
    fun restingMakesACleanShapeAsBefore() {
        open()
        h.configure(settings = { it.copy(hapticFeedback = true) })
        write()
        val loop = loop()
        go(loop)
        h.advance(470)
        assertEquals(Tick.SNAP.constant(), felt())
        assertNull("only a longer rest selects", h.controller.selectionState.slot)
        lift(loop.last())
        assertEquals(letters + 1, h.count())
        assertNull(h.controller.selectionState.slot)
        h.controller.undo()
        assertEquals("the line as it was drawn", letters + 1, h.count())
        h.controller.undo()
        assertEquals(letters, h.count())
    }

    @Test
    fun restingOnSelectsWhatIsInsideAndLeavesNoInk() {
        open()
        h.configure(settings = { it.copy(hapticFeedback = true) })
        write()
        val step = h.controller.history.latest
        val loop = loop()
        go(loop)
        h.advance(1070)
        val sel = h.controller.selectionState
        assertSame(h.slot(), sel.slot)
        assertEquals(letters, sel.count)
        assertEquals(HapticFeedbackConstants.LONG_PRESS, felt())
        assertEquals("no ink", letters, h.count())
        assertEquals("no step", step, h.controller.history.latest)
        assertEquals(Tool.PEN, h.controller.toolState.value.active)
        h.advance(3000)
        lift(loop.last())
        assertEquals("it stays selected", letters, sel.count)
        assertEquals(step, h.controller.history.latest)
        assertFalse(h.controller.isDrawing.value)

        // the next stroke beside it closes the selection and writes, from its first point on
        h.advance(500)
        val line = trace(300f, 400f, 380f, 400f)
        go(line)
        assertNull(sel.slot)
        lift(line.last())
        assertEquals(letters + 1, h.count())
        val b = FloatArray(4)
        NativeEngine.pageContentBounds(h.handle, b)
        h.controller.undo()
        assertEquals(letters, h.count())
        h.controller.redo()
        assertTrue(NativeEngine.elementHit(h.handle, 300f, 400f, 0.8f, NativeEngine.KIND_STROKE) != 0L)
    }

    @Test
    fun withoutLiftingThePenPullsItAlong() {
        open()
        write()
        val step = h.controller.history.latest
        val before = FloatArray(4).also { NativeEngine.pageContentBounds(h.handle, it) }
        val loop = loop()
        go(loop)
        h.advance(1070)
        val at = loop.last()
        // a hand trembles
        move(Pt(at.x + 1f, at.y - 1f))
        assertTrue(Affine.isIdentity(h.controller.selectionState.live))
        for (p in trace(at.x, at.y, at.x + 60f, at.y + 200f)) move(p)
        assertFalse(Affine.isIdentity(h.controller.selectionState.live))
        lift(Pt(at.x + 60f, at.y + 200f))
        val after = FloatArray(4).also { NativeEngine.pageContentBounds(h.handle, it) }
        val slop = 6f * h.controller.density / h.controller.viewport.scale
        assertEquals(60f, after[0] - before[0], slop)
        assertEquals(200f, after[1] - before[1], slop + 0.5f)
        assertEquals("one step", step + 1, h.controller.history.latest)
        assertEquals("it stays selected", letters, h.controller.selectionState.count)
        h.controller.undo()
        NativeEngine.pageContentBounds(h.handle, after)
        assertEquals(before[1], after[1], 0.01f)
        assertEquals(letters, h.count())
    }

    @Test
    fun aFreeLoopSelectsLikeAnyOther() {
        open()
        tools { it.copy(lassoMode = LassoMode.RECTANGLE) }
        write()
        // around the word with a bay at the top and one at the side
        val bean = PenHand.bean(88f, 186f, end + 14f, 240f)
        go(bean)
        h.advance(470)
        assertNull("the first rest does the same for every line", h.controller.selectionState.slot)
        h.advance(600)
        assertEquals("shape: ${h.count()}", letters, h.controller.selectionState.count)
        lift(bean.last())
        assertEquals(letters, h.count())
    }

    @Test
    fun aLoopAroundNothingStaysWhatItIs() {
        open()
        write()
        val shape = loop(l = 300f, t = 400f, r = 400f, b = 450f)
        go(shape)
        h.advance(1500)
        assertNull(h.controller.selectionState.slot)
        lift(shape.last())
        assertEquals("a clean shape", letters + 1, h.count())
        h.advance(1000)
        val bean = PenHand.bean(300f, 500f, 400f, 560f)
        go(bean)
        h.advance(1500)
        lift(bean.last())
        assertEquals("ink", letters + 2, h.count())
        assertNull(h.controller.selectionState.slot)
    }

    @Test
    fun aShapeThatWasPulledLargerStaysAShape() {
        open()
        write()
        val loop = loop()
        go(loop)
        h.advance(470)
        val at = loop.last()
        // as a hand pulls: one that goes on as briskly as it has drawn draws on
        for (p in trace(at.x, at.y, at.x + 40f, at.y + 30f, step = 0.8f)) move(p)
        h.advance(1500)
        assertNull("the hand is busy with the shape", h.controller.selectionState.slot)
        lift(Pt(at.x + 40f, at.y + 30f))
        assertEquals(letters + 1, h.count())
    }

    @Test
    fun whenTheHoldIsSwitchedOffAStrokeStaysAStroke() {
        open()
        write()
        tools { it.copy(holdToShape = false) }
        val loop = loop()
        go(loop)
        h.advance(1500)
        assertNull(h.controller.selectionState.slot)
        lift(loop.last())
        assertEquals(letters + 1, h.count())
    }

    @Test
    fun whatTheSystemTakesAwayMovesNothing() {
        open()
        write()
        val before = FloatArray(4).also { NativeEngine.pageContentBounds(h.handle, it) }
        val step = h.controller.history.latest
        val loop = loop()
        go(loop)
        h.advance(1070)
        val at = loop.last()
        for (p in trace(at.x, at.y, at.x, at.y + 100f)) move(p)
        h.pen(MotionEvent.ACTION_CANCEL, Pt(at.x, at.y + 100f))
        h.idle()
        val after = FloatArray(4).also { NativeEngine.pageContentBounds(h.handle, it) }
        assertEquals(before.toList(), after.toList())
        assertEquals(step, h.controller.history.latest)
        assertFalse(h.controller.isDrawing.value)
    }

    @Test
    fun theLineClosesRoundTheCatchAndEndsAsItsFrame() {
        open()
        write()
        val loop = loop()
        go(loop)
        h.advance(1068)
        assertTrue("the line is on its way", h.controller.effects.isRunning)
        h.advance(250)
        assertFalse(h.controller.effects.isRunning)
        lift(loop.last())
        assertEquals(letters, h.controller.selectionState.count)
    }

    // ------------------------------------------------------------------ shapes glide

    @Test
    fun aShapeGlidesIntoPlaceAndIsExactWhenThePenIsLifted() {
        open()
        val loop = loop()
        go(loop)
        h.advance(440)
        val drawn = h.renderOverlay()
        // the hold is recognised between two frames
        val pictures = ArrayList<Bitmap>()
        repeat(30) {
            h.advance(8)
            pictures += h.renderOverlay()
        }
        assertTrue("it begins as it was drawn", pictures.first().sameAs(drawn) || pictures[1].sameAs(drawn) || pictures[2].sameAs(drawn))
        val ways = pictures.zipWithNext().count { (a, b) -> !a.sameAs(b) }
        assertTrue("it goes there step by step ($ways)", ways >= 8)
        assertTrue("and is there", pictures[28].sameAs(pictures[29]))
        lift(loop.last())
        assertTrue("what is seen last is what becomes ink", h.countPixels(h.renderPages(), 80f, 180f, 200f, 240f) { isDark(it) } > 50)
        assertEquals(1, h.count())
    }

    @Test
    fun thePenThatIsLiftedOnTheWayLeavesTheExactShape() {
        open()
        fun bounds(rest: Long): List<Float> {
            val loop = loop()
            go(loop)
            h.advance(rest)
            lift(loop.last())
            val b = FloatArray(4).also { NativeEngine.pageContentBounds(h.handle, it) }
            repeat(2) { h.controller.undo() }
            h.advance(1000)
            return b.toList()
        }
        assertEquals("lifted half way", bounds(800), bounds(500))
    }

    @Test
    fun aHandThatTremblesDoesNotEndTheWayToTheShape() {
        open()
        val loop = loop()
        go(loop)
        h.advance(470)
        val at = loop.last()
        val pictures = ArrayList<Bitmap>()
        repeat(12) { i ->
            move(Pt(at.x + 0.3f * (i % 2), at.y))
            pictures += h.renderOverlay()
        }
        val ways = pictures.zipWithNext().count { (a, b) -> !a.sameAs(b) }
        assertTrue("it goes there step by step ($ways)", ways >= 8)
        lift(at)
        assertEquals(1, h.count())
    }

    @Test
    fun thePenThatGoesOnIsFollowedAtOnce() {
        open()
        // what catches at rest would move it once more
        tools { it.copy(snapFigures = false) }
        val loop = loop()
        go(loop)
        h.advance(480)
        val at = loop.last()
        move(Pt(at.x + 30f, at.y + 20f))
        val followed = inkAlone()
        h.advance(400)
        assertTrue("nothing of it still glides", followed.sameAs(inkAlone()))
        lift(Pt(at.x + 30f, at.y + 20f))
        assertEquals(1, h.count())
    }

    /** The stroke under the pen without its measures, which take their time to come. */
    private fun inkAlone(): Bitmap {
        h.controller.input.updateWetInk()
        h.controller.marks.hide()
        return h.renderOverlay()
    }

    // ------------------------------------------------------------------ what it costs

    private fun allocated(run: () -> Unit): Long {
        val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
        repeat(3000) { run() }
        val before = threads.currentThreadAllocatedBytes
        repeat(1000) { run() }
        return threads.currentThreadAllocatedBytes - before
    }

    /** Hundreds of times a second while the pen writes, and in every frame of what fades or closes. */
    @Test
    fun nothingIsAllocatedOnTheWay() {
        open()
        write()
        val c = h.controller
        val silent = SilentCanvas()
        go(trace(300f, 400f, 340f, 400f))
        val writing = allocated { c.gestures.move(c.assists.stroke) }
        lift(Pt(340f, 400f))
        assertTrue("$writing bytes in 1000 moves", writing < 1000 * 8)
        h.advance(1000)

        go(scratch)
        lift(scratch.last())
        waitUntil(message = "it fades") { h.renderPages(); c.effects.isRunning && c.isRenderIdle }
        h.advance(48)
        assertTrue(c.effects.isRunning)
        val fading = allocated { c.effects.draw(silent, belowInk = true) }
        assertTrue("$fading bytes in 1000 frames", fading < 1000 * 8)
        h.advance(1000)

        write()
        go(loop())
        h.advance(1068)
        assertTrue(c.effects.isRunning)
        val closing = allocated { c.effects.draw(silent, belowInk = false) }
        assertTrue("$closing bytes in 1000 frames", closing < 1000 * 8)
        lift(loop().last())
    }
}

/** A hand for what the pen does by itself: words, scribbles over them and lines around them. Everything in pt of the page. */
internal object PenHand {
    private const val STRIDE = 5

    /** Writes [text] at x-height [size] with its baseline at ([x], [y]), at [time]; returns the ids of its strokes. */
    fun write(page: Long, text: String, x: Float, y: Float, size: Float, time: Long = 1_700_000_000_000L, ink: Int = 0xFF1F1F1F.toInt(), width: Float = 1.4f, brush: Int = NativeEngine.BRUSH_BALLPOINT): List<Long> {
        val dirty = FloatArray(4)
        return HandLettering.strokes(text, x, y, size).mapIndexed { k, s ->
            val pts = FloatArray(s.xs.size * STRIDE)
            for (i in s.xs.indices) {
                pts[i * STRIDE] = s.xs[i]
                pts[i * STRIDE + 1] = s.ys[i]
                pts[i * STRIDE + 2] = s.ps[i]
                pts[i * STRIDE + 4] = i * 8f
            }
            val stroke = NativeEngine.strokeBegin(page, brush, ink, width, 0f, 0, time + 300L * k)
            NativeEngine.strokeAdd(stroke, pts, s.xs.size, null, 0)
            NativeEngine.strokeEnd(stroke, dirty)
        }
    }

    /** To and fro over the area in [runs] runs, as fast as a hand does it where a pt is [glass] mm: a sample every 8 ms. */
    fun scratch(l: Float, r: Float, t: Float, b: Float, glass: Float, runs: Int = 8): List<Pt> {
        val corners = FloatArray(2 * runs + 2) { i ->
            val k = i / 2
            if (i % 2 == 0) (if (k % 2 == 0) l else r) else t + (b - t) * k / runs
        }
        return trace(*corners, step = 1.9f / glass)
    }

    /** Once around in the area, and a little beyond where it began. */
    fun ellipse(l: Float, t: Float, r: Float, b: Float, points: Int = 60): List<Pt> = List(points + 1) { i ->
        val a = Math.toRadians(-100.0 + 366.0 * i / points)
        Pt((l + r) / 2 + (r - l) / 2 * cos(a).toFloat(), (t + b) / 2 + (b - t) / 2 * sin(a).toFloat())
    }

    /** Around in the area with bays, as nobody would draw a shape. */
    fun bean(l: Float, t: Float, r: Float, b: Float, points: Int = 90): List<Pt> = List(points + 1) { i ->
        val a = Math.toRadians(-60.0 + 356.0 * i / points)
        val k = 1f + 0.13f * sin(3 * a).toFloat() + 0.1f * sin(5 * a + 1).toFloat()
        Pt((l + r) / 2 + (r - l) / 2 * k * cos(a).toFloat(), (t + b) / 2 + (b - t) / 2 * k * sin(a).toFloat())
    }
}
