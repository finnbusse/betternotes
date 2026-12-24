package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.EditorScaffold
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val T = "w1280dp-h800dp-land-xhdpi"
private const val PH = "w412dp-h915dp-port-xhdpi"

/**
 * The overview of a written notebook, as sharp as on a real screen: panel and sheet, resting and
 * selecting, on every paper and with pages of every shape.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-$T")
class OverviewScreenshotTest {
    private fun AndroidComposeUiTest<ComponentActivity>.settle() = repeat(4) {
        mainClock.advanceTimeBy(500)
        waitForIdle()
    }

    private fun AndroidComposeUiTest<ComponentActivity>.press(label: Int) {
        onAllNodesWithContentDescription(activity!!.getString(label)).onLast().performClick()
        waitForIdle()
    }

    private fun AndroidComposeUiTest<ComponentActivity>.tap(fixture: EditorFixture, vararg numbers: Int) = numbers.forEach {
        onAllNodesWithTag(PAGE_CARD_TAG + fixture.pages[it - 1].id).onLast().performClick()
        waitForIdle()
    }

    private fun AndroidComposeUiTest<ComponentActivity>.capture(name: String) = onRoot().captureRoboImage("build/outputs/roborazzi/overview_$name.png")

    /** The editor with the panel, once everything has settled. */
    private fun panel(
        name: String,
        expanded: Boolean = true,
        dark: Boolean = false,
        fixture: EditorFixture = EditorFixture(written = WrittenPage.mixed),
        page: Int = 2,
        anchor: ToolbarAnchor = ToolbarAnchor.BOTTOM,
        act: AndroidComposeUiTest<ComponentActivity>.(EditorFixture) -> Unit = {},
    ) {
        runBlocking { fixture.container.settings.update { it.copy(pagePanelExpanded = expanded) } }
        val chrome = EditorChromeState().apply { pagePanelOpen = true }
        val controller = FakeEditorController(fixture.document, fixture.pages, page = page)
        runAndroidComposeUiTest<ComponentActivity> {
            setContent {
                TestApp(fixture.container, dark) {
                    EditorScaffold(
                        docId = fixture.document.id, controller = controller, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {},
                        chrome = chrome, dockState = ToolbarDockState(anchor),
                        canvas = { modifier, padding -> PagePlaceholder(modifier, padding) },
                    )
                }
            }
            settle()
            act(fixture)
            settle()
            capture(name)
        }
    }

    @Composable
    private fun Sheet(content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), Alignment.BottomCenter) {
            Box(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight(0.9f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(BnTheme.pane).padding(top = 40.dp),
            ) { content() }
        }
    }

    private fun sheet(name: String, dark: Boolean = false, fixture: EditorFixture = EditorFixture(written = WrittenPage.mixed), page: Int = 2, act: AndroidComposeUiTest<ComponentActivity>.(EditorFixture) -> Unit = {}) =
        runAndroidComposeUiTest<ComponentActivity> {
            val stored = fixture.container.pages.observePages(fixture.document.id)
            setContent {
                TestApp(fixture.container, dark) {
                    val pages by remember { stored }.collectAsState(fixture.pages)
                    Sheet { PageOverviewContent(fixture.document.id, pages, page, {}, {}) }
                }
            }
            settle()
            act(fixture)
            settle()
            capture(name)
        }

    private val contents get() = EditorFixture(written = WrittenPage.mixed, contents = true)

    private fun choose(vararg numbers: Int): AndroidComposeUiTest<ComponentActivity>.(EditorFixture) -> Unit = {
        press(R.string.editor_pages_select)
        tap(it, *numbers)
    }

    /** Holds the first page over the place of the fifth. */
    private val carry: AndroidComposeUiTest<ComponentActivity>.(EditorFixture) -> Unit = { fixture ->
        mainClock.autoAdvance = false
        fun middle(index: Int) = onNodeWithTag(PAGE_CARD_TAG + fixture.pages[index].id).fetchSemanticsNode().boundsInRoot.center
        val from = middle(0)
        val way = middle(4) - from + Offset(40f, 30f)
        onRoot().performTouchInput { down(from) }
        mainClock.advanceTimeBy(700)
        repeat(20) {
            onRoot().performTouchInput { moveBy(way / 20f) }
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    private val newPaper: AndroidComposeUiTest<ComponentActivity>.(EditorFixture) -> Unit = {
        press(R.string.editor_pages_add)
        onAllNodesWithText(activity!!.getString(R.string.editor_pages_add_paper)).onLast().performClick()
    }

    @Test
    fun grid() = panel("grid")

    @Test
    fun gridDark() = panel("grid_dark", dark = true)

    @Test
    fun gridSelecting() = panel("grid_selecting", fixture = contents, act = choose(3, 4, 6))

    @Test
    fun gridSelectingDark() = panel("grid_selecting_dark", dark = true, act = choose(1, 7, 9))

    @Test
    fun stripDark() = panel("strip_dark", expanded = false, dark = true)

    @Test
    fun stripSelecting() = panel("strip_selecting", expanded = false, act = choose(2, 4))

    @Test
    fun pagesOfOtherShapes() = panel("grid_shapes", page = 13)

    @Test
    fun slides() = panel("grid_slides", fixture = EditorFixture(written = WrittenPage.slides))

    @Test
    fun squares() = panel("grid_squares", fixture = EditorFixture(written = WrittenPage.squares))

    @Test
    fun twoHundredPages() = panel("grid_200", page = 120, fixture = EditorFixture(written = WrittenPage.mixed + List(176) { WrittenPage() }))

    @Test
    fun endWhileSelecting() = panel("grid_end_selecting") { fixture ->
        press(R.string.editor_pages_select)
        onNodeWithTag(PAGE_CARD_TAG + fixture.pages[2].id).onParent().performScrollToIndex(fixture.pages.size - 1)
    }

    @Test
    fun held() = panel("grid_held", act = carry)

    @Test
    fun heldDark() = panel("grid_held_dark", dark = true, act = carry)

    @Test
    fun noBookmarks() = panel("grid_no_bookmarks", fixture = EditorFixture(written = WrittenPage.squares)) { press(R.string.editor_pages_bookmarks) }

    @Test
    fun bookmarksSelecting() = panel("grid_bookmarks_selecting", fixture = contents) {
        press(R.string.editor_pages_bookmarks)
        settle()
        choose(2, 5)(it)
    }

    @Test
    fun moreOfTheStrip() = panel("strip_more", expanded = false) {
        choose(2, 4)(it)
        settle()
        press(R.string.action_more)
    }

    @Test
    fun contentsDark() = panel("contents_dark", dark = true, fixture = contents) { press(R.string.editor_contents) }

    @Test
    fun newPaperDark() = panel("paper_dark", dark = true, act = newPaper)

    @Test
    @Config(qualifiers = "de-$T", fontScale = 1.5f)
    fun bigFont() = panel("grid_big_font", act = choose(3))

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-xhdpi")
    fun portrait() = panel("grid_portrait", act = choose(1))

    @Test
    @Config(qualifiers = "de-w640dp-h800dp-port-xhdpi")
    fun smallWindow() = panel("grid_640", fixture = contents, act = choose(1))

    @Test
    @Config(qualifiers = "de-w840dp-h600dp-land-xhdpi")
    fun oneColumn() = panel("strip_840", expanded = false, act = choose(3))

    @Test
    @Config(qualifiers = "de-$PH")
    fun phone() = sheet("phone", fixture = contents)

    @Test
    @Config(qualifiers = "de-$PH")
    fun phoneSelecting() = sheet("phone_selecting", fixture = contents, act = choose(2, 3))

    @Test
    @Config(qualifiers = "de-$PH")
    fun phoneSelectingDark() = sheet("phone_selecting_dark", dark = true, act = choose(2, 3))

    /** One page is deleted, and the next one chosen while that can still be taken back. */
    @Test
    @Config(qualifiers = "de-$PH")
    fun phoneMessage() = sheet("phone_message") {
        choose(2)(it)
        settle()
        press(R.string.action_delete)
        onAllNodesWithText(activity!!.getString(R.string.action_delete)).onLast().performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(activity!!.getString(R.string.action_undo)).fetchSemanticsNodes().isNotEmpty() }
        choose(1)(it)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h740dp-port-xhdpi", fontScale = 1.3f)
    fun smallPhoneBigFont() = sheet("phone_small", fixture = contents, act = choose(3))
}
