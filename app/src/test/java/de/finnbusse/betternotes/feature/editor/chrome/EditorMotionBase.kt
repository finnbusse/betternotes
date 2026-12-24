package de.finnbusse.betternotes.feature.editor.chrome

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.feature.editor.SelectionInfo
import de.finnbusse.betternotes.testing.TestApp
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.robolectric.shadows.ShadowLooper

/** A controller whose content the test changes while the editor is shown. */
internal class MovableController(fixture: EditorFixture, tool: Tool, page: Int) :
    FakeEditorController(fixture.document, fixture.pages, page = page, tool = tool) {
    fun select(info: SelectionInfo?) {
        mutableSelection.value = info
    }

    fun writing(on: Boolean) {
        mutableIsDrawing.value = on
    }

    var undone = 0

    override fun undo() {
        undone++
    }

    /** The notebook has other pages now. */
    fun nowHas(pages: List<PageEntity>) {
        mutablePages.value = pages
    }

    fun tell(event: EditorEvent) {
        mutableEvents.tryEmit(event)
    }
}

internal val threeStrokes = SelectionInfo("p", 3, NativeEngine.KIND_STROKE, Rect(430f, 330f, 760f, 470f))

/** The whole editor over a stand-in for the canvas, looked at frame by frame. */
abstract class EditorMotionBase(effects: CoroutineContext = EmptyCoroutineContext) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(effects)

    internal lateinit var fixture: EditorFixture
    internal lateinit var controller: MovableController
    internal val chrome = EditorChromeState()
    internal lateinit var dock: ToolbarDockState

    /** What was felt, in order. */
    internal val felt = mutableListOf<HapticFeedbackType>()

    /** How often "back" went through to what lies under the editor. */
    internal var leftTheEditor = 0

    /** Where the page was touched: that is, nothing lay above it. */
    internal val touched = mutableListOf<Offset>()

    /** The room the canvas was given, whenever it was laid out anew. */
    internal var padding: PaddingValues = PaddingValues(0.dp)

    @Composable
    private fun Page(modifier: Modifier, room: PaddingValues) {
        padding = room
        val touches = Modifier.pointerInput(Unit) { awaitEachGesture { touched += awaitFirstDown().position } }
        Box(modifier.then(touches).background(BnTheme.backdrop).padding(room).padding(horizontal = 60.dp)) {
            Box(Modifier.fillMaxSize().background(Color.White))
        }
    }

    internal fun show(anchor: ToolbarAnchor = ToolbarAnchor.BOTTOM, tool: Tool = Tool.PEN, page: Int = 2, notebook: EditorFixture = EditorFixture(), before: EditorChromeState.() -> Unit = {}) {
        fixture = notebook
        // Settings outlive a test within a process.
        runBlocking { fixture.container.settings.update { it.copy(hapticFeedback = true) } }
        controller = MovableController(fixture, tool, page)
        chrome.before()
        dock = ToolbarDockState(anchor)
        val hand = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                felt += hapticFeedbackType
            }
        }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.addCallback { leftTheEditor++ } }
        compose.setContent {
            TestApp(fixture.container) {
                CompositionLocalProvider(LocalHapticFeedback provides hand) {
                    EditorScaffold(
                        docId = fixture.document.id,
                        controller = controller,
                        onBack = {},
                        onSwitchDocument = {},
                        onOpenInNewWindow = {},
                        chrome = chrome,
                        dockState = dock,
                        canvas = { modifier, room -> Page(modifier, room) },
                    )
                }
            }
        }
        settle()
        felt.clear()
    }

    /** Lets everything arrive, the pictures of the pages too; the clock stands still afterwards. */
    internal fun settle() {
        compose.mainClock.autoAdvance = true
        repeat(8) {
            compose.waitForIdle()
            Thread.sleep(20)
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    internal fun frame(count: Int = 1) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    internal fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    /** How often anything was composed anew. */
    internal fun changes(): Long = Recomposer.runningRecomposers.value.sumOf { it.changeCount }

    /** In how many of the next [frames] something was composed. */
    internal fun composedIn(frames: Int): Int = (1..frames).count {
        val before = changes()
        frame()
        changes() != before
    }

    internal fun string(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)
    internal fun button(label: Int): SemanticsNodeInteraction = compose.onAllNodesWithContentDescription(string(label)).onFirst()
    internal fun words(text: Int): SemanticsNodeInteraction = compose.onAllNodesWithText(string(text)).onFirst()

    /** A finger that is quicker than what it taps. */
    internal fun tap(at: Offset) = compose.onRoot().performTouchInput {
        down(at)
        up()
    }

    internal fun shown(label: Int): Boolean =
        compose.onAllNodesWithContentDescription(string(label)).fetchSemanticsNodes(false).isNotEmpty() ||
            compose.onAllNodesWithText(string(label)).fetchSemanticsNodes(false).isNotEmpty()

    /** Where a node is drawn at the moment, layers and all. Asked from node to node: `localToRoot` remembers places that are no more. */
    private fun SemanticsNode.place(): Rect = layoutInfo.coordinates.let { it.findRootCoordinates().localBoundingBoxOf(it, clipBounds = false) }
    internal fun SemanticsNode.drawnAt(): Offset = place().topLeft
    internal fun placeOf(label: Int): Rect = button(label).fetchSemanticsNode("").place()
    internal fun placeOf(text: String): Rect = compose.onAllNodesWithText(text).onFirst().fetchSemanticsNode("").place()

    /** What is seen of the editor. */
    internal class Picture(private val width: Int, private val px: IntArray) {
        operator fun get(x: Int, y: Int): Int = px[y * width + x]

        /** How light a point is, 0..255. */
        fun light(x: Int, y: Int): Int = get(x, y).let { ((it shr 16 and 255) * 299 + (it shr 8 and 255) * 587 + (it and 255) * 114) / 1000 }
    }

    internal fun picture(): Picture {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        return Picture(bmp.width, IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) })
    }

    @Suppress("UNCHECKED_CAST")
    internal fun audio(state: AudioState) {
        val audio = fixture.container.audio
        val core = audio.javaClass.getDeclaredField("core").apply { isAccessible = true }.get(audio)!!
        val field = core.javaClass.getDeclaredField("_state").apply { isAccessible = true }
        (field.get(core) as MutableStateFlow<AudioState>).value = state
    }

    internal fun recording() = AudioState.Recording(fixture.document.id, "r", 0, 134_000, 0.6f)
    internal fun playing() = AudioState.Playing(
        RecordingEntity("a", fixture.document.id, null, "Lecture", "a.m4a", 0, 1_832_000, 1_200_000), 612_000, playing = true,
    )
}
