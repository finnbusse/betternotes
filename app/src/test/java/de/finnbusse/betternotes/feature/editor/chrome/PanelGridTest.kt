package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.testing.Devices
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The panel of pages on its way from a strip to a grid and back. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PanelGridTest : EditorMotionBase() {
    private val isPage = SemanticsMatcher("a page") { it.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith(PAGE_CARD_TAG) }

    private fun cards(): List<SemanticsNode> = compose.onAllNodes(isPage, useUnmergedTree = true).fetchSemanticsNodes(false)

    /** The page [number] in every grid that is there; the one that came last is the last. */
    private fun cardsOf(number: Int): List<SemanticsNode> = cards().filter { it.config[SemanticsProperties.TestTag] == PAGE_CARD_TAG + fixture.pages[number - 1].id }

    private fun card(number: Int): SemanticsNode = cardsOf(number).last()

    /** How many pages lie in the first row. */
    private fun columns(): Int = card(1).drawnAt().y.let { top -> cards().count { abs(it.drawnAt().y - top) < 1f } }

    private val toGrid = R.string.editor_pages_panel_grid
    private val toStrip = R.string.editor_pages_panel_strip

    private fun showStrip() {
        show { pagePanelOpen = true }
        // What another test has chosen last may only be read now.
        for (i in 1..5) {
            if (shown(toStrip)) toggle(toStrip)
            settle()
            if (columns() == 2) return
        }
        assertEquals(2, columns())
    }

    /** Taps the button; the clock goes on until the choice is stored. */
    private fun toggle(label: Int) {
        button(label).performClick()
        val other = if (label == toGrid) toStrip else toGrid
        repeat(100) {
            if (shown(other)) return
            Thread.sleep(5)
            compose.waitForIdle()
            frame()
        }
        throw AssertionError("nothing happened")
    }

    /** Strip and grid are never seen together, and no page lies over another one. */
    @Test
    fun oneFormGoesAndThenTheOtherComes() {
        showStrip()
        // The pictures of both forms are there: each composes when it arrives, whenever its thread is done.
        for (label in listOf(toGrid, toStrip)) {
            toggle(label)
            settle()
        }
        for ((label, columns) in listOf(toGrid to 3, toStrip to 2)) {
            val sizes = linkedSetOf(card(3).size.width)
            val edges = mutableListOf(card(1).drawnAt().x)
            // From the edge of the panel: where the pages 1, 2 and 3 are in one form and in the other.
            val places = linkedSetOf<Int>()
            toggle(label)
            var together = 0
            val busy = (1..60).count {
                val before = changes()
                frame()
                val forms = cardsOf(3)
                if (forms.size > 1) together++
                sizes += forms.map { it.size.width }
                edges += card(1).drawnAt().x
                for (n in 1..3) for (i in forms.indices) (cardsOf(n)[i].drawnAt() - cardsOf(1)[i].drawnAt()).let { places += (it.y * 10_000 + it.x).toInt() }
                changes() != before
            }
            assertEquals("each form has its own size: $sizes", 2, sizes.size)
            assertEquals("no page is between its places: $places", 5, places.size)
            assertTrue("the old one has gone after $together frames", together in 1..30)
            assertEquals(columns, columns())
            assertTrue("the edge moves in many steps: $edges", edges.distinct().size > 8)
            assertTrue("composed in $busy of 60 frames", busy <= 10)
        }
    }

    @Test
    fun theOldFormHasFadedBeforeTheNewOneIsSeen() {
        showStrip()
        /** How much ink there is between two places of the panel, that is, on the pages there. */
        fun ink(area: Rect): Int = picture().let { now -> (area.left.toInt()..area.right.toInt() step 2).sumOf { 255 - now.light(it, area.center.y.toInt()) } }
        val dark = card(6).let { node -> node.drawnAt().let { Rect(it.x + 20f, it.y + 20f, it.x + node.size.width - 20f, it.y + node.size.height - 40f) } }
        assertTrue("page 6 is dark paper", ink(dark) > 5_000)
        toggle(toGrid)
        val least = (1..40).minOf {
            frame()
            // The dark page of the old form, then that of the new one.
            cardsOf(6).maxOf { node -> node.drawnAt().let { at -> ink(Rect(at.x + 20f, at.y + 20f, at.x + node.size.width - 20f, at.y + node.size.height - 40f)) } }
        }
        assertTrue("between the two there is nothing: $least", least < 1_500)
    }

    @Test
    fun thePagesWithABookmarkComeOnceTheOthersHaveGone() {
        showStrip()
        // One of them stands in both, at another place.
        val second = card(5).drawnAt()
        repeat(2) { turn ->
            button(R.string.editor_pages_bookmarks).performClick()
            val seen = mutableSetOf<Offset>()
            repeat(60) {
                frame()
                seen += cardsOf(5).map { it.drawnAt() }
            }
            assertEquals("page 5 is never on its way: $seen", 2, seen.size)
            assertEquals(1, cardsOf(5).size)
            assertEquals(turn == 1, card(5).drawnAt() == second)
            assertEquals(turn == 1, cardsOf(1).isNotEmpty())
        }
    }

    @Test
    fun anotherTapHalfWayTurnsItRound() {
        showStrip()
        val home = card(1).drawnAt().x
        val place = placeOf(toGrid).center
        toggle(toGrid)
        frame(4)
        val out = card(1).drawnAt().x
        assertTrue("it is on its way at $out from $home", out < home - 20f)
        assertEquals("the button stays under the finger", place.x, placeOf(toStrip).center.x, 1f)
        toggle(toStrip)
        frame(60)
        assertEquals(home, card(1).drawnAt().x, 0.5f)
        assertEquals(2, columns())
        assertEquals(1, cardsOf(1).size)
    }

    @Test
    fun theOtherFormGoesOnWhereThePagesWereScrolledTo() {
        showStrip()
        compose.onNodeWithTag(PAGE_CARD_TAG + fixture.pages[2].id).onParent().performScrollToIndex(18)
        settle()
        assertTrue(cardsOf(19).isNotEmpty() && cardsOf(1).isEmpty())
        toggle(toGrid)
        frame(60)
        assertTrue("page 19 is still there", cardsOf(19).isNotEmpty() && cardsOf(3).isEmpty())
        // From a page further on the strip shows fewer pages than the grid: the current one is among them.
        controller.scrollToPage(8, animate = false)
        settle()
        assertTrue("the current page came into view", cardsOf(9).isNotEmpty())
        toggle(toStrip)
        frame(60)
        assertTrue("and stays there", cardsOf(9).isNotEmpty())
    }

    /** What the head of the panel says and offers changes like everything that has one place. */
    @Test
    fun theHeadOfThePanelChangesOnceTheOldOneHasFaded() {
        showStrip()
        val title = string(R.string.editor_pages)
        val counted = compose.activity.resources.getQuantityString(R.plurals.editor_pages_selected, 0, 0)
        fun there(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes(false).isNotEmpty()
        val at = placeOf(title).center
        fun ink() = picture().let { now -> (at.x.toInt() - 30..at.x.toInt() + 30).sumOf { x -> (-8..8 step 2).sumOf { 255 - now.light(x, at.y.toInt() + it) } } }
        val before = ink()
        button(R.string.editor_pages_select).performClick()
        val inks = (1..30).map {
            frame()
            ink()
        }
        assertTrue(there(counted) && !there(title))
        val empty = inks.indexOf(inks.min())
        assertTrue("$before, $inks", inks.min() < before / 4 && empty in 2..12 && inks.last() > before / 3)
        assertTrue("the old title only fades", inks.take(empty).zipWithNext().all { (a, b) -> b <= a })
        // Ended, the head that goes still says how many there were.
        compose.onNodeWithTag(PAGE_CARD_TAG + fixture.pages[0].id).performClick()
        frame(30)
        val one = compose.activity.resources.getQuantityString(R.plurals.editor_pages_selected, 1, 1)
        assertTrue(there(one))
        button(R.string.editor_pages_select).performClick()
        frame(3)
        assertTrue(there(one) && !there(counted))
        frame(30)
        assertTrue(there(title) && !there(one))
    }

    @Test
    fun thePageNumberIsNeverBetweenItsTwoPlaces() {
        showStrip()
        fun places(): List<Float> = compose.onAllNodes(SemanticsMatcher("page number") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "3 / 24" }
        }, useUnmergedTree = true).fetchSemanticsNodes(false).map { it.drawnAt().y }
        val below = places().single()
        toggle(toGrid)
        val seen = (1..60).flatMap {
            frame()
            places()
        }
        val above = places().single()
        assertTrue("it moved from $below to $above", above < below - 400f)
        assertTrue("$seen", seen.all { abs(it - above) < 4f || abs(it - below) < 4f })
    }
}
