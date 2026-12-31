package de.finnbusse.betternotes

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.canvas.WindowFrames
import de.finnbusse.betternotes.feature.editor.canvas.configure
import de.finnbusse.betternotes.feature.editor.canvas.isDark
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The whole app on the JVM: library → editor (real canvas and engine) → draw → configuration
 * change → activity recreation → back → thumbnail with the ink; no leaked page handles.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w1280dp-h800dp-land-mdpi")
class AppSmokeTest {
    /** Somebody who is not new, before the app starts: the way in is not what this is about. */
    @get:Rule(order = 0)
    val owner = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Context>().appContainer
            resetSettings(app)
            configure(app, { it.copy(onboardingDone = true) })
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun settle(rounds: Int = 6) {
        repeat(rounds) {
            compose.waitForIdle()
            Thread.sleep(30)
            ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    private fun settleUntil(message: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $message")
            settle(1)
        }
    }

    private fun findHost(): CanvasHostView? {
        fun find(v: View): CanvasHostView? = when (v) {
            is CanvasHostView -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        return find(compose.activity.window.decorView)
    }

    @Suppress("UNCHECKED_CAST")
    private fun openPages(store: PageStore): Map<String, Any> =
        PageStore::class.java.getDeclaredField("entries").apply { isAccessible = true }.get(store) as Map<String, Any>

    private fun drawStroke(host: CanvasHostView) {
        val c = host.controller
        val ps = c.slots[0]
        val down = SystemClock.uptimeMillis()
        fun ev(action: Int, t: Long, x: Float, y: Float): MotionEvent {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = c.toScreenX(ps, x); this.y = c.toScreenY(ps, y); pressure = 0.6f })
            return MotionEvent.obtain(down, t, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        }
        host.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, down, 100f, 150f))
        val frames = WindowFrames(compose.activity)
        for (i in 1..40) {
            host.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, down + i * 8L, 100f + i * 8f, 150f + (i % 8) * 4f))
            frames.next()
        }
        assertTrue("a frame of ink draws the ink and not the window", frames.inkViewDrawn && !frames.overlayDrawn && !frames.pagesDrawn)
        host.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, down + 400L, 420f, 150f))
    }

    @Test
    fun libraryEditorDrawRotateRecreateBackThumbnail() {
        warmUpNativeGraphics()
        val app: AppContainer = compose.activity.appContainer
        settle()
        compose.onNodeWithText("New notebook").assertExists()

        val doc = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Smoke notebook", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, 0xFFFFFFFF.toInt())) }
        val page = runBlocking { app.pages.getFirstPage(doc.id)!! }
        compose.onAllNodesWithText("Notes").onFirst().performClick()
        settleUntil("document in the library") { compose.onAllNodesWithText("Smoke notebook").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Smoke notebook").onFirst().performClick()
        settleUntil("editor with a loaded page") { findHost()?.controller?.slots?.firstOrNull()?.engine != null && findHost()!!.width > 0 }

        val host = findHost()!!
        drawStroke(host)
        settle()
        val handle = host.controller.slots[0].engine!!.handle
        assertEquals(1, NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE))

        // configuration change (the activity handles it itself): portrait tablet
        RuntimeEnvironment.setQualifiers("en-w800dp-h1280dp-port-mdpi")
        compose.activity.onConfigurationChanged(compose.activity.resources.configuration)
        compose.activity.window.decorView.requestLayout()
        settleUntil("canvas resized") { findHost()?.let { it.width in 1..900 && it.controller.viewport.width.toInt() == it.width } == true }
        assertEquals(1, NativeEngine.pageElementCount(findHost()!!.controller.slots[0].engine!!.handle, NativeEngine.KIND_STROKE))

        // the activity is recreated (for example after the process was in the background)
        compose.activityRule.scenario.recreate()
        settleUntil("editor after recreation") { findHost()?.controller?.slots?.firstOrNull()?.engine != null }
        assertEquals(1, SharedPages.controllerCount(doc.id))
        assertEquals(1, NativeEngine.pageElementCount(findHost()!!.controller.slots[0].engine!!.handle, NativeEngine.KIND_STROKE))

        // back to the library: the page is saved, its thumbnail shows the ink, nothing stays open
        compose.activity.onBackPressedDispatcher.onBackPressed()
        settleUntil("library") { findHost() == null && compose.onAllNodesWithText("Smoke notebook").fetchSemanticsNodes().isNotEmpty() }
        val thumbs = app.files.thumbFile(doc.id, page.id, 0, 1).parentFile!!
        settleUntil("thumbnail rendered", timeoutMs = 30_000) {
            thumbs.listFiles()?.any { it.name.startsWith("${page.id}_") && !it.name.startsWith("${page.id}_0_") } == true
        }
        val thumb = thumbs.listFiles()!!.first { it.name.startsWith("${page.id}_") && !it.name.startsWith("${page.id}_0_") }
        val bmp = BitmapFactory.decodeFile(thumb.absolutePath)
        assertNotNull(bmp)
        var ink = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) if (isDark(bmp.getPixel(x, y))) ink++
        assertTrue("thumbnail shows the stroke ($ink px)", ink > 10)
        settleUntil("page handles released") { openPages(app.pageStore).isEmpty() }
        assertEquals(0, SharedPages.controllerCount(doc.id))
    }
}
