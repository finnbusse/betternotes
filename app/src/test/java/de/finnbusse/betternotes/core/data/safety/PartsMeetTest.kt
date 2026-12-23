package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.StateRestored
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Where the page log, the trash, the earlier states, the descriptions and the rebuilding of the
 * library meet (`docs/DATA-SAFETY.md`, "How the parts meet"): each of them is tested on its own
 * elsewhere, here one finds what another one has left.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class PartsMeetTest {
    private val library = SafeLibrary()
    private val app get() = library.app

    @After
    fun close() = library.close()

    private fun notebook(title: String, pages: Int = 1): Pair<String, List<String>> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        repeat(pages - 1) { app.pages.addPage(doc.id) }
        doc.id to library.pageIds(doc.id)
    }

    private fun scribble(page: EnginePage, y: Float) = RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 200f, y)

    private fun strokes(page: EnginePage) = NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_STROKE)

    private fun strokes(docId: String, pageId: String): Int = runBlocking {
        app.pageStore.withPage(docId, pageId) { strokes(it) }.also { closed() }
    }

    private suspend fun closed() = withTimeout(10_000) { app.pageStore.awaitClosed() }

    /** Writes [count] strokes and saves them. */
    private fun write(docId: String, pageId: String, count: Int = 1, y: Float = 60f) = runBlocking {
        app.pageStore.withPage(docId, pageId) { page ->
            repeat(count) { scribble(page, y + 20f * it) }
            app.pageStore.markChanged(page)
        }
        closed()
    }

    private fun log(docId: String, pageId: String) = app.files.pageLogFile(docId, pageId)

    /** Writes [count] strokes that only the log has: the app is killed before the page file is written. */
    private fun writeAndDie(docId: String, pageId: String, count: Int = 2) = runBlocking {
        val page = app.pageStore.acquire(docId, pageId)
        repeat(count) {
            scribble(page, 400f + 30f * it)
            app.pageStore.markChanged(page, delayMs = 60_000)
        }
        val log = log(docId, pageId)
        var size = -1L
        withTimeout(10_000) {
            while (log.length() == 0L || log.length() != size) {
                size = log.length()
                Thread.sleep(60)
            }
        }
        app.pageStore.invalidateAll(save = false)
        assertTrue(log.isFile)
    }

    private fun documents(): List<String> = runBlocking { app.db.safetyDao().getDocuments().map { it.id } }

    private fun loseDatabase() {
        library.deleteDatabase()
    }

    private fun trash() = runBlocking { app.trash.refresh(); app.trash.items.value }

    // -------------------------------------------------------------- the page log

    @Test
    fun inkThatOnlyTheLogHasSurvivesTheLossOfTheDatabase() {
        library.start()
        val (written, first) = notebook("Physik")
        write(written, first[0], 3)
        val (fresh, blank) = notebook("Neu")
        library.leave()
        writeAndDie(written, first[0])
        writeAndDie(fresh, blank[0], 4)
        assertFalse("never saved", library.pageFile(fresh, blank[0]).exists())
        library.restart(between = ::loseDatabase)
        assertEquals(5, strokes(written, first[0]))
        assertEquals(4, strokes(fresh, blank[0]))
        assertFalse(log(written, first[0]).exists())
    }

    /** The same without anything that describes the notebooks: a page with nothing but a log is a page. */
    @Test
    fun aPageThatIsOnlyALogIsFoundWithoutAnyDescription() {
        library.start()
        val (fresh, blank) = notebook("Neu")
        library.leave()
        writeAndDie(fresh, blank[0], 4)
        library.restart {
            library.deleteDatabase()
            library.deleteCopies()
            library.deleteDescriptions()
        }
        assertEquals(listOf(fresh), documents())
        assertEquals(blank, library.pageIds(fresh))
        assertEquals(4, strokes(fresh, blank[0]))
    }

    @Test
    fun aPageThatLostItsRowComesBackWithWhatItsLogHas() {
        library.start()
        val (docId, ids) = notebook("Physik", pages = 2)
        ids.forEach { write(docId, it, 3) }
        library.leave()
        writeAndDie(docId, ids[1])
        library.restart { library.offline { it.execSQL("DELETE FROM pages WHERE id = ?", arrayOf(ids[1])) } }
        assertEquals(ids, library.pageIds(docId))
        assertEquals(5, strokes(docId, ids[1]))
    }

    @Test
    fun aDeletedPageTakesTheInkOfItsLogAlongAndBringsItBack() = runBlocking {
        library.start()
        val (docId, ids) = notebook("Physik", pages = 2)
        ids.forEach { write(docId, it, 3) }
        writeAndDie(docId, ids[1])
        val deletion = app.pages.deletePages(docId, listOf(ids[1]))
        assertTrue(deletion.kept.isEmpty())
        val item = trash().single()
        assertFalse("ink that waits in a log would be easy to miss", item.folder!!.walk().any { ".log" in it.name })
        assertTrue(app.files.pageFiles(docId, ids[1]).isEmpty())
        app.trash.restore(listOf(item))
        assertEquals(5, strokes(docId, ids[1]))
    }

    /** The app ends while a page is on its way into the trash and its log is still beside it. */
    @Test
    fun aLogThatIsLeftBesideAPageInTheTrashIsNoPageAndNoLoss() = runBlocking {
        library.start()
        val (docId, ids) = notebook("Physik", pages = 2)
        ids.forEach { write(docId, it, 3) }
        app.pages.deletePages(docId, listOf(ids[1]))
        // Rows and files are gone; a log of before turns up again, as after a power cut.
        val stale = log(docId, ids[1]).apply { writeBytes(ByteArray(40) { 1 }) }
        repeat(2) { library.restart() }
        assertEquals(listOf(ids[0]), library.pageIds(docId))
        assertEquals(1, documents().size)
        assertEquals(ids[1], trash().single().id)
        app.trash.restore(trash())
        assertEquals(3, strokes(docId, ids[1]))
        assertTrue("nobody could read it, so it is kept", !stale.exists() || stale.length() == 40L)
    }

    @Test
    fun aCopyOfANotebookHasWhatOnlyTheLogHad() = runBlocking {
        library.start()
        val (docId, ids) = notebook("Physik", pages = 2)
        write(docId, ids[0], 3)
        writeAndDie(docId, ids[0])
        writeAndDie(docId, ids[1])
        val copy = app.library.duplicateDocument(docId, "Physik (Kopie)")!!
        assertEquals(listOf(5, 2), library.pageIds(copy).map { strokes(copy, it) })
        assertEquals(listOf(5, 2), ids.map { strokes(docId, it) })
        assertTrue(library.docs.walk().none { it.name.endsWith(".log") })
    }

    /** Going back to an earlier state is in the log like a stroke is: the app may end right after it. */
    @Test
    fun goingBackToAnEarlierStateIsNotLostWithTheApp() = runBlocking {
        library.start()
        val (docId, ids) = notebook("Physik")
        write(docId, ids[0], 3)
        val state = app.earlierStates.keepPresent(docId, ids[0])!!
        write(docId, ids[0], 4, y = 300f)
        val page = app.pageStore.acquire(docId, ids[0])
        NativeEngine.pageTakeOver(page.handle, state.file.path, FloatArray(4))
        app.pageStore.markChanged(page, delayMs = 60_000)
        withTimeout(10_000) { while (log(docId, ids[0]).length() == 0L) Thread.sleep(20) }
        Thread.sleep(300)
        app.pageStore.invalidateAll(save = false)
        library.restart()
        assertEquals(3, strokes(docId, ids[0]))
    }

    // ----------------------------------------------- the trash and a lost database

    /** What the user deleted stays deleted whatever the library is rebuilt from, and can still be put back. */
    @Test
    fun whatLiesInTheTrashIsNeitherBroughtBackNorLostWithTheDatabase() = runBlocking {
        val sources = mapOf<String, () -> Unit>(
            "copies and descriptions" to {},
            "descriptions" to library::deleteCopies,
            "copies" to library::deleteDescriptions,
            "bare files" to {
                library.deleteCopies()
                library.deleteDescriptions()
            },
        )
        library.start()
        for ((source, prepare) in sources) {
            val (docId, ids) = notebook("Physik $source", pages = 3)
            ids.forEachIndexed { i, id -> write(docId, id, i + 1) }
            val sound = app.files.audioFile(docId, "$docId.m4a").apply { writeBytes(ByteArray(2000) { 7 }) }
            app.db.recordingDao().upsert(RecordingEntity("rec-$docId", docId, ids[0], "Stunde", sound.name, 1_700_000_000_000, 90_000, sound.length()))
            // Descriptions and a copy of the database that know the page and the recording ...
            library.changeState { it.copy(day = "", checked = "") }
            library.leave()
            // ... which are deleted afterwards. Then the app is killed.
            app.pages.deletePages(docId, listOf(ids[1]))
            assertNotNull(app.trash.deleteRecording("rec-$docId"))
            library.restart {
                library.deleteDatabase()
                prepare()
            }
            assertEquals(source, listOf(ids[0], ids[2]), library.pageIds(docId))
            assertTrue(source, app.db.recordingDao().getForDocument(docId).isEmpty())
            val mine = trash().filter { it.docId == docId }
            assertEquals(source, setOf(ids[1], "rec-$docId"), mine.map { it.id }.toSet())

            assertEquals(source, 0, app.trash.restore(mine).failed)
            assertTrue(source, ids[1] in library.pageIds(docId))
            assertEquals(source, 2, strokes(docId, ids[1]))
            assertEquals(source, sound.name, app.db.recordingDao().getForDocument(docId).single().fileName)
            assertEquals(source, 2000L, app.files.audioFile(docId, sound.name).length())
            assertTrue(trash().none { it.docId == docId })
        }
    }

    /** After its time, or when the user empties the trash, a page is gone; an old copy of the database still lists it. */
    @Test
    fun whatLeftTheTrashDoesNotComeBackWithAnOldCopyOfTheDatabase() = runBlocking {
        library.start()
        val (docId, ids) = notebook("Physik", pages = 3)
        ids.forEach { write(docId, it, 2) }
        library.leave()
        app.pages.deletePages(docId, listOf(ids[1]))
        app.trash.empty()
        app.pages.deletePages(docId, listOf(ids[2]))
        val (blankDoc, blank) = notebook("Leer", pages = 2)
        library.changeState { it.copy(day = "", checked = "") }
        library.leave()
        app.pages.deletePages(blankDoc, listOf(blank[1]))
        repeat(2) {
            library.restart(between = ::loseDatabase)
            assertEquals(listOf(ids[0]), library.pageIds(docId))
            assertEquals(listOf(blank[0]), library.pageIds(blankDoc))
            assertEquals(listOf(ids[2]), trash().map { it.id })
        }
    }

    @Test
    fun aNotebookDeletedForGoodStaysAwayWhileItsPagesInTheTrashOutliveIt() = runBlocking {
        library.start()
        val (docId, ids) = notebook("Physik", pages = 2)
        ids.forEach { write(docId, it, 2) }
        notebook("Bleibt")
        library.leave()
        app.pages.deletePages(docId, listOf(ids[1]))
        app.library.deleteDocumentsPermanently(listOf(docId))
        repeat(2) {
            library.restart(between = ::loseDatabase)
            assertFalse(docId in documents())
            assertEquals(listOf(ids[1]), trash().map { it.id })
        }
        assertEquals(0, app.trash.restore(trash()).failed)
        assertTrue(documents().any { doc -> library.pageIds(doc).any { it == ids[1] && strokes(doc, it) == 2 } })
    }

    // ------------------------------------------------------------ pages that are open

    /** The same page in one and in two windows: they share it, whatever happens to it meanwhile. */
    @Test
    fun aPageThatComesBackFromTheTrashGoesOnInEveryWindowThatShowsIt() = runBlocking {
        library.start()
        for (windows in 1..2) {
            val (docId, ids) = notebook("Physik $windows", pages = 2)
            write(docId, ids[0], 2)
            val open = List(windows) { app.pageStore.acquire(docId, ids[0]) }
            scribble(open.first(), 300f)
            app.pageStore.markChanged(open.first())
            app.pages.deletePages(docId, listOf(ids[0]))
            // Whoever still shows it may go on writing for a moment; nothing of that brings the files back.
            scribble(open.last(), 330f)
            app.pageStore.markChanged(open.last())
            app.pageStore.flushAll()
            assertTrue(app.files.pageFiles(docId, ids[0]).isEmpty())

            assertEquals(0, app.trash.restore(trash().filter { it.docId == docId }).failed)
            val later = app.pageStore.acquire(docId, ids[0])
            assertTrue("one page, not two that overwrite each other", open.all { it === later })
            assertEquals(4, strokes(later))
            open.forEachIndexed { i, page ->
                scribble(page, 400f + 20f * i)
                app.pageStore.markChanged(page)
            }
            (open + later).forEach(app.pageStore::release)
            closed()
            assertEquals("with everything from every window", 4 + windows, strokes(docId, ids[0]))
            assertFalse(log(docId, ids[0]).exists())
        }
    }

    /** A window that was closed while the page lay in the trash, and one that is opened only afterwards. */
    @Test
    fun aPageThatWasLetGoWhileItLayInTheTrashIsReadAgain() = runBlocking {
        library.start()
        val (docId, ids) = notebook("Physik", pages = 2)
        write(docId, ids[0], 2)
        val first = app.pageStore.acquire(docId, ids[0])
        val second = app.pageStore.acquire(docId, ids[0])
        app.pages.deletePages(docId, listOf(ids[0]))
        app.pageStore.release(first)
        app.trash.restore(trash())
        scribble(second, 300f)
        app.pageStore.markChanged(second)
        app.pageStore.release(second)
        closed()
        assertEquals(3, strokes(docId, ids[0]))

        val third = app.pageStore.acquire(docId, ids[0])
        app.pages.deletePages(docId, listOf(ids[0]))
        app.pageStore.release(third)
        closed()
        app.trash.restore(trash())
        assertEquals(3, strokes(docId, ids[0]))
    }

    @Test
    fun anEarlierStateShowsInEveryWindowAndUndoTakesItBackInAll() = runBlocking {
        library.start()
        for (windows in 1..2) {
            val (docId, ids) = notebook("Physik $windows")
            write(docId, ids[0], 3)
            val state = app.earlierStates.keepPresent(docId, ids[0])!!
            write(docId, ids[0], 2, y = 300f)
            val open = List(windows) { app.pageStore.acquire(docId, ids[0]) }
            scribble(open.last(), 500f)
            app.pageStore.markChanged(open.last())
            val done = app.pageHistory.restore(state) as StateRestored.Done
            assertNotNull("what was there is a state itself", done.before)
            assertEquals(List(windows) { 3 }, open.map(::strokes))
            assertTrue(NativeEngine.undo(open.first().handle, FloatArray(4)))
            app.pageStore.markChanged(open.first())
            assertEquals(List(windows) { 6 }, open.map(::strokes))
            open.forEach(app.pageStore::release)
            closed()
            assertEquals(6, strokes(docId, ids[0]))
        }
    }

    // ---------------------------------------------------------------- after a restore

    private fun export(): ByteArray = runBlocking { ByteArrayOutputStream().also { BackupManager(app).exportTo(it) }.toByteArray() }

    /** The library a restore replaces keeps what was only in a log, and nothing of it gets into the restored one. */
    @Test
    fun aRestoreStartsWithCleanLogsAndDescriptionsAndKeepsTheLibraryBefore() = runBlocking {
        library.start()
        val (docId, ids) = notebook("Physik", pages = 2)
        ids.forEach { write(docId, it, 3) }
        val archive = export()
        // From here on the library goes on: new ink, a page in the trash, another notebook.
        app.pages.deletePages(docId, listOf(ids[1]))
        val (later, laterIds) = notebook("Danach")
        write(later, laterIds[0], 2)
        library.leave()
        val names = app.files.notes.read().library
        writeAndDie(docId, ids[0])
        assertTrue(BackupManager(app).restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) is RestoreResult.Success)

        assertEquals(listOf(docId), documents())
        assertEquals("the log was of the library before", listOf(3, 3), ids.map { strokes(docId, it) })
        assertTrue(library.docs.walk().none { it.name.endsWith(".log") })
        assertTrue(trash().isEmpty())
        assertFalse("another library, another name", app.files.notes.read().library == names)
        assertFalse("nothing is known as deleted in it", app.files.notes.read().isPageGone(ids[1]))
        library.leave()

        // The database of the restored library is lost: it is rebuilt as it was, not as the one before.
        library.restart(between = ::loseDatabase)
        assertEquals(listOf(docId), documents())
        assertEquals(ids, library.pageIds(docId))

        // And the one before is there with everything, the ink of the log included.
        val manager = BackupManager(app)
        val kept = manager.replacedLibraries().single()
        assertTrue(manager.restoreReplaced(kept.id) is RestoreResult.Success)
        assertEquals(setOf(docId, later), documents().toSet())
        assertEquals(5, strokes(docId, ids[0]))
        assertEquals(listOf(ids[0]), library.pageIds(docId))
        assertEquals(listOf(ids[1]), trash().map { it.id })
        assertEquals(0, app.trash.restore(trash()).failed)
        assertEquals(3, strokes(docId, ids[1]))
        assertNull(app.integrity.pending.value.firstOrNull { it is IntegrityEvent.PageDamaged || it is IntegrityEvent.PageChangesKept })
        // It is a whole library again: it can be rebuilt, too.
        library.leave()
        library.restart(between = ::loseDatabase)
        assertEquals(setOf(docId, later), documents().toSet())
        assertEquals(ids, library.pageIds(docId))
    }
}
