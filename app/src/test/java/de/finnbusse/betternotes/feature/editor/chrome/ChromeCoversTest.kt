package de.finnbusse.betternotes.feature.editor.chrome

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.core.ui.components.LocalCanvasCovers
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.feature.editor.SplitPanes
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.editor.TextEditInfo
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Wet ink is drawn above the window's content where nothing covers the canvas. So everything the
 * editor lays over it has to say so: over a canvas of one plain colour, every pixel of another one
 * belongs to a cover.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ChromeCoversTest {
    private val paper = Color(0xFF00FF00)

    /** The editor with a canvas of one colour. */
    private fun assertCovered(
        what: String,
        tool: Tool = Tool.PEN,
        anchor: ToolbarAnchor = ToolbarAnchor.BOTTOM,
        selection: SelectionInfo? = null,
        textEdit: TextEditInfo? = null,
        dark: Boolean = false,
        leaves: (EditorChromeState.() -> Unit)? = null,
        chrome: EditorChromeState.() -> Unit = {},
    ) {
        val fixture = EditorFixture()
        runBlocking { fixture.container.settings.update { it.copy(pagePanelExpanded = false) } }
        val state = EditorChromeState().apply(chrome)
        assertCovered(what, fixture, dark, leaves = leaves?.let { { state.it() } }) {
            EditorScaffold(
                docId = fixture.document.id,
                controller = fixture.controller(tool, selection, textEdit),
                onBack = {},
                onSwitchDocument = {},
                onOpenInNewWindow = {},
                chrome = state,
                dockState = ToolbarDockState(anchor),
                canvas = { modifier, _ -> Box(modifier.background(paper)) },
            )
        }
    }

    @OptIn(ExperimentalTestApi::class)
    private fun assertCovered(what: String, fixture: EditorFixture, dark: Boolean = false, leaves: (() -> Unit)? = null, content: @Composable () -> Unit) {
        val covers = CanvasCovers()
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(fixture.container, dark) { CompositionLocalProvider(LocalCanvasCovers provides covers, content = content) }
            }
            // on the way as well as at rest: popovers grow and slide
            for (ms in longArrayOf(0, 48, 100, 500, 1500)) {
                mainClock.advanceTimeBy(ms)
                waitForIdle()
                assertCovered("$what after $ms ms", activity!!, covers)
            }
            if (leaves == null) return@runAndroidComposeUiTest
            mainClock.autoAdvance = false
            leaves()
            repeat(6) {
                mainClock.advanceTimeByFrame()
                waitForIdle()
                assertCovered("$what that goes, frame $it", activity!!, covers)
            }
        }
    }

    private fun assertCovered(what: String, activity: ComponentActivity, covers: CanvasCovers) {
        val window = activity.window.decorView
        val bmp = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(activity.window, bmp, {}, Handler(Looper.getMainLooper()))
        val px = IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }
        val plain = paper.value.shr(32).toInt()
        var seen = 0
        val bare = px.indices.filter { i ->
            if (px[i] == plain) return@filter false
            seen++
            val x = (i % bmp.width).toFloat()
            val y = (i / bmp.width).toFloat()
            !covers.touch(x, y, x + 1f, y + 1f)
        }
        assertTrue("$what: the canvas is seen", seen < px.size * 9 / 10)
        assertTrue("$what: something lies above it", seen > 0)
        val at = bare.take(1).map { "${it % bmp.width}, ${it / bmp.width}: ${"%08x".format(px[it])}" }
        val box = if (bare.isEmpty()) null else android.graphics.Rect(bare.minOf { it % bmp.width }, bare.first() / bmp.width, bare.maxOf { it % bmp.width } + 1, bare.last() / bmp.width + 1)
        assertEquals("$what: drawn above the canvas and covered by nothing, in $box, first at $at", 0, bare.size)
    }

    @Test
    fun theBars() {
        assertCovered("the editor")
        assertCovered("the editor, dark", dark = true)
        assertCovered("the toolbar at the top", tool = Tool.ERASER, anchor = ToolbarAnchor.TOP)
        assertCovered("the toolbar at the side", anchor = ToolbarAnchor.END)
        assertCovered("the folded toolbar") { toolbarCollapsed = true }
        assertCovered("focus mode") { focusMode = true }
        assertCovered("the hint for the pen") { stylusHint = true }
        assertCovered("reading", tool = Tool.PAN) { toolBeforeReading = Tool.PEN }
    }

    @Test
    fun thePopovers() {
        for (tool in listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.SHAPE, Tool.LASER)) {
            assertCovered("the options of $tool", tool = tool) { popover = ChromePopover.ToolOptions(tool) }
        }
        assertCovered("options at the side", anchor = ToolbarAnchor.START) { popover = ChromePopover.ToolOptions(Tool.PEN) }
        assertCovered("insert") { popover = ChromePopover.Insert }
        assertCovered("more") { popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f)) }
        assertCovered("the menu of the page") { popover = ChromePopover.Context(Offset(520f, 360f), Offset(520f, 360f), false) }
    }

    @Test
    fun whatGoes() {
        assertCovered("a menu", leaves = { popover = null }) { popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f)) }
        assertCovered("one menu for another", leaves = { popover = ChromePopover.Insert }) { popover = ChromePopover.ToolOptions(Tool.PEN) }
        assertCovered("everything", leaves = { focusMode = true })
        assertCovered("search", leaves = { findOpen = false }) { findOpen = true }
    }

    @Test
    fun thePanels() {
        assertCovered("the pages") { pagePanelOpen = true }
        assertCovered("search") { findOpen = true }
    }

    @Test
    fun whatStandsAtTheContent() {
        assertCovered("a selection", tool = Tool.LASSO, selection = SelectionInfo("p", 3, NativeEngine.KIND_STROKE, Rect(430f, 330f, 760f, 470f)))
        assertCovered("a text", tool = Tool.TEXT, textEdit = TextEditInfo("p", 1, Rect(420f, 380f, 820f, 460f), bold = true, list = 1, fontSize = 16f))
    }

    @Test
    fun aMessage() {
        val state = SnackbarHostState()
        assertCovered("a message", EditorFixture()) {
            LaunchedEffect(state) { state.showSnackbar("Page deleted", "Undo", duration = SnackbarDuration.Indefinite) }
            Box(Modifier.fillMaxSize().background(paper)) { BnSnackbarHost(state, Modifier.align(Alignment.BottomCenter)) }
        }
    }

    @Test
    fun theHandleOfTheSplitView() {
        assertCovered("the split view", EditorFixture()) {
            Box(Modifier.fillMaxSize().background(paper)) {
                SplitPanes(SplitViewState("other", 0.5f), PaddingValues(), {}, { _, _ -> }, { _, _ -> })
            }
        }
    }

    @Test
    @Config(qualifiers = Devices.SPLIT)
    fun inHalfAWindow() {
        assertCovered("the editor")
        assertCovered("the options of the pen") { popover = ChromePopover.ToolOptions(Tool.PEN) }
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun onAPhone() {
        assertCovered("the editor")
        assertCovered("the options of the pen") { popover = ChromePopover.ToolOptions(Tool.PEN) }
        assertCovered("search") { findOpen = true }
    }
}
