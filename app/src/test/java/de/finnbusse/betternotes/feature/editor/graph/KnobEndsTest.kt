package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.StateRestored
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every way a pull can end from outside: the page is as it was before, and what can be brought back still can. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class KnobEndsTest : KnobPage() {
    private var other: CanvasHarness? = null

    @After
    fun closeOther() {
        other?.close()
    }

    /** Pulls, lets [end] happen, goes on moving the finger as nobody told it, and lifts it. */
    private fun endedBy(end: () -> Unit) {
        take(ticks = -1f)
        assertTrue("pulled", knobs.isPulled)
        end()
        h.idle()
        assertFalse("still pulled", knobs.isPulled)
        pull(-tick)
        assertFalse("pulled again", knobs.isHeld)
        h.lift()
        frame(100)
        rest()
        if (h.controller.animator.isRunning) h.settle()
    }

    @Test
    fun undoTakesThePullBackAndThenDoesItsOwn() {
        open()
        h.stroke(trace(60f, 60f, 160f, 70f))
        rest()
        frame(1000)
        val written = bytes()
        val n = h.count()
        endedBy { h.controller.undo() }
        assertEquals("the stroke before", n - 1, h.count())
        assertEquals(1.5f, value(), 0f)
        redo()
        assertArrayEquals("everything is as it was", written, bytes())
    }

    @Test
    fun aPenThatTouchesWritesAndTheValueGoesBack() {
        open()
        val pts = trace(60f, 400f, 200f, 430f)
        val top = h.controller.viewport.ty
        // the stroke as it is without a pull
        h.stroke(pts)
        rest()
        val alone = h.renderPages()
        val n = h.count()
        undo()
        // undo has shown where it was
        h.controller.viewport.ty = top
        frame(1000)
        endedBy { h.stroke(pts) }
        assertEquals(n, h.count())
        assertEquals(1.5f, value(), 0f)
        val beside = h.renderPages()
        assertTrue("the same stroke, and nothing of the pull", alone.sameAs(beside))
    }

    @Test
    fun aPenThatComesNearEndsIt() {
        open()
        keepSomethingToRedo()
        endedBy { h.hover(x + 200f, y) }
        assertUntouched("near")
    }

    @Test
    fun aTouchTheSystemTakesAwayEndsIt() {
        open()
        keepSomethingToRedo()
        take(ticks = -1f)
        h.cancel()
        assertFalse(knobs.isPulled)
        rest()
        assertUntouched("cancelled")
    }

    @Test
    fun puttingTheAppAwayEndsItBeforeThePageIsWritten() {
        open()
        keepSomethingToRedo()
        endedBy {
            val done = CoroutineScope(Dispatchers.Main).async { h.controller.flush() }
            waitUntil(message = "written") { done.isCompleted }
        }
        assertUntouched("put away")
    }

    @Test
    fun turningTheTabletEndsIt() {
        open()
        keepSomethingToRedo()
        take(ticks = -1f)
        h.resize(1600, 2560)
        assertFalse(knobs.isPulled)
        // the system takes the fingers along
        h.cancel()
        rest()
        assertUntouched("turned")
    }

    @Test
    fun aPageFromAnotherDeviceEndsItAndIsThereWhole() {
        open()
        // what the other device has made of it: a stroke more
        h.stroke(trace(60f, 60f, 160f, 70f))
        rest()
        bytes()
        val there = app.earlierStates.keepPresent(docId, h.slot().id)!!
        val n = h.count()
        undo()
        frame(1000)
        endedBy {
            assertTrue(runBlocking { app.pageHistory.restore(there) } is StateRestored.Done)
        }
        assertEquals(n, h.count())
        assertEquals(1.5f, value(), 0f)
        undo()
        assertEquals("one step", n - 1, h.count())
    }

    @Test
    fun leavingThePageAloneEndsIt() {
        open()
        keepSomethingToRedo()
        val c = h.controller
        val file = app.files.pageFile(docId, h.slot().id)
        val before = bytes()
        take(ticks = -1f)
        h.close()
        harness = null
        assertFalse(c.knobs.isPulled)
        waitUntil(message = "closed") { c.slots.all { it.engine == null } }
        assertArrayEquals(before, file.readBytes())
    }

    /** Whatever arrives on the page is selected there, and a graph that becomes ink would take that away while its frame stays. */
    @Test
    fun whatIsPastedOrPutThereEndsItAndStaysSelected() {
        open()
        val c = h.controller
        h.stroke(trace(60f, 480f, 60f, 520f))
        rest()
        c.updateTools { it.copy(active = Tool.LASSO) }
        h.idle()
        h.stroke(trace(40f, 460f, 80f, 460f, 80f, 540f, 40f, 540f, 40f, 460f))
        rest()
        c.copySelection()
        c.clearSelection()
        h.advance(9000)
        rest()
        val ways = mapOf(
            "pasted" to { c.paste(null) },
            "a sticker" to { c.insertSticker(ImagePayload.STICKER_PREFIX + "star") },
            "all of the page" to { c.selectAllOnCurrentPage() },
        )
        for ((name, act) in ways) {
            val n = h.count()
            endedBy(act)
            val selected = NativeEngine.selectionIds(h.handle).size
            assertEquals("$name: selected", if (name == "all of the page") n else 1, selected)
            assertNotNull("$name: its frame", c.selectionState.slot)
            assertEquals("$name: the value", 1.5f, value(), 0f)
            c.clearSelection()
            h.advance(1000)
            rest()
        }
    }

    /** The finger is gone, and what it has made of the graph is about to be ink. */
    @Test
    fun aValueIsInkBeforeSomethingIsSelected() {
        open()
        val c = h.controller
        take(ticks = 1f)
        h.lift()
        c.selectAllOnCurrentPage()
        val n = NativeEngine.selectionIds(h.handle).size
        assertEquals(h.count(), n)
        assertEquals(2.5f, value(), .11f)
        rest()
        assertEquals("nothing comes later on", n, NativeEngine.selectionIds(h.handle).size)
        assertNotNull(c.selectionState.slot)
    }

    @Test
    fun inTwoHalvesAPullEndsWhenTheOtherOneWritesOrUndoesOrPulls() {
        open()
        val o = openAgain().also { other = it }
        val right = o.controller.knobs
        keepSomethingToRedo()
        endedBy { o.controller.redo() }
        assertEquals(1.5f, value(), 0f)
        undo()
        frame(1000)
        assertUntouched("the other half")
        endedBy { o.stroke(trace(60f, 60f, 160f, 70f)) }
        assertEquals(1.5f, value(), 0f)
        frame(1000)
        // a hand on each half: the second one has it
        val k = knob('b')
        endedBy {
            o.press(o.sx(k.x), o.sy(k.y))
            o.advance(48)
            for (i in 1..3) o.slide(o.sx(k.x) + i * 3 * dp, o.sy(k.y)).also { o.advance(16) }
            assertTrue(right.isPulled)
        }
        assertTrue("goes on in the other half", right.isPulled)
        for (i in 1..5) o.slide(o.sx(k.x) + 9 * dp + i * tick / 5, o.sy(k.y)).also { o.advance(16) }
        o.advance(150)
        o.lift()
        rest()
        assertEquals(1.5f, value(), 0f)
        assertEquals(0f, value('b'), 0f)
    }
}
