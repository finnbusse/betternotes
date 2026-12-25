package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.pdf.DefaultPdfImporter
import de.finnbusse.betternotes.feature.pdf.ImportResult
import de.finnbusse.betternotes.feature.pdf.PdfInfo
import de.finnbusse.betternotes.feature.pdf.PdfLinkEntry
import de.finnbusse.betternotes.feature.pdf.PdfPageSize
import de.finnbusse.betternotes.feature.pdf.PdfTextRow
import de.finnbusse.betternotes.feature.pdf.PdfToolkit
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.RestoreGaps
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Stories in which the server's copy was the last one left and used to go: long gaps, wrong
 * clocks, full servers, two tablets in one folder (docs/DATA-SAFETY.md, "Server backup").
 */
@RunWith(AndroidJUnit4::class)
class ServerBackupLossTest : ServerBackupTestBase() {
    private fun archives(docId: String) = server.list("$root/docs").filter { it.startsWith(docId) && it.endsWith(".zip") }

    /** How many archives on the server hold exactly these [bytes] as the first page of [docId]. */
    private fun holding(docId: String, bytes: ByteArray): Int = archives(docId).count { bytes.contentEquals(inArchive(it, pageEntry(docId))) }

    private fun damage(docId: String) {
        app.files.previousPageFile(docId, page(docId)).delete()
        val file = pageFile(docId)
        val bytes = file.readBytes()
        bytes[bytes.size * 3 / 4] = (bytes[bytes.size * 3 / 4].toInt() xor 0x10).toByte()
        file.writeBytes(bytes)
        assertEquals(NativeEngine.FILE_DAMAGED, NativeEngine.pageFileCheck(file.path, true))
    }

    /** A sync whose connection breaks right before the index is written. */
    private fun syncCutShortBeforeTheIndex() {
        server.onRequest = { if (it == "PUT $root/index.json.part") server.failAfter = 0 }
        assertTrue(sync() is SyncOutcome.Failed)
        server.onRequest = null
        server.failAfter = null
    }

    // ------------------------------------------------------------- which one is current

    @Test
    fun tidyingUpOnAnOlderCopyNeverMakesItTheCurrentOne() {
        val old = device
        val id = notebook("Analysis")
        sync()
        switchToRestoredDevice("new")
        repeat(3) { write(id) }
        sync()
        val newest = pageFile(id).readBytes()

        device = old
        takeOverAndSync()
        val current = entry(id).archive
        assertArrayEquals(newest, inArchive(current, pageEntry(id)))
        val changes: List<suspend () -> Unit> = listOf(
            { app.library.setFavorite(id, true) },
            { app.library.moveDocuments(listOf(id), app.library.createFolder("Mathe").id) },
            { app.library.setDocumentTags(id, listOf(app.library.createTag("Klausur", 1).id)) },
            { app.search.setPageText(id, page(id), SearchKind.HANDWRITING, "Ableitung") },
        )
        for ((i, change) in changes.withIndex()) {
            runBlocking { change() }
            assertEquals(SyncOutcome.Done, sync())
            assertEquals("change $i: nobody wrote here", current, entry(id).archive)
        }
        pass(days = 31)
        repeat(2) { sync() }
        assertTrue(holding(id, newest) > 0)
        // Writing on is something else: then this is the newest state.
        write(id)
        sync()
        assertArrayEquals(pageFile(id).readBytes(), inArchive(entry(id).archive, pageEntry(id)))
        assertTrue(holding(id, newest) > 0)
    }

    // ----------------------------------------------------------------- text of a PDF

    /** A PDF of 20 pages with a word on each; [onText] runs before the text of a batch is read. */
    private class Book(val onText: (from: Int) -> Unit) : PdfToolkit {
        override fun inspect(path: String) = PdfInfo(pageCount = 20, pages = List(20) { PdfPageSize(300f, 400f) })
        override fun pageLinks(path: String, pageIndex: Int) = emptyList<PdfLinkEntry>()
        override fun textRows(path: String, pages: List<Int>) = pages.map { emptyList<PdfTextRow>() }
        override fun compose(planJson: String) = ""
        override fun extractText(path: String, from: Int, to: Int): List<String> {
            onText(from)
            return (from until to).map { "Mitochondrium Seite$it" }
        }
    }

    private fun importBook(onText: (from: Int) -> Unit): String {
        val pdf = File(context.cacheDir, "Biobuch.pdf").apply { writeText("%PDF-") }
        return runBlocking { (DefaultPdfImporter(app, Book(onText)).importStagedFile(pdf, "Biobuch", null) as ImportResult.Success).docId }
    }

    private fun hits(word: String) = runBlocking { app.search.search(word) }.size

    @Test
    fun aBookThatWasBackedUpBeforeItsTextWasReadCanStillBeSearchedAfterARestore() {
        val other = notebook("Analysis")
        val during = ArrayList<SyncOutcome>()
        // The tablet is put away while the import still runs, once before each half of the text.
        val book = importBook { during += sync() }
        assertEquals(listOf<SyncOutcome>(SyncOutcome.Done, SyncOutcome.Done), during)
        assertEquals(20, hits("Mitochondrium"))
        assertTrue("the next time the app leaves the screen there is something to do", libraryChanged())

        server.log.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(1, puts("$root/docs/$book"))
        assertEquals(0, puts("$root/docs/$other"))

        // Only once: neither the next sync nor what is recognised on its pages brings it up again.
        runBlocking {
            for (page in app.pages.getPages(book)) {
                app.search.setPageContent(PageIndexStateEntity(page.id, book, page.modifiedAt, "de-DE"), "getippt", "Zelle", null)
            }
        }
        server.log.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(0, puts("$root/docs/"))

        // Text of the PDF counts by itself, also when nothing else of the notebook has changed.
        runBlocking { app.search.setPageText(book, page(book, 7), SearchKind.PDF, "Mitochondrium Ribosom") }
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(1, puts("$root/docs/$book"))

        switchToRestoredDevice("evening")
        assertEquals(1, hits("Ribosom"))
        assertEquals(20, hits("Mitochondrium"))
        assertEquals(1, hits("Seite19"))
        server.log.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals("what was restored is what the server has", 0, puts("$root/docs/"))
    }

    // --------------------------------------------------------------- missing notebooks

    @Test
    fun aLostDatabaseIsAskedAboutAlsoWhenAnotherDeviceHasMoreNotebooks() {
        val a = device
        val mine = (1..5).map { notebook("A $it") }
        sync()
        device = newDevice("b")
        repeat(8) { notebook("B $it") }
        takeOverAndSync()
        device = a
        takeOverAndSync()
        assertEquals(13, index().liveDocuments.size)

        device.loseLibrary()
        assertEquals(SyncOutcome.Failed(ServerProblem.EMPTY_LIBRARY), sync())
        notebook("Neu")
        repeat(2) { assertEquals(SyncOutcome.Done, sync()) }
        assertEquals(5, backup.status.value.missing)
        assertTrue(mine.none { entry(it).deleted })
        switchToRestoredDevice("c")
        assertTrue(mine.all { id -> runBlocking { app.library.getDocument(id) } != null })
    }

    /** Only the database is lost: the notebooks are back before the server is asked anything. */
    @Test
    fun aLibraryThatCanBeRebuiltIsNotMissedOnTheServer() {
        val ids = (1..4).map { notebook("Heft $it") }
        sync()
        device.fresh()
        notebook("Neu")
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(0, backup.status.value.missing)
        assertTrue(ids.all { id -> runBlocking { app.library.getDocument(id) } != null })
        assertEquals(5, index().liveDocuments.size)
    }

    @Test
    fun theOnlyNotebookIsAskedAboutToo() {
        val only = notebook("Analysis")
        sync()
        device.loseLibrary()
        notebook("Neu")
        sync()
        assertEquals(1, backup.status.value.missing)
        assertFalse(entry(only).deleted)
    }

    @Test
    fun foldersAndTagsSurviveALostDatabase() {
        val ids = (1..4).map { notebook("Heft $it") }
        runBlocking {
            val folder = app.library.createFolder("Mathe")
            val sub = app.library.createFolder("Analysis", folder.id)
            app.library.moveDocuments(ids, sub.id)
            val tag = app.library.createTag("Klausur", 1)
            ids.forEach { app.library.setDocumentTags(it, listOf(tag.id)) }
        }
        sync()
        device.loseLibrary()
        notebook("Neu")
        sync()
        assertEquals(4, backup.status.value.missing)
        // Weeks of ordinary use while the question is open: every change of the library is backed up.
        repeat(4) {
            pass(days = 12)
            runBlocking {
                app.library.createFolder("Ordner $it")
                app.library.createTag("Klausur".takeIf { _ -> it == 0 } ?: "Schlagwort $it", 2)
            }
            assertEquals(SyncOutcome.Done, sync())
        }

        switchToRestoredDevice("evening")
        runBlocking {
            for (id in ids) {
                val folder = app.library.getFolder(app.library.getDocument(id)!!.folderId!!)!!
                assertEquals("Analysis", folder.name)
                assertEquals("Mathe", app.library.getFolder(folder.parentId!!)!!.name)
                assertEquals(listOf("Klausur"), app.db.tagDao().getForDocument(id).map { it.name })
            }
            assertEquals(6, app.library.getFolders().size)
        }
    }

    // ------------------------------------------------------------------- wrong clocks

    @Test
    fun aWrongServerClockEndsNoRetentionTime() {
        for ((run, wrong) in listOf(-400, 365).withIndex()) {
            server.clockOffset = 0
            clockOffset = 0
            server.restore(FakeWebDav().use { it.snapshot() })
            device = newDevice("old-$run")
            val old = device
            val id = notebook("Analysis")
            val gone = notebook("Weg")
            notebook("Physik")
            sync()
            switchToRestoredDevice("new-$run")
            write(id)
            sync()
            val newest = pageFile(id).readBytes()

            device = old
            takeOverAndSync()
            // The server's clock is wrong for a while, then it is corrected.
            server.clockOffset = wrong * DAY
            runBlocking { app.library.deleteDocumentsPermanently(listOf(gone)) }
            write(id)
            repeat(2) { assertEquals(SyncOutcome.Done, sync()) }
            server.clockOffset = 0
            repeat(3) { assertEquals(SyncOutcome.Done, sync()) }
            assertTrue("clock off by $wrong days: the other tablet's version", holding(id, newest) > 0)
            assertTrue("clock off by $wrong days: the deleted notebook", archives(gone).isNotEmpty())
            // From here on the 30 days run.
            pass(days = 29)
            sync()
            assertTrue(holding(id, newest) > 0 && archives(gone).isNotEmpty())
            pass(days = 2)
            write(id)
            sync()
            assertEquals(0, holding(id, newest) + archives(gone).size)
        }
    }

    // ------------------------------------------------- what is really in the folder

    @Test
    fun aMissingArchiveCostsNothingButItself() {
        val ids = (1..5).map { notebook("Heft $it") }
        sync()
        val before = pageFile(ids[1]).readBytes()
        write(ids[1])
        sync()
        // One archive is gone, of another notebook the newest one, a third one was cut off.
        server.files.remove("$root/docs/${entry(ids[0]).archive}")
        server.files.remove("$root/docs/${entry(ids[1]).archive}")
        val cut = "$root/docs/${entry(ids[2]).archive}"
        server.files[cut] = server.files.getValue(cut).let { it.copyOf(it.size / 2) }

        device = newDevice("new")
        val remote = runBlocking { backup.loadRemote().getOrThrow() }
        assertEquals("the list offers what is there", ids.drop(1).toSet(), remote.index.liveDocuments.map { it.id }.toSet())
        var gaps: RestoreGaps? = null
        assertNull(runBlocking { backup.restoreAll(remote, onProgress = {}, onGaps = { gaps = it }) })
        assertEquals(setOf("Heft 1", "Heft 3"), gaps!!.missing.toSet())
        assertEquals(listOf("Heft 2"), gaps!!.older)
        assertEquals(ids.drop(1).toSet() - ids[2], runBlocking { app.db.safetyDao().getDocumentIds() }.toSet())
        assertArrayEquals("the version before", before, pageFile(ids[1]).readBytes())
        // Backing up from here on keeps what is there.
        sync()
        assertTrue(ids.drop(1).minus(ids[2]).all { !entry(it).deleted })
    }

    @Test
    fun aFullRestoreNeverReplacesTheOnlyCopyOfANotebook() {
        val ids = (1..3).map { notebook("Heft $it") }
        sync()
        server.files.remove("$root/docs/${entry(ids[0]).archive}")
        val page = pageFile(ids[0]).readBytes()
        assertEquals(ServerProblem.DAMAGED, restoreFromServer())
        assertArrayEquals(page, pageFile(ids[0]).readBytes())
        assertNotNull(runBlocking { app.library.getDocument(ids[0]) })
    }

    @Test
    fun anOlderIndexDoesNotStopRestoring() {
        val ids = (1..3).map { notebook("Heft $it") }
        sync()
        val older = server.files.getValue("$root/index.json")
        runBlocking { app.library.deleteDocumentsPermanently(listOf(ids[0])) }
        sync()
        pass(days = 31)
        sync()
        assertTrue(archives(ids[0]).isEmpty())
        // The folder is put back from the server's own backup, but only its index.
        val writeId = index().writeId
        server.files["$root/index.json"] = json.encodeToString(RemoteIndex.serializer(), json.decodeFromString<RemoteIndex>(older.decodeToString()).copy(writeId = writeId)).toByteArray()
        write(ids[1])
        assertEquals(SyncOutcome.Done, sync())
        device = newDevice("new")
        assertNull(restoreFromServer())
        assertEquals(ids.drop(1).toSet(), runBlocking { app.db.safetyDao().getDocumentIds() }.toSet())
    }

    @Test
    fun aFirstBackupThatNeverGotToTheFoldersIsRestorable() {
        val ids = (1..3).map { notebook("Heft $it") }
        runBlocking {
            val tag = app.library.createTag("Klausur", 1)
            ids.take(2).forEach { app.library.setDocumentTags(it, listOf(tag.id)) }
        }
        val pages = ids.associateWith { pageFile(it).readBytes() }
        server.onRequest = { if (it.startsWith("PUT $root/library-")) server.failAfter = 0 }
        assertTrue(sync() is SyncOutcome.Failed)
        server.onRequest = null
        server.failAfter = null
        assertEquals(3, server.list("$root/docs").size)
        switchToRestoredDevice("new")
        ids.forEach { assertArrayEquals(pages[it], pageFile(it).readBytes()) }
        assertEquals(listOf("Klausur"), runBlocking { app.db.tagDao().getForDocument(ids[1]) }.map { it.name })
    }

    @Test
    fun theRestoreListShowsWhatAnUnfinishedSyncBrought() {
        val analysis = notebook("Analysis")
        sync()
        write(analysis)
        val topology = notebook("Topologie")
        val newest = pageFile(analysis).readBytes()
        val new = pageFile(topology).readBytes()
        syncCutShortBeforeTheIndex()

        // The tablet is lost; the new one gets its last notes.
        device = newDevice("new")
        val remote = runBlocking { backup.loadRemote().getOrThrow() }
        assertEquals(setOf(analysis, topology), remote.index.liveDocuments.map { it.id }.toSet())
        assertNull(restoreFromServer())
        assertArrayEquals(newest, pageFile(analysis).readBytes())
        assertArrayEquals(new, pageFile(topology).readBytes())
        sync()
        assertArrayEquals(newest, inArchive(entry(analysis).archive, pageEntry(analysis)))
    }

    // ------------------------------------------------------------------ damaged pages

    @Test
    fun theLastGoodPageIsKeptAlsoWhenNoIndexNamesIt() {
        val id = notebook("Analysis")
        sync()
        repeat(3) { write(id) }
        val good = pageFile(id).readBytes()
        syncCutShortBeforeTheIndex()
        assertEquals(1, holding(id, good))
        damage(id)
        repeat(2) { assertEquals(SyncOutcome.Done, sync()) }
        assertEquals(listOf("Analysis"), backup.status.value.damaged)
        pass(days = 60)
        sync()
        assertEquals(1, holding(id, good))
    }

    @Test
    fun theLastGoodPageIsKeptAlsoWhenAnotherVersionIsCurrent() {
        val a = device
        val id = notebook("Analysis")
        sync()
        val good = pageFile(id).readBytes()
        switchToRestoredDevice("b")
        repeat(3) {
            write(id)
            sync()
        }
        // The first tablet took part once before its page was damaged, so the good version is a kept one.
        device = a
        takeOverAndSync()
        assertEquals(1, holding(id, good))
        damage(id)
        repeat(5) {
            pass(days = 10)
            assertEquals(SyncOutcome.Done, sync())
            assertEquals("after ${10 * (it + 1)} days", 1, holding(id, good))
        }
    }

    // ------------------------------------------------------------------- full servers

    @Test
    fun expiredVersionsMakeRoomOnAFullServer() {
        val old = device
        val ids = (1..3).map { notebook("Heft $it") }
        sync()
        switchToRestoredDevice("new")
        ids.forEach(::write)
        sync()
        device = old
        ids.forEach(::write)
        takeOverAndSync()
        pass(days = 40)
        val used = server.files.values.sumOf { it.size.toLong() }
        write(ids[0])
        server.quota = used + 2000
        assertEquals(SyncOutcome.Done, sync())
        assertArrayEquals(pageFile(ids[0]).readBytes(), inArchive(entry(ids[0]).archive, pageEntry(ids[0])))
        assertTrue(server.files.values.sumOf { it.size.toLong() } < used)
    }

    @Test
    fun aNotebookThatDoesNotFitKeepsNoOtherFromBeingBackedUp() {
        val large = notebook("A", pages = 8)
        val small = notebook("B")
        sync()
        val before = entry(large).archive
        repeat(8) { write(large, it) }
        write(small)
        // Room for the small one and an index, not for the large one.
        server.quota = server.files.values.sumOf { it.size.toLong() } + server.files.getValue("$root/docs/$before").size - 1500
        assertEquals(SyncOutcome.Failed(ServerProblem.QUOTA), sync())
        assertEquals(ServerProblem.QUOTA, backup.status.value.problem)
        assertArrayEquals(pageFile(small).readBytes(), inArchive(entry(small).archive, pageEntry(small)))
        assertEquals("still the version before", before, entry(large).archive)
        assertTrue(libraryChanged())
        server.quota = null
        assertEquals(SyncOutcome.Done, sync())
        assertNull(backup.status.value.problem)
        assertArrayEquals(pageFile(large).readBytes(), inArchive(entry(large).archive, pageEntry(large)))
        assertEquals("an update, no conflict", before to 0, entry(large).let { it.previous to it.kept.size })
    }

    // ----------------------------------------------------------------- restore meanwhile

    @Test
    fun theArchiveThatIsUploadedDuringARestoreStays() {
        val id = notebook("Analysis")
        sync()
        val older = exportFile()
        write(id)
        val newest = pageFile(id).readBytes()
        server.onRequest = { request ->
            if (request.startsWith("PUT $root/docs/$id")) {
                server.onRequest = null
                assertTrue(restoreFile(older) is RestoreResult.Success)
            }
        }
        assertEquals(SyncOutcome.Busy, sync())
        assertEquals(1, holding(id, newest))
        repeat(2) { assertEquals(SyncOutcome.Done, sync()) }
        assertEquals(1, holding(id, newest))
        assertTrue(entry(id).versions.any { newest.contentEquals(inArchive(it.archive, pageEntry(id))) })
    }

    @Test
    fun aDamagedStickerDoesNotPushTheGoodOneOut() {
        notebook("Analysis")
        val sticker = File(app.files.stickersDir, "star.png").apply { writeBytes(ByteArray(300) { it.toByte() }) }
        sync()
        val good = index().library.archive
        val modified = sticker.lastModified()
        sticker.writeBytes(ByteArray(300) { 7 })
        sticker.setLastModified(modified)
        repeat(4) {
            pass(days = 12)
            runBlocking { app.library.createFolder("Ordner $it") }
            assertEquals(SyncOutcome.Done, sync())
        }
        assertTrue(good in server.list(root))
    }
}
