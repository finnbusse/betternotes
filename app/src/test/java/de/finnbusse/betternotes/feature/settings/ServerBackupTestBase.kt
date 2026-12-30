package de.finnbusse.betternotes.feature.settings

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.ReadyArchive
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.ServerProblem
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.quietContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.random.Random

/** Tablets with real notebooks that back up to one [FakeWebDav]. */
abstract class ServerBackupTestBase {
    protected val server = FakeWebDav()
    protected val json = Json { ignoreUnknownKeys = true }
    protected val root = "/dav/BetterNotes-Backup"
    private val containers = ArrayList<AppContainer>()

    /** How far the clock of the tablets is ahead. The server has its own. */
    protected var clockOffset = 0L

    /** Time goes by, for the tablets and for the server. */
    protected fun pass(days: Int) {
        clockOffset += days * DAY
        server.clockOffset += days * DAY
    }

    /** One tablet: its own files, database and sync state. */
    protected inner class Device(val context: Context) {
        lateinit var app: AppContainer
        lateinit var backup: ServerBackup

        init {
            fresh()
            backup.saveAccount(server.url, "anna", "BetterNotes-Backup", server.password)
        }

        /** The app with an empty database (settings and sync state stay). */
        fun fresh() {
            app = AppContainer(context, AppDatabase.inMemory(context)).also { containers += it }
            reopenBackup()
        }

        /** The database is lost and nothing it could be rebuilt from (`LibrarySafety`) is left. */
        fun loseLibrary() {
            File(context.filesDir, "docs").deleteRecursively()
            fresh()
        }

        /** The server backup as after an app start. */
        fun reopenBackup() {
            backup = ServerBackup(app, FakeCipher(), server.client, clock = { System.currentTimeMillis() + clockOffset }, ready = { readyArchives() })
        }
    }

    /** What the copy on the tablet has; there is none unless a test makes one. */
    internal open suspend fun readyArchives(): Map<String, ReadyArchive> = emptyMap()

    /** Whether the next time the app is left there is something for the server. */
    protected fun libraryChanged(): Boolean = backup.need(app.autoBackup.fingerprint())!!.changed

    /** The tablet in the user's hands. */
    protected lateinit var device: Device
    protected val context: Context get() = device.context
    protected val app: AppContainer get() = device.app
    protected val backup: ServerBackup get() = device.backup

    @Before
    fun setUpDevice() {
        ShadowLog.clear()
        device = Device(quietContext())
    }

    @After
    fun tearDownDevices() {
        containers.forEach { runCatching { it.db.close() } }
        server.close()
    }

    /** Another tablet with nothing on it yet. */
    protected fun newDevice(name: String): Device {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val home = File(base.cacheDir, "device-$name").apply { deleteRecursively(); mkdirs() }
        return Device(object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(home, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(home, "no_backup").apply { mkdirs() }
            override fun getCacheDir() = File(home, "cache").apply { mkdirs() }
        })
    }

    protected val stateFile: File get() = File(context.noBackupFilesDir, "server_backup_state.json")

    // ------------------------------------------------------------------ the server

    protected fun index(): RemoteIndex = json.decodeFromString(server.files.getValue("$root/index.json").decodeToString())

    protected fun entry(docId: String): RemoteDocument = index().documents.first { it.id == docId }

    protected fun sync(): SyncOutcome = runBlocking { backup.sync() }

    protected fun puts(prefix: String) = server.log.count { it.startsWith("PUT $prefix") }

    protected fun restoreFromServer(): ServerProblem? = runBlocking {
        val remote = backup.loadRemote().getOrThrow()
        backup.restoreAll(remote, onProgress = {})
    }

    /** The file [name] in the archive [archive] of a notebook on the server; null when it holds none. */
    protected fun inArchive(archive: String, name: String): ByteArray? {
        ZipInputStream(ByteArrayInputStream(server.files.getValue("$root/docs/$archive"))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                if (entry.name == name) return zip.readBytes()
            }
        }
    }

    // ----------------------------------------------------------------- the library

    /** Writes a real page file with [strokes] strokes. */
    protected fun writePage(file: File, strokes: Int, offset: Float) {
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

    protected fun seed(random: Random = Random(1), documents: Int = 3): List<String> = runBlocking {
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
        app.files.paperFile("ab12").apply { parentFile!!.mkdirs() }.writeBytes(random.nextBytes(3000))
        ids
    }

    /** A notebook with [pages] written pages; returns its id. */
    protected fun notebook(title: String, pages: Int = 1): String = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        repeat(pages - 1) { app.pages.addPage(doc.id) }
        repeat(pages) { write(doc.id, it) }
        doc.id
    }

    protected fun page(docId: String, index: Int = 0): String = runBlocking { app.pages.getPages(docId)[index].id }

    protected fun pageFile(docId: String, index: Int = 0): File = app.files.pageFile(docId, page(docId, index))

    /** Name of a page file in archives. */
    protected fun pageEntry(docId: String, index: Int = 0): String = "files/docs/$docId/pages/${page(docId, index)}.bnp"

    /** The user writes one stroke on a page (through the page store, as the editor does). */
    protected fun write(docId: String, index: Int = 0) {
        val pageId = page(docId, index)
        runBlocking {
            app.pageStore.withPage(docId, pageId) { page ->
                RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, Random.nextFloat() * 700f + 40f)
                app.pageStore.markChanged(page)
            }
            assertTrue(app.pageStore.flushAll())
        }
    }

    protected fun exportFile(): ByteArray = runBlocking { ByteArrayOutputStream().also { BackupManager(app).exportTo(it) }.toByteArray() }

    protected fun restoreFile(archive: ByteArray) = runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) }

    /** Another tablet that restored everything from the server and is in the user's hands now. */
    protected fun switchToRestoredDevice(name: String): Device {
        device = newDevice(name)
        assertNull(restoreFromServer())
        return device
    }

    /** This tablet takes over the folder another one backed up into. */
    protected fun takeOverAndSync() {
        assertTrue(sync() is SyncOutcome.Failed)
        assertNull(runBlocking { backup.takeOver() })
        assertNotNull(sync())
    }

    protected companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
