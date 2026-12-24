package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/** The server gets the archives the copy on the tablet has made, and only those that are whole. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SharedArchivesTest : TabletCopyTestBase() {
    private val packed = ArrayList<String>()

    private fun stored(id: String) = storage.entries.values.single { it.name == copied(id).archive }

    /** Two notebooks on the tablet and in its copy; nothing is on the server yet. */
    private fun copiedLibrary(): List<String> {
        val ids = listOf(notebook("Mathe"), notebook("Deutsch"))
        assertEquals(CopyOutcome.Done, run())
        backup.onFileRead = { packed += File(it).name }
        return ids
    }

    /** Whatever the copy had: the server has every page as it is on the tablet. */
    private fun assertOnTheServer(ids: List<String>) {
        assertEquals(SyncOutcome.Done, sync())
        for (id in ids) assertArrayEquals(pageFile(id).readBytes(), inArchive(entry(id).archive, pageEntry(id)))
        assertTrue("nothing half done is left there", server.files.keys.none { it.endsWith(".part") })
    }

    @Test
    fun theVeryBytesOfTheCopyGoToTheServer() {
        val ids = copiedLibrary()
        assertOnTheServer(ids)
        assertEquals(emptyList<String>(), packed)
        for (id in ids) assertArrayEquals(stored(id).bytes, server.files.getValue("$root/docs/${entry(id).archive}"))
    }

    @Test
    fun anArchiveThatIsDamagedIsMadeAgainForBoth() {
        val ids = copiedLibrary()
        val good = stored(ids[0]).bytes
        stored(ids[0]).bytes = good.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertOnTheServer(ids)
        assertEquals("only what is damaged", listOf(pageFile(ids[0]).name), packed)
        // The next run of the copy looks at it, although nothing changed and the week is not over.
        run()
        for (id in ids) assertWholePage(id)
        assertWhole(found().single())
    }

    private fun assertWholePage(id: String) {
        val bytes = stored(id).bytes
        ZipInputStream(bytes.inputStream()).use { zip ->
            val names = generateSequence { zip.nextEntry }.map { it.name to zip.readBytes() }.toMap()
            assertArrayEquals(pageFile(id).readBytes(), names[pageEntry(id)])
        }
    }

    @Test
    fun anArchiveThatCannotBeReadOrIsCutOffDoesNotHoldUpTheServer() {
        val ids = copiedLibrary()
        stored(ids[0]).let { it.bytes = it.bytes.copyOf(it.bytes.size - 20) }
        val unreadable = stored(ids[1]).path
        storage.failRead = { if (it == unreadable) IOException("EIO") else null }
        assertOnTheServer(ids)
        assertEquals(2, packed.size)
    }

    @Test
    fun withoutTheCopyTheServerMakesItsOwn() {
        val ids = copiedLibrary()
        runBlocking { copy.setEnabled(false) }
        assertOnTheServer(ids)
        assertEquals(2, packed.size)
        // The storage is gone: the same as none.
        runBlocking { copy.setEnabled(true) }
        write(ids[0])
        assertEquals(CopyOutcome.Done, run())
        storage.gone = true
        assertOnTheServer(ids)
        assertEquals(3, packed.size)
    }
}
