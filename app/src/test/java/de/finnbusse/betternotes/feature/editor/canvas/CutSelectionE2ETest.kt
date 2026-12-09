package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.testContainer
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
}
