package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The distances in the overview of a written notebook, on the screens of real tablets: a dp is no whole number of pixels there. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1205dp-h753dp-land-340dpi")
class OverviewLayoutTest : EditorMotionBase() {
    private fun nodes(tag: String): Map<String, SemanticsNode> =
        compose.onAllNodes(SemanticsMatcher(tag) { it.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith(tag) }, useUnmergedTree = true)
            .fetchSemanticsNodes(false).associateBy { it.config[SemanticsProperties.TestTag].removePrefix(tag) }

    private fun dp(value: Float): Float = value * compose.density.density

    private fun open(expanded: Boolean, pages: List<WrittenPage> = WrittenPage.mixed, page: Int = 2) {
        val notebook = EditorFixture(written = pages, contents = true)
        runBlocking { notebook.container.settings.update { it.copy(pagePanelExpanded = expanded) } }
        show(page = page, notebook = notebook) { pagePanelOpen = true }
    }

    /** The cards that are seen whole with the picture on each. */
    private fun cards(): List<Pair<Rect, Rect>> {
        val pictures = nodes(PAGE_PICTURE_TAG)
        val whole = nodes(PAGE_CARD_TAG).mapNotNull { (id, card) -> pictures[id]?.let { card to it } }
        return whole.filter { (card, _) -> card.boundsInRoot.height >= card.size.height - 0.5f }.map { (card, picture) -> card.boundsInRoot to picture.boundsInRoot }
    }

    private fun checkCards() {
        val cards = cards()
        val rows = cards.groupBy { it.first.top }
        assertTrue("${rows.size} rows of ${cards.size} cards", rows.size >= 2 && cards.size >= 2 * rows.size)
        assertEquals("all cards are equally high: ${cards.map { it.first }}", 1, cards.map { it.first.height }.distinct().size)
        assertTrue("and wide, but for a pixel", cards.maxOf { it.first.width } - cards.minOf { it.first.width } <= 1f)
    }

    /** The first pages are A4: 10dp around each picture, and the title above the first of them. */
    private fun checkBorders() {
        checkCards()
        for ((card, picture) in cards()) {
            val borders = listOf(picture.left - card.left, picture.top - card.top, card.right - picture.right)
            assertTrue("$borders of 10dp", borders.all { abs(it - dp(10f)) <= 1f })
        }
        val first = nodes(PAGE_PICTURE_TAG).getValue(fixture.pages[0].id).boundsInRoot
        assertEquals("the title stands above the first picture", first.left, placeOf(string(R.string.editor_pages)).left, 1f)
    }

    @Test
    fun theBorderInTheGridIsTheSameOnAllSides() {
        open(expanded = true)
        checkBorders()
    }

    @Test
    fun theStripHasTheSameCards() {
        open(expanded = false)
        checkBorders()
    }

    @Test
    fun aPageOfAnotherShapeLiesInTheMiddleOfItsCard() {
        open(expanded = true, page = 13)
        checkCards()
        val cards = cards()
        val tall = cards.maxOf { it.second.height }
        val others = cards.filter { it.second.height < tall - 2f }
        assertTrue("a square, a landscape page and a slide: ${others.size}", others.size >= 3)
        for ((card, picture) in others) {
            assertEquals(card.center.x, picture.center.x, 1f)
            assertEquals("above as much as below", card.top + dp(10f) + tall / 2f, picture.center.y, 1.5f)
        }
    }

    @Test
    fun slidesFillTheirCards() {
        open(expanded = true, pages = WrittenPage.slides)
        checkCards()
        for ((card, picture) in cards().filter { it.second.width > it.second.height }) {
            assertTrue("$card, $picture", abs(picture.top - card.top - dp(10f)) <= 1f && abs(picture.left - card.left - dp(10f)) <= 1f)
        }
    }

    /** The panel begins beside the pill with the actions, at the same height: one row for the eye. */
    @Test
    fun theHeadStandsOnTheLineOfThePillBesideIt() {
        open(expanded = false)
        fun line(label: Int) = compose.onAllNodesWithContentDescription(string(label)).onLast().fetchSemanticsNode().boundsInRoot.center.y
        val pill = placeOf(R.string.action_undo).center.y
        assertEquals("the switch of the strip", pill, line(R.string.editor_pages_panel_grid), 1f)
        button(R.string.editor_contents).performClick()
        settle()
        assertEquals("the way back from the contents", pill, line(R.string.action_back), 1f)
        back()
        settle()
        button(R.string.editor_pages_panel_grid).performClick()
        settle()
        for (label in listOf(R.string.editor_contents, R.string.editor_pages_add, R.string.editor_pages_select, R.string.editor_pages_panel_strip)) {
            assertEquals(string(label), pill, line(label), 1f)
        }
    }

    /** The row of the title holds the tools too, on every frame beside the title and before the switch. */
    @Test
    fun theToolsComeAndGoWithoutLyingOnTheTitle() {
        open(expanded = false)
        val title = string(R.string.editor_pages)
        val strip = placeOf(R.string.editor_contents).top
        for (label in listOf(R.string.editor_pages_panel_grid, R.string.editor_pages_panel_strip)) {
            val switch = placeOf(label)
            button(label).performClick()
            var beside = 0
            repeat(60) {
                Thread.sleep(3)
                frame()
                val at = placeOf(title)
                for (tool in listOf(R.string.editor_contents, R.string.editor_pages_add, R.string.editor_pages_bookmarks, R.string.editor_pages_select)) {
                    val seen = compose.onAllNodes(SemanticsMatcher("tool") { string(tool) in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
                        .fetchSemanticsNodes(false).map { it.boundsInRoot }.filter { it.width > 0f && it.top < strip - 4f && it.left > at.left }
                    beside += seen.size
                    assertTrue("frame $it: $seen, title $at", seen.all { box -> box.left >= at.right - 0.5f && box.right <= switch.left + 0.5f })
                }
            }
            assertTrue("$beside", beside > 0)
        }
        assertEquals("back in its own row", strip, placeOf(R.string.editor_contents).top, 0.5f)
    }

    @Test
    fun choosingPagesMovesNothingAndOffersEverythingAtOnce() {
        open(expanded = true)
        fun still() = cards().map { it.first } + listOf(R.string.editor_contents, R.string.editor_pages_add, R.string.editor_pages_bookmarks, R.string.editor_pages_select, R.string.editor_pages_panel_strip).map(::placeOf)
        val before = still()
        button(R.string.editor_pages_select).performClick()
        repeat(30) {
            frame()
            assertEquals(before, still())
        }
        compose.onNodeWithTag(PAGE_CARD_TAG + fixture.pages[1].id).performClick()
        settle()
        val offered = listOf(R.string.action_duplicate, R.string.editor_menu_bookmark_remove, R.string.editor_menu_export, R.string.editor_pages_paper, R.string.editor_pages_move_to, R.string.editor_pages_copy_to, R.string.undo_states, R.string.action_delete)
        val pill = offered.map(::placeOf)
        assertEquals("in one row", 1, pill.map { it.top }.distinct().size)
        assertTrue("they are as large as every button", pill.all { it.width >= dp(44f) - 1f })
        // At its end the list goes on until the last page lies above the pill.
        val grid = compose.onNodeWithTag(PAGE_CARD_TAG + fixture.pages[1].id).onParent()
        grid.performScrollToIndex(fixture.pages.size - 1)
        settle()
        fun last() = nodes(PAGE_CARD_TAG).getValue(fixture.pages.last().id).boundsInRoot.bottom
        assertTrue("${last()} above ${pill[0]}", last() < pill[0].top - dp(6f))
        val high = last()
        // Ended, the list sinks back; it does not jump and is not composed for it.
        button(R.string.editor_pages_select).performClick()
        frame()
        val way = mutableListOf(last())
        val busy = (1..60).count {
            val at = changes()
            frame()
            way += last()
            changes() != at
        }
        assertEquals("$way", high + dp(68f), way.last(), 1.5f)
        assertTrue("in small steps: $way", way.zipWithNext().all { (a, b) -> abs(b - a) < dp(20f) })
        assertTrue("composed in $busy of 60 frames", busy <= 20)
    }
}

/** The mark of a chosen page on all papers. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w600dp-h400dp-xhdpi")
class PageMarkTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun contrast(a: Color, b: Color): Float = listOf(a, b).map { it.luminance() + 0.05f }.sorted().let { (low, high) -> high / low }

    private fun check(dark: Boolean) {
        val papers = PaperColors.all
        compose.setContent {
            TestApp(testContainer(), dark) {
                Column {
                    for (chosen in listOf(false, true)) {
                        Row { papers.forEach { paper -> Box(Modifier.testTag("$chosen$paper").size(48.dp).background(Color(paper)), Alignment.Center) { PageMark(chosen, paper) } } }
                    }
                }
            }
        }
        compose.waitForIdle()
        for (paper in papers) {
            fun seen(chosen: Boolean) = compose.onNodeWithTag("$chosen$paper").captureToImage().asAndroidBitmap()
            fun android.graphics.Bitmap.at(x: Float) = Color(getPixel((x * width).toInt(), height / 2))
            val sheet = Color(paper)
            // The ring lies 10dp from the middle, the tick within 6dp.
            val ring = (0..12).maxOf { contrast(seen(false).at(0.24f + it * 0.005f), sheet) }
            assertTrue("the ring on ${Integer.toHexString(paper)}: $ring", ring >= 2.8f)
            assertTrue("an empty mark is paper", contrast(seen(false).at(0.5f), sheet) < 1.1f)
            assertTrue("a chosen one is ink", contrast(seen(true).at(0.34f), sheet) >= 7f)
        }
    }

    @Test
    fun inTheLight() = check(dark = false)

    @Test
    fun inTheDark() = check(dark = true)
}
