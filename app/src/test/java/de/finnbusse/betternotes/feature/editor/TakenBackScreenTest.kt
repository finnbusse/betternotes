package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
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
import de.finnbusse.betternotes.feature.editor.chrome.StickerCatalog
import de.finnbusse.betternotes.feature.editor.chrome.StickerSheetContent
import de.finnbusse.betternotes.feature.editor.chrome.UserStickers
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
import java.util.concurrent.TimeUnit

/** What one tap deletes or changes in the editor, one more tap brings back (`docs/DATA-SAFETY.md`, "What one tap can take away"). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class TakenBackScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: AppContainer
    private lateinit var docId: String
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

    private fun settle() {
        repeat(15) {
            compose.waitForIdle()
            Thread.sleep(30)
            ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    private fun open(chrome: EditorChromeState) {
        runBlocking {
            docId = app.library.createDocument(DocumentType.NOTEBOOK, "Physik Q1", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.IVORY)).id
            app.pages.addPage(docId, 1, PageSpec(595f, 842f, PaperTemplate.GRID, PaperColors.WHITE))
            app.pages.addPage(docId, 2, PageSpec(595f, 842f, PaperTemplate.DOTTED, PaperColors.MINT))
            RealInk.fill(app, docId, pages()[1].id) { RealInk.lectureNotes(it) }
            app.pageStore.awaitClosed()
        }
        val c = CanvasEditorController(app, docId, null)
        controller = c
        compose.setContent {
            TestApp(app) { EditorScaffold(docId, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, chrome = chrome) }
        }
        compose.waitForIdle()
        waitUntil(message = "page") { c.slots.isNotEmpty() && c.slots[0].engine != null && c.host != null && c.viewport.hasSize }
        settle()
    }

    private fun pages(): List<PageEntity> = runBlocking { app.pages.getPages(docId) }

    @Test
    fun aDeletedPageComesBackFromTheSnackbar() {
        open(EditorChromeState().apply { pagePanelOpen = true })
        val before = pages().map { it.id }
        compose.onNodeWithContentDescription("Auswählen").performClick()
        settle()
        compose.onNodeWithText("2").performClick()
        settle()
        compose.onAllNodesWithContentDescription("Mehr").onLast().performClick()
        settle()
        compose.onNodeWithText("Löschen").performClick()
        settle()
        compose.onNodeWithText("Seite löschen?", substring = true).assertExists()
        compose.onNodeWithText("Löschen").performClick()
        settle()
        assertEquals(listOf(before[0], before[2]), pages().map { it.id })
        captureScreenRoboImage("build/outputs/roborazzi/undo_page_deleted.png")
        compose.onNodeWithText("Seite gelöscht").assertExists()
        compose.onNodeWithText("Rückgängig").performClick()
        settle()
        assertEquals(before, pages().map { it.id })
        val c = controller!!
        c.scrollToPage(1, animate = false)
        waitUntil(message = "page 2") { settle(); c.slots.size == 3 && c.slots[1].engine != null }
        assertTrue(NativeEngine.pageElementCount(c.slots[1].engine!!.handle, NativeEngine.KIND_ALL) > 5)
        assertTrue("nothing is left in the trash", app.trash.items.value.isEmpty())
    }

    @Test
    fun thePaperOfAWholeNotebookComesBackPageByPage() {
        val chrome = EditorChromeState()
        open(chrome)
        chrome.sheet = ChromeSheet.Paper(allPages = true)
        settle()
        val before = pages().map { Triple(it.template, it.paperColor, it.spacing) }
        val document = runBlocking { app.library.getDocument(docId)!! }
        compose.onNodeWithText("Kariert").performClick()
        settle()
        compose.onNodeWithText("Anwenden").performClick()
        settle()
        assertTrue(pages().all { it.template == PaperTemplate.GRID })
        assertEquals(PaperTemplate.GRID, runBlocking { app.library.getDocument(docId)!!.defaultTemplate })
        compose.onNodeWithText("Papier geändert").assertExists()
        compose.onNodeWithText("Rückgängig").performClick()
        settle()
        assertEquals(before, pages().map { Triple(it.template, it.paperColor, it.spacing) })
        val now = runBlocking { app.library.getDocument(docId)!! }
        assertEquals("new pages follow the old paper again", document.defaultTemplate to document.defaultPaperColor, now.defaultTemplate to now.defaultPaperColor)
    }

    private fun stickers(): List<File> = runBlocking { UserStickers(app.files).list() }

    private fun openStickers(shown: () -> Boolean = { true }) {
        runBlocking {
            for (color in listOf(Color.RED, Color.BLUE)) {
                val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
                val file = UserStickers(app.files).save(bitmap)!!
                file.setLastModified(if (color == Color.RED) 1_000_000 else 2_000_000)
                Thread.sleep(5)
            }
        }
        compose.setContent { TestApp(app) { if (shown()) StickerSheetContent({}, initialCategory = StickerCatalog.categories.size) } }
        settle()
        compose.onNodeWithText("Bearbeiten").performClick()
        settle()
    }

    @Test
    fun anOwnStickerComesBack() {
        openStickers()
        val before = stickers()
        assertEquals(2, before.size)
        compose.onAllNodesWithContentDescription("Löschen").onFirst().performClick()
        settle()
        compose.onNodeWithText("Sticker gelöscht").assertExists()
        captureScreenRoboImage("build/outputs/roborazzi/undo_sticker.png")
        compose.onAllNodesWithContentDescription("Löschen").assertCountEquals(1)
        compose.onNodeWithText("Rückgängig").performClick()
        settle()
        compose.onAllNodesWithContentDescription("Löschen").assertCountEquals(2)
        assertEquals(before, stickers())
    }

    @Test
    fun aDeletedStickerIsGoneOnceItsSheetIsClosed() {
        var shown by mutableStateOf(true)
        openStickers { shown }
        val before = stickers()
        compose.onAllNodesWithContentDescription("Löschen").onFirst().performClick()
        settle()
        assertEquals("not yet", before, stickers())
        shown = false
        settle()
        waitUntil(message = "deleted") { stickers() == before.drop(1) }
        compose.onAllNodesWithText("Rückgängig").assertCountEquals(0)
    }
}
