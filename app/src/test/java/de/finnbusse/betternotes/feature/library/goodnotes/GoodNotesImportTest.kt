package de.finnbusse.betternotes.feature.library.goodnotes

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.NativePdfToolkit
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.pdf.PdfToolkit
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class GoodNotesImportTest {
    private lateinit var app: AppContainer
    private lateinit var dir: File
    private val fixture: ByteArray by lazy { PdfFixtures.copy("fixture.pdf", dir).readBytes() }
    private val locked: ByteArray by lazy { PdfFixtures.copy("locked.pdf", dir).readBytes() }

    /** 2024-03-01 10:00:00 UTC, whole seconds so zip and file times keep it exactly. */
    private val march = 1_709_287_200_000L

    @Before
    fun setUp() {
        app = testContainer()
        dir = Files.createTempDirectory("goodnotes").toFile()
    }

    @After
    fun tearDown() {
        app.db.close()
        dir.deleteRecursively()
    }

    private fun zip(name: String = "export.zip", vararg entries: Pair<String, ByteArray>): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((path, bytes) in entries) {
                out.putNextEntry(ZipEntry(path).apply { time = march })
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun importer(toolkitPdf: DefaultPdfImporter = DefaultPdfImporter(app), free: () -> Long = { Long.MAX_VALUE }) =
        GoodNotesImporter(app, pdf = toolkitPdf, freeBytes = free)

    private fun run(source: ImportSource, importer: GoodNotesImporter = importer()): ImportSummary = runBlocking {
        val tally = ImportTally()
        importer.run(source, tally) {}
        tally.summary()
    }

    private fun documents(): List<DocumentEntity> = runBlocking { app.library.observeDocuments().first() }
    private fun folders(): List<FolderEntity> = runBlocking { app.library.getFolders() }

    private fun folderPath(doc: DocumentEntity): String {
        val byId = folders().associateBy { it.id }
        val names = ArrayList<String>()
        var cursor = doc.folderId
        while (cursor != null) {
            val folder = byId.getValue(cursor)
            names.add(0, folder.name)
            cursor = folder.parentId
        }
        return (names + doc.title).joinToString("/")
    }

    private fun exportZip(): File = zip(
        "export.zip",
        "Schule/Mathe/Analysis.pdf" to fixture,
        "Schule/Deutsch/Gedichte – Übung (1).pdf" to fixture,
        // The same path again (spelled differently, as some zip tools do): counted once.
        "Schule/./Mathe/Analysis.pdf" to fixture,
        "Privat/Analysis.pdf" to fixture,
        "Schule/Mathe/Kaputt.pdf" to "%PDF-1.4\nthis is not really a pdf".toByteArray(),
        "Privat/Gesperrt.pdf" to locked,
        "Privat/Tagebuch.goodnotes" to ByteArray(64) { 7 },
        "Privat/Notiz.pdf" to "just text".toByteArray(),
        "../../evil.pdf" to fixture,
        "__MACOSX/Schule/._Analysis.pdf" to ByteArray(10),
        "Schule/.DS_Store" to ByteArray(10),
    )

    @Test
    fun zipRecreatesFoldersAndReportsEveryFile() {
        // A folder the user already has with the same name at the same place is reused.
        val existing = runBlocking { app.library.createFolder("Schule") }
        val summary = run(ZipSource { exportZip().inputStream() })

        assertEquals(3, summary.imported)
        assertEquals(1, summary.skipped)
        assertEquals(
            mapOf(
                "Schule/Mathe/Kaputt.pdf" to GoodNotesFailure.DAMAGED,
                "Privat/Gesperrt.pdf" to GoodNotesFailure.PASSWORD_PROTECTED,
                "Privat/Tagebuch.goodnotes" to GoodNotesFailure.GOODNOTES_FORMAT,
                "Privat/Notiz.pdf" to GoodNotesFailure.NOT_A_PDF,
                "evil.pdf" to GoodNotesFailure.UNSAFE_NAME,
            ),
            summary.failed.associate { it.path to it.reason },
        )
        val docs = documents()
        assertEquals(
            setOf("Schule/Mathe/Analysis", "Schule/Deutsch/Gedichte – Übung (1)", "Privat/Analysis"),
            docs.map(::folderPath).toSet(),
        )
        assertTrue(docs.all { it.type == DocumentType.PDF && it.pageCount == 4 })
        assertTrue(docs.all { it.modifiedAt == march && it.createdAt == march })
        val all = folders()
        assertEquals(listOf("Deutsch", "Mathe", "Privat", "Schule"), all.map { it.name }.sorted())
        assertEquals(existing.id, all.single { it.name == "Schule" }.id)
        // Nothing is left in the staging directory, nothing escaped the archive.
        assertEquals(0, File(app.context.cacheDir, "goodnotes-import").listFiles().orEmpty().size)
        assertFalse(File(dir.parentFile, "evil.pdf").exists())

        // A second run imports nothing and does not duplicate folders.
        val again = run(ZipSource { exportZip().inputStream() })
        assertEquals(0, again.imported)
        assertEquals(4, again.skipped)
        assertEquals(5, again.failed.size)
        assertEquals(3, documents().size)
        assertEquals(4, folders().size)
    }

    @Test
    fun folderTreeKeepsNamesAndFileTimes() {
        val root = File(dir, "GoodNotes").apply { mkdirs() }
        fun put(path: String, bytes: ByteArray) = File(root, path).apply {
            parentFile!!.mkdirs()
            writeBytes(bytes)
            setLastModified(march)
        }
        put("Uni/Semester 1/Lineare Algebra.pdf", fixture)
        put("Uni/Semester 1/Notizen & Skizzen #2 (final).PDF", fixture)
        put("Ohne Ordner.pdf", fixture)
        put("Uni/Leer/Kaputt.pdf", "%PDF-".toByteArray())
        put("Uni/.hidden.pdf", fixture)

        val summary = run(FileTreeSource(root))
        assertEquals(3, summary.imported)
        assertEquals(listOf(FailedFile("Uni/Leer/Kaputt.pdf", GoodNotesFailure.DAMAGED)), summary.failed)
        assertEquals(
            setOf("Uni/Semester 1/Lineare Algebra", "Uni/Semester 1/Notizen & Skizzen #2 (final)", "Ohne Ordner"),
            documents().map(::folderPath).toSet(),
        )
        assertTrue(documents().all { it.modifiedAt == march })
        // The folder made only for the damaged file is removed again.
        assertEquals(setOf("Uni", "Semester 1"), folders().map { it.name }.toSet())

        assertEquals(ImportSummary(imported = 0, skipped = 3, failed = summary.failed), run(FileTreeSource(root)))
    }

    @Test
    fun changedFileIsImportedAgain() {
        val root = File(dir, "tree").apply { mkdirs() }
        File(root, "Heft.pdf").writeBytes(fixture)
        assertEquals(1, run(FileTreeSource(root)).imported)
        File(root, "Heft.pdf").appendBytes("\n% more\n".toByteArray())
        assertEquals(1, run(FileTreeSource(root)).imported)
        assertEquals(2, documents().size)
    }

    @Test
    fun outOfSpaceFailsEachFileAndCreatesNothing() {
        val summary = run(ZipSource { zip("a.zip", "A/1.pdf" to fixture, "A/2.pdf" to fixture).inputStream() }, importer(free = { 10L shl 20 }))
        assertEquals(0, summary.imported)
        assertEquals(listOf(GoodNotesFailure.OUT_OF_SPACE, GoodNotesFailure.OUT_OF_SPACE), summary.failed.map { it.reason })
        assertTrue(documents().isEmpty())
        assertTrue(folders().isEmpty())
    }

    @Test
    fun spaceRunningOutMidwayStopsOnlyTheFilesThatDoNotFit() {
        var checks = 0
        // Plenty of room for the first file's checks, then the disk is full.
        val free = { if (checks++ < 2) Long.MAX_VALUE else 0L }
        val summary = run(ZipSource { zip("b.zip", "1.pdf" to fixture, "2.pdf" to fixture).inputStream() }, importer(free = free))
        assertEquals(1, summary.imported)
        assertEquals(listOf(FailedFile("2.pdf", GoodNotesFailure.OUT_OF_SPACE)), summary.failed)
    }

    @Test
    fun notAZipIsReportedAsUnreadable() {
        val file = File(dir, "x.zip").apply { writeText("hello") }
        val error = runCatching { run(ZipSource { file.inputStream() }) }.exceptionOrNull()
        assertTrue(error is SourceException && error.reason == SourceProblem.UNREADABLE)
    }

    @Test
    fun cancelKeepsFinishedDocumentsAndResumeCompletesTheRest() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var texts = 0
        val slow = object : PdfToolkit by NativePdfToolkit {
            override fun extractText(path: String, from: Int, to: Int): List<String> {
                // The second document hangs while its text is extracted: the user cancels then.
                if (texts++ == 1) {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                return NativePdfToolkit.extractText(path, from, to)
            }
        }
        val export = zip("c.zip", "K/1.pdf" to fixture, "K/2.pdf" to fixture, "K/3.pdf" to fixture)
        val controller = GoodNotesImport(app, GoodNotesImporter(app, pdf = DefaultPdfImporter(app, slow)))
        controller.start(ZipSource { export.inputStream() })
        assertTrue(entered.await(20, TimeUnit.SECONDS))
        assertTrue(controller.state.value is GoodNotesImportState.Running)
        controller.cancel()
        release.countDown()
        runBlocking { withTimeout(20_000) { controller.join() } }

        val finished = controller.state.value as GoodNotesImportState.Finished
        assertTrue(finished.cancelled)
        assertEquals(1, finished.summary.imported)
        assertEquals(listOf("1"), documents().map { it.title })
        assertTrue(ImportLedger(File(app.context.filesDir, GoodNotesImporter.LEDGER_FILE)).pending.isEmpty())

        controller.dismiss()
        assertEquals(GoodNotesImportState.Idle, controller.state.value)
        controller.start(ZipSource { export.inputStream() })
        runBlocking { withTimeout(20_000) { controller.join() } }
        val resumed = (controller.state.value as GoodNotesImportState.Finished).summary
        assertEquals(ImportSummary(imported = 2, skipped = 1), resumed)
        assertEquals(listOf("1", "2", "3"), documents().map { it.title }.sorted())
        assertEquals(1, folders().size)
    }

    @Test
    fun documentsOfAKilledRunAreRemovedOnTheNextStart() = runBlocking {
        val half = app.library.createDocument(DocumentType.PDF, "Halb")
        val kept = app.library.createDocument(DocumentType.NOTEBOOK, "Eigenes")
        val ledger = ImportLedger(File(app.context.filesDir, GoodNotesImporter.LEDGER_FILE))
        ledger.addPending(half.id)
        // Opened by the user since: never deleted, whatever the ledger says.
        val opened = app.library.createDocument(DocumentType.PDF, "Geöffnet")
        app.library.markOpened(opened.id)
        ledger.addPending(opened.id)

        importer().recoverInterrupted()
        assertNull(app.library.getDocument(half.id))
        assertEquals(opened.id, app.library.getDocument(opened.id)?.id)
        assertEquals(kept.id, app.library.getDocument(kept.id)?.id)
        assertTrue(ImportLedger(File(app.context.filesDir, GoodNotesImporter.LEDGER_FILE)).pending.isEmpty())
    }

    @Test
    fun aCompleteNotebookIsNeverDeletedAsUnfinished() = runBlocking {
        val export = zip("export.zip", "Mathe/Analysis.pdf" to fixture)
        assertEquals(1, run(ZipSource { export.inputStream() }).imported)
        val doc = documents().single()
        val page = app.pages.getPages(doc.id).first()
        app.search.clearPage(page.id)
        // What a power cut leaves: the notebook, but the list from before its last line.
        val file = File(app.context.filesDir, GoodNotesImporter.LEDGER_FILE)
        file.writeText(file.readText().let { text ->
            val key = Regex("\"(Mathe/Analysis.pdf[^\"]*)\"").find(text)!!.groupValues[1]
            """{"pending":["${doc.id}"],"keys":{"${doc.id}":"$key"}}"""
        })
        importer().recoverInterrupted()
        assertEquals(doc.id, documents().single().id)
        assertEquals("Hello World Kerning Two Words", app.search.getPageText(page.id, SearchKind.PDF))
        assertTrue(ImportLedger(file).pending.isEmpty())
        // And it counts as imported.
        assertEquals(ImportSummary(imported = 0, skipped = 1), run(ZipSource { export.inputStream() }))

        // Without its PDF it is not complete.
        app.files.assetFile(doc.id, page.pdfAsset!!).delete()
        file.writeText("""{"pending":["${doc.id}"]}""")
        importer().recoverInterrupted()
        assertTrue(documents().isEmpty())
    }

    @Test
    fun entryNamesAreCheckedAndClassified() {
        assertEquals(listOf("a", "b.pdf"), SourceNames.segments("a/./b.pdf"))
        assertEquals(listOf("Ordner", "Heft.pdf"), SourceNames.segments("Ordner\\Heft.pdf"))
        assertNull(SourceNames.segments("../x.pdf"))
        assertNull(SourceNames.segments("a/../../x.pdf"))
        assertNull(SourceNames.segments("/etc/passwd"))
        assertNull(SourceNames.segments("C:/Windows/x.pdf"))
        assertNull(SourceNames.segments("a/b\u0000.pdf"))
        assertTrue(SourceNames.ignored(listOf("__MACOSX", "x.pdf")))
        assertTrue(SourceNames.ignored(listOf("a", ".DS_Store")))
        assertEquals(EntryKind.PDF, SourceNames.kind("X.PDF"))
        assertEquals(EntryKind.GOODNOTES, SourceNames.kind("Heft.goodnotes"))
        assertEquals(EntryKind.OTHER, SourceNames.kind("Archiv.zip"))
        assertEquals("Mathe", SourceNames.title("Mathe.pdf"))
        assertEquals("PDF", SourceNames.title(".pdf"))
        assertTrue(GoodNotesImporter.hasPdfSignature("\n\n%PDF-1.7".toByteArray(), 10))
        assertFalse(GoodNotesImporter.hasPdfSignature("%PD".toByteArray(), 3))
    }

    @Test
    fun nestedZipsAreNotOpened() {
        val inner = File(dir, "inner.zip").also { ZipOutputStream(it.outputStream()).use { z -> z.putNextEntry(ZipEntry("x.pdf")); z.write(fixture) } }
        val summary = run(ZipSource { zip("outer.zip", "inner.zip" to inner.readBytes()).inputStream() })
        assertEquals(listOf(FailedFile("inner.zip", GoodNotesFailure.NOT_A_PDF)), summary.failed)
        assertTrue(documents().isEmpty())
    }

    @Test
    fun tooManyEntriesAreRefused() {
        val file = File(dir, "many.zip")
        ZipOutputStream(file.outputStream()).use { out ->
            repeat(SourceNames.MAX_ENTRIES + 1) {
                out.putNextEntry(ZipEntry("d$it/"))
                out.closeEntry()
            }
        }
        val error = runCatching { run(ZipSource { file.inputStream() }) }.exceptionOrNull()
        assertTrue(error is SourceException && error.reason == SourceProblem.TOO_MANY_ENTRIES)
    }
}
