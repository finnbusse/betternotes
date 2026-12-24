package de.finnbusse.betternotes.feature.library.trash

import android.os.storage.StorageManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.LibraryShell
import de.finnbusse.betternotes.feature.library.LibraryTestData
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.feature.settings.backup.ArchiveNote
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyState
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/** What the user is told where something could be lost, and the way out that comes with it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class WayBackTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: AppContainer = testContainer()

    private fun show(section: LibrarySection) {
        runBlocking { LibraryTestData.seed(app) }
        compose.setContent {
            TestApp(app, false) {
                CompositionLocalProvider(LocalLibraryClock provides LibraryTestData.clock) {
                    LibraryShell(nav = LibraryNavigator(section), onOpenDocument = { _, _ -> })
                }
            }
        }
        settle()
    }

    private fun settle() {
        repeat(20) {
            compose.waitForIdle()
            Thread.sleep(40)
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    private fun awaitText(text: String, there: Boolean) {
        repeat(20) {
            if (compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() == there) return
            compose.mainClock.advanceTimeBy(5_000)
            ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
            compose.waitForIdle()
        }
        throw AssertionError("$text: there=$there")
    }

    private fun capture(name: String) = captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    private fun last(text: String) = compose.onAllNodes(hasText(text)).let { all -> all[all.fetchSemanticsNodes().size - 1] }

    /** Ink that found no room is only in memory. The notice does not say it was safe, and it comes again until the page is saved. */
    @Test
    fun inkThatIsNotSavedIsNotCalledSafe() {
        show(LibrarySection.NOTES)
        app.integrity.report(IntegrityEvent.SaveFailing("doc", "page", storageFull = true))
        settle()
        val text = "Der Speicher ist voll. Was du zuletzt geschrieben hast, ist noch nicht gespeichert. Lass BetterNotes geöffnet und gib etwas Speicher frei, dann wird es gespeichert."
        compose.onNodeWithText(text).assertExists()
        capture("safety_not_saved")
        compose.onNodeWithText("Speicher freigeben").performClick()
        settle()
        assertEquals(StorageManager.ACTION_MANAGE_STORAGE, shadowOf(compose.activity.application).nextStartedActivity.action)
        repeat(2) {
            // It leaves room for other messages, and comes again as long as the ink is not saved.
            awaitText(text, there = false)
            awaitText(text, there = true)
        }
        app.integrity.report(IntegrityEvent.SaveRecovered("doc", "page"))
        settle()
        compose.onNodeWithText(text).assertDoesNotExist()
        compose.onNodeWithText("Die Seite ist jetzt gespeichert.").assertExists()
    }

    /** The copy on the tablet still has what the trash lets go: whoever empties it by mistake is told so, before and after. */
    @Test
    fun anEmptiedTrashSaysThatThereIsStillACopy() {
        show(LibrarySection.TRASH)
        val trashed = runBlocking { app.db.documentDao().getTrashed().map { it.id } }
        val notes = trashed.associate { "$it-0123.zip" to ArchiveNote(size = 10, sha256 = "", verifiedAt = 1, indexed = true) }
        File(app.context.noBackupFilesDir, TabletCopy.STATE_FILE).writeText(Json.encodeToString(TabletCopyState(enabled = true, notes = notes)))
        compose.onNodeWithText("Papierkorb leeren").performClick()
        settle()
        compose.onNodeWithText("${trashed.size} Hefte werden gelöscht. Eine Kopie bleibt noch 30 Tage auf diesem Tablet. So lange kannst du sie zurückholen.").assertExists()
        capture("trash_empty_in_copy")
        last("Papierkorb leeren").performClick()
        settle()
        assertEquals(0, runBlocking { app.library.observeTrash().first().size })
        capture("trash_emptied_in_copy")
        compose.onNodeWithText("Zurückholen").performClick()
        settle()
        compose.onNodeWithText("Hefte zurückholen").assertExists()
    }
}
