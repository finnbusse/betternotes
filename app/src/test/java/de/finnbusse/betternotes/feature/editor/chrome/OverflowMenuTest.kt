package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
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
        // Settings outlive a test within a process.
        runBlocking { fixture.container.settings.update { AppSettings() } }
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

    private fun adjusts(id: Int = R.string.editor_pages_adjust) = tap(id)

    private fun assertRowSays(id: Int, now: String) {
        compose.onNode(named(id)).assert(hasText(now))
    }

    @Test
    fun onAPhoneTheMenuCoversLessThanHalfOfTheScreen() {
        open(dark = true)
        shot("editor_de_phone_menu_dark")
        assertTrue("menu ${menuBounds().height} of ${screenHeight()} px", menuBounds().height < screenHeight() * 0.35f)
        adjusts()
        shot("editor_de_phone_menu_adjust_dark")
        assertTrue("the page behind ${menuBounds().height} of ${screenHeight()} px", menuBounds().height < screenHeight() * 0.5f)
    }

    @Test
    fun everythingIsThereOnAPhone() {
        open(pageText = true)
        shot("editor_de_phone_menu")
        listOf(
            R.string.editor_pages, R.string.audio_recordings, R.string.editor_menu_find, R.string.editor_menu_export, R.string.editor_read_mode,
        ).forEach { assertTrue(text(it), shown(it)) }
        assertTrue(shown(R.string.editor_menu_bookmark_add) || shown(R.string.editor_menu_bookmark_remove))
        assertRowSays(R.string.editor_pages_adjust, "Gemischt · Vertikal")
        adjusts()
        shot("editor_de_phone_menu_adjust")
        listOf(
            R.string.editor_paper_title, R.string.editor_menu_scroll, R.string.editor_zoom_width, R.string.editor_menu_finger, R.string.editor_menu_focus,
            R.string.editor_menu_remove_page_text,
        ).forEach { assertTrue(text(it), shown(it)) }
        // one thing to touch, and it says whether it is on: without a pen fingers draw
        compose.onNode(hasText(text(R.string.editor_menu_finger)) and isToggleable()).assertIsOn()
    }

    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun everythingIsThereOnATablet() {
        open()
        shot("editor_de_tablet_menu")
        listOf(
            R.string.editor_menu_find, R.string.editor_menu_export, R.string.editor_menu_focus, R.string.editor_read_mode,
        ).forEach { assertTrue(text(it), shown(it)) }
        adjusts()
        shot("editor_de_tablet_menu_adjust")
        listOf(R.string.editor_paper_title, R.string.editor_menu_scroll, R.string.editor_zoom_width, R.string.editor_menu_finger).forEach { assertTrue(text(it), shown(it)) }
        assertTrue("it is in front", !shown(R.string.editor_menu_focus))
    }

    @Test
    fun aWhiteboardOffersOnlyWhatItHas() {
        open(whiteboard = true)
        shot("editor_de_phone_menu_whiteboard")
        listOf(R.string.audio_recordings, R.string.editor_menu_find, R.string.editor_menu_export, R.string.editor_read_mode).forEach { assertTrue(text(it), shown(it)) }
        assertEquals(0, compose.onAllNodes(hasText(text(R.string.editor_menu_bookmark))).fetchSemanticsNodes().size)
        adjusts(R.string.editor_whiteboard_adjust)
        shot("editor_de_phone_menu_whiteboard_adjust")
        assertTrue(shown(R.string.editor_paper_title) && shown(R.string.editor_zoom_all))
        assertTrue(!shown(R.string.editor_menu_scroll))
    }

    /** The menu by itself, as it is in every kind of window. */
    private class Kind(val name: String, val compact: Boolean, val narrow: Boolean, val paged: Boolean, val split: Boolean)

    /** Every row of tiles has two or three: none stands alone, however many a window has. */
    @Test
    @Config(qualifiers = "de-" + Devices.TABLET)
    fun noTileStandsAlone() {
        val kinds = listOf(
            Kind("phone", compact = true, narrow = true, paged = true, split = false),
            Kind("whiteboard on a phone", compact = true, narrow = true, paged = false, split = false),
            Kind("beside the pages", compact = false, narrow = true, paged = true, split = false),
            Kind("beside the pages, two notebooks", compact = false, narrow = true, paged = true, split = true),
            Kind("whiteboard beside something", compact = false, narrow = true, paged = false, split = false),
            Kind("tablet", compact = false, narrow = false, paged = true, split = true),
            Kind("tablet, one notebook", compact = false, narrow = false, paged = true, split = false),
            Kind("whiteboard on a tablet", compact = false, narrow = false, paged = false, split = true),
            Kind("whiteboard, one notebook", compact = false, narrow = false, paged = false, split = false),
        )
        var kind by mutableStateOf(kinds.first())
        val app = testContainer()
        compose.setContent {
            TestApp(app) { Box { key(kind) { Menu(kind.compact, kind.paged, "Liniert", kind.narrow, kind.split) } } }
        }
        val names = listOf(
            R.string.editor_pages, R.string.audio_recordings, R.string.editor_menu_find, R.string.editor_menu_export, R.string.editor_menu_bookmark_add,
            R.string.editor_split_choose, R.string.editor_read_mode, R.string.editor_menu_focus,
        )
        for (one in kinds) {
            kind = one
            compose.waitForIdle()
            val tiles = names.flatMap { compose.onAllNodes(named(it)).fetchSemanticsNodes() }.map { it.boundsInRoot }
            val rows = tiles.groupBy { it.top }.values.map { it.size }
            assertTrue("${one.name}: $rows", tiles.size <= 6 && rows.all { it in 2..3 })
        }
    }

    @Composable
    private fun Menu(compact: Boolean, paged: Boolean, paper: String?, narrow: Boolean, split: Boolean, scrollMode: ScrollMode = ScrollMode.VERTICAL, readMode: Boolean = false) = OverflowMenu(
        OverflowActions(
            onExport = {}, onFind = {}, onAudio = {}, onPages = {}, onPaper = {}, onToggleScrollMode = {}, onZoomToFit = {}, onToggleBookmark = {},
            onToggleFingerDrawing = { fingers = !fingers }, onToggleReadMode = {}, onFocusMode = {}, onRemovePageText = {}, onSplit = if (split) ({}) else null,
        ),
        compact = compact, paged = paged, paper = paper, scrollMode = scrollMode, bookmarked = false, fingerDrawing = fingers, readMode = readMode, narrow = narrow,
    )

    private var fingers by mutableStateOf(false)

    /** A page of a PDF brings its own paper: then there is none to name and none to choose. Pages beside each other are fitted as a whole. */
    @Test
    fun pagesOfAPdfHaveNoPaperAndPagesBesideEachOtherFitAsAWhole() {
        val app = testContainer()
        compose.setContent {
            TestApp(app) { Box { Menu(compact = true, paged = true, paper = null, narrow = true, split = false, scrollMode = ScrollMode.HORIZONTAL, readMode = true) } }
        }
        compose.waitForIdle()
        shot("editor_de_phone_menu_pdf_reading")
        compose.onNode(named(R.string.editor_read_mode)).assertIsOn()
        assertRowSays(R.string.editor_pages_adjust, "Horizontal")
        adjusts()
        shot("editor_de_phone_menu_pdf_adjust")
        assertTrue(!shown(R.string.editor_paper_title) && shown(R.string.editor_zoom_page) && !shown(R.string.editor_zoom_width))
        val finger = compose.onNode(hasText(text(R.string.editor_menu_finger)) and isToggleable()).assertIsOff()
        finger.performClick().assertIsOn()
    }

    @Test
    fun thePaperIsCalledByItsNameOnceForAllPages() {
        val fixture = EditorFixture()
        val ruled = fixture.pages.filter { it.template == PaperTemplate.RULED }
        val pdf = fixture.pages[3].copy(pdfAsset = "a.pdf")
        val own = fixture.pages[3].copy(pdfAsset = OwnPaper.asset("a1"))
        val said = ArrayList<String?>()
        compose.setContent { said += paperInWords(ruled); said += paperInWords(ruled + pdf); said += paperInWords(listOf(pdf)); said += paperInWords(fixture.pages); said += paperInWords(listOf(own, pdf)) }
        compose.waitForIdle()
        assertEquals(listOf("Liniert", "Liniert", null, "Gemischt", "Eigenes"), said.take(5))
    }

    /** Back leaves the second level first, then the menu; and the menu always opens on its first level. */
    @Test
    fun backGoesOneLevelAtATime() {
        open()
        tap(R.string.editor_pages_adjust)
        assertTrue(!shown(R.string.editor_read_mode))
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertNotNull(chrome.popover)
        assertTrue(shown(R.string.editor_read_mode))
        tap(R.string.editor_pages_adjust)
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
        adjusts()
        tap(R.string.editor_paper_title)
        assertEquals(ChromeSheet.Paper(allPages = false), chrome.sheet)
        assertNull(chrome.popover)
        assertTrue(compose.onAllNodes(hasText(text(R.string.editor_paper_all_pages))).fetchSemanticsNodes().isNotEmpty())
    }
}
