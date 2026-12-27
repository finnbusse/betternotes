package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.OpenTab
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** More tabs than there is room for: the one that is open is in sight, and none that is in sight moves for a tap. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
class TabStripTest {
    @get:Rule
    val compose = createComposeRule()

    private val names = listOf(
        "Analysis II", "Biologie LK", "Deutsch: Woyzeck", "Englisch", "Erdkunde: Plattentektonik", "Geschichte", "Chemie Protokolle", "Kunst", "Physik LK",
    )
    private var width by mutableStateOf(1100.dp)
    private var active by mutableStateOf(names.last())
    private var tabs by mutableStateOf(names)

    private var onlyActive by mutableStateOf(false)

    private var isKnown by mutableStateOf(true)
    private val lift = TabLiftState()
    private var menuOf: String? = null

    private val app by lazy { testContainer() }

    private fun show() {
        compose.setContent {
            TestApp(app) {
                Box(Modifier.requiredWidth(width).testTag("strip")) {
                    TabStrip(
                        title = active,
                        activeDocId = active,
                        tabs = tabs.takeIf { isKnown }.orEmpty().mapIndexed { at, name -> OpenTab(name, at, name, DocumentType.NOTEBOOK, 0) },
                        onlyActive = onlyActive,
                        actions = TabActions(onRename = {}, onSwitch = { id, _ -> active = id }, onClose = { id, _ -> tabs = tabs - id }, onMenu = { id, _, _ -> menuOf = id }),
                        lift = lift,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private val strip: Rect get() = compose.onNodeWithTag("strip").fetchSemanticsNode().boundsInRoot
    private fun tab(name: String) = compose.onNode(hasText(name) and hasClickAction())

    /** Where a tab lies, also the part of it that is out of sight; null when there is none. */
    private fun place(name: String): Rect? = compose.onAllNodes(hasText(name) and hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired = false)
        .firstOrNull()?.let { Rect(it.positionInRoot, it.size.toSize()) }

    /** Wholly in sight and clear of the edge that fades out. */
    private fun assertInSight(name: String, message: String = name) {
        val at = place(name)
        val edge = with(compose.density) { FadeEdge.toPx() }
        val before = if (name == tabs.first()) 0f else edge
        val after = if (name == tabs.last()) 0f else edge
        assertTrue("$message: $at in $strip", at != null && at.left >= strip.left + before - 1f && at.right <= strip.right - after + 1f)
    }

    private fun frames(count: Int) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    @Test
    fun theOpenNotebookIsInSightAtOnce() {
        show()
        assertInSight("Physik LK")
    }

    @Test
    fun itIsWhollyInSightWhenTheOthersComeFromTheLibrary() {
        isKnown = false
        width = 640.dp
        show()
        isKnown = true
        compose.waitForIdle()
        // its cross has come with them
        assertInSight("Physik LK")
    }

    @Test
    fun theCrossIsThereWithTheOtherTabsAndNothingGrows() {
        isKnown = false
        tabs = names.takeLast(3)
        show()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { isKnown = true }
        compose.waitForIdle()
        frames(3)
        val at = tabs.map { place(it) }
        frames(60)
        assertEquals(tabs.map { place(it) }, at)
        // one that is chosen grows, and so does its cross
        compose.runOnUiThread { active = tabs.first() }
        compose.waitForIdle()
        frames(3)
        val begins = place(active)!!.width
        frames(60)
        assertTrue("$begins of ${place(active)!!.width}", begins < place(active)!!.width)
    }

    @Test
    fun theLastOneIsWhollyInSightWhenItIsChosen() {
        width = 640.dp
        active = "Kunst"
        show()
        active = "Physik LK"
        compose.waitForIdle()
        assertInSight("Physik LK")
    }

    @Test
    fun itStaysInSightWhenThePanelTakesItsRoom() {
        show()
        for (dp in listOf(1000, 800, 640, 520, 300)) {
            width = dp.dp
            compose.waitForIdle()
            assertInSight("Physik LK", "at $dp dp")
        }
        active = "Englisch"
        width = 420.dp
        compose.waitForIdle()
        assertInSight("Englisch")
    }

    @Test
    fun aTabThatIsInSightDoesNotMoveWhenItIsTapped() {
        width = 640.dp
        show()
        // from the last one back to the first that is wholly in sight
        val edge = with(compose.density) { FadeEdge.toPx() }
        val seen = names.filter { name -> place(name)?.let { it.left >= strip.left + edge && it.right <= strip.right } == true }
        assertTrue("$seen", seen.size >= 3)
        for (name in seen.dropLast(1).reversed()) {
            val before = place(name)!!.left
            tab(name).performClick()
            compose.waitForIdle()
            assertEquals(name, active)
            assertEquals("$name stays under the finger", before, place(name)!!.left, 0.5f)
            assertInSight(name)
        }
    }

    @Test
    fun aTabThatIsCutOffComesInByTheShortestWay() {
        width = 640.dp
        active = names.first()
        show()
        val cut = names.first { name -> place(name)?.let { it.right > strip.right } == true }
        tab(cut).performClick()
        compose.waitForIdle()
        assertInSight(cut)
        // it lies at the end where it was, not at the beginning
        assertTrue("${place(cut)}", place(cut)!!.right > strip.right - with(compose.density) { FadeEdge.toPx() } - 2f)
    }

    @Test
    fun theFingerScrollsWhereItLikes() {
        width = 640.dp
        show()
        scrollToTheStart()
        assertEquals("the first tab is seen", strip.left, place(names.first())!!.left, 0.5f)
        // and only what happens next brings the open one back
        width = 600.dp
        compose.waitForIdle()
        assertInSight("Physik LK")
    }

    @Test
    fun whoScrollsAsSoonAsTheTabsAreThereStaysThere() {
        for (dp in listOf(640, 901, 1100)) {
            isKnown = false
            width = dp.dp
            if (dp == 640) show() else compose.waitForIdle()
            isKnown = true
            compose.waitForIdle()
            assertInSight("Physik LK", "at $dp dp")
            scrollToTheStart()
            compose.waitForIdle()
            assertInSight(names.first(), "at $dp dp")
        }
    }

    @Test
    fun aTabThatIsHeldForItsMenuStaysWhereItIs() {
        width = 640.dp
        show()
        scrollToTheStart()
        val before = place(names.first())
        tab(names.first()).performTouchInput { longClick() }
        compose.waitForIdle()
        // its card is home again
        compose.runOnIdle { lift.land() }
        compose.waitForIdle()
        assertEquals("its menu", names.first(), menuOf)
        assertEquals("the strip stays under it", before, place(names.first()))
    }

    private fun scrollToTheStart() = repeat(4) {
        compose.onNodeWithTag("strip").performTouchInput {
            down(Offset(centerX, 30f))
            repeat(10) { moveBy(Offset(60f, 0f)) }
            up()
        }
        compose.waitForIdle()
    }

    @Test
    fun theOnlyNameThereIsRoomForIsNotCutByTheEndOfTheStrip() {
        onlyActive = true
        active = "Erdkunde: Plattentektonik"
        for (dp in listOf(400, 230, 144, 122)) {
            width = dp.dp
            if (dp == 400) show() else compose.waitForIdle()
            val at = place(active)!!
            assertTrue("at $dp dp: $at in $strip", at.left >= strip.left && at.right <= strip.right + 0.5f)
            assertTrue("at $dp dp it has all of it: $at in $strip", at.width >= minOf(strip.width, with(compose.density) { 220.dp.toPx() }) - 2f)
        }
    }

    @Test
    fun theOnlyNameIsReadWhereThereIsNoRoomForItsCross() {
        onlyActive = true
        width = 122.dp
        show()
        val cross = compose.onNode(hasContentDescription("Tab schließen"))
        cross.assertIsDisplayed()
        val beside = nameWidth()
        width = 100.dp
        compose.waitForIdle()
        cross.assertIsNotDisplayed()
        assertTrue("${nameWidth()} after $beside", nameWidth() > beside)
    }

    private fun nameWidth(): Float = compose.onNode(hasText(active) and hasClickAction().not(), useUnmergedTree = true).fetchSemanticsNode().size.width.toFloat()

    @Test
    fun theWayIsKnownBeforeTheTabIsLaidOut() {
        // four tabs of 100 px, 2 px between them: 406 px in a strip of 250 px that fades out over 20 px
        val places = TabPlaces(IntArray(4) { 100 }, 2)
        fun way(index: Int, first: Int = 0, offset: Int = 0) = places.wayTo(index, first, offset, room = 250, edge = 20)
        assertEquals("in sight", 0, way(0))
        assertEquals("clear of the end", 0, way(1))
        assertEquals("until its end", 304 + 20 - 250, way(2))
        assertEquals("the last one needs no edge", 406 - 250, way(3))
        assertEquals("back again", 102 - 20 - 156, way(1, first = 1, offset = 54))
        assertEquals("the first one wholly", -156, way(0, first = 1, offset = 54))
        assertEquals("nothing to scroll", 0, TabPlaces(IntArray(2) { 100 }, 2).wayTo(1, 0, 0, room = 250, edge = 20))
        assertEquals("wider than its room it begins in sight", 82, TabPlaces(intArrayOf(100, 400, 100), 2).wayTo(1, 0, 0, room = 250, edge = 20))
    }
}
