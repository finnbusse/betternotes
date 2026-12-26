package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Room is made on a page with a graph: whatever goes where, its sliders are on the same page as the graph and can be pulled. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class KnobRoomTest : KnobPage() {
    private var other: CanvasHarness? = null

    @After
    fun closeOther() {
        other?.close()
    }

    /** On each page the letters of the knobs that can be pulled. */
    private fun knobs(): List<String> = h.controller.slots.map { slot ->
        val page = h.controller.loadNow(slot)!!.handle
        KnobSpot.read(NativeEngine.plotKnobs(page)).filter { it.isPullable && NativeEngine.plotAt(page, it.askX, it.askY, 0f, FloatArray(11)) != null }
            .map { it.letter }.sorted().joinToString("")
    }

    /** Lays the line that makes room at the height [y] (pt) of the first page of [on]. */
    private fun openRoom(y: Float, on: CanvasHarness = h) {
        val room = on.controller.makeRoom
        room.look(on.sx(300f), on.sy(y))
        waitUntil(message = "a gap") { on.advance(16); room.canOpen }
        assertTrue("the line lies there", room.open())
        waitUntil(message = "it can be pulled") { on.advance(16); room.isIdle && room.grip.stepsDown > 0 }
    }

    /** Everything below the line goes down by so many lines, and that is written. */
    private fun pullRoom(lines: Int, on: CanvasHarness = h) {
        on.controller.makeRoom.grip.onStep(lines)
        on.controller.makeRoom.close()
    }

    private fun written() {
        waitUntil(message = "the lines have gone") { h.advance(16); other?.advance(16); !h.controller.makeRoom.isBusy && other?.controller?.makeRoom?.isBusy != true }
        rest()
    }

    private fun takenBack() {
        undo()
        waitUntil(message = "the new page has gone") { h.advance(16); h.controller.slots.size == 2 }
        written()
    }

    private fun write(y: Float) = h.stroke(trace(60f, y, 200f, y + 3f))

    @Test
    fun aGraphGoesToANewPageWithItsSliders() {
        open(template = PaperTemplate.RULED, spec = spec(x = 200f, y = 500f))
        write(60f)
        rest()
        val before = bytes()
        openRoom(200f)
        // the axes end at 590 pt, and the page at 842: they no longer fit, the sliders beside them would
        pullRoom(11)
        written()
        assertEquals("the graph and its sliders", listOf("", "ab", ""), knobs())
        takenBack()
        assertEquals(listOf("ab", ""), knobs())
        assertArrayEquals("one undo brings all of it back", before, bytes())
    }

    /** On one page there may be room between them, but a slider away from its graph would be ordinary ink. */
    @Test
    fun aSliderDoesNotLeaveThePageOfItsGraph() {
        val spec = spec(x = 200f, y = 300f).replace("slider ff1f1f1f 1.9 b -3 3 1 420.0 284.0", "slider ff1f1f1f 1.9 b -3 3 1 200.0 560.0")
        open(template = PaperTemplate.RULED, spec = spec)
        val was = knob('b').y
        openRoom(480f)
        pullRoom(40)
        written()
        assertEquals("both can still be pulled", listOf("ab", ""), knobs())
        val step = h.slot().entity.spacing
        assertEquals("it has gone as far as the page goes", 842f - 28f, knob('b').y, 1.5f * step)
        assertTrue("$was", knob('b').y > was + 5 * step)
    }

    @Test
    fun aKnobGoesBackWhenTheOtherHalfMakesRoom() {
        open(template = PaperTemplate.RULED, spec = spec(x = 200f, y = 320f))
        write(60f)
        rest()
        // a hand is no finger as long as the pen may still be near
        frame(1000)
        val o = openAgain().also { other = it }
        for (lines in listOf(2, 18)) {
            openRoom(150f, o)
            take(ticks = -1f)
            assertTrue("pulled", knobs.isPulled)
            pullRoom(lines, o)
            assertFalse("still pulled while the lines go", knobs.isPulled)
            h.lift()
            written()
            assertEquals("$lines lines", if (lines == 2) listOf("ab", "") else listOf("", "ab", ""), knobs())
            takenBack()
            assertEquals("$lines lines, undone", listOf("ab", ""), knobs())
            assertEquals(1.5f, value(), 0f)
            frame(1000)
        }
    }

    @Test
    fun noKnobIsTakenWhileTheLinesOfTheOtherHalfGo() {
        open(template = PaperTemplate.RULED, spec = spec(x = 200f, y = 320f))
        write(60f)
        rest()
        // a hand is no finger as long as the pen may still be near
        frame(1000)
        val o = openAgain().also { other = it }
        openRoom(150f, o)
        pullRoom(18, o)
        assertTrue("lines are on their way", o.controller.makeRoom.isBusy)
        touchKnob()
        assertFalse("no knob is held", knobs.isHeld)
        h.lift()
        written()
        assertEquals(listOf("", "ab", ""), knobs())
    }
}
