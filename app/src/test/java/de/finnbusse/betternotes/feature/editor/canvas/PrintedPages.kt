package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.MeterSink
import de.finnbusse.betternotes.core.data.NewPage
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.pdf.NativePdfToolkit
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.pdf.PdfTextRow
import de.finnbusse.betternotes.testing.Backdrops
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Notebooks with the pages of `pdf/worksheet.pdf` (a worksheet, a dark slide, a picture without
 * print, a page that lies on its side in the file, a text with tasks and lines to write on), and
 * what a highlighter leaves on them.
 */
internal object PrintedPages {
    const val PDF = "worksheet.pdf"
    const val WORKSHEET = 0
    const val SLIDE = 1
    const val PICTURE = 2
    const val SIDEWAYS = 3
    const val TEXT = 4

    /** The printed lines of a page of the file. */
    fun rows(page: Int): List<PdfTextRow> = NativePdfToolkit.textRows(PdfFixtures.copy(PDF).path, listOf(page)).single()

    /** The line that begins at ([l], [t]), pt without what is behind the point. */
    fun List<PdfTextRow>.at(l: Int, t: Int): PdfTextRow = single { abs(it.l - l - 0.5f) < 1 && abs(it.t - t - 0.5f) < 1 }

    /** Lets [app] show the pages as they are printed: on the JVM nothing can draw a PDF. */
    fun show(app: AppContainer) {
        val shots = arrayOfNulls<Bitmap>(TEXT + 1)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val sizes = NativePdfToolkit.inspect(PdfFixtures.copy(PDF).path).pages
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, page, canvas ->
            if (page == PICTURE || page == SIDEWAYS) return@FakePdf
            val shot = synchronized(shots) {
                shots[page] ?: PrintedPages::class.java.classLoader!!.getResourceAsStream("pdf/worksheet-${page + 1}.png").use(BitmapFactory::decodeStream).also { shots[page] = it }
            }
            canvas.drawBitmap(shot, null, RectF(0f, 0f, sizes[page].w, sizes[page].h), paint)
        })
    }

    /**
     * A notebook with the given pages of the file, and an empty page of its own behind them. [size]
     * gives a page another size than it has in the file; [bytes]: another file under the same name.
     */
    fun notebook(app: AppContainer, vararg pages: Int, bytes: ByteArray = PdfFixtures.copy(PDF).readBytes(), size: (Int) -> Pair<Float, Float>? = { null }): String {
        val doc = newNotebook(app).id
        app.files.assetFile(doc, PDF).apply { parentFile!!.mkdirs() }.writeBytes(bytes)
        val sizes = NativePdfToolkit.inspect(PdfFixtures.copy(PDF).path).pages
        runBlocking {
            app.pages.addPages(
                doc, 0,
                pages.map { page ->
                    val (w, h) = size(page) ?: sizes[page].let { it.w to it.h }
                    NewPage(PageSpec(w, h, PaperTemplate.BLANK, PaperColors.WHITE), PdfBackground(PDF, page))
                },
            )
        }
        return doc
    }

    /** What the highlighter has left on a page, from the oldest to the newest: the box of each mark. */
    fun marks(page: Long): List<RectF> {
        val out = ByteBuffer.wrap(outlines(page)).order(ByteOrder.LITTLE_ENDIAN)
        return List(out.getInt()) {
            out.getInt()
            val box = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            repeat(out.getInt()) {
                repeat(out.getInt()) {
                    val x = out.getFloat()
                    val y = out.getFloat()
                    box.set(minOf(box.left, x), minOf(box.top, y), maxOf(box.right, x), maxOf(box.bottom, y))
                }
            }
            box
        }
    }

    /** The exact outlines of them. */
    fun outlines(page: Long): ByteArray = NativeEngine.exportOutlines(page, NativeEngine.LAYER_HIGHLIGHT)

    /** Counts how often [work] has a PDF read for its printed lines. */
    fun reads(work: () -> Unit): Int {
        val read = AtomicInteger()
        val before = Meter.sink
        Meter.sink = object : MeterSink {
            override fun add(what: Count, n: Long) {
                if (what == Count.PRINT_READ) read.incrementAndGet()
            }
        }
        try {
            work()
        } finally {
            Meter.sink = before
        }
        return read.get()
    }
}
