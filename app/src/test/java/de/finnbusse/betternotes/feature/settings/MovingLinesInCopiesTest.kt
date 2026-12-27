package de.finnbusse.betternotes.feature.settings

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipInputStream

/**
 * A line goes from one page to the other while the notebook is copied, at every file that is read for
 * it once: the copy on the tablet and the one on the server have it, whichever page was read first.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class MovingLinesInCopiesTest : TabletCopyTestBase() {
    private enum class Way { UP, DOWN }

    private fun payload(text: String) = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = text))

    /** A notebook with two pages; a text box is open on the first, and [LINE] is on the one it leaves. */
    private inner class Notebook(private val way: Way, isTyping: Boolean, isKnown: Boolean) {
        val id: String = notebook("Physik", pages = 2)
        private val pages: List<EnginePage> = runBlocking { listOf(0, 1).map { app.pageStore.acquire(id, page(id, it)) } }
        private val from = pages[if (way == Way.UP) 1 else 0]
        private val to = pages[if (way == Way.UP) 0 else 1]
        private var line = 0L
        var isMoved = false
            private set

        init {
            val box = RealInk.text(pages[0].handle, 60f, 90f, 200f, 30f, TextPayload(text = TYPED.take(8)))
            app.pageStore.markChanged(pages[0])
            save()
            if (isKnown) {
                run()
                sync()
            }
            line = RealInk.text(from.handle, 60f, 190f, 200f, 30f, TextPayload(text = LINE))
            app.pageStore.markChanged(from)
            save()
            if (isTyping) app.pageStore.draft(pages[0], box, payload(TYPED), 48f)
        }

        private fun save() = runBlocking { assertTrue(app.pageStore.flushAll()) }

        /** As the editor lets page text flow. */
        fun move() {
            isMoved = true
            app.pageStore.moveContent(pages) {
                RealInk.text(to.handle, 60f, 190f, 200f, 30f, TextPayload(text = LINE))
                NativeEngine.elementRemove(from.handle, line, FloatArray(4))
                pages.forEach(app.pageStore::markChanged)
                listOf(to, from)
            }
            runBlocking { app.pageStore.awaitMoved() }
            save()
        }

        fun close() {
            pages.forEach(app.pageStore::release)
            save()
        }
    }

    private fun textsIn(archive: ByteArray): List<String> = ZipInputStream(archive.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.filter { it.name.startsWith("files/docs/") && it.name.endsWith(".bnp") }.flatMap { texts(zip.readBytes()) }.toList()
    }

    private fun texts(page: ByteArray): List<String> {
        val file = File(context.cacheDir, "looked-at-${System.nanoTime()}.bnp").apply { writeBytes(page) }
        val handle = NativeEngine.pageOpen(file.path)
        try {
            assertEquals(NativeEngine.HEALTH_OK, NativeEngine.pageHealth(handle))
            return Regex("\"text\\\\*\":\\\\*\"([^\"\\\\]*)").findAll(NativeEngine.elementsJson(handle, NativeEngine.KIND_TEXT)).map { it.groupValues[1] }.toList()
        } finally {
            NativeEngine.pageClose(handle)
            file.delete()
        }
    }

    /** Copies a new notebook as often as files are read for one copy, and moves the line one file later each time. */
    private fun atEveryFile(way: Way, isTyping: Boolean, isKnown: Boolean, copying: (Notebook, onRead: (String) -> Unit) -> ByteArray) {
        var step = 0
        do {
            val notebook = Notebook(way, isTyping, isKnown)
            var reads = 0
            val texts = textsIn(copying(notebook) { name -> if (notebook.id in name && reads++ == step) notebook.move() })
            val at = "$way typing=$isTyping known=$isKnown, at file $step: $texts"
            assertTrue(at, LINE in texts)
            assertTrue(at, (if (isTyping) TYPED else TYPED.take(8)) in texts)
            notebook.close()
            delete(notebook.id)
            step++
        } while (notebook.isMoved)
        assertTrue("only $step", step > 3)
    }

    private fun inEveryCase(copying: (Notebook, onRead: (String) -> Unit) -> ByteArray) {
        for (way in Way.entries) for (isTyping in listOf(false, true)) for (isKnown in listOf(false, true)) atEveryFile(way, isTyping, isKnown, copying)
    }

    @Test
    fun theCopyOnTheTabletHasALineThatMoves() = inEveryCase { notebook, onRead ->
        copy.onFileRead = onRead
        assertEquals(CopyOutcome.Done, run())
        copy.onFileRead = null
        storage.entries.getValue("$ownFolder/docs/${copied(notebook.id).archive}").bytes
    }

    @Test
    fun theServerHasALineThatMoves() = inEveryCase { notebook, onRead ->
        backup.onFileRead = onRead
        assertEquals(SyncOutcome.Done, sync())
        backup.onFileRead = null
        server.files.getValue("$root/docs/${entry(notebook.id).archive}")
    }

    private companion object {
        const val LINE = "Zeile"
        const val TYPED = "Merksatz und mehr"
    }
}
