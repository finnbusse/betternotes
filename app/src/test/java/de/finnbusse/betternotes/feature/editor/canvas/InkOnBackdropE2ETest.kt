package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Ink is readable on what lies under it at each place, not on the paper of the page: a white
 * image on dark paper, a dark photo on white paper, sticky notes, printed and dark PDF pages.
 * Driven through the real canvas and engine; wet ink, tiles, thumbnails and exports agree.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class InkOnBackdropE2ETest {
    private lateinit var app: AppContainer
    private lateinit var docId: String
    private var harness: CanvasHarness? = null
    private val h get() = harness!!

    private val black = 0xFF1F1F1F.toInt()
    private val white = 0xFFFFFFFF.toInt()

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
    }

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    private fun openNotebook(paper: Int) {
        docId = newNotebook(app, paper).id
        harness = CanvasHarness(app, docId)
    }

    private fun openPdf(draw: (Canvas) -> Unit) {
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> draw(canvas) })
        docId = newNotebook(app, PaperColors.INK).id
        runBlocking { app.pages.addPage(docId, position = 0, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE), pdf = PdfBackground("print.pdf", 0)) }
        harness = CanvasHarness(app, docId)
    }

    private fun tools(t: (ToolState) -> ToolState) {
        h.controller.updateTools(t)
        h.idle()
    }

    private fun pen(argb: Int, width: Float = 5f) = tools { it.withPen(PenConfig(argb, width)) }

    /** Puts [bmp] on the page as an image element, as an import does. */
    private fun image(name: String, bmp: Bitmap, l: Float, t: Float, w: Float, h: Float) {
        Backdrops.save(app, docId, name, bmp)
        box(NativeEngine.KIND_IMAGE, ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = name)), l, t, w, h)
    }

    private fun box(kind: Int, payload: String, l: Float, t: Float, w: Float, h: Float) {
        val id = NativeEngine.elementAdd(this.h.handle, kind, floatArrayOf(1f, 0f, 0f, 1f, l, t), w, h, payload, 1L)
        assertTrue(id != 0L)
        this.h.controller.applied(this.h.slot(), floatArrayOf(l, t, l + w, t + h), 1)
        waitUntil(message = "ground") { this.h.controller.isRenderIdle }
    }

    private fun page(): PageEntity = runBlocking { app.pages.getFirstPage(docId)!! }

    private fun thumbnail(): Bitmap = runBlocking { app.rasterizer.render(page(), 595) }

    private fun vector(): Bitmap {
        val bmp = Bitmap.createBitmap(1190, 1684, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(2f, 2f)
        runBlocking { app.rasterizer.draw(canvas, page(), RenderOptions(vectorInk = true)) }
        return bmp
    }

    private fun at(screen: Bitmap, x: Float, y: Float) = screen.getPixel(h.sx(x).toInt(), h.sy(y).toInt())

    private fun hex(c: Int) = "%08x".format(c)

    /** Everything that shows the page shows [expected] ink at (x, y). */
    private fun assertInk(what: String, expected: Int, vararg points: Pair<Float, Float>) {
        val screen = h.renderPages()
        val thumb = thumbnail()
        val vector = vector()
        for ((x, y) in points) {
            assertEquals("$what: canvas at $x, $y", hex(expected), hex(at(screen, x, y)))
            assertEquals("$what: thumbnail at $x, $y", hex(expected), hex(thumb.getPixel(x.toInt(), y.toInt())))
            assertEquals("$what: PDF export at $x, $y", hex(expected), hex(vector.getPixel((x * 2).toInt(), (y * 2).toInt())))
        }
    }

    /** Draws a line with the pen; returns what the wet stroke showed at each of [points]. */
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, vararg points: Pair<Float, Float>): List<Int> {
        var wet = emptyList<Int>()
        h.stroke(trace(x0, y0, x1, y1)) {
            val overlay = h.renderOverlay()
            wet = points.map { (x, y) -> at(overlay, x, y) }
        }
        return wet
    }

    @Test
    fun blackInkIsReadableOnAWhiteImageOnDarkPaper() {
        openNotebook(PaperColors.INK)
        pen(black)
        // written before the image arrives: across the place where it will lie
        line(60f, 200f, 540f, 200f)
        assertInk("dark paper", InkContrast.ON_DARK, 100f to 200f, 300f to 200f)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        assertInk("on the image, written before", black, 300f to 200f, 450f to 200f)
        assertInk("beside the image", InkContrast.ON_DARK, 100f to 200f, 180f to 200f)
        // and written after
        val wet = line(60f, 320f, 540f, 320f, 100f to 320f, 300f to 320f)
        assertEquals(listOf(InkContrast.ON_DARK, black).map(::hex), wet.map(::hex))
        assertInk("on the image, written after", black, 300f to 320f, 450f to 320f)
        assertInk("beside the image", InkContrast.ON_DARK, 100f to 320f, 180f to 320f)
    }

    @Test
    fun whiteInkStaysWhiteOnADarkPhotoOnWhitePaper() {
        openNotebook(PaperColors.WHITE)
        pen(black)
        line(60f, 200f, 540f, 200f)
        image("night.png", Backdrops.nightPhoto(), 200f, 120f, 330f, 230f)
        assertInk("black ink on the photo", InkContrast.ON_DARK, 300f to 200f, 380f to 200f)
        assertInk("black ink on the paper", black, 100f to 200f)
        // white is what one takes for a photo: it stays white there
        pen(white)
        val wet = line(230f, 320f, 500f, 320f, 300f to 320f)
        assertEquals(hex(white), hex(wet[0]))
        assertInk("white ink on the photo", white, 300f to 320f, 450f to 320f)
    }

    @Test
    fun inkOnAStickyNoteFollowsTheNote() {
        openNotebook(PaperColors.SLATE)
        val note = TextPayload(text = "", background = 0xFFFFF3B0.toInt(), cornerRadius = 6f)
        box(NativeEngine.KIND_TEXT, ElementJson.encodeToString(TextPayload.serializer(), note), 200f, 120f, 200f, 200f)
        pen(black)
        val wet = line(230f, 200f, 370f, 200f, 300f to 200f)
        assertEquals(hex(black), hex(wet[0]))
        assertInk("on the note", black, 300f to 200f)
        line(60f, 200f, 180f, 200f)
        assertInk("beside the note", InkContrast.ON_DARK, 120f to 200f)
    }

    @Test
    fun aPrintedPdfPageIsLight() {
        openPdf { Backdrops.printedPage(it) }
        pen(black)
        val wet = line(100f, 300f, 400f, 300f, 250f to 300f)
        assertEquals(hex(black), hex(wet[0]))
        assertInk("printed page", black, 150f to 300f, 250f to 300f, 350f to 300f)
        // white ink on white print is shown dark, wherever a letter lies under it
        pen(white)
        line(100f, 350f, 400f, 350f)
        assertInk("printed page", InkContrast.ON_LIGHT, 150f to 350f, 250f to 350f, 350f to 350f)
    }

    @Test
    fun aDarkPdfPageIsDark() {
        openPdf { Backdrops.printedPage(it, background = 0xFF161B2E.toInt(), ink = 0xFFE8E8F0.toInt()) }
        pen(black)
        line(100f, 300f, 400f, 300f)
        assertInk("black ink on a dark slide", InkContrast.ON_DARK, 150f to 300f, 250f to 300f, 350f to 300f)
        pen(white)
        val wet = line(100f, 350f, 400f, 350f, 250f to 350f)
        assertEquals(hex(white), hex(wet[0]))
        assertInk("white ink on a dark slide", white, 150f to 350f, 250f to 350f, 350f to 350f)
    }
}
