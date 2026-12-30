package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.chrome.ChromeSheet
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

private const val TABLET_DE = "de-w1280dp-h800dp-land-mdpi"
private const val PHONE_DE = "de-w412dp-h915dp-port-xhdpi"

/** The way back to an earlier state of a page in the real editor (`build/outputs/roborazzi/states_*.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TABLET_DE)
class EarlierStatesScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: AppContainer
    private lateinit var docId: String
    private lateinit var pageId: String
    private var controller: CanvasEditorController? = null

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
    }

    @After
    fun tearDown() {
        controller?.dispose()
    }

    private fun at(daysAgo: Long, hour: Int, minute: Int): Long =
        LocalDate.now().minusDays(daysAgo).atTime(LocalTime.of(hour, minute)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** A page that grew over a week and was nearly erased today, with its states. */
    private fun seed(type: DocumentType = DocumentType.NOTEBOOK) = runBlocking {
        docId = app.library.createDocument(type, "Physik Q1", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.IVORY)).id
        pageId = app.pages.getFirstPage(docId)!!.id
        if (type == DocumentType.NOTEBOOK) repeat(3) { app.pages.addPage(docId) }
        fun state(savedAt: Long, content: (Long) -> Unit) {
            RealInk.fill(app, docId, pageId, content)
            runBlocking { app.pageStore.awaitClosed() }
            val file = File(app.files.earlierDir(docId, pageId), "${savedAt + 60_000}-$savedAt.bnp")
            file.parentFile!!.mkdirs()
            app.files.pageFile(docId, pageId).copyTo(file, overwrite = true)
        }
        fun lines(page: Long, from: Int, count: Int) = repeat(count) { n ->
            val line = from + n
            RealInk.scribble(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF1B2A4A.toInt(), 1.8f, 60f, 380f + 40f * (line % 4), 380f + 34f * line, seed = 17f * line)
        }
        state(at(6, 9, 12)) { lines(it, 0, 2) }
        state(at(1, 13, 5)) { RealInk.lectureNotes(it) }
        state(at(0, 8, 14)) { lines(it, 2, 4) }
        state(at(0, 10, 42)) { lines(it, 6, 5) }
        app.files.pageFile(docId, pageId).setLastModified(at(0, 10, 42))
        app.files.earlierRoot.walkTopDown().filter { it.isFile }.forEach { file -> assertEquals(file.name, NativeEngine.FILE_VALID, NativeEngine.pageFileCheck(file.path, true)) }
        RealInk.fill(app, docId, pageId) { page ->
            NativeEngine.selectAll(page, NativeEngine.KIND_ALL, FloatArray(4))
            NativeEngine.selectionDelete(page, FloatArray(4))
            RealInk.scribble(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF1B2A4A.toInt(), 1.8f, 60f, 330f, 108f)
        }
        app.pageStore.awaitClosed()
    }

    private fun open(dark: Boolean = false, chrome: EditorChromeState = EditorChromeState().apply { pagePanelOpen = true }) {
        val c = CanvasEditorController(app, docId, null)
        controller = c
        compose.setContent {
            TestApp(app, dark) {
                EditorScaffold(docId, c, onBack = {}, onSwitchDocument = {}, chrome = chrome)
            }
        }
        compose.waitForIdle()
        waitUntil(message = "page") { c.slots.isNotEmpty() && c.slots[0].engine != null && c.host != null && c.viewport.hasSize }
        settle()
    }

    private fun settle() {
        repeat(20) {
            compose.waitForIdle()
            Thread.sleep(40)
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    /** Tiles arrive on their own time; what the page shows once they are there. */
    private fun tiles(): Bitmap {
        val c = controller!!
        val probe = Bitmap.createBitmap(c.viewport.width.toInt(), c.viewport.height.toInt(), Bitmap.Config.ARGB_8888)
        repeat(10) {
            c.renderer.drawPages(Canvas(probe))
            waitUntil(message = "tiles") { c.tiles.isIdle }
            compose.waitForIdle()
        }
        return probe
    }

    private fun capture(name: String) = captureScreenRoboImage("build/outputs/roborazzi/$name.png")

    private fun strokes() = NativeEngine.pageElementCount(controller!!.slots[0].engine!!.handle, NativeEngine.KIND_ALL)

    /** From the open panel to the sheet with the states of the first page. */
    private fun openStates() {
        compose.onNodeWithContentDescription("Auswählen").performClick()
        settle()
        compose.onNodeWithText("1").performClick()
        settle()
        compose.onAllNodesWithContentDescription("Mehr").onLast().performClick()
        settle()
        compose.onNodeWithText("Frühere Stände").performClick()
        settle()
    }

    @Test
    fun fromThePanelToAnEarlierStateAndBack() {
        seed()
        open()
        openStates()
        capture("states_sheet")
        for (time in listOf("Heute, 10:42", "Heute, 08:14", "Gestern, 13:05")) compose.onNodeWithText(time).assertExists()
        compose.onNodeWithText("Heute, 10:42").performClick()
        settle()
        capture("states_large")
        val before = strokes()
        compose.onNodeWithText("Diesen Stand wiederherstellen").performClick()
        settle()
        assertEquals("the open page shows it", 22, strokes())
        compose.onNodeWithText("Wiederhergestellt: Heute, 10:42").assertExists()
        val page = tiles()
        val red = (0 until page.width).any { x -> (0 until page.height).any { y -> page.getPixel(x, y).let { Color.red(it) > 200 && Color.green(it) < 90 && Color.blue(it) < 90 } } }
        assertTrue("the red line is on the screen again", red)
        capture("states_restored")
        compose.onNodeWithText("Rückgängig").performClick()
        settle()
        assertEquals("and back again", before, strokes())
    }

    @Test
    fun undoInTheEditorTakesItBackToo() {
        seed()
        open()
        openStates()
        compose.onNodeWithText("Gestern, 13:05").performClick()
        settle()
        compose.onNodeWithText("Diesen Stand wiederherstellen").performClick()
        settle()
        assertEquals(13, strokes())
        controller!!.undo()
        settle()
        assertEquals(1, strokes())
        controller!!.redo()
        settle()
        assertEquals(13, strokes())
    }

    @Test
    fun dark() {
        seed()
        open(dark = true)
        openStates()
        capture("states_sheet_dark")
        compose.onNodeWithText("Gestern, 13:05").performClick()
        settle()
        capture("states_large_dark")
    }

    @Test
    fun aPageWithoutStatesCannotGoBack() {
        seed()
        open()
        compose.onNodeWithContentDescription("Auswählen").performClick()
        settle()
        compose.onNodeWithText("2").performClick()
        settle()
        compose.onAllNodesWithContentDescription("Mehr").onLast().performClick()
        settle()
        compose.onNodeWithText("In anderes Heft kopieren …").assertIsEnabled()
        // It keeps its place among the others.
        compose.onNodeWithText("Frühere Stände").assertIsNotEnabled()
        capture("states_none")
    }

    @Test
    fun aWhiteboardHasThemInItsMenu() {
        seed(DocumentType.WHITEBOARD)
        open(chrome = EditorChromeState())
        compose.onNodeWithContentDescription("Mehr").performClick()
        settle()
        compose.onNodeWithText("Whiteboard anpassen").performClick()
        settle()
        capture("states_whiteboard_menu")
        compose.onNodeWithText("Frühere Stände").performClick()
        settle()
        capture("states_whiteboard")
        compose.onNodeWithText("Heute, 10:42").performClick()
        settle()
        compose.onNodeWithText("Diesen Stand wiederherstellen").performClick()
        settle()
        assertEquals(22, strokes())
        compose.onNode(hasText("Rückgängig")).assertExists()
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phone() {
        seed()
        open(chrome = EditorChromeState().apply { sheet = ChromeSheet.Pages })
        compose.onNodeWithContentDescription("Auswählen").performClick()
        settle()
        compose.onNodeWithText("1").performClick()
        settle()
        capture("states_phone_selected")
        // The pill has room for all that can be done with a page.
        compose.onNodeWithContentDescription("Frühere Stände").performClick()
        settle()
        capture("states_phone")
        compose.onNodeWithText("Heute, 10:42").performClick()
        settle()
        capture("states_phone_large")
        compose.onNodeWithText("Diesen Stand wiederherstellen").performClick()
        settle()
        assertEquals(22, strokes())
        capture("states_phone_restored")
    }
}
