package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Picture
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.newNotebook
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What an event of the pen and a frame of the canvas cost on a page without a graph, and with twenty that are ink. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class GraphCostsTest {
    private lateinit var app: AppContainer
    private var harness: CanvasHarness? = null
    private val h get() = harness!!
    private val picture = Picture()
    private val report = StringBuilder()
    private var lines = 0

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        harness = CanvasHarness(app, newNotebook(app).id)
        h.advance(16)
    }

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    private fun settled() {
        waitUntil(message = "the page is drawn") {
            h.advance(16)
            h.renderPages()
            h.controller.isRenderIdle
        }
    }

    private fun List<Long>.ms(share: Double) = sorted()[((size - 1) * share).toInt()] / 1e6

    private fun say(what: String, times: List<Long>): Double {
        report.append("%-62s %4d  median %.3f ms  95 %% %.3f ms\n".format(what, times.size, times.ms(0.5), times.ms(0.95)))
        return times.ms(0.5)
    }

    private inline fun timed(times: MutableList<Long>, act: () -> Unit) {
        val from = System.nanoTime()
        act()
        times += System.nanoTime() - from
    }

    private fun frame(times: MutableList<Long>) = timed(times) {
        val canvas = picture.beginRecording(h.view.width, h.view.height)
        h.controller.renderer.drawPages(canvas)
        h.controller.renderer.drawOverlay(canvas)
        picture.endRecording()
    }

    /** A pen writes ten lines, with a frame after each of its events; then a finger moves the page. Returns the medians. */
    private fun measure(page: String): List<Double> {
        val pen = ArrayList<Long>()
        val frames = ArrayList<Long>()
        val touches = ArrayList<Long>()
        val scrolled = ArrayList<Long>()
        val strokes = h.count(NativeEngine.KIND_STROKE)
        val top = h.controller.viewport.ty
        var way = 0f
        repeat(ROUNDS) { round ->
            val y = 60f + round * 24f + lines++ % 3 * 6f
            fun at(i: Int) = Pt(60f + i * 1.2f, y + 6f * sin(i / 5f))
            val events = if (round < WARM) ArrayList() else pen
            h.pen(MotionEvent.ACTION_DOWN, at(0))
            for (i in 1..80) {
                h.advance(8)
                timed(events) { h.pen(MotionEvent.ACTION_MOVE, at(4 * i), at(4 * i + 1), at(4 * i + 2), at(4 * i + 3)) }
                frame(if (round < WARM) ArrayList() else frames)
            }
            h.pen(MotionEvent.ACTION_UP, at(324))
            settled()
        }
        assertEquals("$page: it has written", strokes + ROUNDS, h.count(NativeEngine.KIND_STROKE))
        h.advance(3000)
        repeat(6) { round ->
            val x = h.view.width / 2f
            val from = h.view.height * if (round % 2 == 0) 0.7f else 0.3f
            val by = if (round % 2 == 0) -6f else 6f
            h.press(x, from)
            for (i in 1..60) {
                h.advance(8)
                timed(if (round < 2) ArrayList() else touches) { h.slide(x, from + i * by) }
                frame(if (round < 2) ArrayList() else scrolled)
            }
            way = maxOf(way, abs(h.controller.viewport.ty - top))
            h.lift()
            h.advance(1500)
            settled()
        }
        assertTrue("$page: it has scrolled, $way", way > 100f)
        return listOf(
            say("$page: an event of the pen", pen), say("$page: a frame while writing", frames),
            say("$page: an event of a finger that scrolls", touches), say("$page: a frame while scrolling", scrolled),
        )
    }

    @Test
    fun twentyFinishedGraphsAreInkLikeAnyOther() {
        RealInk.lectureNotes(h.handle)
        h.controller.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), 1)
        settled()
        // the first times are those of code that was never run
        measure("")
        report.clear()
        val without = measure("no graph")
        for (i in 0 until 20) {
            val x = 60f + i % 4 * 140f
            val y = 380f + i / 4 * 95f
            val spec = """
                origin $x $y
                ticks 14 14
                units 1 1
                area ${x - 40} ${y - 40} ${x + 45} ${y + 40}
                let a 1.5
                axes ff1f1f1f 0.6
                graph ff1b4fd8 1.2 solid a*x^(2)-2
                slider ff1f1f1f 1.2 a -2 2 1 ${x + 70} $y
            """.trimIndent() + "\n"
            val d = FloatArray(4)
            assertTrue(NativeEngine.plotCommit(h.handle, spec, 1L + i, d) > 0)
            h.controller.applied(h.slot(), d, 1)
        }
        settled()
        h.advance(500)
        val with = measure("twenty graphs with sliders")
        assertEquals("they are known, and wait for a finger", 20, h.controller.knobs.spotsOf(h.slot()).size)
        File("build/outputs/roborazzi").mkdirs()
        File("build/outputs/roborazzi/graph_costs.txt").writeText(report.toString())
        for (i in without.indices) assertTrue("$report", with[i] < without[i] * 2 + 0.3)
    }

    private companion object {
        const val ROUNDS = 12
        const val WARM = 4
    }
}
