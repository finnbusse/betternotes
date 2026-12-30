package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * The ground of the ink follows every change of what lies under it, wet ink looks like dry ink
 * across its borders, only what changed is drawn again, and a page never opens in a wrong colour.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class InkGroundE2ETest : BackdropCanvas() {
    private val light = InkContrast.ON_DARK
    private val sheet by lazy { Backdrops.worksheet() }

    private fun assertCanvas(what: String, expected: Int, x: Float, y: Float) = assertEquals("$what at $x, $y", hex(expected), hex(at(screen(), x, y)))

    private fun act(change: () -> Unit) {
        change()
        h.idle()
        waitUntil(message = "ground") { h.controller.isRenderIdle }
    }

    /** Pixels of the page area with another colour in two pictures of the screen (not: edges smoothed a little differently). */
    private fun different(a: Bitmap, b: Bitmap, l: Float, t: Float, r: Float, b1: Float): Int {
        var n = 0
        for (y in h.sy(t).toInt()..h.sy(b1).toInt()) for (x in h.sx(l).toInt()..h.sx(r).toInt()) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(x, y)
            if (maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q))) > 90) n++
        }
        return n
    }

    @Test
    fun wetInkLooksLikeDryInkAcrossTheEdgeOfAnImage() {
        openNotebook(PaperColors.INK)
        image("sheet.png", sheet, 200f, 120f, 330f, 230f)
        // compared with the same stroke on plain paper: the border of the image must add nothing
        fun changed(x0: Float, y: Float, rise: Float): Int {
            var wet: Bitmap? = null
            h.stroke(trace(x0, y, x0 + 160f, y + rise)) { wet = h.renderScreen() }
            return different(wet!!, screen(), x0 - 8f, y - 12f, x0 + 168f, y + rise + 12f)
        }
        PenStyle.entries.forEachIndexed { i, style ->
            tools { it.copy(active = Tool.PEN, penStyle = style, holdToShape = false).withPen(PenConfig(black, 4f)) }
            val plain = changed(20f, 40f + i * 16f, 6f)
            val y = 190f + i * 16f
            val across = changed(120f, y, 6f)
            val dry = screen()
            assertTrue("$style is there", isDarkInk(at(dry, 240f, y + 4.5f)) || style == PenStyle.PENCIL)
            assertTrue("$style: $across pixels change when the ink dries, $plain on plain paper", across <= plain + 4)
        }
        // a shape, and the highlighter (blended light on the sheet and dark beside it)
        tools { it.copy(active = Tool.SHAPE, shapeKind = ShapeKind.RECTANGLE).withPen(PenConfig(black, 3f)) }
        val plain = changed(20f, 60f, 30f)
        val across = changed(120f, 262f, 30f)
        assertTrue("shape: $across, $plain", across <= plain + 4)
        tools { it.copy(active = Tool.HIGHLIGHTER, highlighterStraighten = false) }
        val marked = changed(120f, 320f, 0f)
        val dry = screen()
        assertTrue("highlighter: $marked", marked <= 4)
        val onSheet = at(dry, 260f, 320f)
        val onPaper = at(dry, 150f, 320f)
        assertTrue("multiplied with white: ${hex(onSheet)}", Color.red(onSheet) > 240 && Color.blue(onSheet) < 110)
        assertTrue("translucent on dark: ${hex(onPaper)}", Color.red(onPaper) in 90..180)
        saveForInspection(dry, "backdrop_wet_dry")
    }

    private fun isDarkInk(c: Int) = Color.red(c) < 60 && Color.green(c) < 60

    @Test
    fun aSnappedShapeAcrossTheEdgeHasBothColours() {
        openNotebook(PaperColors.INK)
        image("sheet.png", sheet, 200f, 120f, 330f, 230f)
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.FELT, holdToShape = true).withPen(PenConfig(black, 4f)) }
        h.stroke(trace(120f, 250f, 280f, 250f), holdMs = 900)
        val s = screen()
        assertEquals(hex(light), hex(at(s, 160f, 250f)))
        assertEquals(hex(black), hex(at(s, 250f, 250f)))
    }

    @Test
    fun theInkFollowsEveryChangeOfTheImageUnderIt() {
        openNotebook(PaperColors.INK)
        pen(black)
        line(60f, 200f, 540f, 200f)
        val id = image("sheet.png", sheet, 60f, 120f, 200f, 150f)
        assertCanvas("on the image", black, 150f, 200f)
        assertCanvas("beside it", light, 400f, 200f)
        val c = h.controller

        // moved with the selection
        act { c.selectById(h.slot(), id) }
        act {
            assertTrue(NativeEngine.selectionTransform(h.handle, floatArrayOf(1f, 0f, 0f, 1f, 260f, 0f), FloatArray(4)))
            c.applied(h.slot(), floatArrayOf(60f, 120f, 520f, 270f), 1)
            c.clearSelection()
        }
        assertCanvas("where the image was", light, 150f, 200f)
        assertCanvas("where it is now", black, 400f, 200f)
        act { c.undo() }
        assertCanvas("move undone", black, 150f, 200f)
        assertCanvas("move undone", light, 400f, 200f)
        act { c.redo() }
        assertCanvas("move redone", black, 400f, 200f)

        // rotated by 90 degrees about its centre (420, 195): it covers 345..495 only
        act { c.selectById(h.slot(), id) }
        act {
            assertTrue(NativeEngine.selectionTransform(h.handle, floatArrayOf(0f, 1f, -1f, 0f, 420f + 195f, 195f - 420f), FloatArray(4)))
            c.applied(h.slot(), floatArrayOf(300f, 80f, 540f, 300f), 1)
            c.clearSelection()
        }
        assertCanvas("beside the rotated image", light, 332f, 200f)
        assertCanvas("on the rotated image", black, 400f, 200f)
        act { c.undo() }

        // a dark photo over it, then sent behind it
        val photo = image("night.png", Backdrops.nightPhoto(), 340f, 130f, 160f, 130f)
        assertCanvas("on the photo", light, 420f, 200f)
        assertCanvas("on the sheet beside the photo", black, 330f, 200f)
        act { c.selectById(h.slot(), photo) }
        act { c.reorderSelection(toFront = false); c.clearSelection() }
        assertCanvas("the photo lies behind the sheet", black, 420f, 200f)
        act { c.selectById(h.slot(), id) }
        act { c.deleteSelection() }
        assertCanvas("only the photo is left", light, 420f, 200f)
        assertCanvas("only the photo is left", light, 330f, 200f)
        act { c.undo() }
        assertCanvas("the sheet is back", black, 420f, 200f)
    }

    @Test
    fun theInkFollowsTheNoteThePaperAndThePdf() {
        openNotebook(PaperColors.WHITE)
        pen(black)
        line(60f, 200f, 540f, 200f)
        val note = text("", 200f, 130f, 200f, 150f, fill = 0xFFFFF3B0.toInt())
        assertCanvas("yellow note", black, 300f, 200f)
        act {
            val dark = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(background = 0xFF1E2A44.toInt()))
            assertTrue(NativeEngine.elementSetPayload(h.handle, note, dark))
            h.controller.applied(h.slot(), floatArrayOf(200f, 130f, 400f, 280f), 1)
        }
        assertCanvas("dark note", light, 300f, 200f)
        assertCanvas("white paper", black, 100f, 200f)
        // the paper turns dark under both
        act {
            runBlocking { app.pages.updatePaper(listOf(h.slot().id)) { it.paper().copy(paperColor = PaperColors.INK) } }
            waitUntil(message = "paper") { h.slot().entity.paperColor == PaperColors.INK }
        }
        assertCanvas("dark note", light, 300f, 200f)
        assertCanvas("dark paper", light, 100f, 200f)
        act { h.controller.undo() }
        assertCanvas("yellow note on dark paper", black, 300f, 200f)
        assertCanvas("dark paper", light, 100f, 200f)
    }

    @Test
    fun onlyTilesWhoseGroundChangedAreDrawnAgain() {
        openNotebook(PaperColors.INK)
        pen(black)
        // two lines far apart, in different tiles
        line(60f, 60f, 540f, 60f)
        line(60f, 330f, 540f, 330f)
        screen()
        val far = tile(500f, 60f)
        val near = tile(100f, 330f)
        val farBitmap = far.bitmap
        val before = far.revision
        val nearBitmap = near.bitmap
        assertNotNull(farBitmap)
        // the change of the page itself only touches the image's own area
        Backdrops.save(app, docId, "sheet.png", sheet)
        val payload = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "sheet.png"))
        box(NativeEngine.KIND_IMAGE, payload, 40f, 290f, 100f, 70f)
        assertCanvas("on the image", black, 100f, 330f)
        assertSame("a tile without a change is kept", farBitmap, tile(500f, 60f).bitmap)
        assertEquals(before, tile(500f, 60f).revision)
        assertFalse("the tile of the image is new", nearBitmap === tile(100f, 330f).bitmap && tile(100f, 330f).revision == before)
    }

    private fun tile(x: Float, y: Float): Tile {
        val level = h.controller.renderLevel
        val size = TileGrid.tileSizePt(level)
        return h.controller.tiles.get(TileGrid.key(h.slot().slot, TileGrid.LAYER_INK, level, TileGrid.index(x, size), TileGrid.index(y, size)))!!
    }

    @Test
    fun aPageWithoutPicturesNeedsNoBackdrop() {
        openNotebook(PaperColors.INK)
        pen(black)
        line(60f, 200f, 540f, 200f)
        text("ohne Füllung", 100f, 250f, 200f, 40f)
        screen()
        assertNull(h.slot().ground.backdrop)
        assertNull("nothing was even looked at", h.slot().groundRequest)
        // an image that looks like the paper changes nothing either
        image("dark.png", Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF1A1C20.toInt()) }, 200f, 150f, 100f, 80f)
        assertNull(h.slot().ground.backdrop)
    }

    @Test
    fun aPageOpensWithItsInkInTheRightColour() {
        openNotebook(PaperColors.INK)
        pen(black)
        image("sheet.png", sheet, 200f, 120f, 330f, 230f)
        line(60f, 320f, 540f, 320f)
        screen()
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        harness!!.close()
        // as after a start of the app: nothing is remembered
        val field = app.javaClass.getDeclaredField("backdrops\$delegate").apply { isAccessible = true }
        field.set(app, lazyOf(de.finnbusse.betternotes.feature.editor.render.BackdropSource(app)))
        harness = CanvasHarness(app, docId)
        val seen = LinkedHashSet<Int>()
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) {
            val bmp = Bitmap.createBitmap(h.view.width, h.view.height, Bitmap.Config.ARGB_8888)
            h.controller.renderer.drawPages(android.graphics.Canvas(bmp))
            seen += at(bmp, 300f, 320f)
            if (at(bmp, 300f, 320f) == black && h.controller.isRenderIdle) break
            Thread.sleep(2)
            h.idle()
        }
        assertEquals("the ink arrived", hex(black), hex(seen.last()))
        assertFalse("never white on the white sheet: ${seen.map(::hex)}", light in seen)
    }

    @Test
    fun aPictureWhoseFileComesLater() {
        openNotebook(PaperColors.INK)
        pen(black)
        line(60f, 200f, 540f, 200f)
        val payload = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "later.png"))
        box(NativeEngine.KIND_IMAGE, payload, 200f, 120f, 330f, 230f)
        assertCanvas("nothing there yet", light, 300f, 200f)
        Backdrops.save(app, docId, "later.png", sheet)
        // the canvas asks for the picture again (here: zoomed in)
        act { h.controller.setZoom(2.5f, animate = false) }
        waitUntil(message = "picture") {
            h.renderPages()
            h.idle()
            h.slot().ground.backdrop != null
        }
        act { h.controller.setZoom(1f, animate = false) }
        assertCanvas("on the picture", black, 300f, 200f)
    }

    @Test
    fun aDarkHeaderOnAPrintedPageIsDarkAndTheTextBelowIsLight() {
        openPdf { Backdrops.printedPage(it, bar = true) }
        pen(black)
        line(60f, 45f, 540f, 45f)
        line(300f, 20f, 300f, 200f)
        assertInk("on the bar", light, 100f to 45f, 500f to 45f, 300f to 60f)
        assertInk("below it", black, 300f to 150f)
        assertEquals("the page as a whole is light", PaperColors.WHITE, h.controller.groundColor(h.slot().entity))
        // another PDF page takes its place
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> Backdrops.printedPage(canvas, background = 0xFF161B2E.toInt(), ink = Color.WHITE) })
        runBlocking { app.db.pageDao().update(listOf(h.slot().entity.copy(pdfPageIndex = 1))) }
        waitUntil(message = "replaced") { h.slot().entity.pdfPageIndex == 1 }
        assertCanvas("the dark page", light, 300f, 150f)
        assertEquals(InkContrast.DARK_GROUND, h.controller.groundColor(h.slot().entity))
    }

    @Test
    fun anExportOverTheOriginalPdfAndAPngHaveTheSameInk() {
        openPdf { Backdrops.printedPage(it, bar = true) }
        pen(black)
        line(300f, 20f, 300f, 200f)
        tools { it.copy(adaptInk = false) }
        line(400f, 20f, 400f, 200f)
        // only the ink is drawn: the original page is put under it when the file is written
        val ink = Bitmap.createBitmap(595 * 2, 842 * 2, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(ink).apply { scale(2f, 2f) }
        val page = runBlocking { app.pageStore.flushAll(); app.pages.getPage(h.slot().id)!! }
        runBlocking { app.rasterizer.draw(canvas, page, RenderOptions(paper = false, pdfBackground = false, vectorInk = true)) }
        assertEquals("nothing but ink", 0, ink.getPixel(200, 400))
        assertEquals(hex(light), hex(ink.getPixel(600, 100)))
        assertEquals(hex(black), hex(ink.getPixel(600, 300)))
        assertEquals("exact ink", hex(black), hex(ink.getPixel(800, 100)))
        val png = runBlocking { app.rasterizer.render(page, 595 * 2, RenderOptions(pdfBackground = true, vectorInk = false, backgroundColor = Color.WHITE)) }
        assertEquals(hex(light), hex(png.getPixel(600, 100)))
        assertEquals(hex(black), hex(png.getPixel(600, 300)))
        assertEquals("exact ink", hex(black), hex(png.getPixel(800, 100)))
    }

    @Test
    fun whiteboardsHaveGroundsAnywhere() {
        docId = runBlocking { app.library.createDocument(DocumentType.WHITEBOARD, "Tafel", spec = PageSpec(0f, 0f, PaperTemplate.BLANK, PaperColors.INK)) }.id
        harness = CanvasHarness(app, docId)
        pen(black)
        image("sheet.png", sheet, -260f, -40f, 330f, 230f)
        val far = image("far.png", sheet, 5e5f, -3e5f, 9000f, 7000f)
        assertTrue(far != 0L)
        val wet = line(-150f, 60f, 200f, 60f, 0f to 60f, 150f to 60f)
        assertEquals(listOf(black, light).map(::hex), wet.map(::hex))
        val s = screen()
        assertEquals(hex(black), hex(at(s, 0f, 60f)))
        assertEquals(hex(light), hex(at(s, 150f, 60f)))
        val native = h.slot().ground.backdrop!!.native.capacity()
        assertTrue("a huge picture has a small map: $native bytes", native < 256 * 1024)
    }

    @Test
    fun textWithoutAFillIsReadablePartByPart() {
        openNotebook(PaperColors.WHITE)
        image("night.png", Backdrops.nightPhoto(), 260f, 100f, 250f, 200f)
        val words = "HHHHHHHHHHHHHHHHHHHHHHHHHHHHHHHHHH"
        val id = text(words, 120f, 180f, 330f, 40f, size = 20f)
        screen()
        val dark = { b: Bitmap -> h.countPixels(b, 125f, 185f, 255f, 210f) { isDarkInk(it) } }
        val lit = { b: Bitmap -> h.countPixels(b, 265f, 185f, 440f, 210f) { Color.red(it) > 200 && Color.green(it) > 200 } }
        val dry = screen()
        assertTrue("dark on the paper ${dark(dry)}", dark(dry) > 300)
        assertTrue("light on the photo ${lit(dry)}", lit(dry) > 300)
        // the same while it is edited
        act { h.controller.textEditor.edit(h.slot(), id) }
        val editing = screen()
        assertEquals("hidden under the editor", 0, dark(editing))
        val field = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<android.widget.EditText>().single()
        field.isCursorVisible = false
        val canvas = android.graphics.Canvas(editing)
        canvas.translate(field.translationX, field.translationY)
        canvas.scale(field.scaleX, field.scaleY)
        field.draw(canvas)
        assertTrue("dark while editing ${dark(editing)}", dark(editing) > 300)
        assertTrue("light while editing ${lit(editing)}", lit(editing) > 300)
        assertTrue("as when it is not edited", different(editing, dry, 122f, 182f, 448f, 215f) < 60)
        act { h.controller.finishTextEditing() }
        assertTrue(screen().sameAs(dry))
        // text on its own fill does not care about the photo
        text("HHHHHHHH", 300f, 240f, 150f, 40f, fill = 0xFFFFF3B0.toInt(), size = 20f)
        assertTrue(h.countPixels(screen(), 306f, 245f, 440f, 275f) { isDarkInk(it) } > 100)
    }

    @Test
    fun liftedInkAndItsPictureLookLikeTheInkOnThePage() {
        openNotebook(PaperColors.INK)
        image("sheet.png", sheet, 200f, 120f, 330f, 230f)
        pen(black)
        line(120f, 300f, 280f, 300f)
        val dry = screen()
        val ink = NativeEngine.selectAll(h.handle, NativeEngine.KIND_STROKE, FloatArray(4))
        assertEquals(1, ink)
        act { h.controller.selectionState.refresh(h.slot()) }
        h.renderPages()
        waitUntil(message = "sprite") { hex(at(h.renderOverlay(), 250f, 300f)) == hex(black) }
        val lifted = h.renderScreen()
        assertEquals(hex(light), hex(at(lifted, 160f, 300f)))
        assertEquals(hex(black), hex(at(lifted, 250f, 300f)))
        val picture = runBlocking { h.controller.selectionBitmap(400) }!!
        assertEquals(hex(light), hex(picture.getPixel(picture.width / 5, picture.height / 2)))
        assertEquals(hex(black), hex(picture.getPixel(picture.width * 4 / 5, picture.height / 2)))
        // dropped on the paper it takes the colour of the paper
        act {
            assertTrue(NativeEngine.selectionTransform(h.handle, floatArrayOf(1f, 0f, 0f, 1f, -90f, 0f), FloatArray(4)))
            h.controller.applied(h.slot(), floatArrayOf(20f, 290f, 290f, 310f), 1)
            h.controller.selectionState.refresh(h.slot())
            h.controller.clearSelection()
        }
        assertCanvas("dropped", light, 160f, 300f)
        assertTrue(dry.width > 0)
    }

    @Test
    fun pagesOfOlderVersionsAndTheStoredBytesStayAsTheyAre() {
        openNotebook(PaperColors.INK)
        // 1.0 and 1.1 stored black ink on dark paper as the light neutral
        pen(light)
        line(60f, 200f, 540f, 200f)
        image("sheet.png", sheet, 200f, 120f, 330f, 230f)
        assertInk("converted ink on the paper", light, 100f to 200f)
        assertInk("converted ink on the image", InkContrast.ON_LIGHT, 300f to 200f)
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        val stored = app.files.pageFile(docId, h.slot().id).readBytes()
        act {
            runBlocking { app.pages.updatePaper(listOf(h.slot().id)) { it.paper().copy(paperColor = PaperColors.WHITE) } }
            waitUntil(message = "paper") { h.slot().entity.paperColor == PaperColors.WHITE }
        }
        assertInk("on white paper", InkContrast.ON_LIGHT, 100f to 200f, 300f to 200f)
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        assertArrayEquals(stored, app.files.pageFile(docId, h.slot().id).readBytes())
        // what the pen writes now is stored as chosen
        pen(black)
        line(60f, 60f, 540f, 60f)
        assertTrue(NativeEngine.selectAll(h.handle, NativeEngine.KIND_STROKE, FloatArray(4)) == 2)
        act { h.controller.selectionState.refresh(h.slot()) }
        assertNull("light and black", h.controller.selection.value!!.strokeColor)
    }
}
