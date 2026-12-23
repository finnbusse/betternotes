package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.feature.library.goodnotes.EntryKind
import de.finnbusse.betternotes.feature.library.goodnotes.FailedFile
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesFailure
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImport
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportSheetLayout
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportState
import de.finnbusse.betternotes.feature.library.goodnotes.ImportProgress
import de.finnbusse.betternotes.feature.library.goodnotes.ImportSource
import de.finnbusse.betternotes.feature.library.goodnotes.ImportSummary
import de.finnbusse.betternotes.feature.library.goodnotes.SourceEntry
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val TABLET_DE = "de-w1280dp-h800dp-land-mdpi"
private const val PHONE_DE = "de-w412dp-h915dp-port-xhdpi"

/**
 * The GoodNotes import sheet in its three states, the library's progress row and a drag onto a
 * folder; written to `build/outputs/roborazzi/goodnotes_*.png` and `library_drag*.png`.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TABLET_DE)
class GoodNotesScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val release = CountDownLatch(1)

    @After
    fun tearDown() {
        release.countDown()
    }

    private fun settle() {
        repeat(12) {
            compose.waitForIdle()
            Thread.sleep(40)
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        settle()
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    }

    private fun shell(container: AppContainer, nav: LibraryNavigator = LibraryNavigator(), dark: Boolean = false) {
        compose.setContent {
            TestApp(container, dark, AccentColor.INK) {
                CompositionLocalProvider(LocalLibraryClock provides LibraryTestData.clock) {
                    LibraryShell(nav = nav, onOpenDocument = { _, _ -> })
                }
            }
        }
        settle()
    }

    private fun sheet(state: GoodNotesImportState, dark: Boolean) {
        val container = testContainer().also { LibraryTestData.seed(it) }
        compose.setContent {
            TestApp(container, dark, AccentColor.INK) {
                GoodNotesImportSheetLayout(state, {}, {}, {}, {})
            }
        }
    }

    private val running = GoodNotesImportState.Running(ImportProgress.Importing(37, 124, "Biologie Q2 – Genetik.pdf"))
    private val finished = GoodNotesImportState.Finished(
        ImportSummary(
            imported = 118,
            skipped = 2,
            failed = listOf(
                FailedFile("Schule/Mathe/Klausur 3.pdf", GoodNotesFailure.PASSWORD_PROTECTED),
                FailedFile("Schule/Deutsch/Faust Notizen.goodnotes", GoodNotesFailure.GOODNOTES_FORMAT),
                FailedFile("Privat/Scan.pdf", GoodNotesFailure.DAMAGED),
                FailedFile("Uni/Vorlesung 12.pdf", GoodNotesFailure.OUT_OF_SPACE),
            ),
        ),
    )

    // ---------------------------------------------------------------- the sheet

    @Test
    fun startFromCreateMenu() {
        shell(testContainer().also { LibraryTestData.seed(it) }, LibraryNavigator(LibrarySection.NOTES))
        compose.onNodeWithContentDescription("Neu erstellen").performClick()
        settle()
        compose.onNodeWithText("Aus GoodNotes importieren").performClick()
        capture("goodnotes_start")
    }

    @Test
    fun startDark() {
        sheet(GoodNotesImportState.Idle, dark = true)
        capture("goodnotes_start_dark")
    }

    @Test
    fun runningSheet() {
        sheet(running, dark = false)
        capture("goodnotes_running")
    }

    @Test
    fun runningSheetDark() {
        sheet(running, dark = true)
        capture("goodnotes_running_dark")
    }

    @Test
    fun summary() {
        sheet(finished, dark = false)
        capture("goodnotes_summary")
    }

    @Test
    fun summaryDark() {
        sheet(finished, dark = true)
        capture("goodnotes_summary_dark")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneStart() {
        sheet(GoodNotesImportState.Idle, dark = false)
        capture("goodnotes_phone_start")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneRunningDark() {
        sheet(running, dark = true)
        capture("goodnotes_phone_running_dark")
    }

    @Test
    @Config(qualifiers = PHONE_DE)
    fun phoneSummary() {
        sheet(finished, dark = false)
        capture("goodnotes_phone_summary")
    }

    // --------------------------------------------------- the row while it runs

    /** A large export whose fourth file takes until the test ends to arrive. */
    private inner class SlowExport : ImportSource {
        private val fixture = PdfFixtures.copy("fixture.pdf").readBytes()
        private val names = listOf("Analysis", "Lineare Algebra", "Physik", "Biologie Q2 – Genetik") + List(120) { "Heft ${it + 1}" }
        private val entries = names.map { SourceEntry(listOf("Schule"), "$it.pdf", fixture.size.toLong(), null, EntryKind.PDF) }

        override suspend fun scan() = entries

        override suspend fun read(wanted: Set<String>, visit: suspend (SourceEntry, InputStream) -> Unit) {
            entries.take(3).forEach { visit(it, fixture.inputStream()) }
            visit(
                entries[3],
                object : InputStream() {
                    override fun read(): Int {
                        release.await(60, TimeUnit.SECONDS)
                        return -1
                    }
                },
            )
        }
    }

    private fun runningImport(container: AppContainer): GoodNotesImport {
        val import = GoodNotesImport.of(container)
        import.start(SlowExport())
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            val progress = (import.state.value as? GoodNotesImportState.Running)?.progress
            if (progress is ImportProgress.Importing && progress.done == 3 && progress.current != null) break
            Thread.sleep(20)
        }
        return import
    }

    @Test
    fun rowInNotes() {
        val container = testContainer().also { LibraryTestData.seed(it) }
        val import = runningImport(container)
        shell(container, LibraryNavigator(LibrarySection.NOTES))
        capture("goodnotes_row_notes")
        import.cancel()
    }

    @Test
    fun rowOnStartDark() {
        val container = testContainer().also { LibraryTestData.seed(it) }
        val import = runningImport(container)
        shell(container, dark = true)
        capture("goodnotes_row_start_dark")
        import.cancel()
    }

    // ------------------------------------------------------------ drag & drop

    @Test
    fun dragNotebookOntoFolder() {
        val container = testContainer()
        val ids = LibraryTestData.seed(container)
        shell(container, LibraryNavigator(LibrarySection.NOTES))
        val card = compose.onNodeWithText("Biologie LK")
        val from = card.fetchSemanticsNode().boundsInRoot
        val folder = compose.onAllNodesWithText("Uni").onFirst().fetchSemanticsNode().boundsInRoot
        val target = folder.center - from.topLeft
        card.performTouchInput {
            down(center)
            repeat(8) {
                advanceEventTime(100)
                move()
            }
            val steps = 12
            val start = center
            for (i in 1..steps) {
                advanceEventTime(16)
                moveTo(start + (target - start) * (i.toFloat() / steps))
            }
        }
        capture("library_drag")
        // The floating label shows the title too; the card comes first in the tree.
        compose.onAllNodesWithText("Biologie LK").onFirst().performTouchInput { up() }
        settle()
        val inUni = runBlocking { container.library.observeDocumentsInFolder(ids.uni).first() }.map { it.title }
        assertEquals(true, "Biologie LK" in inUni)
        compose.onNodeWithText("Rückgängig").assertExists()
        capture("library_drag_dropped")
        compose.onNodeWithText("Rückgängig").performClick()
        settle()
        val after = runBlocking { container.library.observeDocumentsInFolder(ids.uni).first() }.map { it.title }
        assertEquals(false, "Biologie LK" in after)
    }
}
