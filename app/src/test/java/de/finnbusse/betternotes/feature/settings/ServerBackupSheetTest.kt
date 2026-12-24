package de.finnbusse.betternotes.feature.settings

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.testing.TestApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Moving about in the sheet of the server backup: back leads one page back, and removing the server asks first. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class ServerBackupSheetTest : ServerBackupTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private var dismissed = 0

    private fun show() {
        runCatching { androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().setExecutor { it.run() }.build()) }
        compose.setContent { TestApp(app) { ServerBackupSheet({ dismissed++ }, ServerBackupViewModel(app, backup)) } }
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun backLeadsFromTheAccountToTheOverviewAndThenOut() {
        show()
        compose.onNodeWithText("anna", substring = true).performClick()
        compose.onNodeWithText("Server entfernen").assertExists()
        back()
        compose.onNodeWithText("Server entfernen").assertDoesNotExist()
        compose.onNodeWithText("Automatisch auf einen Server").assertExists()
        assertEquals(0, dismissed)
        back()
        assertEquals(1, dismissed)
    }

    @Test
    fun removingTheServerAsksFirst() {
        show()
        compose.onNodeWithText("anna", substring = true).performClick()
        compose.onNodeWithText("Server entfernen").performClick()
        compose.onNodeWithText("Abbrechen").performClick()
        assertTrue(backup.status.value.config.configured)
        compose.onNodeWithText("Server entfernen").performClick()
        compose.onNodeWithText("Server entfernen?").assertExists()
        compose.onAllNodes(androidx.compose.ui.test.hasText("Server entfernen") and androidx.compose.ui.test.hasClickAction())[1].performClick()
        compose.waitUntil(10_000) { !backup.status.value.config.configured }
        assertFalse(backup.status.value.config.enabled)
        assertEquals(1, dismissed)
    }
}
