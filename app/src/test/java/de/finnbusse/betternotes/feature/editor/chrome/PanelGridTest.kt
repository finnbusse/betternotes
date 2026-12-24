package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performClick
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

    private fun card(number: Int): SemanticsNode = cards().first { it.config[SemanticsProperties.TestTag] == PAGE_CARD_TAG + fixture.pages[number - 1].id }

    /** Where the cards of the first row end up, from the first of them. */
    private fun columns(): Int = cards().count { abs(it.drawnAt().y - card(1).drawnAt().y) < 1f }

    private val toGrid = R.string.editor_pages_panel_grid
    private val toStrip = R.string.editor_pages_panel_strip

    private fun showStrip() {
        show { pagePanelOpen = true }
        if (shown(toStrip)) {
            button(toStrip).performClick()
            settle()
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

    @Test
    fun theCardsTakeTheirSizeOnceAndTravelOnce() {
        showStrip()
        for ((label, columns) in listOf(toGrid to 3, toStrip to 2)) {
            val sizes = linkedSetOf(card(3).size.width)
            val edges = mutableListOf(card(1).drawnAt().x)
            val seen = mutableListOf(card(3).drawnAt() - card(1).drawnAt())
            toggle(label)
            val busy = (1..60).count {
                val before = changes()
                frame()
                sizes += card(3).size.width
                edges += card(1).drawnAt().x
                seen += card(3).drawnAt() - card(1).drawnAt()
                changes() != before
            }
            assertEquals("one size before and one after: $sizes", 2, sizes.size)
            assertEquals(columns, columns())
            assertTrue("the edge moves in many steps: $edges", edges.distinct().size > 8)
            assertTrue("the third page glides to its place: $seen", seen.distinct().size > 8)
            assertTrue("composed in $busy of 60 frames", busy <= 15)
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
