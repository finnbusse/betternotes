package de.finnbusse.betternotes.feature.welcome

import android.animation.ValueAnimator
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.feature.news.newsRoom
import de.finnbusse.betternotes.feature.welcome.ink.InkWell
import de.finnbusse.betternotes.feature.welcome.ink.rememberInkColors
import de.finnbusse.betternotes.feature.welcome.setup.SetupControls
import de.finnbusse.betternotes.feature.welcome.setup.SetupForm
import de.finnbusse.betternotes.feature.welcome.setup.SetupPage
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The questions of the welcome: what they write, what they do not write, and that one can go to and fro between them. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de-w384dp-h830dp-port-mdpi")
class SetupTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = testContainer()
    private var ended: WelcomeEnd? = null

    @Before
    fun begin() = runBlocking {
        app.settings.update { AppSettings() }
        app.settings.updateToolState { ToolState() }
    }

    @After
    fun moveAgain() = movements(true)

    @Test
    fun whoOnlyGoesOnChangesNothing() {
        val state = show()
        for (word in listOf("Ohne Namen weiter", "Weiter", "Ohne Unterschrift weiter", "Weiter", "Ohne Hefte weiter")) press(word)
        assertEquals(WelcomePlace.READY, state.place)
        state.isLaidOut = true
        press("Direkt loslegen")
        assertEquals(WelcomeEnd.LIBRARY, ended)
        runBlocking {
            assertEquals(AppSettings(), app.settings.loaded())
            assertEquals(ToolState(), app.settings.toolState.value)
        }
    }

    @Test
    fun whatOneChoosesIsWrittenAtOnce() {
        val state = show()
        compose.onNode(hasSetTextAction()).performTextInput(" Finn " + "x".repeat(60))
        assertEquals(40, state.name.length)
        compose.onNode(hasSetTextAction()).performTextReplacement("x".repeat(39) + "\uD83C\uDF89")
        assertEquals("no sign is cut in two", "x".repeat(39), state.name)
        compose.onNode(hasSetTextAction()).performTextReplacement(" Finn ")
        written { it.displayName == "Finn" }
        compose.onNode(hasSetTextAction()).performImeAction()

        compose.onNodeWithText("Automatisch").assertIsSelected()
        compose.onNodeWithText("Dunkel").performClick().assertIsSelected()
        compose.onNodeWithText("Automatisch").assertIsNotSelected()
        written { it.themeMode == ThemeMode.DARK && it.dynamicColor }
        compose.onNodeWithContentDescription("Wald").performClick().assertIsSelected()
        written { it.accent == AccentColor.FOREST && !it.dynamicColor && it.themeMode == ThemeMode.DARK }
        press("Weiter")

        sign(state, isPen = true)
        compose.onNodeWithText("Stift erkannt", substring = true).assertIsDisplayed()
        written { it.stylusSeen && !it.fingersDraw }
        compose.onNodeWithContentDescription("Wie kräftig schreibst du?").performSemanticsAction(SemanticsActions.SetProgress) { it(.9f) }
        compose.waitUntil(5_000) { app.settings.toolState.value.pen.width == 2.6f }
        compose.waitForIdle()
        assertEquals(1f, state.thickness, .001f)
        press("Weiter")

        val before = app.settings.settings.value.paper
        compose.onNodeWithText("Liniert").assertIsSelected()
        compose.onNodeWithText("Kariert").performClick().assertIsSelected()
        written { it.paper == before.copy(pattern = PaperPattern.SQUARED) }
    }

    @Test
    fun whoWritesWithTheFingerGoesOnDoingSo() {
        val state = show(WelcomePlace.PEN)
        sign(state, isPen = false)
        compose.onNodeWithText("Du schreibst mit dem Finger", substring = true).assertIsDisplayed()
        assertEquals("a pen that comes later still takes over", AppSettings(), runBlocking { app.settings.loaded() })
        // Once more: the sheet is empty, and what was recognised stays.
        compose.onNodeWithText("Nochmal").performClick()
        assertTrue(state.signed.isEmpty())
        compose.onNodeWithText("Ohne Unterschrift weiter").assertIsDisplayed()
        compose.onNodeWithText("Du schreibst mit dem Finger", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
    fun notebooksComeAndGo() {
        val state = show(WelcomePlace.NOTEBOOKS)
        compose.onNodeWithText("Ohne Hefte weiter").assertIsDisplayed()
        compose.onNodeWithText("Mathe").performClick().assertIsSelected()
        compose.onNodeWithText("Weiter").assertIsDisplayed()
        compose.onNodeWithText("Eigenes").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Theater | AG")
        compose.onNodeWithText("Hinzufügen").performClick()
        compose.onNodeWithText("Theater | AG").assertIsSelected()
        assertEquals(listOf("", "Theater | AG"), state.notebooks.map { it.title })
        // What one has typed is not gone with one tap, and comes back with the next.
        compose.onNodeWithText("Theater | AG").performClick().assertIsNotSelected()
        assertEquals(listOf(""), state.notebooks.map { it.title })
        compose.onNodeWithText("Theater | AG").performClick().assertIsSelected()
        compose.onNodeWithText("Theater | AG").performClick()
        compose.onNodeWithText("Mathe").performClick().assertIsNotSelected()
        compose.onNodeWithText("Ohne Hefte weiter").assertIsDisplayed()
    }

    @Test
    fun theWayToOneMoreStaysInSight() {
        val state = show(WelcomePlace.NOTEBOOKS)
        val free = 830.dp - SetupForm(DpSize(384.dp, 830.dp), 0.dp, 0.dp).ink(WelcomePlace.NOTEBOOKS)
        for (title in listOf("Yoga", "Physik-Leistungskurs Q1", "Rezepte", "Chor", "Theater und Bühnenbild")) {
            compose.runOnIdle { state.notebooks += FirstNotebook(title, null, title) }
            compose.waitForIdle()
            val more = compose.onNodeWithText("Eigenes").getUnclippedBoundsInRoot()
            assertTrue("after $title it reaches to ${more.bottom}", more.bottom <= free)
        }
    }

    @Test
    fun thePagesFollowTheFingerAndGoNoFurtherThanTheirEnds() {
        val state = show()
        compose.onNode(hasSetTextAction()).performTextInput("Finn")
        compose.onRoot().performTouchInput { swipeRight() }
        compose.onNodeWithText("Wie heißt du?").assertIsDisplayed()
        assertEquals(WelcomePlace.NAME, state.place)
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(WelcomePlace.LOOK, state.place)
        compose.onNodeWithText("Hell oder dunkel?").assertIsDisplayed()
        compose.onNodeWithText("Wie heißt du?").assertDoesNotExist()
        // Only a little, and it comes back.
        compose.onRoot().performTouchInput {
            down(Offset(width * .6f, 90f))
            repeat(8) { moveBy(Offset(-6f, 0f), 40) }
            up()
        }
        compose.waitForIdle()
        assertEquals(WelcomePlace.LOOK, state.place)
        compose.onRoot().performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(WelcomePlace.NAME, state.place)
        compose.onNode(hasSetTextAction()).assertTextEquals("Finn")
        compose.onNodeWithText("Weiter").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
    fun aHandBesideTheNotebookTurnsNoPage() {
        val state = show(WelcomePlace.PEN)
        compose.onRoot().performTouchInput {
            down(0, Offset(760f, 560f))
            down(1, Offset(330f, 400f))
            repeat(8) { moveBy(1, Offset(8f, 0f)) }
            up(1)
            // The pen is away, and the hand follows it.
            repeat(12) { moveBy(0, Offset(-16f, 0f)) }
            up(0)
        }
        compose.waitForIdle()
        assertEquals(WelcomePlace.PEN, state.place)
        // Alone it is a finger again.
        compose.onRoot().performTouchInput { swipeLeft(startX = 1200f, endX = 700f) }
        compose.waitForIdle()
        assertEquals(WelcomePlace.PAPER, state.place)
    }

    @Test
    @Config(qualifiers = "de-w412dp-h440dp-port-mdpi")
    fun bothWaysOnAreWholeInHalfAPhone() {
        val state = show(WelcomePlace.READY)
        state.isLaidOut = true
        compose.waitForIdle()
        for (word in listOf("Zeig mir, wie es geht", "Direkt loslegen")) {
            val node = compose.onNodeWithText(word).assertIsDisplayed().fetchSemanticsNode()
            val laidOut = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laidOut)
            assertTrue("\"$word\" is cut", laidOut.single().isWhole())
        }
    }

    @Test
    fun aVoiceSaysWhatTheLastPageSays() {
        val state = show(WelcomePlace.READY)
        fun title() = compose.onNode(isHeading()).fetchSemanticsNode().config
        state.isLaidOut = false
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeByFrame()
        assertEquals(compose.activity.getString(R.string.welcome_ready_text), title()[SemanticsProperties.PaneTitle])
        state.isLaidOut = true
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("Alles bereit", title()[SemanticsProperties.PaneTitle])
        assertEquals(listOf("Alles bereit"), title()[SemanticsProperties.Text].map { it.text })
    }

    @Test
    fun theLastPageWaitsForTheNotebooks() {
        val state = show(WelcomePlace.NOTEBOOKS)
        state.name = "Finn"
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        press("Ohne Hefte weiter")
        compose.mainClock.advanceTimeBy(300)
        assertFalse("the notebook is still on its way to its place", state.isLaidOut)
        compose.onNodeWithText("Deine Hefte warten schon", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Zeig mir, wie es geht").assertDoesNotExist()
        compose.mainClock.advanceTimeUntil(5_000) { state.isLaidOut }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("Alles bereit, Finn").assertIsDisplayed()
        compose.onNodeWithText("Zeig mir, wie es geht").performClick()
        assertEquals(WelcomeEnd.TOUR, ended)
    }

    @Test
    fun withoutAnimationsEverythingIsThereAtOnce() {
        movements(false)
        val state = show(WelcomePlace.LOOK)
        compose.onNodeWithText("Dunkel").performClick()
        written { it.themeMode == ThemeMode.DARK }
        press("Weiter")
        compose.onNodeWithText("Hell oder dunkel?").assertDoesNotExist()
        compose.onNodeWithText("Unterschreib mal").assertIsDisplayed()
        assertEquals(WelcomePlace.PEN, state.place)
    }

    @Test
    fun largeLettersAreCutNowhere() {
        val state = show(fontScale = 2f)
        for (place in WelcomePlace.entries.drop(1)) {
            state.go(place)
            if (place == WelcomePlace.PEN) sign(state, isPen = false)
            if (place == WelcomePlace.READY) state.isLaidOut = true
            compose.waitForIdle()
            val last = when (place) {
                WelcomePlace.LOOK -> compose.onNodeWithContentDescription("Ozean")
                WelcomePlace.PEN -> compose.onNodeWithContentDescription("Wie kräftig schreibst du?")
                WelcomePlace.PAPER -> compose.onNodeWithText("Blanko")
                WelcomePlace.NOTEBOOKS -> compose.onNodeWithText("Eigenes")
                else -> null
            }
            last?.performScrollTo()?.assertIsDisplayed()
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            for (node in compose.onAllNodesWithText("", substring = true).fetchSemanticsNodes()) {
                assertTrue("$place: ${node.config} is beside the window", node.boundsInRoot.left >= 0f && node.boundsInRoot.right <= root.right)
                val laidOut = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laidOut)
                laidOut.forEach { assertTrue("$place: \"${it.layoutInput.text}\" is cut", it.isWhole()) }
            }
        }
    }

    private fun show(place: WelcomePlace = WelcomePlace.NAME, fontScale: Float = 1f): WelcomeState {
        val state = WelcomeState(place, hasBegun = true)
        compose.setContent {
            CompositionLocalProvider(LocalAppContainer provides app, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                val settings by app.settings.settings.collectAsStateWithLifecycle()
                BetterNotesTheme(settings) {
                    val ink = remember { InkWell() }
                    val colors = rememberInkColors(ink, null)
                    val form = SetupForm(newsRoom(), 24.dp, 0.dp)
                    Box(Modifier.fillMaxSize()) {
                        SetupPage(state, ink, colors, form, state::go, onSwipe = state::go)
                        SetupControls(state, form, state::go) { ended = it }
                    }
                }
            }
        }
        compose.waitForIdle()
        return state
    }

    /** Nothing is left out at the end, and no word is broken. */
    private fun TextLayoutResult.isWhole(): Boolean {
        val text = layoutInput.text
        return getLineEnd(lineCount - 1) == text.length && (0 until lineCount).all { !isLineEllipsized(it) } &&
            (0 until lineCount - 1).all { text[getLineEnd(it) - 1].let { last -> last.isWhitespace() || last == '-' } }
    }

    private fun press(word: String) {
        compose.onNodeWithText(word).performClick()
        compose.waitForIdle()
    }

    private fun sign(state: WelcomeState, isPen: Boolean) {
        state.signed += SignedLine(FloatArray(8) { it.toFloat() })
        state.usesPen = isPen
        compose.waitForIdle()
    }

    private fun written(isSo: (AppSettings) -> Boolean) = compose.waitUntil(5_000) { isSo(app.settings.settings.value) }

    private fun movements(on: Boolean) {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, if (on) 1f else 0f)
    }
}
