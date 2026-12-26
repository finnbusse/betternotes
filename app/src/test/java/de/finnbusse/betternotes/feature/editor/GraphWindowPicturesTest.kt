package de.finnbusse.betternotes.feature.editor

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages
import de.finnbusse.betternotes.feature.editor.graph.keys
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tablet window as large as the one graphs are drawn in most, dark, with nine notebooks and the pages beside the paper. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
internal class GraphWindowPicturesTest : WiredEditorBase() {
    private fun window(notebook: () -> Unit): CanvasEditorController {
        setUp()
        val before = listOf("Deutsch", "Englisch", "Geschichte", "Religion", "Physik").map { notebook(it, PaperTemplate.RULED) }
        notebook()
        val after = listOf("Whiteboard", "Kunst", "Notizheft").map { notebook(it, PaperTemplate.RULED) }
        runBlocking {
            for (id in listOf(a.id, b.id)) app.library.closeTab(id)
            for (id in before.map { it.id } + a.id + after.map { it.id }) app.library.openTab(id)
        }
        show(SplitViewState(), dark = true)
        rest()
        compose.onNodeWithContentDescription("Seiten").performClick()
        rest()
        return left().controller
    }

    private fun letter(page: Long, text: String, x: Float, row: Int, size: Float = 7f) {
        for (s in HandLettering.strokes(text, x, HandwrittenPage.line(row) - 1, size)) {
            val points = FloatArray(s.xs.size * 5)
            for (i in s.xs.indices) {
                points[i * 5] = s.xs[i]
                points[i * 5 + 1] = s.ys[i]
                points[i * 5 + 2] = s.ps[i]
                points[i * 5 + 4] = i * 8f
            }
            val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.3f, 0f, 0, System.currentTimeMillis())
            NativeEngine.strokeAdd(stroke, points, s.xs.size, null, 0)
            NativeEngine.strokeEnd(stroke, FloatArray(4))
        }
    }

    private fun maths(write: (Long) -> Unit) {
        a = runBlocking { app.library.renameDocument(a.id, "Mathe LK"); app.library.getDocument(a.id)!! }
        runBlocking { repeat(2) { app.pages.addPage(a.id, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE)) } }
        RealInk.fill(app, a.id, runBlocking { app.pages.getFirstPage(a.id)!!.id }) { write(it) }
    }

    private fun graph(page: Long, term: String, more: String = "") {
        val spec = """
            origin 200 280
            ticks 28.3465 28.3465
            units 1 1
            area 53.27 152.61 355.73 398.39
            ${if ("a*" in term) "let a 0.5" else ""}
            axes ff1f1f1f 0.95
            graph ff1f1f1f 1.4 solid $term
            $more
        """.trimIndent().lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n") + "\n"
        assertTrue(NativeEngine.plotCommit(page, spec, 1L, FloatArray(4)) > 0)
    }

    private fun CanvasEditorController.look() = view(below = 152f, scale = 766f / 1.5f / 595f)

    private fun CanvasEditorController.at(x: Float, y: Float) = toScreenX(slots[0], x) to toScreenY(slots[0], y)

    private fun way(from: Pair<Float, Float>, to: Pair<Float, Float>, steps: Int = 12, rests: Int = 30) =
        List(steps + 1) { i -> from.first + (to.first - from.first) * i / steps to from.second + (to.second - from.second) * i / steps } + List(rests) { to }

    /** The clock of the test goes on while the first event is answered: a tap says itself how long it took. */
    private fun tap(c: CanvasEditorController, x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 60)) {
            val e = MotionEvent.obtain(down, time, action, x, y, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            c.host!!.dispatchTouchEvent(e)
            e.recycle()
        }
        compose.waitForIdle()
    }

    @Test
    fun aKnobIsHeldDaysLater() {
        val c = window {
            maths { page ->
                letter(page, "Der Faktor a", 36f, 1, 9f)
                letter(page, "nach oben offen", 387f, 9)
                letter(page, "nach unten offen", 387f, 10)
                graph(page, "a*x^(2)-3", "slider ff1f1f1f 1.4 a -3 3 1 387 204")
            }
        }
        c.look()
        waitUntil(message = "the slider is known") { c.knobs.spotsOf(c.slots[0]).size == 1 }
        pause()
        capture("knob_rests")
        val k = c.knobs.spotsOf(c.slots[0]).single()
        val from = c.at(k.x, k.y)
        val slop = 9 * c.density
        val to = from.first + slop + 28.3465f * c.viewport.scale to from.second + 10f
        draw(c.host!!, way(from, from.first + slop to from.second, 3, 0) + way(from.first + slop to from.second, to), FINGER, lift = false)
        assertTrue(c.knobs.isPulled)
        capture("knob_held")
        hand.lift(0)
        rest()
        capture("knob_let_go")
        assertEquals(1.5f, NativeEngine.plotKnobs(page(c).handle)[1], 0.051f)
    }

    @Test
    fun aFingerIsOnTheCurve() {
        val c = window {
            maths { page ->
                letter(page, "Kurvendiskussion", 36f, 1, 9f)
                graph(page, "x^(3)-3*x")
            }
        }
        c.look()
        pause()
        // a tap on the finished curve opens it
        val on = c.at(200f - 28.3465f, 280f - 2 * 28.3465f)
        draw(c.host!!, List(4) { on }, FINGER)
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        capture("curve_open")
        val low = c.at(200f + 28.3465f, 280f + 2 * 28.3465f)
        draw(c.host!!, way(c.at(200f + 14f, 280f + 40f), low.first + 4f to low.second + 14f), FINGER, lift = false)
        capture("curve_touched")
        hand.lift(0)
        rest()
        // a tap leaves a cross at the place; right after the graph has opened it is the second one of a double tap
        pause()
        val session = c.graphs.session!!
        tap(c, low.first + 4f, low.second + 4f)
        assertEquals("a cross at the low point", 1, session.crosses.size)
        rest()
        capture("curve_crossed")
    }

    @Test
    fun aGraphWithSlidersFindsItsPlaceOnAWorksheet() {
        val c = window {
            PrintedPages.show(app)
            a = runBlocking { app.library.getDocument(PrintedPages.notebook(app, PrintedPages.TEXT))!!.also { app.library.renameDocument(it.id, "Mathe LK") } }
        }
        c.look()
        openGraph(c)
        for (key in keys("a x² + b")) compose.runOnUiThread { c.graphs.session!!.type(key) }
        rest()
        capture("worksheet_open")
        tapKey("Fertig")
        rest()
        c.look()
        capture("worksheet_done")
    }
}
