package de.finnbusse.betternotes.feature.library.trash

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.LibraryShell
import de.finnbusse.betternotes.feature.library.LibraryTestData
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

private const val TABLET_DE = "de-w1280dp-h800dp-land-mdpi"
private const val PHONE_DE = "de-w412dp-h915dp-port-xhdpi"

/** The trash with single pages and recordings: how it looks (`build/outputs/roborazzi/trash_*.png`) and what it does. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TABLET_DE)
class DeletedItemsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: AppContainer = testContainer()
    private lateinit var physics: String
    private lateinit var pages: List<String>

    /** [app] with a few deleted pages and a recording; [withNotebooks] adds the ordinary library with its trash. */
    private fun seed(withNotebooks: Boolean = true) = runBlocking {
        if (withNotebooks) LibraryTestData.seed(app)
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Physik Q1", spec = PageSpec(595f, 842f, PaperTemplate.GRID, PaperColors.WHITE))
        repeat(6) { app.pages.addPage(doc.id) }
        physics = doc.id
        pages = app.pages.getPages(doc.id).map { it.id }
        listOf(1, 2, 5).forEachIndexed { n, index ->
            RealInk.fill(app, doc.id, pages[index]) { page ->
                if (n == 0) return@fill RealInk.lectureNotes(page)
                RealInk.text(page, 56f, 40f, 460f, 40f, TextPayload(text = if (n == 1) "Impuls und Stoß" else "Aufgabe 4", fontSize = 24f))
                repeat(6 + 4 * n) { line -> RealInk.scribble(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF1B2A4A.toInt(), 1.8f, 60f, 330f + 30f * (line % 4), 120f + 38f * line, seed = 17f * line) }
            }
        }
        app.db.recordingDao().upsert(RecordingEntity("rec", doc.id, pages[1], "Stunde vom 12. November", "rec.m4a", 1, 2_712_000))
        app.files.audioFile(doc.id, "rec.m4a").writeBytes(ByteArray(100))
        app.pages.deletePages(doc.id, listOf(pages[1], pages[2], pages[5]))
        app.trash.deleteRecording("rec")
        val bio = app.library.createDocument(DocumentType.NOTEBOOK, "Biologie Klausurvorbereitung", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.IVORY))
        val first = app.pages.getFirstPage(bio.id)!!.id
        RealInk.fill(app, bio.id, first)
        app.pages.deletePages(bio.id, listOf(first), leaveOne = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.IVORY))
    }

    private fun show(dark: Boolean = false) {
        compose.setContent {
            TestApp(app, dark) {
                CompositionLocalProvider(LocalLibraryClock provides LibraryTestData.clock) {
                    LibraryShell(nav = LibraryNavigator(LibrarySection.TRASH), onOpenDocument = { _, _ -> })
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

    private fun capture(name: String) = captureScreenRoboImage("build/outputs/roborazzi/$name.png")

    @Test
    fun light() {
        seed()
        show()
        capture("trash_pages")
    }

    @Test
    fun dark() {
        seed()
        show(dark = true)
        capture("trash_pages_dark")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phone() {
        seed(withNotebooks = false)
        show()
        capture("trash_pages_phone")
    }

    @Test
    fun aPageComesBackFromItsMenuAndTheRestIsEmptied() {
        seed(withNotebooks = false)
        show()
        compose.onNodeWithText("Seite 3").performScrollTo().performClick()
        settle()
        capture("trash_pages_menu")
        compose.onNodeWithText("Wiederherstellen").performClick()
        settle()
        compose.onNodeWithText("Seite wieder in „Physik Q1“").assertExists()
        assertEquals(listOf(pages[0], pages[2], pages[3], pages[4], pages[6]), runBlocking { app.pages.getPages(physics).map { it.id } })
        compose.onAllNodesWithContentDescription("Alle wiederherstellen").onFirst().assertExists()
        compose.onNodeWithText("Papierkorb leeren").performClick()
        settle()
        compose.onNodeWithText("Alles, was hier liegt, wird endgültig gelöscht. Das lässt sich nicht rückgängig machen.").assertExists()
        capture("trash_pages_empty_dialog")
        compose.onNodeWithText("Leeren").performClick()
        settle()
        assertTrue(app.trash.items.value.isEmpty())
        compose.onNodeWithText("Der Papierkorb ist leer").assertExists()
    }

    /** Beside the name only the way back; what deletes everything is one tap further, and still asks. */
    @Test
    fun theNameOfTheNotebookOpensWhatCanBeDoneWithAllOfIt() {
        seed(withNotebooks = false)
        show()
        compose.onNodeWithContentDescription("Alle endgültig löschen").assertDoesNotExist()
        compose.onNodeWithText("Physik Q1").performClick()
        settle()
        capture("trash_pages_all_menu")
        compose.onNodeWithText("Alle endgültig löschen").performClick()
        settle()
        compose.onNodeWithText("Alles aus „Physik Q1“ endgültig löschen?").assertExists()
        assertTrue(app.trash.items.value.isNotEmpty())
        compose.onNodeWithText("Abbrechen").performClick()
        settle()
        compose.onNodeWithText("Physik Q1").performClick()
        settle()
        compose.onNodeWithText("Alle wiederherstellen").performClick()
        settle()
        assertEquals(7, runBlocking { app.pages.getPages(physics).size })
    }
}
