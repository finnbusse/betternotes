package de.finnbusse.betternotes.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.feature.handwriting.HwrModelProblem
import de.finnbusse.betternotes.feature.handwriting.HwrModelStatus
import de.finnbusse.betternotes.testing.screenshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The row of the handwriting model: its title in full, the reason and the button, on a phone and on a tablet. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w411dp-h891dp-xxhdpi")
class ModelRowTest {
    @get:Rule
    val rule = createComposeRule()

    private fun show(width: Int, status: HwrModelStatus) = rule.setContent {
        BetterNotesTheme { Box(Modifier.width(width.dp)) { BnListGroup { ModelRow(status, HwrModelProblem.OFFLINE, {}, {}) } } }
    }

    private fun assertTitleIsWhole() {
        val laidOut = ArrayList<TextLayoutResult>()
        rule.onNodeWithText("Erkennungsmodell").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(laidOut) }
        assertFalse("the title is cut", laidOut.single().isLineEllipsized(0))
    }

    private fun buttonIsBelow(): Boolean =
        rule.onNodeWithText("Erneut versuchen").getUnclippedBoundsInRoot().top > rule.onNodeWithText("Erkennungsmodell").getUnclippedBoundsInRoot().bottom

    @Test
    fun onANarrowPhoneTheButtonMakesRoomForTheTitle() {
        show(320, HwrModelStatus.FAILED)
        assertTitleIsWhole()
        assertTrue(buttonIsBelow())
        rule.onNodeWithText("Kein Internet.", substring = true).assertExists()
    }

    @Test
    fun theReasonIsNotSqueezedBesideTheButton() {
        // Wide enough for the title beside the button, but not for the sentence below it.
        show(361, HwrModelStatus.FAILED)
        assertTitleIsWhole()
        assertTrue(buttonIsBelow())
    }

    @Test
    fun aShortButtonStaysBesideTheTitle() {
        show(360, HwrModelStatus.MISSING)
        assertTitleIsWhole()
        val title = rule.onNodeWithText("Erkennungsmodell").getUnclippedBoundsInRoot()
        assertTrue(rule.onNodeWithText("Laden").getUnclippedBoundsInRoot().left > title.right)
    }

    @Test
    @Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
    fun onATabletNothingMoves() {
        show(640, HwrModelStatus.FAILED)
        assertTitleIsWhole()
        assertFalse(buttonIsBelow())
    }

    @Test
    fun looks() = screenshot("settings_model_row_phone", dark = true) {
        Column(Modifier.padding(horizontal = 25.dp, vertical = 24.dp), Arrangement.spacedBy(16.dp)) {
            for (status in HwrModelStatus.entries) {
                for (problem in if (status == HwrModelStatus.FAILED) HwrModelProblem.entries else listOf(HwrModelProblem.UNKNOWN)) {
                    BnListGroup { ModelRow(status, problem, {}, {}) }
                }
            }
            BnListGroup { SwitchRow(stringResource(R.string.settings_hwr_index), stringResource(R.string.settings_hwr_index_text), true, keepsIconPlace = true) {} }
        }
    }
}
