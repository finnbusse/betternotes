package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Somebody is typing into a text box while the library is copied: every copy has the page as it stands
 * there, and the page, its file and the box are left alone.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class OpenTextInCopiesTest : TabletCopyTestBase() {
    private lateinit var docId: String
    private lateinit var page: EnginePage
    private var box = 0L

    private fun payload(text: String) = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = text))

    /** A page with one line of ink and the text "Merksatz", which is open. */
    private fun open() = runBlocking {
        docId = notebook("Physik")
        page = app.pageStore.acquire(docId, page(docId))
        box = RealInk.text(page.handle, 60f, 90f, 200f, 30f, TextPayload(text = "Merksatz"))
        app.pageStore.markChanged(page)
        assertTrue(app.pageStore.flushAll())
    }

    /** What the box hands to the store while somebody types. */
    private fun type(text: String) = app.pageStore.draft(page, box, payload(text), 48f)

    /** The box is left, as the editor does it. */
    private fun leave(text: String) = runBlocking {
        assertTrue(NativeEngine.elementSetPayload(page.handle, box, payload(text)))
        app.pageStore.markChanged(page)
        app.pageStore.release(page)
        assertTrue(app.pageStore.flushAll())
    }

    /** The texts on the page of which [bytes] are the file, and how many lines of ink it has. */
    private fun read(bytes: ByteArray): Pair<List<String>, Int> {
        val file = File(context.cacheDir, "looked-at-${System.nanoTime()}.bnp").apply { writeBytes(bytes) }
        val handle = NativeEngine.pageOpen(file.path)
        try {
            assertEquals(NativeEngine.HEALTH_OK, NativeEngine.pageHealth(handle))
            val texts = Regex("\"text\\\\*\":\\\\*\"([^\"\\\\]*)").findAll(NativeEngine.elementsJson(handle, NativeEngine.KIND_TEXT)).map { it.groupValues[1] }.toList()
            return texts to NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE)
        } finally {
            NativeEngine.pageClose(handle)
        }
    }

    private fun pageIn(archive: ByteArray): ByteArray = ZipInputStream(archive.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.first { it.name == pageEntry(docId) }
        zip.readBytes()
    }

    private fun onServer() = read(inArchive(entry(docId).archive, pageEntry(docId))!!)
    private fun onTablet() = read(pageIn(storage.entries.getValue("$ownFolder/docs/${copied(docId).archive}").bytes))

    /** Runs [copying], and the box is as open as before, on the same page. */
    private fun undisturbed(copying: () -> Unit) {
        val file = pageFile(docId).readBytes()
        val revision = page.revision
        copying()
        assertArrayEquals("the page file", file, pageFile(docId).readBytes())
        assertEquals("the page", revision, page.revision)
        assertFalse(NativeEngine.pageIsDirty(page.handle))
        assertEquals("the page itself has the text once the box is left", listOf("Merksatz") to 1, read(file))
    }

    @Test
    fun aBackupHasWhatIsTyped() {
        open()
        type("Merksatz und mehr")
        lateinit var backup: ByteArray
        undisturbed { backup = exportFile() }
        assertEquals(listOf("Merksatz und mehr") to 1, read(pageIn(backup)))

        leave("Merksatz und noch mehr")
        assertTrue(restoreFile(backup) is RestoreResult.Success)
        assertEquals(listOf("Merksatz und mehr") to 1, read(pageFile(docId).readBytes()))
    }

    @Test
    fun theCopyOnTheTabletHasWhatIsTyped() {
        open()
        type("Merksatz und mehr")
        undisturbed { assertEquals(CopyOutcome.Done, run()) }
        assertEquals(listOf("Merksatz und mehr") to 1, onTablet())

        type("Merksatz und noch mehr")
        undisturbed { assertEquals(CopyOutcome.Done, run()) }
        assertEquals(listOf("Merksatz und noch mehr") to 1, onTablet())
    }

    @Test
    fun theServerHasWhatIsTyped() {
        open()
        type("Merksatz und mehr")
        undisturbed { assertEquals(SyncOutcome.Done, sync()) }
        assertEquals(listOf("Merksatz und mehr") to 1, onServer())

        type("Merksatz und noch mehr")
        undisturbed { assertEquals(SyncOutcome.Done, sync()) }
        assertEquals(listOf("Merksatz und noch mehr") to 1, onServer())
    }

    /** The same text is the same page: nothing goes to the server or onto the tablet a second time. */
    @Test
    fun aBoxThatIsJustOpenIsCopiedOnce() {
        open()
        type("Merksatz und mehr")
        run()
        sync()
        val archives = archivesOf(docId)
        val sent = puts("$root/docs")
        type("Merksatz und mehr")
        assertEquals(CopyOutcome.Done, run())
        assertEquals(SyncOutcome.Done, sync())
        assertEquals(archives, archivesOf(docId))
        assertEquals(sent, puts("$root/docs"))
    }

    /** Whoever takes everything out of a box to begin anew has not left it yet: what it had is in the copies. */
    @Test
    fun aBoxThatWasJustEmptiedKeepsItsTextInTheCopies() {
        open()
        app.pageStore.draft(page, box, "")
        assertEquals(listOf("Merksatz") to 1, read(pageIn(exportFile())))
    }
}
