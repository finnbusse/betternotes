package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.safety.ArrivalNotes
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandLettering
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the pen has encircled goes where it is pulled, in one go and without another tool. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class PenAndPullE2ETest : SelectionPages() {
    private fun start(pages: Int = 2) {
        open(pages)
        tools { it.copy(active = Tool.PEN).withPen(PenConfig(0xFF1F1F1F.toInt(), 1.4f)) }
        lookBetween()
    }

    /** Two strokes, 60 x 30 pt, on the first page: more than one shape, so that they get a frame. */
    private fun write(l: Float = 200f, t: Float = 700f) {
        h.stroke(trace(l, t + 30f, l + 20f, t, l + 40f, t + 30f, l + 60f, t))
        h.advance(700)
        h.stroke(trace(l, t + 15f, l + 60f, t + 18f))
        h.advance(20_000)
    }

    private fun ids(index: Int = 0) = NativeEngine.elementIds(c.loadNow(h.slot(index))!!.handle).toList()

    /** The pen goes around that on the first page and rests until it is caught; it stays on the glass. */
    private fun encircle(l: Float, t: Float, r: Float, b: Float) {
        draw(PenHand.ellipse(l, t, r, b))
        h.advance(1_070)
    }

    private fun draw(line: List<Pt>) {
        x = h.sx(line[0].x)
        y = h.sy(line[0].y)
        h.press(x, y, PointerKind.STYLUS)
        for (p in line.drop(1)) {
            h.advance(8)
            x = h.sx(p.x)
            y = h.sy(p.y)
            h.slide(x, y)
        }
    }

    private fun triangle(): Long {
        val d = FloatArray(4)
        val corners = floatArrayOf(200f, 740f, 320f, 740f, 320f, 660f)
        val stroke = NativeEngine.strokeBegin(h.handle, NativeEngine.BRUSH_SHAPE, 0xFF1F1F1F.toInt(), 3f, 0f, 0, 1_000)
        NativeEngine.strokeSetShape(stroke, NativeEngine.SHAPE_TRIANGLE, 0.35f, null, NativeEngine.SNAP_CATCHES)
        NativeEngine.strokeFeed(stroke, floatArrayOf(200f, 660f, 0.5f, 0f, 0f, 320f, 740f, 0.5f, 0f, 50f), 2)
        val id = NativeEngine.strokeEnd(stroke, d)
        assertTrue(NativeEngine.shapeSetPoints(h.handle, id, corners, d))
        c.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), 2)
        screen()
        return id
    }

    @Test
    fun encircledAndPulledToTheNextPageInOneGo() {
        start()
        write()
        val before = ids()
        val step = c.history.latest
        encircle(185f, 685f, 275f, 745f)
        assertEquals("both are caught", 2, sel.count)
        pull(x, h.sy(150f, 1), steps = 20)
        h.advance(200)
        assertSame("over the next page", h.slot(1), travel.target)
        drop()
        assertEquals(listOf(0, 2), counts())
        assertSame("it is selected there", h.slot(1), sel.slot)
        assertEquals(2, sel.count)
        assertFalse("the line is no matter any more", c.input.holdsLoop)
        assertEquals("one step", step + 1, c.history.latest)

        undo()
        assertEquals("one undo, and no line comes", listOf(2, 0), counts())
        assertEquals(before, ids())
        redo()
        assertEquals(listOf(0, 2), counts())
        undo()
        undo()
        assertEquals("then what was written before it", listOf(1, 0), counts())
    }

    /** The end of the storage in the wrong moment: all of it is where it was, and undo has the line, not a word. */
    @Test
    fun whatCannotBeWrittenComesHomeAndTheLineIsStillThere() {
        start()
        write()
        val before = ids()
        encircle(185f, 685f, 275f, 745f)
        val home = place()
        runBlocking { app.pageStore.flushAll() }
        // where the note of what is between two pages goes there is no room for a file
        val note = File(app.files.pageFile(docId, h.slot(1).id).parentFile!!.parentFile!!.parentFile!!, ArrivalNotes.FILE_NAME)
        File(note, "in the way").mkdirs()
        pull(x, h.sy(150f, 1), steps = 20)
        drop()
        note.deleteRecursively()
        assertEquals("nothing went", listOf(2, 0), counts())
        assertSame("selected as before", h.slot(0), sel.slot)
        assertArrayEquals(home, place(), 0.01f)
        assertTrue(c.input.holdsLoop)
        undo()
        assertNull(sel.slot)
        assertEquals("the line is ink, and nothing older goes", 3, counts()[0])
        assertTrue(ids().containsAll(before))
    }

    /** One shape has dots at its corners: the line that closes round it does not end as a frame that jumps away. */
    @Test
    fun theLineRoundOneShapeFadesIntoItsDots() {
        start()
        val id = triangle()
        encircle(150f, 620f, 370f, 780f)
        // the pen rests a second and the line closes afterwards
        assertEquals(listOf(id), NativeEngine.selectionIds(h.handle).toList())
        assertTrue("it has dots", sel.corners.isOn)
        assertFalse(sel.hasFrame)
        waitUntil(message = "the line has gone") { h.advance(8); !c.gestures.isClosing }
        h.lift()
        // from its second frame on the shape is drawn with its corners
        shot()
        rest()
        val dots = shot()
        c.selectionState.clear()
        rest()
        select(id)
        shot()
        rest()
        assertEquals("nothing but its dots is left", 0, differences(dots, shot()))
    }

    /** While it closes, less and less of it is seen round a shape. */
    @Test
    fun itIsPalerTheNearerItComes() {
        start()
        triangle()
        draw(PenHand.ellipse(150f, 620f, 370f, 780f))
        waitUntil(message = "it closes") { h.advance(4); c.gestures.isClosing }
        val seen = ArrayList<Int>()
        while (c.gestures.isClosing) {
            seen += darkest()
            h.advance(16)
        }
        assertTrue("some frames of it: $seen", seen.size >= 5)
        assertTrue("it fades: $seen", seen.last() > 200 && seen.first() < 140)
    }

    /** The darkest that is seen on the paper left of the triangle and below it, where only the line is. */
    private fun darkest(): Int {
        val bmp = shot()
        var least = 255
        for (yy in h.sy(745f).toInt() until h.sy(790f).toInt()) for (xx in h.sx(145f).toInt() until h.sx(375f).toInt()) least = minOf(least, bmp.getPixel(xx, yy) and 0xFF)
        return least
    }

    private fun differences(a: Bitmap, b: Bitmap): Int {
        var n = 0
        for (yy in 0 until a.height) for (xx in 0 until a.width) if (kotlin.math.abs((a.getPixel(xx, yy) and 0xFF) - (b.getPixel(xx, yy) and 0xFF)) > 40) n++
        return n
    }

    /** With the pen in the hand its corners are pulled as with the lasso, and undo takes back that first. */
    @Test
    fun aCornerIsPulledWithThePenThatHasEncircledTheShape() {
        start()
        val id = triangle()
        val before = NativeEngine.shapePoints(h.handle, id)!!
        encircle(150f, 620f, 370f, 780f)
        h.lift()
        h.advance(20_000)
        x = h.sx(200f)
        y = h.sy(740f)
        h.press(x, y, PointerKind.STYLUS)
        h.advance(8)
        pull(h.sx(170f), h.sy(740f))
        h.lift()
        rest()
        val after = NativeEngine.shapePoints(h.handle, id)!!
        assertTrue("the corner went: ${after.toList()}", after[0] < 185f)
        assertArrayEquals("and nothing else", before.copyOfRange(2, 6), after.copyOfRange(2, 6), 0.01f)
        assertEquals("the pen has not written", 1, h.count())
        assertFalse(c.input.holdsLoop)
        undo()
        assertArrayEquals("the corner is back", before, NativeEngine.shapePoints(h.handle, id)!!, 0.01f)
        assertEquals("and no line", 1, h.count())
    }

    /** What lies on another page by now is scribbled out there like any ink. */
    @Test
    fun whatWasPulledIsScribbledOutWhereItLies() {
        start()
        val strokes = PenHand.write(h.handle, "Kraft", 200f, 740f, 13f).size
        c.applied(h.slot(), floatArrayOf(190f, 700f, 300f, 760f), strokes)
        screen()
        encircle(188f, 712f, 212f + HandLettering.width("Kraft", 13f), 752f)
        assertEquals("the word is caught", strokes, sel.count)
        pull(x, h.sy(150f, 1), steps = 20)
        drop()
        assertEquals(listOf(0, strokes), counts())
        val b = place()
        c.clearSelection()
        h.advance(20_000)
        val glass = glassMmPerPt(c.viewport.scale, c.density)
        h.stroke(PenHand.scratch(b[0] - 4f, b[2] + 1f, b[1] + 2f, b[3] - 2f, glass), index = 1)
        waitUntil(message = "it is decided") { h.advance(8); c.gestures.isIdle }
        assertEquals("the word and the scribble are gone", listOf(0, 0), counts())
        undo()
        assertEquals("one undo, and it lies under the scribble", listOf(0, strokes + 1), counts())
        undo()
        undo()
        assertEquals("then the pull", listOf(strokes, 0), counts())
    }
}
