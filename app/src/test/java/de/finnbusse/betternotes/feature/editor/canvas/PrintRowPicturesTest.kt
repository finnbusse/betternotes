package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.SLIDE
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.TEXT
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.WORKSHEET
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages.at
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.feature.editor.chrome.ToolbarDockState
import de.finnbusse.betternotes.feature.pdf.PdfTextRow
import de.finnbusse.betternotes.testing.screenshot
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What somebody who is not thinking about it marks on a worksheet, for looking at: as the hand drew it, and on the lines. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class PrintRowPicturesTest {
    private lateinit var app: AppContainer
    private var harness: CanvasHarness? = null
    private val h get() = harness!!

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        PrintedPages.show(app)
    }

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    /** From the word [from] to the word [to] of the line that begins at ([l], [t]); with [left] the pen comes down there. */
    private class Mark(val l: Int, val t: Int, val from: Int, val to: Int, val color: Int = YELLOW, val left: Float? = null)

    /** A stroke along [pts] with a pen of [width] pt. */
    private class Stroke(val pts: List<Pt>, val width: Float = 14f)

    /**
     * The page [page] with [marks], seen at [scale] dp a pt with ([x], [y]) pt in the corner below
     * the bars. [lines]: they lie on their lines; else they are what the hand drew. [more] comes after
     * them.
     */
    private fun marked(page: Int, marks: List<Mark>, scale: Float, x: Float, y: Float, lines: Boolean, dark: Boolean, more: (PrintHand) -> List<Stroke>): Bitmap {
        val before = harness?.controller?.docId
        harness?.close()
        val doc = PrintedPages.notebook(app, page)
        runBlocking {
            if (before != null) app.library.closeTab(before)
            app.library.renameDocument(doc, if (page == SLIDE) "Referat Optik" else "Optik")
            app.library.openTab(doc)
        }
        configure(app, tools = { it.copy(active = Tool.HIGHLIGHTER, highlighterStraighten = lines) })
        harness = CanvasHarness(app, doc)
        val c = h.controller
        if (dark) c.colors = c.colors.copy(backdrop = 0xFF131211.toInt(), pageShadow = 0x80000000.toInt(), pageEdge = 0xFF47443F.toInt())
        h.settle()
        val d = c.density
        c.viewport.place(scale * d, c.pageLeft(h.slot()), c.pageTop(h.slot()), -x * scale * d, (TOP - y * scale) * d)
        c.onViewportChanged()
        h.advance(500)
        waitUntil(message = "the reading") {
            h.advance(20)
            !c.print.isReading
        }
        val rows = PrintedPages.rows(page)
        for ((i, m) in marks.withIndex()) {
            h.configure { it.copy(highlighterColor = m.color) }
            val row = rows.at(m.l, m.t)
            val hand = PrintHand(glassMmPerPt(c.viewport.scale, d), seed = 40 + i)
            val mm = 1 / glassMmPerPt(c.viewport.scale, d)
            val height = row.middle + hand.gauss(0.6f * mm)
            h.stroke(hand.draw(hand.usual(), (m.left ?: row.w[2 * m.from]) + hand.gauss(0.5f * mm), height, row.w[2 * m.to + 1] + hand.gauss(0.5f * mm), height + hand.gauss(0.4f * mm)), PointerKind.STYLUS, 4, PrintHand.STEP_MS)
        }
        if (lines) for ((m, box) in marks.zip(PrintedPages.marks(h.handle))) check(rows.at(m.l, m.t), box)
        val others = more(PrintHand(glassMmPerPt(c.viewport.scale, d), seed = 60))
        for (stroke in others) {
            h.configure { it.copy(highlighterWidth = stroke.width) }
            h.stroke(stroke.pts, PointerKind.STYLUS, 4, PrintHand.STEP_MS)
        }
        assertEquals(marks.size + others.size, NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_HIGHLIGHT))
        waitUntil(message = "ground") { c.isRenderIdle }
        return h.renderPages()
    }

    private fun check(row: PdfTextRow, box: android.graphics.RectF) {
        assertEquals(row.t, box.top, 0.1f)
        assertEquals(row.b, box.bottom, 0.1f)
    }

    /** In the whole editor. */
    private fun shot(
        name: String, page: Int, marks: List<Mark>, scale: Float, x: Float, y: Float,
        lines: Boolean = true, dark: Boolean = false, more: (PrintHand) -> List<Stroke> = { emptyList() },
    ) {
        val picture = marked(page, marks, scale, x, y, lines, dark, more)
        screenshot(name, app, dark) {
            EditorScaffold(
                docId = h.controller.docId,
                controller = h.controller,
                onBack = {},
                onSwitchDocument = {},
                onOpenInNewWindow = {},
                chrome = EditorChromeState(),
                dockState = ToolbarDockState(ToolbarAnchor.BOTTOM),
                canvas = { modifier, _ -> Image(picture.asImageBitmap(), null, modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) },
            )
        }
        picture.recycle()
    }

    /** By hand and on the lines. */
    private fun both(name: String, page: Int, marks: List<Mark>, scale: Float, x: Float, y: Float, dark: Boolean = false) {
        shot("${name}_by_hand", page, marks, scale, x, y, lines = false, dark = dark)
        shot(name, page, marks, scale, x, y, dark = dark)
    }

    @Test
    fun worksheet() = both("marker_worksheet", WORKSHEET, SHEET, 1.25f, -214f, 40f)

    @Test
    fun worksheetDark() = shot("marker_worksheet_dark", WORKSHEET, SHEET, 1.25f, -214f, 40f, dark = true)

    @Test
    fun twoColumns() = both("marker_columns", WORKSHEET, SHEET, 2.1f, 0f, 66f)

    @Test
    fun table() = both("marker_table", WORKSHEET, TABLE, 2.1f, 0f, 346f)

    @Test
    fun darkSlide() = both("marker_slide", SLIDE, listOf(Mark(52, 58, 0, 0), Mark(52, 179, 0, 3, GREEN), Mark(52, 223, 1, 4)), 1.5f, -60f, 10f, dark = true)

    @Test
    fun text() = both("marker_text", TEXT, STORY, 2.1f, 6f, 66f)

    /** What is no mark of a line: two lines in one go, around a word, through a fraction, a tick in the margin. */
    @Test
    fun free() = shot("marker_free", WORKSHEET, listOf(Mark(57, 110, 0, 4)), 2.1f, 0f, 66f) { hand ->
        listOf(
            Stroke(hand.draw(hand.usual(), 136f, 159.5f, 284f, 159f, 284f, 173f, 60f, 174f)),
            Stroke(hand.around(161.5f, 255.5f, 27f, 14f, 200f)),
            Stroke(hand.draw(hand.usual(), 366f, 201f, 475f, 201f)),
            Stroke(hand.draw(PrintHand.Way(), 40f, 214f, 44f, 219f, 51f, 206f)),
        )
    }

    /** Words of two and three letters; a word whose end was forgotten at first; a thin pen below the words, and a wide one between two lines. */
    @Test
    fun small() = shot("marker_small", WORKSHEET, listOf(Mark(57, 110, 1, 1), Mark(57, 125, 4, 4, GREEN), Mark(310, 125, 5, 5, PINK), Mark(310, 139, 2, 2)), 2.1f, 0f, 66f) { hand ->
        listOf(
            Stroke(hand.draw(PrintHand.Way(), 133f, 145f, 160f, 146f)),
            Stroke(hand.draw(PrintHand.Way(speed = 60f), 181f, 144f, 187f, 145f)),
            Stroke(hand.draw(PrintHand.Way(speed = 60f), 159f, 146f, 182f, 145f)),
            Stroke(hand.draw(PrintHand.Way(), 85f, 213.5f, 196f, 213.8f), width = 6f),
            Stroke(hand.draw(PrintHand.Way(), 58f, 264f, 234f, 264.3f), width = 26f),
        )
    }

    private companion object {
        // of the palette of the highlighter
        const val YELLOW = 0xFFFFE14D.toInt()
        const val GREEN = 0xFF9BF0A5.toInt()
        const val PINK = 0xFFFFA8D0.toInt()

        /** Where the page begins below the bars, dp. */
        const val TOP = 60f

        val SHEET = listOf(
            Mark(57, 77, 0, 1), Mark(57, 110, 0, 4), Mark(57, 125, 0, 2), Mark(57, 153, 2, 6), Mark(57, 182, 0, 3, GREEN),
            Mark(310, 110, 0, 3), Mark(310, 125, 1, 4), Mark(310, 153, 0, 2, PINK),
        )
        val TABLE = listOf(
            Mark(64, 384, 0, 0), Mark(167, 384, 0, 1), Mark(64, 426, 0, 0, GREEN), Mark(275, 426, 0, 2, GREEN), Mark(435, 447, 0, 0, PINK),
            Mark(57, 527, 0, 5), Mark(57, 570, 0, 6),
        )
        val STORY = listOf(
            Mark(57, 77, 1, 1), Mark(82, 127, 13, 19), Mark(82, 141, 0, 3), Mark(82, 155, 10, 13), Mark(82, 170, 0, 0, PINK),
            Mark(82, 184, 1, 4, GREEN), Mark(82, 198, 4, 10, GREEN), Mark(84, 255, 0, 8, PINK, left = 57f),
        )
    }
}
