package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.editor.canvas.differentPixels
import de.finnbusse.betternotes.feature.editor.canvas.saveForInspection
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.render.InkGround
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** The pieces a graph is drawn in while a knob is pulled: together they are its ink. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PullPictureTest {
    private val text = """
        origin 200 300
        ticks 28.3465 28.3465
        units 1 1
        area 109.96 200.96 299.04 390.04
        let a 1.5
        let b -1
        axes ff1f1f1f 0.95
        graph ffc62828 1.9 solid b*x
        graph ff1b4fd8 1.9 solid a*x^(2)-2
        gap 0.5 1
        derivative ff1b4fd8 1.4 dashed a*x^(2)-2
        tangent ff2e7d32 1.4 dashed 1; a*x^(2)-2
        mark ff1b4fd8 2 1; a*x^(2)-2
        name ff1b4fd8 f a*x^(2)-2
        name ffc62828 g b*x
        slider ff1f1f1f 1.9 a -3 3 1 420 240
        gap -2 -1.5
        without a tick 2
        without a number 3
        slider ff1f1f1f 1.9 b -3 3 1 420 284
        without x 2
    """.trimIndent() + "\n"

    private val ground = InkGround(PaperColors.WHITE, null, true)
    private val scale = 3f

    @Before
    fun warmUp() = warmUpNativeGraphics()

    private fun read(letter: Char = 'a', of: String = text) = PlotText.read(of, letter, NativeEngine::plotLetters, PullPlaces.read(of, letter))!!

    private fun picture(draw: (Canvas) -> Unit): Bitmap {
        val b = Bitmap.createBitmap((450 * scale).toInt(), (230 * scale).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        c.scale(scale, scale)
        c.translate(-90f, -180f)
        draw(c)
        return b
    }

    private fun ink(spec: String) = picture { c -> for (s in strokes(NativeEngine.plotPreview(spec))) c.drawPath(s.path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.argb }) }

    private fun pieces(p: PullPicture) = picture { c ->
        fun draw(i: InkPicture) = InkPainter().draw(c, i, ground, exact = true)
        PlotPainter().apply { show(PlotPicture(p.still!!, emptyList(), fades = false), glide = false) }.draw(c, ground, emptyList(), 1f, true)
        draw(p.sliders!!.fixed)
        for (n in p.sliders.numbers) draw(n.ink)
        draw(p.curves)
        draw(p.name.knob)
        draw(p.name.ink)
    }

    private fun assertSame(name: String, whole: Bitmap, pieces: Bitmap) {
        // the round ends of lines are smoothed once for every piece they are drawn in
        val n = differentPixels(whole, pieces, 60)
        if (n > 0) {
            saveForInspection(whole, "$name-whole")
            saveForInspection(pieces, "$name-pieces")
        }
        assertEquals("pixels that differ", 0, n)
    }

    @Test
    fun thePiecesAreTheInkAsItIs() {
        val t = read()
        assertSame("pull-start", ink(text), pieces(PullDrawer(t).draw(t.start, withStill = true)))
    }

    @Test
    fun thePiecesAreTheInkItBecomes() {
        for (rest in listOf(
            KnobRest(Exact.of(-0.7), SliderLine(-3, 3), 0),
            // the line has grown, and its numbers have moved on
            KnobRest(Exact.of(4), SliderLine(-3, 4), 0),
            KnobRest(Exact.of(4), SliderLine(-2, 4), -1),
        )) {
            val t = read()
            assertSame("pull-$rest", ink(t.whole(rest)), pieces(PullDrawer(t).draw(rest, withStill = true)))
        }
    }

    @Test
    fun aSliderHasThreeNumbersThatCanGiveWayOnTheirOwn() {
        val t = read('b')
        val p = PullDrawer(t).draw(t.start, withStill = false)
        // three of b, two of a: its 3 is rubbed out
        assertEquals(5, p.sliders!!.numbers.size)
        assertEquals(5, p.sliders.numbers.map { it.place }.toSet().size)
        assertNull(p.still)
        val zero = p.sliders.numbers.single { it.area.centerX() in 418f..422f && it.area.centerY() > 284f }
        assertTrue(zero.area.top > 284f + 7f)
    }

    @Test
    fun aLineThatStaysIsNotDrawnAgain() {
        val t = read()
        val d = PullDrawer(t)
        assertNotNull(d.draw(t.start, withStill = false).sliders)
        assertNull(d.draw(t.start.copy(value = Exact.of(2)), withStill = false).sliders)
        assertNotNull(d.draw(KnobRest(Exact.of(4), SliderLine(-3, 4), 0), withStill = false).sliders)
    }

    @Test
    fun whereTheCurveHasNoValueTheRestStays() {
        val t = read(of = text.replace("a*x^(2)-2", "sqrt(a)*x"))
        val p = PullDrawer(t).draw(t.start.copy(value = Exact.of(-1)), withStill = true)
        assertTrue(p.curves.isEmpty)
        assertTrue(p.still!!.strokes.isNotEmpty())
        assertTrue(!p.name.ink.isEmpty && !p.name.knob.isEmpty)
    }

    @Test
    fun nameAndKnobStandWhereTheEngineSaysTheyAre() {
        val t = read()
        val n = PullDrawer(t).name(t.start)
        assertEquals(420f - 3 * GraphSession.CENTIMETRE, n.left, 1e-2f)
        assertEquals(230f, n.baseline, 1e-3f)
        assertEquals(420f + 1.5f * GraphSession.CENTIMETRE, n.knob.bounds.centerX(), 0.05f)
        assertEquals(240f, n.knob.bounds.centerY(), 0.05f)
        assertEquals(10f, n.knob.bounds.width(), 0.1f)
    }
}
