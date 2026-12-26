package de.finnbusse.betternotes.feature.library.importing

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.library.LibraryViewModel
import de.finnbusse.betternotes.feature.library.PdfImportState
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImport
import de.finnbusse.betternotes.feature.library.goodnotes.GoodNotesImportState
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.testing.endAll
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/** The one import button: whatever is picked ends up where it belongs. */
@RunWith(AndroidJUnit4::class)
class ImportFilesTest {
    private lateinit var app: AppContainer
    private val models = ArrayList<LibraryViewModel>()
    private lateinit var dir: File

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = testContainer()
        dir = Files.createTempDirectory("picked").toFile()
    }

    @After
    fun tearDown() {
        endAll(models)
        Dispatchers.resetMain()
        app.db.close()
        dir.deleteRecursively()
    }

    private fun pdf(name: String): File = File(dir, name).also {
        it.parentFile!!.mkdirs()
        PdfFixtures.copy("fixture.pdf", dir).copyTo(it, overwrite = true)
    }

    private fun picture(name: String, width: Int, height: Int): File = File(dir, name).also { file ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 30, 30)) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }

    private fun zip(name: String, vararg entries: Pair<String, ByteArray>): File = File(dir, name).also { file ->
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { (entry, bytes) ->
                out.putNextEntry(ZipEntry(entry))
                out.write(bytes)
            }
        }
    }

    private sealed interface Outcome {
        data class Opened(val docId: String) : Outcome
        data object Background : Outcome
        data class Backup(val uri: Uri) : Outcome
        data class Refused(val state: PdfImportState) : Outcome
    }

    private fun import(vararg files: File, folderId: String? = null): Outcome = runBlocking {
        val vm = LibraryViewModel(app).also(models::add)
        val outcome = CompletableDeferred<Outcome>()
        vm.importFiles(
            files.map(Uri::fromFile),
            folderId,
            onImported = { outcome.complete(Outcome.Opened(it)) },
            onBackground = { outcome.complete(Outcome.Background) },
            onBackup = { outcome.complete(Outcome.Backup(it)) },
        )
        withTimeout(20_000) {
            while (!outcome.isCompleted) {
                val state = vm.pdfImport.value
                if (state is PdfImportState.Failed || state is PdfImportState.Unsupported) outcome.complete(Outcome.Refused(state))
                delay(10)
            }
            outcome.await()
        }
    }

    private fun documents(): List<DocumentEntity> = runBlocking { app.library.observeDocuments().first() }

    private fun finishBackground(): GoodNotesImportState.Finished = runBlocking {
        withTimeout(30_000) { GoodNotesImport.of(app).state.first { it is GoodNotesImportState.Finished } as GoodNotesImportState.Finished }
    }

    @Test
    fun onePdfOpensAsANewDocumentInTheFolder() {
        val folder = runBlocking { app.library.createFolder("Mathe") }
        val opened = import(pdf("Arbeitsblatt"), folderId = folder.id) as Outcome.Opened
        val doc = documents().single()
        assertEquals(opened.docId, doc.id)
        assertEquals(DocumentType.PDF, doc.type)
        assertEquals(folder.id, doc.folderId)
        assertEquals(4, doc.pageCount)
    }

    @Test
    fun picturesBecomeOneDocumentWithAPageEach() {
        val opened = import(picture("Tafelbild.jpg", 800, 400), picture("Skizze.jpg", 300, 600)) as Outcome.Opened
        val doc = documents().single()
        assertEquals("Tafelbild", doc.title)
        assertEquals(DocumentType.PDF, doc.type)
        val pages = runBlocking { app.pages.getPages(opened.docId) }
        assertEquals(2, pages.size)
        // The long side is that of A4; the shape is that of the picture.
        assertTrue("${pages[0].width} x ${pages[0].height}", abs(pages[0].width - 842f) < 1f && abs(pages[0].height - 421f) < 1f)
        assertTrue("${pages[1].width} x ${pages[1].height}", abs(pages[1].height - 842f) < 1f && abs(pages[1].width - 421f) < 1f)
        assertTrue("nothing left behind", app.context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("import-") })
    }

    @Test
    fun aMixOfFilesArrivesInTheFolderAndNamesWhatDidNot() {
        val folder = runBlocking { app.library.createFolder("Bio") }
        val text = File(dir, "Notiz.txt").apply { writeText("just text") }
        assertEquals(
            Outcome.Background,
            import(pdf("a/Zelle.pdf"), pdf("b/Zelle.pdf"), picture("Blatt.jpg", 400, 300), picture("Wurzel.jpg", 400, 300), text, folderId = folder.id),
        )
        val summary = finishBackground().summary
        assertEquals(3, summary.imported)
        assertEquals(listOf("Notiz.txt"), summary.failed.map { it.path.substringAfterLast('/') })
        val docs = documents()
        assertTrue(docs.all { it.folderId == folder.id })
        assertEquals(setOf("Zelle", "Zelle (2)", "Blatt"), docs.mapTo(HashSet()) { it.title })
        assertEquals(2, docs.single { it.title == "Blatt" }.pageCount)
    }

    @Test
    fun pickedAgainMeansWantedAgain() {
        val files = arrayOf(pdf("Eins.pdf"), pdf("Zwei.pdf"))
        import(*files)
        assertEquals(2, finishBackground().summary.imported)
        GoodNotesImport.of(app).dismiss()
        import(*files)
        assertEquals(2, finishBackground().summary.imported)
        assertEquals(4, documents().size)
    }

    @Test
    fun anArchiveBringsItsFolders() {
        val bytes = pdf("x.pdf").readBytes()
        assertEquals(Outcome.Background, import(zip("export.zip", "Schule/Mathe/Analysis.pdf" to bytes)))
        assertEquals(1, finishBackground().summary.imported)
        assertEquals("Analysis", documents().single().title)
        assertEquals(setOf("Schule", "Mathe"), runBlocking { app.library.getFolders() }.mapTo(HashSet()) { it.name })
    }

    @Test
    fun aBackupIsHandedOnAndChangesNothingByItself() {
        runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Bleibt") }
        val backup = zip("sicherung.zip", "manifest.json" to """{"app":"BetterNotes","format":1}""".toByteArray())
        assertEquals(Outcome.Backup(Uri.fromFile(backup)), import(backup))
        assertEquals(listOf("Bleibt"), documents().map { it.title })
    }

    @Test
    fun whatCannotBeReadSaysSo() {
        val word = zip("Referat.docx", "[Content_Types].xml" to ByteArray(3))
        assertEquals(Outcome.Refused(PdfImportState.Unsupported(goodNotes = false)), import(word))
        val goodNotes = File(dir, "Heft.goodnotes").apply { writeBytes(ByteArray(64) { 7 }) }
        assertEquals(Outcome.Refused(PdfImportState.Unsupported(goodNotes = true)), import(goodNotes))
        assertTrue(import(File(dir, "gone.pdf")) is Outcome.Refused)
        assertTrue(documents().isEmpty())
    }
}
