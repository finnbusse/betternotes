package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How notebooks change their place in a list, and what springs in on them. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class ListMotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)

    /** Pins "Biologie LK" from its menu and touches it in every frame of its way; returns where it was. */
    private fun pinAndTouch(): List<Float> = with(stage) {
        openMenuOf("Biologie LK")
        val from = at("Biologie LK")!!
        button("Anpinnen").performClick()
        // The menu is a window of its own and takes the touches until it is gone.
        framesUntil("the menu to go") { says("Nicht mehr anpinnen") == 0 && says("Anpinnen") == 0 }
        val way = ArrayList<Float>()
        val changes = changes {
            repeat(30) {
                val now = at("Biologie LK")!!
                // Where it is, not what is seen of it: it lands right under the edge of the list and swings past it.
                way += last("Biologie LK").fetchSemanticsNode().positionInRoot.y
                opened.clear()
                tap(now.center)
                assertEquals("it lies on top on its way, $now", listOf("Biologie LK"), opened)
                frame()
            }
        }
        assertTrue("it moves by itself, not by composing: $changes", changes < 15)
        assertTrue("it went to the front", at("Biologie LK")!!.top < from.top && at("Biologie LK")!!.left <= at("Ideen")!!.left)
        way
    }

    @Test
    fun aPinnedNotebookFliesAboveTheOthersToTheFront() {
        stage.show()
        val way = pinAndTouch()
        assertTrue("it was seen on its way: $way", way.distinct().size > 5)
        assertEquals(listOf(HapticFeedbackType.LongPress, HapticFeedbackType.ToggleOn), stage.felt)
        assertEquals("the pin of this one and of Ideen", 2, stage.says("Angepinnt"))
    }

    @Test
    fun soDoesARow() {
        stage.show(list = true)
        pinAndTouch()
        assertEquals(listOf(HapticFeedbackType.LongPress, HapticFeedbackType.ToggleOn), stage.felt)
    }

    @Test
    fun manyArePinnedWithOneTick() = with(stage) {
        show()
        button("Sortieren und mehr").performClick()
        settle(4)
        first("Auswählen").performClick()
        settle(4)
        last("Biologie LK").performClick()
        last("Einkaufsliste").performClick()
        settle(4)
        felt.clear()
        button("Anpinnen").performClick()
        settle()
        assertEquals(listOf(HapticFeedbackType.ToggleOn), felt)
        assertTrue(document("Biologie LK").favorite && document("Einkaufsliste").favorite)
        assertEquals(3, says("Angepinnt"))
        button("Nicht mehr anpinnen").performClick()
        settle()
        assertEquals(listOf(HapticFeedbackType.ToggleOn, HapticFeedbackType.ToggleOff), felt)
        assertEquals(1, says("Angepinnt"))
    }

    @Test
    fun theSelectionBarLeavesWithTheNumberItHad() = with(stage) {
        show()
        button("Sortieren und mehr").performClick()
        settle(4)
        first("Auswählen").performClick()
        settle(4)
        last("Biologie LK").performClick()
        last("Einkaufsliste").performClick()
        settle(4)
        assertTrue(has("2 ausgewählt"))
        button("Auswahl beenden").performClick()
        var kept = 0
        repeat(40) {
            assertEquals("never empties before the eyes", 0, count("0 ausgewählt"))
            if (has("2 ausgewählt")) kept++
            frame()
        }
        assertTrue("it went softly: $kept frames", kept in 2..30)
        assertTrue(has("Notizen"))
    }
}
