package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.editor.render.InkGround
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** How a knob looks out from under a fingertip, and what gives way to it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KnobLookTest {
    private val text = """
        origin 200 300
        ticks 28.3465 28.3465
        units 1 1
        area 109.96 200.96 299.04 390.04
        let a 1.5
        let b -1
        axes ff1f1f1f 0.95
        graph ff1b4fd8 1.9 solid a*x^(2)+b
        slider ff1f1f1f 1.9 a -3 3 1 420 240
        slider ff1f1f1f 1.9 b -3 3 1 420 284
    """.trimIndent() + "\n"
    private val density = 2f

    private fun look(letter: Char = 'a', before: KnobLook? = null, glides: Boolean = true): KnobLook {
        val t = PlotText.read(text, letter, NativeEngine::plotLetters)!!
        val first = PullDrawer(t).draw(t.start, withStill = false)
        return KnobLook(t.slider, RectF(first.name.ink.bounds), hasKnob = true, isExact = true, density, before) { glides }.apply {
            show(first.name, first.sliders)
            put(t.value.parts.toFloat() / t.slider.line.tick.parts)
        }
    }

    private fun KnobLook.frames(ms: Int, scale: Float): Boolean {
        var moves = false
        for (i in 0 until ms / 16) moves = step(0.016f, scale)
        return moves
    }

    private fun slider(stretch: Double = 1.0) = PlotText.read(text, 'a', NativeEngine::plotLetters)!!.slider.let { SliderInk(it.argb, it.width, it.letter, it.line, it.x, it.y, stretch, stretch) }

    @Test
    fun knobAndValueAreAsLargeInTheHandAtEveryZoom() {
        val size = KnobSize(density)
        for (scale in listOf(1.2f, 2.5f, 3.38f)) {
            size.set(slider(), scale, grown = 0f)
            assertEquals("its ink", 5f * scale, size.radius, 0.01f)
            assertEquals(1f, size.writing, 0f)
            assertEquals(10f * scale, size.rise, 0.01f)
            assertEquals(0f, size.rim + size.padX + size.padY, 0f)
            size.set(slider(), scale, grown = 1f)
            assertEquals(14f * density, size.radius, 0.01f)
            assertEquals(2f * density, size.rim, 0.01f)
            assertEquals("digits 14 dp high", maxOf(14f * density, 8.15f * scale * 1.1f), size.writing * 8.15f * scale, 0.01f)
            assertEquals(maxOf(10f * scale, 18f * density), size.rise, 0.01f)
            assertEquals(5f * density, size.padX, 0.01f)
            assertEquals(3f * density, size.padY, 0.01f)
        }
        // where the ink is that large already it still grows
        size.set(slider(stretch = 2.0), 5f, grown = 1f)
        assertEquals(50f * 1.1f, size.radius, 0.01f)
        assertEquals(1.1f, size.writing, 0.001f)
        // a spring that swings below nothing draws nothing
        size.set(slider(), 3f, grown = -0.1f)
        assertTrue(size.radius >= 0f && size.rim == 0f && size.padX == 0f)
    }

    @Test
    fun theNumbersItComesNearToGiveWayAndComeBack() {
        val scale = 2f
        val look = look()
        // places: a -3, 0, 3; then those of b
        look.isLarge = true
        look.frames(1_000, scale)
        assertEquals("the knob stands at 1,5", listOf(1f, 1f, 1f), (0..2).map(look::presenceOf))
        look.moveTo(3f, byHand = 1.5f)
        look.frames(1_000, scale)
        assertEquals("it stands above the 3", listOf(1f, 1f, 0f), (0..2).map(look::presenceOf))
        look.moveTo(-3f, byHand = -6f)
        look.frames(1_000, scale)
        assertEquals(listOf(0f, 1f, 1f), (0..2).map(look::presenceOf))
        look.fade()
        look.frames(1_000, scale)
        assertEquals("ink again", listOf(1f, 1f, 1f), (0..2).map(look::presenceOf))
        assertTrue(look.isGone)
        // the value of b grows into the numbers of a, which stand above it
        val b = look('b')
        b.isLarge = true
        b.frames(1_000, 1.6f)
        assertEquals("the -3 of a", 0f, b.presenceOf(3), 0f)
        assertEquals("the 3 of a", 1f, b.presenceOf(5), 0f)
    }

    @Test
    fun theHandHasItAtOnceAndToATenthItRuns() {
        val look = look()
        look.isLarge = true
        look.frames(1_000, 2f)
        look.moveTo(1.7f, byHand = 0.2f)
        assertFalse("nothing is on its way", look.frames(16, 2f))
        // the finger was between two tenths: the knob runs a little, and comes to rest
        look.moveTo(1.8f, byHand = 0f)
        assertTrue(look.frames(16, 2f))
        assertFalse(look.frames(1_000, 2f))
        assertEquals(420f + 1.8f * GraphSession.CENTIMETRE, look.knobPt, 0.01f)
        val still = look(glides = false)
        still.isLarge = true
        still.frames(1_000, 2f)
        still.moveTo(1.8f, byHand = 0f)
        assertFalse("without animations it is there", still.frames(16, 2f))
    }

    @Test
    fun heldAgainItGoesOnFromWhereItWas() {
        val first = look()
        first.isLarge = true
        first.frames(1_000, 2f)
        first.fade()
        first.step(0.016f, 2f)
        assertFalse(first.isGone)
        val again = look(before = first)
        again.isLarge = true
        again.frames(1_000, 2f)
        assertFalse(again.isGone)
        again.isLarge = false
        again.frames(2_000, 2f)
        assertTrue("small again", again.isGone)
    }

    private val ground = InkGround(PaperColors.WHITE, null, true)
    private val side = 200

    /** What [act] draws on white paper, with the place at tick [middle] of the line of a in the middle; px. */
    private fun picture(scale: Float, middle: Float, act: (Canvas, left: Float, top: Float) -> Unit): Bitmap =
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(PaperColors.WHITE)
            act(Canvas(it), side / 2 - slider().tickX(middle) * scale, side / 2 - 240f * scale)
        }

    private fun isInk(argb: Int) = argb and 0xFF < 0x60

    /** The places at most [radius] px from the middle. */
    private inline fun around(radius: Float, act: (x: Int, y: Int) -> Unit) {
        for (y in 0 until side) for (x in 0 until side) if (hypot(x + .5f - side / 2, y + .5f - side / 2) <= radius) act(x, y)
    }

    @Test
    fun theKnobIsRoundBelowEveryValue() {
        val t = PlotText.read(text, 'a', NativeEngine::plotLetters)!!
        val drawer = PullDrawer(t)
        for (scale in listOf(1.2f, 2.5f, 3.4f)) for (tenth in -30..30 step 5) {
            val at = tenth / 10f
            val look = look()
            look.show(drawer.draw(KnobRest(Exact(t.slider.line.tick.parts * tenth / 10), t.slider.line, 0), withStill = false).name, null)
            look.put(at)
            look.isLarge = true
            look.frames(1_000, scale)
            val picture = picture(scale, at) { canvas, left, top -> look.draw(canvas, ground, scale, left, top, overInk = false) }
            var missing = 0
            around(14f * density - 1.5f) { x, y -> if (!isInk(picture.getPixel(x, y))) missing++ }
            assertEquals("the knob at $at, $scale px per pt", 0, missing)
        }
    }

    @Test
    fun whereTheKnobWasInkOnlyTheLineIsSeenAsSoonAsItIsPulled() {
        val scale = 2f
        val t = PlotText.read(text, 'a', NativeEngine::plotLetters)!!
        val ink = PullDrawer(t).draw(t.start, withStill = false)
        fun page(canvas: Canvas, left: Float, top: Float, withKnob: Boolean) {
            canvas.save()
            canvas.translate(left, top)
            canvas.scale(scale, scale)
            InkPainter().draw(canvas, ink.sliders!!.fixed, ground, true)
            if (withKnob) InkPainter().draw(canvas, ink.name.knob, ground, true)
            canvas.restore()
        }
        val look = look()
        look.isLarge = true
        look.frames(1_000, scale)
        // the first step of a pull, and the pages do not know of it yet
        look.moveTo(2.2f, byHand = .7f)
        look.frames(16, scale)
        val line = picture(scale, 1.5f) { canvas, left, top -> page(canvas, left, top, withKnob = false) }
        val pulled = picture(scale, 1.5f) { canvas, left, top ->
            page(canvas, left, top, withKnob = true)
            look.draw(canvas, ground, scale, left, top, overInk = true)
        }
        val held = side / 2 + .7f * GraphSession.CENTIMETRE * scale
        var different = 0
        around(5f * scale + 1f) { x, y ->
            if (hypot(x + .5f - held, y + .5f - side / 2) > 16f * density + 1f && abs((pulled.getPixel(x, y) and 0xFF) - (line.getPixel(x, y) and 0xFF)) > 40) different++
        }
        assertEquals("nothing but the line", 0, different)

        // once the pages were without it, what is there is somebody else's, and stays to be seen
        picture(scale, 1.5f) { canvas, left, top -> look.draw(canvas, ground, scale, left, top, overInk = false) }
        val after = picture(scale, 1.5f) { canvas, left, top ->
            canvas.drawCircle(side / 2f, side / 2f, 4f, Paint().apply { color = 0xFFCC0000.toInt() })
            look.draw(canvas, ground, scale, left, top, overInk = true)
        }
        assertEquals(0xFFCC0000.toInt(), after.getPixel(side / 2, side / 2))
    }
}
