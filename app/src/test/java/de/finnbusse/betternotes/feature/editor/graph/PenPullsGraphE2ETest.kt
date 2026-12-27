package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PenHand
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.newNotebook
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.testing.HandLettering
import java.time.Duration
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What the pen has encircled goes to the next page, where a graph with sliders is it, or stands beside it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-mdpi")
internal class PenPullsGraphE2ETest : KnobPage() {
    private val c get() = h.controller
    private val count get() = c.selectionState.count

    /** The lower part of the first page and the upper one of the next, and the pen. */
    private fun look() {
        val vp = c.viewport
        vp.place(vp.clampScale(0.9f * dp), vp.layout.centerX(1), vp.layout.top(1), vp.focusX, vp.height * 0.62f)
        c.onViewportChanged()
        tools { it.copy(active = Tool.PEN).withPen(PenConfig(0xFF1F1F1F.toInt(), 1.4f)) }
        waitUntil(message = "the next page") { h.advance(16); h.slot(1).engine != null }
        h.advance(20_000)
    }

    private fun encircle(l: Float, t: Float, r: Float, b: Float): List<Pt> {
        val line = PenHand.ellipse(l, t, r, b, points = 120)
        x = h.sx(line[0].x)
        y = h.sy(line[0].y)
        h.press(x, y, PointerKind.STYLUS)
        for (p in line.drop(1)) {
            h.advance(8)
            x = h.sx(p.x)
            y = h.sy(p.y)
            h.slide(x, y)
        }
        h.advance(1_070)
        return line
    }

    /** On to the next page, and there the pen is lifted. */
    private fun pullOver() {
        val from = y
        val to = h.sy(150f, 1)
        for (i in 1..20) {
            y = from + (to - from) * i / 20
            h.slide(x, y)
            h.advance(8)
        }
        h.lift()
        settle()
    }

    private fun settle() {
        waitUntil(message = "it is there") { h.advance(16); !c.travel.isSeen && !c.makeRoom.isBusy }
        rest()
    }

    private fun back() {
        undo()
        settle()
    }

    private fun again() {
        c.redo()
        settle()
    }

    private fun counts() = c.slots.map { NativeEngine.pageElementCount(c.loadNow(it)!!.handle, NativeEngine.KIND_ALL) }

    /** The sliders that can be pulled on each page. */
    private fun sliders(): List<String> = c.slots.map { ps ->
        KnobSpot.read(NativeEngine.plotKnobs(c.loadNow(ps)!!.handle)).filter { it.isPullable }.map { it.letter }.sorted().joinToString("")
    }

    @Test
    fun aGraphGoesWithItsSliders() {
        open(spec = spec(y = 640f))
        val before = bytes()
        look()
        val all = counts()[0]
        encircle(75f, 505f, 540f, 770f)
        assertEquals(all, count)
        pullOver()
        assertEquals(listOf("", "ab"), sliders())
        back()
        assertEquals(listOf("ab", ""), sliders())
        assertArrayEquals("one undo brings all of it back", before, bytes())
        again()
        assertEquals(listOf("", "ab"), sliders())
        back()
        assertArrayEquals(before, bytes())
    }

    /** The line goes over the knob of a slider: the pen writes, and pulls no knob. */
    @Test
    fun aLineOverAKnobPullsNoKnob() {
        open(spec = spec(y = 640f))
        look()
        val all = counts()[0]
        val was = value('a')
        val k = knob('a')
        // its right side is where the knob is, as far as that is from its middle
        val half = (k.x - LEFT) / (1 + sqrt(1 - ((k.y - MIDDLE) / HIGH).pow(2)))
        val line = encircle(LEFT, MIDDLE - HIGH, LEFT + 2 * half, MIDDLE + HIGH)
        assertTrue("over the knob", line.minOf { hypot(it.x - k.x, it.y - k.y) } < k.radius)
        assertEquals(was, value('a'), 0f)
        assertTrue("and the graph is caught", count > 0)
        pullOver()
        assertEquals("nothing is lost", all, counts().sum())
        back()
        assertEquals(was, value('a'), 0f)
        assertEquals(listOf("ab", ""), sliders())
    }

    /** While a new graph is typed on the page, a word beside it goes to the next one. */
    @Test
    fun besideAGraphThatIsBeingTyped() {
        docId = newNotebook(app).id
        runBlocking { app.pages.addPage(docId) }
        harness = CanvasHarness(app, docId)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val n = PenHand.write(h.handle, "Kraft", 300f, 760f, 13f).size
        c.applied(h.slot(), floatArrayOf(280f, 700f, 400f, 790f), n)
        c.scope.launch { c.graphDesk.start(barBottom = 0f, isNarrow = false) }
        waitUntil(message = "the keyboard") { h.advance(16); c.graphs.session != null }
        c.graphs.session!!.press("0 , 5 x + 1")
        frame(300)
        look()
        encircle(286f, 730f, 314f + HandLettering.width("Kraft", 13f), 774f)
        assertEquals(n, count)
        pullOver()
        assertTrue("the word is on the next page: ${counts()}", counts()[1] >= n)
        repeat(3) { back() }
        repeat(3) { again() }
        assertTrue("and there it is after all of it: ${counts()}", counts()[1] >= n)
    }

    private companion object {
        /** A line around the graph: its left end, its middle and half its height. */
        const val LEFT = 75f
        const val MIDDLE = 637f
        const val HIGH = 132f
    }
}
