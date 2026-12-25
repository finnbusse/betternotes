package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnobSpotTest {
    /** A slider from −3 to 3 with its 0 mark at x = 300, and a value of [ticks]. */
    private fun slider(letter: Char, y: Float, ticks: Float = 1f, radius: Float = 5f, isPullable: Boolean = true, hasName: Boolean = true): KnobSpot {
        val left = 300f - 3 * CENTIMETRE
        return KnobSpot(letter, 300f + ticks * CENTIMETRE, y, radius, if (hasName) Rect(left, y - 18.2f, left + 34f, y - 10f) else null, isPullable)
    }

    private val a = slider('a', 200f)
    private val b = slider('b', 244f)
    private fun find(x: Float, y: Float, spots: List<KnobSpot> = listOf(a, b), dpPerPt: Float = 2f, reach: Float = KnobReach.TABLET_DP, fromInk: Boolean = false) =
        KnobReach.find(spots, x, y, dpPerPt, reach, fromInk)

    @Test
    fun aKnobIsReachedWithin22DpOfItsMiddle() {
        assertEquals('a', find(a.x + 10.9f, 200f)?.spot?.letter)
        assertNull(find(a.x + 11.2f, 200f))
        assertEquals('a', find(a.x, 189.1f)?.spot?.letter)
        assertNull(find(a.x, 188.8f))
    }

    @Test
    fun betweenTwoSlidersTheBorderIsInTheMiddleOfTheirLines() {
        val near = slider('b', 216f)
        assertEquals('a', find(a.x, 207.5f, listOf(a, near))?.spot?.letter)
        assertEquals('b', find(a.x, 208.5f, listOf(a, near))?.spot?.letter)
        // also where the knob of the other one is far away, but not its line
        val away = slider('b', 216f, ticks = 3f)
        assertNull(find(a.x, 208.5f, listOf(a, away)))
    }

    @Test
    fun aSliderBesideTakesNothingFromIt() {
        val beside = KnobSpot('b', 600f, 204f, 5f, Rect(580f, 185f, 610f, 194f), isPullable = true)
        assertEquals('a', find(a.x, 206f, listOf(a, beside))?.spot?.letter)
    }

    @Test
    fun theValueIsTappedInItsBoxAnd8DpAboveAndBelow() {
        val box = a.box!!
        val on = find(box.left + 2f, box.top - 3.9f)!!
        assertTrue(on.onValue)
        assertFalse(on.onKnob)
        assertNull(find(box.left + 2f, box.top - 4.1f))
        assertNull(find(box.left - 1f, box.center.y))
    }

    @Test
    fun aKnobBelowItsValueCanStillBePulledThere() {
        val left = slider('a', 200f, ticks = -2.5f)
        val touch = find(left.x, 200f - 10f, listOf(left))!!
        assertTrue(touch.onKnob)
        assertTrue(touch.onValue)
    }

    @Test
    fun aSliderWithoutAKnobHasItsValueAlone() {
        val cut = slider('a', 200f, isPullable = false)
        assertNull(find(cut.x, 200f, listOf(cut)))
        assertFalse(find(cut.box!!.center.x, cut.box!!.center.y, listOf(cut))!!.onKnob)
        assertEquals(cut.box!!.center.x, cut.askX, 0f)
        assertEquals(a.x, a.askX, 0f)
    }

    @Test
    fun aCentimetreBelow16DpIsTooShort() {
        assertNull(find(a.x, 200f, dpPerPt = 15.9f / CENTIMETRE))
        assertEquals('a', find(a.x, 200f, dpPerPt = 16.1f / CENTIMETRE)?.spot?.letter)
        // stretched to twice its length it is long enough
        assertEquals('a', find(a.x, 200f, listOf(slider('a', 200f, radius = 10f)), dpPerPt = 9f / CENTIMETRE)?.spot?.letter)
    }

    @Test
    fun wherePagesMoveSidewaysOnlyTheInkAnd10DpAroundItAreReached() {
        // 5 pt are 10 dp here
        assertEquals('a', find(a.x + 9.9f, 200f, reach = KnobReach.SIDEWAYS_DP, fromInk = true)?.spot?.letter)
        assertNull(find(a.x + 10.1f, 200f, reach = KnobReach.SIDEWAYS_DP, fromInk = true))
    }

    @Test
    fun aWayPullsWhenItGoesTwiceAsFarSideways() {
        assertTrue(KnobReach.pulls(8f, 0f))
        assertTrue(KnobReach.pulls(-8f, 4f))
        assertFalse(KnobReach.pulls(8f, 4.1f))
        assertFalse(KnobReach.pulls(6f, -6f))
        assertFalse(KnobReach.pulls(0f, 8f))
    }

    @Test
    fun theNumbersOfTheEngineAreRead() {
        val none = Float.NaN
        val spots = KnobSpot.read(
            floatArrayOf(
                'a'.code.toFloat(), 1.5f, 10f, 20f, 5f, 28f, 1f, 2f, 3f, 4f, 1f,
                'b'.code.toFloat(), 1.5f, 11f, 21f, 7.5f, 28f, none, none, none, none, 0f,
            ),
        )
        assertEquals(listOf('a', 'b'), spots.map { it.letter })
        assertEquals(Rect(1f, 2f, 3f, 4f), spots[0].box)
        assertNull(spots[1].box)
        assertEquals(1.5f, spots[1].stretch, 0f)
        assertFalse(spots[1].isPullable)
        assertTrue(KnobSpot.read(FloatArray(0)).isEmpty())
    }
}
