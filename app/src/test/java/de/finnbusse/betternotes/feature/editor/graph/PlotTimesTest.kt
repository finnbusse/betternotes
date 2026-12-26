package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Picture
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import java.io.File
import java.util.concurrent.Executor
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** What a frame of the glide costs: on the thread of the canvas, and on the one that asks the engine. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlotTimesTest {
    private val page = TestPlotCanvas()
    private val guests = PageGuests({ false }, { page.redraws++ })
    private val picture = Picture()
    private val away = ArrayList<Long>()

    /** Works at once, and notes how long that takes. */
    private val timed = Executor { job ->
        val from = System.nanoTime()
        job.run()
        away += System.nanoTime() - from
    }

    @Before
    fun setUp() = warmUpNativeGraphics()

    /** Lets the curve glide to and fro between two terms; the times of its frames in ms: here, and away. */
    private fun glide(first: String, more: String, less: String, rounds: Int): Pair<List<Double>, List<Double>> {
        val session = testSession().press(first)
        assertNotNull("$first can be drawn", (session.lines.first() as GraphLine.Function).term)
        val g = PlotGuest(session, page, MeasurePillState(), PLAIN, background = timed, main = AtOnce)
        guests.add(g)
        g.sync()
        page.frames(guests)
        val here = ArrayList<Double>()
        val there = ArrayList<Double>()
        repeat(rounds) { round ->
            session.press(if (round % 2 == 0) more else less)
            away.clear()
            g.sync()
            while (page.frameAsked) {
                page.frameAsked = false
                page.now += 16
                away.clear()
                val from = System.nanoTime()
                if (guests.step(0.016f)) page.frameAsked = true
                val canvas = picture.beginRecording(2560, 1600)
                guests.draw(canvas)
                picture.endRecording()
                // both threads are one here: what the engine did in between is taken off
                val all = System.nanoTime() - from
                if (round < rounds / 3 || away.isEmpty()) continue
                here += (all - away.sum()) / 1e6
                there += away.sum() / 1e6
            }
        }
        guests.remove(g)
        return here to there
    }

    private fun List<Double>.at(share: Double) = sorted()[(share * (size - 1)).toInt()]

    @Test
    fun aFrameOfTheGlideTakesLittleTime() {
        val report = StringBuilder()
        var worst = 0.0
        val terms = listOf(
            "x² to x² − 3" to Triple("x²", "− 3", "⌫ ⌫"),
            "sin(x) to sin(x) + 1" to Triple("sin x )", "+ 1", "⌫ ⌫"),
            "as many sin(1000x) as can be typed" to Triple("sin 1 0 0 0 x ) + ".repeat(45) + "x", "+ 1", "⌫ ⌫"),
        )
        for ((name, keys) in terms) {
            // a frame of the wild one takes the engine a long time
            val rounds = if (keys === terms.last().second) 6 else 60
            val (here, there) = glide(keys.first, keys.second, keys.third, rounds)
            assertTrue("$name: ${here.size} frames", here.size > 8 * rounds / 2)
            report.append(
                "%-36s %4d frames, main thread %.2f ms (95 %%: %.2f), engine and paths %.2f ms (95 %%: %.2f)\n"
                    .format(name, here.size, here.at(0.5), here.at(0.95), there.at(0.5), there.at(0.95)),
            )
            worst = maxOf(worst, here.at(0.5))
        }
        File("build/outputs/roborazzi").mkdirs()
        File("build/outputs/roborazzi/plot_glide_times.txt").writeText(report.toString())
        // a tablet is up to four times as slow, a frame has 8.3 ms and the ink wants most of them
        assertTrue("$report", worst * 4 < 2)
    }
}
