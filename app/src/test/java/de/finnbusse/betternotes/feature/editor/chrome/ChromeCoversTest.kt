package de.finnbusse.betternotes.feature.editor.chrome

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.core.ui.components.LocalCanvasCovers
import de.finnbusse.betternotes.core.ui.components.coversCanvas
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.feature.editor.SplitPanes
import de.finnbusse.betternotes.feature.editor.SplitSide
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.editor.SplitWish
import de.finnbusse.betternotes.feature.editor.TextEditInfo
import de.finnbusse.betternotes.feature.editor.rememberSplitDesk
import de.finnbusse.betternotes.feature.editor.splitGapColor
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

    /** What is seen where there is no canvas. */
    private var between = Color.Unspecified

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
                chrome = state,
                dockState = ToolbarDockState(anchor),
                canvas = { modifier, _ -> Box(modifier.background(paper)) },
            )
        }
    }

    @OptIn(ExperimentalTestApi::class)
    private fun assertCovered(what: String, fixture: EditorFixture, dark: Boolean = false, leaves: (() -> Unit)? = null, frames: Int = 6, content: @Composable () -> Unit) {
        val covers = CanvasCovers()
        between = Color.Unspecified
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
            repeat(frames) {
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
        val none = between.takeIf { it.isSpecified }?.toArgb() ?: plain
        var seen = 0
        val bare = px.indices.filter { i ->
            if (px[i] == plain || px[i] == none) return@filter false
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

    /** Two halves of one colour; between them is the desk, which is no canvas. */
    @Composable
    private fun Halves(split: SplitViewState, axis: Orientation) {
        val desk = rememberSplitDesk()
        val wish = SplitWish.of("own", split, axis)
        val scene = remember(wish, desk.scene) { desk.scene.next(wish) }
        val fraction = split.fraction
        SideEffect { desk.show(scene, fraction) }
        Box(Modifier.fillMaxSize()) {
            SplitPanes(desk, scene, fraction, PaddingValues(), {}, { _, _, _ -> Box(Modifier.fillMaxSize().background(paper)) }, chooser = { _, _ -> Text("?") })
            // one that is alone has nothing above it
            Box(Modifier.size(20.dp).coversCanvas().background(Color.Red))
        }
        between = splitGapColor()
    }

    @Test
    fun theHalvesOfTheSplitView() {
        for (axis in Orientation.entries) for (dark in listOf(false, true)) for (secondActive in listOf(false, true)) {
            val split = SplitViewState("other", 1f / 3f, secondActive)
            assertCovered("two notebooks, $axis, $secondActive", EditorFixture(), dark) { Halves(split, axis) }
        }
    }

    @Test
    fun theHalvesOnTheirWay() {
        for (axis in Orientation.entries) {
            fun check(what: String, split: SplitViewState, change: SplitViewState.() -> Unit) =
                assertCovered("$what, $axis", EditorFixture(), leaves = { split.change() }, frames = 40) { Halves(split, axis) }
            check("one more comes", SplitViewState()) { open("other") }
            check("the last goes", SplitViewState("other")) { closeSide(SplitSide.END, "own") }
            check("they change places", SplitViewState("other")) { swap() }
            check("one asks for a notebook", SplitViewState("other")) { choose(SplitSide.END) }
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
