package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The document's menu stays short, and nothing it ever offered is more than one level away. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.PHONE)
class OverflowMenuTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val chrome = EditorChromeState()

    private fun text(id: Int) = compose.activity.getString(id)

    private fun named(id: Int): SemanticsMatcher = (hasText(text(id)) or hasContentDescription(text(id))) and hasClickAction()

    private fun shown(id: Int) = compose.onAllNodes(named(id)).fetchSemanticsNodes().isNotEmpty()

    private fun tap(id: Int) {
        compose.onNode(named(id)).performClick()
        compose.waitForIdle()
    }

    private fun open(dark: Boolean = false, whiteboard: Boolean = false, pageText: Boolean = false) {
        val fixture = EditorFixture()
        val controller = if (whiteboard) {
            val board = runBlocking { fixture.container.library.createDocument(DocumentType.WHITEBOARD, "Tafelbild") }
            FakeEditorController(board, runBlocking { fixture.container.pages.getPages(board.id) }, page = 0)
        } else {
            fixture.controller(pageText = pageText)
        }
        compose.setContent {
            TestApp(fixture.container, dark) {
                EditorScaffold(
                    docId = controller.document.value!!.id,
                    controller = controller,
                    onBack = {},
                    onSwitchDocument = {},
                    onOpenInNewWindow = {},
                    chrome = chrome,
                    canvas = { modifier, padding -> PagePlaceholder(modifier, padding) },
                )
            }
        }
        compose.waitForIdle()
        tap(R.string.action_more)
        assertTrue(chrome.popover is ChromePopover.Overflow)
    }

    private fun menuBounds(): Rect = chrome.popoverBounds!!

    private fun screenHeight(): Float = compose.onRoot().fetchSemanticsNode().boundsInRoot.height

    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    @Test
    fun onAPhoneTheMenuCoversLessThanHalfOfTheScreen() {
        open(dark = true)
        shot("editor_de_phone_menu_dark")
        assertTrue("menu ${menuBounds().height} of ${screenHeight()} px", menuBounds().height < screenHeight() * 0.45f)
        tap(R.string.editor_menu_more)
        shot("editor_de_phone_menu_more_dark")
        assertTrue("second level ${menuBounds().height} of ${screenHeight()} px", menuBounds().height < screenHeight() * 0.5f)
    }

    @Test
    fun everythingIsThereOnAPhone() {
        open(pageText = true)
        shot("editor_de_phone_menu")
        listOf(
            R.string.editor_pages, R.string.audio_recordings, R.string.editor_menu_find, R.string.editor_menu_export,
            R.string.editor_paper_title, R.string.editor_read_mode,
        ).forEach { assertTrue(text(it), shown(it)) }
        assertTrue(shown(R.string.editor_menu_bookmark_add) || shown(R.string.editor_menu_bookmark_remove))
        tap(R.string.editor_menu_more)
        shot("editor_de_phone_menu_more")
        listOf(
            R.string.editor_menu_scroll, R.string.editor_menu_zoom_fit, R.string.editor_menu_focus,
            R.string.editor_menu_new_window, R.string.editor_menu_remove_page_text,
        ).forEach { assertTrue(text(it), shown(it)) }
        // Without a pen it cannot be changed, but it says why.
        assertTrue(compose.onAllNodes(hasText(text(R.string.editor_menu_finger))).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun everythingIsThereOnATablet() {
        open()
        shot("editor_de_tablet_menu")
        listOf(
            R.string.editor_menu_find, R.string.editor_menu_export, R.string.editor_paper_title,
            R.string.editor_menu_focus, R.string.editor_read_mode,
        ).forEach { assertTrue(text(it), shown(it)) }
        tap(R.string.editor_menu_more)
        shot("editor_de_tablet_menu_more")
        listOf(R.string.editor_menu_scroll, R.string.editor_menu_zoom_fit, R.string.editor_menu_new_window).forEach { assertTrue(text(it), shown(it)) }
    }

    @Test
    fun aWhiteboardOffersOnlyWhatItHas() {
        open(whiteboard = true)
        shot("editor_de_phone_menu_whiteboard")
        listOf(R.string.audio_recordings, R.string.editor_menu_find, R.string.editor_menu_export, R.string.editor_paper_title).forEach { assertTrue(text(it), shown(it)) }
        assertEquals(0, compose.onAllNodes(hasText(text(R.string.editor_menu_bookmark))).fetchSemanticsNodes().size)
        tap(R.string.editor_menu_more)
        assertTrue(shown(R.string.editor_menu_zoom_fit))
        assertTrue(!shown(R.string.editor_menu_scroll))
    }

    /** Back leaves the second level first, then the menu; and the menu always opens on its first level. */
    @Test
    fun backGoesOneLevelAtATime() {
        open()
        tap(R.string.editor_menu_more)
        assertTrue(!shown(R.string.editor_read_mode))
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertNotNull(chrome.popover)
        assertTrue(shown(R.string.editor_read_mode))
        tap(R.string.editor_menu_more)
        compose.runOnUiThread { chrome.popover = null }
        compose.waitForIdle()
        assertNull(chrome.popover)
        tap(R.string.action_more)
        assertTrue(shown(R.string.editor_read_mode))
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertNull(chrome.popover)
    }

    @Test
    fun paperIsOneEntryAndTheSheetAsksForWhichPages() {
        open()
        tap(R.string.editor_paper_title)
        assertEquals(ChromeSheet.Paper(allPages = false), chrome.sheet)
        assertNull(chrome.popover)
        assertTrue(compose.onAllNodes(hasText(text(R.string.editor_paper_all_pages))).fetchSemanticsNodes().isNotEmpty())
    }
}
