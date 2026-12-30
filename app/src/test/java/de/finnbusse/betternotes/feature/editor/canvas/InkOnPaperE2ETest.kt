package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A page that gets a different paper after it was written on stays readable everywhere it is
 * shown (canvas tiles, selection, thumbnails, PNG and PDF export, text boxes, the text editor),
 * its page file does not change by a single byte, and the old paper shows it exactly as before.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class InkOnPaperE2ETest {
    private lateinit var app: AppContainer
    private lateinit var docId: String
    private var harness: CanvasHarness? = null
    private val h: CanvasHarness get() = harness!!

    private val ink = 0xFF1F1F1F.toInt()
    private val red = 0xFFD9483B.toInt()

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        docId = newNotebook(app).id
    }

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    private fun open() {
        harness = CanvasHarness(app, docId)
    }

    private fun tools(t: (ToolState) -> ToolState) {
        h.controller.updateTools(t)
        h.idle()
    }

    private fun page(): PageEntity = runBlocking { app.pages.getFirstPage(docId)!! }

    /** Changes the paper the way the paper sheet does and waits until the canvas shows the page with it. */
    private fun setPaper(color: Int) {
        runBlocking { app.pages.updatePaper(listOf(h.slot().id)) { it.paper().copy(paperColor = color) } }
        waitUntil(message = "paper") { h.slot().entity.paperColor == color }
    }

    /** The page file as it is on disk once everything is saved. */
    private fun storedBytes(): ByteArray {
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        assertFalse(NativeEngine.pageIsDirty(h.handle))
        return app.files.pageFile(docId, h.slot().id).readBytes()
    }

    private fun isLight(c: Int) = Color.alpha(c) > 200 && Color.red(c) > 200 && Color.green(c) > 200 && Color.blue(c) > 190
    private fun isRed(c: Int) = Color.alpha(c) > 200 && Color.red(c) > 170 && Color.green(c) < 110 && Color.blue(c) < 100

    private fun count(bmp: Bitmap, scale: Float, l: Float, t: Float, r: Float, b: Float, p: (Int) -> Boolean): Int {
        var n = 0
        for (y in (t * scale).toInt() until (b * scale).toInt()) for (x in (l * scale).toInt() until (r * scale).toInt()) if (p(bmp.getPixel(x, y))) n++
        return n
    }

    private fun thumbnail(options: RenderOptions = RenderOptions()): Bitmap = runBlocking { app.rasterizer.render(page(), 595, options) }

    /** The PDF export path: the page drawn with vector ink onto a canvas (here at 2 px per pt). */
    private fun vector(options: RenderOptions = RenderOptions(vectorInk = true)): Bitmap {
        val bmp = Bitmap.createBitmap(1190, 1684, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(2f, 2f)
        runBlocking { app.rasterizer.draw(canvas, page(), options) }
        return bmp
    }

    /** The cached ink tile of the canvas that covers page point ([x], [y]) and the pixel of that point in it. */
    private fun tilePixel(x: Float, y: Float): Pair<Tile, Int> {
        val level = h.controller.renderLevel
        val size = TileGrid.tileSizePt(level)
        val col = TileGrid.index(x, size)
        val row = TileGrid.index(y, size)
        val tile = h.controller.tiles.get(TileGrid.key(h.slot().slot, TileGrid.LAYER_INK, level, col, row))!!
        val scale = TileGrid.levelScale(level)
        return tile to tile.bitmap!!.getPixel(((x - col * size) * scale).toInt(), ((y - row * size) * scale).toInt())
    }

    @Test
    fun inkWrittenOnLightPaperStaysReadableOnDarkPaperAndIsNeverRewritten() {
        open()
        // the default ink, a red pen, graphite and a shape
        tools { it.withPen(PenConfig(ink, 5f)) }
        h.stroke(trace(100f, 200f, 400f, 200f))
        tools { it.withPen(PenConfig(red, 5f)) }
        h.stroke(trace(100f, 260f, 400f, 260f))
        tools { it.copy(penStyle = PenStyle.PENCIL).withPen(PenConfig(0xFF2A2A2A.toInt(), 6f)) }
        h.stroke(trace(100f, 320f, 400f, 320f))
        tools { it.copy(penStyle = PenStyle.BALLPOINT, active = Tool.SHAPE).withPen(PenConfig(ink, 4f)) }
        h.stroke(trace(100f, 380f, 400f, 380f))
        tools { it.copy(active = Tool.PEN) }
        assertEquals(4, h.count(NativeEngine.KIND_STROKE))
        val stored = storedBytes()
        val savedAt = app.files.pageFile(docId, h.slot().id).lastModified()

        val lightScreen = h.renderPages()
        val lightThumb = thumbnail()
        val lightVector = vector()
        fun written(bmp: Bitmap, scale: Float, y: Float, p: (Int) -> Boolean) = count(bmp, scale, 110f, y - 6f, 390f, y + 6f, p)
        val inkPx = written(lightThumb, 1f, 200f, ::isDark)
        val redPx = written(lightThumb, 1f, 260f, ::isRed)
        val leadPx = written(lightThumb, 1f, 320f) { Color.red(it) < 200 }
        val shapePx = written(lightThumb, 1f, 380f, ::isDark)
        assertTrue("written on white: $inkPx, $redPx, $leadPx, $shapePx", inkPx > 1000 && redPx > 1000 && leadPx > 500 && shapePx > 800)
        assertEquals(ink, lightScreen.getPixel(h.sx(250f).toInt(), h.sy(200f).toInt()))
        assertEquals(ink, tilePixel(250f, 200f).second)

        // ---- the paper sheet turns the page dark
        setPaper(PaperColors.INK)
        val darkScreen = h.renderPages().also { saveForInspection(it, "ink_on_paper_dark") }
        // the canvas: tiles were rendered again, for the new paper
        val (tile, tileInk) = tilePixel(250f, 200f)
        assertEquals(InkContrast.ON_DARK, tileInk)
        assertEquals(InkContrast.renderFlags(PaperColors.INK), tile.flags)
        assertEquals(InkContrast.ON_DARK, tilePixel(250f, 380f).second)
        assertEquals(red, tilePixel(250f, 260f).second)
        assertEquals(InkContrast.ON_DARK, darkScreen.getPixel(h.sx(250f).toInt(), h.sy(200f).toInt()))
        assertEquals(red, darkScreen.getPixel(h.sx(250f).toInt(), h.sy(260f).toInt()))
        val screenInk = h.countPixels(lightScreen, 110f, 194f, 390f, 206f) { isDark(it) }
        val screenLight = h.countPixels(darkScreen, 110f, 194f, 390f, 206f) { isLight(it) }
        assertTrue("the line is as much there as before ($screenLight of $screenInk)", screenLight in (screenInk * 85 / 100)..(screenInk * 105 / 100))
        val screenLead = h.countPixels(darkScreen, 110f, 314f, 390f, 326f) { Color.red(it) > 110 }
        assertTrue("graphite shows light on dark paper ($screenLead)", screenLead > 500)

        // thumbnails and PNG export (tiles), PDF export (vector outlines)
        val darkThumb = thumbnail()
        assertEquals(InkContrast.ON_DARK, darkThumb.getPixel(250, 200))
        assertEquals(red, darkThumb.getPixel(250, 260))
        assertEquals(InkContrast.ON_DARK, darkThumb.getPixel(250, 380))
        assertTrue(written(darkThumb, 1f, 200f, ::isLight) in (inkPx * 85 / 100)..(inkPx * 105 / 100))
        assertTrue(written(darkThumb, 1f, 260f, ::isRed) in (redPx * 85 / 100)..(redPx * 115 / 100))
        assertTrue(written(darkThumb, 1f, 320f) { Color.red(it) > 110 } > 500)
        assertTrue(written(darkThumb, 1f, 380f, ::isLight) in (shapePx * 85 / 100)..(shapePx * 105 / 100))
        val darkPng = thumbnail(RenderOptions(paper = true, pdfBackground = true, vectorInk = false, backgroundColor = Color.WHITE))
        assertTrue(darkPng.sameAs(darkThumb))
        val darkVector = vector()
        assertEquals(InkContrast.ON_DARK, darkVector.getPixel(500, 400))
        assertEquals(red, darkVector.getPixel(500, 520))
        assertEquals(InkContrast.ON_DARK, darkVector.getPixel(500, 760))
        assertTrue("pencil outline is light", Color.red(darkVector.getPixel(500, 640)) > 110)
        // an export without the paper lands on white: there the stored dark ink is the readable one
        val noPaper = thumbnail(RenderOptions(paper = false, backgroundColor = Color.WHITE))
        assertEquals(ink, noPaper.getPixel(250, 200))
        assertEquals(ink, vector(RenderOptions(paper = false, vectorInk = true)).getPixel(500, 400))

        // the lifted selection looks like the ink it was lifted from
        tools { it.copy(active = Tool.LASSO) }
        h.stroke(trace(80f, 180f, 420f, 180f, 420f, 220f, 80f, 220f, 80f, 180f, step = 6f))
        assertNotNull(h.controller.selection.value)
        waitUntil(message = "sprite") { h.idle(); h.renderPages(); isLight(h.renderOverlay().getPixel(h.sx(250f).toInt(), h.sy(200f).toInt())) }
        assertEquals(InkContrast.ON_DARK, h.renderOverlay().getPixel(h.sx(250f).toInt(), h.sy(200f).toInt()))
        val picture = runBlocking { h.controller.selectionBitmap(1024)!! }
        assertTrue("the picture of the selection is what is seen", count(picture, 1f, 0f, 0f, picture.width.toFloat(), picture.height.toFloat(), ::isLight) > 1000)
        h.controller.clearSelection()
        h.idle()
        tools { it.copy(active = Tool.PEN) }
        h.renderPages()

        // ---- not a byte of the page changed, and nothing was written at all
        assertArrayEquals(stored, storedBytes())
        assertEquals(savedAt, app.files.pageFile(docId, h.slot().id).lastModified())
        assertTrue(h.controller.canUndo.value)
        assertEquals(4, h.count(NativeEngine.KIND_STROKE))

        // ---- and back: exactly the page as it was
        setPaper(PaperColors.WHITE)
        assertTrue("canvas as before", h.renderPages().sameAs(lightScreen))
        assertTrue("thumbnail as before", thumbnail().sameAs(lightThumb))
        assertTrue("PDF export as before", vector().sameAs(lightVector))
        assertEquals(InkContrast.renderFlags(PaperColors.WHITE), tilePixel(250f, 200f).first.flags)
        assertArrayEquals(stored, storedBytes())
    }

    @Test
    fun inkKeepsItsColourWhenTheWetStrokeBecomesATile() {
        open()
        setPaper(PaperColors.SLATE)
        tools { it.withPen(PenConfig(ink, 5f)) }
        var wet = 0
        h.stroke(trace(100f, 200f, 400f, 200f)) { wet = h.renderOverlay().getPixel(h.sx(250f).toInt(), h.sy(200f).toInt()) }
        assertEquals("the pen writes light on dark paper", InkContrast.ON_DARK, wet)
        assertEquals(InkContrast.ON_DARK, h.renderPages().getPixel(h.sx(250f).toInt(), h.sy(200f).toInt()))
        assertEquals(InkContrast.ON_DARK, tilePixel(250f, 200f).second)
        // a grey that only just contrasts with this paper is not touched by either step
        val grey = 0xFFA0A0A0.toInt()
        tools { it.withPen(PenConfig(grey, 5f)) }
        h.stroke(trace(100f, 260f, 400f, 260f)) { wet = h.renderOverlay().getPixel(h.sx(250f).toInt(), h.sy(260f).toInt()) }
        assertEquals(grey, wet)
        assertEquals(grey, h.renderPages().getPixel(h.sx(250f).toInt(), h.sy(260f).toInt()))
        assertEquals(grey, tilePixel(250f, 260f).second)
        // light paper under the stored light inks: both are too close to it and are shown dark
        setPaper(PaperColors.IVORY)
        h.renderPages()
        assertEquals(InkContrast.ON_LIGHT, tilePixel(250f, 200f).second)
        assertEquals(InkContrast.ON_LIGHT, tilePixel(250f, 260f).second)
        // and on the paper they were written on they are what was written
        setPaper(PaperColors.SLATE)
        h.renderPages()
        assertEquals(InkContrast.ON_DARK, tilePixel(250f, 200f).second)
        assertEquals(grey, tilePixel(250f, 260f).second)
    }

    @Test
    fun textBoxesStayReadableOnDarkPaperAndAreNeverRewritten() {
        // a plain text box, one with a red word, and a light note
        val plain = TextPayload(text = "Hausaufgaben bis Freitag", fontSize = 28f, color = ink)
        val mixed = TextPayload(text = "wichtig und rot", fontSize = 28f, color = ink, spans = listOf(TextSpan(12, 15, color = red), TextSpan(0, 7, color = 0xFF000000.toInt())))
        val note = TextPayload(text = "Merkzettel", fontSize = 28f, color = ink, background = 0xFFFFF3B0.toInt())
        RealInk.fill(app, docId, page().id) { handle ->
            listOf(plain to 300f, mixed to 380f, note to 460f).forEach { (payload, y) ->
                NativeEngine.elementAdd(handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 50f, y), 400f, 50f, ElementJson.encodeToString(TextPayload.serializer(), payload), 0L)
            }
        }
        open()
        val stored = storedBytes()
        val payloads = BoxItem.parse(NativeEngine.elementsJson(h.handle, NativeEngine.KIND_TEXT)).map { it.element.payload }

        val lightScreen = h.renderPages()
        val lightThumb = thumbnail()
        val lightVector = vector()
        val words = count(lightThumb, 1f, 50f, 300f, 450f, 350f, ::isDark)
        val reds = count(lightThumb, 1f, 50f, 380f, 450f, 430f, ::isRed)
        val noteInk = count(lightThumb, 1f, 50f, 460f, 450f, 510f) { it == ink }
        assertTrue("text on white: $words, $reds, $noteInk", words > 300 && reds > 40 && noteInk > 100)

        setPaper(PaperColors.INK)
        val darkScreen = h.renderPages().also { saveForInspection(it, "text_on_paper_dark") }
        val screenWords = h.countPixels(lightScreen, 50f, 300f, 450f, 350f) { isDark(it) }
        val screenLight = h.countPixels(darkScreen, 50f, 300f, 450f, 350f) { isLight(it) }
        assertTrue("text is light on the dark page ($screenLight of $screenWords)", screenLight in (screenWords / 2)..(screenWords * 13 / 10))
        for ((name, bmp, scale) in listOf(Triple("thumbnail", thumbnail(), 1f), Triple("PDF export", vector(), 2f))) {
            val light = count(bmp, scale, 50f, 300f, 450f, 350f, ::isLight)
            assertTrue("$name: plain text is light ($light of $words)", light in (words * scale * scale / 2).toInt()..(words * scale * scale * 13 / 10).toInt())
            val black = count(bmp, scale, 50f, 380f, 200f, 430f, ::isLight)
            assertTrue("$name: a word set in black is light as well ($black)", black > 100 * scale * scale)
            val stillRed = count(bmp, scale, 50f, 380f, 450f, 430f, ::isRed)
            assertTrue("$name: red stays red ($stillRed of $reds)", stillRed in (reds * scale * scale * 6 / 10).toInt()..(reds * scale * scale * 14 / 10).toInt())
            assertEquals("$name: nothing light on the note", 0, count(bmp, scale, 56f, 466f, 300f, 504f, ::isLight))
        }
        assertEquals("the text on the note is as it was", noteInk, count(thumbnail(), 1f, 50f, 460f, 450f, 510f) { it == ink })

        // not a byte of the page changed; and back on white it is exactly the page as it was
        assertArrayEquals(stored, storedBytes())
        setPaper(PaperColors.WHITE)
        assertTrue("canvas as before", h.renderPages().sameAs(lightScreen))
        assertTrue("thumbnail as before", thumbnail().sameAs(lightThumb))
        assertTrue("PDF export as before", vector().sameAs(lightVector))
        assertArrayEquals(stored, storedBytes())

        // editing on the dark page: the overlay shows the text as the canvas does, and the text
        // keeps its stored colours when the editor is left
        setPaper(PaperColors.INK)
        tools { it.copy(active = Tool.TEXT) }
        h.tap(80f, 320f, kind = PointerKind.STYLUS)
        val et = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<EditText>().firstOrNull()
        assertNotNull("editing overlay", et)
        assertEquals("Hausaufgaben bis Freitag", et!!.text.toString())
        val overlay = Bitmap.createBitmap(et.width.coerceAtLeast(1), et.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        overlay.eraseColor(PaperColors.INK)
        et.draw(Canvas(overlay))
        val edited = count(overlay, 1f, 0f, 0f, overlay.width.toFloat(), overlay.height.toFloat(), ::isLight)
        assertTrue("the text being edited is light on the dark page ($edited)", edited > 150)
        assertEquals("its stored colour is in the editor, not the shown one", ink, et.currentTextColor)
        h.controller.finishTextEditing()
        h.idle()
        tools { it.copy(active = Tool.PEN) }
        assertEquals(payloads, BoxItem.parse(NativeEngine.elementsJson(h.handle, NativeEngine.KIND_TEXT)).map { it.element.payload })
    }

    @Test
    fun aPdfPageCountsAsLightPaperWhateverItsPaperColourIs() {
        // an imported page lies on its PDF: the paper colour stored with it is not what its ink is seen on
        runBlocking { app.pages.addPage(docId, position = 0, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.INK), pdf = PdfBackground("worksheet.pdf", 0)) }
        open()
        assertNotNull(h.slot().entity.pdfAsset)
        assertEquals(PaperColors.INK, h.slot().entity.paperColor)
        tools { it.withPen(PenConfig(ink, 5f)) }
        var wet = 0
        h.stroke(trace(100f, 200f, 400f, 200f)) { wet = h.renderOverlay().getPixel(h.sx(250f).toInt(), h.sy(200f).toInt()) }
        assertEquals("the pen writes dark on a PDF", ink, wet)
        h.renderPages()
        val (tile, pixel) = tilePixel(250f, 200f)
        assertEquals(ink, pixel)
        assertEquals(InkContrast.renderFlags(PaperColors.WHITE), tile.flags)
        // (the test has no PDF file, so the stored paper colour shows through: the ink is told apart exactly)
        assertEquals("thumbnail", ink, thumbnail().getPixel(250, 200))
        val exported = RenderOptions(paper = false, pdfBackground = false, vectorInk = true)
        assertEquals("PDF export", ink, vector(exported).getPixel(500, 400))
        assertEquals("PNG export", ink, thumbnail(RenderOptions(paper = false, pdfBackground = true, vectorInk = false, backgroundColor = Color.WHITE)).getPixel(250, 200))
        // an imported page is no paper: another one is not laid under it
        val stored = storedBytes()
        val entity = page()
        assertEquals(emptyList<PageEntity>(), runBlocking { app.pages.updatePaper(listOf(h.slot().id)) { it.paper().copy(paperColor = PaperColors.SLATE) } })
        assertEquals(entity, page())
        h.renderPages()
        assertEquals(ink, tilePixel(250f, 200f).second)
        assertEquals("thumbnail", ink, thumbnail().getPixel(250, 200))
        assertEquals("PDF export", ink, vector(exported).getPixel(500, 400))
        assertArrayEquals(stored, storedBytes())
    }

    @Test
    fun aWrittenPageSwitchedToDarkPaper() {
        // real notes on ruled white paper, then the whole notebook turned dark: the screenshot to look at
        runBlocking { app.pages.updatePaper(listOf(page().id)) { it.paper().with(PaperPattern.LINED) } }
        RealInk.fill(app, docId, page().id)
        open()
        saveForInspection(h.renderPages(), "written_page_light")
        setPaper(PaperColors.INK)
        val dark = h.renderPages().also { saveForInspection(it, "written_page_dark") }
        saveForInspection(thumbnail(), "written_page_dark_thumbnail")
        val light = h.countPixels(dark, 20f, 20f, 575f, 820f) { isLight(it) }
        assertTrue("the notes are readable on the dark page ($light light pixels)", light > 3000)
    }
}
