package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.ReplacedLibraries
import de.finnbusse.betternotes.feature.settings.backup.RestoreFailure
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/** A restore keeps the library it replaces, and it can be taken back for 30 days (docs/DATA-SAFETY.md, section 17). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class ReplacedLibraryTest : TabletCopyTestBase() {
    private val manager by lazy { BackupManager(app) }
    private val filesDir: File get() = app.files.docsRoot.parentFile!!
    private fun kept() = runBlocking { manager.replacedLibraries() }
    private fun time(days: Int) = System.currentTimeMillis() + days * DAY

    @Test
    fun theLibraryARestoreReplacedComesBackWithEverything() {
        val archive = exportFile() // an empty library
        seed()
        val before = content()
        runBlocking { app.settings.update { it.copy(displayName = "Kim") } }
        assertTrue(restoreFile(archive) is RestoreResult.Success)
        assertTrue(content().isEmpty())

        val replaced = kept().single()
        assertEquals(3, replaced.notebooks)
        assertTrue(replaced.bytes > 20_000)
        assertTrue("it is counted", runBlocking { manager.storageUsed() } >= replaced.bytes)
        val other = notebook("Danach")

        assertTrue(runBlocking { manager.restoreReplaced(replaced.id) } is RestoreResult.Success)
        assertEquals(before, content())
        assertEquals("Kim", runBlocking { app.settings.loaded() }.displayName)
        assertTrue(app.files.stickersDir.resolve("star.png").isFile)
        // The one that was there in between is kept in its turn, and nothing twice.
        val next = kept().single()
        assertEquals(1, next.notebooks)
        assertTrue(runBlocking { manager.restoreReplaced(next.id) } is RestoreResult.Success)
        assertEquals(setOf(other), content().keys)
    }

    @Test
    fun anEmptyLibraryIsNotKept() {
        notebook("A")
        val archive = exportFile()
        device = newDevice("empty")
        assertTrue(restoreFile(archive) is RestoreResult.Success)
        assertEquals(0, kept().size)
        assertFalse(File(filesDir, ReplacedLibraries.FOLDER).exists())
    }

    @Test
    fun whoeverWasToldThatThereIsNoRoomGetsNothingKept() {
        val archive = exportFile()
        notebook("A")
        assertTrue(runBlocking { manager.restoreFrom(ByteArrayInputStream(archive), keepReplaced = false) } is RestoreResult.Success)
        assertEquals(0, kept().size)
        assertFalse(File(filesDir, "docs.bak").exists())
        val free = app.files.freeBytes()
        assertTrue(manager.canKeepReplaced(free - ReplacedLibraries.KEEP_FREE - 64 * 1024 * 1024))
        assertFalse(manager.canKeepReplaced(free - ReplacedLibraries.KEEP_FREE + 64 * 1024 * 1024))
    }

    @Test
    fun aRestoreThatFailsKeepsNothingAsideAndTheLibraryStays() {
        val archive = exportFile()
        val id = notebook("A")
        val failing = BackupManager(app).apply { onSwapped = { error("no tables") } }
        assertEquals(RestoreResult.Failed(RestoreFailure.CORRUPT), runBlocking { failing.restoreFrom(ByteArrayInputStream(archive)) })
        assertEquals(1, strokes(id))
        assertEquals(0, kept().size)
        assertFalse(File(filesDir, ReplacedLibraries.FOLDER).exists())
    }

    /** The process is gone. */
    private class Killed : Error()

    @Test
    fun killedBetweenTheFilesAndTheTablesTheLibraryIsBackAndNothingIsLeftOver() {
        val archive = exportFile()
        val id = notebook("A")
        val before = content()
        val dying = BackupManager(app).apply { onSwapped = { throw Killed() } }
        assertTrue(runCatching { runBlocking { dying.restoreFrom(ByteArrayInputStream(archive)) } }.exceptionOrNull() is Killed)
        assertTrue(File(filesDir, "docs.bak/$id").exists())
        assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        assertEquals(before, content())
        assertEquals(0, kept().size)
        assertFalse(File(filesDir, ReplacedLibraries.FOLDER).exists())
    }

    @Test
    fun killedWhileTheReplacedLibraryIsPutAsideItIsKeptAllTheSame() {
        val archive = exportFile()
        notebook("A")
        notebook("B")
        val before = content()
        restoreFile(archive)
        val folder = File(filesDir, ReplacedLibraries.FOLDER).listFiles()!!.single()

        // As it is on disk when the process dies after the first of the two folders was moved.
        fun journal() = File(filesDir, "restore.journal").writeText("""{"token":"${folder.name}"}""")
        journal()
        File(folder, ReplacedLibraries.ENTRY).delete()
        assertTrue(File(folder, "files/stickers").renameTo(File(filesDir, "stickers.bak")))
        assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        assertEquals(LibraryState.READY, app.libraryState.value)
        assertEquals(2, kept().single().notebooks)
        assertFalse(File(filesDir, "stickers.bak").exists())

        // And before the first one.
        journal()
        File(folder, ReplacedLibraries.ENTRY).delete()
        assertTrue(File(folder, "files/stickers").renameTo(File(filesDir, "stickers.bak")))
        assertTrue(File(folder, "files/docs").renameTo(File(filesDir, "docs.bak")))
        assertTrue(runBlocking { BackupManager(app).recoverInterruptedRestore() })
        assertTrue(runBlocking { manager.restoreReplaced(kept().single().id) } is RestoreResult.Success)
        assertEquals(before, content())
    }

    @Test
    fun aReplacedLibraryGoesAfterThirtyDaysOfUseAndNoWrongDateHurriesThat() {
        val archive = exportFile()
        notebook("A")
        restoreFile(archive)
        fun age(day: Int) = runBlocking { manager.ageReplaced(time(day)) }
        age(500)
        age(0)
        assertEquals(1, kept().size)
        for (day in 1..27) age(day)
        assertEquals("27 days and the jump", 1, kept().size)
        for (day in 28..31) age(day)
        assertEquals(0, kept().size)
        assertFalse(File(filesDir, ReplacedLibraries.FOLDER).exists())
    }

    @Test
    fun filesWithoutTheirEntryAreKeptAndHalfDeletedOnesGo() {
        val archive = exportFile()
        notebook("A")
        restoreFile(archive)
        val root = File(filesDir, ReplacedLibraries.FOLDER)
        File(root.listFiles()!!.single(), ReplacedLibraries.ENTRY).delete()
        File(root, "old.gone/files/docs").apply { mkdirs() }.resolve("x").writeText("x")
        File(root, "prepared/files").mkdirs()
        runBlocking { manager.ageReplaced(time(0)) }
        assertEquals(1, kept().size)
        assertEquals(1, root.listFiles()!!.size)
        // An entry that cannot be read says nothing about its age.
        File(root.listFiles()!!.single(), ReplacedLibraries.ENTRY).writeText("{")
        runBlocking { manager.ageReplaced(time(100)) }
        assertEquals(1, kept().size)
    }
}
