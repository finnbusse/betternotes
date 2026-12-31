package de.finnbusse.betternotes.feature.welcome

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.news.FilmStrips
import de.finnbusse.betternotes.feature.welcome.ink.InkWell
import de.finnbusse.betternotes.feature.welcome.lander.Fountain
import de.finnbusse.betternotes.feature.welcome.lander.LanderPlay
import de.finnbusse.betternotes.feature.welcome.lander.Things
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The opening of the welcome: where its things lie, and that it comes to rest. */
@RunWith(RobolectricTestRunner::class)
class LanderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val ink = InkWell().apply {
        fit(1280f, 800f, 150f)
        rise(.43f)
    }
    private val fountain = Fountain(ink, Things.all)
    private val play = LanderPlay(ink, fountain).also { ink.guest = it }

    @Before
    fun begin() = warmUpNativeGraphics()

    @Test
    fun inAnotherLightTheThingsLieWhereTheyLay() {
        fountain.prepare(context, FilmStrips.light, 1f, 12)
        fountain.spread(-.9f, .1f)
        play.showStill()
        val before = lying()
        assertTrue("they lie all over the room: ${before.size}", before.size > 60)
        fountain.prepare(context, FilmStrips.dark, 1f, 12)
        assertEquals("what is only painted changes nothing yet", before, lying())
        fountain.spread(-.9f, .1f)
        assertEquals(before, lying())
    }

    @Test
    fun inAWindowOfAnotherSizeEachThingGoesToItsNewPlace() {
        fountain.prepare(context, FilmStrips.light, 1f, 12)
        fountain.spread(-.9f, .1f)
        play.showStill()
        ink.fit(800f, 1280f, 150f)
        fountain.prepare(context, FilmStrips.light, .9f, 12)
        fountain.spread(-1.4f, .2f)
        pass(8f)
        val after = lying()
        play.showStill()
        val places = lying()
        val apart = (places - after) + (after - places)
        assertTrue("each is at its place, but for ${apart.size}", apart.size < places.size / 20)
        assertTrue("they lie all over the room: ${after.size}", after.size > 60)
    }

    @Test
    fun whoPutsTheTabletAsideFindsItAtRest() {
        assertTrue("it waits a while", pass(20f))
        assertFalse("nobody has pulled", pass(100f))
        play.touched()
        assertTrue("somebody is there again", pass(20f))
        ink.showFree()
        play.begin()
        assertTrue("the last line goes through its words", pass(25f))
        assertFalse("nobody goes on", pass(100f))
        play.touched()
        assertTrue(pass(5f))
    }

    /** True when it still moves after [seconds]. */
    private fun pass(seconds: Float): Boolean {
        var moves = true
        repeat((seconds * 60).toInt()) { moves = ink.advance(1 / 60f) }
        return moves
    }

    /** Where a finger would take one of the things. */
    private fun lying(): Set<Pair<Int, Int>> = buildSet {
        for (x in -32..32) for (y in -32..32) if (fountain.down(x * .05f, y * .05f)) {
            fountain.up()
            add(x to y)
        }
    }
}
