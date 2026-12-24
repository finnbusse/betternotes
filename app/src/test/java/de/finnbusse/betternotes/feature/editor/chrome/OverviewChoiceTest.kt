package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Choosing pages in the overview: what is chosen is seen, and what is offered keeps its place. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1205dp-h753dp-land-mdpi")
class OverviewChoiceTest : EditorMotionBase() {
    /** What stands in the pill, from its start to its end. */
    private val offered = listOf(
        R.string.action_duplicate, R.string.editor_menu_export, R.string.editor_pages_paper, R.string.editor_pages_move_to,
        R.string.editor_pages_copy_to, R.string.undo_states, R.string.action_delete,
    )
    private val tools = listOf(R.string.editor_contents, R.string.editor_pages_add, R.string.editor_pages_bookmarks, R.string.editor_pages_select)

    /** The pages with these numbers have an earlier [states]. */
    private fun open(expanded: Boolean = true, states: List<Int> = emptyList()) {
        val notebook = EditorFixture(written = WrittenPage.mixed, contents = true)
        val container = notebook.container
        runBlocking {
            container.settings.update { it.copy(pagePanelExpanded = expanded) }
            container.pageStore.awaitClosed()
        }
        val id = notebook.document.id
        for (number in states) {
            val hourAgo = System.currentTimeMillis() - 3_600_000
            val file = File(container.files.earlierDir(id, notebook.pages[number - 1].id), "${hourAgo + 60_000}-$hourAgo.bnp")
            file.parentFile!!.mkdirs()
            container.files.pageFile(id, notebook.pages[number + 5].id).copyTo(file, overwrite = true)
        }
        show(notebook = notebook) { pagePanelOpen = true }
    }

    private fun card(number: Int) = compose.onNodeWithTag(PAGE_CARD_TAG + fixture.pages[number - 1].id)
    private fun isThere(number: Int): Boolean = compose.onAllNodesWithTag(PAGE_CARD_TAG + fixture.pages[number - 1].id).fetchSemanticsNodes(false).isNotEmpty()
    private fun boundsOf(number: Int): Rect = card(number).fetchSemanticsNode().boundsInRoot

    private fun click(label: Int) {
        button(label).performClick()
        settle()
    }

    private fun tap(vararg numbers: Int) = numbers.forEach {
        card(it).performClick()
        settle()
    }

    private fun counted(count: Int): Boolean =
        compose.onAllNodesWithText(compose.activity.resources.getQuantityString(R.plurals.editor_pages_selected, count, count)).fetchSemanticsNodes(false).isNotEmpty()

    /** Changes the notebook as another window would. */
    private fun elsewhere(change: suspend () -> Unit) {
        controller.nowHas(runBlocking {
            change()
            fixture.container.pages.getPages(fixture.document.id)
        })
        settle()
    }

    /** Holds the page and lets it go where it was. */
    private fun hold(number: Int) {
        val at = boundsOf(number).center
        compose.onRoot().performTouchInput { down(at) }
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
        compose.onRoot().performTouchInput { up() }
    }

    @Test
    fun whileChoosingOnlyWhatCannotHideAPageCanBeUsed() {
        open()
        tools.forEach { button(it).assertIsEnabled() }
        click(R.string.editor_pages_select)
        tap(3, 4)
        tools.dropLast(1).forEach { button(it).assertIsNotEnabled() }
        for (label in listOf(R.string.editor_pages_select, R.string.editor_pages_panel_strip)) button(label).assertIsEnabled()
        click(R.string.editor_pages_select)
        tools.forEach { button(it).assertIsEnabled() }
    }

    @Test
    fun aPageThatLosesItsBookmarkLeavesTheChoiceAmongTheBookmarks() {
        open()
        click(R.string.editor_pages_bookmarks)
        click(R.string.editor_pages_select)
        tap(2, 5)
        assertTrue(counted(2))
        elsewhere { fixture.container.pages.setBookmarked(fixture.pages[1].id, false) }
        assertTrue("page 5 is left", counted(1))
        elsewhere { fixture.container.pages.setBookmarked(fixture.pages[4].id, false) }
        assertTrue("nothing is left to do", shown(R.string.editor_pages_select) && !counted(0) && !counted(1) && !shown(R.string.action_duplicate))
    }

    @Test
    fun aPageThatIsGoneIsNotChosenAnyMore() {
        open()
        click(R.string.editor_pages_select)
        tap(3, 4)
        click(R.string.action_delete)
        fun asked(count: Int) = compose.onAllNodesWithText(compose.activity.resources.getQuantityString(R.plurals.editor_pages_delete_title, count, count)).fetchSemanticsNodes(false).isNotEmpty()
        assertTrue(asked(2))
        suspend fun delete(number: Int) = fixture.container.pages.deletePages(fixture.document.id, listOf(fixture.pages[number - 1].id))
        elsewhere { delete(3) }
        assertTrue(asked(1) && counted(1))
        elsewhere { delete(4) }
        fun nothing() = !asked(0) && !asked(1) && !counted(1) && !shown(R.string.action_duplicate)
        assertTrue("nobody asks about nothing", nothing() && !counted(0))
        // And not the next time either.
        click(R.string.editor_pages_select)
        assertTrue(counted(0) && !asked(0))
    }

    @Test
    fun nothingInThePillMoves() {
        open(states = listOf(1))
        click(R.string.editor_pages_select)
        fun places() = offered.map { label -> string(label) to placeOf(label) }
        val before = places()
        for ((number, states) in listOf(1 to true, 2 to false, 2 to true, 1 to false, 4 to false)) {
            card(number).performClick()
            repeat(12) {
                Thread.sleep(3)
                frame()
                assertEquals(before, places())
            }
            settle()
            assertEquals(before, places())
            button(R.string.undo_states).run { if (states) assertIsEnabled() else assertIsNotEnabled() }
        }
        click(R.string.editor_pages_select)
    }

    /** Too narrow for title and tools in one row: strip and grid have the same second one. */
    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun theToolsStandStillWhereBothFormsHaveTwoRows() {
        open(expanded = false)
        fun nodes(label: Int) = compose.onAllNodesWithContentDescription(string(label)).fetchSemanticsNodes(false)
        for (label in listOf(R.string.editor_pages_panel_grid, R.string.editor_pages_panel_strip)) {
            val title = placeOf(string(R.string.editor_pages)).topLeft
            val places = tools.map { placeOf(it).center - title }
            fun ink(): List<Int> = picture().let { now ->
                val at = placeOf(string(R.string.editor_pages)).topLeft
                places.map { place -> (-10..10).sumOf { x -> (-10..10).sumOf { y -> 255 - now.light((at.x + place.x).toInt() + x, (at.y + place.y).toInt() + y) } } }
            }
            val before = ink()
            button(label).performClick()
            repeat(40) { i ->
                Thread.sleep(3)
                frame()
                assertEquals("frame $i: each of them once", List(tools.size) { 1 }, tools.map { nodes(it).size })
                val now = tools.map { placeOf(it).center - placeOf(string(R.string.editor_pages)).topLeft }
                assertTrue("frame $i: $places, $now", now.zip(places).all { (a, b) -> (a - b).getDistance() < 0.5f })
                val inks = ink()
                assertTrue("frame $i: $before, $inks", inks.zip(before).all { (a, b) -> a > b * 0.8f })
            }
            assertTrue("the form is another one", !shown(label))
            settle()
        }
    }

    @Test
    @Config(qualifiers = "de-w412dp-h915dp-port-xhdpi")
    fun theMessageLiesAboveThePillOfTheNextChoice() {
        show(notebook = EditorFixture(written = WrittenPage.mixed)) { sheet = ChromeSheet.Pages }
        click(R.string.editor_pages_select)
        tap(2)
        click(R.string.action_delete)
        compose.onAllNodesWithText(string(R.string.action_delete)).onLast().performClick()
        settle()
        controller.nowHas(runBlocking { fixture.container.pages.getPages(fixture.document.id) })
        settle()
        val low = placeOf(string(R.string.action_undo)).bottom
        click(R.string.editor_pages_select)
        tap(1)
        val message = placeOf(string(R.string.action_undo))
        val pill = placeOf(R.string.action_duplicate)
        // Below the words of the message and above the buttons of the pill there is a rim of each, and some air.
        assertTrue("$message, $pill", pill.top - message.bottom > 16f * compose.density.density)
        click(R.string.editor_pages_select)
        assertEquals("and comes down again", low, placeOf(string(R.string.action_undo)).bottom, 1f)
    }

    @Test
    fun aHeldPageIsNotCoveredByThePillItCalls() {
        open()
        val pill = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom - 16f - 12f - 56f
        // Held at the top of the list nothing has to move.
        val first = boundsOf(1)
        hold(1)
        settle()
        assertTrue(counted(1))
        assertEquals(first, boundsOf(1))
        click(R.string.editor_pages_select)
        // One in the row that the pill lies over, and one at the very end, where the list has to grow first.
        val low = (1..24).first { n -> isThere(n) && boundsOf(n).let { it.bottom > pill && it.top < pill - 60f } }
        for (number in listOf(low, 24)) {
            if (number == 24) card(low).onParent().performScrollToIndex(23)
            settle()
            val before = boundsOf(number).bottom
            assertTrue("page $number ends at $before, the pill begins at $pill", before > pill)
            hold(number)
            val way = mutableListOf(before)
            repeat(50) {
                frame()
                way += boundsOf(number).bottom
            }
            settle()
            assertTrue(counted(1))
            assertTrue("$way, the pill begins at $pill", boundsOf(number).bottom in pill - 14f..pill - 4f)
            assertTrue("in small steps: $way", way.zipWithNext().all { (a, b) -> abs(b - a) < 24f })
            click(R.string.editor_pages_select)
        }
    }

    @Test
    fun aScreenReaderHearsThePageAndWhetherItIsChosen() {
        open()
        fun of(number: Int): SemanticsConfiguration = card(number).fetchSemanticsNode().config
        assertEquals(listOf("Seite 1"), of(1).getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(listOf("Seite 2", "Mit Lesezeichen"), of(2).getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(Role.Button, of(1).getOrNull(SemanticsProperties.Role))
        assertEquals(listOf(null, "Aktuelle Seite"), listOf(1, 3).map { of(it).getOrNull(SemanticsProperties.StateDescription) })
        assertTrue(compose.onNodeWithText("Seiten").fetchSemanticsNode().config.contains(SemanticsProperties.Heading))
        assertEquals(false, button(R.string.editor_pages_select).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
        click(R.string.editor_pages_select)
        tap(2)
        assertEquals(true, button(R.string.editor_pages_select).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
        assertEquals(listOf(Role.Checkbox, Role.Checkbox), listOf(2, 3).map { of(it).getOrNull(SemanticsProperties.Role) })
        assertEquals(listOf(ToggleableState.On, ToggleableState.Off), listOf(2, 3).map { of(it).getOrNull(SemanticsProperties.ToggleableState) })
        assertEquals(null, of(3).getOrNull(SemanticsProperties.StateDescription))
        assertFalse(of(3).contains(SemanticsProperties.Selected))
        assertEquals(LiveRegionMode.Polite, compose.onNodeWithText("1 ausgewählt").fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion))
    }
}
