package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.testing.Backdrops
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What is printed on the page of a PDF is in the way of new things, like ink. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class PrintedInkTest : BackdropCanvas() {
    private val paint = Paint()

    /** A page of 480 x 480 px with writing at the top, a tinted box in the middle and a faint grid everywhere. */
    private fun page(paper: Int, ink: Int, tint: Int, line: Int) = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(paper)
        fun box(argb: Int, l: Int, t: Int, r: Int, b: Int) = c.drawRect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat(), paint.apply { color = argb })
        for (i in 0 until 480 step 12) {
            box(line, i, 0, i + 1, 480)
            box(line, 0, i, 480, i + 1)
        }
        for (i in 0 until 20) box(ink, 40 + i * 20, 40, 48 + i * 20, 54)
        box(tint, 60, 200, 420, 330)
    }

    /** The page lies at (100, 20), one of its px is 2 px of the canvas. */
    private fun map(page: Bitmap) = InkMap.of(1200, 1000, 2f).also { runBlocking { it.addPdf(page, 100f, 20f, 2f) } }

    private fun InkMap.on(l: Int, t: Int, r: Int, b: Int) = under(Rect(100f + l * 2, 20f + t * 2, 100f + r * 2, 20f + b * 2))

    @Test
    fun writingCountsAndPaperTintAndAFaintGridDoNot() {
        for ((name, page) in listOf(
            "light" to page(Color.WHITE, Color.BLACK, 0xFFD8E6F6.toInt(), 0xFFE0E0E0.toInt()),
            "dark" to page(0xFF161B2E.toInt(), 0xFFE8E8F0.toInt(), 0xFF242B42.toInt(), 0xFF252A3E.toInt()),
        )) {
            val m = map(page)
            assertTrue("$name: a letter", m.on(40, 40, 48, 54) > 0.9f)
            assertTrue("$name: a line of writing", m.on(40, 40, 428, 54) in 0.3f..0.8f)
            assertEquals("$name: empty paper", 0f, m.on(20, 80, 460, 180), 0f)
            assertEquals("$name: a tinted box", 0f, m.on(100, 240, 380, 300), 0f)
            assertEquals("$name: beside the page", 0f, m.under(Rect(0f, 0f, 96f, 1000f)), 0f)
        }
    }

    @Test
    fun aPictureLargerThanTheMapIsReadWhereTheMapIs() {
        val page = page(Color.WHITE, Color.BLACK, 0xFFD8E6F6.toInt(), Color.WHITE)
        val m = InkMap.of(Rect(180f, 100f, 300f, 140f), 2f)
        runBlocking { m.addPdf(page, 100f, 20f, 2f) }
        // the first letter begins at 180 px
        assertTrue(m.under(Rect(180f, 100f, 196f, 128f)) > 0.9f)
        assertEquals(0f, m.under(Rect(200f, 100f, 214f, 128f)), 0f)
        val away = InkMap.of(Rect(2000f, 2000f, 2100f, 2100f), 2f)
        runBlocking { away.addPdf(page, 100f, 20f, 2f) }
        assertTrue(away.ink.all { it.toInt() == 0 })
    }

    @Test
    fun aPartOfTheMapIsFullOrEmptyToAShare() {
        val m = InkMap.of(400, 400, 1f)
        m.addBox(Rect(100f, 100f, 200f, 200f))
        assertEquals(1f, m.under(Rect(120f, 120f, 180f, 180f)), 0f)
        assertEquals(0.5f, m.under(Rect(0f, 100f, 200f, 200f)), 0.05f)
        assertEquals(0f, m.under(Rect(220f, 100f, 300f, 200f)), 0f)
        assertEquals("a point is the square it lies in", 1f, m.under(Rect(151f, 151f, 151f, 151f)), 0f)
        assertEquals("beside the map", 0f, m.under(Rect(-90f, 0f, -10f, 50f)), 0f)
    }

    @Test
    fun onTheCanvasPrintIsInTheWayAndALiftedGraphIsNot() {
        openPdf { Backdrops.printedPage(it) }
        val c = h.controller
        val ps = h.slot()
        waitUntil(message = "the page of the PDF is seen") { h.renderPages(); ps.pdfPreview != null }
        // a graph in the empty band at the top
        val spec = "origin 300 60\nticks 20 20\nunits 1 1\narea 240 20 360 100\naxes ff1f1f1f 2\ngraph ff1f1f1f 4 solid 0*x\n"
        assertTrue(NativeEngine.plotCommit(h.handle, spec, 1L, FloatArray(4)) > 0)
        assertTrue(NativeEngine.plotLift(h.handle, 300f, 60f, 0f, FloatArray(4)))
        fun map(flags: Int): InkMap {
            val done = CoroutineScope(Dispatchers.Main).async { c.inkInView(ps, flags = flags) }
            waitUntil(message = "the map") { done.isCompleted }
            return runBlocking { done.await() }
        }
        val v = c.viewOf(ps)
        fun InkMap.on(l: Float, t: Float, r: Float, b: Float) = under(Rect(v.left + l * v.scale, v.top + t * v.scale, v.left + r * v.scale, v.top + b * v.scale))
        val whole = map(0)
        // the lines of writing stand on 130, 146, ... pt
        assertTrue("a line of print", whole.on(50f, 122f, 300f, 130f) > 0.4f)
        assertTrue("a graph", whole.on(250f, 58f, 350f, 62f) > 0.9f)
        assertEquals("empty", 0f, whole.on(20f, 20f, 200f, 100f), 0f)
        val without = map(NativeEngine.RENDER_SKIP_LIFTED)
        assertEquals("a graph that is lifted", 0f, without.on(250f, 20f, 350f, 100f), 0f)
        assertTrue("print stays", without.on(50f, 122f, 300f, 130f) > 0.4f)
    }
}
