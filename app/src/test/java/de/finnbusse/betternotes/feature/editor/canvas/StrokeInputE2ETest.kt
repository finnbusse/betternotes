package de.finnbusse.betternotes.feature.editor.canvas

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * The pen sends several events per frame. Every sample reaches the engine with its event; what the
 * ink looks like, and where the pen will be, is worked out once for each frame.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class StrokeInputE2ETest : BackdropCanvas() {
    /** The events of one stroke after the pen touched down at the first point: ms since the last, samples. */
    private class Recorded(val down: Pt, val moves: List<Pair<Long, List<Pt>>>)

    /** Writing as a pen reports it: uneven steps, some samples twice, a varying number per event. */
    private fun record(random: Random, x0: Float, y0: Float, events: Int = 60): Recorded {
        var x = x0
        var y = y0
        var angle = random.nextFloat() * 6f
        fun next(): Pt {
            angle += random.nextFloat() - 0.45f
            if (random.nextInt(10) != 0) { x += cos(angle) * 2.2f; y += sin(angle) * 2.2f }
            return Pt(x, y, 0.2f + 0.7f * random.nextFloat(), random.nextFloat())
        }
        val down = next()
        return Recorded(down, List(events) { 4L + random.nextInt(3) to List(1 + random.nextInt(3)) { next() } })
    }

    private fun play(stroke: Recorded, afterEvent: (Int) -> Unit = {}) {
        h.pen(MotionEvent.ACTION_DOWN, stroke.down)
        stroke.moves.forEachIndexed { i, (gap, samples) ->
            h.advance(gap)
            h.pen(MotionEvent.ACTION_MOVE, *samples.toTypedArray())
            afterEvent(i)
        }
    }

    private fun lift(stroke: Recorded) {
        h.advance(4)
        h.pen(MotionEvent.ACTION_UP, stroke.moves.last().second.last())
        h.idle()
    }

    @Test
    fun thePenIsAskedAheadOncePerFrame() {
        configure(app, { it.copy(motionPrediction = true) })
        openNotebook(PaperColors.WHITE)
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.FOUNTAIN, holdToShape = false).withPen(PenConfig(black, 2f)) }
        val ahead = StraightAhead(h, 30f, 10f).apply { install() }
        val stroke = record(Random(5), 200f, 200f)
        var frames = 0
        play(stroke) { i ->
            if (i % 4 == 3) {
                h.renderOverlay()
                h.renderOverlay() // drawn again for another reason: nothing new to ask for
                frames++
            }
        }
        lift(stroke)
        assertEquals(15, frames)
        assertEquals("predictions for ${stroke.moves.size} events in $frames frames", frames, ahead.asked)
    }

    @Test
    fun theCommittedLineIsTheSameHoweverManyFramesAreDrawn() {
        configure(app, { it.copy(motionPrediction = true) })
        openNotebook(PaperColors.WHITE)
        val reference = NativeEngine.pageOpen(File(app.context.cacheDir, "reference.bnp").path)
        val random = Random(17)
        try {
            for ((i, style) in (PenStyle.entries + PenStyle.entries + null + null).withIndex()) {
                val width = if (style == null) 14f else 1f + i % 4
                tools { t ->
                    val pen = t.copy(active = Tool.PEN, holdToShape = false, highlighterStraighten = false, adaptInk = true)
                    if (style == null) pen.copy(active = Tool.HIGHLIGHTER, highlighterColor = 0xFFFFE14D.toInt(), highlighterWidth = width)
                    else pen.copy(penStyle = style).withPen(PenConfig(black, width))
                }
                StraightAhead(h, 40f, -25f).install()
                val stroke = record(random, 100f + 40f * (i % 5), 100f + 60f * (i / 2))
                val every = 1 + i % 5
                play(stroke) { if (it % every == 0) h.renderOverlay() }
                lift(stroke)

                // the same samples with geometry for each event, as the engine can do it, too
                val brush = when (style) {
                    PenStyle.FOUNTAIN -> NativeEngine.BRUSH_FOUNTAIN
                    PenStyle.BALLPOINT -> NativeEngine.BRUSH_BALLPOINT
                    PenStyle.FELT -> NativeEngine.BRUSH_FELT
                    PenStyle.PENCIL -> NativeEngine.BRUSH_PENCIL
                    null -> NativeEngine.BRUSH_HIGHLIGHTER
                }
                val s = NativeEngine.strokeBegin(reference, brush, if (style == null) 0xFFFFE14D.toInt() else black, width, app.settings.settings.value.pressureSensitivity, 0, 1)
                var t = 0L
                fun add(samples: List<Pt>) {
                    val floats = FloatArray(samples.size * 5)
                    samples.forEachIndexed { k, p ->
                        // through the view and back, as the events go
                        val x = h.controller.toPageX(h.slot(), h.sx(p.x))
                        val y = h.controller.toPageY(h.slot(), h.sy(p.y))
                        floatArrayOf(x, y, p.pressure, p.tilt, (t - samples.size + 1 + k).toFloat()).copyInto(floats, k * 5)
                    }
                    NativeEngine.strokeAdd(s, floats, samples.size, floatArrayOf(9f, 9f, 0.5f, 0f, 900f), 1)
                }
                add(listOf(stroke.down))
                for ((gap, samples) in stroke.moves) { t += gap; add(samples) }
                NativeEngine.strokeEnd(s, FloatArray(4))

                for (layer in listOf(NativeEngine.LAYER_INK, NativeEngine.LAYER_HIGHLIGHT)) {
                    assertArrayEquals("stroke $i ($style), layer $layer", NativeEngine.exportOutlines(reference, layer), NativeEngine.exportOutlines(h.handle, layer))
                }
            }
            assertEquals(10, h.count())
        } finally {
            NativeEngine.pageClose(reference)
        }
    }

    // ------------------------------------------------------------------ hold for shape

    private val overlay: View get() = h.view.getChildAt(1)

    /** Draws a rough line with an event every 4 ms and leaves the pen where it ends. */
    private fun roughLine() {
        h.pen(MotionEvent.ACTION_DOWN, Pt(100f, 200f))
        for (i in 1..60) {
            h.advance(4)
            h.pen(MotionEvent.ACTION_MOVE, Pt(100f + i * 3f, 200f + 2f * sin(i * 0.2f)))
        }
        overlay.draw(android.graphics.Canvas(h.blank()))
    }

    @Test
    fun aPenHeldStillMakesAShapeAtTheSameMomentAsEver() {
        openNotebook(PaperColors.WHITE)
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.BALLPOINT, holdToShape = true).withPen(PenConfig(black, 2f)) }
        roughLine()
        assertFalse(overlay.isDirty)
        var waited = 0
        while (!overlay.isDirty && waited < 2_000) { h.advance(1); waited++ }
        assertEquals("ms after the last event", 460, waited)
        h.pen(MotionEvent.ACTION_UP, Pt(280f, 200f))
        h.idle()
        // it was made a clean line: two points instead of a wave
        val outline = NativeEngine.exportOutlines(h.handle, NativeEngine.LAYER_INK)
        assertTrue("${outline.size} bytes", outline.size < 600)
    }

    @Test
    fun theTimerThatWatchesARestingPenIsSetOnceAndNotWithEveryEvent() {
        openNotebook(PaperColors.WHITE)
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.BALLPOINT, holdToShape = true).withPen(PenConfig(black, 2f)) }
        h.advance(5_000)
        h.pen(MotionEvent.ACTION_DOWN, Pt(100f, 200f))
        val timers = HashSet<Long>()
        val start = SystemClock.uptimeMillis()
        for (i in 1..250) {
            h.advance(4)
            h.pen(MotionEvent.ACTION_MOVE, Pt(100f + i, 200f))
            timers += holdTimers()
        }
        val seconds = (SystemClock.uptimeMillis() - start) / 1000f
        assertTrue("${timers.size} timers for 250 events in $seconds s", timers.size in 1..3)
        h.pen(MotionEvent.ACTION_UP, Pt(350f, 200f))
        h.idle()
        assertEquals("gone with the stroke", emptyList<Long>(), holdTimers())
    }

    /** When the timers of the canvas input that wait in the main thread's queue are due (uptime ms). */
    private fun holdTimers(): List<Long> {
        val due = ArrayList<Long>()
        val waiting = Regex("""when=\+(?:(\d+)s)?(\d+)ms .*CanvasInput""")
        Looper.getMainLooper().dump({ line -> waiting.find(line)?.let { due += SystemClock.uptimeMillis() + it.groupValues[1].ifEmpty { "0" }.toLong() * 1000 + it.groupValues[2].toLong() } }, "")
        return due
    }
}
