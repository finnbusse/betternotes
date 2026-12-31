package de.finnbusse.betternotes.feature.welcome

import de.finnbusse.betternotes.feature.welcome.ink.InkGuest
import de.finnbusse.betternotes.feature.welcome.ink.InkWell
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the ink of the welcome does, without a picture of it. */
class InkWellTest {
    private val ink = InkWell().apply {
        fit(1707f, 971f, TEAR)
        rise(.43f)
    }

    private fun pass(seconds: Float) = repeat((seconds * 60).toInt()) { ink.advance(1 / 60f) }

    @Test
    fun risesAndStaysThere() {
        pass(3f)
        assertEquals(.43f, ink.height, .01f)
        assertEquals(ink.halfHigh - .43f, ink.surface(0f), .01f)
        assertTrue("it is lower at the sides", ink.surface(1.5f) > ink.surface(0f) + .2f)
    }

    @Test
    fun aDropTearsOffWhenItIsPulledFarEnough() {
        pass(3f)
        val steps = ArrayList<Float>()
        var torn = 0
        ink.onStretch = { steps += it }
        ink.onTear = { torn++ }
        ink.place(0f, -.2f, .19f)
        val y = ink.surface(0f)
        assertTrue(ink.down(0f, y))
        for (i in 1..20) {
            ink.move(0f, y - i * .03f)
            pass(.05f)
        }
        ink.up()
        assertEquals(InkWell.Drop.FREE, ink.drop)
        assertEquals(1, torn)
        assertTrue("one feels it getting longer", steps.size >= 4 && steps == steps.sorted())
        pass(6f)
        assertEquals(-.2f, ink.dropY, .02f)
        assertEquals(.19f, ink.dropRadius, .01f)
    }

    @Test
    fun aShortPullFallsBackAndMayBeTriedAgain() {
        pass(3f)
        ink.onTear = { error("it must not tear") }
        val y = ink.surface(0f)
        ink.down(0f, y)
        ink.move(0f, y - .12f)
        pass(.3f)
        assertEquals(InkWell.Drop.PULLED, ink.drop)
        ink.up()
        pass(2f)
        assertEquals(InkWell.Drop.NONE, ink.drop)
        assertTrue(ink.down(.1f, y))
    }

    @Test
    fun aFingerFarFromTheInkTakesNothing() {
        pass(3f)
        assertFalse(ink.down(0f, -.5f))
        assertEquals(InkWell.Drop.NONE, ink.drop)
    }

    @Test
    fun theFreeDropCanBeTakenAndGoesBack() {
        ink.place(0f, -.2f, .19f)
        ink.showFree()
        assertFalse(ink.take(1f, .2f))
        assertTrue(ink.take(.05f, -.2f))
        ink.move(.8f, -.5f)
        pass(1f)
        assertEquals(.75f, ink.dropX, .02f)
        ink.up()
        pass(4f)
        assertEquals(0f, ink.dropX, .02f)
    }

    @Test
    fun inkThatSinksUncoversTheDrop() {
        ink.place(0f, -.2f, .19f)
        ink.snapTo(2.6f)
        ink.showFree()
        ink.rise(.43f)
        pass(4f)
        assertEquals(InkWell.Drop.FREE, ink.drop)
        ink.rise(2.6f)
        pass(2f)
        assertEquals("ink that rises takes it", InkWell.Drop.NONE, ink.drop)
    }

    @Test
    fun withoutAnimationsTheDropIsGoneWhenItIsTaken() {
        ink.place(0f, -.2f, .19f)
        ink.showFree()
        ink.takeDrop()
        ink.settle()
        assertEquals(InkWell.Drop.NONE, ink.drop)
    }

    @Test
    fun coversTheWindowUpToItsCornersWhenItFloods() {
        for ((w, h) in listOf(1707f to 971f, 384f to 830f, 915f to 412f, 800f to 1280f)) {
            val ink = InkWell().apply { fit(w, h, TEAR) }
            val full = InkWell::class.java.getDeclaredMethod("getFull").apply { isAccessible = true }.invoke(ink) as Float
            ink.snapTo(full)
            assertTrue("$w x $h", ink.surface(ink.halfWide) <= -ink.halfHigh)
        }
    }

    @Test
    fun restsWhenNothingHappens() {
        ink.isAlive = false
        var frames = 0
        while (ink.advance(1 / 60f) && frames < 60 * 30) frames++
        assertTrue("still moves after ${frames / 60} s", frames < 60 * 12)
        ink.rise(.6f)
        assertTrue(ink.advance(1 / 60f))
    }

    @Test
    fun aNewSizeOfTheWindowKeepsWhatIsThere() {
        ink.place(0f, -.2f, .19f)
        ink.showFree()
        ink.fit(971f, 1707f, TEAR)
        assertEquals(InkWell.Drop.FREE, ink.drop)
        assertTrue(ink.halfHigh > 1.7f && abs(ink.halfWide - 1f) < 1e-3f)
    }

    @Test
    fun withoutAnimationsEverythingIsAtItsEnd() {
        var settled = 0
        ink.guest = object : InkGuest {
            override fun advance(dt: Float) = false
            override fun settle() {
                settled++
            }
        }
        ink.rise(.7f)
        ink.settle()
        assertEquals(.7f, ink.height, 0f)
        assertEquals(1, settled)
        assertEquals(0f, ink.swell, 0f)
    }

    @Test
    fun withoutAnimationsItRestsAfterOnePicture() = runBlocking<Unit> {
        ink.place(0f, -.2f, .19f)
        ink.showFree()
        ink.settle()
        assertNull("nobody has to draw", withTimeoutOrNull(50) { ink.sleep() })
        ink.rise(.7f)
        assertNotNull("something is new", withTimeoutOrNull(1_000) { ink.sleep() })
    }

    private companion object {
        const val TEAR = 150f
    }
}
