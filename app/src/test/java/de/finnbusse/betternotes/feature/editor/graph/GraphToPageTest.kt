package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A graph is selected and pulled to another page: it is a graph there, with its sliders, whatever was selected of it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class GraphToPageTest : KnobPage() {
    private val sel get() = h.controller.selectionState

    /** On each page the letters of the sliders that can be pulled. */
    private fun pullable(): List<String> = h.controller.slots.map { slot ->
        val page = h.controller.loadNow(slot)!!.handle
        KnobSpot.read(NativeEngine.plotKnobs(page)).filter { it.isPullable && NativeEngine.plotAt(page, it.askX, it.askY, 0f, FloatArray(11)) != null }
            .map { it.letter }.sorted().joinToString("")
    }

    /** Selects what lies between [left] and [right] (pt), and pulls the middle of that to ([toX], [toY]) of the next page. */
    private fun pullToNext(left: Float, right: Float, toX: Float, toY: Float) {
        val vp = h.controller.viewport
        vp.place(vp.clampScale(0.6f * dp), vp.layout.centerX(1), vp.layout.top(1), vp.focusX, vp.height / 2f)
        h.controller.onViewportChanged()
        tools { it.copy(active = Tool.LASSO) }
        waitUntil(message = "the next page") { h.advance(16); h.slot(1).engine != null }
        assertTrue(NativeEngine.selectRect(h.handle, left, 0f, right, 842f, NativeEngine.KIND_ALL, FloatArray(4)) > 0)
        sel.refresh(h.slot(), changed = false)
        rest()
        frame(1000)
        val b = sel.bounds
        val (mx, my) = (b[0] + b[2]) / 2 to (b[1] + b[3]) / 2
        // where nothing of it can be taken by itself
        touch(mx, my)
        pull(0f, 9 * dp, steps = 2)
        assertTrue("it hangs on the finger", sel.transforming)
        pull(h.sx(toX, 1) - x, h.sy(toY, 1) - y, steps = 10)
        h.lift()
        waitUntil(message = "it has arrived") { h.advance(16); !h.controller.travel.isSeen && !h.controller.makeRoom.isBusy }
        rest()
    }

    private fun arrivedBack() {
        waitUntil(message = "it is back") { h.advance(16); !h.controller.makeRoom.isBusy }
        rest()
    }

    @Test
    fun aGraphArrivesWithItsSlidersAlive() {
        open(paper = PaperColors.WHITE)
        val before = bytes()
        pullToNext(0f, 595f, 280f, 300f)
        assertEquals("the graph and its sliders", listOf("", "ab"), pullable())
        assertEquals("nothing is left", 0, NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL))
        assertEquals(1, h.controller.selectionState.slot?.index)
        h.controller.clearSelection()
        rest()
        // it is one graph with its functions, and the slider can be pulled
        val knob = knobs.spotsOf(h.slot(1)).single { it.letter == 'a' }
        val text = NativeEngine.plotAt(h.slot(1).engine!!.handle, knob.askX, knob.askY, 0f, FloatArray(11))!!
        assertNotNull(GraphInk.read(text))
        assertTrue(text, "a*x^(2)-2" in text && "b*x" in text)
        frame(1000)
        x = h.sx(knob.x, 1)
        y = h.sy(knob.y, 1)
        h.press(x, y)
        frame()
        pull(9 * dp, steps = 3)
        pull(-2 * tick)
        assertTrue("it hangs on the finger", knobs.isPulled)
        h.lift()
        rest()
        val value = NativeEngine.plotKnobs(h.slot(1).engine!!.handle).toList().chunked(11).single { it[0].toInt().toChar() == 'a' }[1]
        assertTrue("$value", value < 1f)
        undo()
        arrivedBack()
        undo()
        arrivedBack()
        assertEquals(listOf("ab", ""), pullable())
        assertArrayEquals("one undo brings all of it back", before, bytes())
        h.controller.redo()
        arrivedBack()
        assertEquals("and redo takes all of it there again", listOf("", "ab"), pullable())
        assertEquals(0, NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL))
    }

    /** The sliders alone are ordinary ink on another page, as when room is made between them; undo makes them sliders again. */
    @Test
    fun whatWasSelectedOfItGoesAndNothingElse() {
        open()
        val before = bytes()
        val all = NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL)
        pullToNext(320f, 595f, 300f, 300f)
        assertEquals(listOf("", ""), pullable())
        val there = NativeEngine.pageElementCount(h.slot(1).engine!!.handle, NativeEngine.KIND_ALL)
        assertTrue("$there of $all", there in 1 until all)
        assertEquals("no element is missing", all, there + NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_ALL))
        undo()
        arrivedBack()
        assertEquals(listOf("ab", ""), pullable())
        assertArrayEquals(before, bytes())
    }
}
