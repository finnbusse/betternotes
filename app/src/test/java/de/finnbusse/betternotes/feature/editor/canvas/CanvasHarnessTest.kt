package de.finnbusse.betternotes.feature.editor.canvas

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class CanvasHarnessTest {
    /**
     * A setting has its new value a moment before those who watch it are told, on another thread.
     * Here somebody who is told first takes his time: the canvas works with the new value all the
     * same once `configure` is through.
     */
    @Test
    fun theCanvasWorksWithTheSettingsItWasGiven() {
        val app = testContainer()
        resetSettings(app)
        val slow = CoroutineScope(Dispatchers.Unconfined)
        slow.launch { app.settings.toolState.collect { if (Looper.myLooper() == null) Thread.sleep(100) } }
        slow.launch { app.settings.settings.collect { if (Looper.myLooper() == null) Thread.sleep(100) } }
        val h = CanvasHarness(app, newNotebook(app).id)
        try {
            for (tool in listOf(Tool.LASSO, Tool.PEN, Tool.ERASER)) {
                h.configure(tools = { it.copy(active = tool) })
                assertEquals(tool, h.controller.effectiveTool.value)
            }
            for (on in listOf(true, false)) {
                h.configure({ it.copy(fingerDrawing = on, adaptInk = on) })
                assertEquals(on, h.controller.input.classifier.fingerDraws)
                assertEquals(on, h.slot().ground.adapts)
            }
        } finally {
            h.close()
            slow.cancel()
        }
    }
}
