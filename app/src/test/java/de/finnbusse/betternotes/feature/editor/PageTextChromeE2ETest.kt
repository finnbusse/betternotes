package de.finnbusse.betternotes.feature.editor

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.chrome.ChromePopover
import de.finnbusse.betternotes.feature.editor.chrome.EditorChromeState
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import de.finnbusse.betternotes.testing.waitFor
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Page text from the chrome: the insert menu starts it, the overflow menu removes it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PageTextChromeE2ETest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: AppContainer
    private var controller: CanvasEditorController? = null

    @After
    fun tearDown() {
        controller?.dispose()
    }

    @Test
    fun insertMenuStartsPageTextAndOverflowRemovesIt() {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Essay", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
        }
        val c = CanvasEditorController(app, doc.id, null)
        controller = c
        val chrome = EditorChromeState()
        compose.setContent {
            TestApp(app, false) {
                EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, chrome = chrome)
            }
        }
        compose.waitForIdle()
        compose.waitFor("page") { c.slots.isNotEmpty() && c.slots[0].engine != null && c.host != null && c.viewport.hasSize }

        chrome.popover = ChromePopover.Insert
        compose.waitForIdle()
        compose.onNodeWithText("Page text").performClick()
        compose.waitForIdle()
        compose.waitFor("page text editing") { c.textEdit.value?.pageText == true }
        // the sticky-note fill does not apply to page text
        compose.onAllNodesWithContentDescription("Note colour").assertCountEquals(0)

        // the editing overlay takes the typing
        val et = generateSequence(listOf<android.view.View>(compose.activity.window.decorView)) { level ->
            level.flatMap { v -> if (v is android.view.ViewGroup) (0 until v.childCount).map { v.getChildAt(it) } else emptyList() }.ifEmpty { null }
        }.flatten().filterIsInstance<android.widget.EditText>().first()
        et.text.insert(0, "Typed into the page.")
        compose.waitForIdle()
        c.finishTextEditing()
        compose.waitForIdle()
        compose.waitFor("page text saved") { c.textEdit.value == null && c.hasPageText.value }

        chrome.popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f))
        compose.waitForIdle()
        compose.onNodeWithText("More options").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Remove page text").performClick()
        compose.waitForIdle()
        compose.waitFor("page text removed") { !c.hasPageText.value }
        assertFalse(c.hasPageText.value)
        assertTrue(c.canUndo.value)
    }
}
