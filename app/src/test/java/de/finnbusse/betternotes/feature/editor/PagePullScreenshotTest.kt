package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PagePull
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The pull-for-a-new-page indicator in the real editor, while pulling and ready to release. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET_PORTRAIT)
class PagePullScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var controller: CanvasEditorController? = null

    @After
    fun tearDown() {
        controller?.dispose()
    }

    private fun show(name: String, dark: Boolean, dp: Float, expected: PagePull.Phase) {
        warmUpNativeGraphics()
        val app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Biologie", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
                .also { app.pages.addPage(it.id) }
        }
        val pages = runBlocking { app.pages.getPages(doc.id) }
        RealInk.fill(app, doc.id, pages[1].id)
        val c = CanvasEditorController(app, doc.id, pages[1].id)
        controller = c
        compose.setContent {
            TestApp(app, dark) {
                EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {})
            }
        }
        compose.waitForIdle()
        waitUntil(message = "page") { c.slots.size == 2 && c.slots[1].engine != null && c.host != null && c.viewport.hasSize }
        // rest at the end of the notebook
        val vp = c.viewport
        val r = FloatArray(2)
        vp.tyRange(vp.scale, r)
        vp.ty = r[0]
        c.onViewportChanged()
        c.onViewportSettled()
        compose.waitForIdle()
        // a held finger drag upwards, still down when the picture is taken
        val host = c.host!!
        val density = c.density
        val x = vp.width * 0.5f
        val y0 = vp.height * 0.6f
        val down = SystemClock.uptimeMillis()
        var t = down
        fun send(action: Int, y: Float) {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.5f; size = 0.05f; touchMajor = 4f; touchMinor = 4f })
            val e = MotionEvent.obtain(down, t, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            host.dispatchTouchEvent(e)
            e.recycle()
        }
        send(MotionEvent.ACTION_DOWN, y0)
        val steps = 40
        for (i in 1..steps) {
            t += 16
            send(MotionEvent.ACTION_MOVE, y0 - dp * density * i / steps)
        }
        repeat(20) { shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        compose.waitForIdle()
        assertEquals(expected, c.input.pull.phase)
        val probe = Bitmap.createBitmap(vp.width, vp.height, Bitmap.Config.ARGB_8888)
        repeat(20) {
            c.renderer.drawPages(Canvas(probe))
            waitUntil(message = "tiles") { c.tiles.isIdle }
            compose.waitForIdle()
        }
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
        // let go: a short pull snaps back, a long one adds the page
        t += 16
        send(MotionEvent.ACTION_UP, y0 - dp * density)
        compose.waitForIdle()
        val want = if (expected == PagePull.Phase.ARMED) 3 else 2
        waitUntil(message = "$want pages") { compose.waitForIdle(); runBlocking { app.pages.getPages(doc.id).size } == want }
    }

    @Test
    fun pullingLight() = show("editor_page_pull_pulling", dark = false, dp = 70f, expected = PagePull.Phase.PULLING)

    @Test
    fun armedLight() = show("editor_page_pull_release", dark = false, dp = 150f, expected = PagePull.Phase.ARMED)

    @Test
    fun pullingDark() = show("editor_page_pull_pulling_dark", dark = true, dp = 70f, expected = PagePull.Phase.PULLING)

    @Test
    fun armedDark() = show("editor_page_pull_release_dark", dark = true, dp = 150f, expected = PagePull.Phase.ARMED)
}
