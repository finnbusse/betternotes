package de.finnbusse.betternotes.core.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.settings.backup.BackupFiles
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

/**
 * What was finished just before the app ended (`docs/DATA-SAFETY.md`): the page log as the page
 * store and everybody who copies, moves, deletes, archives or checks page files treat it. The log
 * itself is tested in `journal_tests.rs`.
 */
@RunWith(AndroidJUnit4::class)
class PageLogTest {
    private val app: AppContainer = testContainer()
    private val store get() = app.pageStore

    @After
    fun tearDown() {
        app.scope.cancel()
        app.db.close()
    }

    private fun notebook(title: String = "Notes"): Pair<String, String> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        doc.id to app.pages.getFirstPage(doc.id)!!.id
    }

    private suspend fun eventually(message: String, condition: () -> Boolean) {
        withTimeout(10_000) { while (!condition()) delay(5) }
        assertTrue(message, condition())
    }

    private fun scribble(page: EnginePage, y: Float) =
        RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 200f, y)

    private fun strokes(page: EnginePage): Int = NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_STROKE)

    private fun strokesIn(bytes: ByteArray): Int {
        val file = File(app.context.cacheDir, "look-${System.nanoTime()}.bnp").apply { writeBytes(bytes) }
        val handle = NativeEngine.pageOpen(file.absolutePath)
        try {
            return NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE)
        } finally {
            NativeEngine.pageClose(handle)
        }
    }

    private fun strokesOnDisk(docId: String, pageId: String): Int = app.files.pageFile(docId, pageId).let { if (it.exists()) strokesIn(it.readBytes()) else 0 }

    /** Writes [count] strokes; the app is killed before any of them reaches the page file. */
    private fun writeAndDie(docId: String, pageId: String, count: Int = 3) = runBlocking {
        val before = strokesOnDisk(docId, pageId)
        val page = store.acquire(docId, pageId)
        repeat(count) {
            scribble(page, 80f + 30f * it)
            store.markChanged(page, delayMs = 60_000)
        }
        val log = app.files.pageLogFile(docId, pageId)
        // Every stroke is written behind the ones before; the log rests when all of them are there.
        var size = -1L
        eventually("logged") { (log.length() > 0 && log.length() == size).also { size = log.length(); Thread.sleep(60) } }
        store.invalidateAll(save = false)
        assertEquals("nothing was saved", before, strokesOnDisk(docId, pageId))
        assertTrue(log.isFile)
    }

    @Test
    fun aFinishedStrokeIsBackWhenThePageIsOpenedAgain() = runBlocking {
        val (docId, pageId) = notebook()
        writeAndDie(docId, pageId)
        val page = store.acquire(docId, pageId)
        assertEquals(3, strokes(page))
        // And it goes into the page file without another touch of the pen.
        eventually("saved") { strokesOnDisk(docId, pageId) == 3 }
        store.release(page)
        store.awaitClosed()
        assertEquals("a page that is closed leaves no log behind", listOf("$pageId.bnp"), app.files.pageFiles(docId, pageId).map { it.name })
        assertTrue(app.integrity.pending.value.isEmpty())
    }

    @Test
    fun savingALogNobodyOpenedHappensBeforeAnyoneCopiesPageFiles() = runBlocking {
        val (docId, pageId) = notebook()
        writeAndDie(docId, pageId)
        assertTrue(store.flush(pageId))
        assertEquals(3, strokesOnDisk(docId, pageId))
        assertFalse(app.files.pageLogFile(docId, pageId).exists())

        writeAndDie(docId, pageId)
        assertTrue(store.flushAll())
        assertEquals(6, strokesOnDisk(docId, pageId))

        writeAndDie(docId, pageId)
        val copy = app.pages.duplicatePage(pageId)!!
        assertEquals(9, strokesOnDisk(docId, copy.id))

        writeAndDie(docId, pageId)
        val document = app.library.duplicateDocument(docId, "Copy")!!
        assertEquals(12, strokesOnDisk(document, app.pages.getPages(document).first().id))
    }

    @Test
    fun aMovedPageTakesEverythingAlongAndLeavesNoLog() = runBlocking {
        val (docId, pageId) = notebook()
        val (target, _) = notebook("Target")
        writeAndDie(docId, pageId)
        val moved = app.pages.transferPages(docId, listOf(pageId), target, move = true)
        assertEquals(3, strokesOnDisk(target, moved.pageIds.single()))
        assertEquals(emptyList<String>(), app.files.pageFiles(docId, pageId).map { it.name })

        // Also when the page is open and has a log at this moment.
        val page = store.acquire(target, moved.pageIds.single())
        scribble(page, 300f)
        store.markChanged(page, delayMs = 60_000)
        val back = app.pages.transferPages(target, moved.pageIds, docId, move = true)
        assertEquals(4, strokesOnDisk(docId, back.pageIds.single()))
        assertEquals(emptyList<String>(), app.files.pageFiles(target, moved.pageIds.single()).map { it.name })
        store.release(page)
    }

    @Test
    fun aDeletedPageStaysDeletedWhileItsLogIsBeingWritten() = runBlocking {
        val (docId, _) = notebook()
        repeat(15) {
            val id = app.pages.addPage(docId, 1)!!.id
            val page = store.acquire(docId, id)
            repeat(4) { i ->
                scribble(page, 80f + i)
                store.markChanged(page)
            }
            app.pages.deletePages(docId, listOf(id))
            store.release(page)
            store.awaitClosed()
            delay(5)
            assertEquals("round $it", emptyList<String>(), app.files.pageFiles(docId, id).map { file -> file.name })
        }
    }

    @Test
    fun aBackupHasWhatOnlyTheLogHadAndNeverTheLogItself() = runBlocking {
        val (docId, pageId) = notebook()
        writeAndDie(docId, pageId)
        val manager = BackupManager(app)
        val archive = ByteArrayOutputStream().also { manager.exportTo(it) }.toByteArray()
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zip -> generateSequence { zip.nextEntry }.forEach { entries[it.name] = zip.readBytes() } }
        assertEquals(3, strokesIn(entries.getValue("files/docs/$docId/pages/$pageId.bnp")))
        assertFalse(entries.keys.any { ".log" in it })
        for (name in listOf("$pageId.bnp.log", "$pageId.bnp.log.damaged-5", "$pageId.bnp.log.tmp-1-2")) assertFalse(name, BackupFiles.belongs(File(app.files.pagesDir(docId), name)))

        // A log of the library that is replaced has nothing to say about the restored one.
        writeAndDie(docId, pageId)
        assertTrue(manager.restoreFrom(ByteArrayInputStream(archive)) is RestoreResult.Success)
        val page = store.acquire(docId, pageId)
        assertEquals(3, strokes(page))
        store.release(page)
        assertTrue(app.integrity.pending.value.toString(), app.integrity.pending.value.isEmpty())
    }

    @Test
    fun theLibraryCheckIsCalmAboutLogsAndCountsThoseThatWereKept() = runBlocking {
        val (docId, pageId) = notebook()
        writeAndDie(docId, pageId)
        val before = app.libraryCheck.run()
        assertFalse(before.hasProblems)
        assertEquals(0, before.keptDamagedFiles)

        // An older version of the app opened the page after the crash and wrote on it.
        val file = app.files.pageFile(docId, pageId)
        val theirs = File(app.context.cacheDir, "theirs.bnp")
        val handle = NativeEngine.pageOpen(theirs.absolutePath)
        RealInk.scribble(handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 500f)
        NativeEngine.pageSave(handle)
        NativeEngine.pageClose(handle)
        theirs.copyTo(file)

        store.settleLogs()
        store.awaitClosed()
        assertEquals("the page is what they made of it", 1, strokesOnDisk(docId, pageId))
        assertEquals(listOf<IntegrityEvent>(IntegrityEvent.PageChangesKept(docId, pageId)), app.integrity.pending.value)
        assertEquals(1, app.files.pageFiles(docId, pageId).count { it.name.startsWith("$pageId.bnp.log${DocumentFiles.DAMAGED_MARKER}") })
        assertEquals(1, app.libraryCheck.run().keptDamagedFiles)
        // Told once.
        app.integrity.acknowledge(app.integrity.pending.value.single())
        store.release(store.acquire(docId, pageId))
        assertTrue(app.integrity.pending.value.isEmpty())
    }

    @Test
    fun logsAreLeftAloneWhileTheLibraryIsNotReadyAndWhenNobodyKnowsThePage() = runBlocking {
        val (docId, pageId) = notebook()
        writeAndDie(docId, pageId)
        val stranger = app.files.pageLogFile(docId, "nobody")
        app.files.pageLogFile(docId, pageId).copyTo(stranger)
        app.libraryState.value = LibraryState.RECOVERING
        assertTrue(store.flushAll())
        assertTrue(app.files.pageLogFile(docId, pageId).isFile)
        app.libraryState.value = LibraryState.READY
        assertTrue(store.flushAll())
        assertEquals(3, strokesOnDisk(docId, pageId))
        assertTrue("a log without a page in the library is not ours to judge", stranger.isFile)
    }

    @Test
    fun textBeingTypedIsOnThePageAfterTheAppEnded() = runBlocking {
        val (docId, pageId) = notebook()
        val page = store.acquire(docId, pageId)
        val id = RealInk.text(page.handle, 40f, 40f, 200f, 30f, TextPayload(text = "before"))
        NativeEngine.pageSave(page.handle)
        val typed = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "before and after"))
        store.draft(page, id, typed, 52f)
        eventually("logged") { app.files.pageLogFile(docId, pageId).length() > 0 }
        assertFalse("not a change of the page", NativeEngine.pageIsDirty(page.handle))
        store.invalidateAll(save = false)

        val again = store.acquire(docId, pageId)
        val texts = NativeEngine.elementsJson(again.handle, NativeEngine.KIND_TEXT)
        assertTrue(texts, "before and after" in texts)
        store.release(again)
        store.awaitClosed()
        assertFalse(app.files.pageLogFile(docId, pageId).exists())
    }

    /** A disk that needs its time for every sync. */
    private class SlowDisk : PageStore.Engine {
        val appended = AtomicInteger()
        val syncs = AtomicInteger()
        val atOnce = AtomicInteger()
        val most = AtomicInteger()
        val release = CountDownLatch(1)
        val written = AtomicInteger()

        override fun open(path: String): Long = 1
        override fun close(handle: Long) = Unit
        override fun save(handle: Long): Boolean = false
        override fun isDirty(handle: Long): Boolean = false
        override fun log(handle: Long, sync: Boolean): Boolean {
            if (!sync) {
                appended.incrementAndGet()
                return false
            }
            most.accumulateAndGet(atOnce.incrementAndGet(), ::maxOf)
            // The first one takes until the test lets it go.
            if (syncs.incrementAndGet() == 1) release.await(5, TimeUnit.SECONDS)
            written.set(appended.get())
            atOnce.decrementAndGet()
            return true
        }
    }

    @Test
    fun whatIsFinishedWhileTheDiskIsBusyIsWrittenAtOnceAndSharesTheNextSync() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val disk = SlowDisk()
        val slow = PageStore(app.files, app.db.pageDao(), app.db.documentDao(), scope, engine = disk)
        val page = slow.acquire("d", "p")
        slow.markChanged(page)
        eventually("the first sync runs") { disk.syncs.get() == 1 }
        repeat(40) { slow.markChanged(page) }
        eventually("written although the disk is busy") { disk.appended.get() == 41 }
        assertEquals(1, disk.syncs.get())
        disk.release.countDown()
        eventually("synced") { disk.written.get() == 41 }
        assertTrue("one after the other, together: ${disk.syncs.get()}", disk.syncs.get() <= 3 && disk.most.get() == 1)
        slow.release(page)
        scope.cancel()
    }

    @Test
    fun theStoreWorksAsBeforeWhenNoLogCanBeWritten() = runBlocking {
        val (docId, pageId) = notebook()
        // Something that is not a file is in the place of the log, and nothing can be moved away.
        val blocked = object : PageStore.Engine {
            override fun open(path: String): Long = NativeEngine.pageOpen(path)
            override fun close(handle: Long) = NativeEngine.pageClose(handle)
            override fun save(handle: Long): Boolean = NativeEngine.pageSave(handle)
            override fun isDirty(handle: Long): Boolean = NativeEngine.pageIsDirty(handle)
            override fun log(handle: Long, sync: Boolean): Boolean = throw IllegalStateException("os error 28")
            override fun draft(handle: Long, id: Long, payload: String?, height: Float): Unit = throw IllegalStateException("no")
            override fun recovery(handle: Long): Int = throw IllegalStateException("no")
        }
        val store = PageStore(app.files, app.db.pageDao(), app.db.documentDao(), app.scope, engine = blocked, integrity = app.integrity)
        val page = store.acquire(docId, pageId)
        scribble(page, 100f)
        store.markChanged(page, delayMs = 20)
        store.draft(page, 1, "x")
        eventually("saved") { strokesOnDisk(docId, pageId) == 1 }
        store.release(page)
        store.awaitClosed()
        assertTrue(app.integrity.pending.value.isEmpty())
        assertNotNull(app.pages.duplicatePage(pageId))
        Unit
    }
}
