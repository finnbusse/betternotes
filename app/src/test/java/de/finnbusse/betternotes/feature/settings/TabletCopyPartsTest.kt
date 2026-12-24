package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.safety.DeletionNotes
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

/** What the other parts leave in the folders of the library, and what of it the copy on the tablet takes. */
@RunWith(AndroidJUnit4::class)
class TabletCopyPartsTest : TabletCopyTestBase() {
    /** Writes one stroke; the app is killed before it reaches the page file. */
    private fun writeAndDie(docId: String) = runBlocking {
        val saved = pageFile(docId).readBytes()
        val store = app.pageStore
        val page = store.acquire(docId, page(docId))
        RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 300f, 500f)
        store.markChanged(page, delayMs = 60_000)
        val log = app.files.pageLogFile(docId, page.pageId)
        val end = System.currentTimeMillis() + 10_000
        while (log.length() < 100 && System.currentTimeMillis() < end) Thread.sleep(5)
        store.invalidateAll(save = false)
        assertTrue("the stroke is in the log only", log.isFile && saved.contentEquals(pageFile(docId).readBytes()))
    }

    private fun entries(): List<String> = storage.entries.values.filter { it.name.endsWith(".zip") }.flatMap { entry ->
        ZipInputStream(ByteArrayInputStream(entry.bytes)).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
    }

    @Test
    fun theCopyHasTheInkOfTheLogAndTheDeletedPageAndNothingTheAppOnlyWroteForItself() {
        runBlocking {
            BackupManager(app).recoverInterruptedRestore()
            app.librarySafety.afterStart(settle = 0)
        }
        val id = notebook("Analysis", pages = 2)
        write(id, 1)
        val deleted = page(id, 1)
        assertEquals(CopyOutcome.Done, run())
        runBlocking {
            app.earlierStates.keepPresent(id, page(id))
            app.pages.deletePages(id, listOf(deleted))
            app.librarySafety.describe()
            app.librarySafety.upkeep()
        }
        writeAndDie(id)
        // A log that nobody could read is kept beside its page.
        File(app.files.pageLogFile(id, page(id)).path + ".damaged-5").writeText("ink")
        val own = listOf(app.files.descriptionFile(id), File(app.files.docsRoot, DeletionNotes.FILE_NAME), app.files.trashClock)
        for (file in own) assertTrue(file.path, file.isFile)
        pass(1)
        assertEquals(CopyOutcome.Done, run())

        val names = entries()
        assertTrue(names.any { it.endsWith("$deleted/$deleted.bnp") })
        for (own in listOf(".log", ".prev", ".tmp", "notebook.json", "library.json", ".deleted.json", "clock.json", "earlier/", ".going")) {
            assertFalse(own, names.any { own in it })
        }

        reinstall("new")
        restoreFromPicked()
        assertEquals(2, strokes(id))
        assertEquals("the deleted page is not back", 1, runBlocking { app.pages.getPages(id) }.size)
        runBlocking {
            app.trash.refresh()
            assertEquals(listOf(deleted), app.trash.items.value.map { it.id })
            assertEquals(0, app.trash.restore(app.trash.items.value).failed)
        }
        assertEquals(2, strokes(id, 1))
    }
}
