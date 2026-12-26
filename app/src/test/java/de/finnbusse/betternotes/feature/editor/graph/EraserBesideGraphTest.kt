package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import java.util.concurrent.Executor
import org.junit.After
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
 * While the eraser is on its way something else becomes a step of undo on the same page. Each of them is one,
 * and undo takes all of them back: no stroke that was erased stays away.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
internal class EraserBesideGraphTest : KnobPage() {
    private var other: CanvasHarness? = null
    private val graphs get() = h.controller.graphs

    @After
    fun closeOther() {
        other?.close()
    }

    /** Everything on the page, from the bottom up. */
    private fun ids(): List<Long> = NativeEngine.elementIds(h.handle).toList()

    /** A page with three strokes in a row below the graph that nobody can undo any more: it was closed since, and opened again. */
    private fun openPage() {
        open()
        frame(1000)
        STROKES.forEach { h.stroke(trace(it, Y - 20f, it, Y + 20f)) }
        // the harness dates the strokes it writes ahead of the clock
        h.advance(9000)
        rest()
        ShadowChoreographer.setPaused(false)
        val page = h.slot().id
        h.close()
        waitUntil(message = "the page is closed") { h.advance(16); !app.pageStore.isOpen(page) }
        harness = null
        harness = CanvasHarness(app, docId, waitForPage = false)
        ShadowChoreographer.setPaused(true)
        waitUntil(message = "the page") { h.advance(16); h.slot().engine != null && knobs.spotsOf(h.slot()).size == 2 }
        h.advance(1000)
        rest()
        assertFalse("nothing to undo", h.controller.canUndo.value)
    }

    private fun CanvasHarness.takeEraser() {
        controller.updateTools { it.copy(active = Tool.ERASER, eraserMode = EraserMode.STROKE, eraserRadius = 4f) }
        idle()
    }

    private var at = 0f

    private fun CanvasHarness.eraseFrom(x: Float) {
        at = x
        press(sx(x), sy(Y), PointerKind.STYLUS)
    }

    private fun CanvasHarness.eraseTo(x: Float) {
        while (at < x) {
            at = minOf(at + 4f, x)
            slide(sx(at), sy(Y))
            h.advance(8)
        }
    }

    /** Undo until there is nothing any more: the page after each step. */
    private fun allUndone(): List<List<Long>> = buildList {
        while (h.controller.canUndo.value) {
            assertTrue("undo ends", size < 20)
            h.controller.undo()
            h.idle()
            add(ids())
        }
    }

    /** Undo goes back over [pages], and nothing is left that the engine alone knows of. */
    private fun assertGoesBackOver(vararg pages: List<Long>) {
        val last = ids()
        assertEquals(pages.toList(), allUndone())
        assertFalse("the page has a step nobody can take back", NativeEngine.canUndo(h.handle))
        while (h.controller.canRedo.value) { h.controller.redo(); h.idle() }
        assertEquals("and forth again", last, ids())
        assertFalse(NativeEngine.canRedo(h.handle))
    }

    @Test
    fun aGraphThatIsInsertedMeanwhileIsAStepOfItsOwn() {
        openPage()
        val before = ids()
        h.press(h.sx(200f + T), h.sy(300f + .5f * T))
        h.advance(40)
        h.lift()
        h.idle()
        frame(400)
        rest()
        assertNotNull("open", graphs.session)
        graphs.session!!.press("+ 1")
        frame(300)
        h.takeEraser()
        h.eraseFrom(50f)
        h.eraseTo(110f)
        val two = ids()
        assertEquals("two strokes are erased", before.size - 2, two.size)
        assertTrue(graphs.insert())
        val changed = ids()
        // so fast that the third stroke lies between two events
        h.slide(h.sx(170f), h.sy(Y))
        h.lift()
        rest()
        assertEquals("the eraser goes on from where it was", changed.size - 1, ids().size)
        assertGoesBackOver(changed, two, before)
    }

    @Test
    fun aGraphThatIsInsertedBeforeAnythingIsErasedChangesNothingAboutTheEraser() {
        openPage()
        val before = ids()
        h.press(h.sx(200f + T), h.sy(300f + .5f * T))
        h.advance(40)
        h.lift()
        h.idle()
        frame(400)
        rest()
        graphs.session!!.press("+ 1")
        frame(300)
        h.takeEraser()
        h.eraseFrom(30f)
        h.eraseTo(42f)
        assertTrue(graphs.insert())
        val changed = ids()
        h.eraseTo(150f)
        h.lift()
        rest()
        assertEquals("all three in one step", changed.size - 3, ids().size)
        assertGoesBackOver(changed, before)
    }

    /** What the knobs of a canvas ask of the engine waits here. */
    private class Waiting : Executor {
        private val work = ArrayList<Runnable>()
        var isHeld = true
        override fun execute(r: Runnable) = if (isHeld) synchronized(work) { work += r } else r.run()

        fun letGo() {
            isHeld = false
            synchronized(work) { work.toList().also { work.clear() } }.forEach { Thread(it).apply { start(); join() } }
        }
    }

    /** The engine is slow from here on. */
    private fun holdWork(): Waiting {
        val waiting = Waiting()
        for (n in listOf("errands", "drawings")) {
            val o = KnobGuest::class.java.getDeclaredField(n).apply { isAccessible = true }.get(knobs)!!
            o.javaClass.getDeclaredField("background").apply { isAccessible = true }.set(o, waiting)
        }
        return waiting
    }

    /** A value is let go and not yet ink when the pen comes with the eraser on [canvas]. */
    private fun valueAndEraser(canvas: () -> CanvasHarness) {
        openPage()
        val before = ids()
        val on = canvas()
        take(ticks = 1f)
        assertTrue("pulled", knobs.isPulled)
        val waiting = holdWork()
        h.lift()
        on.takeEraser()
        on.eraseFrom(50f)
        val changed = ids()
        assertEquals("the value is ink before anything is erased", 2.5f, value(), .11f)
        on.eraseTo(110f)
        waiting.letGo()
        h.idle()
        on.eraseTo(150f)
        on.lift()
        rest()
        assertEquals("all three in one step", changed.size - 3, ids().size)
        assertGoesBackOver(changed, before)
        allUndone()
        assertEquals(1.5f, value(), 0f)
    }

    @Test
    fun aValueThatIsOnItsWayToThePageIsThereBeforeTheEraser() = valueAndEraser { h }

    @Test
    fun aValueThatIsOnItsWayIsThereBeforeTheEraserOfTheOtherHalf() = valueAndEraser { openAgain().also { other = it } }

    @Test
    fun aFingerLetsAKnobGoWhileTheOtherWindowErases() {
        openPage()
        val before = ids()
        val o = openAgain().also { other = it }
        o.takeEraser()
        take(ticks = 1f)
        o.eraseFrom(50f)
        frame()
        assertTrue("another window has a pen of its own", knobs.isPulled)
        o.eraseTo(110f)
        val two = ids()
        h.lift()
        h.idle()
        o.eraseTo(150f)
        o.lift()
        rest()
        assertEquals(2.5f, value(), .11f)
        val steps = allUndone()
        assertEquals("two strokes, the value, one stroke", 3, steps.size)
        assertEquals(two, steps[1])
        assertEquals(before, steps[2])
        assertFalse(NativeEngine.canUndo(h.handle))
    }

    @Test
    fun undoInTheOtherHalfTakesBackWhatTheEraserHasDoneSoFar() {
        openPage()
        val o = openAgain().also { other = it }
        h.stroke(trace(300f, Y - 20f, 300f, Y + 20f))
        h.advance(9000)
        rest()
        val before = ids()
        o.takeEraser()
        o.eraseFrom(50f)
        o.eraseTo(110f)
        assertEquals(before.size - 2, ids().size)
        h.controller.undo()
        h.idle()
        assertEquals("both are there again, and so is the stroke before", before, ids())
        o.eraseTo(150f)
        o.lift()
        rest()
        assertEquals(before.size - 1, ids().size)
        assertGoesBackOver(before, before.dropLast(1))
    }

    private companion object {
        /** A tick of the axes. */
        const val T = GraphSession.CENTIMETRE
        const val Y = 500f
        val STROKES = listOf(60f, 100f, 140f)
    }
}
