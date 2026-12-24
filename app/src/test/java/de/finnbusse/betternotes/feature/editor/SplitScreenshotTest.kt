package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.PixelCopy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.RealInk
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Two notebooks with what pupils have in them: the pages of a book and what is written beside it. For looking at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
internal class SplitScreenshotTest : SplitMotionBase() {
    private fun book() {
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, index, canvas -> Backdrops.printedPage(canvas, background = Color.WHITE, ink = Color.BLACK, bar = index == 1) })
        a = runBlocking {
            val book = app.library.createDocument(DocumentType.PDF, "Biologie LK", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE))
            val first = app.pages.getPages(book.id)
            repeat(3) { app.pages.addPage(book.id, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE), pdf = PdfBackground("buch.pdf", it)) }
            app.pages.deletePages(book.id, first.map { it.id })
            book
        }
        RealInk.fill(app, a.id, runBlocking { app.pages.getFirstPage(a.id)!!.id }) { page ->
            RealInk.line(page, NativeEngine.BRUSH_HIGHLIGHTER, 0xFFFFE14D.toInt(), 14f, 70f, 210f, 420f, 210f)
            RealInk.scribble(page, NativeEngine.BRUSH_FELT, 0xFFD9483B.toInt(), 2f, 300f, 520f, 470f)
        }
        b = notebook("Analysis II", PaperTemplate.GRID)
        RealInk.fill(app, b.id, runBlocking { app.pages.getFirstPage(b.id)!!.id }, RealInk::lectureNotes)
        runBlocking {
            app.pages.addPage(b.id)
            app.library.openTab(a.id)
            app.library.openTab(b.id)
        }
    }

    private fun lay(state: SplitViewState, dark: Boolean = false) = open(state, dark = dark, content = ::book)

    /** The window as the display has it: with the corners the layers cut off. */
    private fun photo(): Bitmap {
        val bmp = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(compose.activity.window, bmp, {}, Handler(Looper.getMainLooper()))
        return bmp
    }

    private fun save(name: String, picture: Bitmap = photo()) {
        val file = File("build/outputs/roborazzi/split_$name.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Pictures in rows, a third of their size. */
    private fun film(name: String, frames: List<Bitmap>, columns: Int = 4) {
        val w = window.width / 3
        val h = window.height / 3
        val sheet = Bitmap.createBitmap(columns * (w + 6) + 6, (frames.size + columns - 1) / columns * (h + 6) + 6, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet).apply { drawColor(0xFFFF00FF.toInt()) }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        frames.forEachIndexed { i, frame ->
            val x = 6 + i % columns * (w + 6)
            val y = 6 + i / columns * (h + 6)
            canvas.drawBitmap(frame, null, Rect(x, y, x + w, y + h), paint)
        }
        save(name, sheet)
    }

    /** What is seen in the next frames, every [each]th of them. */
    private fun watch(frames: Int, each: Int = 1): List<Bitmap> = List(frames) { frame(each); photo() }

    private fun stills(dark: Boolean) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark)
        act { open(b.id) }
        rest()
        save("side_by_side$tone")
        act { activate(SplitSide.START); settleAt(1f / 3f) }
        rest()
        save("third$tone")
        compose.onNodeWithContentDescription(text(R.string.editor_pages)).performClick()
        rest()
        save("third_with_pages$tone")
    }

    @Test
    fun light() = stills(dark = false)

    @Test
    fun dark() = stills(dark = true)

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun upright() = stacked(dark = false)

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun uprightDark() = stacked(dark = true)

    private fun stacked(dark: Boolean) {
        val tone = if (dark) "_dark" else ""
        lay(SplitViewState(), dark)
        act { open(b.id) }
        rest()
        save("stacked$tone")
        act { activate(SplitSide.START); settleAt(2f / 3f) }
        rest()
        save("stacked_two_thirds$tone")
    }

    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun narrowest() {
        lay(SplitViewState())
        act { open(b.id) }
        rest()
        save("840")
    }

    @Test
    fun comingAndGoing() {
        lay(SplitViewState())
        act { open(b.id) }
        film("film_opening", watch(24, each = 2))
        rest()
        act { closeSide(SplitSide.START, own)?.let { own = it } }
        film("film_closing", watch(24, each = 2))
    }

    @Test
    fun changingPlaces() {
        lay(SplitViewState())
        act { open(b.id); settleAt(1f / 3f) }
        rest()
        act { swap() }
        val there = watch(8, each = 2)
        act { swap() }
        film("film_swapping_and_back", there + watch(16, each = 2))
    }

    @Test
    fun pulledToTheEdge() {
        lay(SplitViewState())
        act { open(b.id) }
        rest()
        val from = handle()
        touch(MotionEvent.ACTION_DOWN, from.x, from.y)
        val way = ArrayList<Bitmap>()
        pull(from, from.x + 200f, steps = 20) { if (it % 4 == 0) way += photo() }
        save("held")
        pull(Offset(from.x + 200f, from.y), from.x + 520f, steps = 32) { if (it % 4 == 0) way += photo() }
        touch(MotionEvent.ACTION_UP, from.x + 520f, from.y)
        film("film_resizing", way + watch(11, each = 2))
    }

    @Test
    fun anotherNotebookInAHalf() {
        lay(SplitViewState())
        act { open(b.id) }
        rest()
        val c = notebook("Chemie", PaperTemplate.RULED)
        act { own = put(c.id, SplitSide.START, own) }
        film("film_another", watch(8))
        rest()
        act { choose(SplitSide.END) }
        rest()
        save("choosing")
    }
}
