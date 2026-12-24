package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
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
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before

/** The real canvas and engine on a page with images, notes or a PDF under the ink. */
internal abstract class BackdropCanvas {
    protected lateinit var app: AppContainer
    protected lateinit var docId: String
    protected var harness: CanvasHarness? = null
    protected val h get() = harness!!

    protected val black = 0xFF1F1F1F.toInt()
    protected val white = 0xFFFFFFFF.toInt()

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

    protected fun openNotebook(paper: Int) {
        docId = newNotebook(app, paper).id
        harness = CanvasHarness(app, docId)
    }

    protected fun openPdf(draw: (Canvas) -> Unit) {
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> draw(canvas) })
        docId = newNotebook(app, PaperColors.INK).id
        runBlocking { app.pages.addPage(docId, position = 0, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE), pdf = PdfBackground("print.pdf", 0)) }
        harness = CanvasHarness(app, docId)
    }

    protected fun tools(t: (ToolState) -> ToolState) {
        h.controller.updateTools(t)
        h.idle()
    }

    protected fun pen(argb: Int, width: Float = 5f) = tools { it.withPen(PenConfig(argb, width)) }

    /** Puts [bmp] on the page as an image element, as an import does. */
    protected fun image(name: String, bmp: Bitmap, l: Float, t: Float, w: Float, h: Float): Long {
        Backdrops.save(app, docId, name, bmp)
        return box(NativeEngine.KIND_IMAGE, ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = name)), l, t, w, h)
    }

    protected fun box(kind: Int, payload: String, l: Float, t: Float, w: Float, h: Float): Long {
        val id = NativeEngine.elementAdd(this.h.handle, kind, floatArrayOf(1f, 0f, 0f, 1f, l, t), w, h, payload, 1L)
        assertTrue(id != 0L)
        this.h.controller.applied(this.h.slot(), floatArrayOf(l, t, l + w, t + h), 1)
        waitUntil(message = "ground") { this.h.controller.isRenderIdle }
        return id
    }

    protected fun page(): PageEntity = runBlocking { app.pages.getFirstPage(docId)!! }

    protected fun thumbnail(): Bitmap = runBlocking { app.rasterizer.render(page(), 595) }

    protected fun vector(): Bitmap {
        val bmp = Bitmap.createBitmap(1190, 1684, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(2f, 2f)
        runBlocking { app.rasterizer.draw(canvas, page(), RenderOptions(vectorInk = true)) }
        return bmp
    }

    protected fun at(screen: Bitmap, x: Float, y: Float) = screen.getPixel(h.sx(x).toInt(), h.sy(y).toInt())

    protected fun hex(c: Int) = "%08x".format(c)

    /** Everything that shows the page shows [expected] ink at (x, y). */
    protected fun assertInk(what: String, expected: Int, vararg points: Pair<Float, Float>) {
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
    protected fun line(x0: Float, y0: Float, x1: Float, y1: Float, vararg points: Pair<Float, Float>): List<Int> {
        var wet = emptyList<Int>()
        h.stroke(trace(x0, y0, x1, y1)) {
            val overlay = h.renderOverlay()
            wet = points.map { (x, y) -> at(overlay, x, y) }
        }
        return wet
    }

    /** A text box (a note when [fill] is set). */
    protected fun text(text: String, l: Float, t: Float, w: Float, h: Float, fill: Int = 0, color: Int = black, size: Float = 14f, exact: Boolean = false): Long =
        box(NativeEngine.KIND_TEXT, ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = text, background = fill, color = color, fontSize = size, exactColor = exact)), l, t, w, h)

    /** Waits for everything that follows a change and shows the page. */
    protected fun screen(): Bitmap {
        h.idle()
        waitUntil(message = "ground") { h.controller.isRenderIdle }
        // Drawing asks for the images it needs; they are there a moment later.
        h.renderPages()
        waitUntil(message = "images") { h.controller.images.isIdle }
        h.idle()
        waitUntil(message = "ground under the images") { h.controller.isRenderIdle }
        return h.renderPages()
    }
}
