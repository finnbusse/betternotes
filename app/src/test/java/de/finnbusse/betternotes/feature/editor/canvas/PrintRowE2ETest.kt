package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.PICTURE
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.SIDEWAYS
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.SLIDE
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.TEXT
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.WORKSHEET
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.at
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.marks
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.outlines
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.reads
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImporter
import de.finnbusse.betternotes.feature.library.goodnotes.ImportTally
import de.finnbusse.betternotes.feature.library.goodnotes.ZipSource
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.pdf.PdfTextRow
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The highlighter on the pages of a PDF, on the real canvas with the real engine: what is on the page in the end, and what was read for it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PrintRowE2ETest {
    private lateinit var app: AppContainer
    private var harness: CanvasHarness? = null
    private val h get() = harness!!
    private val worksheet = PrintedPages.rows(WORKSHEET)

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
        PrintedPages.show(app)
    }

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    /** Opens [doc] with the highlighter in the hand; unless [read] is false its first page has been looked at long enough. */
    private fun open(doc: String, read: Boolean = true, tools: (ToolState) -> ToolState = { it }) {
        configure(app, tools = { tools(it.copy(active = Tool.HIGHLIGHTER)) })
        harness = CanvasHarness(app, doc)
        waitUntil(message = "the tools") { h.controller.toolState.value == app.settings.toolState.value }
        if (read) rest()
    }

    /** Nobody touches anything for a second; what there is to read is read. */
    private fun rest() {
        h.advance(500)
        waitUntil(message = "the reading") {
            h.advance(20)
            !h.controller.print.isReading || h.controller.isDrawing.value
        }
        h.advance(500)
    }

    private val mmPerPt get() = glassMmPerPt(h.controller.viewport.scale, h.controller.density)
    private fun hand(seed: Int = 1) = PrintHand(mmPerPt, seed)

    private fun mark(pts: List<Pt>, index: Int = 0, batch: Int = 4, kind: PointerKind = PointerKind.STYLUS, during: (() -> Unit)? = null) =
        h.stroke(pts, kind, batch, PrintHand.STEP_MS, index, during = during)

    private fun handle(index: Int) = h.slot(index).engine!!.handle

    /** The ink of the same samples when nobody but the engine makes something of them. */
    private fun byHand(pts: List<Pt>, index: Int = 0, straighten: Boolean = true): ByteArray {
        val page = NativeEngine.pageOpen(File(app.context.cacheDir, "by-hand-${System.nanoTime()}.bnp").path)
        try {
            val t = h.controller.toolState.value
            val flags = if (straighten) NativeEngine.STROKE_STRAIGHTEN else 0
            val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_HIGHLIGHTER, t.highlighterColor, t.highlighterWidth, app.settings.settings.value.pressureSensitivity, flags, 1)
            val samples = pts.flatMapIndexed { i, p ->
                listOf(h.controller.toPageX(h.slot(index), h.sx(p.x, index)), h.controller.toPageY(h.slot(index), h.sy(p.y, index)), p.pressure, p.tilt, (i * PrintHand.STEP_MS).toFloat())
            }
            NativeEngine.strokeFeed(s, samples.toFloatArray(), pts.size)
            NativeEngine.strokeEnd(s, FloatArray(4))
            return outlines(page)
        } finally {
            NativeEngine.pageClose(page)
        }
    }

    private fun assertOn(row: PdfTextRow, mark: android.graphics.RectF, what: String = "") {
        assertEquals("$what: the upper edge", row.t, mark.top, 0.1f)
        assertEquals("$what: the lower edge", row.b, mark.bottom, 0.1f)
    }

    // ------------------------------------------------------------------- the mark

    @Test
    fun marksLieOnTheirLines() {
        open(PrintedPages.notebook(app, WORKSHEET))
        val lines = listOf(57 to 77, 57 to 110, 57 to 153, 310 to 125, 57 to 202, 64 to 426, 57 to 356, 57 to 570)
        for ((i, place) in lines.withIndex()) {
            val row = worksheet.at(place.first, place.second)
            val hand = hand(i)
            val y = row.middle + hand.gauss(0.5f / mmPerPt)
            mark(hand.draw(hand.usual(), row.l + 1.5f, y, row.r - 2, y))
            val box = marks(h.handle).last()
            assertOn(row, box, "$place")
            // the flat end of the ink is a little outside of its last point
            assertEquals("$place: from the first letter", row.l - 0.15f * row.height, box.left, 0.1f)
            assertEquals("$place: to the last one", row.r + 0.15f * row.height, box.right, 0.1f)
        }
        assertEquals("one stroke is one mark", lines.size, h.count())
    }

    /** What is too short to be looked at on the way: the rest of a word whose mark ended too early, and a small word. */
    @Test
    fun shortStrokesAreMarksTooOnceThePenIsLifted() {
        open(PrintedPages.notebook(app, WORKSHEET))
        val row = worksheet.at(57, 153)
        val edge = 0.15f * row.height
        val way = PrintHand.Way(tremble = 0.05f, noise = 0f, speed = 40f)
        fun mark(from: Float, to: Float) = marks(h.handle).size.also { mark(hand().draw(way, from, row.middle + 1.5f, to, row.middle + 1.5f)) }.let { marks(h.handle)[it] }
        // "Winkel zwischen": the pen is lifted in the middle of the second word
        val stop = row.w[2] + 24
        assertEquals(stop, mark(row.w[0], stop).right - edge, 0.5f)
        // two letters more, and then the last ones
        val on = stop + 1.8f / mmPerPt
        for ((from, to, end) in listOf(Triple(stop, on, on), Triple(row.w[3] - 7, row.w[3] - 1, row.w[3]))) {
            val rest = mark(from, to)
            assertOn(row, rest, "from $from")
            assertEquals("from where the pen came down", from, rest.left + edge, 0.3f)
            assertEquals("as far as it went, or to the end of the word", end, rest.right - edge, 0.3f)
        }
        val i = row.w.indices.step(2).minBy { row.w[it + 1] - row.w[it] }
        val word = mark(row.w[i], row.w[i + 1])
        assertOn(row, word, "a small word")
        assertEquals(row.w[i], word.left + edge, 0.1f)
        assertEquals(row.w[i + 1], word.right - edge, 0.1f)
    }

    /** The number of a task is as high as two lines, the lines to write on are characters of the print. */
    @Test
    fun aTextWithTasksIsMarkedLikeAnyOther() {
        open(PrintedPages.notebook(app, TEXT))
        val rows = PrintedPages.rows(TEXT)
        val number = rows.at(57, 252)
        val task = rows.at(84, 255)
        val way = PrintHand.Way(tremble = 0.1f)
        val onTheLine = hand().draw(way, 90f, 303f, 400f, 304f)
        mark(onTheLine)
        assertArrayEquals("where the answer goes nothing is printed", byHand(onTheLine), outlines(h.handle))
        mark(hand().draw(way, number.l + 1, task.middle + 0.5f, task.r - 2, task.middle + 0.5f))
        val one = marks(h.handle).last()
        assertOn(task, one, "from the number on")
        assertEquals("the number as well", number.l - 0.15f * task.height, one.left, 0.1f)
        assertEquals("to the last word", task.r + 0.15f * task.height, one.right, 0.1f)
    }

    @Test
    fun theInkIsOnTheLineWhileThePenIsDown() {
        open(PrintedPages.notebook(app, WORKSHEET))
        val row = worksheet.at(57, 153)
        val beside = 1.4f / mmPerPt
        // the pen runs at the lower edge of the letters, half of its ink would be below them
        var wet: Bitmap? = null
        mark(hand().draw(PrintHand.Way(tremble = 0.1f), row.l, row.middle + beside, row.l + 120, row.middle + beside)) { wet = h.renderOverlay() }
        val screen = Bitmap.createBitmap(wet!!.width, wet!!.height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            Canvas(this).drawBitmap(wet!!, 0f, 0f, null)
        }
        fun inked(x: Float, y: Float) = screen.getPixel(h.sx(x).toInt(), h.sy(y).toInt()) != Color.WHITE
        assertTrue("at the top of the letters", inked(row.l + 60, row.t + 1.5f))
        assertTrue("at their feet", inked(row.l + 60, row.b - 1.5f))
        assertFalse("nothing above", inked(row.l + 60, row.t - 2))
        assertFalse("nothing below, where the pen is", inked(row.l + 60, row.b + 2))
        val left = marks(h.handle).single()
        assertOn(row, left)
    }

    @Test
    fun oneMarkIsOneStep() {
        open(PrintedPages.notebook(app, WORKSHEET))
        val row = worksheet.at(57, 125)
        mark(hand().draw(PrintHand.Way(), row.l, row.middle, row.r, row.middle))
        val made = outlines(h.handle)
        assertEquals(1, h.count())
        h.controller.undo()
        h.idle()
        assertEquals(0, h.count())
        assertFalse(h.controller.canUndo.value)
        h.controller.redo()
        h.idle()
        assertArrayEquals(made, outlines(h.handle))
        // it is an ordinary mark: the colour and the kind of ink of the tool
        assertEquals(1, NativeEngine.selectAll(h.handle, NativeEngine.KIND_HIGHLIGHT, FloatArray(4)))
    }

    @Test
    fun itDoesNotMatterHowTheSamplesArrive() {
        open(PrintedPages.notebook(app, WORKSHEET))
        val row = worksheet.at(57, 167)
        val hand = hand(3)
        val kept = hand.draw(hand.usual(), row.l + 3, row.middle + 2, row.r + 14, row.middle)
        val left = hand.draw(hand.usual(), row.l, row.middle, 170f, row.middle, 230f, row.middle + 70)
        for (pts in listOf(kept, left)) {
            val seen = listOf(1, 3, 16, 64, 1000).map { batch ->
                mark(pts, batch = batch)
                val out = outlines(h.handle)
                h.controller.undo()
                h.idle()
                out
            }
            for (other in seen) assertArrayEquals(seen[0], other)
        }
    }

    @Test
    fun aFingerThatDrawsMarksLikeAPen() {
        open(PrintedPages.notebook(app, WORKSHEET))
        h.configure({ it.copy(fingerDrawing = true, fingerChosen = true) }, { it.copy(active = Tool.HIGHLIGHTER) })
        val row = worksheet.at(57, 216)
        mark(hand().draw(PrintHand.Way(), row.l, row.middle + 2, row.r, row.middle + 1), kind = PointerKind.FINGER)
        assertOn(row, marks(h.handle).single())
    }

    @Test
    fun theExportShowsTheMarkWhereThePageHasIt() {
        val doc = PrintedPages.notebook(app, WORKSHEET)
        open(doc)
        val row = worksheet.at(57, 153)
        mark(hand().draw(PrintHand.Way(tremble = 0.2f), row.l, row.middle + 2, row.r, row.middle + 3))
        waitUntil(message = "the page is saved") { runBlocking { app.pageStore.flushAll() }; true }
        val page = runBlocking { app.pages.getFirstPage(doc)!! }
        val out = Bitmap.createBitmap(1190, 1684, Bitmap.Config.ARGB_8888)
        runBlocking { app.rasterizer.draw(Canvas(out).apply { scale(2f, 2f) }, page, RenderOptions(vectorInk = true)) }
        // between two words, where no letter is
        val x = (row.w[1] + row.w[2]) / 2
        fun yellow(y: Float) = out.getPixel((2 * x).toInt(), (2 * y).toInt()).let { Color.blue(it) < 200 && Color.red(it) > 200 }
        val inked = (0..60).map { row.t - 10 + it * 0.5f }.filter { yellow(it) }
        assertEquals("from the top of the line", row.t, inked.first(), 1f)
        assertEquals("to its foot", row.b, inked.last(), 1f)
    }

    // ----------------------------------------------------------- what the hand drew

    @Test
    fun everythingElseIsWhatItWasBefore() {
        open(PrintedPages.notebook(app, WORKSHEET))
        val hand = hand(2)
        val strokes = mapOf(
            "down" to hand.draw(PrintHand.Way(), 150f, 112f, 152f, 240f),
            "in the margin" to hand.draw(PrintHand.Way(), 45f, 110f, 46f, 300f),
            "around a word" to hand.around(158f, 144.8f, 34f, 11f, 180f),
            "around a word, begun on top" to hand.around(158f, 144.8f, 40f, 14f, 250f),
            "beside the print" to hand.draw(PrintHand.Way(), 100f, 700f, 400f, 702f),
            "two lines in one go" to hand.draw(PrintHand.Way(), 60f, 159f, 280f, 159f, 280f, 173.5f, 60f, 173.5f),
            "around a phrase" to hand.around(176f, 144.8f, 100f, 11f, 200f),
            "through a fraction" to hand.draw(PrintHand.Way(), 366f, 201f, 473f, 201f),
            "a dot" to hand.draw(PrintHand.Way(), 100f, 116f, 101f, 116f),
            "from line to line" to hand.draw(PrintHand.Way(), 60f, 130f, 200f, 131f, 262f, 215f),
        )
        for ((what, pts) in strokes) {
            mark(pts)
            assertArrayEquals(what, byHand(pts), outlines(h.handle))
            h.controller.undo()
            h.idle()
        }
    }

    @Test
    fun withoutTheSwitchNothingIsLedAndNothingRead() {
        open(PrintedPages.notebook(app, WORKSHEET), read = false) { it.copy(highlighterStraighten = false) }
        val row = worksheet.at(57, 153)
        val pts = hand().draw(PrintHand.Way(drift = 2f), row.l, row.middle, row.r, row.middle)
        assertEquals(0, reads { rest(); mark(pts); rest() })
        assertArrayEquals(byHand(pts, straighten = false), outlines(h.handle))
        // switched on in the options it counts from the next look at the page
        assertEquals(1, reads { h.configure { it.copy(highlighterStraighten = true) }; rest() })
        mark(pts)
        assertOn(row, marks(h.handle).last())
    }

    @Test
    fun aPenThatIsFasterThanTheReadingIsFree() {
        open(PrintedPages.notebook(app, WORKSHEET), read = false)
        val row = worksheet.at(57, 153)
        val pts = hand().draw(PrintHand.Way(), row.l, row.middle + 2, row.r, row.middle + 1)
        mark(pts)
        assertArrayEquals(byHand(pts), outlines(h.handle))
        rest()
        mark(pts)
        assertOn(row, marks(h.handle).last(), "the next one")
    }

    @Test
    fun aPageWithoutPrintIsReadOnceAndLeftAlone() {
        for (broken in listOf(false, true)) {
            open(PrintedPages.notebook(app, PICTURE, bytes = if (broken) ByteArray(4_000) { it.toByte() } else PdfFixtures.copy(PrintedPages.PDF).readBytes()), read = false)
            val pts = hand().draw(PrintHand.Way(), 100f, 300f, 400f, 301f)
            assertEquals(1, reads { rest(); mark(pts); rest(); mark(pts); rest() })
            h.controller.undo()
            h.idle()
            assertArrayEquals(byHand(pts), outlines(h.handle))
            h.close()
            harness = null
        }
    }

    @Test
    fun theSetSquareWins() {
        open(PrintedPages.notebook(app, WORKSHEET))
        val c = h.controller
        c.setSquare.set(true)
        waitUntil(message = "it has found a place") {
            h.advance(20)
            c.setSquare.square?.isPlain == true
        }
        val square = c.setSquare.square!!
        // a finger lays its long edge on a line: between the middle of the line and its foot
        val row = worksheet.at(57, 202)
        val above = 20 * SetSquareShape.PT_PER_MM
        val x = square.pose[0]
        val y = square.pose[1] - above
        assertTrue(c.guests.claim(h.sx(x), h.sy(y), PointerKind.FINGER))
        c.guests.move(h.sx(row.l + 120), h.sy(row.middle + 1.5f - above))
        c.guests.end(h.sx(row.l + 120), h.sy(row.middle + 1.5f - above), 0f, 0f, tap = false, cancelled = false)
        h.advance(2_000)
        val (zero, edge, turned) = square.pose
        assertEquals("level", 0f, turned, 0f)
        assertTrue("it lies on the line: $zero, $edge", edge > row.t && edge < row.b && zero > row.l + 40 && zero < row.r)

        mark(hand().draw(PrintHand.Way(tremble = 0.1f), zero - 40, edge + 1, zero + 70, edge + 1))
        val beside = marks(h.handle).single()
        assertEquals("beside the edge", edge, beside.top, 0.1f)
        assertEquals("as wide as the pen", c.tools.highlighterWidth, beside.height(), 0.1f)

        c.setSquare.set(false)
        h.advance(2_000)
        mark(hand().draw(PrintHand.Way(tremble = 0.1f), zero - 40, edge + 1, zero + 70, edge + 1))
        assertOn(row, marks(h.handle).last(), "when it is away")
    }

    // -------------------------------------------------------------- pages of all kinds

    @Test
    fun pagesOfAllKindsHaveTheirLinesWhereTheyAreSeen() {
        // the second page is larger than the page of the file: the print stays where it is
        open(PrintedPages.notebook(app, SIDEWAYS, WORKSHEET, SLIDE) { if (it == WORKSHEET) 700f to 990f else null })
        val places = listOf(PrintedPages.rows(SIDEWAYS).at(40, 97), worksheet.at(310, 139), PrintedPages.rows(SLIDE).at(52, 179))
        for ((index, row) in places.withIndex()) {
            h.controller.scrollToPage(index, animate = false)
            h.settle()
            rest()
            waitUntil(message = "page $index") { h.slot(index).engine != null }
            mark(hand(index).draw(PrintHand.Way(), row.l + 1, row.middle + 1, row.r, row.middle + 2), index)
            assertOn(row, marks(handle(index)).single(), "page $index")
        }
    }

    @Test
    fun aZoomedPageHasTheSameLines() {
        open(PrintedPages.notebook(app, WORKSHEET))
        val row = worksheet.at(57, 153)
        val cx = h.sx(120f)
        val cy = h.sy(150f)
        h.pinch(cx, cy, 200f, 520f)
        h.settle()
        assertTrue("$mmPerPt mm per pt", mmPerPt > 0.8f)
        mark(hand().draw(PrintHand.Way(tremble = 0.25f, hookY = 0.8f), row.w[2] + 1, row.middle + 1.5f, row.w[7], row.middle - 1))
        val mark = marks(h.handle).single()
        assertOn(row, mark)
        assertEquals("from the second word", row.w[2] - 0.15f * row.height, mark.left, 0.1f)
    }

    @Test
    fun pagesImportedFromGoodNotesAreMarkedToo() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use {
                it.putNextEntry(ZipEntry("Physik/Optik.pdf"))
                it.write(PdfFixtures.copy(PrintedPages.PDF).readBytes())
                it.closeEntry()
            }
        }.toByteArray()
        val tally = ImportTally()
        runBlocking { GoodNotesImporter(app, freeBytes = { Long.MAX_VALUE }).run(ZipSource { zip.inputStream() }, tally) {} }
        val doc = runBlocking { app.library.observeDocuments().first() }.single()
        open(doc.id)
        val row = worksheet.at(57, 153)
        mark(hand().draw(PrintHand.Way(), row.l, row.middle + 2, row.r, row.middle))
        assertOn(row, marks(h.handle).single())
    }

    // ------------------------------------------------------------------- the reading

    @Test
    fun onlyPagesThatAreLookedAtWithTheHighlighterAreRead() {
        val pages = IntArray(12) { WORKSHEET }.also { it[1] = SLIDE; it[5] = PICTURE; it[8] = SIDEWAYS }
        open(PrintedPages.notebook(app, *pages), read = false) { it.copy(active = Tool.PEN) }
        fun show(index: Int, forMs: Long) {
            h.controller.scrollToPage(index, animate = false)
            h.settle()
            h.advance(forMs)
        }
        assertEquals("the pen needs none", 0, reads { rest(); show(3, 1000); rest(); show(0, 1000); rest() })
        assertEquals("all in one go", 1, reads { h.controller.selectTool(Tool.HIGHLIGHTER); rest() })
        assertEquals("the next ones with them", 0, reads { for (i in 1..3) show(i, 1000); rest() })
        assertEquals("they are known", 0, reads { h.controller.selectTool(Tool.PEN); rest(); h.controller.selectTool(Tool.HIGHLIGHTER); rest() })
        assertEquals("pages that are turned over are not read", 0, reads { for (i in 2..9) show(i, 60); show(0, 60) })
        assertEquals("the one that is stayed at", 1, reads { show(8, 1000); rest() })
        assertEquals("and back", 0, reads { show(0, 1000); rest() })
    }

    @Test
    fun aPdfThatComesLaterIsReadThen() {
        val doc = PrintedPages.notebook(app, WORKSHEET)
        val file = app.files.assetFile(doc, PrintedPages.PDF)
        val bytes = file.readBytes()
        file.delete()
        open(doc, read = false)
        val row = worksheet.at(57, 153)
        val pts = hand().draw(PrintHand.Way(), row.l, row.middle + 2, row.r, row.middle + 1)
        assertEquals("there is nothing to read", 0, reads { rest(); mark(pts); rest() })
        assertArrayEquals(byHand(pts), outlines(h.handle))
        file.writeBytes(bytes)
        // this stroke is the first to miss the lines again
        mark(pts)
        assertEquals(1, reads { rest() })
        mark(pts)
        assertOn(row, marks(h.handle).last())
    }

    @Test
    fun aNotebookWithoutAPdfIsNeverRead() {
        open(newNotebook(app).id, read = false)
        val pts = hand().draw(PrintHand.Way(), 100f, 300f, 400f, 301f)
        assertEquals(0, reads { rest(); mark(pts); rest() })
        assertArrayEquals(byHand(pts), outlines(h.handle))
    }

    @Test
    fun nothingIsReadBesideThePen() {
        open(PrintedPages.notebook(app, WORKSHEET), read = false)
        val none = reads {
            h.pen(MotionEvent.ACTION_DOWN, Pt(300f, 700f))
            repeat(30) {
                h.advance(50)
                h.pen(MotionEvent.ACTION_MOVE, Pt(300f + 3 * it, 700f))
            }
            h.idle()
        }
        assertEquals("while it is down", 0, none)
        val soon = reads {
            h.pen(MotionEvent.ACTION_UP, Pt(390f, 700f))
            h.advance(100)
            h.idle()
        }
        assertEquals("nor right after it", 0, soon)
        assertEquals("but when it rests", 1, reads { rest() })
    }

    @Test
    fun whoeverOnlyReadsHasNothingRead() {
        open(PrintedPages.notebook(app, WORKSHEET), read = false)
        h.controller.readOnly = true
        assertEquals(0, reads { rest() })
        assertEquals("until writing begins again", 1, reads { h.controller.readOnly = false; rest() })
    }
}
