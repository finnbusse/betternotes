package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.library.components.ShellChrome
import de.finnbusse.betternotes.feature.library.components.laidOutAhead
import de.finnbusse.betternotes.feature.library.shell.ColumnAndPane
import de.finnbusse.betternotes.feature.library.shell.rememberNavEdge
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The navigation column on its way between open and closed, and the folders that come out from under each other in it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class NavColumnMotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)

    private fun bounds(label: String): Rect = stage.button(label).fetchSemanticsNode().boundsInRoot

    @Test
    fun thePaneIsLaidOutOnceForWhereItsEndComesToRest() {
        var open by mutableStateOf(true)
        val widths = ArrayList<Int>()
        val starts = ArrayList<Float>()
        compose.setContent {
            TestApp(testContainer()) {
                val edge = rememberNavEdge(open)
                val chrome = ShellChrome(paneAhead = { edge.ahead })
                ColumnAndPane(edge, column = {}, modifier = Modifier.fillMaxSize(), pane = {
                    Box {
                        Box(
                            Modifier.laidOutAhead(chrome)
                                .onGloballyPositioned { starts += it.positionInRoot().x }
                                .layout { measurable, constraints ->
                                    widths += constraints.maxWidth
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                                },
                        )
                    }
                })
            }
        }
        compose.mainClock.autoAdvance = false
        assertEquals(listOf(1280 - 16 - 232), widths.distinct())
        fun turn(frames: Int) {
            open = !open
            compose.waitForIdle()
            repeat(frames) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
        }
        widths.clear()
        starts.clear()
        turn(60)
        assertEquals("closing", listOf(1280 - 16 - 54), widths.distinct())
        assertEquals("the pane starts where the column ends", 54f + 16f, starts.last(), 0f)
        assertTrue("it glided there: $starts", starts.distinct().size > 8)
        widths.clear()
        // Turned back half-way.
        turn(6)
        assertEquals("opening", listOf(1280 - 16 - 232), widths.distinct())
        turn(60)
        assertEquals("and closing after all", listOf(1280 - 16 - 232, 1280 - 16 - 54), widths.distinct())
        assertEquals(54f + 16f, starts.last(), 0f)
    }

    @Test
    fun theColumnGlidesWhileEverythingCanBeTouched() = with(stage) {
        show()
        val options = bounds("Sortieren und mehr")
        val add = bounds("Neu erstellen")
        // The button is where the column ends, and what stands at the end of the pane does not go anywhere.
        fun look(toggle: String): Float {
            val end = bounds(toggle).right
            at("BetterNotes")?.let { assertTrue("the name ends before the button: $it, $end", it.right <= end - 44f) }
            assertEquals(options, bounds("Sortieren und mehr"))
            assertEquals(add, bounds("Neu erstellen"))
            val card = at("Biologie LK")!!
            assertTrue("no card under the column: $card, $end", card.left > end)
            opened.clear()
            tap(card.center)
            assertEquals("a notebook opens from where it is", listOf("Biologie LK"), opened)
            return end
        }
        val open = look("Seitenleiste einklappen")
        val ends = ArrayList<Float>()
        button("Seitenleiste einklappen").performClick()
        val changes = changes {
            repeat(50) {
                frame()
                ends += look("Seitenleiste ausklappen")
            }
        }
        assertTrue("moved by laying out, not by composing: $changes", changes < 20)
        assertTrue("it glided: $ends", ends.distinct().size > 8 && ends.first() < open + 1f)
        assertFalse(has("BetterNotes"))
        assertEquals("in the middle of the closed column", 16f + 27f, bounds("Seitenleiste ausklappen").center.x, 1f)

        // Opened, and closed again half-way with the button where it is just then.
        val closed = ends.last()
        button("Seitenleiste ausklappen").performClick()
        repeat(6) { frame() }
        val half = look("Seitenleiste einklappen")
        assertTrue("half-way: $closed, $half, $open", half > closed + 20f && half < open - 5f)
        tap(bounds("Seitenleiste einklappen").center)
        frame()
        assertEquals("it turns back from there", half, look("Seitenleiste ausklappen"), 25f)
        repeat(60) { frame() }
        assertEquals(closed, look("Seitenleiste ausklappen"), 0.5f)
    }

    @Test
    fun whatStandsInTheMiddleOfThePaneStaysInItsMiddle() = with(stage) {
        show()
        last("Reisen").performClick()
        settle()
        fun middle() = at("Dieser Ordner ist leer")!!.center.x
        val way = arrayListOf(middle())
        button("Seitenleiste einklappen").performClick()
        repeat(50) {
            frame()
            way += middle()
        }
        assertEquals("half of what the column gives away", way.first() - (232f - 54f) / 2f, way.last(), 1f)
        assertTrue("without a jump, and never the wrong way: $way", way.zipWithNext().all { (a, b) -> b < a + 3f && a - b < 25f })
    }

    @Test
    fun whatIsOutOfTheClosedColumnCannotBeTouched() = with(stage) {
        show()
        assertEquals("in the column and in the pane", 2, count("Reisen"))
        button("Seitenleiste einklappen").performClick()
        repeat(60) { frame() }
        assertEquals("only in the pane", 1, count("Reisen"))
        // What a pill says goes on beyond the end of the column, where the pane is.
        val pill = first("Start").fetchSemanticsNode().boundsInRoot
        assertTrue("$pill", pill.right <= 16f + 54f)
        tap(Offset(16f + 54f + 4f, pill.center.y))
        assertEquals(LibrarySection.NOTES, nav.section)
        tap(Offset(16f + 27f, pill.center.y))
        assertEquals(LibrarySection.HOME, nav.section)
    }

    @Test
    fun foldersComeOutFromUnderTheirFolderAndGoBack() = with(stage) {
        show(LibraryNavigator(LibrarySection.TRASH))
        val below = at("Klausur")!!
        assertFalse(has("Analysis II"))
        button("Unterordner anzeigen").performClick()
        val way = ArrayList<Float>()
        val changes = changes {
            repeat(30) {
                frame()
                way += at("Klausur")!!.top
            }
        }
        assertTrue("moved by laying out, not by composing: $changes", changes < 15)
        assertTrue("it glided down: $way", way.distinct().size > 4 && way.first() < below.top + 60f)
        assertEquals("by two folders", below.top + 104f, way.last(), 0.5f)

        // Going back they stay until they are gone, and what is below can be touched on its way.
        button("Unterordner ausblenden").performClick()
        repeat(3) { frame() }
        assertTrue("not gone all at once", has("Experimentalphysik"))
        val moving = at("Klausur")!!
        assertTrue("on its way: $moving", moving.top > below.top + 1f && moving.top < way.last() - 1f)
        tap(moving.center)
        assertEquals(LibrarySection.NOTES, nav.section)
        assertEquals("the tag that was touched", 1, nav.filter.tagIds.size)
        settle()
        assertEquals(1, says("Unterordner anzeigen"))
    }

    @Test
    fun theWayToTheOpenFolderIsUnfolded() = with(stage) {
        show(LibraryNavigator(LibrarySection.TRASH))
        compose.runOnUiThread { nav.openFolder(ids.analysis) }
        settle()
        assertTrue(has("Experimentalphysik"))
        assertEquals(1, says("Unterordner ausblenden"))
    }
}
