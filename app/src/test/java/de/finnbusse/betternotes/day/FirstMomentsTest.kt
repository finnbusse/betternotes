package de.finnbusse.betternotes.day

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/**
 * What somebody does in the first moments after a notebook was tapped. Much of an editor is made only
 * when it is seen for the first time, and whoever is quick is there before anything else has come to rest.
 */
@RunWith(VirtualTimeRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-night-xhdpi")
class FirstMomentsTest {
    private val random = Random(3)

    /** A button brings the same in the frame it comes in as when the notebook has been open for long. */
    @Test
    fun a_button_answers_at_once() = Tablet(MORNING).use { tablet ->
        tablet.notebook("Physik", pages = 5)
        tablet.launch()
        for (button in listOf("Stift", "Einfügen", "Mehr", "Seiten")) {
            /** What is there after [button] was pressed [frames] after it had come, beside what was there before. */
            fun after(frames: Int): List<String> {
                tablet.press("Physik", forMs = 0)
                tablet.wait("\"$button\"") { tablet.screen.find(button) != null }
                VirtualDay.advance(frames * Tablet.FRAME_MS)
                tablet.press(button, forMs = 2_000)
                val names = tablet.screen.names()
                if (button == "Seiten") tablet.press(button) else tablet.dismiss()
                assertNotEquals("$button says nothing", names, tablet.screen.names())
                tablet.back()
                return names
            }
            val later = after(frames = 300)
            for (frames in listOf(0, 1, 6, 20)) assertEquals("$button, $frames frames after it came", later, after(frames))
        }
    }

    /** The pen writes as soon as there is a page below it, and the process ends 200 ms after it was lifted. */
    @Test
    fun the_first_stroke_stays() = Tablet(MORNING).use { tablet ->
        val doc = tablet.notebook("Physik", pages = 5)
        tablet.launch()
        repeat(2) { i ->
            tablet.press("Physik", forMs = 0)
            tablet.wait("a page") { with(tablet) { canvases.any { it.isOpen(doc) } } }
            val canvas = tablet.canvases.single()
            tablet.pen.stroke(canvas, canvas.controller.run { slots[viewport.centerPage()] }, random, Pen.LEFT, Pen.LINES[2 + i], 160)
            VirtualDay.advance(200)
            tablet.kill()
            tablet.checkInk()
            tablet.pen.checkInk(tablet.open(doc))
            tablet.back()
        }
        assertEquals(2, tablet.pen.strokes)
    }

    /** Another notebook is asked for from outside while the first one is still on its way. */
    @Test
    fun the_last_one_asked_for_is_there() = Tablet(MORNING).use { tablet ->
        tablet.notebook("Physik", pages = 5)
        val other = tablet.notebook("Mathematik", pages = 5)
        tablet.launch()
        for (frames in listOf(0, 1, 4, 30)) {
            tablet.press("Physik", forMs = frames * Tablet.FRAME_MS)
            tablet.open(other)
            val canvas = tablet.canvases.single()
            assertEquals("asked for after $frames frames", other, canvas.controller.docId)
            tablet.pen.word(canvas, random, Pen.LINES[4])
            VirtualDay.advance(1_000)
            tablet.back()
        }
        assertTrue("one page of one notebook", tablet.pen.notebooks.values.toList() == listOf(other))
        tablet.checkInk()
    }

    private companion object {
        val MORNING = LocalDateTime.of(2026, 9, 14, 7, 55).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
}
