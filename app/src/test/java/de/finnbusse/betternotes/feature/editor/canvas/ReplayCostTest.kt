package de.finnbusse.betternotes.feature.editor.canvas

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.ReplayRange
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** While a recording plays the page is drawn again when ink on it appears, not with every tick. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ReplayCostTest {
    private val app: AppContainer = testContainer()
    private var harness: CanvasHarness? = null

    @After
    fun tearDown() {
        harness?.close()
        app.db.close()
    }

    private fun strokeAt(page: Long, y: Float, timeMs: Long) {
        val points = FloatArray(20 * 5) { k -> when (k % 5) { 0 -> 100f + 15f * (k / 5); 1 -> y; 2 -> 0.6f; 3 -> 0f; else -> 8f * (k / 5) } }
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF000000.toInt(), 3f, 0f, 0, timeMs)
        NativeEngine.strokeAdd(stroke, points, 20, null, 0)
        NativeEngine.strokeEnd(stroke, FloatArray(4))
    }

    @Test
    fun aTickRedrawsOnlyWhenVisibleInkAppears() {
        resetSettings(app)
        val doc = newNotebook(app)
        runBlocking { repeat(3) { app.pages.addPage(doc.id) } }
        val ids = runBlocking { app.pages.getPages(doc.id) }.map { it.id }
        RealInk.fill(app, doc.id, ids[0]) { page -> for (i in 1..3) strokeAt(page, 60f + 40f * i, 1000L * i) }
        // Loaded ahead, but nobody sees it.
        RealInk.fill(app, doc.id, ids[2]) { strokeAt(it, 100f, 2500) }
        val h = CanvasHarness(app, doc.id).also { harness = it }
        waitUntil(message = "pages") { h.controller.isOpened && h.controller.slots.take(3).all { it.engine != null } }
        h.renderPages()
        h.idle()
        val pages: View = h.view.getChildAt(0)

        fun redraws(cursors: Iterable<Long>): Int = cursors.count { cursor ->
            shadowOf(pages).clearWasInvalidated()
            h.controller.setReplay(ReplayRange(0, 4000, cursor))
            shadowOf(pages).wasInvalidated().also { if (it) h.renderPages() }
        }
        assertEquals("everything written later steps back", 1, redraws(listOf(0L)))
        assertEquals("100 ticks, three strokes", 3, redraws(40L..4000L step 40))
        // and it can be seen: the third stroke is there again
        val bmp = h.renderPages()
        assertEquals(true, h.countPixels(bmp, 110f, 178f, 370f, 182f) { isDark(it) } > 100)
        assertEquals("a second look at the same place", 0, redraws(listOf(4000L)))
        h.controller.setReplay(ReplayRange(0, 4000, 1500))
        shadowOf(pages).clearWasInvalidated()
        h.controller.setReplay(null)
        assertEquals("the end shows all ink", true, shadowOf(pages).wasInvalidated())
    }
}
