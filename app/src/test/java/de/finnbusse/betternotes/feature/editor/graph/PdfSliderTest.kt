package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.WrittenForPrint
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.pdf.DefaultDocumentExporter
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.feature.pdf.NativePdfToolkit
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.pdf.PdfPrintAdapter
import de.finnbusse.betternotes.feature.pdf.PdfTextRow
import de.finnbusse.betternotes.feature.pdf.ReadPdf
import de.finnbusse.betternotes.feature.pdf.WritingPdfDocument
import de.finnbusse.betternotes.testing.Devices
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** A graph with its sliders on the way out of the app: lines on a page like all others, in the file and on the paper. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET, shadows = [WritingPdfDocument::class])
internal class PdfSliderTest : KnobPage() {
    private fun export(format: ExportFormat = ExportFormat.PDF, paper: Boolean = true): File {
        val request = ExportRequest(docId, listOf(h.slot().id), format, includePaper = paper)
        val done = runBlocking { DefaultDocumentExporter(app).export(request) {} }
        return (done as? ExportResult.Success)?.file ?: error((done as ExportResult.Failed).message)
    }

    private fun strokes() = ByteBuffer.wrap(NativeEngine.exportOutlines(h.handle, NativeEngine.LAYER_INK)).order(ByteOrder.LITTLE_ENDIAN).int

    /** The colours paths are filled with. */
    private fun ReadPdf.colours(content: String) = Regex("(\\S+ \\S+ \\S+) rg").findAll(content).map { it.groupValues[1] }.toSet()

    @Test
    fun aPageWithSlidersIsLinesAndNothingElse() {
        open(template = PaperTemplate.BLANK)
        val pdf = ReadPdf(export(paper = false).readBytes())
        assertEquals("no picture", 0, pdf.images)
        assertEquals("no font", 0, pdf.fonts)
        assertTrue("axes, curves, names, two sliders", strokes() > 60)
        assertEquals("every stroke is an area of its own", strokes(), pdf.filled)
        val black = setOf("0.1216 0.1216 0.1216", "0.1059 0.3098 0.8471", "0.7765 0.1569 0.1569")
        assertEquals(black, pdf.colours(pdf.contents.maxBy { it.length }))
    }

    @Test
    fun onDarkPaperTheInkIsLightWithThePaperAndDarkWithoutIt() {
        open(paper = PaperColors.INK, template = PaperTemplate.BLANK)
        val with = ReadPdf(export().readBytes())
        val without = ReadPdf(export(paper = false).readBytes())
        assertEquals("the paper is one more", strokes() + 1, with.filled)
        assertEquals(strokes(), without.filled)
        for (pdf in listOf(with, without)) assertEquals(0 to 0, pdf.images to pdf.fonts)
        fun lightest(pdf: ReadPdf) = pdf.colours(pdf.contents.maxBy { it.length }).map { c -> c.split(' ').map(String::toFloat).average() }
        assertTrue("light ink on dark paper: ${lightest(with)}", lightest(with).max() > 0.85 && lightest(with).min() < 0.2)
        assertTrue("all of it is dark on white: ${lightest(without)}", lightest(without).max() < 0.55)
    }

    @Test
    fun onAWorksheetWhatIsPrintedStaysText() {
        PrintedPages.show(app)
        docId = PrintedPages.notebook(app, PrintedPages.TEXT)
        harness = CanvasHarness(app, docId)
        ShadowChoreographer.setPaused(true)
        put(spec(y = 500f))
        waitUntil(message = "the print is known") { h.advance(16); h.renderPages(); h.controller.isRenderIdle }
        val file = export()
        val pdf = ReadPdf(file.readBytes())
        val original = PdfFixtures.copy(PrintedPages.PDF)
        val before = NativePdfToolkit.extractText(original.path, PrintedPages.TEXT, PrintedPages.TEXT + 1).single()
        assertTrue(before.length > 100)
        assertEquals("every word is where it was", before, NativePdfToolkit.extractText(file.path, 0, 1).single())
        fun where(rows: List<PdfTextRow>) = rows.joinToString("\n") { "%.1f %.1f %.1f %.1f".format(it.l, it.t, it.r, it.b) }
        assertEquals(where(PrintedPages.rows(PrintedPages.TEXT)), where(NativePdfToolkit.textRows(file.path, listOf(0)).single()))
        assertEquals("no picture of the page", 0, pdf.images)
        // what the app has written is one content, and nothing in it is text
        val own = pdf.contents.single { "0.1059 0.3098 0.8471 rg" in it }
        assertTrue("no letters", !Regex("\\bT[jJf]\\b").containsMatchIn(own))
        assertEquals(strokes(), Regex("(?m)(?<=\\s)f(?=\\s|$)").findAll(own).count())
    }

    @Test
    fun whatGoesToThePrinterIsTheSameFile() {
        open(template = PaperTemplate.BLANK)
        val file = export()
        val printed = File(file.parentFile, "printed.pdf")
        val done = CompletableFuture<Boolean>()
        ParcelFileDescriptor.open(printed, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE).use { to ->
            PdfPrintAdapter(file, "Mathe", 1).onWrite(arrayOf(PageRange.ALL_PAGES), to, null, WrittenForPrint(done::complete))
            assertTrue(done.get(10, TimeUnit.SECONDS))
        }
        assertTrue(file.readBytes().contentEquals(printed.readBytes()))
    }

    @Test
    fun aPictureOfThePageShowsTheSameAsThePdf() {
        open(template = PaperTemplate.BLANK)
        val png = export(ExportFormat.PNG).let { BitmapFactory.decodeFile(it.path) }
        val scale = png.width / 595f
        val pdf = ReadPdf(export().readBytes())
        val drawn = pdf.draw(pdf.contents.indexOf(pdf.contents.maxBy { it.length }), 595, 842, scale)
        val off = differences(png, drawn)
        assertTrue("they differ at the edges only: $off", off.far == 0)
        assertTrue("and there is something on them: $off", off.dark > 5_000)
    }

    /** Pixels in which two pictures of a page differ and that are not next to an edge of the ink in both. */
    private class Difference(val far: Int, val near: Int, val dark: Int) {
        override fun toString() = "$far far, $near at edges, $dark dark"
    }

    private fun differences(a: Bitmap, b: Bitmap): Difference {
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        fun pixels(x: Bitmap) = IntArray(w * h).also { x.getPixels(it, 0, w, 0, 0, w, h) }
        val pa = pixels(a)
        val pb = pixels(b)
        fun light(c: Int) = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
        /** Whether something like [c] is next to it in [p]. */
        fun has(p: IntArray, x: Int, y: Int, c: Int): Boolean {
            var low = 255
            var high = 0
            for (dy in -1..1) for (dx in -1..1) {
                val v = light(p[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)])
                low = minOf(low, v)
                high = maxOf(high, v)
            }
            return light(c) in low - NEAR..high + NEAR
        }
        var far = 0
        var near = 0
        var dark = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (light(pa[i]) < 128) dark++
            if (abs(light(pa[i]) - light(pb[i])) <= NEAR) continue
            if (has(pb, x, y, pa[i]) && has(pa, x, y, pb[i])) near++ else far++
        }
        return Difference(far, near, dark)
    }

    @Test
    fun whileItIsPulledOrOpenAnExportShowsThePageBefore() {
        open(template = PaperTemplate.BLANK)
        val before = export(paper = false).readBytes().let(::ReadPdf).contents
        touchKnob()
        pull(-tick * 1.5f)
        assertTrue(knobs.isPulled)
        assertEquals("the knob is in his hand", before, ReadPdf(export(paper = false).readBytes()).contents)
        h.cancel()
        rest()
        // a graph that is open again, and changed
        assertTrue(h.controller.graphDesk.finished.open(knob().let { KnobValue(h.slot().id, 'a', it.askX, it.askY) }))
        frame(100)
        h.controller.graphs.session!!.countSlider('a', 5)
        frame(300)
        assertEquals("the graph is open", before, ReadPdf(export(paper = false).readBytes()).contents)
        h.controller.graphs.cancel()
        rest()
    }

    private companion object {
        /** So much of 255 two pictures differ where they show the same. */
        const val NEAR = 40
    }
}
