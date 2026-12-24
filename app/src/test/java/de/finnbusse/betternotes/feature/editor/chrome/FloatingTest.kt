package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How that which floats over the page comes and goes. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class FloatingTest : EditorMotionBase() {
    private val overflow = ChromePopover.Overflow(Rect(1210f, 22f, 1254f, 66f))

    @Test
    fun theShadowComesAndGoesWithItsSurface() {
        show()
        // Below the toolbar, whose lower edge stays where it is; nothing but its shadow is there.
        val dock = chrome.dockBounds
        fun dark() = 255 - picture().light(dock.center.x.toInt(), (dock.bottom + 5f).toInt())
        fun after(change: () -> Unit): List<Int> {
            val before = dark()
            change()
            return listOf(before) + (1..24).map {
                frame()
                dark()
            }
        }
        val going = after { chrome.focusMode = true }
        val full = going.first()
        val none = going.last()
        assertTrue("there is a shadow: $going", full - none >= 4)
        assertTrue("it fades: $going", going.count { it in none + 1 until full } >= 2)
        assertEquals("all the way down: $going", going.sortedDescending(), going)
        val coming = after { chrome.focusMode = false }
        assertEquals("$coming", full, coming.last())
        assertTrue("it fades: $coming", coming.count { it in none + 1 until full } >= 2)
    }

    @Test
    fun aSecondPopoverOpensWhileTheFirstCloses() {
        show()
        chrome.popover = overflow
        settle()
        val first = R.string.editor_menu_find
        val second = R.string.editor_insert_photo
        val place = chrome.popoverBounds!!
        tap(placeOf(R.string.editor_insert).center)
        frame(3)
        assertEquals(ChromePopover.Insert, chrome.popover)
        assertTrue("the first is still going", shown(first))
        assertTrue("the second is coming", shown(second))
        assertTrue("the one that goes says nothing any more", chrome.popoverBounds != place)
        // A tap where the first one was closes the second: it holds nothing any more.
        frame(40)
        assertFalse(shown(first))
        assertTrue(shown(second))
        chrome.popover = null
        frame(40)
        assertFalse(shown(second))
    }

    @Test
    fun aPopoverAskedForAgainWhileItGoesComesBackFromThere() {
        show()
        chrome.popover = overflow
        settle()
        chrome.popover = ChromePopover.Insert
        frame(3)
        chrome.popover = overflow
        frame(40)
        assertTrue(shown(R.string.editor_menu_find))
        assertFalse(shown(R.string.editor_insert_photo))
        val menu = chrome.popoverBounds!!
        assertTrue("$menu", menu.contains(placeOf(R.string.editor_menu_find).center))
    }

    @Test
    fun aMenuClosedWhileItOpensGoesFromWhereItIs() {
        show()
        val empty = picture()
        fun seen(columns: IntRange) = picture().let { now -> columns.step(4).sumOf { x -> (70..700 step 4).sumOf { y -> abs(now.light(x, y) - empty.light(x, y)) } } }
        val here = 640..1260
        val elsewhere = 0..600
        chrome.popover = overflow
        frame(40)
        val open = seen(here)
        chrome.popover = null
        frame(40)
        assertEquals(0, seen(here))
        chrome.popover = overflow
        frame(4)
        val half = seen(here)
        assertTrue("half open: $half of $open", half in 1 until open * 3 / 4)
        chrome.popover = null
        repeat(20) {
            frame()
            assertEquals("nowhere else, frame $it", 0, seen(elsewhere))
            assertTrue("no more of it, frame $it: ${seen(here)}, $half of $open", seen(here) < (half + open) / 2)
        }
        assertEquals(0, seen(here))
        assertFalse(shown(R.string.editor_menu_find))
    }

    @Test
    fun aToolbarSentAwayWhileItComesGoesFromWhereItIs() {
        show()
        val pen = placeOf(R.string.editor_tool_pen)
        // The darkest of a line across the disc of ink, which is not quite at its place on the way.
        fun light() = picture().let { now -> (-20..30 step 2).minOf { now.light((pen.center.x + it).toInt(), pen.center.y.toInt()) } }
        chrome.focusMode = true
        frame(40)
        val none = light()
        chrome.focusMode = false
        while (light() > none - 10) frame()
        val half = light()
        assertTrue("half there: $half", half > 100)
        chrome.focusMode = true
        repeat(20) {
            frame()
            assertTrue("frame $it: ${light()}, turned at $half", light() > half - 60)
        }
        assertEquals(none, light())
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun thePageNumberMakesRoomForTheAudioBarAndLeavesFromThere() {
        show()
        fun top() = placeOf(string(R.string.editor_page_of, 3, 24)).top
        val above = top()
        audio(playing())
        val way = (1..60).map {
            frame()
            top()
        }
        val below = way.last()
        assertTrue("$above, $way", below > above + 40)
        assertTrue("it glides: $above, $way", way.count { it > above + 4 && it < below - 4 } >= 3)
        chrome.focusMode = true
        repeat(4) {
            frame()
            assertEquals("frame $it", below, top(), 2f)
        }
    }

    @Test
    fun theAudioBarGoesWithTheRest() {
        show()
        audio(recording())
        settle()
        assertTrue(shown(R.string.audio_pause_recording))
        chrome.focusMode = true
        frame(3)
        assertTrue("it is on its way", shown(R.string.audio_pause_recording))
        frame(40)
        assertFalse(shown(R.string.audio_pause_recording))
        // The recording goes on and nothing is composed for it.
        val before = changes()
        repeat(10) {
            audio(recording().copy(elapsedMs = 134_000L + it * 100))
            frame()
        }
        assertEquals(before, changes())
        chrome.focusMode = false
        frame(40)
        assertTrue(shown(R.string.audio_pause_recording))
    }

    @Test
    fun theToolbarThatGoesForReadingLooksAsItWasUsed() {
        show()
        val pen = placeOf(R.string.editor_tool_pen)
        // Beside the icon, on the side the disc shrinks to.
        val x = (pen.center.x + 15f).toInt()
        val y = pen.center.y.toInt()
        val light = picture().light(x, y)
        assertTrue("the disc of ink", light < 80)
        chrome.toolBeforeReading = Tool.PEN
        controller.selectTool(Tool.PAN)
        var last = light
        repeat(12) {
            frame()
            if (shown(R.string.editor_tool_pen)) {
                val now = picture().light(x, y)
                assertTrue("only fades: $last to $now", now - last < 110)
                last = now
            }
        }
        frame(40)
        assertFalse(shown(R.string.editor_tool_pen))
    }

    /** Lets [one] go for [other], and back again, the way there also taken back half way: they are never seen together. */
    private fun takeTurns(one: Int, other: Int, there: () -> Unit, back: () -> Unit) {
        fun look(frames: Int): Int = (1..frames).count {
            frame()
            assertFalse("frame $it", shown(one) && shown(other))
            !shown(one) && !shown(other)
        }
        for ((goes, comes) in listOf(there to other, back to one)) {
            goes()
            val empty = look(40)
            assertTrue("empty for $empty frames", empty <= 2)
            assertTrue(shown(comes))
        }
        there()
        look(3)
        assertTrue("on its way", shown(one))
        back()
        look(1)
        assertTrue("it turns round at once", shown(one))
        look(40)
        assertTrue(shown(one) && !shown(other))
    }

    @Test
    fun thePillOfReadModeComesOnceTheToolbarHasGone() {
        show()
        takeTurns(R.string.editor_tool_eraser, R.string.editor_read_mode, {
            chrome.toolBeforeReading = Tool.PEN
            controller.selectTool(Tool.PAN)
        }, {
            chrome.toolBeforeReading = null
            controller.selectTool(Tool.PEN)
        })
    }

    @Test
    fun theHandleOfFocusModeAndTheActionsHaveOneCornerInTurn() {
        show()
        takeTurns(R.string.action_more, R.string.editor_focus_exit, { chrome.focusMode = true }, { chrome.focusMode = false })
    }

    @Test
    fun whatLeavesTakesNoTouches() {
        show()
        audio(recording())
        settle()
        val places = listOf(R.string.editor_tool_eraser, R.string.action_undo, R.string.audio_stop_recording).map { placeOf(it).center }
        chrome.focusMode = true
        frame(2)
        places.forEach(::tap)
        assertTrue("still seen", shown(R.string.editor_tool_eraser))
        frame(2)
        assertEquals("the page has them", places, touched)
        assertEquals(Tool.PEN, controller.toolState.value.active)
        frame(40)
        assertFalse(shown(R.string.editor_tool_eraser))
        chrome.focusMode = false
        settle()
        tap(places[0])
        frame()
        assertEquals("back again it takes them", Tool.ERASER, controller.toolState.value.active)
        assertEquals(3, touched.size)
    }

    @Test
    fun aRowOfAMenuAnswersOnce() {
        show()
        chrome.popover = overflow
        settle()
        val find = placeOf(R.string.editor_menu_find).center
        tap(find)
        assertTrue(chrome.findOpen)
        chrome.findOpen = false
        frame()
        tap(find)
        frame(2)
        assertFalse(chrome.findOpen)
        assertEquals(listOf(find), touched)
    }

    @Test
    fun comingAndGoingComposesNothingOnItsWay() {
        show()
        audio(recording())
        settle()
        chrome.focusMode = true
        val busy = composedIn(60)
        assertTrue("composed in $busy of 60 frames", busy <= 8)
        chrome.focusMode = false
        val again = composedIn(60)
        assertTrue("composed in $again of 60 frames", again <= 8)
        chrome.popover = overflow
        val menu = composedIn(60)
        assertTrue("composed in $menu of 60 frames", menu <= 8)
    }

    /** The player of a phone has two rows: the bar grows to them, the editor around it is told once. */
    @Test
    @Config(qualifiers = Devices.PHONE)
    fun theBarMakesItsRoomInOneGo() {
        show()
        audio(playing())
        settle()
        audio(recording())
        settle()
        audio(playing())
        settle()
        audio(recording())
        val busy = composedIn(60)
        assertTrue("composed in $busy of 60 frames", busy <= 10)
    }

    private val halfPill: Float get() = with(compose.density) { 22.dp.toPx() }

    /** Where the page number begins. */
    private fun pageNumber(): Float = placeOf(string(R.string.editor_page_of, 3, 24)).center.y - halfPill

    /** How far down the buttons of the player are seen. */
    private fun playerButtons(): Float =
        compose.onAllNodesWithContentDescription(string(R.string.audio_pause)).fetchSemanticsNodes(false).maxOfOrNull { it.boundsInRoot.bottom } ?: 0f

    /** Its buttons are uncovered as it grows; the page number below it goes ahead of its edge, and back with it. */
    @Test
    @Config(qualifiers = Devices.PHONE)
    fun thePageNumberIsNotRunOverByTheBar() {
        show()
        audio(recording())
        settle()
        audio(playing())
        settle()
        audio(recording())
        settle()
        val home = pageNumber()
        audio(playing())
        repeat(40) {
            frame()
            assertTrue("after ${it + 1} frames: buttons seen down to ${playerButtons()}, page number from ${pageNumber()}", pageNumber() >= playerButtons() + halfPill / 4)
        }
        audio(recording())
        val back = (1..40).map {
            frame()
            pageNumber()
        }
        assertTrue("it swings into the bar: $back", back.all { it >= home - 0.5f })
    }

    /** The bar comes where the page number was: that has left its buttons while they are still faint. */
    @Test
    @Config(qualifiers = Devices.PHONE)
    fun thePageNumberMakesWayQuickly() {
        show()
        audio(playing())
        val over = (1..40).filter {
            frame()
            pageNumber() < playerButtons()
        }
        assertTrue("over its buttons after $over frames", over.isEmpty() || over.last() <= 5)
    }
}
