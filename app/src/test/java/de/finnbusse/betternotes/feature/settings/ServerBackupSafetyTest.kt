package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.engine.PageUnreadableException
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

/**
 * The server backup must never cost a note: other devices, lost index files, emptied trash,
 * damaged pages and restores in between (docs/DATA-SAFETY.md, "Server backup").
 */
@RunWith(AndroidJUnit4::class)
class ServerBackupSafetyTest : ServerBackupTestBase() {

    /** Damages the page file without changing its size or time, as failing flash does. */
    private fun flipBit(file: File) {
        val modified = file.lastModified()
        val bytes = file.readBytes()
        val at = bytes.size * 3 / 4
        bytes[at] = (bytes[at].toInt() xor 0x10).toByte()
        file.writeBytes(bytes)
        file.setLastModified(modified)
        assertEquals(NativeEngine.FILE_DAMAGED, NativeEngine.pageFileCheck(file.path, true))
    }

    /** A page file that exists and whose every read fails with an I/O error. */
    private fun makeUnreadable(file: File) {
        file.delete()
        Files.createSymbolicLink(file.toPath(), File("/proc/self/mem").toPath())
        assertEquals(NativeEngine.FILE_UNREADABLE, NativeEngine.pageFileCheck(file.path, true))
    }

    // --------------------------------------------------------- 1. other devices

    @Test
    fun anOlderCopyNeverReplacesTheNewerOneOfAnotherDevice() {
        val old = device
        val shared = notebook("Analysis")
        sync()
        // A new tablet restores everything and is used for weeks, then it breaks.
        switchToRestoredDevice("new")
        write(shared)
        val newest = pageFile(shared).readBytes()
        assertEquals(SyncOutcome.Done, sync())

        // Back to the old tablet: it is asked, and the user lets it continue.
        device = old
        val newestArchive = entry(shared).archive
        takeOverAndSync()
        assertEquals("the newer version is what a full restore brings", newestArchive, entry(shared).archive)
        val page = pageEntry(shared)

        // Whatever this tablet writes and uploads now, the other one's notes stay on the server.
        repeat(3) {
            write(shared)
            assertEquals(SyncOutcome.Done, sync())
        }
        assertArrayEquals(newest, inArchive(newestArchive, page))
        // And its own newest state is the current one again.
        assertArrayEquals(pageFile(shared).readBytes(), inArchive(entry(shared).archive, page))
    }

    @Test
    fun anIndexWrittenByAnotherDeviceMeanwhileIsNotReplaced() {
        val id = notebook("Analysis")
        sync()
        val foreign = json.encodeToString(RemoteIndex.serializer(), index().copy(writeId = "theirs", deviceId = "other")).toByteArray()
        write(id)
        server.onRequest = { if (it.startsWith("PUT $root/docs/")) server.files["$root/index.json"] = foreign }
        val before = server.list("$root/docs").toSet()
        assertEquals(SyncOutcome.Busy, sync())
        server.onRequest = null
        assertArrayEquals(foreign, server.files["$root/index.json"])
        assertTrue(server.list("$root/docs").toSet().containsAll(before))
        assertEquals("then the user is asked", SyncOutcome.Failed(ServerProblem.OTHER_DEVICE), sync())
    }

    // --------------------------------------------------------- 2. a lost index

    @Test
    fun withoutAReadableIndexNothingOnTheServerIsTouched() {
        val kept = notebook("Analysis")
        val gone = notebook("Physik")
        sync()
        write(kept)
        runBlocking { app.library.deleteDocumentsPermanently(listOf(gone)) }
        sync()
        val good = server.files.getValue("$root/index.json")
        for (broken in listOf(null, ByteArray(0), good.copyOf(good.size / 2), "<html>Anmelden</html>".toByteArray())) {
            if (broken == null) server.files.remove("$root/index.json") else server.files["$root/index.json"] = broken
            val before = server.snapshot().first
            write(kept)
            assertTrue(sync() is SyncOutcome.Failed)
            assertEquals(before.keys, server.files.keys)
            before.forEach { (name, bytes) -> assertArrayEquals(name, bytes, server.files[name]) }
        }
        // Readable again: it simply goes on.
        server.files["$root/index.json"] = good
        assertEquals(SyncOutcome.Done, sync())
        assertNull(backup.status.value.problem)
    }

    @Test
    fun aStrangersFilesAreNeverTouched() {
        val id = notebook("Analysis")
        server.dirs += listOf(root, "$root/docs")
        val theirs = listOf("$root/docs/Urlaub-2025.zip", "$root/docs/Urlaub.zip.part", "$root/library.zip", "$root/Referat.pdf")
        theirs.forEach { server.files[it] = byteArrayOf(1, 2, 3) }
        repeat(3) {
            write(id)
            assertEquals(SyncOutcome.Done, sync())
        }
        assertTrue(server.files.keys.containsAll(theirs))
        // Its own files are cleaned up: the current archive and the one before.
        assertEquals(2, server.list("$root/docs").count { it.startsWith(id) })
    }

    // ------------------------------------------------------ 3. missing notebooks

    @Test
    fun emptyingTheTrashNeverStopsTheBackup() {
        val ids = (1..4).map { notebook("Heft $it") }
        sync()
        runBlocking { app.library.trashDocuments(ids.take(3)) }
        assertEquals(SyncOutcome.Done, sync())
        runBlocking { app.library.emptyTrash() }
        val new = notebook("Neu")
        write(ids[3])
        assertEquals(SyncOutcome.Done, sync())
        assertNull(backup.status.value.problem)
        assertArrayEquals(pageFile(new).readBytes(), inArchive(entry(new).archive, pageEntry(new)))
        assertArrayEquals(pageFile(ids[3]).readBytes(), inArchive(entry(ids[3]).archive, pageEntry(ids[3])))
        // Deleted through the trash: marked at once, restorable for the retention time.
        for (id in ids.take(3)) {
            assertTrue(entry(id).deleted)
            assertTrue(server.files.containsKey("$root/docs/${entry(id).archive}"))
        }
    }

    @Test
    fun newNotesAreBackedUpWhileTheQuestionAboutMissingNotebooksIsOpen() {
        val ids = (1..4).map { notebook("Heft $it") }
        sync()
        // The library lost most of its notebooks, nobody knows why.
        runBlocking { app.library.deleteDocumentsPermanently(ids.take(3)) }
        val new = notebook("Neu")
        write(ids[3])
        repeat(2) { sync() }
        assertArrayEquals(pageFile(new).readBytes(), inArchive(entry(new).archive, pageEntry(new)))
        assertArrayEquals(pageFile(ids[3]).readBytes(), inArchive(entry(ids[3]).archive, pageEntry(ids[3])))
        // The missing ones are neither marked nor dropped, however long the answer takes.
        server.clockOffset = 90 * DAY
        sync()
        assertTrue(ids.take(3).none { entry(it).deleted })
        assertTrue(ids.all { server.files.containsKey("$root/docs/${entry(it).archive}") })
    }

    // ---------------------------------------------------------- 5. damaged pages

    @Test
    fun aDamagedPageWithAnIntactPreviousGenerationIsUploadedLikeAnyOther() {
        val id = notebook("Analysis", pages = 3)
        write(id)
        sync()
        val previous = app.files.previousPageFile(id, page(id)).readBytes()
        flipBit(pageFile(id))
        write(id, 2)
        assertEquals(SyncOutcome.Done, sync())
        val archive = entry(id).archive
        assertArrayEquals(pageFile(id, 2).readBytes(), inArchive(archive, pageEntry(id, 2)))
        assertArrayEquals(previous, inArchive(archive, pageEntry(id) + ".prev"))
    }

    @Test
    fun theLastGoodVersionOfADamagedPageIsNeverPushedOut() {
        val id = notebook("Analysis", pages = 3)
        sync()
        val good = pageFile(id).readBytes()
        val holdsIt = entry(id).archive
        app.files.previousPageFile(id, page(id)).delete()
        flipBit(pageFile(id))
        // The user keeps writing at the end of the notebook for two months.
        repeat(4) {
            write(id, 2)
            assertEquals(SyncOutcome.Done, sync())
            assertArrayEquals("the pages written since", pageFile(id, 2).readBytes(), inArchive(entry(id).archive, pageEntry(id, 2)))
            assertArrayEquals("the page as it was", good, inArchive(holdsIt, pageEntry(id)))
            server.clockOffset += 20 * DAY
        }
    }

    @Test
    fun aPageThatCannotBeReadStopsNothingElse() {
        val broken = notebook("Analysis", pages = 2)
        val other = notebook("Physik")
        sync()
        val good = pageFile(broken).readBytes()
        val holdsIt = entry(broken).archive
        app.files.previousPageFile(broken, page(broken)).delete()
        makeUnreadable(pageFile(broken))
        write(broken, 1)
        write(other)
        assertEquals(SyncOutcome.Done, sync())
        assertArrayEquals(pageFile(other).readBytes(), inArchive(entry(other).archive, pageEntry(other)))
        assertArrayEquals(pageFile(broken, 1).readBytes(), inArchive(entry(broken).archive, pageEntry(broken, 1)))
        assertArrayEquals(good, inArchive(holdsIt, pageEntry(broken)))
        // Restored, the page is not an empty one that looks whole.
        assertNotNull(inArchive(entry(broken).archive, pageEntry(broken)))
    }

    @Test
    fun inkThatCannotBeSavedDelaysOnlyItsOwnNotebook() {
        val unsaved = notebook("Analysis")
        val other = notebook("Physik")
        sync()
        write(other)
        // Writing this page fails, as on a full disk: its newest stroke is only in memory.
        val file = pageFile(unsaved)
        val aside = File(context.cacheDir, "aside.bnp")
        val open = app.pageStore.acquire(unsaved, page(unsaved))
        assertTrue(file.renameTo(aside))
        File(file, "in the way").mkdirs()
        RealInk.scribble(open.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 500f)
        app.pageStore.markChanged(open)

        assertEquals(SyncOutcome.Partial(1), sync())
        assertEquals(listOf("Analysis"), backup.status.value.waiting)
        assertArrayEquals(pageFile(other).readBytes(), inArchive(entry(other).archive, pageEntry(other)))
        // The next background sync is not skipped as "nothing changed".
        assertTrue(backup.libraryChanged())

        file.deleteRecursively()
        assertTrue(aside.renameTo(file))
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(emptyList<String>(), backup.status.value.waiting)
        assertEquals(2, NativeEngine.pageElementCount(open.handle, NativeEngine.KIND_ALL))
        app.pageStore.release(open)
        assertArrayEquals(file.readBytes(), inArchive(entry(unsaved).archive, pageEntry(unsaved)))
    }

    // ------------------------------------------------------- 6. restore meanwhile

    @Test
    fun aRestoreDuringTheUploadDeletesNothingOnTheServer() {
        val ids = (1..4).map { notebook("Heft $it") }
        sync()
        val older = exportFile()
        val later = notebook("Später")
        sync()
        // While the next sync uploads, last month's backup is restored: it lacks one notebook.
        write(later)
        server.onRequest = { request ->
            if (request.startsWith("PUT $root/docs/$later")) {
                server.onRequest = null
                assertTrue(restoreFile(older) is RestoreResult.Success)
            }
        }
        sync()
        assertNull("the restore ran", server.onRequest)
        repeat(2) { sync() }
        assertEquals((ids + later).toSet(), index().liveDocuments.map { it.id }.toSet())
    }

    private val filesDir: File get() = app.files.docsRoot.parentFile!!
    private val journal: File get() = File(filesDir, "restore.journal")

    @Test
    fun aSyncNeverReadsALibraryInTheMiddleOfARestore() {
        val id = notebook("Analysis")
        sync()
        val good = entry(id).archive
        // The app was killed while a restore swapped the files; the system starts it for the sync.
        assertTrue(app.files.docsRoot.renameTo(File(filesDir, "docs.bak")))
        File(filesDir, "docs/$id/pages").mkdirs()
        journal.writeText("{\"token\":\"never-committed\"}")

        assertEquals(SyncOutcome.Done, sync())
        assertEquals("nothing without the ink was uploaded", good, entry(id).archive)
        assertNull(entry(id).previous)
        assertTrue("the previous library is back", pageFile(id).isFile)
        assertFalse(journal.exists())
    }

    @Test
    fun aRestoreTheAppWasKilledInIsKnownToTheNextSync() {
        val analysis = notebook("Analysis")
        val older = exportFile()
        write(analysis)
        val later = notebook("Später")
        sync()
        val newest = entry(analysis).archive
        val before = stateFile.readText()
        assertTrue(restoreFile(older) is RestoreResult.Success)
        // Killed right after the commit, before anybody told the server backup.
        val token = app.db.openHelper.readableDatabase.query("SELECT token FROM restore_marker").use { it.moveToFirst(); it.getString(0) }
        stateFile.writeText(before)
        journal.writeText("{\"token\":\"$token\"}")

        assertEquals(SyncOutcome.Done, sync())
        assertFalse("not deleted by the user", entry(later).deleted)
        repeat(2) {
            write(analysis)
            sync()
        }
        assertTrue("the ink from after the backup stays restorable", newest in entry(analysis).versions.map { it.archive })
        assertFalse(journal.exists())
    }

    // ------------------------------------------------------- the merged library

    @Test
    fun aFullRestoreOfAMergedBackupShowsEveryNotebook() {
        val old = device
        notebook("Analysis")
        sync()
        switchToRestoredDevice("new")
        // A notebook in a folder that only the new tablet has.
        val folder = runBlocking { app.library.createFolder("Semester 2") }
        val theirs = notebook("Topologie")
        runBlocking { app.library.moveDocuments(listOf(theirs), folder.id) }
        sync()
        device = old
        takeOverAndSync()

        switchToRestoredDevice("third")
        val restored = runBlocking { app.library.getDocument(theirs)!! }
        assertNull("not in a folder nobody can open", restored.folderId?.takeIf { id -> runBlocking { app.library.getFolder(id) } == null })
    }

    // ------------------------------------------------------------ the way back

    @Test
    fun aLostIndexIsRebuiltFromTheArchivesAndEverythingIsRestorable() {
        val ids = (1..3).map { notebook("Heft $it") }
        sync()
        val firstArchive = entry(ids[0]).archive
        val gone = notebook("Weg")
        write(ids[0])
        sync()
        runBlocking { app.library.deleteDocumentsPermanently(listOf(gone)) }
        server.files["$root/index.json"] = "<html>".toByteArray()

        assertEquals(SyncOutcome.Failed(ServerProblem.INDEX_LOST), sync())
        assertEquals(ServerProblem.INDEX_LOST, backup.status.value.problem)
        val complete = server.list("$root/docs").toSet()
        write(ids[1])
        backup.rebuildIndex()
        assertEquals(SyncOutcome.Done, sync())
        assertNull(backup.status.value.problem)
        assertTrue(server.list("$root/docs").toSet().containsAll(complete))
        // Every archive is in the new index, the damaged file was set aside.
        assertEquals(complete + entry(ids[1]).archive, index().documents.flatMap { it.versions }.map { it.archive }.toSet())
        assertEquals(ids.toSet(), index().liveDocuments.map { it.id }.toSet())
        assertTrue("deleted here, as this device knows", entry(gone).deleted)
        assertTrue(entry(ids[0]).kept.any { it.archive == firstArchive })
        assertTrue(server.list(root).any { it.startsWith("index.json.damaged-") })
        // From here on it is an ordinary folder again.
        server.clockOffset = 31 * DAY
        write(ids[2])
        assertEquals(SyncOutcome.Done, sync())
        assertFalse(firstArchive in server.list("$root/docs"))
    }

    @Test
    fun aNewTabletCanRestoreFromAFolderWithoutAnIndex() {
        val ids = (1..2).map { notebook("Heft $it") }
        sync()
        val pages = ids.associateWith { pageFile(it).readBytes() }
        for (broken in listOf(null, "<html>".toByteArray())) {
            if (broken == null) server.files.remove("$root/index.json") else server.files["$root/index.json"] = broken
            val before = server.files.keys.toSet()
            switchToRestoredDevice("new-${broken?.size}")
            assertEquals("restoring writes nothing", before, server.files.keys.toSet())
            ids.forEach { assertArrayEquals(pages[it], pageFile(it).readBytes()) }
            // It does not take the folder for a new one either.
            assertEquals(SyncOutcome.Failed(ServerProblem.INDEX_LOST), sync())
        }
        // Another user's empty folder has no backup.
        server.files.clear()
        assertEquals(ServerProblem.NO_BACKUP, runBlocking { backup.problemOf(backup.loadRemote().exceptionOrNull()!!) })
    }

    @Test
    fun aNotebookThatWasCutOffOnTheServerIsNeverRestoredAsAWholeOne() {
        val id = notebook("Analysis", pages = 3)
        sync()
        val name = "$root/docs/${entry(id).archive}"
        val archive = server.files.getValue(name)
        // Without an index nobody knows how long the archive was.
        server.files.remove("$root/index.json")
        val lastEntry = (0..archive.size - 4).last { archive[it] == 'P'.code.toByte() && archive[it + 1] == 'K'.code.toByte() && archive[it + 2] == 3.toByte() && archive[it + 3] == 4.toByte() }
        for (cut in listOf(lastEntry, lastEntry + 100, archive.size - 1)) {
            server.files[name] = archive.copyOf(cut)
            val remote = runBlocking { backup.loadRemote().getOrThrow() }
            val copy = runBlocking { backup.restoreCopy(remote.index.documents.single().current) }
            assertTrue("cut at $cut of ${archive.size}: a page is missing", copy.isFailure)
            assertEquals(ServerProblem.DAMAGED, backup.problemOf(copy.exceptionOrNull()!!))
            assertEquals(ServerProblem.DAMAGED, runBlocking { backup.restoreAll(remote, onProgress = {}) })
            assertEquals("the library is as it was", listOf(id), runBlocking { app.db.safetyDao().getDocumentIds() })
        }
        server.files[name] = archive
        assertNull(restoreFromServer())
    }

    @Test
    fun whatAnotherDeviceCouldNotFinishIsTakenIntoTheIndex() {
        val first = device
        val shared = notebook("Analysis")
        sync()
        switchToRestoredDevice("new")
        write(shared)
        val theirs = notebook("Topologie")
        val newest = pageFile(shared).readBytes()
        // Its first sync breaks off right before the index is written, then the tablet breaks.
        server.onRequest = { if (it == "PUT $root/index.json.part") server.failAfter = 0 }
        assertTrue(sync() is SyncOutcome.Failed)
        server.onRequest = null
        server.failAfter = null

        device = first
        write(shared)
        repeat(2) { assertEquals(SyncOutcome.Done, sync()) }
        val versions = entry(shared).versions.map { it.archive }
        assertTrue(versions.any { newest.contentEquals(inArchive(it, pageEntry(shared))) })
        assertFalse(entry(theirs).deleted)
        assertTrue(entry(theirs).archive in server.list("$root/docs"))
    }

    @Test
    fun theRestoreListOffersEverythingThatIsRestorable() {
        val ids = (1..5).map { notebook("Heft $it") }
        sync()
        runBlocking { app.library.trashDocuments(listOf(ids[0], ids[1])) }
        sync()
        runBlocking { app.library.deleteDocumentsPermanently(listOf(ids[0])) }
        sync()
        val list = runBlocking { backup.loadRemote().getOrThrow() }.index.restorable
        assertEquals(ids.toSet(), list.map { it.id }.toSet())
        // What is gone from the library comes last and says so.
        assertEquals(setOf(ids[0], ids[1]), list.takeLast(2).map { it.id }.toSet())
        assertTrue(list.first { it.id == ids[0] }.deleted)
        assertTrue(list.first { it.id == ids[1] }.trashed)
        for (document in list) for (version in document.versions) {
            val copy = runBlocking { backup.restoreCopy(version).getOrThrow() }
            assertNull(runBlocking { app.library.getDocument(copy) }!!.trashedAt)
            assertEquals(NativeEngine.FILE_VALID, NativeEngine.pageFileCheck(pageFile(copy).path, true))
        }
    }

    @Test
    fun aRepairedPageLetsTheOldVersionsGoAfterTheRetentionTime() {
        val id = notebook("Analysis", pages = 2)
        sync()
        val holdsIt = entry(id).archive
        app.files.previousPageFile(id, page(id)).delete()
        val good = pageFile(id).readBytes()
        flipBit(pageFile(id))
        write(id, 1)
        sync()
        assertEquals(listOf("Analysis"), backup.status.value.damaged)
        server.clockOffset = 60 * DAY
        write(id, 1)
        sync()
        assertTrue(holdsIt in server.list("$root/docs"))

        // The page is whole again (copied back from the server, say).
        pageFile(id).writeBytes(good)
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(emptyList<String>(), backup.status.value.damaged)
        assertTrue(holdsIt in server.list("$root/docs"))
        server.clockOffset = 91 * DAY
        write(id, 1)
        sync()
        assertFalse(holdsIt in server.list("$root/docs"))
    }

    @Test
    fun anUnreadablePageComesBackAsADamagedOneNotAsAnEmptyOne() {
        val id = notebook("Analysis", pages = 2)
        app.files.previousPageFile(id, page(id)).delete()
        makeUnreadable(pageFile(id))
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf("Analysis"), backup.status.value.damaged)
        switchToRestoredDevice("new")
        val refused = assertThrows(PageUnreadableException::class.java) { app.pageStore.acquire(id, page(id)) }
        assertEquals(PageHealth.DAMAGED, refused.health)
    }

    // ------------------------------------------------------------------- speed

    /** The library files the next sync reads, by name inside the document directory. */
    private fun filesReadBySync(): List<String> {
        val read = ArrayList<String>()
        backup.onFileRead = { read += it.substringAfter("/docs/") }
        assertEquals(SyncOutcome.Done, sync())
        backup.onFileRead = null
        return read
    }

    @Test
    fun anUnchangedNotebookIsReadOnceADayAtMost() {
        val ids = (1..4).map { notebook("Heft $it", pages = 5) }
        sync()
        assertEquals("nothing changed", emptyList<String>(), filesReadBySync())

        // One stroke: the page that changed, and the notebook's pages once for its archive.
        write(ids[1], 2)
        val read = filesReadBySync()
        assertTrue(read.all { it.startsWith(ids[1]) })
        assertEquals(1 + 5, read.size)
        assertEquals(5, read.distinct().size)

        // A new process remembers what was read.
        device.reopenBackup()
        assertEquals(emptyList<String>(), filesReadBySync())

        // Once a day every file is verified, changed or not.
        clockOffset += DAY
        assertEquals(20, filesReadBySync().distinct().size)
        assertEquals(emptyList<String>(), filesReadBySync())
    }

    @Test
    fun silentDamageIsFoundByTheDailyCheckAndNeverPushesTheGoodVersionOut() {
        val id = notebook("Analysis")
        sync()
        val holdsIt = entry(id).archive
        app.files.previousPageFile(id, page(id)).delete()
        flipBit(pageFile(id))
        clockOffset += DAY
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf("Analysis"), backup.status.value.damaged)
        server.clockOffset = 90 * DAY
        repeat(2) { sync() }
        assertTrue(holdsIt in server.list("$root/docs"))
    }
}
