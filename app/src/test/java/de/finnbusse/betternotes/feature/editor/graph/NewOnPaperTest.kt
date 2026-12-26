package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.render.RenderOptions
import de.finnbusse.betternotes.feature.pdf.DefaultDocumentExporter
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.feature.pdf.ReadPdf
import de.finnbusse.betternotes.feature.pdf.WritingPdfDocument
import de.finnbusse.betternotes.testing.Devices
import java.io.File
import java.time.Duration
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** A page with everything new on it leaves the app as it is seen, on every ground: no knob, no glass, no frame around what is selected, no blank part. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET, shadows = [WritingPdfDocument::class])
internal class NewOnPaperTest : KnobPage() {
    private val page get() = runBlocking { app.pages.getPage(h.slot().id)!! }

    private fun export(format: ExportFormat, pages: List<String>? = listOf(h.slot().id)): File =
        (runBlocking { DefaultDocumentExporter(app).export(ExportRequest(docId, pages, format)) {} } as ExportResult.Success).file

    /** Lines along the edge of the set square, handwriting, a line of text marker, and all of it selected with the glass on it. */
    private fun write(dx: Float = 0f, dy: Float = 0f, ink: Int = 0xFF1F1F1F.toInt(), marker: Boolean = true) {
        val p = h.handle
        fun line(brush: Int, argb: Int, width: Float, guide: FloatArray?, x0: Float, y0: Float, x1: Float, y1: Float) {
            val s = NativeEngine.strokeBegin(p, brush, argb, width, 0f, 0, 5L)
            val n = 60
            val pts = FloatArray(n * 5)
            for (i in 0 until n) {
                pts[5 * i] = dx + x0 + (x1 - x0) * i / (n - 1)
                pts[5 * i + 1] = dy + y0 + (y1 - y0) * i / (n - 1)
                pts[5 * i + 2] = 0.5f
                pts[5 * i + 4] = i * 8f
            }
            guide?.let { NativeEngine.strokeSetGuide(s, floatArrayOf(dx + it[0], dy + it[1], dx + it[2], dy + it[3], 0f)) }
            NativeEngine.strokeAdd(s, pts, n, null, 0)
            NativeEngine.strokeEnd(s, FloatArray(4))
        }
        line(NativeEngine.BRUSH_BALLPOINT, ink, 1.4f, floatArrayOf(60f, 560f, 400f, 640f), 80f, 562f, 380f, 634f)
        line(NativeEngine.BRUSH_FOUNTAIN, 0xFF1B4FD8.toInt(), 1.4f, floatArrayOf(60f, 600f, 400f, 680f), 80f, 602f, 380f, 674f)
        // what draws the PDF here knows no ink one can see through, which counts on dark paper
        if (marker) line(NativeEngine.BRUSH_HIGHLIGHTER, 0x80FFE94D.toInt(), 14f, null, 70f, 720f, 300f, 720f)
        line(NativeEngine.BRUSH_BALLPOINT, ink, 1.4f, null, 80f, 716f, 200f, 724f)
        h.controller.applied(h.slot(), floatArrayOf(dx + 40f, dy + 500f, dx + 420f, dy + 760f), 1)
        rest()
    }

    private fun clutter() {
        h.controller.setSquare.set(true)
        waitUntil(message = "the glass") { h.advance(16); h.controller.setSquare.square != null }
        h.configure(tools = { it.copy(active = Tool.LASSO, lassoMode = LassoMode.RECTANGLE) })
        assertTrue(NativeEngine.selectAll(h.handle, NativeEngine.KIND_ALL, FloatArray(4)) > 40)
        h.controller.selectionState.refresh(h.slot())
        rest()
    }

    private class Difference(val far: Int, val dark: Int, val where: String)

    private fun lum(c: Int) = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3

    private fun differences(a: Bitmap, b: Bitmap): Difference {
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        fun pixels(x: Bitmap) = IntArray(w * h).also { x.getPixels(it, 0, w, 0, 0, w, h) }
        val pa = pixels(a)
        val pb = pixels(b)
        fun has(p: IntArray, x: Int, y: Int, c: Int): Boolean {
            var low = 255
            var high = 0
            for (dy in -1..1) for (dx in -1..1) {
                val v = lum(p[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)])
                low = minOf(low, v)
                high = maxOf(high, v)
            }
            return lum(c) in low - 40..high + 40
        }
        val ground = lum(pa[5 * w + 5])
        var far = 0
        var dark = 0
        val where = StringBuilder()
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (abs(lum(pa[i]) - ground) > 90) dark++
            if (abs(lum(pa[i]) - lum(pb[i])) <= 40 || has(pb, x, y, pa[i]) && has(pa, x, y, pb[i])) continue
            if (far++ < 8) where.append("($x,$y) ${Integer.toHexString(pa[i])}/${Integer.toHexString(pb[i])} ")
        }
        return Difference(far, dark, where.toString())
    }

    private fun assertAlike(name: String, a: Bitmap, b: Bitmap) {
        val off = differences(a, b)
        assertEquals("$name ${off.where}", 0, off.far)
        assertTrue("$name: there is something on it (${off.dark})", off.dark > 5_000)
    }

    /** The PDF is the PNG, and the PNG is what is on the screen when nothing is selected and nothing lies there. */
    private fun check(name: String, left: Float = 0f, top: Float = 0f) {
        val png = export(ExportFormat.PNG).let { BitmapFactory.decodeFile(it.path) }
        val file = export(ExportFormat.PDF)
        val pdf = ReadPdf(file.readBytes())
        val own = pdf.contents.maxBy { it.length }
        val box = Regex("/MediaBox\\s*\\[\\s*(\\S+)\\s+(\\S+)\\s+(\\S+)\\s+(\\S+)\\s*\\]").find(String(file.readBytes(), Charsets.ISO_8859_1))!!.groupValues.drop(1).map { it.toFloat() }
        val scale = png.width / box[2]
        assertAlike("$name pdf", png, pdf.draw(pdf.contents.indexOf(own), box[2].toInt(), box[3].toInt(), scale))
        // the screen, a pixel of it a pixel of the picture
        h.controller.clearSelection()
        h.controller.setSquare.putAway()
        h.configure(tools = { it.copy(active = Tool.PEN) })
        rest()
        for ((x, y) in listOf(60f to 150f, 60f to 480f)) {
            with(h.controller) {
                animator.stop()
                viewport.scale = 2f
                viewport.tx = (-(pageLeft(slots[0]) + left + x) * 2f).roundToInt().toFloat()
                viewport.ty = (-(pageTop(slots[0]) + top + y) * 2f).roundToInt().toFloat()
                onViewportChanged()
                onViewportSettled()
            }
            rest()
            val seen = h.renderPages()
            val fx = -h.sx(left)
            val fy = -h.sy(top)
            val x0 = fx.roundToInt()
            val y0 = fy.roundToInt()
            val w = minOf(seen.width, png.width - x0, 900)
            val hh = minOf(seen.height, png.height - y0)
            // knobs stand on the page of the screen, not on paper: they are left out by looking beside them
            val a = Bitmap.createBitmap(png, x0, y0, w, hh)
            val b = Bitmap.createBitmap(seen, 0, 0, w, hh).copy(Bitmap.Config.ARGB_8888, true)
            val off = differences(a, b)
            assertEquals("$name on the screen from $x,$y: ${off.where}", 0, off.far)
            assertTrue("$name on the screen: there is something (${off.dark})", off.dark > 2_000)
        }
    }

    @Test
    fun onWhitePaper() {
        open(template = PaperTemplate.BLANK)
        write()
        clutter()
        check("white")
    }

    @Test
    fun onDarkPaper() {
        open(paper = PaperColors.INK, template = PaperTemplate.BLANK)
        write(marker = false)
        clutter()
        check("dark")
    }

    @Test
    fun onAWhiteboard() = board(PaperColors.WHITE, "board")

    @Test
    fun onADarkWhiteboard() = board(PaperColors.SLATE, "blackboard")

    private fun board(paper: Int, name: String) {
        docId = runBlocking { app.library.createDocument(DocumentType.WHITEBOARD, "Tafel", spec = PageSpec(0f, 0f, PaperTemplate.BLANK, paper)) }.id
        harness = CanvasHarness(app, docId)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        assertTrue(NativeEngine.plotCommit(h.handle, spec(x = -1200f, y = -900f), 1L, FloatArray(4)) > 0)
        h.controller.applied(h.slot(), floatArrayOf(-1400f, -1100f, -900f, -700f), 1)
        write(dx = -1400f, dy = -1200f, marker = !PaperColors.isDark(paper))
        write(dx = 700f, dy = 300f, marker = !PaperColors.isDark(paper))
        clutter()
        val png = export(ExportFormat.PNG).let { BitmapFactory.decodeFile(it.path) }
        val file = export(ExportFormat.PDF)
        val pdf = ReadPdf(file.readBytes())
        val own = pdf.contents.maxBy { it.length }
        val box = Regex("/MediaBox\\s*\\[\\s*(\\S+)\\s+(\\S+)\\s+(\\S+)\\s+(\\S+)\\s*\\]").find(String(file.readBytes(), Charsets.ISO_8859_1))!!.groupValues.drop(1).map { it.toFloat() }
        assertAlike("$name pdf", png, pdf.draw(pdf.contents.indexOf(own), box[2].toInt(), box[3].toInt(), png.width / box[2]))
    }

    @Test
    fun onAWorksheet() {
        PrintedPages.show(app)
        docId = PrintedPages.notebook(app, PrintedPages.WORKSHEET)
        harness = CanvasHarness(app, docId)
        ShadowChoreographer.setPaused(true)
        put(spec(y = 500f))
        waitUntil(message = "the print is known") { h.advance(16); h.renderPages(); h.controller.isRenderIdle }
        write(dy = 40f)
        clutter()
        val png = export(ExportFormat.PNG).let { BitmapFactory.decodeFile(it.path) }
        val pdf = ReadPdf(export(ExportFormat.PDF).readBytes())
        val own = pdf.contents.single { "0.1059 0.3098 0.8471 rg" in it }
        val scale = png.width / page.width
        val drawn = pdf.draw(pdf.contents.indexOf(own), page.width.roundToInt(), page.height.roundToInt(), scale)
        // under it lies the print, which the PDF keeps as it was
        val print = runBlocking { app.rasterizer.render(page, png.width, RenderOptions(backgroundColor = Color.WHITE)) }
        val both = drawn.copy(Bitmap.Config.ARGB_8888, true)
        assertEquals("the picture of the export", 0, differences(png, print).far)
        var missing = 0
        for (y in 1 until minOf(both.height, png.height) - 1) for (x in 1 until png.width - 1) {
            if (lum(both.getPixel(x, y)) > 120) continue
            var dark = 255
            for (dy in -1..1) for (dx in -1..1) dark = minOf(dark, lum(png.getPixel(x + dx, y + dy)))
            if (dark > 170) missing++
        }
        assertEquals("ink of the PDF that is not in the picture", 0, missing)
    }

    /** Two of three pages, one of them never opened, in the order they were asked for. */
    @Test
    fun chosenPagesOnly() {
        open(template = PaperTemplate.BLANK)
        write()
        val third = runBlocking { app.pages.addPage(docId, position = 2, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.INK)) }
        runBlocking {
            app.pageStore.withPage(docId, third.id) { assertTrue(NativeEngine.plotCommit(it.handle, spec(), 1L, FloatArray(4)) > 0) }
        }
        clutter()
        val file = export(ExportFormat.PDF, listOf(third.id, h.slot().id))
        val pdf = ReadPdf(file.readBytes())
        val contents = pdf.contents.filter { "rg" in it && it.length > 2000 }
        assertEquals(2, contents.size)
        val pictures = ZipFile(export(ExportFormat.PNG, listOf(third.id, h.slot().id))).use { zip ->
            zip.entries().toList().sortedBy { it.name }.map { e -> zip.getInputStream(e).use { BitmapFactory.decodeStream(it) } }
        }
        contents.forEachIndexed { i, c -> assertAlike("chosen $i", pictures[i], pdf.draw(pdf.contents.indexOf(c), 595, 842, pictures[i].width / 595f)) }
    }
}
