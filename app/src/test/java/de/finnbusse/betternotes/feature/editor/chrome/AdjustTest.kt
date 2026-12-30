package de.finnbusse.betternotes.feature.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** In front what one does, behind it what one sets: the pattern every menu and tool window shares. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w412dp-h915dp-port-mdpi")
class AdjustTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var page by mutableStateOf<String?>(null)
    private val chosen = ArrayList<Int>()

    private fun show() {
        compose.setContent {
            BetterNotesTheme(ThemeMode.LIGHT, dynamicColor = false) {
                AdjustSteps(page, onBack = { page = null }) { shown ->
                    if (shown == null) {
                        Column(Modifier.width(288.dp)) { AdjustRow("Seiten anpassen", "Liniert", { page = "Seiten anpassen" }) }
                    } else {
                        AdjustPage(shown, { page = null }, Modifier.width(288.dp).heightIn(max = 400.dp)) {
                            repeat(12) { MenuRow("Wahl $it", onClick = { chosen += it }) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun place(text: String): Rect = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    private fun tap(place: Offset) = compose.onRoot().performTouchInput {
        down(place)
        up()
    }

    @Test
    fun theRowSaysWhatAppliesAndLeadsToAPageOfItsName() {
        show()
        compose.onNodeWithText("Seiten anpassen").assert(hasText("Liniert")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Seiten anpassen").assertIsDisplayed().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        assertFalse(compose.onNode(hasText("Liniert")).isThere())
    }

    /** What has come lies where the finger was. */
    @Test
    fun theSecondOfTwoQuickTapsMeansNothing() {
        show()
        // A low window: the first choice comes up under the finger.
        val finger = Offset(100f, 40f)
        assertTrue(finger.y < place("Seiten anpassen").bottom)
        compose.mainClock.autoAdvance = false
        tap(finger)
        compose.mainClock.advanceTimeBy(120)
        assertEquals("Seiten anpassen", page)
        val first = compose.onNodeWithText("Wahl 0").fetchSemanticsNode().boundsInRoot.center
        tap(first)
        compose.mainClock.advanceTimeBy(500)
        assertEquals("the second of two taps", emptyList<Int>(), chosen)
        tap(first)
        compose.mainClock.advanceTimeBy(100)
        assertEquals("one that is meant", listOf(0), chosen)
        // The way back lies over the row that leads here.
        val back = compose.onNodeWithContentDescription("Zurück").fetchSemanticsNode().boundsInRoot.center
        tap(back)
        compose.mainClock.advanceTimeBy(120)
        assertNull(page)
        tap(back)
        compose.mainClock.advanceTimeBy(500)
        assertNull("the front stays", page)
        tap(back)
        compose.mainClock.advanceTimeBy(100)
        assertEquals("Seiten anpassen", page)
    }

    @Test
    fun backLeadsToTheFrontAndNoFurther() {
        show()
        val back = compose.activity.onBackPressedDispatcher
        assertFalse(back.hasEnabledCallbacks())
        compose.onNodeWithText("Seiten anpassen").performClick()
        compose.waitForIdle()
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        assertNull(page)
        compose.onNodeWithText("Liniert").assertIsDisplayed()
        assertFalse("the window has the next one", back.hasEnabledCallbacks())
    }

    @Test
    fun whatHasNoRoomScrollsUnderItsName() {
        show()
        compose.onNodeWithText("Seiten anpassen").performClick()
        compose.waitForIdle()
        val name = place("Seiten anpassen")
        compose.onNodeWithText("Wahl 11").assertIsNotDisplayed().performScrollTo().assertIsDisplayed()
        assertEquals(name, place("Seiten anpassen"))
        compose.onNodeWithText("Wahl 0").assertIsNotDisplayed()
        compose.onNode(hasText("Wahl 11") and hasClickAction()).performClick()
        assertEquals(listOf(11), chosen)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.isThere() = runCatching { fetchSemanticsNode() }.isSuccess
}
