package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Paint
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.ReplayRange
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandLettering
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/**
 * The pen encircles a word and pulls it to the next page while something else is on the page or going on there:
 * the set square, a line that makes room, a recording, a caret, a text box, print.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class PenAmongOthersE2ETest : SelectionPages() {
    private val width get() = HandLettering.width(WORD, SIZE)

    private fun pen() = tools { it.copy(active = Tool.PEN).withPen(PenConfig(0xFF1F1F1F.toInt(), 1.4f)) }

    private fun start(template: PaperTemplate = PaperTemplate.RULED) {
        open(2, template = template)
        pen()
        lookBetween()
    }

    /** How many strokes [text] at ([wx], [wy]) has. */
    private fun word(text: String = WORD, wx: Float = X, wy: Float = Y, index: Int = 0): Int {
        val n = PenHand.write(h.slot(index).engine!!.handle, text, wx, wy, SIZE).size
        c.applied(h.slot(index), floatArrayOf(wx - 5f, wy - 40f, wx + 120f, wy + 20f), n)
        screen()
        return n
    }

    /** The pen goes round that and rests until it is caught; it stays on the glass. */
    private fun encircle(l: Float = X - 12f, t: Float = Y - 28f, r: Float = X + 12f + width, b: Float = Y + 12f, index: Int = 0) {
        val line = PenHand.ellipse(l, t, r, b)
        x = h.sx(line[0].x, index)
        y = h.sy(line[0].y, index)
        h.press(x, y, PointerKind.STYLUS)
        for (p in line.drop(1)) {
            h.advance(8)
            x = h.sx(p.x, index)
            y = h.sy(p.y, index)
            h.slide(x, y)
        }
        h.advance(1_070)
    }

    /** The word of [n] strokes goes to the next page, home, there again and home; [others] stay on the first one. */
    private fun thereAndBack(n: Int, others: Int = 0) {
        encircle()
        assertEquals("caught", n, sel.count)
        pull(x, h.sy(150f, 1), steps = 20)
        drop()
        assertEquals("there", listOf(others, n), counts())
        undo()
        assertEquals("undone", listOf(others + n, 0), counts())
        redo()
        assertEquals("done again", listOf(others, n), counts())
        undo()
        assertEquals("undone once more", listOf(others + n, 0), counts())
    }

    private fun laySetSquare(): SetSquare {
        c.setSquare.set(true)
        waitUntil(message = "the set square") { h.advance(16); c.setSquare.square != null }
        h.advance(2_000)
        return c.setSquare.square!!
    }

    @Test
    fun theSetSquareLiesWhereItLay() {
        start()
        val n = word()
        val pose = laySetSquare().pose.toList()
        thereAndBack(n)
        assertNotNull(c.setSquare.square)
        assertEquals(pose, c.setSquare.square!!.pose.toList())
    }

    /** Led by the edge the line is ink, else it catches: the word is there in either case. */
    @Test
    fun aLineOverTheGlassOfTheSetSquareTakesNothing() {
        start()
        val n = word()
        val square = laySetSquare()
        square.pose[0] = X + width / 2
        square.pose[1] = Y + 6f
        c.invalidate()
        h.advance(20_000)
        encircle()
        pull(x, h.sy(150f, 1), steps = 20)
        drop()
        assertTrue("${counts()}", counts().sum() >= n)
        undo()
        assertEquals(n, counts().sum())
    }

    @Test
    fun theLineThatMakesRoomGivesWay() {
        start()
        val n = word()
        val above = word("Weg", wy = Y - 100f)
        c.makeRoom.look(c.toScreenX(h.slot(), X + 20f), c.toScreenY(h.slot(), Y - 50f))
        waitUntil(message = "a gap") { h.advance(16); c.makeRoom.canOpen }
        assertTrue(c.makeRoom.open())
        h.advance(600)
        thereAndBack(n, others = above)
        assertFalse(c.makeRoom.isBusy)
    }

    /** What comes later in a recording that is played is pale, on the other page as well, and it keeps the time it was written at. */
    @Test
    fun whatIsPaleInARecordingIsSoOnTheOtherPage() {
        // nothing printed: what is not white is ink
        start(PaperTemplate.BLANK)
        val at = 1_700_000_000_000L
        val n = word()
        fun times(index: Int) = h.slot(index).engine!!.handle.let { page -> NativeEngine.elementIds(page).map { NativeEngine.elementTime(page, it) }.sorted() }
        fun ink(index: Int, top: Float, isInk: (Int) -> Boolean) = h.countPixels(shot(), X - 6f, top, X + width + 6f, top + 40f, index, isInk)
        val written = times(0)
        val whole = ink(0, Y - 30f, ::isDark)
        assertTrue("dark before", whole > 0)
        c.setReplay(ReplayRange(at - 10_000, at + 60_000, at - 5_000))
        screen()
        assertEquals("not yet written there", 0, ink(0, Y - 30f, ::isDark))
        val pale = ink(0, Y - 30f, ::isPale)
        assertTrue("but to be seen", pale > whole / 2)
        encircle()
        val from = place()
        pull(x, h.sy(150f, 1), steps = 20)
        drop()
        val top = Y - 30f + place()[1] - from[1]
        c.clearSelection()
        rest()
        screen()
        assertEquals(listOf(0, n), counts())
        assertEquals(written, times(1))
        assertEquals("as pale there", 0, ink(1, top, ::isDark))
        assertEquals(pale.toFloat(), ink(1, top, ::isPale).toFloat(), pale * 0.2f)
        c.setReplay(null)
        screen()
        assertEquals("and dark when it is over", whole.toFloat(), ink(1, top, ::isDark).toFloat(), whole * 0.2f)
        undo()
        assertEquals(listOf(n, 0), counts())
        assertEquals(written, times(0))
    }

    private fun isPale(argb: Int) = !isDark(argb) && argb and 0xFF < 235

    /** Beyond the last page there is nothing to land on: it stays on that page, and no page is added. */
    @Test
    fun pulledPastTheLastPageItStaysThere() {
        start()
        val n = word(index = 1)
        val vp = c.viewport
        vp.place(vp.scale, vp.layout.centerX(1), vp.layout.top(1) + 760f, vp.focusX, vp.height * 0.6f)
        c.onViewportChanged()
        h.advance(20_000)
        encircle(index = 1)
        assertEquals(n, sel.count)
        pull(x, h.view.height - 6f, steps = 20)
        repeat(400) { h.advance(8) }
        h.lift()
        rest()
        h.advance(3_000)
        assertEquals(listOf(0, n), counts())
        assertFalse(vp.isOutOfBounds())
        assertTrue("its middle is on the page", (place()[1] + place()[3]) / 2 < 842f)
    }

    private fun caret(): EditText? = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<EditText>().firstOrNull()

    @Test
    fun whatIsBeingTypedOnTheNextPageIsKept() {
        start()
        word()
        c.scrollToPage(1, animate = false)
        h.advance(500)
        c.startPageText()
        waitUntil(message = "the caret") { h.advance(16); caret() != null }
        caret()!!.run { text.insert(selectionEnd, TYPED) }
        h.advance(300)
        fun typed() = c.slots.flatMap { ps -> c.refreshBoxes(ps, force = true); ps.boxes.mapNotNull { it.text?.text } }.joinToString("|")
        val before = counts()
        pen()
        lookBetween()
        encircle()
        pull(x, h.sy(300f, 1), steps = 20)
        drop()
        val after = counts()
        assertEquals("nothing is lost", before.sum(), after.sum())
        assertTrue(typed(), TYPED in typed())
        undo()
        assertEquals(before, counts())
        assertTrue(typed(), TYPED in typed())
        redo()
        assertEquals(after, counts())
        undo()
        assertEquals(before, counts())
    }

    @Test
    fun aTextBoxGoesAlong() {
        start()
        val n = word()
        text("Merke", X, Y - 40f, 70f, 20f)
        val before = NativeEngine.elementIds(h.handle).toList()
        encircle(X - 20f, Y - 55f, X + 90f, Y + 20f)
        assertEquals(n + 1, sel.count)
        pull(x, h.sy(200f, 1), steps = 20)
        drop()
        assertEquals(listOf(0, n + 1), counts())
        undo()
        assertEquals(before, NativeEngine.elementIds(h.handle).toList())
        redo()
        undo()
        assertEquals("in the same order", before, NativeEngine.elementIds(h.handle).toList())
    }

    /** A worksheet with printed fields, and the page behind it; back home the word is scribbled out as if it had never been away. */
    @Test
    fun fromAWorksheetAndBack() {
        openPdf { canvas ->
            val line = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1.2f; color = black }
            for (i in 0 until 6) canvas.drawRect(60f, 500f + 50f * i, 535f, 540f + 50f * i, line)
        }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
        pen()
        waitUntil(message = "both pages") { h.advance(16); c.slots.size == 2 }
        lookBetween()
        waitUntil(message = "the page behind it") { h.advance(16); h.slot(1).engine != null }
        val n = word()
        thereAndBack(n)
        h.advance(20_000)
        h.stroke(PenHand.scratch(X - 4f, X + width, Y - 22f, Y - 4f, glassMmPerPt(c.viewport.scale, c.density)))
        waitUntil(message = "it is decided") { h.advance(8); c.gestures.isIdle }
        rest()
        assertEquals("scribbled out", listOf(0, 0), counts())
        undo()
        assertEquals("the scribble lies on it", listOf(n + 1, 0), counts())
        undo()
        assertEquals(listOf(n, 0), counts())
    }

    private companion object {
        const val WORD = "Kraft"
        const val SIZE = 13f
        const val X = 200f
        const val Y = 740f
        const val TYPED = "Wärme und Arbeit"
    }
}
