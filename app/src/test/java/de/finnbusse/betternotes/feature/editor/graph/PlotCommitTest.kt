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

/** From the card to the ink, or away and back again. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlotCommitTest {
    private val page = TestPlotCanvas()
    private val pill = MeasurePillState()
    private val guests = PageGuests({ false }, { page.redraws++ })
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var discarded = 0
    private var refused = 0
    private val engine = CountingOutlines()
    private val builder = GraphBuilder(scope, guests, pill, { discarded++ }, { refused++ }) { session, canvas, grid, drawn, exact ->
        PlotGuest(session, canvas, pill, grid, drawn, exact, AtOnce, AtOnce, engine)
    }

    @Before
    fun setUp() = warmUpNativeGraphics()

    @After
    fun tearDown() = scope.cancel()

    private fun start(typed: String): GraphSession {
        val session = testSession()
        builder.start(session, page, PlotGrid.PLAIN)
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
        assertNull("the card goes", builder.session)
        assertNotNull("the page comes back when somebody has leafed on", page.wentTo)
        page.shows = true
        page.frames(guests)
        assertTrue("and so does the preview", guests.isEmpty)
        assertFalse(builder.canBringBack)
        assertEquals(0, discarded)
        assertFalse("there is nothing", builder.insert())
    }

    @Test
    fun whatCannotBeInsertedStays() {
        val session = start("x² −")
        assertFalse("unfinished", builder.insert())
        session.press("3")
        page.refuses = true
        assertEquals("that has its place in the card", 0, refused)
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
        assertEquals(1, discarded)
        assertTrue(builder.bringBack())
        assertSame(session, builder.session)
        assertEquals(before, PlotSheet.of(session))
        page.frames(guests)
        assertEquals(1, listOfNotNull(guests.find(PlotGuest::class.java)).size)
        assertFalse(builder.bringBack())
        // three signs are typed again at once
        builder.cancel()
        start("x + 1")
        builder.cancel()
        assertEquals("nothing is said about them", 2, discarded)
        assertFalse(builder.canBringBack)
    }

    @Test
    fun itGoesWithItsPage() {
        start("x² − 3 x")
        guests.onPageGone("other")
        assertFalse(guests.isEmpty)
        assertEquals(true to false, builder.holds("page") to builder.holds("other"))
        guests.onPageGone("page")
        assertTrue(guests.isEmpty)
        assertNull(builder.session)
        assertFalse(builder.canBringBack)
        assertFalse(builder.holds("page"))
        page.frames(guests)
        assertFalse(page.frameAsked)
    }

    @Test
    fun aSecondOneTakesThePlaceOfTheFirst() {
        val first = start("x² − 3 x")
        val second = start("x")
        assertSame(second, builder.session)
        assertEquals(1, discarded)
        page.frames(guests)
        assertSame(second, guests.find(PlotGuest::class.java)!!.session)
        assertFalse("the place is taken", builder.bringBack())
        assertTrue(first !== builder.session)
        builder.dispose()
        assertTrue(guests.isEmpty)
    }
}
