package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** Libraries that released versions wrote (`golden/`, see `UpgradeTest`) get their second leg, too. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class OlderLibraryTest {
    private val library = SafeLibrary()

    @After
    fun tearDown() = library.close()

    private fun golden(version: String) {
        library.stop()
        val source = File("src/test/resources/golden/$version")
        assertTrue(source.isDirectory)
        library.deleteDatabase()
        File(source, "databases").copyRecursively(library.database.parentFile!!, overwrite = true)
        File(source, "files").copyRecursively(library.context.filesDir, overwrite = true)
    }

    private fun check(version: String) {
        golden(version)
        library.restart()
        val rows = library.rows("open_tabs", "search_index")
        val files = library.pageFiles()
        library.leave()
        assertEquals(
            "copied before this version opened it, and after the check of the day",
            listOf("daily", "update"), library.app.librarySafety.copies.list().map { it.folder.name.substringBefore('-') },
        )
        assertTrue(library.app.integrity.pending.value.isEmpty())

        // The database and all its copies are gone.
        library.restart {
            library.deleteDatabase()
            library.deleteCopies()
        }
        // Tabs are of the moment, and what was read from the pages is read again.
        library.assertRows(rows, "open_tabs", "search_index")
        assertEquals(files, library.pageFiles())
        assertEquals(listOf(IntegrityEvent.LibraryRebuilt(wholeLibrary = true, withFound = false)), library.app.integrity.pending.value)

        // The older version left no descriptions, and the copy was lost as well: what was written is there.
        golden(version)
        DatabaseSafety.directory(library.context).deleteRecursively()
        library.deleteDescriptions()
        val written = library.docs.walkTopDown().filter { it.name.endsWith(".bnp") && it.length() > PageFiles.EMPTY_PAGE_BYTES }.map { it.name.removeSuffix(".bnp") }.toSet()
        File(library.docs, DeletionNotes.FILE_NAME).delete()
        library.restart(background = false) { library.deleteDatabase() }
        val pages = runBlocking { library.app.db.safetyDao().getPageFileRefs().map { it.id }.toSet() }
        assertEquals("every page that was written on", emptySet<String>(), written - pages)
        assertEquals(files, library.pageFiles())
    }

    @Test fun aLibraryOfVersion10CanBeRebuilt() = check("1.0")
    @Test fun aLibraryOfVersion11CanBeRebuilt() = check("1.1")

    @Test
    fun backupsHoldTheLibraryAndNotWhatTheAppNotesForItself() = runBlocking {
        library.start()
        val filled = library.fill()
        library.leave()
        val trash = library.app.library.emptyTrash()
        library.leave()
        val out = ByteArrayOutputStream()
        BackupManager(library.app).exportTo(out)
        val names = buildList {
            ZipInputStream(out.toByteArray().inputStream()).use { zip -> while (true) add((zip.nextEntry ?: break).name) }
        }
        assertTrue("$trash", names.any { filled.notes in it })
        val own = names.filter { name -> listOf("notebook.json", "library.json", ".deleted.json", "copy.json", "trash-clock.json", "reserve.bin").any { name.endsWith(it) } }
        assertEquals(emptyList<String>(), own)
    }
}
