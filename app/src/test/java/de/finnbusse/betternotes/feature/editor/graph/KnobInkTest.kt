package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.feature.editor.canvas.trace
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a pull makes of the ink on the page. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class KnobInkTest : KnobPage() {
    private fun lift() {
        frame(150)
        h.lift()
        rest()
    }

    private fun slider(letter: Char) = text().lines().single { it.startsWith("slider") && it.split(' ')[3] == letter.toString() }.split(' ').subList(4, 7)

    @Test
    fun undoAndRedoGiveTheSamePages() {
        open()
        fun file(name: String) = File(app.context.cacheDir, name).apply { writeBytes(bytes()) }.path
        val before = file("before")
        take(ticks = -1.2f)
        lift()
        val after = file("after")
        assertFalse(NativeEngine.pageFilesAlike(before, after))
        undo()
        assertTrue("undone", NativeEngine.pageFilesAlike(before, file("undone")))
        redo()
        assertTrue("done again", NativeEngine.pageFilesAlike(after, file("again")))
    }

    @Test
    fun crossesGoWithTheirPlacesAndComeBackWithThem() {
        // f(x) = a·x² − 2 with a cross on its low point and one where it meets g(x) = b·x
        val crosses = "mark ff1b4fd8 1.1 0; a*x^(2)-2\nmark ff1b4fd8 1.1 -1.535183758488; a*x^(2)-2\n"
        open(spec = spec().replace("name ff1b4fd8", crosses + "name ff1b4fd8"))
        fun marks() = text().lines().filter { it.startsWith("mark") }.map { it.split(' ')[3].removeSuffix(";").toDouble() }
        val before = marks()
        assertEquals(2, before.size)
        take(ticks = -3.5f)
        lift()
        assertEquals("a is negative", -2f, value(), 0.01f)
        assertEquals("nothing is low, and the curves do not meet", emptyList<Double>(), marks())
        assertTrue(text(), "keep t1@0 s1/2@0.1" in text())
        take(ticks = 3.5f)
        lift()
        assertEquals(1.5f, value(), 0.01f)
        assertEquals(before.size, marks().size)
        for (i in before.indices) assertEquals(before[i], marks()[i], 1e-3)
        assertFalse("keep" in text())
    }

    @Test
    fun beyondItsEndTheLineGrowsWhereThereIsRoom() {
        open()
        take(ticks = 2.3f)
        lift()
        assertEquals(listOf("-3", "4", "1"), slider('a'))
        assertEquals(3.8f, value(), 0.11f)
        assertEquals("the other one is as it was", listOf("-3", "3", "1"), slider('b'))
        undo()
        assertEquals(listOf("-3", "3", "1"), slider('a'))
        // and it is as short as it was when the knob comes back
        take(ticks = 2.3f)
        pull(-2.3f * tick)
        lift()
        assertEquals(listOf("-3", "3", "1"), slider('a'))
        assertEquals(1.5f, value(), 1e-6f)
    }

    @Test
    fun whereSomethingIsWrittenTheNumbersMoveOn() {
        open()
        // a word where the line would grow to the right
        h.stroke(trace(515f, 230f, 530f, 250f, 540f, 230f, 552f, 250f))
        rest()
        frame(1000)
        take(ticks = 2.5f)
        frame(1700)
        assertTrue(knobs.isPulled)
        lift()
        val (from, to) = slider('a').map { it.toInt() }
        assertEquals("as long as it was", 6, to - from)
        assertTrue("$from to $to", to in 5..6)
        assertEquals("it stands at the end", to.toFloat(), value(), 0f)
        val k = knob()
        assertEquals("which has not moved", 420f + 3 * GraphSession.CENTIMETRE, k.x, 0.05f)
        undo()
        assertEquals(1.5f, value(), 0f)
        assertEquals(listOf("-3", "3", "1"), slider('a'))
    }

    @Test
    fun withoutACurveTheRestStaysAndOneCanLetGoThere() {
        open(spec = spec().replace("a*x^(2)-2", "sqrt(a)*x-2"))
        fun blue() = h.countPixels(h.renderScreen(), 105f, 195f, 310f, 395f) { Color.blue(it) > 170 && Color.red(it) < 90 }
        assertTrue(blue() > 1_000)
        take(ticks = -2.5f)
        assertEquals(0, blue())
        lift()
        assertEquals(-1f, value(), 0f)
        assertEquals("on the page as well", 0, blue())
        assertTrue("sqrt(a)*x-2" in text())
        frame(1000)
        take(ticks = 2f)
        assertTrue("it is back", blue() > 1_000)
        lift()
        assertEquals(1f, value(), 0f)
    }

    @Test
    fun whatWasRubbedOutOfACurveStaysAwayInThePullAndAfterIt() {
        open(spec = spec().replace("a*x^(2)-2\n", "a*x^(2)-2\ngap -0.8 0.6\n").replace("name ff1b4fd8 f a*x^(2)-2\n", ""))
        // at the lowest point of the curve, and beside it
        fun blue(left: Float, right: Float) = h.countPixels(h.renderScreen(), left, 340f, right, 362f) { Color.blue(it) > 170 && Color.red(it) < 90 }
        assertEquals(0, blue(192f, 208f))
        take(ticks = -1f)
        assertEquals(0, blue(192f, 208f))
        assertTrue("the rest is there", blue(160f, 175f) > 20)
        lift()
        assertEquals(0, blue(192f, 208f))
        assertTrue("gap " in text())
    }

    @Test
    fun inAnExponentThereAreOnlyWholeNumbers() {
        open(spec = spec(a = "2").replace("a*x^(2)-2", "x^(a)-2").replace("a -3 3 1", "a 0 6 1"))
        take(ticks = 1.2f)
        lift()
        assertEquals(3f, value(), 0f)
        take(ticks = 9f)
        lift()
        assertEquals("six is the most", 6f, value(), 0f)
        assertEquals(listOf("0", "6", "1"), slider('a'))
    }

    @Test
    fun aKnobThatWasRubbedOutCannotBePulledAndItsValueCanBeTyped() {
        open()
        val k = knob()
        // what lies on top there is its ring
        val ring = NativeEngine.elementHit(h.handle, k.x, k.y, 1f, NativeEngine.KIND_STROKE)
        val d = FloatArray(4)
        assertTrue(NativeEngine.elementRemove(h.handle, ring, d))
        h.controller.applied(h.slot(), d, 1)
        rest()
        frame(1000)
        val left = knobs.spotsOf(h.slot()).single { it.letter == 'a' }
        assertFalse(left.isPullable)
        touch(k.x, k.y)
        assertFalse("there is nothing to hold", knobs.isPulled)
        h.lift()
        frame(1000)
        var typed = 0
        knobs.onType = { typed++ }
        val b = left.box!!
        h.press(h.sx((b.left + b.right) / 2), h.sy((b.top + b.bottom) / 2))
        frame(48)
        h.lift()
        frame(400)
        assertEquals(1, typed)
    }

    @Test
    fun onDarkPaperAGraphIsAsBrightInTheHandAsOnThePage() {
        open(paper = PaperColors.INK)
        fun bright() = h.countPixels(h.renderScreen(), 105f, 195f, 310f, 395f) { Color.red(it) > 120 && Color.green(it) > 120 && Color.blue(it) > 120 }
        val ink = bright()
        assertTrue("axes $ink", ink > 2_000)
        take(ticks = -1f)
        assertEquals(ink.toFloat(), bright().toFloat(), ink * 0.1f)
        lift()
        assertEquals(ink.toFloat(), bright().toFloat(), ink * 0.1f)
    }
}
