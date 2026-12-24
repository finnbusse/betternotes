package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** A notebook that is copied or deleted is there completely or not at all, at every moment. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class WholeDocumentsTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val library = SafeLibrary()
    private val app get() = library.app

    @After
    fun close() {
        DurableFiles.watcher = null
        library.close()
    }

    private fun notebook(title: String, pages: Int): Pair<String, List<String>> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, title)
        repeat(pages - 1) { app.pages.addPage(doc.id) }
        val ids = library.pageIds(doc.id)
        ids.forEachIndexed { index, id -> repeat(index + 1) { library.ink(doc.id, id, 60f + 25f * it) } }
        app.pageStore.flushAll()
        doc.id to ids
    }

    private fun strokes(docId: String, pageId: String): Int = runBlocking {
        app.pageStore.withPage(docId, pageId, allowReadOnly = true) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) }.also { app.pageStore.awaitClosed() }
    }

    private fun titles() = runBlocking { app.db.safetyDao().getDocuments().map { it.title }.sorted() }
    private fun folders() = library.docs.list().orEmpty().filter { it != DeletionNotes.FILE_NAME }.toSet()

    private fun damage(file: File) = file.writeBytes(file.readBytes().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x55).toByte() })

    /** The disk as it was before each change of names, while [work] ran. */
    private fun images(every: (DurableFiles.Step) -> Boolean, work: suspend () -> Unit): List<DiskImage> {
        val images = ArrayList<DiskImage>()
        DurableFiles.watcher = { step -> if (every(step)) images += DiskImage(library.context, File(temp.root, "at${images.size}")).take() }
        runBlocking { work() }
        DurableFiles.watcher = null
        return images
    }

    /** The app ends while the files go: at the next start nothing of the notebook is left, and nothing of it comes back with a backup made before. */
    @Test
    fun aDeletionCutShortAnywhereLeavesNoHalfNotebook() {
        library.start()
        val (keep, _) = notebook("Physik", 1)
        val (gone, _) = notebook("Alt", 3)
        library.leave()
        runBlocking { app.library.trashDocuments(listOf(gone)) }
        val images = images({ it is DurableFiles.Step.Delete || (it is DurableFiles.Step.Rename && it.to.name.startsWith(".going-")) }) { app.library.emptyTrash() }
        assertTrue("${images.size}", images.size > 4)
        for ((n, image) in images.withIndex()) {
            library.restart(background = false) { image.put() }
            // The backup of the night comes before anything is cleared away.
            val archive = ByteArrayOutputStream().also { runBlocking { BackupManager(app).exportTo(it) } }.toByteArray()
            library.restart()
            assertEquals("step $n", listOf("Physik"), titles())
            assertEquals("step $n: nothing is left", setOf(keep), folders())
            assertTrue(runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(archive)) } is RestoreResult.Success)
            library.restart()
            assertEquals("step $n: after the restore", listOf("Physik"), titles())
        }
    }

    /** The app ends while a notebook is copied: the original is untouched, and no half copy turns up. */
    @Test
    fun aCopyCutShortAnywhereIsNoNotebook() {
        library.start()
        val (docId, ids) = notebook("Physik", 3)
        val picture = File(app.files.assetsDir(docId), "bild.png").apply { writeBytes(ByteArray(3000) { it.toByte() }) }
        library.leave()
        // As the storage may have it when the power goes before the copy is on disk: a page file cut in half.
        val images = images({ it is DurableFiles.Step.Rename && it.from.name.startsWith(".copy-") }) { assertNotNull(app.library.duplicateDocument(docId, "Physik (Kopie)")) }
        assertEquals(1, images.size)
        library.restart {
            images.single().put()
            val copy = library.docs.listFiles()!!.single { it.name.startsWith(".copy-") }
            val torn = File(copy, "pages").listFiles()!!.first()
            torn.writeBytes(torn.readBytes().copyOf(torn.length().toInt() / 2))
        }
        assertEquals(listOf("Physik"), titles())
        assertEquals("cleared away", setOf(docId), folders())
        assertEquals(listOf(1, 2, 3), ids.map { strokes(docId, it) })
        runBlocking { app.library.duplicateDocument(docId, "Physik (Kopie)") }
        val copy = runBlocking { app.db.safetyDao().getDocuments() }.single { it.id != docId }
        assertEquals(listOf(1, 2, 3), library.pageIds(copy.id).map { strokes(copy.id, it) })
        assertEquals(picture.length(), File(app.files.assetsDir(copy.id), "bild.png").length())
        assertEquals(setOf(docId, copy.id), folders())
    }

    /** A page the engine mends from its previous state is as good in the copy as it is itself. */
    @Test
    fun theCopyOfADamagedPageCanBeRead() {
        library.start()
        val (docId, ids) = notebook("Physik", 3)
        assertTrue("saved twice", app.files.previousPageFile(docId, ids[2]).isFile)
        damage(library.pageFile(docId, ids[2]))
        val id = runBlocking { app.library.duplicateDocument(docId, "Kopie") }!!
        assertEquals("what the state before has", 2, strokes(id, library.pageIds(id)[2]))
        val page = runBlocking { app.pages.duplicatePage(ids[2]) }!!
        assertEquals(2, strokes(docId, page.id))
        assertEquals("the page itself", 2, strokes(docId, ids[2]))
        val healthy = runBlocking { app.pages.duplicatePage(ids[1]) }!!
        assertFalse("nothing superfluous", app.files.previousPageFile(docId, healthy.id).exists())
    }
}
