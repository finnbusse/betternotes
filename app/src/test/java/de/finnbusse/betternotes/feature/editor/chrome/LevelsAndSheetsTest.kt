package de.finnbusse.betternotes.feature.editor.chrome

import android.app.Dialog
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The levels of the menus come from the side they lie on, and the sheets leave the way they came. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class LevelsAndSheetsTest : EditorMotionBase() {
    private fun leftOf(text: Int): Float? = compose.onAllNodesWithText(string(text)).fetchSemanticsNodes(false).firstOrNull()?.drawnAt()?.x

    /** Where [text] is drawn in the next frames in which it is there. */
    private fun way(text: Int, frames: Int = 40): List<Float> = (1..frames).mapNotNull {
        frame()
        leftOf(text)
    }

    @Test
    fun theSecondLevelOfTheMenuComesFromTheEndAndTheFirstBackFromTheStart() {
        show()
        chrome.popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f))
        settle()
        val home = leftOf(R.string.editor_read_mode)!!
        words(R.string.editor_menu_more).performClick()
        val deeper = way(R.string.editor_menu_scroll)
        assertEquals("from the end", 24f, deeper.first() - deeper.last(), 6f)
        assertNull("the first level is gone", leftOf(R.string.editor_read_mode))
        back()
        val higher = way(R.string.editor_read_mode)
        assertTrue("from the start: $higher", higher.first() < home - 15f)
        assertEquals(home, higher.last(), 0.5f)
        assertTrue(chrome.popover is ChromePopover.Overflow)
    }

    @Test
    fun backTwiceInARowLeavesTheLevelAndTheMenuButNotTheEditor() {
        show()
        chrome.popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f))
        settle()
        words(R.string.editor_menu_more).performClick()
        frame(4)
        back()
        frame(2)
        back()
        frame(2)
        assertNull(chrome.popover)
        assertEquals(0, leftTheEditor)
        frame(40)
        assertNull(leftOf(R.string.editor_read_mode))
    }

    /** A row of the second level may lie where "More options" was. */
    @Test
    fun theSecondOfTwoQuickTapsMeansNoRowOfTheSecondLevel() {
        show()
        val more = string(R.string.editor_menu_more)
        fun open() {
            chrome.popover = ChromePopover.Overflow(Rect(1214f, 22f, 1258f, 66f))
            settle()
        }
        open()
        words(R.string.editor_menu_more).performClick()
        settle()
        val row = placeOf(string(R.string.editor_menu_zoom_fit)).center
        for (gap in listOf(2, 5, 9, 15)) {
            chrome.popover = null
            settle()
            open()
            tap(placeOf(more).center)
            frame(gap)
            tap(row)
            frame(20)
            assertTrue("after $gap frames", chrome.popover is ChromePopover.Overflow && shown(R.string.editor_menu_zoom_fit))
        }
        tap(row)
        frame(2)
        assertNull("it is there for whoever has read it", chrome.popover)
    }

    @Test
    fun theColoursOfASelectionAreItsSecondLevel() {
        show(tool = Tool.LASSO)
        controller.select(threeStrokes)
        settle()
        button(R.string.editor_selection_color).performClick()
        val busy = composedIn(60)
        assertTrue("composed in $busy of 60 frames", busy <= 10)
        assertFalse(shown(R.string.editor_selection_cut))
        back()
        frame(5)
        assertTrue("the buttons are there and take touches", shown(R.string.editor_selection_cut))
        button(R.string.editor_selection_width).performClick()
        frame(20)
        assertTrue(shown(R.string.editor_selection_thinner))
    }

    private val sheet: Dialog get() = ShadowDialog.getLatestDialog()
    private val takesTouches get() = sheet.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0

    @Test
    fun everySheetSlidesOutAndIsInNobodysWay() {
        show()
        for (kind in listOf(ChromeSheet.Export(), ChromeSheet.Paper(false), ChromeSheet.Recordings, ChromeSheet.Pages, ChromeSheet.Stickers)) {
            chrome.sheet = kind
            settle()
            assertTrue("$kind is there", sheet.isShowing && takesTouches)
            chrome.sheet = null
            frame(3)
            assertTrue("$kind slides", sheet.isShowing)
            assertFalse("$kind takes no touches any more", takesTouches)
            frame(40)
            assertFalse("$kind is gone", sheet.isShowing)
        }
    }

    @Test
    fun whatIsChosenInASheetHappensAtOnce() {
        show()
        chrome.sheet = ChromeSheet.Paper(false)
        settle()
        words(R.string.editor_paper_apply).performClick()
        assertNull(chrome.sheet)
        frame(3)
        assertTrue("it still slides", sheet.isShowing)
        // The pen writes on meanwhile: "back" and touches are the editor's again when it is gone.
        frame(40)
        assertFalse(sheet.isShowing)
        assertEquals(0, leftTheEditor)
    }

    @Test
    fun aSheetThatIsOpenedAgainWhileItLeavesComesFromBelow() {
        show()
        chrome.sheet = ChromeSheet.Paper(false)
        settle()
        val apply = string(R.string.editor_paper_apply)
        val home = placeOf(apply)
        for (lag in listOf(1, 4, 8, 12, 18)) {
            chrome.sheet = null
            frame(lag)
            chrome.sheet = ChromeSheet.Paper(false)
            settle()
            assertEquals("after $lag frames", home, placeOf(apply))
            assertTrue("after $lag frames", sheet.isShowing && takesTouches)
        }
        words(R.string.editor_paper_apply).performClick()
        assertNull(chrome.sheet)
        frame(40)
        assertFalse(sheet.isShowing)
        assertEquals("the page is there for the pen", 0, touched.size)
        tap(Offset(500f, 400f))
        assertEquals(1, touched.size)
    }

    /** Pulled down, a sheet is closed as soon as it goes; nobody waits until it is gone. */
    @Test
    fun aSheetThatIsPulledAwayIsClosedAtOnce() {
        show()
        chrome.sheet = ChromeSheet.Paper(false)
        settle()
        val at = placeOf(string(R.string.editor_paper_title)).center
        fun finger(block: TouchInjectionScope.() -> Unit) = compose.onAllNodes(isRoot()).onLast().performTouchInput(block)
        finger { down(at) }
        repeat(10) {
            finger { moveBy(Offset(0f, 16f)) }
            frame()
        }
        assertEquals("the finger has it", ChromeSheet.Paper(false), chrome.sheet)
        finger { up() }
        frame(8)
        assertNull(chrome.sheet)
        assertTrue("it still slides", sheet.isShowing)
        assertFalse("and takes no touches any more", takesTouches)
        frame(60)
        assertFalse(sheet.isShowing)
    }

    @Test
    @Config(qualifiers = Devices.PHONE)
    fun fromThePagesToTheExportOneSheetGoesWhileTheOtherComes() {
        show()
        chrome.sheet = ChromeSheet.Pages
        settle()
        val pages = sheet
        chrome.sheet = ChromeSheet.Export(listOf(fixture.pages[1].id))
        frame(3)
        val export = sheet
        assertTrue("another sheet", export !== pages && export.isShowing)
        assertTrue("the first one still slides", pages.isShowing)
        assertTrue("touches are for the one that comes", takesTouches)
        frame(60)
        assertFalse(pages.isShowing)
        assertTrue(chrome.sheet is ChromeSheet.Export)
        assertTrue(export.isShowing && takesTouches)
        chrome.sheet = null
        frame(60)
        assertFalse(export.isShowing)
    }
}
