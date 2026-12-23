package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
