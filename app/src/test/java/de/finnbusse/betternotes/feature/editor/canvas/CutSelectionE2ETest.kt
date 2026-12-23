package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** "Cut" removes what was selected when it was asked for, even if the selection changes while the picture is made. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CutSelectionE2ETest {
    @Test
    fun cutTakesWhatWasSelectedWhenAsked() {
        val app = testContainer()
        resetSettings(app)
        val h = CanvasHarness(app, newNotebook(app).id)
        h.stroke(trace(100f, 100f, 200f, 100f))
        h.stroke(trace(100f, 500f, 200f, 500f))
        configure(app, tools = { it.copy(active = Tool.LASSO) })
        h.stroke(trace(80f, 70f, 220f, 70f, 220f, 130f, 80f, 130f, 80f, 70f))
        waitUntil(message = "first selected") { h.controller.selection.value?.count == 1 }

        var picture: Bitmap? = null
        var done = false
        CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
            picture = h.controller.cutSelectionWithPicture(256)
            done = true
        }
        // While the picture is rendered, the user lassoes the other stroke.
        h.stroke(trace(80f, 470f, 220f, 470f, 220f, 530f, 80f, 530f, 80f, 470f))
        waitUntil(message = "cut finished") { done }

        assertNotNull(picture)
        assertEquals(1, h.count())
        assertEquals(1, NativeEngine.clipboardCount())
        // What is left is the second stroke.
        val d = FloatArray(4)
        NativeEngine.selectAll(h.handle, NativeEngine.KIND_ALL, d)
        val b = FloatArray(4)
        NativeEngine.selectionBounds(h.handle, b)
        assertTrue("remaining stroke at y ${b[1]}", b[1] > 400f)
        h.close()
    }

    /** Runs [block] while no background thread can work: whatever it asks for is only done afterwards. */
    private fun whileBackgroundWorkWaits(block: () -> Unit) {
        val threads = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val busy = CountDownLatch(threads)
        val go = CountDownLatch(1)
        try {
            repeat(threads) { CoroutineScope(Dispatchers.Default).launch { busy.countDown(); go.await() } }
            assertTrue(busy.await(30, TimeUnit.SECONDS))
            block()
        } finally {
            go.countDown()
        }
    }

    /** A page with a wide stroke at the top (selected) and a tall one below. */
    private fun wideSelectedAndTall(): CanvasHarness {
        val app = testContainer()
        resetSettings(app)
        val h = CanvasHarness(app, newNotebook(app).id)
        h.stroke(trace(100f, 100f, 300f, 100f))
        h.stroke(trace(200f, 300f, 200f, 500f))
        configure(app, tools = { it.copy(active = Tool.LASSO) })
        h.stroke(trace(80f, 70f, 320f, 70f, 320f, 130f, 80f, 130f, 80f, 70f))
        waitUntil(message = "wide stroke selected") { h.controller.selection.value?.count == 1 }
        return h
    }

    private fun lassoTheTallStroke(h: CanvasHarness) = h.stroke(trace(170f, 280f, 230f, 280f, 230f, 520f, 170f, 520f, 170f, 280f))

    private fun selectionBounds(h: CanvasHarness) = FloatArray(4).also { NativeEngine.selectionBounds(h.handle, it) }

    private fun assertTallStrokeIsSelected(h: CanvasHarness) {
        assertEquals(1, h.controller.selection.value?.count)
        val b = selectionBounds(h)
        assertTrue("the tall stroke is selected: ${b.toList()}", b[1] > 250f && b[3] - b[1] > 150f)
    }

    /** However late the picture is made, it shows what was cut; the selection made meanwhile stays as it is. */
    @Test
    fun aCutPictureMadeLateStillShowsWhatWasCut() {
        val h = wideSelectedAndTall()
        var picture: Bitmap? = null
        var done = false
        whileBackgroundWorkWaits {
            CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
                picture = h.controller.cutSelectionWithPicture(256)
                done = true
            }
            lassoTheTallStroke(h)
        }
        waitUntil(message = "cut finished") { done }

        val shown = checkNotNull(picture)
        assertTrue("picture ${shown.width} x ${shown.height}", shown.width > 4 * shown.height)
        assertTrue("the picture shows ink", (0 until shown.width).any { x -> (0 until shown.height).any { y -> shown.getPixel(x, y) != 0 } })
        assertEquals(1, h.count())
        assertTallStrokeIsSelected(h)
        h.controller.undo()
        waitUntil(message = "cut undone") { h.count() == 2 }
        h.close()
    }

    /** A sticker or shared picture is of the selection it was asked for, and changes nothing on the page. */
    @Test
    fun aPictureMadeLateShowsWhatWasSelected() {
        val h = wideSelectedAndTall()
        var picture: Bitmap? = null
        var done = false
        whileBackgroundWorkWaits {
            CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
                picture = h.controller.selectionBitmap(256)
                done = true
            }
            lassoTheTallStroke(h)
        }
        waitUntil(message = "picture finished") { done }
        val shown = checkNotNull(picture)
        assertTrue("picture ${shown.width} x ${shown.height}", shown.width > 4 * shown.height)
        assertEquals(2, h.count())
        assertTallStrokeIsSelected(h)
        h.close()
    }

    /** Recognition takes a while: the text replaces the ink it was read from, not what is selected by then. */
    @Test
    fun recognizedTextReplacesTheInkItWasReadFrom() {
        val h = wideSelectedAndTall()
        val answer = CompletableDeferred<String?>()
        var converted: Boolean? = null
        CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) {
            converted = h.controller.convertSelectionToText { answer.await() }
        }
        lassoTheTallStroke(h)
        answer.complete("Drehmoment")
        waitUntil(message = "converted") { converted != null }
        assertEquals(true, converted)
        assertTallStrokeIsSelected(h)
        assertEquals(1, NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_TEXT))
        assertEquals(1, NativeEngine.pageElementCount(h.handle, NativeEngine.KIND_STROKE))
        // The text stands where the wide stroke was.
        val d = FloatArray(4)
        NativeEngine.selectAll(h.handle, NativeEngine.KIND_TEXT, d)
        assertTrue(selectionBounds(h)[1] < 150f)
        h.close()
    }
}
