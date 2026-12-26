package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PenHand
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.WindowFrames
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.glassMmPerPt
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.RealInk
import java.io.File
import java.time.Duration
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What the pen does by itself, frame by frame, on a page of physics in a tablet window that is dark around the paper. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
internal class GestureWindowPicturesTest : WiredEditorBase() {
    private lateinit var rows: Map<Int, LongArray>

    /** The page as wide as the owner has it, or [close] as one goes to write; [printed] is what it is a sheet of. */
    private fun window(dark: Boolean = true, close: Boolean = false, printed: ((Canvas) -> Unit)? = null): CanvasEditorController {
        setUp()
        configure(app, { it.copy(toolbarAnchor = ToolbarAnchor.TOP) })
        val before = listOf("Deutsch", "Englisch", "Geschichte", "Religion", "Mathe LK").map { notebook(it, PaperTemplate.RULED) }
        a = runBlocking { app.library.renameDocument(a.id, "Physik"); app.library.getDocument(a.id)!! }
        runBlocking { repeat(2) { app.pages.addPage(a.id, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE)) } }
        if (printed == null) {
            RealInk.fill(app, a.id, runBlocking { app.pages.getFirstPage(a.id)!!.id }) { rows = HandwrittenPage.write(it) }
        } else {
            Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> printed(canvas) })
            runBlocking { app.pages.addPage(a.id, position = 0, spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE), pdf = PdfBackground("print.pdf", 0)) }
        }
        val after = listOf("Whiteboard", "Kunst", "Notizheft").map { notebook(it, PaperTemplate.RULED) }
        runBlocking {
            for (id in listOf(a.id, b.id)) app.library.closeTab(id)
            for (id in before.map { it.id } + a.id + after.map { it.id }) app.library.openTab(id)
        }
        show(SplitViewState(), dark = dark)
        rest()
        compose.onNodeWithContentDescription("Seiten").performClick()
        rest()
        return left().controller.also {
            it.view(below = 152f, scale = (if (close) CLOSE else 1f) * 766f / 1.5f / 595f)
            compose.runOnUiThread { it.updateTools { t -> t.copy(active = Tool.PEN).withPen(PenConfig(0xFF1F1F1F.toInt(), 1.4f)) } }
            rest()
            pause()
        }
    }

    /** The words in the line [row]: where they are (left, top, right, bottom in pt), from left to right. */
    private fun words(c: CanvasEditorController, row: Int): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (b in rows.getValue(row).map { bounds(page(c).handle, longArrayOf(it)) }.sortedBy { it[0] }) {
            val last = out.lastOrNull()
            if (last != null && b[0] - last[2] < GAP) {
                last[1] = minOf(last[1], b[1]); last[2] = maxOf(last[2], b[2]); last[3] = maxOf(last[3], b[3])
            } else {
                out += b
            }
        }
        return out
    }

    private fun CanvasEditorController.onGlass(pts: List<Pt>) = pts.map { toScreenX(slots[0], it.x) to toScreenY(slots[0], it.y) }

    /** From here on each frame of the canvas is one of the test. */
    private fun still() {
        compose.mainClock.autoAdvance = false
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME))
    }

    /** The pen goes along [at] while time stands still: nothing waits for rest. */
    private fun go(at: List<Pair<Float, Float>>, lift: Boolean = true) {
        val view = left()
        hand.touch(view, 0, STYLUS, at[0].first, at[0].second)
        for (p in at.drop(1)) hand.slide(view, 0 to p)
        if (lift) hand.lift(0)
    }

    /** The paper around [area] (pt) as it is now. */
    private fun part(c: CanvasEditorController, area: FloatArray): Bitmap {
        val s = c.slots[0]
        val at = Rect(c.toScreenX(s, area[0]).toInt(), c.toScreenY(s, area[1]).toInt(), c.toScreenX(s, area[2]).toInt(), c.toScreenY(s, area[3]).toInt())
        // the window is large: only what is looked at takes memory
        val picture = Bitmap.createBitmap(at.width(), at.height(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.translate(-at.left.toFloat(), -at.top.toFloat())
        c.renderer.drawPages(canvas)
        c.renderer.drawOverlay(canvas)
        return picture
    }

    private fun beside(parts: List<Bitmap>): Bitmap {
        val gap = 12
        val all = Bitmap.createBitmap(parts.sumOf { it.width } + gap * (parts.size - 1), parts.maxOf { it.height }, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(all)
        canvas.drawColor(Color.rgb(24, 24, 24))
        var x = 0f
        for (p in parts) {
            canvas.drawBitmap(p, x, 0f, null)
            x += p.width + gap
        }
        return all
    }

    private fun strip(name: String, close: Boolean) = if (close) "${name}_close" else name

    private fun save(name: String, picture: Bitmap) {
        val file = File("build/outputs/roborazzi/gesture_$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Lets frames pass until [until], and not longer than [ms]. */
    private fun until(ms: Long = 2_000, until: () -> Boolean) {
        for (i in 0..ms / FRAME) {
            if (until()) return
            frame()
            Thread.sleep(4)
        }
        assertTrue("it never came", until())
    }

    @Test
    fun aWordIsScribbledOut() = scribbled(close = false)

    @Test
    fun aWordIsScribbledOutCloseUp() = scribbled(close = true)

    private fun scribbled(close: Boolean) {
        val c = window(close = close)
        val word = words(c, ROW)[WORD]
        val around = floatArrayOf(word[0] - 60, word[1] - 22, word[2] + 60, word[3] + 22)
        val before = everything(c)
        still()
        go(c.onGlass(PenHand.scratch(word[0] - 3, word[2] + 3, word[1] + 1, word[3] - 1, glassMmPerPt(c.viewport.scale, c.density), runs = 9)))
        val parts = arrayListOf(part(c, around))
        assertTrue(c.effects.isRunning)
        assertTrue(everything(c) < before)
        val whole = parts[0]
        until { !part(c, around).sameAs(whole) }
        for (wait in listOf(4, 2)) {
            frame(wait)
            parts += part(c, around)
        }
        until { !c.effects.isRunning }
        parts += part(c, around)
        save(strip("scratch", close), beside(parts))
        end()
        assertEquals(1, compose.onAllNodes(hasText("Rückgängig")).fetchSemanticsNodes().size)
        if (!close) save("scratch_first_time", WindowFrames(compose.activity).next())
    }

    @Test
    fun aLineClosesRoundAWord() = encircled(close = false)

    @Test
    fun aLineClosesRoundAWordCloseUp() = encircled(close = true)

    private fun encircled(close: Boolean) {
        val c = window(close = close)
        val word = words(c, ROW)[WORD]
        val around = floatArrayOf(word[0] - 45, word[1] - 32, word[2] + 45, word[3] + 32)
        still()
        val loop = c.onGlass(PenHand.ellipse(word[0] - 13, word[1] - 8, word[2] + 11, word[3] + 7))
        go(loop, lift = false)
        val parts = arrayListOf(part(c, around))
        until { c.effects.isRunning }
        // the first drawing asks for the tiles, which come beside the frames; those take no time here
        part(c, around)
        Thread.sleep(200)
        for (wait in listOf(3, 3)) {
            frame(wait)
            parts += part(c, around)
        }
        if (!close) save("loop_half_way", WindowFrames(compose.activity).next())
        until { !c.effects.isRunning }
        parts += part(c, around)
        save(strip("loop", close), beside(parts))
        assertTrue(c.selection.value!!.count > 1)
        hand.lift(0)
        end()
        if (!close) save("loop_selected", WindowFrames(compose.activity).next())
    }

    /** The line was meant: undo has it back, and the word stays. */
    @Test
    fun aLineComesBack() {
        val c = window()
        val word = words(c, ROW)[WORD]
        still()
        go(c.onGlass(PenHand.ellipse(word[0] - 13, word[1] - 8, word[2] + 11, word[3] + 7)), lift = false)
        until { c.selection.value != null }
        until { !c.effects.isRunning }
        hand.lift(0)
        end()
        val before = everything(c)
        compose.onNodeWithContentDescription("Rückgängig").performClick()
        end()
        assertEquals(before + 1, everything(c))
        save("loop_back", WindowFrames(compose.activity).next())
    }

    @Test
    fun aFieldOfAWorksheetIsShaded() = shaded(dark = true)

    @Test
    fun aFieldOfAWorksheetIsShadedInTheLight() = shaded(dark = false)

    /** A table of a worksheet with words in its cells: one cell is shaded, and in another one a word is scribbled out. */
    private fun shaded(dark: Boolean) {
        val c = window(dark, printed = ::table)
        val page = page(c).handle
        val glass = glassMmPerPt(c.viewport.scale, c.density)
        fun word(text: String, column: Int, row: Int) = PenHand.write(page, text, X + column * CELL_W + 14f, Y + row * CELL_H + 27f, 9f, width = 1.4f).size
        val words = listOf(word("eis", 1, 1), word("schwimmt", 2, 1), word("kork", 1, 2), word("sinkt", 2, 2), word("stahl", 1, 3), word("sinkt", 2, 3))
        compose.runOnUiThread { c.applied(c.slots[0], floatArrayOf(0f, 0f, 595f, 500f), words.sum()) }
        rest()
        pause()
        val pen = c.toolState.value.pen
        compose.runOnUiThread { c.updateTools { it.withPen(PenConfig(0xFF1B4FD8.toInt(), 1.4f)) } }
        rest()
        // to and fro from one side of the cell to the other
        val l = X + CELL_W + 3f
        val t = Y + CELL_H + 4f
        val runs = 11
        val ways = FloatArray(2 * runs) { i -> if (i % 2 == 0) (if (i % 4 == 0) l else l + CELL_W - 6f) else t + (i / 2) * (CELL_H - 8f) / (runs - 1) }
        draw(left(), c.onGlass(trace(*ways, step = 2.2f / glass)))
        waitUntil(message = "it is decided") { c.gestures.isIdle }
        rest()
        assertEquals("what is written in the cell stays", words.sum() + 1, everything(c))
        compose.runOnUiThread { c.updateTools { it.withPen(pen) } }
        pause()
        val at = X + 2 * CELL_W + 14f
        val wrong = Y + 2 * CELL_H + 27f
        draw(left(), c.onGlass(PenHand.scratch(at - 4f, at + HandLettering.width("sinkt", 9f) + 3f, wrong - 13f, wrong + 2f, glass)))
        waitUntil(message = "it is decided") { c.gestures.isIdle }
        rest()
        assertEquals("a word that is scribbled out goes", words.sum() + 1 - words[3], everything(c))
        capture(if (dark) "worksheet_dark" else "worksheet_light")
    }

    private fun table(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF101010.toInt(); textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
        canvas.drawText("Schwimmen und Sinken", X, Y - 50f, paint)
        paint.typeface = Typeface.DEFAULT
        paint.textSize = 11f
        canvas.drawText("Trage deine Beobachtung ein. Male das Feld aus, das dich überrascht hat.", X, Y - 28f, paint)
        for ((k, head) in listOf("Versuch", "Stoff", "Beobachtung").withIndex()) canvas.drawText(head, X + k * CELL_W + 10f, Y + 25f, paint)
        for (k in 1..3) canvas.drawText("$k", X + 10f, Y + k * CELL_H + 25f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.8f
        for (k in 0..3) canvas.drawLine(X + k * CELL_W, Y, X + k * CELL_W, Y + 4 * CELL_H, paint)
        for (k in 0..4) canvas.drawLine(X, Y + k * CELL_H, X + 3 * CELL_W, Y + k * CELL_H, paint)
    }

    @Test
    fun aShapeGlidesIntoPlace() = shaped(close = false)

    @Test
    fun aShapeGlidesIntoPlaceCloseUp() = shaped(close = true)

    private fun shaped(close: Boolean) {
        val c = window(close = close)
        val word = words(c, ROW)[WORD]
        val around = floatArrayOf(word[0] - 45, word[1] - 32, word[2] + 45, word[3] + 32)
        still()
        val (l, t, r, b) = word
        // a hand that is in a hurry: no side is level, and none is quite straight
        val box = trace(l - 14, t - 5, r + 12, t - 9, r + 15, b + 5, l - 11, b + 8, l - 15, t - 2, step = 4f)
            .mapIndexed { i, p -> Pt(p.x + 0.9f * sin(i * 0.35f), p.y + 0.9f * sin(i * 0.28f)) }
        go(c.onGlass(box), lift = false)
        val parts = arrayListOf(part(c, around))
        until { c.input.overlayAnimating() }
        for (wait in listOf(2, 3)) {
            frame(wait)
            parts += part(c, around)
        }
        until { !c.input.overlayAnimating() }
        frame()
        parts += part(c, around)
        save(strip("shape", close), beside(parts))
        hand.lift(0)
        end()
        assertEquals("one shape more", 1, NativeEngine.pageElementCount(page(c).handle, NativeEngine.KIND_ALL) - rows.values.sumOf { it.size })
    }

    @Test
    fun theOptionsOfTheEraser() = eraser(dark = true)

    @Test
    fun theOptionsOfTheEraserInTheLight() = eraser(dark = false)

    private fun eraser(dark: Boolean) {
        window(dark)
        repeat(2) {
            compose.onNodeWithContentDescription("Radierer").performClick()
            rest()
        }
        awaitNode(hasText("Durchkritzeln löscht"))
        capture(if (dark) "eraser_dark" else "eraser_light")
    }

    private companion object {
        const val ROW = 4
        const val WORD = 1

        /** The table on the worksheet and its cells (pt). */
        const val X = 70f
        const val Y = 140f
        const val CELL_W = 150f
        const val CELL_H = 42f

        /** How much closer one is to the page to write. */
        const val CLOSE = 2.2f

        /** Words lie farther apart than this (pt). */
        const val GAP = 4.5f
    }
}
