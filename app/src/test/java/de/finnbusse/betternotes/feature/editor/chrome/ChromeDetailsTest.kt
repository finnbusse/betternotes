package de.finnbusse.betternotes.feature.editor.chrome

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.SearchHit
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Small things of the chrome that are felt or seen in passing. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class ChromeDetailsTest : EditorMotionBase() {
    /** Taps without the ripple of a finger. */
    private fun SemanticsNodeInteraction.choose() = performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun aSwitchThatChangesIsNeverDarkerThanChosen() {
        show(tool = Tool.ERASER)
        val stroke = placeOf(R.string.editor_eraser_stroke)
        val pixel = placeOf(R.string.editor_eraser_pixel)
        // On the disc, beside the icon.
        fun Rect.light() = picture().light((center.x - 14f).toInt(), center.y.toInt())
        val lights = listOf(stroke.light(), pixel.light())
        val chosen = lights.min()
        val plain = lights.max()
        assertTrue("$lights", plain - chosen > 8)
        val other = if (stroke.light() == chosen) R.string.editor_eraser_pixel else R.string.editor_eraser_stroke
        button(other).choose()
        val seen = (1..24).flatMap {
            frame()
            listOf(stroke.light(), pixel.light())
        }
        assertTrue("$chosen..$plain: $seen", seen.all { it in chosen - 2..plain + 2 })
        assertTrue("it fades: $seen", seen.any { it in chosen + 3..plain - 3 })
        assertEquals(chosen, placeOf(other).light())
        button(if (other == R.string.editor_eraser_pixel) R.string.editor_eraser_stroke else R.string.editor_eraser_pixel).choose()
        val busy = composedIn(24)
        assertTrue("composed in $busy of 24 frames", busy <= 3)
    }

    @Test
    fun heldDownUndoIsFeltWithEveryStep() {
        show()
        val undo = placeOf(R.string.action_undo).center
        compose.onRoot().performTouchInput { down(undo) }
        frame(80)
        val steps = controller.undone
        assertTrue("$steps steps", steps >= 4)
        assertEquals(List(steps) { HapticFeedbackType.SegmentTick }, felt.toList())
        // The name of the button has come up in a window of its own.
        compose.onAllNodes(isRoot())[0].performTouchInput { up() }
        frame(20)
        assertEquals("letting go is no further step", steps, controller.undone)
    }

    @Test
    fun aMenuOfThePageIsNotFeltASecondTime() {
        show()
        controller.tell(EditorEvent.ContextMenu(Offset(500f, 400f), onSelection = false))
        settle()
        assertTrue(chrome.popover is ChromePopover.Context)
        // The canvas has already buzzed when the long press was recognised.
        assertEquals(emptyList<HapticFeedbackType>(), felt)
    }

    @Test
    fun aHitIsGoneToOnce() {
        val fixture = EditorFixture()
        val moves = mutableListOf<String>()
        val controller = object : FakeEditorController(fixture.document, fixture.pages) {
            override fun scrollToPage(index: Int, animate: Boolean) {
                moves += "page $index"
            }

            override fun flashRegions(pageId: String, regions: List<RectF>) {
                moves += "${regions.size} on $pageId"
            }
        }
        val hit = SearchHit(fixture.document, "p", 7, SearchKind.HANDWRITING, "", """[{"s":"Integral","l":10,"t":40,"r":90,"b":60}]""")
        (controller as EditorController).show(hit, "int")
        controller.show(hit.copy(regions = null), "int")
        controller.show(hit, "sum")
        assertEquals(listOf("1 on p", "page 7", "page 7"), moves)
    }

    @Test
    fun aPageThatIsChosenFadesAndItsMarkComesAndGoes() {
        show { pagePanelOpen = true }
        val card = compose.onNodeWithTag(PAGE_CARD_TAG + fixture.pages[0].id, useUnmergedTree = true)
        // On the card, beside the page.
        val place = card.fetchSemanticsNode().drawnAt()
        val x = (place.x - 5f).toInt()
        val y = (place.y + 40f).toInt()
        fun light() = picture().light(x, y)
        button(R.string.editor_pages_select).performClick()
        frame(40)
        val plain = light()
        card.choose()
        val seen = (1..20).map {
            frame()
            light()
        }
        val chosen = seen.last()
        assertTrue("$plain, $seen", plain - chosen > 6)
        assertTrue("it fades: $plain, $seen", seen.any { it in chosen + 2..plain - 2 })
        assertTrue("and does nothing else: $plain, $seen", seen.all { it in chosen..plain })
    }
}
