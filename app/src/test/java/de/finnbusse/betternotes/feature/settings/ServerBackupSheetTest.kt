package de.finnbusse.betternotes.feature.settings

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.ServerBackupStatus
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.runBlocking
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
        compose.onNodeWithText("Backup auf einen Server").assertExists()
        assertEquals(0, dismissed)
        back()
        assertEquals(1, dismissed)
    }

    /** Every page below the first one has its arrow, and the versions of a notebook are such a page. */
    @Test
    fun theArrowLeadsBackPageByPage() {
        runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Optik") }
        assertEquals(SyncOutcome.Done, runBlocking { backup.sync() })
        show()
        fun there(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        fun arrow() = compose.onNodeWithContentDescription("Zurück")
        arrow().assertDoesNotExist()
        compose.onNodeWithText("Vom Server wiederherstellen").performClick()
        compose.waitUntil(10_000) { there("Optik") }
        compose.onNodeWithText("Fertig").assertDoesNotExist()
        compose.waitForIdle()
        val title = compose.onNodeWithText("Vom Server wiederherstellen").fetchSemanticsNode()
        val lines = mutableListOf<TextLayoutResult>().also { title.config[SemanticsActions.GetTextLayoutResult].action!!(it) }
        val capitals = title.positionInRoot.y + lines[0].firstBaseline - with(compose.density) { 30.sp.toPx() * 0.35f }
        val round = arrow().fetchSemanticsNode()
        assertEquals("the arrow is level with the capitals of the title", capitals, round.positionInRoot.y + round.size.height / 2f, with(compose.density) { 1.dp.toPx() })
        assertEquals("nothing of its round is cut away", round.size.height.toFloat(), round.boundsInRoot.height, 0.5f)
        compose.onNodeWithText("Optik").performClick()
        compose.waitUntil(10_000) { there("Aktuelle Version") }
        compose.waitForIdle()
        compose.onNodeWithText("Alles wiederherstellen").assertDoesNotExist()
        arrow().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Aktuelle Version").assertDoesNotExist()
        compose.onNodeWithText("Alles wiederherstellen").assertExists()
        arrow().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Jetzt sichern").assertExists()
        arrow().assertDoesNotExist()
        assertEquals(0, dismissed)
    }

    /** That the next attempt comes by itself is only said where that is so. */
    @Test
    fun onlyTheBackupTriesAgainByItself() {
        var status = ""
        var line = ""
        val failed = ServerBackupStatus(config = backup.status.value.config, problem = ServerProblem.NO_CONNECTION)
        compose.setContent {
            TestApp(app) {
                status = serverBackupStatus(failed)
                line = stringResource(problemText(ServerProblem.NO_CONNECTION))
            }
        }
        compose.waitForIdle()
        assertEquals("Keine Verbindung zum Server. Es wird erneut versucht.", status)
        assertEquals("Keine Verbindung zum Server", line)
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
