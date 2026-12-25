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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/** Tabs that are lifted out of the strip, sent to the window as a finger sends it. */
internal abstract class SplitTouchBase(motion: Float = 1f) : SplitMotionBase(motion) {
    protected var at = Offset.Zero
        private set

    /** The tab with this [title] in the strip. */
    protected fun tab(title: String) = compose.onAllNodes(hasText(title) and hasClickAction()).onFirst()

    protected fun placeOfTab(title: String) = tab(title).fetchSemanticsNode().boundsInWindow

    /** A finger rests on the tab until it comes off. */
    protected fun hold(title: String, tool: Int = MotionEvent.TOOL_TYPE_FINGER) = hold(placeOfTab(title).let { Offset(it.left + minOf(40f, it.width / 2f), it.center.y) }, tool)

    /** The finger is at [point], and what comes next begins there. */
    protected fun startAt(point: Offset) {
        at = point
    }

    protected fun hold(point: Offset, tool: Int = MotionEvent.TOOL_TYPE_FINGER) {
        at = point
        touch(MotionEvent.ACTION_DOWN, at.x, at.y, tool)
        repeat(44) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            frame()
        }
    }

    /** It goes on to [to], with a frame after every step. */
    protected fun carry(to: Offset, steps: Int = 16, tool: Int = MotionEvent.TOOL_TYPE_FINGER, each: (Int) -> Unit = {}) {
        val from = at
        for (i in 1..steps) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            at = from + (to - from) * (i / steps.toFloat())
            touch(MotionEvent.ACTION_MOVE, at.x, at.y, tool)
            frame()
            each(i)
        }
    }

    /** [frames] pass as on a device: for Compose and for the views, and each of them is drawn. */
    protected fun pass(frames: Int) = repeat(frames) {
        shot().recycle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        frame()
    }

    protected fun release(tool: Int = MotionEvent.TOOL_TYPE_FINGER) = touch(MotionEvent.ACTION_UP, at.x, at.y, tool)
}

/** Two notebooks with what pupils have in them: the pages of a book and what is written beside it. */
internal abstract class SplitPictures : SplitTouchBase() {
    protected fun book() {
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

    /** More notebooks with something in them, the first [open] of them as tabs. */
    protected fun shelf(vararg titles: String, open: Int = titles.size) = titles.mapIndexed { i, title ->
        val template = listOf(PaperTemplate.RULED, PaperTemplate.GRID, PaperTemplate.DOTTED)[i % 3]
        notebook(title, template).also { doc ->
            RealInk.fill(app, doc.id, runBlocking { app.pages.getFirstPage(doc.id)!!.id }, if (i % 2 == 0) RealInk::lectureNotes else ({ page -> RealInk.scribble(page, NativeEngine.BRUSH_FELT, 0xFF2B5BD7.toInt(), 2f, 90f, 120f, 420f) }))
            if (i < open) runBlocking { app.library.openTab(doc.id) }
        }
    }

    protected fun lay(state: SplitViewState, dark: Boolean = false, more: () -> Unit = {}) = open(state, dark = dark) { book(); more() }

    /** The window as the display has it: with the corners the layers cut off. */
    protected fun photo(): Bitmap {
        val bmp = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(compose.activity.window, bmp, {}, Handler(Looper.getMainLooper()))
        return bmp
    }

    protected fun save(name: String, picture: Bitmap = photo()) {
        val file = File("build/outputs/roborazzi/split_$name.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Pictures in rows, a third of their size. */
    protected fun film(name: String, frames: List<Bitmap>, columns: Int = 4) {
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
    protected fun watch(frames: Int, each: Int = 1): List<Bitmap> = List(frames) { frame(each); photo() }
}
