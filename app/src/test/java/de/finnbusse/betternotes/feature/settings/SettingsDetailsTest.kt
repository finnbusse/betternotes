package de.finnbusse.betternotes.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.LibraryStage
import de.finnbusse.betternotes.feature.library.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The small things of the settings that can be measured. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1707dp-h971dp-land-hdpi")
class SettingsDetailsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stage = LibraryStage(compose)

    private fun show(page: SettingsPage) = stage.show(LibraryNavigator(LibrarySection.SETTINGS, settingsPage = page))

    private fun open(row: String) {
        compose.mainClock.autoAdvance = true
        compose.onAllNodesWithText(row).onFirst().performScrollTo().performClick()
        stage.settle(20)
    }

    private fun place(words: String): Rect = compose.onAllNodes(hasText(words), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot

    /** The whole row is the switch: one thing to touch, with a name, a role and a state. */
    @Test
    fun aRowWithASwitchIsOneSwitch() {
        show(SettingsPage.PEN)
        val switch = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        val switches: List<SemanticsNode> = compose.onAllNodes(switch).fetchSemanticsNodes()
        assertTrue("${switches.size} switches", switches.size == 6)
        for (row in switches) {
            val words = row.config.getOrNull(SemanticsProperties.Text).orEmpty()
            assertEquals("headline and line below it: $words", 2, words.size)
        }
        val row = compose.onAllNodes(switch and hasText("Handballenerkennung"))
        val before = row.onFirst().fetchSemanticsNode().config[SemanticsProperties.ToggleableState]
        open("Handballenerkennung")
        assertNotEquals(before, row.onFirst().fetchSemanticsNode().config[SemanticsProperties.ToggleableState])
        assertEquals(1, row.fetchSemanticsNodes().size)
    }

    @Test
    fun wordsOfAPageBeginAtOneEdge() {
        show(SettingsPage.HANDWRITING)
        val edge = place("Erkennungsmodell").left
        assertEquals(edge, place("Handschrift durchsuchbar machen").left, 0.5f)
    }

    @Test
    fun wordsOfASheetBeginAtOneEdge() {
        show(SettingsPage.DATA)
        open("Kopie auf diesem Gerät")
        assertEquals(place("Aus einer früheren Installation").left, place("Kopie aktuell halten").left, 0.5f)
    }

    /** What is chosen has its tick at the end, as in every other list one thing is chosen from. */
    @Test
    fun theLanguageThatIsChosenSaysSo() {
        show(SettingsPage.HANDWRITING)
        open("Sprache")
        val chosen = compose.onAllNodes(isSelected() and hasAnyAncestor(isDialog())).fetchSemanticsNodes()
        assertEquals(listOf("Deutsch"), chosen.map { node -> node.config[SemanticsProperties.Text].joinToString { it.text } })
        assertEquals(place("English (US)").left, compose.onAllNodes(hasText("Deutsch") and hasAnyAncestor(isDialog()), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot.left, 0.5f)
    }

    @Test
    fun whatIsOffSaysJustThat() {
        show(SettingsPage.DATA)
        for (name in listOf("Backup in einen Ordner", "Backup auf einen Server")) {
            val row = compose.onAllNodes(SemanticsMatcher("a row named $name") { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.text == name })
            assertEquals(listOf(name, "Aus"), row.onFirst().fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text })
        }
    }
}
