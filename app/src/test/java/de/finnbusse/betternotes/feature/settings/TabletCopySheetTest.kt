package de.finnbusse.betternotes.feature.settings

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.ui.SheetHost
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Moving about in the sheet of the copy on this tablet. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class TabletCopySheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private var open by mutableStateOf(true)

    private fun showRestore() {
        open = true
        compose.waitForIdle()
        compose.onNode(hasText("Hefte zurückholen") and hasClickAction()).performClick()
        compose.onNodeWithText("Kopie auf diesem Gerät").assertDoesNotExist()
    }

    /** Back leads one page back; tapped away, the whole sheet is closed and not left empty at the lower edge. */
    @Test
    fun backLeadsToTheFirstPageAndATapBesideItOut() {
        val app = testContainer()
        compose.setContent { TestApp(app) { SheetHost(Unit.takeIf { open }) { TabletCopySheet { open = false } } } }
        showRestore()
        compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Kopie auf diesem Gerät").assertExists()
        assertTrue(open)
        showRestore()
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Kopie auf diesem Gerät").assertExists()
        compose.onNodeWithContentDescription("Zurück").assertDoesNotExist()
        showRestore()
        compose.onAllNodes(isRoot()).onLast().performTouchInput {
            down(Offset(40f, 700f))
            up()
        }
        compose.waitForIdle()
        assertFalse(open)
        compose.onNodeWithText("Hefte zurückholen").assertDoesNotExist()
    }
}
