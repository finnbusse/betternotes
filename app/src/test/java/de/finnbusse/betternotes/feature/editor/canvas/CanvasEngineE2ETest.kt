package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real canvas (view + controller + tiles) driving the real Rust engine with synthetic input. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class CanvasEngineE2ETest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
        h = CanvasHarness(app, newNotebook(app).id)
    }

    @After
    fun tearDown() {
        h.close()
        app.db.close()
    }

    @Test
    fun penStrokeIsWetWhileDownThenStoredRenderedSavedAndUndoable() {
        val pts = trace(100f, 200f, 300f, 220f, 320f, 320f)
        var wetInk = 0
        h.stroke(pts) {
            val overlay = h.renderOverlay()
            wetInk = h.countPixels(overlay, 90f, 190f, 330f, 330f) { isVisible(it) }
        }
        assertTrue("wet ink drawn while the pen is down ($wetInk px)", wetInk > 100)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))

        val screen = h.renderPages()
        val dryInk = h.countPixels(screen, 90f, 190f, 330f, 330f) { isDark(it) }
        assertTrue("tiles contain the ink ($dryInk px)", dryInk > 100)
        // no ink far away from the stroke
        assertEquals(0, h.countPixels(screen, 400f, 500f, 550f, 700f) { isDark(it) })

        // saved by the debounced PageStore save
        val file = app.files.pageFile(h.docId, h.slot().id)
        waitUntil(message = "page saved") { file.exists() && !NativeEngine.pageIsDirty(h.handle) }

        assertTrue(h.controller.canUndo.value)
        h.controller.undo()
        assertEquals(0, h.count(NativeEngine.KIND_STROKE))
        assertEquals(0, h.countPixels(h.renderPages(), 90f, 190f, 330f, 330f) { isDark(it) })
        assertTrue(h.controller.canRedo.value)
        h.controller.redo()
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        assertTrue(h.countPixels(h.renderPages(), 90f, 190f, 330f, 330f) { isDark(it) } > 100)
        assertFalse(h.controller.canRedo.value)
        // the committed wet stroke is gone once the tiles show it
        h.renderPages()
        assertEquals(0, h.countPixels(h.renderOverlay(), 90f, 190f, 330f, 330f) { Color.alpha(it) > 0 })
    }
}
