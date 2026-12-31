package de.finnbusse.betternotes.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.LibraryStage
import de.finnbusse.betternotes.feature.library.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The point "Debugging" of the settings: who holds the number of the version finds it, nobody else does. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w384dp-h830dp-port-hdpi")
class DebuggingTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)
    private val nav = LibraryNavigator(LibrarySection.SETTINGS)
    private val version = "Version ${BuildConfig.VERSION_NAME}"

    private fun show(page: SettingsPage? = null) {
        nav.openSettings(page)
        stage.show(nav, before = { settings.update { it.copy(showsDebugging = false) } })
        assertFalse(stage.has("Debugging"))
    }

    /** A finger comes down on the version, is moved by [by] and stays for [ms]. */
    private fun hold(ms: Long, by: Offset = Offset.Zero) {
        val node = if (nav.settingsPage == null) compose.onAllNodesWithText(version).onFirst().performScrollTo() else compose.onAllNodes(hasContentDescription(version)).onFirst()
        compose.mainClock.autoAdvance = true
        node.performTouchInput {
            down(center)
            if (by != Offset.Zero) moveBy(by)
            advanceEventTime(ms)
            moveBy(Offset.Zero)
            up()
        }
        compose.mainClock.advanceTimeBy(ms)
        stage.settle(20)
    }

    @Test
    fun holdingTheVersionBringsItAndDoesNotOpenThePage() {
        show()
        stage.felt.clear()
        hold(3_300)
        assertTrue(stage.has("Debugging"))
        assertNull(nav.settingsPage)
        assertEquals(1, stage.felt.count { it == HapticFeedbackType.Confirm })
    }

    @Test
    fun aTapOpensTheNewsAsBefore() {
        show()
        hold(60)
        assertEquals(SettingsPage.NEWS, nav.settingsPage)
        assertFalse(stage.app.settings.settings.value.showsDebugging)
    }

    @Test
    fun scrollingFromThereDoesNothing() {
        show()
        hold(3_300, by = Offset(0f, -120f))
        assertFalse(stage.has("Debugging"))
        assertNull(nav.settingsPage)
    }

    @Test
    fun onThePageOfTheNewsItLeadsThereAndCanBeHiddenAgain() {
        show(SettingsPage.NEWS)
        hold(3_300)
        assertEquals(SettingsPage.DEBUGGING, nav.settingsPage)
        assertTrue(stage.has("Einrichtung starten"))
        compose.onAllNodesWithText("Debugging ausblenden").onFirst().performClick()
        stage.settle(20)
        assertNull(nav.settingsPage)
        assertFalse(stage.has("Debugging"))
    }
}
