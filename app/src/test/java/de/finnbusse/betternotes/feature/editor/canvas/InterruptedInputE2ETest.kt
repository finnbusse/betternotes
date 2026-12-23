package de.finnbusse.betternotes.feature.editor.canvas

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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The pen does not always get to lift itself: what it has written by then is ink like any other. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class InterruptedInputE2ETest : BackdropCanvas() {
    private fun open() {
        openNotebook(PaperColors.WHITE)
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.BALLPOINT, holdToShape = false).withPen(PenConfig(black, 4f)) }
    }

    private var last = Pt(0f, 0f)

    /** Half a second of writing at the height [y]; the pen stays down. */
    private fun write(y: Float, kind: PointerKind = PointerKind.STYLUS) {
        last = Pt(100f, y)
        h.pen(MotionEvent.ACTION_DOWN, last, kind = kind)
        repeat(30) { i ->
            h.advance(16)
            val way = Array(4) { Pt(102f + 8 * i + 2 * it, y) }
            last = way.last()
            h.pen(MotionEvent.ACTION_MOVE, *way, kind = kind)
        }
    }

    private fun cancel(kind: PointerKind = PointerKind.STYLUS) = h.pen(MotionEvent.ACTION_CANCEL, last, kind = kind)

    /** How many strokes the page [id] has when it is opened again. */
    private fun stored(id: String): Int =
        runBlocking { app.pageStore.withPage(docId, id) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_ALL) } }

    @Test
    fun whatWasWrittenStaysWhenThePenIsTakenAway() {
        open()
        val ends = listOf<Pair<String, () -> Unit>>(
            "cancelled by the system" to { cancel() },
            "lifted, and called a mistake" to { h.pen(MotionEvent.ACTION_UP, last, flags = MotionEvent.FLAG_CANCELED) },
            "the window has lost it" to { h.controller.input.classifier.keepOnly(0, SystemClock.uptimeMillis()) },
            "the canvas leaves the window" to { h.activity.setContentView(View(h.activity)); h.activity.setContentView(h.view) },
        )
        for ((i, end) in ends.withIndex()) {
            write(100f + 30f * i)
            end.second()
            h.idle()
            assertEquals(end.first, i + 1, h.count())
            assertFalse(h.controller.input.isBusy)
            h.advance(2_000)
        }
        // each of them is a step, like any stroke
        repeat(ends.size) { h.controller.undo() }
        assertEquals(0, h.count())
    }

    @Test
    fun theEditorClosesUnderThePen() {
        open()
        val page = h.slot().id
        write(100f)
        h.close()
        harness = null
        assertEquals(1, stored(page))
    }

    @Test
    fun whatIsWrittenWhileThePageLoadsStaysToo() {
        open()
        runBlocking { repeat(7) { app.pages.addPage(docId) } }
        waitUntil(message = "pages") { h.controller.slots.size == 8 }
        val gate = CountDownLatch(1)
        try {
            h.controller.beforeAcquire = { gate.await(20, TimeUnit.SECONDS) }
            h.controller.scrollToPage(6, animate = false)
            val page = h.slot(6)
            val top = h.controller.toPageY(h.slot(), h.sy(150f, 6))
            write(top)
            cancel()
            write(top + 30f)
            assertNull("still loading", page.engine)
            h.close()
            gate.countDown()
            waitUntil(message = "both strokes") { stored(page.id) == 2 }
            harness = null
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun aTouchThatIsTakenBackAtOnceLeavesNothing() {
        open()
        h.pen(MotionEvent.ACTION_DOWN, Pt(100f, 100f))
        h.advance(8)
        h.pen(MotionEvent.ACTION_MOVE, Pt(101f, 100f))
        last = Pt(101f, 100f)
        cancel()
        assertEquals(0, h.count())
        // but a quick tick is one
        h.pen(MotionEvent.ACTION_DOWN, Pt(100f, 100f))
        h.advance(8)
        last = Pt(130f, 90f)
        h.pen(MotionEvent.ACTION_MOVE, last)
        cancel()
        assertEquals(1, h.count())
    }

    /** A finger is taken back by the system because it was a gesture or the hand; the app only ends what is meant. */
    @Test
    fun aFingerWritesOnlyWhatNobodyTakesBack() {
        configure(app, { it.copy(fingerDrawing = true, stylusSeen = false) })
        open()
        write(100f, PointerKind.FINGER)
        cancel(PointerKind.FINGER)
        assertEquals(0, h.count())
        write(100f, PointerKind.FINGER)
        val page = h.slot().id
        h.close()
        harness = null
        assertEquals(1, stored(page))
    }

    @Test
    fun undoUnderThePenTakesOneStrokeBack() {
        open()
        write(300f)
        h.pen(MotionEvent.ACTION_UP, last)
        h.advance(2_000)
        write(330f)
        h.controller.undo()
        h.pen(MotionEvent.ACTION_UP, last)
        assertEquals("the one being written", 1, h.count())
        h.controller.redo()
        assertEquals("and it comes back", 2, h.count())
        assertFalse(h.controller.canRedo.value)
        repeat(2) { h.controller.undo() }
        assertEquals(0, h.count())
    }

    /** The main thread was busy: one event brings everything the pen did meanwhile. */
    @Test
    fun theEraserTakesWhatItWentOver() {
        open()
        for (samples in listOf(40, 64, 65, 120, 500)) {
            tools { it.copy(active = Tool.PEN) }
            h.stroke(trace(240f, 300f, 240f, 400f))
            h.advance(6_000)
            assertEquals(1, h.count())
            tools { it.copy(active = Tool.ERASER) }
            // across the stroke and, above it, back to where it began
            val way = Array(samples) { i ->
                val f = i / (samples - 1f)
                if (f < 0.9f) Pt(100f + 160f * f / 0.9f, 350f) else Pt(260f - 160f * (f - 0.9f) / 0.1f, 200f)
            }
            h.pen(MotionEvent.ACTION_DOWN, Pt(100f, 350f))
            h.advance(samples * 4L)
            h.pen(MotionEvent.ACTION_MOVE, *way)
            h.pen(MotionEvent.ACTION_UP, way.last())
            h.idle()
            assertEquals("left by $samples samples", 0, h.count())
        }
    }

    @Test
    fun undoUnderThePenOnAPageThatLoadsTakesOnlyThatBack() {
        open()
        runBlocking { repeat(7) { app.pages.addPage(docId) } }
        waitUntil(message = "pages") { h.controller.slots.size == 8 }
        write(100f)
        h.pen(MotionEvent.ACTION_UP, last)
        val gate = CountDownLatch(1)
        try {
            h.controller.beforeAcquire = { gate.await(20, TimeUnit.SECONDS) }
            h.controller.scrollToPage(6, animate = false)
            write(h.controller.toPageY(h.slot(), h.sy(150f, 6)))
            h.controller.undo()
            h.pen(MotionEvent.ACTION_UP, last)
            gate.countDown()
            waitUntil(message = "loaded") { h.slot(6).engine != null }
            h.idle()
            assertEquals(0, h.count(index = 6))
            assertTrue("the stroke before it is left alone", h.controller.canUndo.value)
        } finally {
            gate.countDown()
        }
    }
}
