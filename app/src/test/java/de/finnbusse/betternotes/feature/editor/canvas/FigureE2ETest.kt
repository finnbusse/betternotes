package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.Figures
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A figure from the hand to the page: held, said, taken back, and taken hold of again. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.TABLET)
internal class FigureE2ETest : SelectionPages() {
    private val ink = 0xFF1F1F1F.toInt()
    private val events = ArrayList<EditorEvent>()

    private fun openWith(tool: Tool, kind: ShapeKind = ShapeKind.AUTO, finger: Boolean = false, type: DocumentType = DocumentType.NOTEBOOK) {
        open(1, type = type)
        c.scope.launch { c.events.collect { events += it } }
        h.configure(settings = { it.withFingersDrawing(finger) }, tools = { it.copy(active = tool, shapeKind = kind) })
        h.advance(20_000)
    }

    private fun put(kind: Int, vararg at: Float): Long {
        val before = NativeEngine.pageRevision(h.handle)
        val id = Figures.put(h.handle, kind, ink, *at)
        c.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), (NativeEngine.pageRevision(h.handle) - before).toInt().coerceAtLeast(1))
        rest()
        return id
    }

    private fun handles(id: Long) = Figures.handles(h.handle, id)
    private fun ids() = NativeEngine.elementIds(h.handle).toList()

    /** The pen draws from one place to the next (pt) and stays there. */
    private fun draw(vararg way: Pair<Float, Float>, kind: PointerKind = PointerKind.STYLUS) {
        x = h.sx(way[0].first)
        y = h.sy(way[0].second)
        h.press(x, y, kind)
        h.advance(8)
        for ((toX, toY) in way.drop(1)) pull(h.sx(toX), h.sy(toY), steps = 14)
    }

    /** A short touch at a place of the page (pt), [beside] it by some dp. */
    private fun tap(atX: Float, atY: Float, kind: PointerKind = PointerKind.FINGER, beside: Float = 0f) {
        h.press(h.sx(atX), h.sy(atY) + beside * c.density, kind)
        h.advance(40)
        h.lift()
    }

    private fun stay(ms: Long) = repeat((ms / 8).toInt()) { h.advance(8) }

    /** What was said after the hand let go can be read, the longer the more it is, and goes by itself. */
    private fun assertItIsRead() {
        repeat(200) { if (c.marks.isSeen) h.advance(16) }
        assertFalse(c.marks.isSeen)
    }

    @Test
    fun aLineThatIsHeldSaysWhatItMeasuresAndIsTwoSteps() {
        openWith(Tool.PEN)
        draw(150f to 300f, 250f to 303f, 350f to 300f)
        assertFalse(c.marks.isSaid)
        stay(500)
        assertTrue("its measure stands beside the pen", c.marks.isSaid && c.pill.text.endsWith("°"))
        assertTrue(c.pill.text, c.pill.text.startsWith("7,1 cm"))
        h.lift()
        assertTrue("for a moment more", c.marks.isSaid)
        rest()
        assertItIsRead()
        val id = ids().single()
        assertEquals(NativeEngine.SHAPE_LINE, Figures.code(h.handle, id))

        undo()
        assertEquals("the line as it was drawn", listOf(id), ids())
        assertNull(NativeEngine.figureState(h.handle, id))
        undo()
        assertEquals(0, h.count())
        redo()
        assertNull(NativeEngine.figureState(h.handle, id))
        redo()
        assertEquals(NativeEngine.SHAPE_LINE, Figures.code(h.handle, id))
        assertFalse(c.canRedo.value)
    }

    @Test
    fun nothingIsSaidOfInkThatIsNoFigure() {
        openWith(Tool.PEN)
        draw(150f to 300f, 350f to 300f)
        h.lift()
        rest()
        assertEquals(1, h.count())
        undo()
        assertEquals("one step", 0, h.count())
        assertFalse(c.marks.isSeen)
    }

    @Test
    fun aTapWithTheFingerSelectsAFigure() {
        openWith(Tool.PEN)
        val line = put(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        val triangle = put(NativeEngine.SHAPE_TRIANGLE, 200f, 400f, 400f, 410f, 230f, 600f)
        tap(250f, 300f, beside = 8f)
        rest()
        assertTrue("at its line", sel.slot === h.slot() && sel.corners.isOn && sel.corners.count == 2)
        // from one to the other in one tap
        tap(300f, 405f)
        rest()
        assertTrue(sel.corners.isOn && sel.corners.count == 3)
        assertArrayEquals(handles(triangle), sel.corners.places, 0f)
        tap(500f, 700f)
        rest()
        assertNull("beside them nothing is selected", sel.slot)
        tap(270f, 470f)
        rest()
        assertNull("the empty inside of a figure is the page", sel.slot)
        assertEquals(listOf(line, triangle), ids())
    }

    @Test
    fun thePenThatRestsOnALineTakesItAlong() {
        openWith(Tool.PEN)
        val id = put(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        val before = handles(id)
        // at its end
        draw(350f to 301f)
        stay(500)
        assertNull("the first rest only shows its dots", sel.slot)
        stay(600)
        assertTrue(sel.slot === h.slot() && sel.corners.isOn && sel.transforming)
        assertEquals("no ink", 1, h.count())
        pull(h.sx(350f), h.sy(441f) + c.input.classifier.touchSlop / 3f)
        assertEquals(440f, sel.corners.y(1), 1.5f)
        h.lift()
        rest()
        assertEquals(440f, handles(id)[3], 1.5f)
        assertTrue("its other end stays", handles(id)[0] == before[0] && handles(id)[1] == before[1])
        assertNull("and the pen draws again", sel.slot)
        undo()
        assertArrayEquals("one step", before, handles(id), 0f)

        // in its middle
        draw(250f to 300f)
        stay(1100)
        pull(h.sx(250f), h.sy(400f) + c.input.classifier.touchSlop / 3f)
        h.lift()
        rest()
        assertEquals(400f, handles(id)[1], 1.5f)
        assertEquals("all of it", 400f, handles(id)[3], 1.5f)
        assertEquals("the tool stays", Tool.PEN, c.tools.active)
        // the next stroke is written
        draw(100f to 600f, 200f to 640f)
        h.lift()
        rest()
        assertEquals(2, h.count())
        assertNull(sel.slot)
    }

    /** An altitude, a median and a radius all begin on a figure, and a pupil aims before the line. */
    @Test
    fun aLineThatBeginsOnAFigureIsDrawn() {
        openWith(Tool.PEN)
        val id = put(NativeEngine.SHAPE_TRIANGLE, 200f, 400f, 400f, 400f, 260f, 200f)
        val before = handles(id)
        for (rest in listOf(0L, 300L, 700L, 1000L)) {
            draw(260f to 200f)
            stay(rest)
            pull(h.sx(262f), h.sy(300f), steps = 14)
            pull(h.sx(260f), h.sy(401f), steps = 14)
            assertNull("after $rest ms", sel.slot)
            h.lift()
            rest()
            assertEquals("after $rest ms", 2, h.count())
            assertArrayEquals(before, handles(id), 0f)
            undo()
        }
        // held for long and let go where it was: nothing has happened
        draw(260f to 200f)
        stay(1300)
        assertTrue("its measures can be read", c.marks.isSaid)
        h.lift()
        rest()
        assertNull(sel.slot)
        assertArrayEquals(before, handles(id), 0f)
        assertEquals(1, h.count())
    }

    /** What is in a figure is selected when that has been drawn around it, and not when it belongs to the figure. */
    @Test
    fun aFigureThatIsReadIsNotReplaced() {
        openWith(Tool.PEN)
        // the middle, marked with a small cross
        put(NativeEngine.SHAPE_LINE, 296f, 400f, 304f, 400f)
        put(NativeEngine.SHAPE_LINE, 300f, 396f, 300f, 404f)
        val round = List(41) { val w = 2 * Math.PI * it / 40; (300 + 100 * kotlin.math.cos(w)).toFloat() to (400 + 100 * kotlin.math.sin(w)).toFloat() }
        draw(*round.toTypedArray())
        stay(1500)
        assertNull(sel.slot)
        assertTrue("its radius is still said", c.marks.isSaid)
        h.lift()
        rest()
        assertEquals(3, h.count())
    }

    /** What the page is on the disk. */
    private fun stored(): ByteArray {
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        return app.files.pageFile(docId, h.slot().id).readBytes()
    }

    /** On a phone without a pen the finger draws, and a figure is still changed by tapping it. */
    @Test
    fun aTapWithAFingerThatDrawsSelectsAFigureAndWritesNothing() {
        openWith(Tool.PEN, finger = true)
        val line = put(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        put(NativeEngine.SHAPE_TRIANGLE, 200f, 400f, 400f, 410f, 230f, 600f)
        for (tool in listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.SHAPE)) {
            tools { it.copy(active = tool) }
            val before = stored()
            val step = c.history.latest
            tap(250f, 300f, beside = 8f)
            rest()
            assertTrue("$tool: at its line", sel.slot === h.slot() && sel.corners.isOn && sel.corners.count == 2)
            // from one to the other in one tap
            tap(300f, 405f)
            rest()
            assertTrue("$tool", sel.corners.isOn && sel.corners.count == 3)
            // the first one beside them only lets go
            tap(500f, 700f)
            rest()
            assertNull("$tool", sel.slot)
            assertEquals("$tool: no ink", 2, h.count())
            assertEquals("$tool: no step", step, c.history.latest)
            assertArrayEquals("$tool: nothing is written", before, stored())
        }
        // what has been tapped is pulled at its handles as ever
        tools { it.copy(active = Tool.PEN) }
        tap(250f, 300f)
        rest()
        draw(350f to 300f, 350f to 400f, kind = PointerKind.FINGER)
        h.lift()
        rest()
        assertEquals(2, h.count())
        assertTrue("${handles(line)[3]}", handles(line)[3] > 380f)
        // and the next tap beside them writes again
        sel.clear()
        tap(500f, 700f)
        rest()
        assertEquals("a dot", 3, h.count())
        assertNull(sel.slot)
    }

    @Test
    fun aFingerThatDrawsOverAFigureDraws() {
        openWith(Tool.PEN, finger = true)
        val id = put(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        val before = handles(id)
        // a short stroke across it
        draw(250f to 292f, 251f to 310f, kind = PointerKind.FINGER)
        h.lift()
        rest()
        assertNull(sel.slot)
        assertEquals("a stroke", 2, h.count())
        // longer than a tap, and still too short to take it
        draw(200f to 300f, kind = PointerKind.FINGER)
        stay(400)
        h.lift()
        rest()
        assertNull(sel.slot)
        assertEquals("a dot", 3, h.count())
        // the empty inside of a figure is the page
        put(NativeEngine.SHAPE_TRIANGLE, 200f, 400f, 400f, 410f, 230f, 600f)
        tap(270f, 470f)
        rest()
        assertNull(sel.slot)
        assertEquals("a dot", 5, h.count())
        assertArrayEquals(before, handles(id), 0f)
    }

    @Test
    fun aSecondTapOnWhatTheFirstOneSelectedZooms() {
        openWith(Tool.PEN)
        put(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        val before = c.viewport.zoom
        tap(250f, 300f)
        h.advance(60)
        tap(250f, 300f)
        rest()
        assertTrue("${c.viewport.zoom}", c.viewport.zoom > 1.5f * before)
        assertNull(sel.slot)
    }

    @Test
    fun aShortTapOfThePenIsADot() {
        openWith(Tool.PEN)
        put(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        for ((i, finger) in listOf(false, true).withIndex()) {
            h.configure(settings = { it.withFingersDrawing(finger) })
            tap(200f + 50f * i, 300f, PointerKind.STYLUS)
            rest()
            assertNull(sel.slot)
            assertEquals("fingers draw: $finger", 2 + i, h.count())
        }
    }

    @Test
    fun aRestBesideAFigureTakesNothing() {
        openWith(Tool.PEN)
        put(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        draw(250f to 330f)
        stay(1200)
        assertNull(sel.slot)
        h.lift()
        rest()
        assertEquals("a dot", 2, h.count())
        // nor does one that has drawn something
        draw(150f to 200f, 250f to 299f)
        stay(500)
        assertFalse(sel.transforming)
        h.lift()
        rest()
        assertEquals(3, h.count())
    }

    @Test
    fun aFingerThatDrawsTakesItWithoutAMenu() {
        openWith(Tool.PEN, finger = true)
        val id = put(NativeEngine.SHAPE_LINE, 150f, 300f, 350f, 300f)
        draw(350f to 300f, kind = PointerKind.FINGER)
        stay(1200)
        assertTrue(sel.transforming && sel.corners.isOn)
        assertTrue("no menu", events.none { it is EditorEvent.ContextMenu })
        pull(h.sx(350f), h.sy(400f) + c.input.classifier.touchSlop)
        h.lift()
        rest()
        assertEquals(400f, handles(id)[3], 2f)
        // beside it a long press is what it was
        sel.clear()
        draw(300f to 700f, kind = PointerKind.FINGER)
        stay(700)
        assertEquals(1, events.count { it is EditorEvent.ContextMenu })
        h.lift()
    }

    /** The time of a long press is up to the system: 400 ms on most devices, less than a rest of the hand takes. */
    @Test
    fun aFingerThatDrawsTakesACornerHoweverShortALongPressIs() {
        openWith(Tool.PEN, finger = true)
        val id = put(NativeEngine.SHAPE_TRIANGLE, 200f, 200f, 200f, 400f, 400f, 400f)
        for ((longPress, tremble) in listOf(300L to 0f, 400L to 0f, 450L to 0f, 500L to 0f, 400L to .8f)) {
            val what = "long press $longPress ms, trembles $tremble"
            c.input.classifier.longPressMs = longPress
            val (x, y) = handles(id).let { it[4] to it[5] }
            // as a finger comes down: a little beside it
            h.press(h.sx(x) + 6 * c.density, h.sy(y), PointerKind.FINGER)
            repeat(40) { h.slide(h.sx(x) + (6 + tremble * (it % 2)) * c.density, h.sy(y) + tremble * (it % 3) * c.density); h.advance(8) }
            stay(900)
            assertTrue(what, sel.transforming && sel.corners.isOn)
            assertTrue("$what: no menu", events.none { it is EditorEvent.ContextMenu })
            this.x = h.sx(x) + 6 * c.density
            this.y = h.sy(y)
            pull(this.x + 60 * c.density, this.y)
            h.lift()
            rest()
            assertTrue("$what: pulled from $x to ${handles(id)[4]}", handles(id)[4] > x + 20f)
            assertEquals(what, 1, h.count())
            c.undo()
            rest()
            sel.clear()
        }
    }

    @Test
    fun undoUnderAHandThatPullsLeavesTheFigureWhereItWas() {
        openWith(Tool.PEN)
        val id = put(NativeEngine.SHAPE_TRIANGLE, 200f, 200f, 400f, 210f, 230f, 400f)
        val before = handles(id)
        select(id)
        draw(200f to 200f, 260f to 260f)
        assertTrue(sel.corners.isAway && c.marks.isSaid)
        c.input.cancelActive()
        h.lift()
        rest()
        assertItIsRead()
        assertArrayEquals(before, handles(id), 0f)
    }

    @Test
    fun theShapeToolSaysWhatItSpans() {
        openWith(Tool.SHAPE, ShapeKind.TRIANGLE)
        draw(150f to 300f, 300f to 420f)
        // as before every frame
        c.input.updateWetInk()
        assertTrue("while it is spanned", c.marks.isSaid)
        h.lift()
        rest()
        assertItIsRead()
        val id = ids().single()
        assertEquals(NativeEngine.SHAPE_TRIANGLE, Figures.code(h.handle, id))
        undo()
        while (c.canUndo.value) undo()
        assertEquals(0, h.count())
    }

    /** Every frame draws again as much as they cover: a right angle has a mark and no number, and adds no place far from the figure. */
    @Test
    fun whatIsSaidOfRightAnglesLiesAtTheFigure() {
        openWith(Tool.SHAPE, ShapeKind.RECTANGLE)
        draw(250f to 300f, 400f to 420f)
        c.input.updateWetInk()
        assertTrue(c.marks.isSaid)
        val covered = RectF().also(c.marks::cover)
        val around = RectF(h.sx(250f), h.sy(300f), h.sx(400f), h.sy(420f)).apply { inset(-80 * c.density, -80 * c.density) }
        assertTrue("$covered in $around", around.contains(covered))
        h.lift()
    }

    @Test
    fun rectanglesAndEllipsesHaveHandles() {
        openWith(Tool.PEN)
        val rectangle = put(NativeEngine.SHAPE_RECTANGLE, 100f, 200f, 260f, 200f, 260f, 300f, 100f, 300f)
        select(rectangle)
        assertTrue(sel.corners.isOn && sel.corners.count == 4)
        val at = handles(rectangle)
        draw(at[4] to at[5], at[4] + 60f to at[5] + 40f)
        h.lift()
        rest()
        val now = handles(rectangle)
        for (i in 0 until 4) assertEquals("it stays one", 90f, Figures.angle(now, i), 0.1f)
        assertArrayEquals("and the corner across stays", at.copyOfRange(0, 2), now.copyOfRange(0, 2), 0.01f)
        assertTrue(now[4] > at[4] + 40f && now[5] > at[5] + 25f)

        val ellipse = put(NativeEngine.SHAPE_ELLIPSE, 400f, 500f, 500f, 560f)
        select(ellipse)
        assertTrue(sel.corners.isOn && sel.corners.count == 4)
        assertEquals("at one of them", SelectionGeometry.SHAPE_CORNER, sel.hit(h.sx(sel.corners.x(0)), h.sy(sel.corners.y(0)), pen = true))
    }

    @Test
    fun onAWhiteboardItIsTheSame() {
        openWith(Tool.PEN, type = DocumentType.WHITEBOARD)
        draw(-150f to -100f, 50f to -98f)
        stay(500)
        assertTrue(c.marks.isSaid)
        h.lift()
        rest()
        val id = ids().single()
        val end = handles(id)
        sel.clear()
        tap(end[0], end[1])
        rest()
        assertTrue(sel.corners.isOn)
        draw(end[2] to end[3], end[2] + 80f to end[3] + 90f)
        h.lift()
        rest()
        assertTrue(handles(id)[2] > end[2] + 60f)
    }

    /** A hand that rests sends nothing; what it holds catches all the same, and nothing runs on after that. */
    @Test
    fun whatRestsIsLookedAtOnceMore() {
        openWith(Tool.PEN)
        var rests = 0
        val hand = HandRest(c) { rests++ }
        repeat(20) { hand.moved(); h.advance(16) }
        assertEquals("not while it moves", 0, rests)
        h.advance(200)
        assertEquals(1, rests)
        h.advance(2000)
        assertEquals("once", 1, rests)
        hand.moved()
        hand.stop()
        h.advance(1000)
        assertEquals("nor when nothing is held any more", 1, rests)
    }
}
