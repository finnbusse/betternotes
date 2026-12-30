package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.waitFor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.robolectric.Shadows.shadowOf

/** Two notebooks in the real editor; touches go to the activity's window, as on a device. */
internal abstract class SplitViewTestBase(effects: CoroutineContext = EmptyCoroutineContext) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(effects)

    protected lateinit var app: AppContainer
    protected lateinit var a: DocumentEntity
    protected lateinit var b: DocumentEntity
    protected val switched = mutableListOf<String>()

    protected fun setUp(ink: Boolean = false, container: AppContainer = testContainer()) {
        warmUpNativeGraphics()
        app = container
        resetSettings(app)
        a = notebook("Mechanik", PaperTemplate.RULED)
        b = notebook("Vokabeln", PaperTemplate.GRID)
        if (ink) {
            RealInk.fill(app, a.id, runBlocking { app.pages.getFirstPage(a.id)!!.id })
            RealInk.fill(app, b.id, runBlocking { app.pages.getFirstPage(b.id)!!.id })
        }
        runBlocking {
            app.library.openTab(a.id)
            app.library.openTab(b.id)
        }
    }

    protected fun notebook(title: String, template: PaperTemplate) = runBlocking {
        app.library.createDocument(DocumentType.NOTEBOOK, title, spec = PageSpec(595f, 842f, template, PaperColors.WHITE))
    }

    protected fun show(split: SplitViewState, dark: Boolean = false, accent: AccentColor = AccentColor.INK, content: (@Composable () -> Unit)? = null) {
        compose.setContent {
            TestApp(app, dark, accent) {
                content?.invoke() ?: EditorScreen(a.id, null, onBack = {}, onSwitchDocument = { switched += it }, split = split)
            }
        }
        waitForCanvases(if (split.isOpen) 2 else 1)
    }

    /** Waits with the whole app going on, see [waitFor]. */
    protected fun waitUntil(timeoutMs: Long = 20_000, message: String = "condition", condition: () -> Boolean) = compose.waitFor(message, timeoutMs, condition)

    /** The first node that is [matcher], once it is there: tabs and lists come from the database. */
    protected fun awaitNode(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val nodes = compose.onAllNodes(matcher)
        waitUntil(message = matcher.description) { nodes.fetchSemanticsNodes().isNotEmpty() }
        return nodes[0]
    }

    /** The cover of a notebook of one page in the chooser: its tab says nothing about pages. */
    protected fun onShelf(title: String) = hasText(title) and hasText("· 1 ", substring = true)

    protected fun waitForCanvases(n: Int) {
        compose.waitForIdle()
        waitUntil(message = "$n canvases") {
            val c = canvases()
            // the page shown, which is not the first one when the notebook was left further down
            c.size == n && c.all { it.controller.run { isOpened && slots[viewport.centerPage()].engine != null } }
        }
        compose.waitForIdle()
    }

    /** The canvases on the screen from left to right, from top to bottom. */
    protected fun canvases(): List<CanvasHostView> {
        val out = ArrayList<CanvasHostView>()
        fun find(v: View) {
            if (v is CanvasHostView && v.isAttachedToWindow) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        find(compose.activity.window.decorView)
        fun place(v: View) = IntArray(2).also(v::getLocationInWindow)
        return out.sortedWith(compareBy({ place(it)[1] }, { place(it)[0] }))
    }

    protected fun left() = canvases()[0]
    protected fun right() = canvases()[1]

    protected fun count(view: CanvasHostView) = NativeEngine.pageElementCount(view.controller.slots[0].engine!!.handle, NativeEngine.KIND_ALL)

    /**
     * A pen stroke through page points of the first page of [view], sent to the window;
     * [eachSample] runs after every event (a frame, say).
     */
    protected fun write(view: CanvasHostView, pts: List<Pt>, eachSample: () -> Unit = {}) {
        val c = view.controller
        val slot = c.slots[0]
        val loc = IntArray(2).also(view::getLocationInWindow)
        fun wx(x: Float) = loc[0] + c.toScreenX(slot, x)
        fun wy(y: Float) = loc[1] + c.toScreenY(slot, y)
        val down = SystemClock.uptimeMillis()
        var t = down
        fun event(action: Int, p: Pt): MotionEvent {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { x = wx(p.x); y = wy(p.y); pressure = p.pressure; size = 0.05f; touchMajor = 4f; touchMinor = 4f })
            return MotionEvent.obtain(down, t, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN, 0)
        }
        val window = compose.activity.window.decorView
        fun send(e: MotionEvent) {
            window.dispatchTouchEvent(e)
            e.recycle()
        }
        send(event(MotionEvent.ACTION_DOWN, pts.first()))
        eachSample()
        for (p in pts.drop(1)) {
            t += 8
            send(event(MotionEvent.ACTION_MOVE, p))
            eachSample()
        }
        t += 8
        send(event(MotionEvent.ACTION_UP, pts.last()))
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    protected fun line(y: Float) = trace(120f, y, 420f, y)

    protected fun text(id: Int) = compose.activity.getString(id)

    /** A contact of [tool] at window point ([x], [y]) moving by ([dx], [dy]), sent to the window. */
    protected fun contact(x: Float, y: Float, dx: Float, tool: Int, touchMajor: Float = 4f, dy: Float = 0f, eachSample: () -> Unit = {}) {
        val down = SystemClock.uptimeMillis()
        var t = down
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
        fun event(action: Int, part: Float): MotionEvent {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x + dx * part; this.y = y + dy * part; pressure = 0.5f; size = 0.05f; this.touchMajor = touchMajor; touchMinor = touchMajor })
            return MotionEvent.obtain(down, t, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
        }
        val window = compose.activity.window.decorView
        fun send(e: MotionEvent) {
            window.dispatchTouchEvent(e)
            e.recycle()
        }
        send(event(MotionEvent.ACTION_DOWN, 0f))
        for (i in 1..10) {
            t += 8
            send(event(MotionEvent.ACTION_MOVE, i / 10f))
            eachSample()
        }
        t += 8
        send(event(MotionEvent.ACTION_UP, 1f))
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    protected fun drag(dx: Float) {
        compose.onNodeWithTag(SPLIT_DIVIDER_TAG).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(dx / 10f, 0f)) }
            up()
        }
        compose.waitForIdle()
    }
}
