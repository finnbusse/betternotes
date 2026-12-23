package de.finnbusse.betternotes.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkManager
import de.finnbusse.betternotes.core.data.safety.SafeLibrary
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.FakeSharedFolder
import de.finnbusse.betternotes.feature.settings.backup.AutoBackup
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupRules
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.ExportStopped
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyWorker
import de.finnbusse.betternotes.feature.settings.backup.UpkeepWorker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile

/** One budget for the work after the app was left: what is urgent at once, the heavy work one after the other. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class UpkeepTest {
    private val library = SafeLibrary()
    private val shared = FakeSharedFolder()
    private val picked = File(library.context.cacheDir, "picked")

    @After
    fun close() = library.close()

    private suspend fun folderBackup() = AutoBackup(library.app).also {
        Robolectric.setupContentProvider(FakeFolderProvider::class.java, FakeFolderProvider.AUTHORITY)
        it.setFolder(DocumentsContract.buildTreeDocumentUri(FakeFolderProvider.AUTHORITY, "root"))
    }

    private fun backups() = picked.list().orEmpty().sorted()

    @Test
    fun heavyWorkWaitsForItsTurnWhoeverStartsIt() = runBlocking {
        library.start(background = false)
        library.fill()
        val app = library.app
        val copy = TabletCopy(app, shared)
        val backup = folderBackup()
        val occupied = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val other = async(Dispatchers.Default) { app.upkeep.inTurn { occupied.complete(Unit); done.await() } }
        occupied.await()
        val jobs = listOf(
            async(Dispatchers.Default) { app.librarySafety.upkeep() },
            async(Dispatchers.Default) { copy.run() == CopyOutcome.Done },
            async(Dispatchers.Default) { backup.runIfDue() },
        )
        delay(1500)
        assertTrue("nothing runs beside the other one", jobs.none { it.isCompleted })
        assertTrue(app.librarySafety.copies.list().isEmpty())
        assertTrue(shared.entries.isEmpty())
        assertTrue(backups().isEmpty())
        // And while they wait, whoever needs the library gets it.
        assertFalse(app.restoreLock.isLocked)

        done.complete(Unit)
        withTimeout(60_000) { jobs.forEach { assertTrue(it.await()) } }
        other.await()
        assertEquals(1, app.librarySafety.copies.list().size)
        assertEquals(3, copy.status.value.notebooks)
        assertEquals(1, backups().size)
    }

    @Test
    fun leavingTheAppSavesFirstThenQueuesAndTheShortWorkFollows() = runBlocking {
        runCatching { WorkManager.initialize(library.context, Configuration.Builder().setExecutor { it.run() }.build()) }
        val work = WorkManager.getInstance(library.context)
        fun queued(name: String) = work.getWorkInfosForUniqueWork(name).get().count { !it.state.isFinished }
        library.start(background = false)
        library.app.librarySafety.settleLeftovers()
        library.app.librarySafety.afterStart(settle = 0)
        val filled = library.fill()
        val app = library.app
        app.autoBackup.setFolder(Uri.parse("content://com.example.gone/tree/primary%3ABackups"))
        val page = library.pageIds(filled.notes)[1]
        library.ink(filled.notes, page, 500f)
        library.changeState { it.copy(day = "", checked = "") }
        val copies = app.librarySafety.copies.list().size

        // The user is about to pick a backup to restore: that is another app, and nothing is started.
        app.autoBackup.holdOff(true)
        app.upkeep.onAppLeft()
        assertEquals(0, queued(UpkeepWorker.WORK_NAME) + queued(TabletCopyWorker.WORK_NAME))
        assertTrue("but everything is saved", library.pageFile(filled.notes, page).length() > 0)
        assertFalse(app.pageStore.hasUnsavedChanges(filled.notes))
        app.autoBackup.holdOff(false)

        library.changeState { it.copy(day = "", checked = "") }
        app.upkeep.onAppLeft()
        assertEquals(1, queued(UpkeepWorker.WORK_NAME))
        assertEquals(1, queued(TabletCopyWorker.WORK_NAME))
        assertTrue(app.librarySafety.copies.list().size > copies)
        work.cancelAllWork().result.get()
        Unit
    }

    /** The user is back: the backup stops and leaves nothing half done, unless it has been put off for too long. */
    @Test
    fun theBackupIntoAFolderStopsForTheUserButNotForever() = runBlocking {
        library.start(background = false)
        library.fill()
        val backup = folderBackup()
        var left = 3
        assertTrue("the first one is made whatever happens", backup.runIfDue(now = 1_000L) { left-- > 0 })
        assertEquals(1, backups().size)
        ZipFile(File(picked, backups().single())).use { assertTrue(it.size() > 5) }

        library.app.library.createDocument(DocumentType.NOTEBOOK, "Neu")
        val day = 1_000L + AutoBackupRules.INTERVAL_MS
        assertFalse("somebody is there", backup.runIfDue(now = day) { false })
        left = 1
        assertFalse("somebody comes back", backup.runIfDue(now = day) { left-- > 0 })
        assertTrue(left < 0)
        assertEquals("nothing half done is left", 1, backups().size)
        assertEquals("and nothing went wrong", null, backup.state.value.lastError)
        assertTrue(backup.isDue(now = day))
        assertTrue("it cannot wait any longer", backup.runIfDue(now = 1_000L + AutoBackupRules.LATEST_MS) { false })
        assertEquals(2, backups().size)
    }

    @Test
    fun anExportThatIsStoppedSaysSo() {
        library.start(background = false)
        runBlocking { library.fill() }
        val out = ByteArrayOutputStream()
        val stopped = runCatching { runBlocking { BackupManager(library.app).exportTo(out, mayGoOn = { false }) } }
        assertTrue(stopped.exceptionOrNull() is ExportStopped)
        assertEquals(0, out.size())
    }
}

/** A folder the user picked, in the cache of the test. */
class FakeFolderProvider : ContentProvider() {
    private val root get() = File(ApplicationProvider.getApplicationContext<Application>().cacheDir, "picked").apply { mkdirs() }

    override fun onCreate() = true

    private fun file(uri: Uri) = File(root, DocumentsContract.getDocumentId(uri))

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        @Suppress("DEPRECATION") val uri = extras!!.getParcelable<Uri>("uri")!!
        val name = extras.getString(Document.COLUMN_DISPLAY_NAME)
        val result = Bundle()
        when (method) {
            "android:createDocument" -> File(root, name!!).createNewFile().also { result.putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, name)) }
            "android:renameDocument" -> file(uri).renameTo(File(root, name!!)).also { result.putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, name)) }
            "android:deleteDocument" -> file(uri).delete()
        }
        return result
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)).apply {
            if (uri.lastPathSegment == "children") root.list().orEmpty().forEach { name -> addRow(columnNames.map { name }) }
        }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "de.finnbusse.betternotes.test.folder"
    }
}
