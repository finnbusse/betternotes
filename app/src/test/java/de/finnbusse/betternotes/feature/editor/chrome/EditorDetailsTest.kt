package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.paper.PaperSettings
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What keeps its size and its place in the popovers, sheets and dialogs of the editor. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
class EditorDetailsTest : EditorMotionBase() {
    private fun dp(px: Float): Float = px / compose.density.density
    private fun height(tag: String): Float = compose.onNodeWithTag(tag).fetchSemanticsNode().size.height.toFloat()

    @Test
    fun theDialogForANotebookKeepsItsHeightWhileOneTypes() {
        val app = testContainer()
        val documents = runBlocking { listOf("Analysis II", "Biologie LK", "Chemie", "Deutsch", "Englisch", "Geschichte").map { app.library.createDocument(DocumentType.NOTEBOOK, it) } }
        compose.setContent {
            TestApp(app) {
                Box { NotebookPicker(1, move = false, documents, emptyList(), "", onDismiss = {}, onPick = {}, modifier = Modifier.testTag("dialog")) }
            }
        }
        compose.waitForIdle()
        val before = height("dialog")
        for (text in listOf("Bio", "xyz")) {
            compose.onNode(hasSetTextAction()).performTextInput(text)
            compose.waitForIdle()
            assertEquals("after $text", before, height("dialog"), 0.5f)
        }
        compose.onNodeWithText(string(R.string.editor_pages_picker_no_match)).assertExists()
    }

    @Test
    fun allGroupsOfStickersHaveOneHeight() {
        val app = testContainer()
        var group by mutableIntStateOf(0)
        compose.setContent {
            TestApp(app) { Box { key(group) { StickerSheetContent({}, Modifier.testTag("stickers"), initialCategory = group, onEmoji = {}) } } }
        }
        settle()
        val heights = (0..EmojiTab).map { index ->
            group = index
            settle()
            height("stickers")
        }
        assertEquals("$heights", 1, heights.distinct().size)
    }

    @Test
    fun everyStickerHasANameThatCanBeSaid() {
        val names = StickerCatalog.categories.flatMap { it.stickers }.map { string(it.title) }
        assertEquals(names.size, names.distinct().size)
        assertTrue("$names", names.none { it.isBlank() || "_" in it })
    }

    @Test
    fun theFirstColourOfPaperStandsUnderItsLabel() {
        var paper by mutableStateOf(PaperStandards())
        val app = testContainer()
        compose.setContent {
            TestApp(app) { Box(Modifier.padding(40.dp)) { PaperSettings(paper, { paper = it }, {}, Modifier.width(400.dp)) } }
        }
        compose.waitForIdle()
        val label = compose.onNodeWithText("Papierfarbe").fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithContentDescription("Weiß").fetchSemanticsNode()
        // Its room reaches beyond the edge, where nothing of it is seen: the dot stands in the middle of all of it.
        val middle = first.positionInRoot.x + first.size.width / 2f
        assertEquals("the ring of the dot of 30 dp", dp(label.left), dp(middle) - 15f - 4.5f, 0.7f)
        compose.onNodeWithContentDescription("Creme").performClick()
        compose.waitForIdle()
        assertEquals(PaperColors.IVORY, paper.lightTone)
        compose.onAllNodesWithContentDescription("#", substring = true).fetchSemanticsNodes().let { assertTrue("$it", it.isEmpty()) }
    }

    /** One page without an end: there is nothing to choose, to add or to sort. */
    @Test
    fun thePanelOfAWhiteboardOffersOnlyWhatWorks() {
        show { pagePanelOpen = true }
        assertTrue(shown(R.string.editor_pages_add))
        controller.nowHas(fixture.pages.take(1).map { it.copy(width = 0f, height = 0f) })
        settle()
        assertTrue(shown(R.string.editor_pages))
        for (tool in listOf(R.string.editor_pages_add, R.string.editor_pages_select, R.string.editor_pages_bookmarks, R.string.editor_pages_panel_grid)) assertFalse(string(tool), shown(tool))
    }

    @Test
    @Config(qualifiers = "de-w412dp-h915dp-port-hdpi")
    fun aPopoverBesideTheToolbarLeavesTheToolsInSight() {
        show(anchor = ToolbarAnchor.END) { popover = ChromePopover.ToolOptions(Tool.PEN) }
        val tools = chrome.dockBounds!!
        val options = chrome.popoverBounds!!
        assertTrue("$options beside $tools", options.left >= 0f && options.right <= tools.left && dp(options.width) > 240f)
    }
}
