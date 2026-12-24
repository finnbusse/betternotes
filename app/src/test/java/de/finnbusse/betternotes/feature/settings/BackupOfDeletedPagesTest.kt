package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.TrashFolder
import de.finnbusse.betternotes.core.data.TrashItem
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** Deleted pages, recordings and earlier states when the library is backed up and restored (`docs/DATA-SAFETY.md`, section 5). */
@RunWith(AndroidJUnit4::class)
class BackupOfDeletedPagesTest : ServerBackupTestBase() {
    private fun strokes(docId: String, pageId: String): Int = runBlocking {
        app.pageStore.withPage(docId, pageId) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) }.also { app.pageStore.awaitClosed() }
    }

    private fun trash(): List<TrashItem> = runBlocking { app.trash.refresh(); app.trash.items.value }

    private fun delete(docId: String, pageId: String) = runBlocking { app.pages.deletePages(docId, listOf(pageId)) }

    private fun entries(archive: ByteArray): Map<String, ByteArray> {
        val found = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) found[(zip.nextEntry ?: break).name] = zip.readBytes()
        }
        return found
    }

    private fun recording(docId: String, id: String, sound: ByteArray) = runBlocking {
        app.files.audioFile(docId, "$id.m4a").writeBytes(sound)
        app.db.recordingDao().upsert(RecordingEntity(id, docId, null, "Stunde", "$id.m4a", 1, 1000, sound.size.toLong()))
        assertNotNull(app.trash.deleteRecording(id))
    }

    @Test
    fun whatWasDeletedIsInTheBackupAndCanBePutBackAfterTheRestore() {
        val docId = notebook("Physik", pages = 3)
        write(docId, 1)
        val pageId = page(docId, 1)
        val order = runBlocking { app.pages.getPages(docId).map { it.id } }
        delete(docId, pageId)
        val sound = ByteArray(900) { it.toByte() }
        recording(docId, "rec", sound)

        val archive = exportFile()
        val names = entries(archive).keys
        assertTrue("$names", "files/trash/$docId/$pageId/$pageId.bnp" in names && "files/trash/$docId/$pageId/about.json" in names)
        assertTrue("files/trash/$docId/rec/rec.m4a" in names)
        assertTrue("the time in the trash is that of this device", names.none { "clock" in it })

        runBlocking { app.trash.empty() }
        assertTrue(trash().isEmpty())
        assertTrue(restoreFile(archive) is RestoreResult.Success)
        assertEquals("the trash is known at once", setOf(pageId, "rec"), app.trash.items.value.map { it.id }.toSet())
        assertEquals(0, runBlocking { app.trash.restore(trash()) }.failed)
        assertEquals(order, runBlocking { app.pages.getPages(docId).map { it.id } })
        assertEquals(2, strokes(docId, pageId))
        assertArrayEquals(sound, app.files.audioFile(docId, "rec.m4a").readBytes())
    }

    @Test
    fun whatComesBackWithABackupHasItsFullTimeAgain() {
        val docId = notebook("Physik", pages = 2)
        val pageId = page(docId, 0)
        delete(docId, pageId)
        val item = trash().single()
        TrashFolder.write(item.folder!!, item.record.copy(deletedAt = item.deletedAt - 60 * DAY), TrashFolder.readSearch(item.folder!!))
        // This device has seen the 60 days go by.
        val clock = app.files.trashClock
        val now = System.currentTimeMillis()
        clock.writeText("""{"wall":$now,"elapsed":${70 * DAY},"uptime":0,"boot":-1,"stretches":[{"wall":${now - 70 * DAY},"elapsed":0}]}""")
        app.trash.clock.reload()
        val archive = exportFile()

        assertTrue(restoreFile(archive) is RestoreResult.Success)
        runBlocking { app.trash.expire(System.currentTimeMillis() - 30 * DAY, 30 * DAY) }
        assertEquals(listOf(pageId), trash().map { it.id })
    }

    @Test
    fun theTrashOfTheReplacedLibraryGoesWithItAndComesBackWithIt() {
        val docId = notebook("Physik", pages = 2)
        val archive = exportFile()
        val pageId = page(docId, 1)
        delete(docId, pageId)

        // The restore fails after the files were exchanged: everything is as it was.
        val failing = BackupManager(app).apply {
            onSwapped = {
                assertFalse("the trash of the backup is empty", app.files.trashDir(docId).exists())
                error("the tables cannot be replaced")
            }
        }
        assertTrue(runBlocking { failing.restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) } is RestoreResult.Failed)
        assertEquals(listOf(pageId), app.trash.items.value.map { it.id })
        assertEquals(1, runBlocking { app.pages.getPages(docId) }.size)
        assertEquals(1, app.trash.items.value.single().pageFiles.count { it.name == "$pageId.bnp" })
        assertEquals("nothing is left of the attempt", emptyList<String>(), context.filesDir.list().orEmpty().filter { it.startsWith("trash.") || it.startsWith("restore") })

        assertTrue(restoreFile(archive) is RestoreResult.Success)
        assertTrue(app.trash.items.value.isEmpty())
        assertEquals("the page is in the notebook again, as in the backup", pageId, page(docId, 1))
        assertEquals(1, strokes(docId, pageId))
    }

    @Test
    fun aRestoreCutShortBringsTheTrashBackAtTheNextStart() {
        val docId = notebook("Physik", pages = 2)
        val pageId = page(docId, 1)
        delete(docId, pageId)
        // Killed after the renames, before the tables were replaced.
        val files = context.filesDir
        for (name in listOf("docs", "stickers", "trash")) {
            File(files, name).mkdirs()
            assertTrue(File(files, name).renameTo(File(files, "$name.bak")))
            File(files, name).mkdirs()
        }
        File(files, "restore.journal").writeText("""{"token":"never-committed"}""")
        app.trash.clock.reload()
        app.trash.clock.observe()

        assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        assertEquals(listOf(pageId), app.trash.items.value.map { it.id })
        runBlocking { app.trash.restore(app.trash.items.value) }
        assertEquals(1, strokes(docId, pageId))
        assertTrue(files.list().orEmpty().none { it.endsWith(".bak") || it.endsWith(".undone") })
        assertTrue("no second clock", app.files.trashRoot.list().orEmpty().all { it == "clock.json" })
    }

    @Test
    fun earlierStatesStayOnThisDeviceAndSurviveARestore() {
        val docId = notebook("Physik")
        val pageId = page(docId)
        val archive = exportFile()
        write(docId)
        write(docId)
        assertNotNull(app.earlierStates.keepPresent(docId, pageId))
        assertTrue("not in the backup", entries(exportFile()).keys.none { "earlier" in it })

        assertTrue(restoreFile(archive) is RestoreResult.Success)
        assertEquals(1, strokes(docId, pageId))
        // What was written after the backup can still be found.
        val state = runBlocking { app.pageHistory.of(docId, pageId) }.first()
        runBlocking { app.pageHistory.restore(state) }
        assertEquals(3, strokes(docId, pageId))
    }

    @Test
    fun aPageOfTheTrashThatCannotBeReadDoesNotMakeTheNotebookIncomplete() {
        val docId = notebook("Physik", pages = 2)
        val pageId = page(docId, 1)
        delete(docId, pageId)
        trash().single().pageFiles.forEach { it.writeBytes(ByteArray(40)) }
        val content = runBlocking { BackupManager(app).exportTo(ByteArrayOutputStream()) }
        assertEquals(emptyList<String>(), content!!.incomplete)
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(emptyList<String>(), entry(docId).damaged)
    }

    @Test
    fun theStorageInUseCountsTheTrashAndEarlierStates() {
        val docId = notebook("Physik", pages = 2)
        val manager = BackupManager(app)
        val pageId = page(docId, 1)
        val before = runBlocking { manager.storageUsed() }
        File(app.files.earlierDir(docId, pageId).apply { mkdirs() }, "2-1.bnp").writeBytes(ByteArray(70_000))
        File(app.files.trashDir(docId), pageId).apply { mkdirs() }.resolve("x.bnp").writeBytes(ByteArray(50_000))
        assertTrue(runBlocking { manager.storageUsed() } >= before + 120_000)
    }

    @Test
    fun aNewTabletGetsTheDeletedPagesFromTheServer() {
        val docId = notebook("Physik", pages = 3)
        val pageId = page(docId, 1)
        write(docId, 1)
        assertEquals(SyncOutcome.Done, sync())
        delete(docId, pageId)
        assertEquals(SyncOutcome.Done, sync())
        assertNotNull(inArchive(entry(docId).archive, "files/trash/$docId/$pageId/$pageId.bnp"))
        val puts = puts("$root/docs/")
        assertEquals(SyncOutcome.Done, sync())
        assertEquals("nothing changed, nothing is sent", puts, puts("$root/docs/"))

        switchToRestoredDevice("new")
        assertEquals(2, runBlocking { app.pages.getPages(docId) }.size)
        assertEquals(listOf(pageId), app.trash.items.value.map { it.id })
        runBlocking { app.trash.restore(app.trash.items.value) }
        assertEquals(pageId, page(docId, 1))
        assertEquals(2, strokes(docId, pageId))
        assertNull(app.files.trashRoot.list().orEmpty().firstOrNull { it != "clock.json" })
    }
}
