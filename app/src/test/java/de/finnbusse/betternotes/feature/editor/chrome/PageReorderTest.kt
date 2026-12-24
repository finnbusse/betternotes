package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.waitFor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Moving a page in the overview: it hangs on the finger, the others make room, and nothing runs away. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PageReorderTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var fixture: EditorFixture
    private val jumps = mutableListOf<Int>()

    /** Where the pages 1 to 4 lie at first, two and two: the middle of each card. */
    private lateinit var places: List<Offset>

    /** The lower end of the list. */
    private var bottom = 0f

    /** The side panel of the editor: two columns of pages. */
    private fun show() {
        fixture = EditorFixture()
        val stored = fixture.container.pages.observePages(fixture.document.id)
        compose.setContent {
            TestApp(fixture.container) {
                val pages by remember { stored }.collectAsState(fixture.pages)
                Box {
                    Box(Modifier.size(300.dp, 640.dp).testTag(PANEL)) {
                        PageOverviewContent(
                            docId = fixture.document.id,
                            pages = pages,
                            currentIndex = 0,
                            onJump = { jumps += it },
                            onExport = {},
                            layout = OverviewLayout.Panel(expanded = false) {},
                        )
                    }
                }
            }
        }
        compose.waitFor("the pages are there") { cards().size >= 4 }
        places = cards().let { cards -> (1..4).map(cards::getValue) }
        bottom = compose.onNodeWithTag(PANEL).fetchSemanticsNode().boundsInRoot.bottom
    }

    private val isPage = SemanticsMatcher("a page") { it.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith(PAGE_CARD_TAG) }

    /** The pages in sight by the number they had at first, and where the middle of their cards is drawn. */
    private fun cards(): Map<Int, Offset> = compose.onAllNodes(isPage, useUnmergedTree = true).fetchSemanticsNodes(false)
        .associate { numberOf(it.config[SemanticsProperties.TestTag].removePrefix(PAGE_CARD_TAG)) to it.middle() }

    private fun SemanticsNode.middle(): Offset = layoutInfo.coordinates.localToRoot(Offset(size.width / 2f, size.height / 2f))

    private fun numberOf(id: String): Int = fixture.pages.indexOfFirst { it.id == id } + 1

    /** Which page lies at the first four places; null where none does. */
    private fun lying(): List<Int?> {
        val cards = cards()
        return places.map { place -> cards.entries.firstOrNull { (it.value - place).getDistance() < 2f }?.key }
    }

    private fun frame(count: Int = 1) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun finger(block: TouchInjectionScope.() -> Unit) {
        compose.onNodeWithTag(PANEL).performTouchInput(block)
    }

    /** Holds the page with this number until it is lifted; the clock stands still from then on. */
    private fun hold(page: Int) {
        val at = cards().getValue(page)
        compose.mainClock.autoAdvance = false
        finger { down(at) }
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
    }

    /** Moves the finger by [way] in so many steps of a frame each. */
    private fun pull(way: Offset, steps: Int = 24) = repeat(steps) {
        finger { moveBy(way / steps.toFloat()) }
        frame()
    }

    private fun settle() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun changes(): Long = Recomposer.runningRecomposers.value.sumOf { it.changeCount }

    private fun stored(): List<Int> = runBlocking { fixture.container.pages.getPages(fixture.document.id).map { numberOf(it.id) } }

    @Test
    fun aPageHeldOneRowBelowItsPlaceDoesNotRunAway() {
        show()
        hold(1)
        pull(places[2] - places[0])
        frame(40)
        assertEquals(listOf(2, 3, 1, 4), lying())
        // The finger rests there and trembles.
        repeat(20) { i ->
            finger { moveBy(Offset(0f, if (i % 2 == 0) 1f else -1f)) }
            frame()
            assertEquals("after ${i + 1} more frames", listOf(2, 3, 1, 4), lying())
        }
        finger { up() }
        settle()
        compose.waitFor("it is stored") { stored().take(4) == listOf(2, 3, 1, 4) }
        assertEquals(listOf(2, 3, 1, 4), lying())
    }

    @Test
    fun theListStaysWhereItIsWhilePagesChangePlaces() {
        show()
        hold(1)
        // Around the four places and back again: the first page of the list is one of the two that change every time.
        val held = mutableListOf(places[0])
        for (next in listOf(1, 3, 2, 0, 2, 0)) {
            pull(places[next] - held.last())
            held += places[next]
            frame(40)
            val lying = lying()
            assertEquals(1, lying[next])
            assertEquals("$lying", (1..4).toSet(), lying.toSet())
        }
        finger { up() }
        settle()
        assertEquals(listOf(1, 2, 3, 4), lying())
        assertEquals(listOf(1, 2, 3, 4), stored().take(4))
    }

    @Test
    fun howFastItIsPulledAwayMakesNoDifference() {
        show()
        var lies = listOf(1, 2, 3, 4)
        for (steps in listOf(1, 2, 3, 5, 8, 13)) {
            hold(lies[0])
            pull(places[2] - places[0], steps)
            assertEquals("on the finger after $steps steps", 0f, (places[2] - cards().getValue(lies[0])).getDistance(), 1f)
            finger { up() }
            settle()
            lies = listOf(lies[1], lies[2], lies[0], lies[3])
            compose.waitFor("$lies is stored after $steps steps") { stored().take(4) == lies }
        }
    }

    @Test
    fun theOthersMakeRoomForTheSecondPageOneMovesAsWell() {
        show()
        for (order in listOf(listOf(2, 1, 3, 4), listOf(1, 2, 3, 4))) {
            hold(order[1])
            pull(places[1] - places[0])
            frame(40)
            assertEquals("the neighbour has made room", order, lying())
            finger { up() }
            settle()
            compose.waitFor("it is stored") { stored().take(4) == order }
            repeat(3) { compose.mainClock.advanceTimeBy(500); compose.waitForIdle() }
            assertEquals(order, lying())
        }
    }

    @Test
    fun itHangsOnTheFingerWhereItWasGripped() {
        show()
        hold(1)
        var finger = places[0]
        for (way in listOf(places[3] - places[0], Offset(0f, bottom - 20f - places[3].y), Offset(0f, -bottom / 2f))) {
            repeat(30) {
                finger { moveBy(way / 30f) }
                finger += way / 30f
                frame()
                val off = (cards().getValue(1) - finger).getDistance()
                // Whole pixels, and the columns differ in width by one.
                assertTrue("$off px from the finger at $finger", off < 1.5f)
            }
        }
        finger { up() }
        settle()
    }

    @Test
    fun theListGoesOnWhileThePageIsHeldAtItsEdgeAndNoLonger() {
        show()
        hold(2)
        pull(Offset(0f, bottom - 10f - places[1].y))
        frame(90)
        val far = cards()
        assertTrue("the list has gone on: $far", far.filterKeys { it != 2 }.values.count { it.y in 0f..bottom } >= 2 && far[3]?.let { it.y < 0f } != false)
        assertEquals("the page is still on the finger", bottom - 10f, far.getValue(2).y, 1f)
        // Away from the edge the list rests.
        pull(Offset(0f, -bottom / 2f), steps = 8)
        frame(30)
        val rest = cards()
        frame(20)
        assertEquals(rest, cards())
        finger { up() }
        settle()
        compose.waitFor("it is stored") { stored().indexOf(2) >= 5 }
        assertEquals((1..24).toSet(), stored().toSet())
    }

    @Test
    fun nothingRunsWhileThePageRestsAtAnEndThatGoesNoFurther() {
        show()
        hold(1)
        pull(Offset(0f, 12f - places[0].y))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val before = compose.mainClock.currentTime
        compose.waitForIdle()
        assertEquals("nobody asks for frames", before, compose.mainClock.currentTime)
        finger { up() }
        settle()
        assertEquals(listOf(1, 2, 3, 4), lying())
    }

    @Test
    fun itIsStoredWhenTheFingerLetsGoAndNotWhenThePageHasLanded() {
        show()
        hold(1)
        pull(places[3] - places[0] - Offset(30f, 40f))
        frame(30)
        finger { up() }
        frame()
        compose.waitFor("it is stored") { stored().take(4) == listOf(2, 3, 4, 1) }
        val left = (cards().getValue(1) - places[3]).getDistance()
        assertTrue("it still has $left px to go", left > 10f)
        settle()
        assertEquals(listOf(2, 3, 4, 1), lying())
    }

    @Test
    fun itCanBeTakenOutOfItsFlight() {
        show()
        hold(1)
        pull(places[1] - places[0] - Offset(60f, 0f))
        frame(30)
        finger { up() }
        frame(3)
        val caught = cards().getValue(1)
        assertTrue("it flies", (caught - places[1]).getDistance() > 2f)
        finger { down(caught) }
        compose.mainClock.advanceTimeBy(700)
        val held = cards().getValue(1)
        pull(places[3] - places[1])
        frame(40)
        assertEquals("where it was gripped", 0f, (held + places[3] - places[1] - cards().getValue(1)).getDistance(), 1f)
        finger { up() }
        settle()
        compose.waitFor("it is stored") { stored().take(4) == listOf(2, 3, 4, 1) }
        assertEquals(listOf(2, 3, 4, 1), lying())
    }

    @Test
    fun heldAndLetGoItIsChosenAndNotJumpedTo() {
        show()
        hold(3)
        repeat(6) { i ->
            finger { moveBy(Offset(if (i % 2 == 0) 3f else -3f, 0f)) }
            frame()
        }
        finger { up() }
        settle()
        assertEquals(emptyList<Int>(), jumps)
        assertEquals(listOf(1, 2, 3, 4), lying())
        // Pages can be chosen by a tap from now on, so a tap jumps nowhere.
        finger { click(places[1]) }
        settle()
        assertEquals(emptyList<Int>(), jumps)
    }

    @Test
    fun carryingItComposesNothingButTheChangeOfPlaces() {
        show()
        hold(1)
        pull(Offset(0f, 40f))
        // The pictures of the pages are there.
        var quiet = 0
        var before = changes()
        while (quiet < 20) {
            frame()
            Thread.sleep(5)
            if (changes() == before) quiet++ else quiet = 0
            before = changes()
        }
        repeat(40) { i ->
            finger { moveBy(Offset(if (i % 20 < 10) 3f else -3f, 0f)) }
            frame()
        }
        assertEquals(before, changes())
        finger { up() }
        settle()
    }

    private companion object {
        const val PANEL = "panel"
    }
}
