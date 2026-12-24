package de.finnbusse.betternotes.feature.settings

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.settings.backup.ArchiveRestore
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.FoundCopy
import de.finnbusse.betternotes.feature.settings.backup.RemoteDocument
import de.finnbusse.betternotes.feature.settings.backup.RemoteIndex
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import java.io.File

/** Tablets with real notebooks and one shared storage. */
abstract class TabletCopyTestBase : ServerBackupTestBase() {
    internal val storage = FakeSharedFolder()
    internal lateinit var copy: TabletCopy

    @Before
    fun openCopy() {
        copy = copyOf(app)
    }

    override suspend fun readyArchives() = if (::copy.isInitialized) copy.archives() else emptyMap()

    /** The copy as after an app start. */
    internal fun copyOf(app: AppContainer, folder: FakeSharedFolder = storage, checkBytes: Long = TabletCopy.CHECK_BYTES) =
        TabletCopy(app, folder, clock = { System.currentTimeMillis() + clockOffset }, checkBytes = checkBytes)

    internal fun run(mayGoOn: () -> Boolean = { true }): CopyOutcome = runBlocking { copy.run(mayGoOn) }

    internal val copyStateFile: File get() = File(context.noBackupFilesDir, TabletCopy.STATE_FILE)
    internal val copyState: TabletCopyState get() = json.decodeFromString(copyStateFile.readText())
    internal val ownFolder: String get() = copyState.folder!!

    internal fun copyIndex(folder: String = ownFolder): RemoteIndex = json.decodeFromString(storage.entries.getValue("$folder/index.json").bytes.decodeToString())

    internal fun copied(docId: String): RemoteDocument = copyIndex().documents.first { it.id == docId }

    internal fun archivesOf(docId: String): List<String> = storage.entries.values.map { it.name }.filter { it.startsWith("$docId-") }

    /** What another app, or a new installation with the folder picker, finds in the shared storage. */
    internal fun found(): List<FoundCopy> = runBlocking {
        val picked = storage.asPicked()
        copy.reader.copiesIn(picked)
    }

    /** Every archive that the index of [found] names as current can be read completely. */
    internal fun assertWhole(found: FoundCopy) {
        val target = File(context.cacheDir, "fetched.zip")
        found.index.liveDocuments.forEach {
            found.source().fetch(true, it.current, target)
            assertNotNull(it.title, ArchiveRestore(app, BackupManager(app)).manifestOf(target))
        }
        found.source().fetch(false, found.index.library.current, target)
        assertNotNull(ArchiveRestore(app, BackupManager(app)).manifestOf(target))
        target.delete()
    }

    /** The library as a user sees it: titles with the bytes of every page and asset, by notebook. */
    internal fun content(of: AppContainer = app): Map<String, Map<String, String>> = runBlocking {
        of.db.safetyDao().getDocumentIds().associate { id ->
            val dir = of.files.peekDocDir(id)
            val files = dir.walk().filter { it.isFile && !it.name.endsWith(".prev") }
                .associate { it.relativeTo(dir).path to it.readBytes().contentHashCode().toString() }
            id to files + ("title" to of.library.getDocument(id)!!.title) + ("folder" to of.library.getDocument(id)!!.folderId.toString())
        }
    }

    internal fun strokes(docId: String, index: Int = 0): Int = runBlocking {
        app.pageStore.withPage(docId, page(docId, index)) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) }
    }

    /** A new installation on the same tablet; the library is empty and the old files belong to nobody. */
    internal fun reinstall(name: String) {
        storage.uninstallApp()
        device = newDevice(name)
        copy = copyOf(app)
    }

    /** What a new installation does with the folder the user picked. */
    internal fun restoreFromPicked() = runBlocking {
        val copies = copy.copiesBelow(storage.asPicked())!!
        assertEquals(1, copies.size)
        assertNull(copy.restoreAll(copies.single(), onProgress = {}))
    }

    internal fun delete(docId: String) = runBlocking {
        app.library.trashDocuments(listOf(docId))
        app.library.deleteTrashedDocuments(listOf(docId), Long.MAX_VALUE)
        Unit
    }
}
