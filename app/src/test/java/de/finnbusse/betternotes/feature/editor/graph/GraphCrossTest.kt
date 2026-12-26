package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Where a cross goes when its curve becomes another one, and the words of the ink that bring it back. */
@RunWith(AndroidJUnit4::class)
class GraphCrossTest {
    private val f = GraphLine.Function('f', BLACK)
    private val g = GraphLine.Function('g', BLUE)

    private fun question(term: String, vararg others: String) = PlacesQuestion(term, others.toList(), -5.0, 5.0, 1024, 2, 2, false)
    private fun GraphCross.on(term: String, vararg others: String) = question(term, *others).let { on(PlotOutlines.Native.places(it), it, if (others.isEmpty()) -1 else 0) }

    private fun cross(kind: PlaceKind?, x: Double, number: Int = 0, on: String, other: GraphLine.Function? = null) =
        GraphCross("id", f, x, PlaceText.of(x), kind, other, number, on)

    @Test
    fun onAnOrdinaryPointItKeepsItsX() {
        val cross = cross(null, 1.5, on = "x^(2)")
        assertSame(cross, cross.on("x^(3)"))
    }

    @Test
    fun onAPlaceItGoesWithIt() {
        val low = cross(PlaceKind.LOW, 1.0, on = "b=2|x^(2)-b*x").on("b=3|x^(2)-b*x")
        assertEquals(1.5, low.x, 1e-9)
        assertEquals("1.5", low.place)
        // of two zeros that come nearer and swap their number the one stays that was near
        val right = cross(PlaceKind.ZERO, 2.0, number = 1, on = "a=4|x^(2)-a")
        assertEquals(1, right.on("a=1|x^(2)-a").number)
        assertEquals(1.0, right.on("a=1|x^(2)-a").x, 1e-9)
    }

    @Test
    fun itGoesWithItsPlaceAndComesBack() {
        val zero = cross(PlaceKind.ZERO, 2.0, number = 1, on = "a=4|x^(2)-a")
        val gone = zero.on("a=-1|x^(2)-a")
        assertFalse(gone.isThere)
        assertSame("nothing happens while it is away", gone, gone.on("a=-2|x^(2)-a"))
        val back = gone.on("a=1|x^(2)-a")
        assertTrue(back.isThere)
        assertEquals("the second zero again", 1.0, back.x, 1e-9)
        assertTrue(zero.isLike(gone) && zero.isLike(back))
    }

    @Test
    fun withAnotherFormulaItIsOnTheSamePlaceCountedFromTheLeft() {
        val second = cross(PlaceKind.ZERO, 0.0, number = 1, on = "x^(3)-x").on("x^(2)-4")
        assertEquals(2.0, second.x, 1e-9)
        assertFalse(cross(PlaceKind.ZERO, 1.0, number = 2, on = "x^(3)-x").on("x^(2)-4").isThere)
    }

    @Test
    fun aCrossingNeedsTheOtherCurve() {
        val cross = cross(PlaceKind.CROSSING, 2.0, number = 1, on = "x^(2)\nx+2", other = g)
        assertEquals(3.0, cross.on("x^(2)", "x+6").x, 1e-9)
        assertFalse(cross.on("x^(2)", "x-6").isThere)
        assertFalse("another place is another cross", cross.isLike(cross.copy(number = 0)))
    }

    // ------------------------------------------------------------------------------- words

    @Test
    fun wordsOfTheInkAreReadAsTheyWereWritten() {
        val all = listOf(
            KeptWord.Cross(PlaceKind.HIGH, 0, 0), KeptWord.Cross(PlaceKind.CROSSING, 2, 0, other = 1), KeptWord.Cross(PlaceKind.ZERO, 1, 1, isOnDerivative = true),
            KeptWord.Tangent("1.5", 0), KeptWord.Gap(-5.4, 0.0, 2),
        )
        val text = KeptWords.write(all)
        assertEquals("h1@0 s3@0.1 n2@1' T1.5@0 g-5.4,0@2", text)
        assertEquals(all, KeptWords.read(text))
        assertEquals("what it does not know is left alone", listOf(KeptWord.Cross(PlaceKind.LOW, 0, 0)), KeptWords.read("q7 t1@0 h@ s1@0 hx@0"))
        assertTrue("the engine keeps no more", KeptWords.write(List(60) { KeptWord.Cross(PlaceKind.ZERO, it, 0) }).length <= 160)
    }
}
