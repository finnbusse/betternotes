package de.finnbusse.betternotes.feature.editor.canvas

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of a selection that is pulled to somewhere else, without a canvas. */
class SelectionTravelTest {
    @Test
    fun whatHasRoomLiesInsideAndTheRestCoversThePage() {
        fun at(lo: Float, hi: Float) = lo + SelectionLanding.into(lo, hi, 0f, 595f) to hi + SelectionLanding.into(lo, hi, 0f, 595f)
        assertEquals("it lies there already", 100f to 200f, at(100f, 200f))
        assertEquals(0f to 100f, at(-40f, 60f))
        assertEquals(495f to 595f, at(560f, 660f))
        assertEquals("beyond the page", 0f to 100f, at(-900f, -800f))
        assertEquals("as wide as the page", 0f to 595f, at(-30f, 565f))
        assertEquals("wider, and over all of it", -50f to 650f, at(-50f, 650f))
        assertEquals("wider, and beside it", 0f to 700f, at(40f, 740f))
        assertEquals(-105f to 595f, at(-300f, 400f))
    }

    private val edge = EdgeScroll(density = 2f)
    private fun hold(at: Float, seconds: Float, step: Float = 1f / 120f): Float {
        edge.move(at)
        var speed = 0f
        var t = 0f
        while (t < seconds) {
            speed = edge.speed(100f, 1900f, step)
            t += step
        }
        return speed
    }

    @Test
    fun thePagesWaitAndThenBeginSoftly() {
        edge.begin(1000f)
        assertEquals("not at an edge", 0f, hold(1700f, 1f), 0f)
        assertEquals("only passing by", 0f, hold(1900f, 0.24f), 0f)
        val soon = hold(1900f, 0.1f)
        val then = hold(1900f, 0.5f)
        assertTrue("$soon and then $then", soon > 0f && soon < then / 2)
        assertEquals("900 dp/s at the edge", 1800f, then, 1f)
        assertEquals("and beyond", 1800f, hold(2400f, 0.1f), 1f)
        assertEquals("slower farther from it", 450f, hold(1852f, 0.1f), 1f)
        assertEquals("the other way", 0f, hold(1000f, 0.1f), 0f)
        assertEquals("it waits again", 0f, hold(100f, 0.2f), 0f)
        assertEquals(-1800f, hold(100f, 0.6f), 1f)
    }

    /** It was taken hold of there, or came in there from the other half. */
    @Test
    fun whoOnlyComesFromAnEdgeDoesNotMeanIt() {
        edge.begin(1890f)
        assertEquals(0f, hold(1890f, 1f), 0f)
        assertEquals("further in", 0f, hold(1860f, 1f), 0f)
        assertTrue("and back towards the edge", hold(1885f, 1f) > 0f)
        edge.begin(110f)
        assertEquals(0f, hold(110f, 1f), 0f)
        assertTrue(hold(90f, 1f) < 0f)
    }

    @Test
    fun aViewThatHasNoRoomStands() {
        edge.begin(200f)
        edge.move(280f)
        assertEquals(0f, edge.depth(0f, 280f), 0f)
    }

    @Test
    fun aGlideEndsWhereItLiesAndGoesOnInOtherHands() {
        val glide = Glide()
        val out = FloatArray(6)
        glide.begin(floatArrayOf(1.5f, 0f, 0f, 1.5f, 40f, -20f), 2f, moves = true)
        assertTrue(glide.isRunning)
        assertArrayEquals("it begins where it was let go", floatArrayOf(1.5f, 0f, 0f, 1.5f, 40f, -20f), glide.at(out), 1e-4f)
        repeat(8) { glide.step(1f / 120f) }
        val other = Glide().apply { follow(glide) }
        var frames = 0
        while (glide.isRunning && frames++ < 400) {
            glide.step(1f / 120f)
            other.step(1f / 120f)
            assertArrayEquals(glide.at(FloatArray(6)), other.at(out), 0f)
        }
        assertFalse(glide.isRunning)
        assertArrayEquals(Affine.identity(), glide.at(out), 0f)
        glide.begin(floatArrayOf(1f, 0f, 0f, 1f, 40f, 0f), 2f, moves = false)
        assertFalse("without motion it is there at once", glide.isRunning)
    }
}
