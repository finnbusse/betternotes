package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import de.finnbusse.betternotes.testing.RealInk
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The system may start the app for a waiting server backup, before anybody opened the page on
 * which the app was killed (`docs/DATA-SAFETY.md`, page logs).
 */
@RunWith(AndroidJUnit4::class)
class ServerBackupLogTest : ServerBackupTestBase() {
    private fun strokes(docId: String): Int = runBlocking {
        app.pageStore.withPage(docId, page(docId)) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_STROKE) }
    }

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

    @Test
    fun theServerGetsWhatOnlyTheLogHadAndNeverTheLog() {
        val id = notebook("Analysis")
        assertEquals(SyncOutcome.Done, sync())
        writeAndDie(id)
        assertEquals(SyncOutcome.Done, sync())
        for ((name, bytes) in server.files) {
            if (!name.endsWith(".zip")) continue
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip -> generateSequence { zip.nextEntry }.forEach { assertFalse(it.name, ".log" in it.name) } }
        }
        switchToRestoredDevice("new")
        assertEquals(2, strokes(id))
        assertEquals("nothing to do", SyncOutcome.Done, sync())
    }
}
