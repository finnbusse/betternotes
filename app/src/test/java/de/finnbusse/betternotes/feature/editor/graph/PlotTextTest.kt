package de.finnbusse.betternotes.feature.editor.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlotTextTest {
    /** Every letter but x that stands alone. */
    private val letters = { term: String -> term.filter { it in "abcdkmnpqrst" }.toSortedSet().joinToString("") }

    private val text = """
        origin 200 300
        ticks 28.3465 28.3465
        units 1 1
        area 100 150 320 420
        let a 1.5
        let b -2
        axes ff1f1f1f 1.4
        graph ff1b4fd8 1.9 solid a*x^(2)+b
        gap 1 2
        graph ffc62828 1.9 solid sqrt(x)
        gap 0 1
        derivative ff1b4fd8 1.4 dashed a*x^(2)+b
        tangent ff2e7d32 1.4 dashed 1; b*x
        mark ff1b4fd8 2 1; a*x^(2)+b
        name ff1b4fd8 f a*x^(2)+b
        name ffc62828 g sqrt(x)
        slider ff1f1f1f 1.4 a -3 3 1 420 200
        gap -2 -1.5
        without a tick 2
        without a number -3
        slider ff1f1f1f 1.4 b -3 3 1 420 244
        without b name
        without x 3
        without y
        keep 1 a*x^(2)+b
    """.trimIndent() + "\n"

    private fun read(letter: Char = 'a') = PlotText.read(text, letter, letters)!!
    private fun String.has(line: String) = lines().contains(line)

    @Test
    fun aDescriptionIsHandedBackLetterByLetterWhenNothingWasPulled() {
        // the values a slider line is written with are those it was read with
        assertEquals(text.replace(" 420 200\n", " 420.0 200.0\n"), read().run { whole(start) })
    }

    @Test
    fun aNewValueChangesTheLetterAndNothingElse() {
        val t = read()
        val was = t.whole(t.start).lines()
        val now = t.whole(t.start.copy(value = Exact.of(0.7))).lines()
        assertEquals(listOf("let a 1.5" to "let a 0.7"), was.zip(now).filter { (a, b) -> a != b })
    }

    @Test
    fun aLineWhoseNumbersMovedOnKeepsItsPlaceAndWhatWasRubbedOut() {
        val t = read()
        val now = t.whole(KnobRest(Exact.of(4), SliderLine(-1, 5), -2))
        assertTrue(now.has("let a 4"))
        // two ticks to the left, 56.693 pt
        assertTrue(now.lines().single { it.startsWith("slider ff1f1f1f 1.4 a -1 5 1 363.30") }.endsWith(" 200.0"))
        assertTrue(now.has("gap 0.0 0.5"))
        assertTrue(now.has("without a tick 4"))
        assertTrue(now.has("without a number -1"))
        // the gap of a curve is one of the curve
        assertTrue(now.has("gap 1 2"))
        assertTrue(now.has("without x 3"))
    }

    @Test
    fun whatStandsHasNoCurveOfTheLetterButGivesWayToIt() {
        val t = read()
        val still = t.still(t.start)
        assertTrue(still.has("axes ff1f1f1f 1.4"))
        assertTrue(still.has("graph ffc62828 1.9 solid sqrt(x)"))
        assertTrue(still.has("gap 0 1"))
        assertTrue(still.has("tangent ff2e7d32 1.4 dashed 1; b*x"))
        assertTrue(still.has("avoid 1.9 a*x^(2)+b"))
        assertTrue(still.has("avoid-derivative 1.4 a*x^(2)+b"))
        assertTrue(still.has("avoid-mark 1; a*x^(2)+b"))
        assertTrue(still.has("name ffc62828 g sqrt(x)"))
        assertTrue(still.has("without y"))
        assertFalse(still.lines().any { it.startsWith("slider") || it.startsWith("keep") || it.startsWith("name ff1b4fd8") || it.startsWith("gap 1 ") || it.startsWith("without a") })
    }

    @Test
    fun whatMovesHasTheCurvesOfTheLetterAndNoAxes() {
        val t = read()
        val moving = t.moving(t.start.copy(value = Exact.of(-1)))!!
        assertTrue(moving.has("let a -1"))
        assertTrue(moving.has("graph ff1b4fd8 1.9 solid a*x^(2)+b"))
        assertTrue(moving.has("gap 1 2"))
        assertTrue(moving.has("derivative ff1b4fd8 1.4 dashed a*x^(2)+b"))
        assertTrue(moving.has("mark ff1b4fd8 2 1; a*x^(2)+b"))
        assertTrue(moving.has("name ff1b4fd8 f a*x^(2)+b"))
        assertFalse(moving.lines().any { it.startsWith("axes") || it.contains("sqrt") || it.startsWith("tangent") || it.startsWith("slider") || it == "gap 0 1" })
    }

    @Test
    fun aLetterNoCurveHasMovesNone() {
        val t = PlotText.read(text.replace("a*x", "x"), 'a', letters)!!
        assertNull(t.moving(t.start))
    }

    @Test
    fun allSlidersAreDrawnWithoutTheKnobThatIsHeld() {
        val t = read()
        val sliders = t.sliders(t.start)
        assertEquals(2, sliders.lines().count { it.startsWith("slider ") })
        assertTrue(sliders.has("without a ring"))
        assertTrue(sliders.has("without a name"))
        assertTrue(sliders.has("without b name"))
        assertFalse(sliders.has("without b ring"))
        assertEquals(listOf('b'), t.others.map { it.letter })
    }

    @Test
    fun aLetterThatIsAnExponentGoesInWholeNumbers() {
        assertFalse(read().isWhole)
        val power = "origin 0 0\nticks 28 28\nunits 1 1\narea 0 0 9 9\nlet n 2\naxes ff000000 1\ngraph ff000000 1 solid x^(n)\nslider ff000000 1 n 0 6 1 100 100\n"
        assertTrue(PlotText.read(power, 'n', letters)!!.isWhole)
    }

    @Test
    fun aStretchedSliderIsReadAndWrittenWithItsStretch() {
        val line = "slider ff1f1f1f 1.4 a -3 3 0.5 420.0 200.0 1.5 2.0"
        val s = SliderInk.read(line)!!
        assertEquals(line, s.words())
        assertEquals(1.5f * GraphSession.CENTIMETRE, s.tickPt, 1e-3f)
        assertEquals(420f + 2 * s.tickPt, s.tickX(2f), 1e-3f)
    }

    @Test
    fun aSliderThatIsNotThereAndLinesNobodyKnowsAreNoSlider() {
        assertNull(PlotText.read(text, 'c', letters))
        assertNull(SliderInk.read("slider ff1f1f1f 1.4 a -3 3"))
        assertNull(SliderInk.read("slider rot 1.4 a -3 3 1 420 200"))
        assertNotNull(SliderInk.read("slider ff1f1f1f 1.4 a -3 3 1 420 200"))
    }

    @Test
    fun theDecimalSignIsThatOfTheGraph() {
        assertEquals(',', read().decimal)
        assertEquals('.', PlotText.read("decimal .\n$text", 'a', letters)!!.decimal)
    }
}
