package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Two notebooks side by side, driven through the real views: touches go to the activity's window
 * and reach the canvases through Compose, as on a device.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class SplitViewE2ETest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: AppContainer
    private lateinit var a: DocumentEntity
    private lateinit var b: DocumentEntity
    private val switched = mutableListOf<String>()

    private fun setUp(ink: Boolean = false) {
        warmUpNativeGraphics()
        app = testContainer()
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

    private fun notebook(title: String, template: PaperTemplate) = runBlocking {
        app.library.createDocument(DocumentType.NOTEBOOK, title, spec = PageSpec(595f, 842f, template, PaperColors.WHITE))
    }

    private fun show(split: SplitViewState, dark: Boolean = false, content: (@Composable () -> Unit)? = null) {
        compose.setContent {
            TestApp(app, dark) {
                content?.invoke() ?: EditorScreen(a.id, null, onBack = {}, onSwitchDocument = { switched += it }, onOpenInNewWindow = {}, split = split)
            }
        }
        waitForCanvases(if (split.isOpen) 2 else 1)
    }

    private fun waitForCanvases(n: Int) {
        compose.waitForIdle()
        waitUntil(message = "$n canvases") {
            val c = canvases()
            c.size == n && c.all { it.controller.slots.isNotEmpty() && it.controller.slots[0].engine != null && it.controller.viewport.hasSize }
        }
        compose.waitForIdle()
    }

    private fun canvases(): List<CanvasHostView> {
        val out = ArrayList<CanvasHostView>()
        fun find(v: View) {
            if (v is CanvasHostView && v.isAttachedToWindow) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        find(compose.activity.window.decorView)
        return out.sortedBy { IntArray(2).also(it::getLocationInWindow)[0] }
    }

    private fun left() = canvases()[0]
    private fun right() = canvases()[1]

    private fun count(view: CanvasHostView) = NativeEngine.pageElementCount(view.controller.slots[0].engine!!.handle, NativeEngine.KIND_ALL)

    /** A pen stroke through page points of the first page of [view], sent to the window. */
    private fun write(view: CanvasHostView, pts: List<Pt>) {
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
        for (p in pts.drop(1)) {
            t += 8
            send(event(MotionEvent.ACTION_MOVE, p))
        }
        t += 8
        send(event(MotionEvent.ACTION_UP, pts.last()))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun line(y: Float) = trace(120f, y, 420f, y)

    private fun text(id: Int) = compose.activity.getString(id)

    @Test
    fun theFirstStrokeInTheOtherPaneLandsThereAndUndoFollowsTheActivePane() {
        setUp()
        val split = SplitViewState(b.id, secondActive = false)
        show(split)
        assertEquals(a.id, left().controller.docId)
        assertEquals(b.id, right().controller.docId)

        write(left(), line(200f))
        waitUntil(message = "left stroke") { count(left()) == 1 }
        assertFalse(split.secondActive)

        // Straight into the other pane: no activation tap, the stroke is not lost.
        write(right(), line(300f))
        waitUntil(message = "right stroke") { count(right()) == 1 }
        assertEquals(1, count(left()))
        assertTrue(split.secondActive)

        // Undo in the top bar acts on the active (right) pane only.
        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        compose.waitForIdle()
        waitUntil(message = "right undone") { count(right()) == 0 }
        assertEquals(1, count(left()))

        // Writing on the left makes it active again; undo now takes the left stroke.
        write(left(), line(400f))
        waitUntil(message = "second left stroke") { count(left()) == 2 }
        assertFalse(split.secondActive)
        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        compose.waitForIdle()
        waitUntil(message = "left undone") { count(left()) == 1 }
        assertEquals(0, count(right()))
    }

    /** A contact of [tool] at window point ([x], [y]) moving [dx] to the side, sent to the window. */
    private fun contact(x: Float, y: Float, dx: Float, tool: Int, touchMajor: Float = 4f) {
        val down = SystemClock.uptimeMillis()
        var t = down
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
        fun event(action: Int, px: Float): MotionEvent {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = px; this.y = y; pressure = 0.5f; size = 0.05f; this.touchMajor = touchMajor; touchMinor = touchMajor })
            return MotionEvent.obtain(down, t, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
        }
        val window = compose.activity.window.decorView
        fun send(e: MotionEvent) {
            window.dispatchTouchEvent(e)
            e.recycle()
        }
        send(event(MotionEvent.ACTION_DOWN, x))
        for (i in 1..10) {
            t += 8
            send(event(MotionEvent.ACTION_MOVE, x + dx * i / 10f))
        }
        t += 8
        send(event(MotionEvent.ACTION_UP, x + dx))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    @Test
    fun aPalmOnTheOtherPaneLeavesTheActivePaneAlone() {
        setUp()
        val split = SplitViewState(b.id, secondActive = true)
        show(split)
        val l = left()
        val loc = IntArray(2).also(l::getLocationInWindow)
        // A resting hand: a wide finger contact on the left pane.
        contact(loc[0] + l.width * 0.5f, loc[1] + l.height * 0.5f, 30f, MotionEvent.TOOL_TYPE_FINGER, touchMajor = 400f)
        assertTrue(split.secondActive)
        // The pen there makes the left pane the active one.
        contact(loc[0] + l.width * 0.5f, loc[1] + l.height * 0.5f, 60f, MotionEvent.TOOL_TYPE_STYLUS)
        assertFalse(split.secondActive)
    }

    @Test
    fun thePenWritesUpToTheDividerAndNeverMovesIt() {
        setUp()
        val split = SplitViewState(b.id, secondActive = true)
        show(split)
        val l = left()
        val loc = IntArray(2).also(l::getLocationInWindow)
        val dp = compose.activity.resources.displayMetrics.density
        // 4 dp inside the left pane's inner edge, away from the handle: the canvas gets the pen.
        contact(loc[0] + l.width - 4 * dp, loc[1] + l.height * 0.2f, -80f * dp, MotionEvent.TOOL_TYPE_STYLUS)
        assertFalse(split.secondActive)
        // A pen stroke across the handle does not move the divider.
        val handle = compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().boundsInWindow.center
        contact(handle.x, handle.y, -200f * dp, MotionEvent.TOOL_TYPE_STYLUS)
        assertEquals(0.5f, split.fraction, 0.001f)
        assertEquals(b.id, split.secondDocId)
    }

    @Test
    fun theDividerSnapsAndClosesTheSplitAtAnEdge() {
        setUp()
        val split = SplitViewState(b.id)
        show(split)
        val width = compose.activity.window.decorView.width.toFloat()
        val before = right().width

        // Let go a little left of a third: it rests at a third, and the panes take the new widths.
        drag(-width * 0.14f)
        assertEquals(1f / 3f, split.fraction, 0.001f)
        waitForCanvases(2)
        assertTrue(right().width > before)

        // Let go near the start edge: the second notebook stays, alone.
        drag(-width * 0.3f)
        compose.waitForIdle()
        assertNull(split.secondDocId)
        assertEquals(listOf(b.id), switched)
    }

    private fun drag(dx: Float) {
        compose.onNodeWithTag(SPLIT_DIVIDER_TAG).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(dx / 10f, 0f)) }
            up()
        }
        compose.waitForIdle()
    }

    @Test
    fun settlingFollowsTheSnapPoints() {
        assertEquals(SplitSettle.Snap(1f / 3f), splitSettle(0.2f))
        assertEquals(SplitSettle.Snap(1f / 3f), splitSettle(0.41f))
        assertEquals(SplitSettle.Snap(0.5f), splitSettle(0.45f))
        assertEquals(SplitSettle.Snap(2f / 3f), splitSettle(0.8f))
        assertEquals(SplitSettle.KeepSecond, splitSettle(0.1f))
        assertEquals(SplitSettle.KeepFirst, splitSettle(0.9f))
    }

    @Test
    fun theSplitSurvivesRecreationAndProcessDeath() {
        setUp()
        val restoration = StateRestorationTester(compose)
        var state: SplitViewState? = null
        restoration.setContent {
            TestApp(app) {
                val split = rememberSaveable(saver = SplitViewState.Saver) { SplitViewState() }
                state = split
                EditorScreen(a.id, null, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, split = split)
            }
        }
        waitForCanvases(1)
        state!!.open(b.id)
        state!!.settleAt(2f / 3f)
        state!!.secondActive = false
        waitForCanvases(2)

        val before = state
        restoration.emulateSavedInstanceStateRestore()
        waitForCanvases(2)
        val after = state!!
        assertTrue(after !== before)
        assertEquals(b.id, after.secondDocId)
        assertEquals(2f / 3f, after.fraction, 0.0001f)
        assertFalse(after.secondActive)
        assertEquals(listOf(a.id, b.id), canvases().map { it.controller.docId })
    }

    @Test
    fun theSameNotebookInBothPanesStaysInSync() {
        setUp()
        val split = SplitViewState(a.id, secondActive = false)
        show(split)
        assertEquals(listOf(a.id, a.id), canvases().map { it.controller.docId })
        assertEquals(left().controller.slots[0].engine!!.handle, right().controller.slots[0].engine!!.handle)

        write(left(), line(200f))
        waitUntil(message = "stroke") { count(left()) == 1 }
        assertEquals(1, count(right()))
        // The right pane draws it too (its tiles were invalidated by the shared change).
        waitUntil(message = "right shows the stroke") { inkPixels(right()) > 50 }

        // Writing on the right and undoing there: one shared history, newest step first.
        write(right(), line(300f))
        waitUntil(message = "second stroke") { count(left()) == 2 }
        assertTrue(split.secondActive)
        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        compose.waitForIdle()
        waitUntil(message = "undone in both") { count(left()) == 1 && count(right()) == 1 }
    }

    private fun inkPixels(view: CanvasHostView): Int {
        val c = view.controller
        val bmp = Bitmap.createBitmap(c.viewport.width.toInt(), c.viewport.height.toInt(), Bitmap.Config.ARGB_8888)
        repeat(10) {
            bmp.eraseColor(0)
            c.renderer.drawPages(Canvas(bmp))
            waitUntil(message = "tiles") { c.tiles.isIdle }
        }
        var n = 0
        val y = c.toScreenY(c.slots[0], 200f).toInt()
        for (x in 0 until bmp.width) for (dy in -3..3) {
            val p = bmp.getPixel(x, (y + dy).coerceIn(0, bmp.height - 1))
            if (android.graphics.Color.alpha(p) > 200 && android.graphics.Color.red(p) < 110 && android.graphics.Color.green(p) < 110) n++
        }
        return n
    }

    @Test
    fun closingTheSplitReleasesTheSecondNotebook() {
        setUp()
        val split = SplitViewState(b.id)
        show(split)
        assertEquals(1, SharedPages.controllerCount(b.id))
        assertTrue(app.pageStore.isDocumentOpen(b.id))

        compose.onNodeWithContentDescription(text(R.string.action_more)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.editor_split_close)).performClick()
        waitForCanvases(1)

        assertNull(split.secondDocId)
        assertEquals(0, SharedPages.controllerCount(b.id))
        waitUntil(message = "pages released") { !app.pageStore.isDocumentOpen(b.id) }
        assertEquals(a.id, canvases().single().controller.docId)
    }

    @Test
    fun sideBySideFromTheMenuOffersTheOpenTabs() {
        setUp()
        val split = SplitViewState()
        show(split)
        compose.onNodeWithContentDescription(text(R.string.action_more)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.editor_split_choose)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.editor_pages_picker_tabs)).assertExistsCompat()
        compose.onAllNodes(hasText("Vokabeln") and hasAnyAncestor(isDialog()))[0].performClick()
        waitForCanvases(2)
        assertEquals(b.id, split.secondDocId)
        assertTrue(split.secondActive)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsCompat() = assertNotNull(fetchSemanticsNode())

    @Test
    fun screenshotLight() = screenshotWithPanel("editor_split_panel", dark = false)

    @Test
    fun screenshotDark() = screenshotWithPanel("editor_split_panel_dark", dark = true)

    /** Two notebooks with real ink; the right one active with its page panel open. */
    private fun screenshotWithPanel(name: String, dark: Boolean) {
        setUp(ink = true)
        val split = SplitViewState(b.id, secondActive = true)
        show(split, dark)
        compose.onNodeWithContentDescription(text(R.string.editor_pages)).performClick()
        compose.waitForIdle()
        // Let the panel slide in and every visible tile render.
        repeat(20) {
            for (v in canvases()) {
                val c = v.controller
                val probe = Bitmap.createBitmap(c.viewport.width.toInt().coerceAtLeast(1), c.viewport.height.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                c.renderer.drawPages(Canvas(probe))
                waitUntil(message = "tiles") { c.tiles.isIdle }
            }
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
        }
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    }
}

/** Phones and narrow windows never show or offer the split. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SplitViewNarrowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun check() {
        warmUpNativeGraphics()
        val app = testContainer()
        resetSettings(app)
        val a = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "A", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE)) }
        val b = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "B", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE)) }
        // Even a split saved on a wide window shows one notebook here.
        val split = SplitViewState(b.id)
        compose.setContent {
            TestApp(app) { EditorScreen(a.id, null, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, split = split) }
        }
        compose.waitForIdle()
        waitUntil(message = "canvas") { countCanvases() == 1 }
        compose.waitForIdle()
        assertEquals(0, SharedPages.controllerCount(b.id))
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.action_more)).performClick()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText(compose.activity.getString(R.string.editor_split_choose)).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText(compose.activity.getString(R.string.editor_split_close)).fetchSemanticsNodes().size)
        assertEquals(1, countCanvases())
    }

    private fun countCanvases(): Int {
        var n = 0
        fun find(v: View) {
            if (v is CanvasHostView) n++
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        find(compose.activity.window.decorView)
        return n
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun phone() = check()

    @Test
    @Config(qualifiers = Devices.SPLIT)
    fun narrowWindow() = check()

    @Test
    @Config(qualifiers = Devices.TABLET_PORTRAIT)
    fun portraitTabletBelowTheExpandedWidth() = check()

    /** Turned to portrait while writing in the right pane: that notebook stays on screen. */
    @Test
    @Config(qualifiers = Devices.TABLET_PORTRAIT)
    fun narrowingKeepsTheActiveNotebookOnScreen() {
        warmUpNativeGraphics()
        val app = testContainer()
        resetSettings(app)
        val a = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Mechanik", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE)) }
        val b = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Vokabeln", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE)) }
        val split = SplitViewState(b.id, secondActive = true)
        compose.setContent {
            TestApp(app) { EditorScreen(a.id, null, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, split = split) }
        }
        compose.waitForIdle()
        waitUntil(message = "canvas") { countCanvases() == 1 }
        compose.waitForIdle()
        assertEquals(listOf(b.id), canvasDocs())
        assertEquals(0, SharedPages.controllerCount(a.id))
        // The split is kept for a wide window again.
        assertEquals(b.id, split.secondDocId)
        assertTrue(split.secondActive)
    }

    private fun canvasDocs(): List<String> {
        val out = ArrayList<String>()
        fun find(v: View) {
            if (v is CanvasHostView) out += v.controller.docId
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        find(compose.activity.window.decorView)
        return out
    }
}
