package de.finnbusse.betternotes.feature.settings

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageHealth
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.ArchiveInput
import de.finnbusse.betternotes.feature.settings.backup.BackupContent
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.BackupManifest
import de.finnbusse.betternotes.feature.settings.backup.RestoreFailure
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.settings.backup.SyncState
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Backups that are cut off, page files the storage no longer gives back, and restores that are
 * interrupted: on the real database file and with real page files (`docs/DATA-SAFETY.md`).
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class BackupIntegrityTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app = AppContainer(context)
    private val backup = BackupManager(app)
    private val filesDir: File get() = app.files.docsRoot.parentFile!!

    @After
    fun tearDown() {
        app.scope.cancel()
        app.db.close()
    }

    /** A notebook with [strokes] strokes on its only page. */
    private fun notebook(title: String, strokes: Int = 1): Pair<String, String> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        val page = app.pages.getFirstPage(doc.id)!!
        write(doc.id, page.id, strokes)
        doc.id to page.id
    }

    private fun write(docId: String, pageId: String, strokes: Int) {
        RealInk.fill(app, docId, pageId) { handle ->
            repeat(strokes) { RealInk.scribble(handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 100f + 40f * it) }
        }
        runBlocking { app.pageStore.awaitClosed() }
    }

    private fun strokes(docId: String, pageId: String): Int = runBlocking {
        app.pageStore.withPage(docId, pageId) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) }
    }

    private fun export(): ByteArray = ByteArrayOutputStream().also { runBlocking { backup.exportTo(it) } }.toByteArray()

    private fun restore(archive: ByteArray): RestoreResult = runBlocking { backup.restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) }

    private fun entries(zip: ByteArray): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                result[entry.name] = input.readBytes()
            }
        }
        return result
    }

    /** Where the local header of the entry [name] starts in [zip]. */
    private fun headerOf(zip: ByteArray, name: String): Int {
        val wanted = name.toByteArray()
        return (0..zip.size - 30 - wanted.size).first { at ->
            zip[at] == 'P'.code.toByte() && zip[at + 1] == 'K'.code.toByte() && zip[at + 2] == 3.toByte() && zip[at + 3] == 4.toByte() &&
                wanted.indices.all { zip[at + 30 + it] == wanted[it] }
        }
    }

    private fun titles(): List<String> = runBlocking { app.db.safetyDao().getDocumentIds().map { app.library.getDocument(it)!!.title }.sorted() }

    // ------------------------------------------------------------------ backups cut short

    @Test
    fun aBackupThatEndsBetweenTwoEntriesIsRefusedAndTheLibraryStays() {
        val (docId, pageId) = notebook("Physik", strokes = 2)
        val archive = export()
        val names = entries(archive).keys.toList()
        assertTrue(names.size >= 8)
        write(docId, pageId, 1) // the library goes on after the backup was made
        val now = strokes(docId, pageId)

        val centralDirectory = archive.indices.first { at ->
            at + 4 <= archive.size && archive[at] == 'P'.code.toByte() && archive[at + 1] == 'K'.code.toByte() && archive[at + 2] == 1.toByte() && archive[at + 3] == 2.toByte()
        }
        val cuts = names.drop(1).map { headerOf(archive, it) } + centralDirectory + (archive.size - 22) + (archive.size - 1)
        for (cut in cuts) {
            assertEquals("cut at $cut of ${archive.size}", RestoreResult.Failed(RestoreFailure.CORRUPT), restore(archive.copyOf(cut)))
            assertEquals("the library is as it was", now, strokes(docId, pageId))
        }
        assertFalse(File(filesDir, "docs.bak").exists())
        assertTrue("the whole file is still accepted", restore(archive) is RestoreResult.Success)
        assertEquals(2, strokes(docId, pageId))
    }

    @Test
    fun aBackupWithFewerFilesThanItsManifestSaysIsRefused() {
        val (docId, pageId) = notebook("Physik")
        val archive = export()
        val all = entries(archive)
        val manifest = Json { ignoreUnknownKeys = true }.decodeFromString(BackupManifest.serializer(), all.getValue("manifest.json").decodeToString())
        assertEquals(all.keys.count { it.startsWith("files/") }, manifest.files)
        fun rebuilt(keep: (String) -> Boolean, manifestText: (String) -> String = { it }) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                for ((name, bytes) in all) {
                    if (!keep(name)) continue
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(if (name == "manifest.json") manifestText(bytes.decodeToString()).toByteArray() else bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val page = "files/docs/$docId/pages/$pageId.bnp"
        assertEquals(RestoreResult.Failed(RestoreFailure.CORRUPT), restore(rebuilt({ it != page })))
        // Archives of 1.0 and 1.1 do not say how many files they hold.
        val older = rebuilt({ true }) { it.replace(Regex(""","files":\d+"""), "") }
        assertFalse(entries(older).getValue("manifest.json").decodeToString().contains("\"files\""))
        assertTrue(restore(older) is RestoreResult.Success)
    }

    @Test
    fun theRecordAtTheEndOfAnArchiveCountsItsEntries() {
        fun zip(entries: Int, comment: String? = null) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                comment?.let(zip::setComment)
                repeat(entries) { zip.putNextEntry(ZipEntry("$it")); zip.closeEntry() }
            }
        }.toByteArray()
        fun declared(bytes: ByteArray) = ArchiveInput(ByteArrayInputStream(bytes)).declaredEntries()
        assertEquals(3L, declared(zip(3)))
        assertEquals(3L, declared(zip(3, comment = "Sicherung ".repeat(6000))))
        assertEquals("more than the old record can count", 70_000L, declared(zip(70_000)))
        assertEquals(null, declared(zip(3).copyOf(200)))
        assertEquals(null, declared(ByteArray(0)))
        assertEquals(null, declared(ByteArray(200_000)))
    }

    @Test
    fun aBackupWithADamagedEntryHeaderIsRefused() {
        val (docId, pageId) = notebook("Physik")
        val archive = export()
        archive[headerOf(archive, "files/docs/$docId/pages/$pageId.bnp")] = 0
        assertEquals(RestoreResult.Failed(RestoreFailure.CORRUPT), restore(archive))
        assertEquals(1, strokes(docId, pageId))
    }

    // ----------------------------------------------------------- files that cannot be read

    /** Every read of [file] fails with an I/O error from now on, as on failing storage. */
    private fun breakStorageUnder(file: File, page: Boolean = true) {
        file.delete()
        Files.createSymbolicLink(file.toPath(), Paths.get("/proc/self/mem"))
        if (page) assertEquals(NativeEngine.FILE_UNREADABLE, NativeEngine.pageFileCheck(file.path, true))
    }

    @Test
    fun onePageThatCannotBeReadDoesNotStopTheBackup() {
        val (physics, physicsPage) = notebook("Physik")
        write(physics, physicsPage, 1) // now there is a previous generation with one stroke
        val (maths, mathsPage) = notebook("Mathe", strokes = 3)
        breakStorageUnder(app.files.pageFile(physics, physicsPage))

        val out = ByteArrayOutputStream()
        val content = runBlocking { backup.exportTo(out) }
        assertEquals("the result names the notebook", listOf("Physik"), content.incomplete)
        val archive = out.toByteArray()
        val files = entries(archive).keys
        assertFalse("files/docs/$physics/pages/$physicsPage.bnp" in files)
        assertTrue("its previous generation is taken", "files/docs/$physics/pages/$physicsPage.bnp.prev" in files)

        assertTrue(restore(archive) is RestoreResult.Success)
        assertEquals(3, strokes(maths, mathsPage))
        assertEquals("the page is back as it was one save earlier", 1, strokes(physics, physicsPage))
    }

    @Test
    fun aPageThatCannotBeReadAtAllIsRestoredAsDamagedNotAsEmpty() {
        val (physics, physicsPage) = notebook("Physik")
        val (maths, _) = notebook("Mathe")
        breakStorageUnder(app.files.pageFile(physics, physicsPage))
        val recording = app.files.audioFile(maths, "rec.m4a").apply { writeText("audio") }
        breakStorageUnder(recording, page = false)

        val out = ByteArrayOutputStream()
        val content = runBlocking { backup.exportTo(out) }
        assertEquals(listOf("Mathe", "Physik"), content.incomplete.sorted())
        val archive = entries(out.toByteArray())
        assertEquals(0, archive.getValue("files/docs/$physics/pages/$physicsPage.bnp").size)
        assertFalse("files/docs/$maths/audio/rec.m4a" in archive.keys)

        assertTrue(restore(out.toByteArray()) is RestoreResult.Success)
        val page = app.pageStore.acquire(physics, physicsPage, allowReadOnly = true)
        try {
            assertEquals("not an empty page that looks healthy", PageHealth.DAMAGED, page.health)
            assertTrue(page.readOnly)
        } finally {
            app.pageStore.release(page)
        }
    }

    @Test
    fun aHealthyLibraryIsReportedComplete() {
        val (docId, pageId) = notebook("Physik")
        write(docId, pageId, 1)
        val content = runBlocking { backup.exportTo(ByteArrayOutputStream()) }
        assertEquals(BackupContent(allSaved = true, incomplete = emptyList()), content)
    }

    @Test
    fun aDamagedPageIsArchivedAsItIsAndNamed() {
        val (docId, pageId) = notebook("Physik")
        val file = app.files.pageFile(docId, pageId)
        file.writeBytes(file.readBytes().also { it[it.size - 10] = (it[it.size - 10].toInt() xor 0x20).toByte() })
        val out = ByteArrayOutputStream()
        assertEquals(listOf("Physik"), runBlocking { backup.exportTo(out) }.incomplete)
        assertArrayEquals(file.readBytes(), entries(out.toByteArray()).getValue("files/docs/$docId/pages/$pageId.bnp"))
    }

    // ------------------------------------------------------------- interrupted restores

    /** The state after the restore's transaction committed and the process died before anything was cleaned up. */
    private fun killedAfterTheCommit(token: String = "t-1") {
        val db = app.db.openHelper.writableDatabase
        db.execSQL("CREATE TABLE IF NOT EXISTS `restore_marker` (token TEXT NOT NULL)")
        db.execSQL("DELETE FROM `restore_marker`")
        db.execSQL("INSERT INTO `restore_marker` (token) VALUES (?)", arrayOf<Any>(token))
        File(filesDir, "docs.bak/old/pages").mkdirs()
        File(filesDir, "docs.bak/old/pages/p.bnp").writeText("old")
        File(filesDir, "restore.journal").writeText("{\"token\":\"$token\"}")
    }

    @Test
    fun aRestoreFinishedAtTheNextStartTellsTheServerBackup() {
        notebook("Physik")
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val stateFile = File(context.noBackupFilesDir, "server_backup_state.json")
        stateFile.parentFile!!.mkdirs()
        stateFile.writeText(json.encodeToString(SyncState.serializer(), SyncState(deviceId = "this-device", base = mapOf("a" to "a-1.zip"), uploaded = mapOf("b-1.zip" to 5L))))
        killedAfterTheCommit()

        runBlocking { BackupManager(app).recoverInterruptedRestore() }

        assertFalse(File(filesDir, "docs.bak").exists())
        assertFalse(File(filesDir, "restore.journal").exists())
        val state = json.decodeFromString(SyncState.serializer(), stateFile.readText())
        assertEquals("notebooks the restored library lacks were not deleted by the user", emptyMap<String, String>(), state.base)
        assertEquals("a sync that planned from the old library notices", 1, state.libraryGeneration)
        assertEquals("this-device", state.deviceId)
    }

    @Test
    fun theRestoreIsNotOverUntilTheServerBackupKnowsOfIt() {
        notebook("Physik")
        killedAfterTheCommit()
        // What the server backup remembers cannot be written now (a full disk, say).
        val stateFile = File(context.noBackupFilesDir, "server_backup_state.json")
        File(stateFile, "in-the-way").mkdirs()

        assertFalse(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        assertTrue("the next start has to come back to it", File(filesDir, "restore.journal").exists())

        stateFile.deleteRecursively()
        assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        assertFalse(File(filesDir, "restore.journal").exists())
        val state = Json { ignoreUnknownKeys = true }.decodeFromString(SyncState.serializer(), stateFile.readText())
        assertEquals(1, state.libraryGeneration)
    }

    @Test
    fun thePreviousFilesStayWhileTheRestoredTablesCouldStillBeLost() {
        val (docId, pageId) = notebook("Physik", strokes = 2)
        val archive = export()
        killedAfterTheCommit()
        // The commit is only in the log, and somebody reads what was there before it.
        val db = app.db.openHelper.writableDatabase
        db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        val reader = SQLiteDatabase.openDatabase(db.path!!, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
        reader.beginTransactionReadOnly()
        reader.rawQuery("SELECT COUNT(*) FROM documents", null).use { it.moveToFirst() }
        db.execSQL("UPDATE documents SET title = title || '!'")

        runBlocking { BackupManager(app).recoverInterruptedRestore() }
        assertTrue(File(filesDir, "docs.bak/old/pages/p.bnp").exists())
        assertTrue(File(filesDir, "restore.journal").exists())
        // Another restore must not overwrite them either.
        assertEquals(RestoreResult.Failed(RestoreFailure.IO), restore(archive))
        assertTrue(File(filesDir, "docs.bak/old/pages/p.bnp").exists())

        reader.endTransaction()
        reader.close()
        runBlocking { BackupManager(app).recoverInterruptedRestore() }
        assertFalse(File(filesDir, "docs.bak").exists())
        assertFalse(File(filesDir, "restore.journal").exists())
        assertEquals(2, strokes(docId, pageId))
    }

    @Test
    fun renamesAPowerCutTookBackAreRepeatedAtTheNextStart() {
        val (docId, pageId) = notebook("Physik", strokes = 2)
        // The tables of the restore are on disk, its renames are not: the restored files are still
        // in the staging folder and the old ones in place.
        killedAfterTheCommit()
        File(filesDir, "docs.bak").deleteRecursively()
        val staged = File(filesDir, "restore-staging/files")
        staged.mkdirs()
        assertTrue(app.files.docsRoot.renameTo(File(staged, "docs")))
        assertTrue(app.files.stickersDir.renameTo(File(staged, "stickers")))
        File(filesDir, "docs/old/pages").mkdirs()
        File(filesDir, "docs/old/pages/p.bnp").writeText("old")

        runBlocking { BackupManager(app).recoverInterruptedRestore() }

        assertEquals("the restored ink is there", 2, strokes(docId, pageId))
        assertFalse(File(filesDir, "docs/old").exists())
        assertFalse(File(filesDir, "docs.bak").exists())
        assertFalse(File(filesDir, "restore-staging").exists())
        assertNotNull(titles().single { it == "Physik" })
    }

    /** The state after a crash between the swap of the files and the commit: [current] holds the restored files. */
    private fun killedBeforeTheCommit(current: () -> Unit) {
        assertTrue(app.files.docsRoot.renameTo(File(filesDir, "docs.bak")))
        current()
        File(filesDir, "restore.journal").writeText("{\"token\":\"never-committed\"}")
    }

    @Test
    fun aPageOpenedBeforeTheRollBackNeverOverwritesThePreviousOne() {
        val (docId, pageId) = notebook("Physik", strokes = 1)
        val older = app.files.pageFile(docId, pageId).readBytes()
        write(docId, pageId, 3)
        killedBeforeTheCommit { app.files.pageFile(docId, pageId).writeBytes(older) }

        // Somebody opened the page of the backup before the roll-back got to it.
        val page = app.pageStore.acquire(docId, pageId)
        RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 500f)
        app.pageStore.markChanged(page)
        assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        runCatching { RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 540f) }
        app.pageStore.markChanged(page)
        runBlocking { app.pageStore.flushAll() }
        app.pageStore.release(page)
        runBlocking { app.pageStore.awaitClosed() }
        assertEquals(4, strokes(docId, pageId))
    }

    @Test
    fun aRestoreThatFailsDropsPagesOpenedDuringTheSwap() {
        val (docId, pageId) = notebook("Physik", strokes = 1)
        val archive = export()
        write(docId, pageId, 3)
        // The tables cannot be replaced; meanwhile another window opened the page of the backup.
        app.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER no_restore BEFORE DELETE ON documents BEGIN SELECT RAISE(ABORT, 'no'); END")
        val manager = BackupManager(app)
        var opened: de.finnbusse.betternotes.core.engine.EnginePage? = null
        manager.onSwapped = { opened = app.pageStore.acquire(docId, pageId) }
        assertTrue(runBlocking { manager.restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) } is RestoreResult.Failed)
        assertFalse(app.pageStore.isOpen(pageId))
        app.pageStore.markChanged(opened!!)
        runBlocking { app.pageStore.flushAll() }
        assertEquals(4, strokes(docId, pageId))
        assertEquals(LibraryState.READY, app.libraryState.value)
    }

    @Test
    fun foldersThatAppearDuringTheRollBackDoNotStandInItsWay() {
        val (docId, pageId) = notebook("Physik", strokes = 2)
        killedBeforeTheCommit {
            for (i in 0 until 1500) File(filesDir, "docs/restored-$i/pages").apply { mkdirs() }.resolve("p.bnp").writeText("x")
        }
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        val thread = kotlin.concurrent.thread { while (!stop.get()) runCatching { app.files.pagesDir(docId) } }
        try {
            assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        } finally {
            stop.set(true)
            thread.join()
        }
        assertEquals(2, strokes(docId, pageId))
        assertFalse(File(filesDir, "docs.bak").exists())
        assertFalse(File(filesDir, "docs/restored-1").exists())
        assertFalse(File(filesDir, "restore.journal").exists())
    }

    @Test
    fun theLibraryStaysClosedUntilARollBackWorkedAndNothingWrittenSinceIsLost() {
        val (docId, pageId) = notebook("Physik", strokes = 2)
        runBlocking { app.pages.addPage(docId) }
        val second = runBlocking { app.pages.getPages(docId)[1].id }
        val new = File(context.cacheDir, "new.bnp").apply { writeBytes(app.files.pageFile(docId, pageId).readBytes()) }
        killedBeforeTheCommit { File(filesDir, "docs/restored/pages").apply { mkdirs() }.resolve("p.bnp").writeText("x") }

        val fresh = AppContainer(context, app.db)
        assertEquals("nobody opens a page before it is over", LibraryState.RECOVERING, fresh.libraryState.value)
        val manager = BackupManager(fresh)
        manager.rename = { _, _ -> false }
        assertFalse(runBlocking { manager.recoverInterruptedRestore() })
        assertEquals(LibraryState.BLOCKED, fresh.libraryState.value)
        assertTrue(File(filesDir, "docs.bak/$docId/pages/$pageId.bnp").exists())

        // An earlier version of the app let the user go on like this for a day.
        Thread.sleep(20)
        new.copyTo(app.files.pageFile(docId, second))
        app.files.pageFile(docId, pageId).writeText("written since")
        manager.rename = File::renameTo
        assertTrue(runBlocking { manager.recoverInterruptedRestore() })
        assertEquals(LibraryState.READY, fresh.libraryState.value)
        assertEquals(2, strokes(docId, pageId))
        assertEquals("a page written since", 2, strokes(docId, second))
        assertTrue("both versions of a page stay", app.files.pageFiles(docId, pageId).any { it.readBytes().decodeToString() == "written since" })
        assertFalse(File(filesDir, "docs/restored").exists())
        assertTrue(filesDir.list()!!.none { it.startsWith("docs.") || it.startsWith("restore") })
    }

    @Test
    fun aRestoreFinishedAtTheNextStartBringsItsSettings() {
        notebook("Physik")
        killedAfterTheCommit()
        val staging = File(filesDir, "restore-staging").apply { mkdirs() }
        File(staging, "settings.json").writeText("""{"app":{"displayName":"Ada"}}""")
        assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        assertEquals("Ada", runBlocking { withTimeout(10_000) { app.settings.settings.first { it.displayName.isNotEmpty() } } }.displayName)
        assertFalse(staging.exists())
    }

    @Test
    fun leftoversOfAnOldRestoreAreRemovedUnlessSomethingInThemIsMissed() {
        val (docId, pageId) = notebook("Physik", strokes = 2)
        File(filesDir, "docs.bak/old/pages").apply { mkdirs() }.resolve("p.bnp").writeText("old")
        runBlocking { BackupManager(app).recoverInterruptedRestore() }
        assertFalse(File(filesDir, "docs.bak").exists())
        // The only copy of a page that is in the library: never deleted.
        File(filesDir, "docs.bak/$docId/pages").mkdirs()
        assertTrue(app.files.pageFile(docId, pageId).renameTo(File(filesDir, "docs.bak/$docId/pages/$pageId.bnp")))
        runBlocking { BackupManager(app).recoverInterruptedRestore() }
        assertTrue(File(filesDir, "docs.bak/$docId/pages/$pageId.bnp").exists())
    }
}
