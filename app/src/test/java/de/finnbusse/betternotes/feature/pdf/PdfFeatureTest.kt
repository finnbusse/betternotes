package de.finnbusse.betternotes.feature.pdf

import android.graphics.RectF
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.testContainer
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PdfFeatureTest {
    private val dir: File = Files.createTempDirectory("bn-pdf-feature").toFile()

    // ------------------------------------------------------------------ export helpers

    @Test
    fun fileNamesAreSanitised() {
        assertEquals("Lecture 3 a b.pdf", ExportSupport.fileName("  Lecture 3: a/b?  ", "pdf"))
        assertEquals("BetterNotes.png", ExportSupport.fileName(" ..  ", "png"))
        assertEquals("Übung 1.zip", ExportSupport.fileName("Übung\t1", "zip"))
        assertEquals(80 + 4, ExportSupport.fileName("x".repeat(200), "pdf").length)
    }

    @Test
    fun urlsAreDetected() {
        assertEquals(
            listOf("https://example.org/a?b=1", "http://de.wikipedia.org/wiki/Foo_(bar)", "https://www.test.de"),
            ExportSupport.findUrls("See https://example.org/a?b=1. Also (http://de.wikipedia.org/wiki/Foo_(bar)), www.test.de!"),
        )
        assertEquals(emptyList<String>(), ExportSupport.findUrls("no links, just https:// and www."))
    }

    @Test
    fun framesAndLinkRects() {
        val page = ExportSupport.frame(595.3f, 841.9f, null)
        assertEquals(595, page.overlayWidth)
        assertEquals(842, page.overlayHeight)
        val board = ExportSupport.frame(0f, 0f, RectF(100f, 50f, 300f, 150f))
        assertEquals(ExportFrame(76f, 26f, 248f, 148f), board)
        assertEquals(ExportFrame(0f, 0f, 800f, 600f), ExportSupport.frame(0f, 0f, null))

        val box = ExportSupport.bounds(BoxElement(1, 8, listOf(0f, 1f, -1f, 0f, 200f, 100f), 50f, 20f, "{}"))
        assertEquals(RectF(180f, 100f, 200f, 150f), box)
        assertEquals(listOf(104f, 74f, 124f, 124f), ExportSupport.linkRect(box, board, hasSource = false))
        assertEquals(listOf(180f, 100f, 200f, 150f), ExportSupport.linkRect(box, ExportSupport.frame(600f, 800f, null), hasSource = true))
        assertNull(ExportSupport.linkRect(RectF(900f, 900f, 950f, 950f), page, hasSource = false))
    }

    @Test
    fun planJsonMatchesTheNativeContract() {
        val json = ExportSupport.planJson(
            ComposePlan("/o.pdf", "/ov.pdf", "T", listOf(ComposePage("/s.pdf", 3), ComposePage(null)), listOf(ComposeLink(0, listOf(1f, 2f, 3f, 4f), "https://x.org"))),
        )
        assertEquals(
            """{"output":"/o.pdf","overlay":"/ov.pdf","title":"T","pages":[{"source":"/s.pdf","sourcePage":3},{"source":null,"sourcePage":0}],""" +
                """"links":[{"page":0,"rect":[1.0,2.0,3.0,4.0],"uri":"https://x.org"}]}""",
            json,
        )
    }

    @Test
    fun renderMatrixMapsRegionOntoBitmap() {
        // Renderer space 595 x 842 (whole points) for a 595.5 x 842.5 pt page; region = right half.
        val m = PdfRendererPageSource.renderMatrix(595f, 842f, 595.5f, 842.5f, RectF(297.75f, 0f, 595.5f, 842.5f), 300, 849)
        val pts = floatArrayOf(595f, 842f)
        m.mapPoints(pts)
        assertEquals(300f, pts[0], 0.01f)
        assertEquals(849f, pts[1], 0.01f)
    }

    // ------------------------------------------------------------------ import

    @Test
    fun importCreatesPdfDocumentWithPagesAndText() = runBlocking {
        val app = testContainer()
        val file = PdfFixtures.copy("fixture.pdf", File(dir, "in").apply { mkdirs() })
        val renamed = File(file.parentFile, "Skript Mathe.pdf").also { file.renameTo(it) }
        val progress = mutableListOf<Float>()
        val result = DefaultPdfImporter(app).importAsDocument(Uri.fromFile(renamed), null) { progress += it }
        assertTrue(result.toString(), result is ImportResult.Success)
        result as ImportResult.Success
        assertEquals(4, result.pageCount)
        val doc = app.library.getDocument(result.docId)!!
        assertEquals(DocumentType.PDF, doc.type)
        assertEquals("Skript Mathe", doc.title)
        val pages = app.pages.getPages(result.docId)
        assertEquals(listOf(600f to 800f, 600f to 500f, 300f to 400f, 800f to 600f), pages.map { it.width to it.height })
        assertEquals(listOf(0, 1, 2, 3), pages.map { it.pdfPageIndex })
        assertTrue(pages.all { it.template == PaperTemplate.BLANK && it.pdfAsset != null })
        assertTrue(app.files.assetFile(result.docId, pages[0].pdfAsset!!).isFile)
        assertEquals("Hello World Kerning Two Words", app.search.getPageText(pages[0].id, SearchKind.PDF))
        assertEquals(1f, progress.last())
        assertTrue(renamed.isFile)

        // Insert the same PDF after the first page.
        val inserted = DefaultPdfImporter(app).insertIntoDocument(result.docId, 1, Uri.fromFile(renamed))
        assertEquals(ImportResult.Success(result.docId, 4), inserted)
        val after = app.pages.getPages(result.docId)
        assertEquals(8, after.size)
        assertEquals(listOf(0, 0, 1, 2, 3, 1, 2, 3), after.map { it.pdfPageIndex })
        assertTrue(after[1].pdfAsset != after[0].pdfAsset)
    }

    @Test
    fun importFailuresAreTypedAndLeaveNothingBehind() = runBlocking {
        val app = testContainer()
        val locked = PdfFixtures.copy("locked.pdf", dir)
        val garbage = File(dir, "garbage.pdf").apply { writeText("not a pdf") }
        val importer = DefaultPdfImporter(app)
        assertEquals(ImportResult.Failed(ImportFailure.PASSWORD_PROTECTED), importer.importAsDocument(Uri.fromFile(locked), null))
        assertEquals(ImportResult.Failed(ImportFailure.UNREADABLE), importer.importAsDocument(Uri.fromFile(garbage), null))
        assertEquals(ImportResult.Failed(ImportFailure.IO), importer.importAsDocument(Uri.fromFile(File(dir, "missing.pdf")), null))
        assertEquals(0, documentCount(app))
        assertEquals(ImportResult.Failed(ImportFailure.IO), importer.insertIntoDocument("nope", 0, Uri.fromFile(garbage)))
    }

    @Test
    fun importCleansUpWhenAddingPagesFails() = runBlocking {
        val app = testContainer()
        val fake = object : PdfToolkit {
            // A page count that does not match the sizes is rejected before anything is created.
            override fun inspect(path: String) = PdfInfo(pageCount = 2, pages = listOf(PdfPageSize(100f, 100f)))
            override fun pageLinks(path: String, pageIndex: Int) = emptyList<PdfLinkEntry>()
            override fun textRows(path: String, pages: List<Int>) = pages.map { emptyList<PdfTextRow>() }
            override fun extractText(path: String, from: Int, to: Int) = List(to - from) { "" }
            override fun compose(planJson: String) = ""
        }
        val file = File(dir, "fake.pdf").apply { writeText("%PDF-") }
        assertEquals(ImportResult.Failed(ImportFailure.UNREADABLE), DefaultPdfImporter(app, fake).importAsDocument(Uri.fromFile(file), null))
        assertEquals(0, documentCount(app))
    }

    /** Runs everything on its own thread and cancels [job] as soon as [when] holds before a step. */
    private class CancelWhen(val condition: () -> Boolean) : CoroutineDispatcher() {
        lateinit var job: Job
        private val thread = Executors.newSingleThreadExecutor()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (::job.isInitialized && job.isActive && condition()) job.cancel()
            thread.execute(block)
        }
    }

    @Test
    fun anInsertThatIsCancelledDuringItsCommitKeepsThePdfOfItsPages() {
        val app = testContainer()
        val doc = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Physik") }
        val pdf = Uri.fromFile(PdfFixtures.copy("fixture.pdf", dir))
        val count = { app.db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM pages").use { it.moveToFirst(); it.getInt(0) } }
        // The editor is left at the moment its pages are in the database.
        val left = CancelWhen { count() > 1 }
        left.job = CoroutineScope(left).launch(start = CoroutineStart.LAZY) { DefaultPdfImporter(app).insertIntoDocument(doc.id, 1, pdf) }
        runBlocking { left.job.join() }
        assertTrue(left.job.isCancelled)
        val inserted = runBlocking { app.pages.getPages(doc.id) }.filter { it.pdfAsset != null }
        assertEquals(4, inserted.size)
        assertTrue(app.files.assetFile(doc.id, inserted[0].pdfAsset!!).isFile)
    }

    @Test
    fun cancelledImportLeavesNoDocumentAndNoTempFile() = runBlocking {
        val app = testContainer()
        val extracting = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val fake = object : PdfToolkit {
            override fun inspect(path: String) = PdfInfo(pageCount = 40, pages = List(40) { PdfPageSize(100f, 100f) })
            override fun pageLinks(path: String, pageIndex: Int) = emptyList<PdfLinkEntry>()
            override fun textRows(path: String, pages: List<Int>) = pages.map { emptyList<PdfTextRow>() }
            override fun extractText(path: String, from: Int, to: Int): List<String> {
                extracting.countDown()
                proceed.await(5, TimeUnit.SECONDS)
                return List(to - from) { "text" }
            }
            override fun compose(planJson: String) = ""
        }
        val file = File(dir, "slow.pdf").apply { writeText("%PDF-") }
        val job = CoroutineScope(Dispatchers.Default).launch {
            DefaultPdfImporter(app, fake).importAsDocument(Uri.fromFile(file), null)
        }
        assertTrue(extracting.await(5, TimeUnit.SECONDS))
        // The document exists while its text is being extracted; the user cancels now.
        assertEquals(1, documentCount(app))
        job.cancel()
        proceed.countDown()
        job.join()
        assertEquals(0, documentCount(app))
        assertEquals(0, File(app.context.cacheDir, "pdf-import").listFiles().orEmpty().size)
        assertTrue(file.isFile)
    }

    @Test
    fun privateAppFilesAreNotImported() = runBlocking {
        val app = testContainer()
        val inside = PdfFixtures.copy("fixture.pdf", File(app.context.filesDir, "secret").apply { mkdirs() })
        assertEquals(ImportResult.Failed(ImportFailure.IO), DefaultPdfImporter(app).importAsDocument(Uri.fromFile(inside), null))
        assertEquals(0, documentCount(app))
    }

    @Test
    fun exportWithoutDocumentOrPagesFailsWithMessage() = runBlocking {
        val app = testContainer()
        val exporter = DefaultDocumentExporter(app)
        assertTrue(exporter.export(ExportRequest("missing")) is ExportResult.Failed)
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "N", spec = PageSpec(100f, 100f, PaperTemplate.BLANK, -1))
        assertTrue(exporter.export(ExportRequest(doc.id, pageIds = emptyList())) is ExportResult.Failed)
    }

    private suspend fun documentCount(app: AppContainer): Int = app.library.observeDocuments().first().size

    @Test
    fun titles() {
        assertEquals("Skript", DefaultPdfImporter.documentTitle("Skript.PDF", "Other"))
        assertEquals("From PDF", DefaultPdfImporter.documentTitle(null, " From PDF "))
        assertEquals("PDF", DefaultPdfImporter.documentTitle(".pdf", null))
    }
}
