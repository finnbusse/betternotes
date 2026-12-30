package de.finnbusse.betternotes.feature.paper

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.feature.pdf.DefaultDocumentExporter
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.feature.pdf.NativePdfToolkit
import de.finnbusse.betternotes.feature.pdf.PaperCollection
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.pdf.WritingPdfDocument
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** The whole way of an own paper: from the PDF that is chosen in the sheet to the notebook that comes back from a backup. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE, shadows = [WritingPdfDocument::class])
class OwnPaperWayTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = testContainer()

    /** `PdfRenderer` does not work on the JVM: the pages are drawn by the test, everything else is the app's own. */
    private val pages = Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> Backdrops.printedPage(canvas) })
    private val stage by lazy { PaperStage(compose, app) }
    private val dir: File = Files.createTempDirectory("bn-way").toFile()

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            assertTrue(what, System.nanoTime() < end)
            stage.settle(1)
        }
        stage.settle()
    }

    /** Taps the way to a PDF and answers the picker of the system with [file]. */
    private fun pick(file: File) {
        stage.tap("PDF als Papier")
        val asked = shadowOf(compose.activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked.intent.action)
        compose.runOnUiThread { shadowOf(compose.activity).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))) }
    }

    private fun specs(docId: String) = runBlocking { app.pages.getPages(docId).map { it.paper() } }

    @Test
    fun fromThePdfToTheNotebookThatComesBack() {
        val file = File(dir, "Briefpapier.pdf").also { PdfFixtures.copy("worksheet.pdf", dir).renameTo(it) }
        val bytes = file.readBytes()
        val print = NativePdfToolkit.extractText(file.path, 0, 1).single()
        assertTrue(print.isNotBlank())
        val locked = PdfFixtures.copy("locked.pdf", dir)

        app.withPapers(PaperCollection(app, pages = pages))
        stage.library()
        stage.new("Neues Heft", "Heft")
        stage.tap("Papier anpassen")
        pick(locked)
        until("the refusal is said") { stage.shown(compose.activity.getString(R.string.library_import_locked_title)) }
        pick(file)
        until("the PDF is there") { stage.shown("Briefpapier") }
        val paper = app.ownPapers.papers.value.single()
        val spec = paper.sheet.spec()
        until("it is shown") { pages.renders > 0 }
        stage.tap("Als Standard merken")
        until("it is the standard") { app.settings.settings.value.paper.own == paper.sheet }
        stage.tap("Zurück")
        assertTrue(stage.chosen("Briefpapier, Papier anpassen"))
        stage.tap("Erstellen")
        until("the notebook opens") { stage.opened.isNotEmpty() }
        val id = stage.opened.single()
        assertEquals(listOf(spec), specs(id))

        runBlocking {
            app.pages.addPage(id)
            val copy = app.library.duplicateDocument(id, "Kopie")!!
            assertEquals(listOf(spec, spec), specs(copy))
            val zip = ByteArrayOutputStream().also { BackupManager(app).exportTo(it) }.toByteArray()

            // Everything goes: the paper and both notebooks.
            app.ownPapers.forget(app.ownPapers.remove(paper.id)!!)
            app.library.trashDocuments(listOf(id, copy))
            app.library.deleteDocumentsPermanently(listOf(id, copy))
            assertNull(app.library.getDocument(copy))
            assertEquals(null, app.settings.settings.value.paper.own)

            assertTrue(BackupManager(app).restoreFrom(ByteArrayInputStream(zip)) is RestoreResult.Success)
            assertEquals(listOf(paper), app.ownPapers.papers.value)
            for (doc in listOf(id, copy)) {
                assertEquals(listOf(spec, spec), specs(doc))
                val page = app.pages.getFirstPage(doc)!!
                assertArrayEquals(bytes, app.files.assetFile(doc, page.pdfAsset!!).readBytes())
                val export = DefaultDocumentExporter(app).export(ExportRequest(doc, null, ExportFormat.PDF, includePaper = false)) {}
                assertEquals(listOf(print, print), NativePdfToolkit.extractText((export as ExportResult.Success).file.path, 0, 2))
            }
            // The standard came back too: a notebook made without a question is on it.
            assertEquals(listOf(spec), specs(QuickCreate.create(app, DocumentType.NOTEBOOK)))
        }
    }
}
