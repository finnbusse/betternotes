package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.TrashFolder
import de.finnbusse.betternotes.core.data.TrashItem
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/** What describes a deleted page, when it was not finished, is damaged, or was to go for good. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TrashFolderTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val library = SafeLibrary()
    private val app get() = library.app

    @After
    fun close() {
        DurableFiles.watcher = null
        library.close()
    }

    /** A notebook whose pages have one stroke, two strokes and so on. */
    private fun notebook(title: String, pages: Int): Pair<String, List<String>> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        repeat(pages - 1) { app.pages.addPage(doc.id) }
        val ids = library.pageIds(doc.id)
        ids.forEachIndexed { index, id -> write(doc.id, id, index + 1) }
        app.pageStore.flushAll()
        doc.id to ids
    }

    private fun write(docId: String, pageId: String, count: Int) = RealInk.fill(app, docId, pageId) { page ->
        repeat(count) { RealInk.scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 200f, 60f + 25f * it) }
    }

    private fun strokes(docId: String, pageId: String): Int = runBlocking {
        app.pageStore.withPage(docId, pageId) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) }.also { app.pageStore.awaitClosed() }
    }

    private fun trash(): List<TrashItem> = runBlocking { app.trash.refresh(); app.trash.items.value }

    private fun flip(file: File, at: Long) = RandomAccessFile(file, "rw").use {
        it.seek(at)
        val before = it.read()
        it.seek(at)
        it.write(before xor 4)
    }

    /**
     * The app ends at every step of writing the description of a page that is being deleted. The page
     * is still there, the user writes on it, and some day the database is lost.
     */
    @Test
    fun aDeletionThatNeverBeganDoesNotHideThePageLater() {
        library.start()
        val (docId, ids) = notebook("Physik", 2)
        library.leave()
        val images = ArrayList<DiskImage>()
        DurableFiles.watcher = { step ->
            if (step is DurableFiles.Step.Rename && step.to.name in setOf(TrashFolder.ABOUT, TrashFolder.SEARCH)) {
                images += DiskImage(library.context, File(temp.root, "at${images.size}")).take()
            }
        }
        runBlocking { app.pages.deletePages(docId, listOf(ids[1])) }
        DurableFiles.watcher = null
        assertEquals("search.json and about.json", 2, images.size)
        for ((n, image) in images.withIndex()) {
            library.restart { image.put() }
            assertEquals("step $n: nothing happened", ids, library.pageIds(docId))
            assertTrue("step $n", trash().isEmpty())
            library.leave()
            library.restart { library.deleteDatabase() }
            assertEquals("step $n", ids, library.pageIds(docId))
            assertEquals(listOf(1, 2), ids.map { strokes(docId, it) })
            // The database goes in the very moment the app ends.
            library.restart {
                image.put()
                library.deleteDatabase()
            }
            assertEquals("step $n", ids, library.pageIds(docId))
            assertEquals(listOf(1, 2), ids.map { strokes(docId, it) })
        }
    }

    /** The same left behind by an earlier version of the app: a folder with nothing but the search index. */
    @Test
    fun aFolderWithoutADescriptionSaysNothing() {
        library.start()
        val (docId, ids) = notebook("Physik", 1)
        library.leave()
        val folder = File(app.files.trashDir(docId), ids[0]).apply { mkdirs() }
        File(folder, "search.json").writeText("""{"rows":[],"indexedModifiedAt":null,"language":null}""")
        library.restart { library.deleteDatabase() }
        assertEquals(ids, library.pageIds(docId))
        assertEquals("Physik", runBlocking { app.library.getDocument(docId) }!!.title)
        assertTrue("it is cleared away", !folder.exists())
    }

    @Test
    fun oneDamagedBitInADescriptionHidesNothing() {
        library.start()
        val (docId, ids) = notebook("Physik", 2)
        runBlocking { app.pages.deletePages(docId, listOf(ids[1])) }
        val record = trash().single().record
        val folder = trash().single().folder!!
        for (name in listOf(TrashFolder.ABOUT, TrashFolder.SEARCH)) {
            val file = File(folder, name)
            for (at in 0 until file.length() step file.length() / 40) {
                val whole = file.readBytes()
                flip(file, at)
                assertEquals("$name at $at", listOf(record), trash().map { it.record })
                file.writeBytes(whole)
            }
            flip(file, file.length() / 2)
            library.restart()
            assertTrue("$name is written again", TrashFolder.isWhole(folder))
            assertEquals(listOf(record), trash().map { it.record })
        }
        runBlocking { app.trash.restore(trash()) }
        assertEquals(ids, library.pageIds(docId))
        assertEquals(2, strokes(docId, ids[1]))
    }

    /** Both copies are gone: the ink is there, and so is the page, in the notebook it was in. */
    @Test
    fun aPageInTheTrashWithoutAnyDescriptionIsStillShown() {
        library.start()
        val (docId, ids) = notebook("Physik", 3)
        val sound = app.files.audioFile(docId, "a.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        runBlocking {
            app.db.recordingDao().upsert(RecordingEntity("rec", docId, ids[0], "Vorlesung", sound.name, 1_700_000_000_000, 90_000, 3))
            app.pages.deletePages(docId, listOf(ids[1]))
            app.trash.deleteRecording("rec")
        }
        val folders = trash().associate { it.id to it.folder!! }
        assertEquals(setOf(ids[1], "rec"), folders.keys)
        library.restart {
            for (folder in folders.values) for (name in listOf(TrashFolder.ABOUT, TrashFolder.SEARCH)) File(folder, name).writeText("{")
        }
        assertEquals(setOf(ids[1], "rec"), trash().mapTo(HashSet()) { it.id })
        assertTrue("described again", folders.values.all(TrashFolder::isWhole))
        assertEquals(0, runBlocking { app.trash.restore(trash()) }.failed)
        assertEquals("at the end of its notebook", listOf(ids[0], ids[2], ids[1]), library.pageIds(docId))
        assertEquals(2, strokes(docId, ids[1]))
        assertArrayEquals(byteArrayOf(1, 2, 3), app.files.audioFile(docId, runBlocking { app.db.recordingDao().get("rec") }!!.fileName).readBytes())
        assertTrue(trash().isEmpty())
    }

    /** Even when the notebook was deleted for good since, its pictures wait for the page. */
    @Test
    fun aPageWithoutDescriptionOutlivesItsNotebook() {
        library.start()
        val (docId, ids) = notebook("Physik", 2)
        val picture = File(app.files.assetsDir(docId), "bild.png").apply { writeBytes(byteArrayOf(9, 9)) }
        runBlocking { app.pages.deletePages(docId, listOf(ids[1])) }
        val folder = trash().single().folder!!
        for (name in listOf(TrashFolder.ABOUT, TrashFolder.SEARCH)) File(folder, name).writeText("{")
        runBlocking {
            app.library.trashDocuments(listOf(docId))
            app.library.deleteTrashedDocuments(listOf(docId))
        }
        assertTrue(!File(library.docs, docId).exists())
        library.restart()
        runBlocking { app.trash.restore(trash()) }
        assertEquals(listOf(ids[1]), library.pageIds(docId))
        assertEquals(2, strokes(docId, ids[1]))
        assertArrayEquals(byteArrayOf(9, 9), File(app.files.assetsDir(docId), picture.name).readBytes())
    }

    /** What a later version of the app described differently is not touched. */
    @Test
    fun aDescriptionOfALaterVersionIsLeftAlone() {
        library.start()
        val (docId, ids) = notebook("Physik", 2)
        runBlocking { app.pages.deletePages(docId, listOf(ids[1])) }
        val folder = trash().single().folder!!
        val later = SafetyFile.seal("""{"kind":"page"}""")
        File(folder, TrashFolder.ABOUT).writeText(later)
        val before = folder.listFiles()!!.associate { it.name to it.readText() }
        library.restart()
        assertTrue(trash().isEmpty())
        assertEquals(before, folder.listFiles()!!.associate { it.name to it.readText() })
    }

    /** The power goes while the trash is being emptied, or right after it. */
    @Test
    fun whatWasDeletedForGoodIsGoneBeforeAnythingOfItIs() {
        library.start()
        val (docId, ids) = notebook("Physik", 3)
        runBlocking { app.pages.deletePages(docId, ids.take(2)) }
        val steps = ArrayList<String>()
        DurableFiles.watcher = { step ->
            when (step) {
                is DurableFiles.Step.Rename -> if (step.to.name.startsWith(".going-")) steps += "gone"
                is DurableFiles.Step.Delete -> if (step.file.path.startsWith(app.files.trashRoot.path)) steps += "deleted"
                DurableFiles.Step.Synced -> steps += "synced"
            }
        }
        runBlocking { app.trash.empty() }
        DurableFiles.watcher = null
        val gone = steps.lastIndexOf("gone")
        assertEquals(2, steps.count { it == "gone" })
        assertTrue("$steps", steps.indexOf("deleted") > gone && "synced" in steps.subList(gone, steps.indexOf("deleted")))
        assertNull(app.files.trashDir(docId).list()?.firstOrNull())
    }
}
