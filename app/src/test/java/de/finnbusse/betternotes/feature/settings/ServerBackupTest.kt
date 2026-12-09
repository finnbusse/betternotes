package de.finnbusse.betternotes.feature.settings

import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.core.engine.NativeEngine
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.BackupFiles
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class ServerBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeWebDav()
    private val containers = ArrayList<AppContainer>()
    private lateinit var app: AppContainer
    private lateinit var backup: ServerBackup
    private val json = Json { ignoreUnknownKeys = true }
    private val root = "/dav/BetterNotes-Backup"

    @Before
    fun setUp() {
        ShadowLog.clear()
        freshApp()
        backup.saveAccount(server.url, "anna", "BetterNotes-Backup", server.password)
    }

    @After
    fun tearDown() {
        containers.forEach { runCatching { it.db.close() } }
        server.close()
    }

    /** An empty app on this device: new database, no library files (settings and sync state stay). */
    private fun freshApp(wipeFiles: Boolean = false) {
        if (wipeFiles) {
            File(context.filesDir, "docs").deleteRecursively()
            File(context.filesDir, "stickers").deleteRecursively()
        }
        app = AppContainer(context, AppDatabase.inMemory(context)).also { containers += it }
        backup = ServerBackup(app, FakeCipher(), server.client)
    }

    private fun index(): RemoteIndex = json.decodeFromString(server.files.getValue("$root/index.json").decodeToString())

    private fun sync(): SyncOutcome = runBlocking { backup.sync() }

    /** Writes a real page file with [strokes] strokes (the server backup never replaces a good copy by an unreadable page). */
    private fun writePage(file: File, strokes: Int, offset: Float) {
        file.parentFile!!.mkdirs()
        val temp = File(context.cacheDir, "page-${System.nanoTime()}.bnp")
        val handle = NativeEngine.pageOpen(temp.absolutePath)
        try {
            repeat(strokes) { RealInk.scribble(handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 80f + it * 40f, seed = offset) }
            assertTrue(NativeEngine.pageSave(handle))
        } finally {
            NativeEngine.pageClose(handle)
        }
        temp.copyTo(file, overwrite = true)
        temp.delete()
    }

    private fun seed(random: Random = Random(1), documents: Int = 3): List<String> = runBlocking {
        val folder = app.library.createFolder("Mathe", colorIndex = 2)
        val sub = app.library.createFolder("Analysis", folder.id)
        val tag = app.library.createTag("Klausur", 1)
        val ids = (0 until documents).map { i ->
            val doc = app.library.createDocument(
                if (i % 3 == 2) DocumentType.WHITEBOARD else DocumentType.NOTEBOOK,
                "Heft $i ${random.nextInt(1000)}",
                if (i % 2 == 0) sub.id else null,
                coverColor = i,
            )
            if (i % 3 != 2) repeat(random.nextInt(0, 3)) { app.pages.addPage(doc.id) }
            app.pages.getPages(doc.id).forEach { page ->
                writePage(app.files.pageFile(doc.id, page.id), random.nextInt(1, 6), random.nextFloat() * 400f)
                app.search.setPageText(doc.id, page.id, SearchKind.HANDWRITING, "Seite ${random.nextInt()}")
            }
            if (i == 0) {
                app.library.setDocumentTags(doc.id, listOf(tag.id))
                app.files.assetFile(doc.id, "scan 1.pdf").writeBytes(random.nextBytes(20_000))
                app.files.audioFile(doc.id, "rec.m4a").writeBytes(random.nextBytes(5000))
                app.db.recordingDao().upsert(RecordingEntity("rec-${doc.id}", doc.id, null, "Stunde", "rec.m4a", 1L, 1000L, 5000L))
            }
            doc.id
        }
        File(app.files.stickersDir, "star.png").writeBytes(random.nextBytes(300))
        ids
    }

    /** Every user table (rows sorted) and every library file (path to SHA-256). */
    private fun dump(container: AppContainer = app): Map<String, Any> {
        val manager = BackupManager(container)
        val db = container.db.openHelper.readableDatabase
        val result = sortedMapOf<String, Any>()
        for (table in manager.userTables(db)) {
            val rows = ArrayList<String>()
            db.query("SELECT * FROM `$table`").use { c ->
                while (c.moveToNext()) rows += (0 until c.columnCount).joinToString("|") { "${c.getColumnName(it)}=${if (c.isNull(it)) "∅" else c.getString(it)}" }
            }
            result["table:$table"] = rows.sorted()
        }
        for (dir in listOf("docs", "stickers")) {
            val base = File(context.filesDir, dir)
            // What a backup carries: the previous generation of a healthy page stays on the device.
            base.walkTopDown().filter { it.isFile && BackupFiles.belongs(it) }.forEach { file ->
                result["file:$dir/${file.relativeTo(base).invariantSeparatorsPath}"] = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            }
        }
        return result
    }

    private fun exportFile(): ByteArray = runBlocking { ByteArrayOutputStream().also { BackupManager(app).exportTo(it) }.toByteArray() }

    private fun restoreFromServer(): ServerProblem? = runBlocking {
        val remote = backup.loadRemote().getOrThrow()
        backup.restoreAll(remote, onProgress = {})
    }

    private val DAY = 24L * 60 * 60 * 1000

    private fun puts(prefix: String) = server.log.count { it.startsWith("PUT $prefix") }

    // ----------------------------------------------------------------------------- tests

    @Test
    fun firstSyncUploadsEverythingThenOnlyChanges() {
        val ids = seed()
        assertEquals(SyncOutcome.Done, sync())
        val first = index()
        assertEquals(3, first.documents.size)
        assertEquals(listOf("Mathe", "Analysis").sorted(), first.folders.map { it.name }.sorted())
        assertEquals(listOf("Klausur"), first.tags.map { it.name })
        assertEquals(3, server.list("$root/docs").size)
        assertTrue(server.list(root).containsAll(listOf("index.json", first.library.archive)))
        assertTrue(server.files.keys.none { it.endsWith(".part") })

        // Nothing changed: no archive is uploaded again.
        server.log.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(0, puts("$root/docs/"))
        assertEquals(0, server.log.count { it.startsWith("PUT $root/library-") })

        // Opening a notebook alone does not upload it either.
        runBlocking { app.library.markOpened(ids[1]) }
        server.log.clear()
        sync()
        assertEquals(0, puts("$root/docs/"))

        // One page changed: exactly that notebook goes up.
        runBlocking {
            val page = app.pages.getFirstPage(ids[1])!!
            writePage(app.files.pageFile(ids[1], page.id), 7, 99f)
        }
        server.log.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(listOf("PUT $root/docs/"), server.log.filter { it.startsWith("PUT $root/docs/") }.map { it.substringBefore(ids[1]) })
        val second = index()
        val changed = second.documents.first { it.id == ids[1] }
        assertEquals(first.documents.first { it.id == ids[1] }.archive, changed.previous)
        assertTrue(server.files.containsKey("$root/docs/${changed.previous}"))
        assertEquals(first.documents.first { it.id == ids[0] }, second.documents.first { it.id == ids[0] })
    }

    @Test
    fun aDamagedPageNeverReplacesTheServerCopy() {
        val ids = seed()
        sync()
        val before = index().documents.first { it.id == ids[0] }
        val page = runBlocking { app.pages.getFirstPage(ids[0])!! }
        // A broken save left an empty file: the good copy on the server must stay.
        app.files.pageFile(ids[0], page.id).writeBytes(ByteArray(0))
        server.log.clear()
        // The sync is not reported as complete: that notebook's server copy is older.
        assertEquals(SyncOutcome.Partial(1), sync())
        assertEquals(0, puts("$root/docs/"))
        val after = index().documents.first { it.id == ids[0] }
        assertEquals(before.archive, after.archive)
        assertEquals(before.fingerprint, after.fingerprint)
        assertEquals(1, backup.status.value.heldBack)
        // The next background sync is not skipped as "nothing changed".
        assertTrue(backup.libraryChanged())
    }

    @Test
    fun aBitFlipInThePageBodyKeepsTheGoodCopies() {
        val ids = seed()
        sync()
        val before = index().documents.first { it.id == ids[0] }
        val page = runBlocking { app.pages.getFirstPage(ids[0])!! }
        val file = app.files.pageFile(ids[0], page.id)
        val previous = app.files.previousPageFile(ids[0], page.id)
        file.copyTo(previous, overwrite = true)
        // Flash damage inside the body: same length, same header, same modification time.
        val bytes = file.readBytes()
        val at = bytes.size * 3 / 4
        bytes[at] = (bytes[at].toInt() xor 0x10).toByte()
        val modified = file.lastModified()
        file.writeBytes(bytes)
        file.setLastModified(modified)
        assertEquals(NativeEngine.FILE_DAMAGED, NativeEngine.pageFileCheck(file.path, true))

        // Backups carry the intact previous generation, and the server copy is not replaced.
        assertTrue(BackupFiles.belongs(previous))
        assertTrue(BackupFiles.isDamagedPage(file))
        assertEquals(SyncOutcome.Partial(1), sync())
        assertEquals(before.archive, index().documents.first { it.id == ids[0] }.archive)
    }

    @Test
    fun previousGenerationBringsBackAnEmptiedNotebook() {
        val ids = seed()
        sync()
        val page = runBlocking { app.pages.getFirstPage(ids[0])!! }
        val original = app.files.pageFile(ids[0], page.id).readBytes()
        // Most of the notebook gets erased (an accident) and is backed up like that.
        writePage(app.files.pageFile(ids[0], page.id), 1, 7f)
        val erased = app.files.pageFile(ids[0], page.id).readBytes()
        sync()
        val entry = index().documents.first { it.id == ids[0] }
        assertNotNull(entry.previous)

        val copyId = runBlocking { backup.restoreCopy(entry, previous = true).getOrThrow() }
        val copy = runBlocking { app.library.getDocument(copyId)!! }
        assertTrue(copy.title.endsWith("(restored)"))
        val copyPage = runBlocking { app.pages.getFirstPage(copyId)!! }
        assertFalse(copyPage.id == page.id)
        assertArrayEquals(original, app.files.pageFile(copyId, copyPage.id).readBytes())
        assertEquals(20_000L, app.files.assetFile(copyId, "scan 1.pdf").length())
        assertEquals(listOf("Klausur"), runBlocking { app.library.observeTagsForDocument(copyId).first() }.map { it.name })
        // The original is untouched.
        assertArrayEquals(erased, app.files.pageFile(ids[0], page.id).readBytes())
    }

    @Test
    fun aCopyFromTheServerKeepsThePreviousGenerationOfItsPages() {
        val ids = seed()
        sync()
        val page = runBlocking { app.pages.getFirstPage(ids[0])!! }
        val entry = index().documents.first { it.id == ids[0] }
        val pageEntry = "files/docs/${ids[0]}/pages/${page.id}.bnp"
        val good = File(context.cacheDir, "good.bnp").also { writePage(it, 4, 11f) }.readBytes()
        // An archive whose page file is damaged next to its intact previous generation.
        val archive = File(context.cacheDir, "doc.zip")
        java.util.zip.ZipInputStream(ByteArrayInputStream(server.files.getValue("$root/docs/" + entry.archive))).use { input ->
            java.util.zip.ZipOutputStream(archive.outputStream()).use { out ->
                while (true) {
                    val e = input.nextEntry ?: break
                    out.putNextEntry(java.util.zip.ZipEntry(e.name))
                    if (e.name == pageEntry) out.write(ByteArray(64) { 7 }) else input.copyTo(out)
                    out.closeEntry()
                }
                out.putNextEntry(java.util.zip.ZipEntry("$pageEntry.prev"))
                out.write(good)
                out.closeEntry()
            }
        }
        val work = File(context.cacheDir, "copy-work").apply { mkdirs() }

        val copyId = runBlocking { backup.importCopy(archive, work) }
        val copyPage = runBlocking { app.pages.getFirstPage(copyId)!! }
        assertFalse(copyPage.id == page.id)
        // Every file of the page follows it to its new id; nothing is left under the old one.
        assertTrue(app.files.pagesDir(copyId).list()!!.none { it.startsWith(page.id) })
        assertArrayEquals(good, app.files.previousPageFile(copyId, copyPage.id).readBytes())

        // So the page opens with its good previous generation.
        val opened = app.pageStore.acquire(copyId, copyPage.id)
        try {
            assertEquals(de.finnbusse.betternotes.core.engine.PageHealth.RESTORED, opened.health)
            assertEquals(4, NativeEngine.pageElementCount(opened.handle, NativeEngine.KIND_ALL))
        } finally {
            app.pageStore.release(opened)
        }
    }

    @Test
    fun goingToTheBackgroundQueuesASyncOnlyWhenTheLibraryChanged() {
        runCatching { androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().setExecutor { it.run() }.build()) }
        val work = androidx.work.WorkManager.getInstance(context)
        fun queued() = work.getWorkInfosForUniqueWork(de.finnbusse.betternotes.feature.settings.backup.ServerBackupWorker.WORK_NAME).get()
            .count { !it.state.isFinished }
        seed()
        sync()
        work.cancelAllWork().result.get()
        work.pruneWork().result.get()
        runBlocking { backup.onAppBackground() }
        assertEquals("nothing changed since the sync", 0, queued())

        runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Neu") }
        backup.setEnabled(false)
        runBlocking { backup.onAppBackground() }
        assertEquals("switched off", 0, queued())

        backup.setEnabled(true)
        runBlocking { backup.onAppBackground() }
        assertEquals(1, queued())
        work.cancelAllWork().result.get()
    }

    @Test
    fun aDocumentArchiveRestoresOnItsOwn() {
        val ids = seed()
        sync()
        val archive = server.files.getValue("$root/docs/" + index().documents.first { it.id == ids[0] }.archive)
        freshApp(wipeFiles = true)
        val result = runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) }
        assertTrue(result is RestoreResult.Success)
        assertEquals(listOf(ids[0]), runBlocking { app.library.observeDocuments().first() }.map { it.id })
    }

    @Test
    fun permanentlyDeletedNotebooksLeaveTheServerOnlyAfterTheRetentionTime() {
        val ids = seed()
        sync()
        val gone = index().documents.first { it.id == ids[2] }
        runBlocking { app.library.deleteDocumentsPermanently(listOf(ids[2])) }
        assertEquals(SyncOutcome.Done, sync())
        // Marked as deleted, still restorable as a copy, left out of a full restore.
        val marked = index().documents.first { it.id == ids[2] }
        assertTrue(marked.deleted)
        assertNotNull(marked.deletedAt)
        assertEquals(2, index().liveDocuments.size)
        assertTrue(server.files.containsKey("$root/docs/${gone.archive}"))

        // The server's clock decides, not the device's.
        server.clockOffset = 29L * DAY
        assertEquals(SyncOutcome.Done, sync())
        assertTrue(server.files.containsKey("$root/docs/${gone.archive}"))
        server.clockOffset = 31L * DAY
        assertEquals(SyncOutcome.Done, sync())
        assertTrue(index().documents.none { it.id == ids[2] })
        assertFalse(server.files.containsKey("$root/docs/${gone.archive}"))
        assertEquals(2, server.list("$root/docs").size)
    }

    @Test
    fun aLibraryThatLostMostNotebooksAsksBeforeTouchingTheServer() {
        seed()
        sync()
        val before = server.snapshot()
        // The database was found damaged and the app started empty; the user writes one new note.
        freshApp()
        runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Neu") }
        assertEquals(SyncOutcome.Failed(ServerProblem.MANY_MISSING), sync())
        assertEquals(before.first.keys, server.files.keys)
        assertEquals(ServerProblem.MANY_MISSING, backup.status.value.problem)

        // Only when the user confirms are they marked deleted, and even then their archives stay.
        backup.allowMissing()
        assertEquals(SyncOutcome.Done, sync())
        val index = index()
        assertEquals(1, index.liveDocuments.size)
        assertEquals(3, index.documents.count { it.deleted })
        assertTrue(index.documents.all { server.files.containsKey("$root/docs/${it.archive}") })
    }

    @Test
    fun restoringAnOlderBackupKeepsNewerNotebooksOnTheServer() {
        val ids = seed()
        val older = exportFile()
        val newer = runBlocking { (1..2).map { app.library.createDocument(DocumentType.NOTEBOOK, "Später $it").id } }
        assertEquals(SyncOutcome.Done, sync())
        val result = runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(older), older.size.toLong()) }
        assertTrue(result is RestoreResult.Success)
        assertEquals(SyncOutcome.Done, sync())
        val index = index()
        assertEquals((ids + newer).sorted(), index.liveDocuments.map { it.id }.sorted())
        assertTrue(index.documents.all { server.files.containsKey("$root/docs/${it.archive}") })
    }

    @Test
    fun anotherDeviceIsDetectedNotOverwritten() {
        seed()
        sync()
        // Another device writes its own index into the same folder.
        val foreign = index().copy(writeId = "other-write", deviceId = "other-device", deviceName = "Pixel Tablet")
        server.files["$root/index.json"] = Json.encodeToString(RemoteIndex.serializer(), foreign).toByteArray()
        val before = server.snapshot()
        runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Neu") }
        assertEquals(SyncOutcome.Failed(ServerProblem.OTHER_DEVICE), sync())
        assertEquals(before.first.keys, server.files.keys)
        assertEquals(ServerProblem.OTHER_DEVICE, backup.status.value.problem)

        // The user decides this device continues.
        assertNull(runBlocking { backup.takeOver() })
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(4, index().documents.size)
    }

    @Test
    fun takingOverKeepsTheOtherDevicesNotebooks() {
        seed()
        sync()
        // The other device has a notebook this one never had.
        val theirs = index().documents.first().copy(id = "their-notebook", title = "Vokabeln", archive = "their-notebook-abc.zip")
        server.files["$root/docs/${theirs.archive}"] = server.files.getValue("$root/docs/" + index().documents.first().archive)
        val foreign = index().copy(writeId = "other-write", deviceId = "other-device", documents = index().documents + theirs)
        server.files["$root/index.json"] = Json.encodeToString(RemoteIndex.serializer(), foreign).toByteArray()
        assertEquals(SyncOutcome.Failed(ServerProblem.OTHER_DEVICE), sync())
        assertNull(runBlocking { backup.takeOver() })
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(SyncOutcome.Done, sync())
        val kept = index().documents.first { it.id == theirs.id }
        assertFalse(kept.deleted)
        assertTrue(server.files.containsKey("$root/docs/${theirs.archive}"))
    }

    @Test
    fun anEmptyLibraryNeverWipesTheServer() {
        seed()
        sync()
        val before = server.snapshot()
        freshApp(wipeFiles = true)
        assertEquals(SyncOutcome.Failed(ServerProblem.EMPTY_LIBRARY), sync())
        assertEquals(before.first.keys, server.files.keys)
    }

    @Test
    fun quotaAndPasswordProblemsAreReportedAndChangeNothing() {
        seed()
        server.quota = 1000
        assertEquals(SyncOutcome.Failed(ServerProblem.QUOTA), sync())
        assertFalse(server.files.containsKey("$root/index.json"))
        server.quota = null
        server.password = "changed"
        assertEquals(SyncOutcome.Failed(ServerProblem.WRONG_PASSWORD), sync())
        assertEquals(ServerProblem.WRONG_PASSWORD, backup.status.value.problem)
    }

    @Test
    fun aSyncInterruptedAtAnyRequestLeavesTheServerRestorable() {
        val ids = seed(documents = 4)
        assertEquals(SyncOutcome.Done, sync())
        val dumpA = dump()
        val serverA = server.snapshot()
        val stateFile = File(context.noBackupFilesDir, "server_backup_state.json")
        val stateA = stateFile.readBytes()

        // State B: one notebook changed, one deleted, one new, a folder renamed.
        runBlocking {
            val page = app.pages.getFirstPage(ids[0])!!
            writePage(app.files.pageFile(ids[0], page.id), 3, 123f)
            app.library.deleteDocumentsPermanently(listOf(ids[3]))
            app.library.createDocument(DocumentType.NOTEBOOK, "Neu")
            app.library.updateFolder(app.db.folderDao().getAll().first().id, name = "Mathematik")
        }
        val dumpB = dump()
        val fileB = exportFile()

        // How many requests the whole sync from A to B takes.
        server.restore(serverA)
        stateFile.writeBytes(stateA)
        freshBackupObject()
        val start = server.requests
        assertEquals(SyncOutcome.Done, sync())
        val total = server.requests - start

        for (n in 0 until total) {
            server.restore(serverA)
            stateFile.writeBytes(stateA)
            freshBackupObject()
            server.failAfter = server.requests + n
            val outcome = sync()
            server.failAfter = null
            // Only the clean-up after the index may fail without failing the sync.
            assertTrue("run $n: $outcome", outcome is SyncOutcome.Failed || outcome == SyncOutcome.Done)
            val stateAfterFailure = stateFile.readBytes()

            // Whatever is on the server restores to exactly A or exactly B.
            assertNull("run $n", restoreFromServer())
            val restored = dump()
            assertTrue("run $n restored neither A nor B", restored == dumpA || restored == dumpB)

            // Back to B, and the interrupted sync resumes.
            val back = runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(fileB), fileB.size.toLong()) }
            assertTrue(back is RestoreResult.Success)
            assertEquals(dumpB, dump())
            stateFile.writeBytes(stateAfterFailure)
            freshBackupObject()
            assertEquals("resume after $n", SyncOutcome.Done, sync())
            assertNull(restoreFromServer())
            assertEquals("resume after $n", dumpB, dump())
        }
        assertTrue("the sync took $total requests", total > 8)
    }

    private fun freshBackupObject() {
        backup = ServerBackup(app, FakeCipher(), server.client)
    }

    @Test
    fun anInterruptedSyncDoesNotUploadFinishedArchivesAgain() {
        seed(documents = 4)
        // Fail right after the first document archive was moved into place.
        server.failAfter = Int.MAX_VALUE
        val probe = sync()
        assertEquals(SyncOutcome.Done, probe)
        val firstMove = server.log.indexOfFirst { it.startsWith("MOVE $root/docs/") }
        server.restore(FakeWebDav().use { it.snapshot() })
        File(context.noBackupFilesDir, "server_backup_state.json").delete()
        freshBackupObject()
        server.log.clear()
        server.failAfter = server.requests + firstMove + 1
        assertTrue(sync() is SyncOutcome.Failed)
        val uploaded = server.list("$root/docs").filter { it.endsWith(".zip") }
        assertEquals(1, uploaded.size)
        server.failAfter = null
        server.log.clear()
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(0, puts("$root/docs/${uploaded.single()}"))
        assertEquals(4, index().documents.size)
    }

    @Test
    fun restoringFromTheServerEqualsRestoringAFileBackup() {
        for (seed in 1..3) {
            freshApp(wipeFiles = true)
            File(context.noBackupFilesDir, "server_backup_state.json").delete()
            server.restore(FakeWebDav().use { it.snapshot() })
            seed(Random(seed), documents = 2 + seed)
            val original = dump()
            val file = exportFile()
            assertEquals(SyncOutcome.Done, sync())

            freshApp(wipeFiles = true)
            assertNull(restoreFromServer())
            val fromServer = dump()

            freshApp(wipeFiles = true)
            val result = runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(file), file.size.toLong()) }
            assertTrue(result is RestoreResult.Success)
            val fromFile = dump()

            assertEquals("seed $seed", original, fromServer)
            assertEquals("seed $seed", fromFile, fromServer)
        }
    }

    @Test
    fun theRestoreListDescribesTheServer() {
        seed()
        sync()
        val remote = runBlocking { backup.loadRemote().getOrThrow() }
        assertEquals(3, remote.index.documents.size)
        assertTrue(remote.index.size > 20_000)
        server.files.remove("$root/index.json")
        assertEquals(ServerProblem.NO_BACKUP, runBlocking { backup.problemOf(backup.loadRemote().exceptionOrNull()!!) })
    }

    @Test
    fun thePasswordNeverLeavesItsEncryptedStore() {
        seed()
        sync()
        runBlocking { backup.testConnection(server.url, "anna", server.password, "BetterNotes-Backup") }
        val password = server.password.toByteArray()
        fun ByteArray.contains(needle: ByteArray) = (0..size - needle.size).any { i -> needle.indices.all { this[i + it] == needle[it] } }
        assertTrue(ShadowLog.getLogs().none { it.msg.orEmpty().contains(server.password) || it.throwable?.message.orEmpty().contains(server.password) })
        server.files.forEach { (name, bytes) -> assertFalse(name, bytes.contains(password)) }
        // Archives are compressed: look inside them too.
        server.files.filterKeys { it.endsWith(".zip") }.forEach { (name, bytes) ->
            java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    zip.nextEntry ?: break
                    assertFalse(name, zip.readBytes().contains(password))
                }
            }
        }
        assertFalse(File(context.noBackupFilesDir, "server_backup_state.json").readBytes().contains(password))
        assertFalse(File(context.filesDir, "server_backup.json").readBytes().contains(password))
        val file = exportFile()
        java.util.zip.ZipInputStream(ByteArrayInputStream(file)).use { zip ->
            while (true) {
                zip.nextEntry ?: break
                assertFalse(zip.readBytes().contains(password))
            }
        }
    }

    @Test
    fun aPasswordThatCannotBeDecryptedIsAskedForAgain() {
        seed()
        // Another device's cipher (a device transfer): the stored password is unreadable here.
        val elsewhere = ServerBackup(app, object : de.finnbusse.betternotes.feature.settings.backup.SecretCipher {
            override fun encrypt(plain: ByteArray) = plain
            override fun decrypt(data: ByteArray): ByteArray? = null
        }, server.client)
        assertTrue(elsewhere.status.value.passwordUnreadable)
        assertEquals(SyncOutcome.Failed(ServerProblem.PASSWORD_NEEDED), runBlocking { elsewhere.sync() })
    }

    @Test
    fun testConnectionNamesTheProblem() = runBlocking {
        val folder = "BetterNotes-Backup"
        assertNull(backup.testConnection(server.url, "anna", server.password, folder).problem)
        assertFalse(server.files.keys.any { it.contains(".betternotes-check") })
        assertEquals(ServerProblem.WRONG_PASSWORD, backup.testConnection(server.url, "anna", "nope", folder).problem)
        assertEquals(ServerProblem.ADDRESS_NOT_FOUND, backup.testConnection("https://nowhere.example/", "anna", server.password, folder).problem)
        assertEquals(ServerProblem.INSECURE, backup.testConnection("http://localhost/", "anna", server.password, folder).problem)
        server.plainPages += "/plain"
        assertEquals(ServerProblem.NO_WEBDAV, backup.testConnection("https://localhost:${server.port}/plain/", "anna", server.password, folder).problem)
        server.forbidWrites = true
        assertEquals(ServerProblem.NO_PERMISSION, backup.testConnection(server.url, "anna", server.password, folder).problem)
        server.forbidWrites = false
        server.quota = 1
        assertEquals(ServerProblem.QUOTA, backup.testConnection(server.url, "anna", server.password, folder).problem)
        server.quota = null

        // IServ: the new form (webdav.<domain>) is missing here; the older /webdav/ form answers.
        server.unknownHosts += "webdav.localhost"
        val iserv = backup.testConnection("", "anna", server.password, "Files/BetterNotes-Backup", iservDomain = "localhost:${server.port}")
        assertNull(iserv.problem)
        assertEquals("https://localhost:${server.port}/webdav/", iserv.address)
        assertTrue("/webdav/Files/BetterNotes-Backup" in server.dirs)
    }
}
