package de.finnbusse.betternotes.feature.welcome

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The whole welcome under fingers, keys and a keyboard, picture by picture. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de-w384dp-h830dp-port-mdpi")
class WelcomeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = testContainer()

    @Before
    fun begin() {
        compose.mainClock.autoAdvance = false
    }

    @Test
    fun aTouchThatIsTakenAwayPullsNothing() {
        val state = show(WelcomeState())
        val low = Offset(192f, 800f)
        compose.onRoot().performTouchInput { down(low) }
        pass(60)
        compose.onRoot().performTouchInput { cancel() }
        pass(4_000)
        assertFalse(state.hasBegun)
        compose.onRoot().performTouchInput { down(low) }
        pass(60)
        compose.onRoot().performTouchInput { up() }
        pass(4_000)
        assertTrue("a tap does", state.hasBegun)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aKeyPullsTheInk() {
        val state = show(WelcomeState())
        val pull = compose.onNodeWithText("Zieh die Tinte nach oben")
        pull.performSemanticsAction(SemanticsActions.RequestFocus)
        pass(100)
        pull.performKeyInput { pressKey(Key.Enter) }
        pass(4_000)
        assertTrue(state.hasBegun)
    }

    @Test
    fun aDoubleTapIsMeantForOnePage() {
        val state = show(WelcomeState(WelcomePlace.NAME, hasBegun = true))
        val button = compose.onNodeWithText("Ohne Namen weiter").fetchSemanticsNode().boundsInRoot.center
        twice(button)
        assertEquals(WelcomePlace.LOOK, state.place)
        pass(1_000)
        compose.onNodeWithText("Weiter").performClick()
        pass(1_000)
        assertEquals("the next touch counts", WelcomePlace.PEN, state.place)
        twice(compose.onNodeWithContentDescription("Zurück").fetchSemanticsNode().boundsInRoot.center)
        assertEquals(WelcomePlace.LOOK, state.place)
    }

    @Test
    fun allMakeRoomForTheKeyboardInOneMovement() {
        show(WelcomeState(WelcomePlace.NAME, hasBegun = true))
        fun field() = compose.onNode(hasSetTextAction()).fetchSemanticsNode().positionInRoot.y
        fun button() = compose.onNodeWithText("Ohne Namen weiter").fetchSemanticsNode().positionInRoot.y
        for (px in listOf(300, 0)) {
            val before = field() to button()
            keyboard(px)
            pass(16)
            assertEquals("nothing jumps", before.first, field(), 12f)
            assertEquals(before.second, button(), 12f)
            pass(1_500)
            val way = field() - before.first
            assertTrue("$px: $way", if (px > 0) way < -200f else way > 200f)
            assertTrue("the button is under the field", button() > field() + 60f)
        }
    }

    /** A keyboard comes and goes in many small steps, one with every picture. */
    @Test
    @Config(qualifiers = "de-w384dp-h830dp-port-mdpi")
    fun whatOneTypesInGoesWithTheKeyboardAndNotAfterIt() {
        show(WelcomeState(WelcomePlace.NAME, hasBegun = true))
        fun field() = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        fun button() = compose.onNodeWithText("Ohne Namen weiter").fetchSemanticsNode().boundsInRoot
        val between = button().top - field().bottom
        for (way in listOf(1..18, 17 downTo 0)) {
            for (i in way) {
                keyboard(310 * i / 18)
                pass(16)
                assertTrue("over its button at $i of $way: ${field()} ${button()}", field().bottom < button().top)
                assertTrue("not left behind at $i of $way", button().top - field().bottom < between + 90f)
            }
            pass(1_500)
        }
        assertEquals("as it was", between, button().top - field().bottom, 1f)
    }

    @Test
    @Config(qualifiers = "de-w412dp-h440dp-port-mdpi")
    fun whatOneTypesIsSeenInHalfAPhone() {
        show(WelcomeState(WelcomePlace.NAME, hasBegun = true))
        val whole = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot.height
        keyboard(200)
        pass(1_500)
        val field = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        assertEquals(whole, field.height, 1f)
        assertTrue("over its button", field.bottom < compose.onNodeWithText("Ohne Namen weiter").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun backIsTheAppsAsSoonAsItIsSeen() {
        var backs = 0
        var isOver = false
        show(WelcomeState(WelcomePlace.READY, hasBegun = true), onEnd = { isOver = true }, onBack = { backs++ })
        compose.onNodeWithText("Direkt loslegen").performClick()
        fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        back()
        assertEquals("the ink still rises", 0, backs)
        while (!isOver) pass(16)
        pass(32)
        back()
        assertEquals(1, backs)
    }

    private fun twice(at: Offset) = repeat(2) {
        compose.onRoot().performTouchInput {
            down(at)
            up()
        }
        pass(130)
    }

    private fun keyboard(px: Int) = compose.runOnUiThread {
        val type = WindowInsetsCompat.Type.ime()
        val insets = WindowInsetsCompat.Builder().setInsets(type, Insets.of(0, 0, 0, px)).setVisible(type, px > 0).build()
        ViewCompat.dispatchApplyWindowInsets(compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0), insets)
    }

    private fun show(state: WelcomeState, onEnd: () -> Unit = {}, onBack: () -> Unit = {}): WelcomeState {
        compose.setContent {
            CompositionLocalProvider(LocalAppContainer provides app) {
                BetterNotesTheme(ThemeMode.LIGHT, dynamicColor = false) {
                    BackHandler(onBack = onBack)
                    Welcome(state, isAgain = false, onEnd = { onEnd() }, onGone = {})
                }
            }
        }
        pass(4_000)
        return state
    }

    private fun pass(ms: Int) = compose.mainClock.advanceTimeBy(ms.toLong())
}
