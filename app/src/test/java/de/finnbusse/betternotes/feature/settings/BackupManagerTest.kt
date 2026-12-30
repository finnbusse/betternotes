package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreFailure
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BackupManagerTest {
    private lateinit var app: AppContainer
    private lateinit var backup: BackupManager

    @Before
    fun setUp() {
        app = testContainer()
        backup = BackupManager(app)
    }

    @After
    fun tearDown() {
        app.db.close()
    }

    /** A small library: folder, two documents with page files, a tag, an asset, a sticker, index rows. */
    private fun seed(): Pair<String, String> = runBlocking {
        val folder = app.library.createFolder("Uni", colorIndex = 3)
        val math = app.library.createDocument(DocumentType.NOTEBOOK, "Analysis II", folder.id, coverColor = 5)
        val board = app.library.createDocument(DocumentType.WHITEBOARD, "Ideen")
        app.library.setFavorite(math.id, true)
        val tag = app.library.createTag("Klausur", 2)
        app.library.setDocumentTags(math.id, listOf(tag.id))
        val page = app.pages.getFirstPage(math.id)!!
        app.files.pageFile(math.id, page.id).writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        app.files.assetFile(math.id, "scan.png").writeBytes(ByteArray(2048) { (it % 251).toByte() })
        File(app.files.stickersDir, "smile.png").writeText("sticker")
        app.search.setPageText(math.id, page.id, SearchKind.HANDWRITING, "Die Ableitung von Sinus ist Kosinus")
        math.id to board.id
    }

    private fun export(): ByteArray = runBlocking {
        val out = ByteArrayOutputStream()
        backup.exportTo(out)
        out.toByteArray()
    }

    private fun entries(zip: ByteArray): List<String> {
        val names = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            while (true) names += (input.nextEntry ?: break).name
        }
        return names
    }

    @Test
    fun archiveContainsManifestTablesAndFiles() {
        val (mathId, _) = seed()
        val names = entries(export())
        assertEquals("manifest.json", names.first())
        assertTrue("db/documents.json" in names)
        assertTrue("db/search_index.json" in names)
        assertTrue(names.none { it.startsWith("db/search_index_") || it.contains("room_master") || it.contains("android_metadata") })
        assertTrue("files/docs/$mathId/assets/scan.png" in names)
        assertTrue("files/stickers/smile.png" in names)
        assertTrue("settings.json" in names)
    }

    @Test
    fun roundTripRestoresDatabaseAndFiles() = runBlocking {
        val (mathId, boardId) = seed()
        val page = app.pages.getFirstPage(mathId)!!
        val archive = export()

        // Change everything afterwards: delete, rename, add – the restore must bring the snapshot back.
        app.library.deleteDocumentsPermanently(listOf(mathId))
        app.library.renameDocument(boardId, "Umbenannt")
        val stray = app.library.createDocument(DocumentType.NOTEBOOK, "Später erstellt")
        app.files.pageFile(stray.id, "p").writeText("later")
        File(app.files.stickersDir, "smile.png").delete()

        var last = 0f
        val result = backup.restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) { last = it }
        assertTrue(result is RestoreResult.Success)
        assertEquals(2, (result as RestoreResult.Success).manifest.documents)
        assertEquals(1f, last, 0.001f)

        val documents = app.library.observeDocuments().first()
        assertEquals(setOf("Analysis II", "Ideen"), documents.map { it.title }.toSet())
        val math = documents.first { it.id == mathId }
        assertTrue(math.favorite)
        assertEquals(5, math.coverColor)
        assertEquals("Uni", app.library.getFolder(math.folderId!!)?.name)
        assertEquals(listOf("Klausur"), app.library.observeTagsForDocument(mathId).first().map { it.name })
        assertEquals(page, app.pages.getFirstPage(mathId))
        assertEquals(0f, app.pages.getFirstPage(boardId)!!.width, 0f)

        assertTrue(byteArrayOf(1, 2, 3, 4, 5).contentEquals(app.files.pageFile(mathId, page.id).readBytes()))
        assertEquals(2048, app.files.assetFile(mathId, "scan.png").length().toInt())
        assertEquals("sticker", File(app.files.stickersDir, "smile.png").readText())
        assertFalse(File(app.files.docsRoot, stray.id).exists())

        val hits = app.search.search("Ableitung")
        assertEquals(listOf(mathId), hits.map { it.document.id })
        assertNull(app.library.getDocument(stray.id))
        // Nothing of the swap is left behind.
        val leftovers = app.files.docsRoot.parentFile!!.list().orEmpty().filter { it.endsWith(".bak") || it.startsWith("restore") }
        assertEquals(emptyList<String>(), leftovers)
    }

    @Test
    fun foreignZipIsRejectedAndLibraryUntouched() = runBlocking {
        val (mathId, _) = seed()
        val foreign = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("hello.txt"))
                zip.write("hi".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        assertEquals(RestoreResult.Failed(RestoreFailure.NOT_A_BACKUP), backup.restoreFrom(ByteArrayInputStream(foreign)))
        assertEquals(RestoreResult.Failed(RestoreFailure.NOT_A_BACKUP), backup.restoreFrom(ByteArrayInputStream("not a zip".toByteArray())))
        assertNotNull(app.library.getDocument(mathId))
        assertTrue(app.files.assetFile(mathId, "scan.png").exists())
    }

    @Test
    fun damagedBackupKeepsTheCurrentLibrary() = runBlocking {
        val (mathId, _) = seed()
        val archive = export()
        // Same archive, but a table dump that is not valid JSON.
        val damaged = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                ZipInputStream(ByteArrayInputStream(archive)).use { input ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        zip.putNextEntry(ZipEntry(entry.name))
                        if (entry.name == "db/pages.json") zip.write("[{\"id\": ".toByteArray()) else input.copyTo(zip)
                        zip.closeEntry()
                    }
                }
            }
        }.toByteArray()
        app.library.renameDocument(mathId, "Noch da")

        assertEquals(RestoreResult.Failed(RestoreFailure.CORRUPT), backup.restoreFrom(ByteArrayInputStream(damaged)))
        assertEquals("Noch da", app.library.getDocument(mathId)?.title)
        assertTrue(app.files.assetFile(mathId, "scan.png").exists())
        assertEquals("sticker", File(app.files.stickersDir, "smile.png").readText())
    }

    @Test
    fun rowsBreakingTheSchemaRollBackFilesAndTables() = runBlocking {
        val (mathId, _) = seed()
        val archive = export()
        // Valid JSON, but pages reference a document that is not part of the backup: the
        // transaction fails at commit and everything must be put back.
        val broken = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                ZipInputStream(ByteArrayInputStream(archive)).use { input ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        zip.putNextEntry(ZipEntry(entry.name))
                        if (entry.name == "db/documents.json") zip.write("[]".toByteArray()) else input.copyTo(zip)
                        zip.closeEntry()
                    }
                }
            }
        }.toByteArray()

        val result = backup.restoreFrom(ByteArrayInputStream(broken))
        assertTrue(result is RestoreResult.Failed)
        assertEquals("Analysis II", app.library.getDocument(mathId)?.title)
        assertTrue(app.files.assetFile(mathId, "scan.png").exists())
        assertFalse(File(app.files.docsRoot.parentFile, "docs.bak").exists())
        assertFalse(File(app.files.docsRoot.parentFile, "restore.journal").exists())
    }

    @Test
    fun interruptedRestoreIsRolledBackOnNextStart() = runBlocking {
        val (mathId, _) = seed()
        val filesDir = app.files.docsRoot.parentFile!!
        // State after a crash between the file swap and the database commit.
        app.files.docsRoot.renameTo(File(filesDir, "docs.bak"))
        File(filesDir, "docs").mkdirs()
        File(filesDir, "docs/half-restored.txt").writeText("x")
        File(filesDir, "restore.journal").writeText("{\"contentHash\":\"does-not-match\"}")

        backup.recoverInterruptedRestore()

        assertTrue(app.files.assetFile(mathId, "scan.png").exists())
        assertFalse(File(filesDir, "docs/half-restored.txt").exists())
        assertFalse(File(filesDir, "restore.journal").exists())
        assertFalse(File(filesDir, "docs.bak").exists())
    }

    @Test
    fun interruptedRestoreOfTheSameLibraryIsRolledBackAlthoughIdsMatch() = runBlocking {
        val (mathId, boardId) = seed()
        val filesDir = app.files.docsRoot.parentFile!!
        // The backup holds the same ids, so an id hash cannot tell committed from not committed.
        val ids = (listOf(mathId, boardId) + app.pages.getPages(mathId).map { it.id } + app.pages.getPages(boardId).map { it.id }).sorted()
        val digest = MessageDigest.getInstance("SHA-256")
        ids.forEach { digest.update(it.toByteArray()); digest.update(0) }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        app.files.docsRoot.renameTo(File(filesDir, "docs.bak"))
        File(filesDir, "docs").mkdirs()
        File(filesDir, "docs/half-restored.txt").writeText("x")
        File(filesDir, "restore.journal").writeText("{\"contentHash\":\"$hash\",\"token\":\"t-1\"}")

        backup.recoverInterruptedRestore()

        assertTrue("the previous library is back", app.files.assetFile(mathId, "scan.png").exists())
        assertFalse(File(filesDir, "docs/half-restored.txt").exists())
        assertFalse(File(filesDir, "restore.journal").exists())
    }

    @Test
    fun recoveryDoesNotTouchARestoreThatIsStillRunning() = runBlocking {
        seed()
        val filesDir = app.files.docsRoot.parentFile!!
        app.files.docsRoot.renameTo(File(filesDir, "docs.bak"))
        File(filesDir, "docs").mkdirs()
        File(filesDir, "restore.journal").writeText("{\"token\":\"running\"}")
        app.restoreLock.lock()
        // A second window starts while the first one restores.
        val second = launch(Dispatchers.Default) { BackupManager(app).recoverInterruptedRestore() }
        delay(500)
        second.cancelAndJoin()
        app.restoreLock.unlock()
        assertTrue(File(filesDir, "docs.bak").exists())
        assertTrue(File(filesDir, "restore.journal").exists())
    }

    @Test
    fun recoveryIsNotSkippedBecauseSomebodyElseIsBusyWithTheLibrary() = runBlocking {
        val (mathId, _) = seed()
        val filesDir = app.files.docsRoot.parentFile!!
        app.files.docsRoot.renameTo(File(filesDir, "docs.bak"))
        File(filesDir, "docs").mkdirs()
        File(filesDir, "restore.journal").writeText("{\"token\":\"never-committed\"}")
        // The indexer or a backup got the lock first: it is their turn, then recovery runs.
        app.restoreLock.lock()
        val recovery = async(Dispatchers.Default) { BackupManager(app).recoverInterruptedRestore() }
        delay(200)
        app.restoreLock.unlock()
        assertTrue(withTimeout(20_000) { recovery.await() })
        assertTrue("the previous library is back", app.files.assetFile(mathId, "scan.png").exists())
        assertFalse(File(filesDir, "restore.journal").exists())
    }

    @Test
    fun fileNameAndStorage() = runBlocking {
        seed()
        assertTrue(backup.suggestedFileName(0L).matches(Regex("BetterNotes-Backup-\\d{4}-\\d{2}-\\d{2}\\.zip")))
        assertTrue(backup.storageUsed() >= 2048)
    }

    /** The system starts the process for a backup: what is in memory are the defaults until the settings were read. */
    @Test
    fun aBackupHasTheSettingsOnDiskAlsoRightAfterTheStart() {
        runBlocking { app.settings.update { it.copy(displayName = "Kim") } }
        val started = AppContainer(app.context, app.db)
        started.scope.cancel() // nobody reads them in the background
        assertEquals("", started.settings.settings.value.displayName)
        assertTrue("Kim" in BackupManager(started).settingsJson())
    }

    /**
     * A backup may come to a version before 1.5: a chosen paper is also where that one looks for
     * it. Where nobody chose any, it reads what was delivered then, and 1.5 its own standards.
     */
    @Test
    fun aBackupSaysThePaperForEarlierVersionsToo() {
        runBlocking { app.settings.update { it.copy(displayName = "Kim") } }
        assertTrue("\"defaultTemplate\":\"RULED\"" in backup.settingsJson())
        val untouched = export()
        runBlocking { app.settings.update { it.withDefaultPaper(it.paper.spec(PaperPattern.CORNELL).copy(paperColor = PaperColors.IVORY)) } }
        val paper = runBlocking { app.settings.loaded() }.paper
        backup.settingsJson().let {
            assertTrue(it, "\"defaultTemplate\":\"CORNELL\"" in it && "\"defaultPaperColor\":${PaperColors.IVORY}" in it)
        }
        val chosen = export()
        for ((zip, expected) in listOf(untouched to PaperStandards(), chosen to paper)) {
            assertTrue(runBlocking { backup.restoreFrom(ByteArrayInputStream(zip)) } is RestoreResult.Success)
            assertEquals(expected, runBlocking { app.settings.loaded() }.paper)
        }
    }

    /** What the app keeps of how it was left goes with the other settings: a new tablet opens a notebook like the old one. */
    @Test
    fun thePagePanelComesBackWithTheOtherSettings() {
        seed()
        runBlocking { app.settings.update { it.copy(pagePanelOpen = true, pagePanelExpanded = true) } }
        val zip = export()
        runBlocking { app.settings.update { AppSettings() } }
        assertTrue(runBlocking { backup.restoreFrom(ByteArrayInputStream(zip)) } is RestoreResult.Success)
        assertTrue(runBlocking { app.settings.loaded() }.let { it.pagePanelOpen && it.pagePanelExpanded })
    }
}
