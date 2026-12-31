package de.finnbusse.betternotes.feature.pdf

import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

/** The PDFs a user keeps as paper: how they come, stay and go, and what a page on one of them is. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(shadows = [WritingPdfDocument::class])
class PaperCollectionTest {
    private val app: AppContainer = testContainer()
    private val papers get() = app.ownPapers
    private val dir: File = Files.createTempDirectory("bn-papers").toFile()

    @After
    fun tearDown() {
        app.db.close()
        dir.deleteRecursively()
    }

    /** The collection as the next start of the app finds it. */
    private suspend fun next(count: Int): OwnPapers = PaperCollection(app).also { next -> withTimeout(20_000) { next.papers.first { it.size == count } } }

    private fun pdf(fixture: String, name: String): Uri {
        val file = PdfFixtures.copy(fixture, dir)
        return Uri.fromFile(File(dir, name).also { file.renameTo(it) })
    }

    private suspend fun letter(): OwnPaper = (papers.add(pdf("fixture.pdf", "Briefpapier.PDF")) as PaperResult.Added).paper

    /** The larger one of the two, with pictures in it. */
    private suspend fun raster(): OwnPaper = (papers.add(pdf("worksheet.pdf", "Raster.pdf")) as PaperResult.Added).paper

    private fun files(): Set<String> = app.files.papersDir.walk().filter { it.isFile }.map { it.name }.toSet()

    @Test
    fun aPdfIsKeptOnceWithItsNameAndItsPages() = runBlocking {
        val progress = ArrayList<Float>()
        val added = papers.add(pdf("fixture.pdf", "Briefpapier.PDF")) { progress += it } as PaperResult.Added
        assertTrue(added.isNew)
        assertEquals("Briefpapier", added.paper.name)
        assertEquals(listOf(600f to 800f, 600f to 500f, 300f to 400f, 800f to 600f), added.paper.sheets.map { it.width to it.height })
        assertEquals(added.paper.sheets[0], added.paper.sheet)
        assertEquals(1f, progress.last())
        assertEquals(progress.sorted(), progress)
        assertTrue(papers.has(added.paper.id))
        assertEquals(added.paper.id, OwnPaper.of(OwnPaper.asset(added.paper.id)))

        // The same file under another name is the same paper; another one stands behind it.
        assertEquals(PaperResult.Added(added.paper, isNew = false), papers.add(pdf("fixture.pdf", "Kopie.pdf")))
        val other = raster()
        assertEquals(listOf(added.paper, other), papers.papers.value)
        assertEquals(papers.papers.value, next(2).papers.value)
        assertEquals("nothing is left in the cache", emptyList<String>(), File(app.context.cacheDir, "pdf-import").list().orEmpty().toList())
    }

    @Test
    fun whatIsNoPaperIsRefusedAndLeavesNothing() = runBlocking {
        val garbage = Uri.fromFile(File(dir, "garbage.pdf").apply { writeText("not a pdf") })
        assertEquals(PaperResult.Failed(ImportFailure.PASSWORD_PROTECTED), papers.add(pdf("locked.pdf", "locked.pdf")))
        assertEquals(PaperResult.Failed(ImportFailure.UNREADABLE), papers.add(garbage))
        assertEquals(PaperResult.Failed(ImportFailure.IO), papers.add(Uri.fromFile(File(dir, "missing.pdf"))))
        // Something is where the folder of the collection belongs.
        app.files.stickersDir.resolve("papers").writeText("")
        assertEquals(PaperResult.Failed(ImportFailure.IO), papers.add(pdf("fixture.pdf", "a.pdf")))
        assertEquals(emptyList<OwnPaper>(), papers.papers.value)
        assertEquals(emptyList<String>(), File(app.context.cacheDir, "pdf-import").list().orEmpty().toList())
    }

    @Test
    fun nameAndPageStayAndWithoutTheNoteThePaperDoes() = runBlocking {
        val id = letter().id
        papers.choose(id, 2)
        papers.rename(id, "  Kanzlei ")
        papers.rename(id, " ")
        papers.choose(id, 9)
        val paper = papers.papers.value.single()
        assertEquals("Kanzlei" to 2, paper.name to paper.chosen)
        assertEquals(OwnSheet(id, 2, 300f, 400f), paper.sheet)
        assertEquals(paper, next(1).papers.value.single())

        app.files.paperNote(id).run { writeText(readText().replace("Kanzlei", "Kanzlai")) }
        val found = next(1).papers.value.single()
        assertEquals(app.context.getString(R.string.pdf_own_paper) to 0, found.name to found.chosen)
        assertEquals(paper.sheets, found.sheets)
    }

    @Test
    fun aPaperGoesWithTheStandardAndComesBackWithIt() = runBlocking {
        val paper = letter()
        val standard = paper.sheets[1]
        app.settings.update { it.withDefaultPaper(it.paper.spec(PaperPattern.SQUARED)).withDefaultPaper(standard.spec()) }
        // What is stored reaches everybody else a moment later: until then the standard is still the one of a new app.
        app.settings.settings.first { it.paper.own == standard }
        val removed = papers.remove(paper.id)!!
        assertEquals(RemovedPaper(paper, standard), removed)
        assertNull(papers.remove(paper.id))
        assertFalse(papers.has(paper.id))
        assertEquals(emptyList<OwnPaper>(), papers.papers.value)
        app.settings.settings.first { it.paper.own == null }.let { assertEquals(PaperPattern.SQUARED, it.paper.pattern) }
        assertEquals("no backup takes it along", emptyList<String>(), entries(backup()).filter { "papers" in it })

        papers.putBack(removed)
        assertEquals(listOf(paper), papers.papers.value)
        assertTrue(papers.has(paper.id))
        app.settings.settings.first { it.paper.own == standard }

        papers.forget(papers.remove(paper.id)!!)
        assertEquals(emptySet<String>(), files())
        papers.putBack(removed)
        assertEquals("what is forgotten does not come back", emptyList<OwnPaper>(), papers.papers.value)
    }

    @Test
    fun theNextStartClearsUpWhatWasTakenOut() = runBlocking {
        val paper = letter()
        val other = raster()
        papers.remove(paper.id)
        // A removal that ended between its two files.
        app.files.paperNote("ab12").writeText("{}")
        assertEquals(listOf(other), next(1).papers.value)
        assertEquals(setOf("${other.id}.pdf", "${other.id}.json"), files())
    }

    @Test
    fun aPictureIsThatOfThePage() = runBlocking {
        val sheet = letter().sheets[1]
        val asked = ArrayList<Any>()
        val pages = object : PdfPageSource by app.pdfSource {
            override suspend fun render(docId: String, asset: String, pageIndex: Int, region: RectF, dst: Bitmap): Boolean {
                asked.add(listOf(asset, pageIndex, region, dst.width to dst.height))
                return pageIndex == 1
            }
        }
        val collection = PaperCollection(app, pages = pages)
        assertEquals(300 to 250, collection.picture(sheet, 300)!!.run { width to height })
        assertEquals(listOf<Any>(listOf(OwnPaper.asset(sheet.paper), 1, RectF(0f, 0f, 600f, 500f), 300 to 250)), asked)
        assertNull(collection.picture(sheet.copy(page = 7), 300))
        assertNull(collection.picture(sheet, 0))
    }

    // ---------------------------------------------------------------- pages on it

    @Test
    fun itsPrintIsNeitherFoundNorAContentsNorSomethingWritten() = runBlocking {
        val sheet = letter().sheets[0]
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft", spec = sheet.spec())
        val first = app.pages.getFirstPage(doc.id)!!
        assertEquals(sheet.spec(), first.paper())
        assertFalse(DefaultPdfImporter(app).completeImport(doc.id))
        assertNull(app.search.getPageText(first.id, SearchKind.PDF))
        val outline = mapOf(first.pdfAsset!! to listOf(PdfOutlineItem("Kopf", 0, 0)))
        assertEquals(emptyList<TocEntry>(), tableOfContents(outline, listOf(first)))
        assertEquals("the page nobody wrote on is the one to go on with", first.id, QuickCreate.freshPage(app, doc.id))

        val second = app.pages.addPage(doc.id)
        assertEquals(sheet.spec(), second.paper())
        app.pages.deletePages(doc.id, listOf(second.id))
        app.trash.refresh()
        assertEquals("an empty page is not worth keeping", emptyList<String>(), app.trash.items.value.mapNotNull { it.page?.id })
    }

    @Test
    fun manyPagesOnItAreExportedSharpAndWithOneCopy() = runBlocking {
        val sheet = raster().sheets[0]
        suspend fun export(pages: Int): File {
            val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft $pages", spec = sheet.spec())
            repeat(pages - 1) { app.pages.addPage(doc.id) }
            val done = DefaultDocumentExporter(app).export(ExportRequest(doc.id, null, ExportFormat.PDF, includePaper = false)) {}
            return (done as ExportResult.Success).file.copyTo(File(dir, "$pages.pdf"))
        }
        val (one, many) = export(1) to export(12)
        val print = NativePdfToolkit.extractText(app.files.paperFile(sheet.paper).path, 0, 1).single()
        assertTrue(print.isNotBlank())
        assertEquals("what is printed stays text", List(12) { print }, NativePdfToolkit.extractText(many.path, 0, 12))
        assertTrue("one page ${one.length()}, twelve ${many.length()} bytes", many.length() < 2 * one.length())
    }

    // ---------------------------------------------------------------- backup

    private suspend fun backup(): ByteArray = ByteArrayOutputStream().also { BackupManager(app).exportTo(it) }.toByteArray()

    private fun entries(zip: ByteArray): List<String> = ZipInputStream(ByteArrayInputStream(zip)).use { input ->
        generateSequence { input.nextEntry?.name }.toList()
    }

    /** Versions before 1.5 restore and back up again whatever is below `files/stickers`, and leave other folders away. */
    @Test
    fun aBackupBringsTheCollectionBackAlsoThroughAnEarlierVersion() = runBlocking {
        val paper = letter()
        papers.choose(paper.id, 1)
        app.library.createDocument(DocumentType.NOTEBOOK, "Heft", spec = paper.sheets[1].spec())
        val kept = papers.papers.value
        val bytes = app.files.paperFile(paper.id).readBytes()
        val zip = backup()
        assertEquals(
            setOf("files/stickers/papers/${paper.id}.pdf", "files/stickers/papers/${paper.id}.json"),
            entries(zip).filter { "papers" in it }.toSet(),
        )

        papers.forget(papers.remove(paper.id)!!)
        val other = raster()
        assertTrue(BackupManager(app).restoreFrom(ByteArrayInputStream(zip)) is RestoreResult.Success)
        assertEquals("the list is that of the backup at once", kept, papers.papers.value)
        assertArrayEquals(bytes, app.files.paperFile(paper.id).readBytes())
        assertFalse(papers.has(other.id))
    }

    @Test
    fun everyChangeOfTheCollectionIsWorthABackup() = runBlocking {
        fun now() = app.autoBackup.fingerprint()
        val empty = now()
        val paper = letter()
        val added = now()
        assertNotEquals(empty, added)
        app.files.paperNote(paper.id).setLastModified(1_000)
        app.files.paperFile(paper.id).setLastModified(1_000)
        val old = now()
        papers.rename(paper.id, "Kanzlei")
        assertNotEquals(old, now())
        papers.remove(paper.id)
        assertEquals(empty, now())
    }

    @Test
    fun aFullStorageShowsWhatIsReallyWrittenDown() = runBlocking {
        val paper = letter()
        // A folder of that name: the note cannot take its place.
        app.files.paperNote(paper.id).run { delete(); mkdirs(); resolve("x").writeText("") }
        papers.rename(paper.id, "Kanzlei")
        assertEquals(paper, papers.papers.value.single())
    }
}
