package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** From the keyboard to the ink, or away and back again. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlotCommitTest {
    private val page = TestPlotCanvas()
    private val pill = MeasurePillState()
    private val guests = PageGuests({ false }, { page.redraws++ })
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val discarded = ArrayList<OpenGraph>()
    private var refused = 0
    private val engine = CountingOutlines()
    private val builder = GraphBuilder(scope, guests, pill, discarded::add, { refused++ }) { g ->
        PlotGuest(g.session, g.canvas, pill, g.grid, g.drawn, g.exact, AtOnce, AtOnce, engine)
    }

    @Before
    fun setUp() = warmUpNativeGraphics()

    @After
    fun tearDown() = scope.cancel()

    private fun start(typed: String): GraphSession {
        val session = testSession()
        builder.start(session, page, PLAIN)
        session.press(typed)
        Snapshot.sendApplyNotifications()
        page.frames(guests)
        return session
    }

    @Test
    fun whatIsTypedIsSeenWithoutAnybodyAsking() {
        val session = start("x² − 3 x")
        assertTrue(engine.curves().last().endsWith("solid x^(2)-3x"))
        session.press("+ x")
        Snapshot.sendApplyNotifications()
        page.frames(guests)
        assertTrue(engine.curves().last().endsWith("solid x^(2)-3x+x"))
        assertSame(session, builder.session)
    }

    @Test
    fun insertedItIsInkAndNothingCanBringItBack() {
        val session = start("x² − 3 x")
        assertTrue(builder.insert())
        assertEquals(PlotSheet.of(session)!!.inkText(), page.inserted)
        assertNull("the keyboard goes", builder.session)
        assertNotNull("the page comes back when somebody has leafed on", page.wentTo)
        page.shows = true
        page.frames(guests)
        assertTrue("and so does the preview", guests.isEmpty)
        assertTrue(discarded.isEmpty())
        assertFalse("there is nothing", builder.insert())
    }

    @Test
    fun whatCannotBeInsertedStays() {
        val session = start("x² −")
        assertFalse("unfinished", builder.insert())
        session.press("3")
        page.refuses = true
        assertEquals("that has its place in the keyboard", 0, refused)
        assertFalse("the page refuses", builder.insert())
        assertEquals("and that is said", 1, refused)
        assertSame(session, builder.session)
        assertEquals(session, builder.guest!!.session)
    }

    @Test
    fun whatWasThrownAwayComesBackAsItWas() {
        val session = start("x² − 3 x")
        val before = PlotSheet.of(session)
        builder.cancel()
        assertNull(builder.session)
        page.frames(guests)
        assertTrue(guests.isEmpty)
        builder.bringBack(discarded.single())
        assertSame(session, builder.session)
        assertEquals(before, PlotSheet.of(session))
        page.frames(guests)
        assertEquals(1, listOfNotNull(guests.find(PlotGuest::class.java)).size)
        // three signs are typed again at once
        builder.cancel()
        start("x + 1")
        builder.cancel()
        assertEquals("nothing is said about them", 2, discarded.size)
        // and what had been said before is still true
        builder.bringBack(discarded[0])
        assertSame(session, builder.session)
    }

    @Test
    fun itGoesWithItsPage() {
        val session = start("x² − 3 x")
        guests.onPageGone("other")
        assertFalse(guests.isEmpty)
        assertEquals(true to false, builder.holds("page") to builder.holds("other"))
        guests.onPageGone("page")
        assertTrue(guests.isEmpty)
        assertNull(builder.session)
        assertFalse(builder.holds("page"))
        page.frames(guests)
        assertFalse(page.frameAsked)
        // it comes back when that does, and only once
        assertNull(builder.takeLost { false })
        assertSame(session, builder.takeLost { it == "page" }?.session)
        assertNull(builder.takeLost { true })
    }

    @Test
    fun aSecondOneTakesThePlaceOfTheFirst() {
        val first = start("x² − 3 x")
        val second = start("x")
        assertSame(second, builder.session)
        assertSame(first, discarded.single().session)
        page.frames(guests)
        assertSame(second, guests.find(PlotGuest::class.java)!!.session)
        second.press("+ 1 2 3")
        builder.bringBack(discarded.single())
        assertSame("it takes its place back", first, builder.session)
        assertSame("and the other one can come back as well", second, discarded.last().session)
        page.frames(guests)
        builder.dispose()
        assertTrue(guests.isEmpty)
    }
}
