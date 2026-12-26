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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.components.BnSnackbarHost
import de.finnbusse.betternotes.core.ui.components.CanvasCovers
import de.finnbusse.betternotes.core.ui.components.LocalCanvasCovers
import de.finnbusse.betternotes.core.ui.components.coversCanvas
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.feature.editor.SplitHost
import de.finnbusse.betternotes.feature.editor.SplitPanes
import de.finnbusse.betternotes.feature.editor.SplitScene
import de.finnbusse.betternotes.feature.editor.SplitSide
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.editor.SplitWish
import de.finnbusse.betternotes.feature.editor.TextEditInfo
import de.finnbusse.betternotes.feature.editor.rememberSplitDesk
import de.finnbusse.betternotes.feature.editor.splitGapColor
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.pretendAudio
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
    private var between = emptyList<Color>()

    /** The editor with a canvas of one colour. */
    private fun assertCovered(
        what: String,
        tool: Tool = Tool.PEN,
        anchor: ToolbarAnchor = ToolbarAnchor.BOTTOM,
        selection: SelectionInfo? = null,
        textEdit: TextEditInfo? = null,
        dark: Boolean = false,
        audio: AudioState = AudioState.Idle,
        leaves: (EditorChromeState.() -> Unit)? = null,
        chrome: EditorChromeState.() -> Unit = {},
    ) {
        val fixture = EditorFixture()
        runBlocking { fixture.container.settings.update { it.copy(pagePanelExpanded = false) } }
        val state = EditorChromeState().apply(chrome)
        val spoken = if (audio is AudioState.Recording) audio.copy(docId = fixture.document.id) else audio
        fixture.container.pretendAudio(spoken)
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
        between = emptyList()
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
        val none = between.map { it.toArgb() }
        var seen = 0
        val bare = px.indices.filter { i ->
            if (px[i] == plain || px[i] in none) return@filter false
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
        for (anchor in ToolbarAnchor.entries) assertCovered("a recording with the toolbar at $anchor", anchor = anchor, audio = AudioState.Recording("", "r", 0, 134_000, 0.6f))
        assertCovered("focus mode") { focusMode = true }
        for (dark in listOf(false, true)) assertCovered("focus mode with a recording", dark = dark, audio = AudioState.Recording("", "r", 0, 134_000, 0.6f)) { focusMode = true }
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
        for (dark in listOf(false, true)) {
            val state = SnackbarHostState()
            assertCovered("a message, dark: $dark", EditorFixture(), dark) {
                LaunchedEffect(state) { state.showSnackbar("Page deleted", "Undo", duration = SnackbarDuration.Indefinite) }
                Box(Modifier.fillMaxSize().background(paper)) { BnSnackbarHost(state, Modifier.align(Alignment.BottomCenter)) }
            }
        }
    }

    /** Two halves of one colour; between them is the desk, which is no canvas. Halves that [pass] each other leave it bare at their outer edges, too. */
    @Composable
    private fun Halves(split: SplitViewState, axis: Orientation, pass: Boolean = false) {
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
        between = listOfNotNull(splitGapColor(), BnTheme.backdrop.takeIf { pass })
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
            fun check(what: String, split: SplitViewState, pass: Boolean = false, change: SplitViewState.() -> Unit) =
                assertCovered("$what, $axis", EditorFixture(), leaves = { split.change() }, frames = 40) { Halves(split, axis, pass) }
            check("one more comes", SplitViewState()) { open("other") }
            check("the last goes", SplitViewState("other")) { closeSide(SplitSide.END, "own") }
            check("they change places", SplitViewState("other"), pass = true) { swap() }
            check("one asks for a notebook", SplitViewState("other")) { choose(SplitSide.END) }
            for (split in listOf(SplitViewState(), SplitViewState("other"))) {
                check("a tab is held over a half, split ${split.isSplit}", split) { offer("third", SplitSide.START, "own") }
            }
            check("one of them is held over the other half", SplitViewState("other"), pass = true) { offer("own", SplitSide.END, "own") }
        }
    }

    /** In the strip, out of it, as a card, on its way home and on its way into something large. */
    @Test
    fun aLiftedTab() {
        for (dark in listOf(false, true)) for (goal in listOf(DpSize(120.dp, 44.dp), DpSize(800.dp, 560.dp))) {
            val lift = TabLiftState()
            val spot = TabSpot()
            assertCovered("a tab on its way to $goal", EditorFixture(), dark, leaves = { lift.letGo(Offset.Zero) }, frames = 24) {
                Box(Modifier.fillMaxSize().background(paper))
                Box { Box(Modifier.offset(200.dp, 22.dp).size(goal).onGloballyPositioned { spot.at = it }) }
                LaunchedEffect(Unit) {
                    lift.take(LiftedTab("tab", "tab", "Mechanik", active = true, coverColor = 1, spot), Offset(240f, 44f))
                    for (y in 44..520 step 14) {
                        lift.moveTo(Offset(240f + y, y.toFloat())) {}
                        withFrameNanos {}
                    }
                }
                LiftedTabLayer(lift)
            }
        }
    }

    /** The bars with two notebooks: their capsule, the names beside the page numbers, the menus. */
    @Test
    fun theChromeOfTwoNotebooks() {
        for (axis in Orientation.entries) for (dark in listOf(false, true)) {
            val fixture = EditorFixture()
            val own = fixture.document.id
            val state = EditorChromeState().apply { dividerBounds = Rect(624f, 364f, 656f, 436f) }
            val split = SplitViewState("other")
            assertCovered("two notebooks, $axis", fixture, dark, leaves = { state.popover = null }, frames = 40) {
                val desk = rememberSplitDesk()
                val density = LocalDensity.current
                val scene = remember { SplitScene().next(SplitWish.of(own, split, axis)).also { scene -> scene.papers.forEach { it.controller = fixture.controller(Tool.PEN) } } }
                SideEffect {
                    desk.onWindow(IntSize(1280, 800), density, LayoutDirection.Ltr)
                    desk.show(scene, 0.5f)
                }
                val host = SplitHost(split, axis, own, desk, scene, remember { SplitChooserState() }, remember { TabLiftState() }) {}
                EditorScaffold(
                    docId = own,
                    controller = remember { fixture.controller(Tool.PEN) },
                    onBack = {},
                    onSwitchDocument = {},
                    chrome = state,
                    dockState = remember { ToolbarDockState(ToolbarAnchor.BOTTOM) },
                    split = host,
                    canvas = { modifier, _ -> Box(modifier.background(paper)) },
                )
                LaunchedEffect(Unit) { state.popover = ChromePopover.Divider(byKey = false) }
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
