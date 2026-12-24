package de.finnbusse.betternotes.feature.library

import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.library.create.PdfImportSheet
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.pdf.PdfImporter
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** A sheet leaves downwards, and nobody waits for it: what was chosen has happened, and touches go to what lies below. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class SheetMotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val files = TemporaryFolder()

    private val stage = LibraryStage(compose)

    private fun sheets() = compose.onAllNodes(isRoot()).fetchSemanticsNodes(false).size - 1
    private fun touchable() = ShadowDialog.getLatestDialog().window!!.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0

    @Test
    fun aSecondTapDoesNotCreateASecondNotebook() = with(stage) {
        show(LibraryNavigator())
        val before = runBlocking { app.library.observeDocuments().first() }.size
        first("Neues Notizheft").performClick()
        settle()
        val create = first("Erstellen")
        create.performClick()
        create.performClick()
        framesUntil("the notebook to be open") { opened.isNotEmpty() }
        assertEquals("the sheet is still on its way out", 1, sheets())
        create.performClick()
        settle()
        assertEquals(0, sheets())
        assertEquals(1, opened.size)
        assertEquals(before + 1, runBlocking { app.library.observeDocuments().first() }.size)
    }

    @Test
    fun whatLiesUnderALeavingSheetCanBeTouched() = with(stage) {
        show()
        openMenuOf("Biologie LK")
        last("Tags").performClick()
        settle()
        assertEquals(1, sheets())
        assertTrue(touchable())
        val up = at("Neuer Tag")?.top
        first("Fertig").performClick()
        repeat(4) { frame() }
        assertEquals("still to be seen", 1, sheets())
        assertTrue("on its way down", up == null || at("Neuer Tag")!!.top > up)
        assertEquals(false, touchable())
        tap(at("Biologie LK")!!.center)
        framesUntil("the notebook to be open", max = 8) { opened.isNotEmpty() }
        assertEquals("nobody waited for it", 1, sheets())
        settle()
        assertEquals(0, sheets())
        assertEquals(listOf("Biologie LK"), opened)
    }

    /** Tapped beside, left with back or pulled down: it is closed when it starts to go, not when it is gone. */
    @Test
    fun aSheetThatWasSentAwayIsInNobodysWay() = with(stage) {
        show(LibraryNavigator())
        fun sheet(block: TouchInjectionScope.() -> Unit) = compose.onAllNodes(isRoot()).onLast().performTouchInput(block)
        val ways = mapOf(
            "tapped beside" to {
                sheet {
                    down(Offset(40f, 700f))
                    up()
                }
            },
            "back" to { compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() } },
            "pulled down" to {
                sheet {
                    down(Offset(640f, at("Neues Notizheft")!!.top - 12f))
                    repeat(10) { moveBy(Offset(0f, 40f)) }
                    up()
                }
            },
        )
        for ((way, send) in ways) {
            first("Neues Notizheft").performClick()
            settle()
            assertEquals(way, 1, sheets())
            assertTrue(way, touchable())
            send()
            framesUntil("$way: touches go to what lies under it", max = 6) { !touchable() }
            assertEquals("$way: still to be seen", 1, sheets())
            // The next one is asked for while the last one slides out, and stays.
            first("Whiteboard").performClick()
            settle()
            assertEquals("$way: the next one is there", 1, sheets())
            assertTrue(way, touchable())
            compose.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
            settle()
            assertEquals(way, 0, sheets())
        }
    }

    @Test
    fun anotherSheetComesWhileTheOneItWasAskedForInLeaves() = with(stage) {
        show()
        openMenuOf("Biologie LK")
        last("Tags").performClick()
        settle()
        first("Tags verwalten").performClick()
        repeat(5) { frame() }
        assertEquals(2, sheets())
        assertTrue(touchable())
        settle()
        assertEquals(1, sheets())
    }

    @Test
    fun aRunningImportIsToBeSeenAndSaysInPlaceWhatWentWrong() = with(stage) {
        val app = testContainer()
        val results = Channel<ImportResult>()
        val importer = object : PdfImporter {
            override suspend fun importAsDocument(uri: Uri, folderId: String?, onProgress: (Float) -> Unit) = results.receive()
            override suspend fun insertIntoDocument(docId: String, position: Int, uri: Uri, onProgress: (Float) -> Unit) = results.receive()
        }
        app.javaClass.getDeclaredField("pdfImporter\$delegate").apply { isAccessible = true }.set(app, lazyOf<PdfImporter>(importer))
        val vm = LibraryViewModel(app)
        val file = PdfFixtures.copy("fixture.pdf", files.root)
        compose.setContent { TestApp(app) { PdfImportSheet(vm, onPickAnother = {}) } }
        compose.waitForIdle()
        // The indicator never rests, so the clock is held from here on.
        compose.mainClock.autoAdvance = false
        fun import() = vm.importFiles(listOf(Uri.fromFile(file)), null, onImported = { opened += it }, onBackground = {}, onBackup = {})

        import()
        framesUntil("the import to say so") { has("Wird importiert") }
        repeat(40) { frame() }
        val up = at("Wird importiert")!!.top
        assertTrue("$up", up < 700f)
        results.trySend(ImportResult.Failed(ImportFailure.UNREADABLE))
        framesUntil("what went wrong") { has("Diese Datei lässt sich nicht lesen") }
        assertEquals(1, sheets())
        assertEquals("the same sheet", up, at("Diese Datei lässt sich nicht lesen")!!.top, 40f)
        repeat(40) { frame() }
        first("Schließen").performClick()
        framesUntil("it to leave", max = 40) { sheets() == 0 }

        import()
        framesUntil("the import to say so") { has("Wird importiert") }
        repeat(40) { frame() }
        results.trySend(ImportResult.Success("doc", 4))
        framesUntil("the document to be open") { opened.isNotEmpty() }
        repeat(3) { frame() }
        assertEquals("the sheet nobody could swipe away leaves by itself", 1, sheets())
        assertTrue(at("Wird importiert")!!.top > up)
        framesUntil("it to be gone", max = 40) { sheets() == 0 }
    }
}
