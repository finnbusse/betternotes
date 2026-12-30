package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What the pen has done by itself against the will of the hand can be taken back, and nothing older goes with it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class PenGesturesTakenBackE2ETest : PenGesturesBase() {
    private fun ids() = NativeEngine.elementIds(h.handle).toList()
    private val sel get() = h.controller.selectionState
    private fun bean() = PenHand.bean(88f, 186f, end + 14f, 240f)

    private fun bounds() = FloatArray(4).also { NativeEngine.pageContentBounds(h.handle, it) }.toList()

    /** The word is caught in the line [around] after a rest of [rest] ms, and the pen is lifted. */
    private fun catch(around: List<Pt> = loop(), rest: Long = 1070) {
        go(around)
        h.advance(rest)
        lift(around.last())
        assertEquals("it is selected", letters, sel.count)
    }

    /** A line that has become a shape is two steps, also when it has selected something in between: the shape goes, then what was drawn. */
    private fun undoLine() {
        val with = h.count()
        h.controller.undo()
        assertEquals("the line as it was drawn", with, h.count())
        h.controller.undo()
        assertEquals("and then nothing of it", with - 1, h.count())
    }

    // ------------------------------------------------------------------ a line that has selected something

    /** Whoever has drawn a frame and rests a little too long to look at it. */
    @Test
    fun theFrameThatHasSelectedSomethingComesBackWithUndo() {
        open()
        write()
        h.stroke(trace(300f, 300f, 360f, 300f))
        val before = ids()
        val step = h.controller.history.latest
        catch()
        assertTrue(h.controller.canUndo.value)
        h.controller.undo()
        assertNull("nothing is selected", sel.slot)
        assertTrue("nothing older goes", ids().containsAll(before))
        assertEquals("the frame is back", before.size + 1, h.count())
        assertEquals("the shape, and under it what was drawn", step + 2, h.controller.history.latest)
        assertFalse(h.controller.canRedo.value)
        val page = h.renderPages()
        assertTrue("and can be seen", h.countPixels(page, 84f, 200f, 96f, 224f) { isDark(it) } > 10)

        undoLine()
        assertEquals("then it goes itself", before, ids())
        h.controller.redo()
        assertEquals(before.size + 1, h.count())
        h.controller.undo()
        h.controller.undo()
        assertEquals("and then what was written before it", before.size - 1, h.count())
    }

    /** The coast of an island around its name, a cloud around a word: a closed curve, and under it the line itself. */
    @Test
    fun theLoopThatIsNoShapeComesBackAsItWasDrawn() {
        open()
        write()
        val drawn = bean()
        catch(drawn)
        assertEquals(letters, h.count())
        h.controller.undo()
        assertEquals(letters + 1, h.count())
        h.controller.undo()
        assertEquals(letters + 1, h.count())
        for (k in listOf(10, 40, 70)) {
            assertTrue("at $k", NativeEngine.elementHit(h.handle, drawn[k].x, drawn[k].y, 0.8f, NativeEngine.KIND_STROKE) != 0L)
        }
    }

    /** It fades while it closes round the catch, and is as dark as any ink when it comes back. */
    @Test
    fun theLineIsWholeWhenItComesBackOnItsWay() {
        open()
        write()
        val drawn = loop()
        go(drawn)
        h.advance(1070 + 60)
        assertTrue(h.controller.effects.isRunning)
        h.controller.undo()
        assertEquals(letters + 1, h.count())
        h.advance(8)
        assertFalse("nothing closes any more", h.controller.effects.isRunning)
        // how much of it there is, not how many pixels: it may lie a tenth of one beside the ink of the page
        fun ink(bmp: Bitmap): Float {
            var sum = 0f
            for (y in h.sy(200f).toInt()..h.sy(224f).toInt()) for (x in h.sx(84f).toInt()..h.sx(96f).toInt()) sum += 255 - Color.green(bmp.getPixel(x, y))
            return sum
        }
        val first = ink(h.screenNow())
        waitUntil(message = "the tiles are there") { h.renderPages(); h.controller.isRenderIdle }
        val page = ink(h.renderPages())
        assertTrue("there is a line", page > 0f)
        assertEquals("the same ink as on the page", page, first, 0.03f * page)
        lift(drawn.last())
        assertEquals("the pen that is still down adds nothing", letters + 1, h.count())
    }

    @Test
    fun whoClosesTheSelectionCanStillHaveTheLine() {
        open()
        write()
        catch()
        h.controller.clearSelection()
        assertEquals(letters, h.count())
        assertTrue(h.controller.canUndo.value)
        h.controller.undo()
        assertEquals(letters + 1, h.count())
    }

    @Test
    fun withNothingElseOnThePageUndoIsThereForTheLine() {
        open()
        PenHand.write(h.handle, word, 100f, 220f, SIZE)
        NativeEngine.pageRevision(h.handle)
        assertFalse(h.controller.canUndo.value)
        catch()
        assertTrue(h.controller.canUndo.value)
        h.controller.undo()
        assertEquals(letters + 1, h.count())
        undoLine()
        assertFalse(h.controller.canUndo.value)
    }

    /** From the next change on it has never been there. */
    @Test
    fun whateverIsDoneAfterwardsEndsIt() {
        open()
        write()
        fun ends(what: String, act: () -> Unit) {
            val before = ids()
            val where = bounds()
            catch()
            act()
            h.controller.clearSelection()
            h.controller.undo()
            assertEquals("$what is taken back", before, ids())
            assertEquals("$what is taken back", where, bounds())
            h.advance(1000)
        }
        ends("what was written on") { h.stroke(trace(300f, 400f, 380f, 400f)) }
        ends("what was deleted") { h.controller.deleteSelection() }
        ends("a colour") { h.controller.recolorSelection(0xFFE53935.toInt()) }
        val at = loop().last()
        val where = bounds()
        go(loop())
        h.advance(1070)
        for (p in trace(at.x, at.y, at.x, at.y + 100f)) move(p)
        lift(Pt(at.x, at.y + 100f))
        h.controller.undo()
        assertEquals("what was pulled along is where it was", where, bounds())
        assertEquals("and no line comes", letters, h.count())
    }

    @Test
    fun theSecondLineIsTheOneThatComesBack() {
        open()
        write()
        catch()
        h.advance(500)
        h.controller.clearSelection()
        val larger = loop(l = 70f, t = 170f, r = end + 30f, b = 254f)
        catch(larger)
        h.controller.undo()
        assertEquals(letters + 1, h.count())
        assertEquals("the larger one", 70f, bounds()[0], 2f)
        undoLine()
        assertTrue("and then the word", h.controller.canUndo.value)
        h.controller.undo()
        assertEquals(0, h.count())
    }

    @Test
    fun whoOnlyReadsHasNoLineToTakeBack() {
        open()
        write()
        catch()
        h.controller.readOnly = true
        h.controller.readOnly = false
        h.controller.undo()
        assertEquals("the word is taken back", 0, h.count())
    }

    // ------------------------------------------------------------------ hands and palms

    private fun at(p: Pt) = h.sx(p.x) to h.sy(p.y)

    @Test
    fun aPalmInTheMiddleOfItChangesNothing() {
        open()
        write()
        val before = bounds()
        val loop = loop()
        h.press(at(loop[0]).first, at(loop[0]).second, PointerKind.STYLUS, 0)
        for ((i, p) in loop.withIndex()) {
            h.advance(8)
            if (i == 30) h.press(1200f, 1100f, PointerKind.FINGER, 1)
            h.slide(at(p).first, at(p).second, 0)
        }
        h.advance(300)
        h.press(1300f, 1150f, PointerKind.FINGER, 2)
        h.advance(300)
        h.lift(2)
        h.advance(500)
        assertEquals(letters, sel.count)
        h.press(1300f, 1150f, PointerKind.FINGER, 2)
        val end = loop.last()
        for (p in trace(end.x, end.y, end.x + 50f, end.y + 100f)) { h.advance(8); h.slide(at(p).first, at(p).second, 0) }
        h.lift(1)
        h.lift(2)
        h.advance(20)
        h.lift(0)
        h.idle()
        assertEquals("it was pulled along", 100f, bounds()[1] - before[1], 6f)
        assertEquals(letters, sel.count)
        assertFalse(h.controller.input.isBusy)
        h.controller.undo()
        assertEquals(before, bounds())
    }

    @Test
    fun aFingerThatDrawsDoesItToo() {
        open()
        h.configure(settings = { it.copy(stylusSeen = false, fingerChosen = false) })
        assertTrue(h.controller.settings.fingersDraw)
        write()
        val loop = loop()
        h.press(at(loop[0]).first, at(loop[0]).second, PointerKind.FINGER, 0)
        for (p in loop) { h.advance(8); h.slide(at(p).first, at(p).second, 0) }
        h.advance(1080)
        assertEquals(letters, sel.count)
        // a second finger zooms nothing while the first one holds the word
        val scale = h.controller.viewport.scale
        h.press(1300f, 900f, PointerKind.FINGER, 1)
        h.advance(30)
        h.slide(1300f, 700f, 1)
        h.lift(1)
        h.lift(0)
        h.idle()
        assertEquals(scale, h.controller.viewport.scale, 0f)
        assertEquals(letters, h.count())
        assertFalse(h.controller.input.isBusy)
    }

    @Test
    fun whateverLiesInTheLineIsSelected() {
        open()
        val text = box(NativeEngine.KIND_TEXT, ElementJson.encodeToString(TextPayload.serializer(), TextPayload("Antwort")), 100f, 200f, 60f, 20f)
        val picture = image("p.png", Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }, 300f, 200f, 60f, 60f)
        for ((l, r, id) in listOf(Triple(85f, 180f, text), Triple(280f, 380f, picture))) {
            val around = PenHand.ellipse(l, 170f, r, 285f)
            go(around)
            h.advance(1080)
            lift(around.last())
            assertEquals(listOf(id), NativeEngine.selectionIds(h.handle).toList())
            assertEquals("no ink", 2, h.count())
            h.controller.clearSelection()
            h.advance(800)
        }
        write(100f, 420f)
        val half = PenHand.ellipse(100f + 0.55f * (end - 100f), 385f, end + 14f, 434f)
        go(half)
        h.advance(1080)
        lift(half.last())
        assertTrue("half a word: ${sel.count}", sel.count in 1 until letters)
        assertEquals("no ink", 2 + letters, h.count())
    }

    /** Whenever the pen is lifted, there is either the line or the selection, and undo leads to the line. */
    @Test
    fun liftedAtAnyMomentItIsOneOrTheOther() {
        open()
        for (rest in listOf(0L, 430L, 450L, 470L, 600L, 1000L, 1040L, 1050L, 1060L, 1100L, 1300L)) {
            write()
            val step = h.controller.history.latest
            val loop = loop()
            go(loop)
            h.advance(rest)
            lift(loop.last())
            val selected = sel.count
            assertTrue("$rest: ${h.count()} and $selected", h.count() == letters + 1 && selected == 0 || h.count() == letters && selected == letters)
            assertFalse(h.controller.isDrawing.value)
            if (selected > 0) h.controller.undo()
            assertEquals("$rest", letters + 1, h.count())
            val steps = h.controller.history.latest - step
            // at 450 ms it is just becoming a shape
            assertEquals("$rest", if (rest < 450L) 1 else if (rest > 450L) 2 else steps, steps)
            if (steps == 1) h.controller.undo() else undoLine()
            assertEquals("$rest", letters, h.count())
            h.controller.undo()
            assertEquals("$rest", 0, h.count())
            h.advance(1000)
        }
    }

    // ------------------------------------------------------------------ in every order

    private class State(val ids: List<Long>, val bounds: List<Float>)

    private fun state() = State(ids(), bounds())

    /** Words, scribbles, lines around them, the eraser, undo and redo as they come: every state between two steps comes back as it was. */
    @Test
    fun everythingInEveryOrderComesBack() {
        for (seed in 1L..12L) {
            open()
            inAnyOrder(Random(seed), seed)
            ShadowChoreographer.setPaused(false)
            val page = h.slot().id
            h.close()
            waitUntil(message = "given back") { h.advance(16); !app.pageStore.isOpen(page) }
            runBlocking { app.pageStore.awaitClosed() }
            harness = null
            app.db.close()
            setUp()
        }
    }

    private fun inAnyOrder(r: Random, seed: Long) {
        val c = h.controller
        // what there was after each step, and the step we are at
        val states = arrayListOf(state())
        var at = 0

        fun same(what: String) {
            val now = state()
            assertEquals("$seed: $what, step $at", states[at].ids, now.ids)
            assertEquals("$seed: $what, step $at", states[at].bounds, now.bounds)
        }

        fun back() {
            c.undo()
            at--
            same("back")
        }

        /** [act] has gone some steps: those in between are looked at on the way back. */
        fun gone(what: String, act: () -> Unit) {
            val before = c.history.latest
            act()
            val steps = c.history.latest - before
            if (steps == 0) return same(what)
            while (states.lastIndex > at) states.removeAt(states.lastIndex)
            val now = state()
            val between = ArrayList<State>()
            repeat(steps - 1) { c.undo(); between.add(0, state()) }
            repeat(steps - 1) { c.redo() }
            states += between
            states += now
            at = states.lastIndex
            same(what)
        }

        repeat(16) {
            val y = 150f + 60f * r.nextInt(8)
            when (r.nextInt(8)) {
                0, 1 -> gone("write") { write(100f, y) }
                2, 3 -> gone("scratch") {
                    val way = scratch.map { it.copy(y = it.y + y - 220f) }
                    go(way)
                    lift(way.last())
                }
                4 -> {
                    val around = loop(t = y - 30f, b = y + 14f)
                    val pull = r.nextBoolean()
                    val end = around.last().let { if (pull) Pt(it.x + 40f, it.y + 30f) else it }
                    gone("loop") {
                        go(around)
                        h.advance(1070)
                        if (pull) for (p in trace(around.last().x, around.last().y, end.x, end.y)) move(p)
                        lift(end)
                    }
                    if (c.input.holdsLoop) gone("the line of the loop") { c.undo() }
                }
                5 -> {
                    tools { it.copy(active = Tool.ERASER) }
                    gone("erase") { h.stroke(trace(95f, y - 5f, 150f, y - 5f)) }
                    tools { it.copy(active = Tool.PEN) }
                }
                6 -> gone("line") { h.stroke(trace(300f, y, 350f, y)) }
                else -> repeat(1 + r.nextInt(5)) {
                    if (r.nextInt(3) > 0) {
                        if (at > 0) back() else assertFalse(c.canUndo.value)
                    } else if (at < states.lastIndex) {
                        c.redo()
                        at++
                        same("again")
                    } else {
                        assertFalse(c.canRedo.value)
                    }
                }
            }
            h.advance(if (r.nextInt(3) == 0) r.nextInt(200).toLong() else 800L)
        }
        while (at > 0) back()
        assertFalse(c.canUndo.value)
    }
}
