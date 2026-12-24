package de.finnbusse.betternotes.core.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.EarlierStates
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executor
import kotlin.random.Random

/**
 * When a page file is written while somebody writes (`docs/DATA-SAFETY.md`, "When pages are
 * written"), on a clock of its own: a moment after the pen rests, and never more than five seconds
 * after a stroke, whatever the log of the page does. What those five seconds are good for is here, too.
 */
@RunWith(AndroidJUnit4::class)
class PageRhythmTest {
    private val app: AppContainer = testContainer()
    private val direct = Executor { it.run() }
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().setQueryExecutor(direct).setTransactionExecutor(direct).build()

    @After
    fun tearDown() {
        app.scope.cancel()
        app.db.close()
        db.close()
    }

    /** One page: when each stroke was made and when the file was written. */
    private class Paper(private val now: () -> Long, private val logWorks: Boolean) : PageStore.Engine {
        val made = ArrayList<Long>()
        val saves = ArrayList<Long>()
        var syncs = 0
        private var inFile = 0

        /** The longest any stroke was not in the page file. */
        var behind = 0L

        fun stroke() {
            made += now()
        }

        override fun open(path: String): Long = 1
        override fun close(handle: Long) = Unit
        override fun isDirty(handle: Long): Boolean = inFile < made.size
        override fun save(handle: Long): Boolean {
            if (!isDirty(handle)) return false
            behind = maxOf(behind, now() - made[inFile])
            inFile = made.size
            saves += now()
            return true
        }

        override fun log(handle: Long, sync: Boolean) {
            check(logWorks) { "os error 28" }
            if (sync) syncs++
        }
    }

    private fun TestScope.store(engine: PageStore.Engine, earlier: EarlierStates? = null): PageStore {
        val io = StandardTestDispatcher(testScheduler)
        val clock = { testScheduler.currentTime }
        return PageStore(app.files, db.pageDao(), db.documentDao(), CoroutineScope(io), io, engine, earlier = earlier, clock = clock)
    }

    /**
     * 45 minutes: lines of eight words with a stroke every 0.4 seconds, 3 to 60 seconds of listening
     * after each, now and then some minutes. [stroke] is called at the end of each one.
     */
    private suspend fun TestScope.lesson(seed: Int, stroke: () -> Unit) {
        val random = Random(seed)
        while (testScheduler.currentTime < 45 * 60_000L) {
            repeat(8) {
                repeat(random.nextInt(4, 9)) {
                    delay(random.nextLong(120, 350))
                    stroke()
                    delay(random.nextLong(80, 250))
                }
                delay(random.nextLong(200, 700))
            }
            delay(random.nextLong(3_000, 60_000))
            if (random.nextInt(100) < 3) delay(random.nextLong(120_000, 300_000))
        }
    }

    private fun writeALesson(seed: Int, logWorks: Boolean): Paper {
        lateinit var paper: Paper
        runTest {
            paper = Paper({ testScheduler.currentTime }, logWorks)
            val store = store(paper)
            val page = store.acquire("d", "p")
            lesson(seed) {
                paper.stroke()
                store.markChanged(page)
            }
            delay(PageStore.SAVE_DEBOUNCE_MS)
            assertFalse("the pause has saved everything", paper.isDirty(1))
            store.release(page)
        }
        return paper
    }

    @Test
    fun noStrokeWaitsMoreThanFiveSecondsForThePageFile() {
        for (seed in 0 until 5) {
            val paper = writeALesson(seed, logWorks = true)
            val what = "${paper.made.size} strokes, ${paper.saves.size} saves, ${paper.syncs} syncs of the log, ${paper.behind} ms"
            println(what)
            assertTrue(what, paper.behind <= 5_000)
            val pauses = 1 + paper.made.zipWithNext().count { (a, b) -> b - a >= PageStore.SAVE_DEBOUNCE_MS }
            assertTrue("$what: in the pauses and every five seconds between", paper.saves.size <= pauses + 45 * 60 / 5)
            assertTrue(what, paper.syncs <= paper.made.size)
            assertEquals("a log that cannot be written changes nothing", paper.saves, writeALesson(seed, logWorks = false).saves)
        }
    }

    /** The real engine and its files, with a count of the page files it writes. */
    private class RealPages : PageStore.Engine {
        var saves = 0
        override fun open(path: String): Long = NativeEngine.pageOpen(path)
        override fun close(handle: Long) = NativeEngine.pageClose(handle)
        override fun save(handle: Long): Boolean = NativeEngine.pageSave(handle).also { if (it) saves++ }
        override fun saveErased(handle: Long, until: Long): Boolean = NativeEngine.pageSaveErased(handle, until).also { if (it) saves++ }
        override fun revision(handle: Long): Long = NativeEngine.pageRevision(handle)
        override fun isDirty(handle: Long): Boolean = NativeEngine.pageIsDirty(handle)
        override fun log(handle: Long, sync: Boolean) = NativeEngine.pageLog(handle, sync)
        override fun recovery(handle: Long): Int = NativeEngine.pageRecovery(handle)
    }

    private fun newPage(): Pair<String, String> = runBlocking {
        val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Notes")
        doc.id to app.pages.getFirstPage(doc.id)!!.id
    }

    /** Writes for [ms] without a pause; the number of strokes. */
    private suspend fun TestScope.writeOn(store: PageStore, page: EnginePage, ms: Long): Int {
        val end = testScheduler.currentTime + ms
        var strokes = 0
        while (testScheduler.currentTime < end) {
            RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 110f, 80f + 6 * strokes++)
            store.markChanged(page)
            delay(400)
        }
        return strokes
    }

    private fun clear(store: PageStore, page: EnginePage) {
        NativeEngine.selectAll(page.handle, NativeEngine.KIND_ALL, FloatArray(4))
        assertTrue(NativeEngine.selectionDelete(page.handle, FloatArray(4)))
        store.markChanged(page)
    }

    private fun strokesOn(page: EnginePage): Int = NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_STROKE)

    /** Writes on a new page for [ms], does [then] and ends without a word. The page and the number of strokes. */
    private fun writeAndDie(ms: Long, then: suspend TestScope.(PageStore, EnginePage) -> Unit = { _, _ -> }): Triple<String, String, Int> {
        val (docId, pageId) = newPage()
        var strokes = 0
        runTest {
            val store = store(RealPages(), app.earlierStates)
            val page = store.acquire(docId, pageId)
            strokes = writeOn(store, page, ms)
            then(store, page)
            store.invalidateAll(save = false)
        }
        return Triple(docId, pageId, strokes)
    }

    /** The strokes on the page as the next process opens it, and the most in an earlier state it can go back to. */
    private fun nextProcess(docId: String, pageId: String): Pair<Int, Int> = runBlocking {
        val page = app.pageStore.acquire(docId, pageId)
        val shown = strokesOn(page)
        app.pageStore.flushAll()
        app.pageStore.release(page)
        app.pageStore.awaitClosed()
        shown to (app.earlierStates.of(docId, pageId).maxOfOrNull { strokesIn(it.file) } ?: 0)
    }

    private fun strokesIn(file: File): Int {
        val handle = NativeEngine.pageOpen(file.path)
        return NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE).also { NativeEngine.pageClose(handle) }
    }

    @Test
    fun whatOnlyTheLogHasIsBackWhenTheAppWasKilled() {
        val (docId, pageId, strokes) = writeAndDie(4_000)
        assertFalse(app.files.pageFile(docId, pageId).exists())
        assertEquals(strokes, nextProcess(docId, pageId).first)
    }

    /** Half a minute of ink goes by mistake, and with the process goes the undo. */
    @Test
    fun whatWasErasedRightBeforeTheAppWasKilledIsAnEarlierState() {
        val (docId, pageId, strokes) = writeAndDie(28_000) { store, page ->
            clear(store, page)
            delay(1_000)
        }
        val (shown, earlier) = nextProcess(docId, pageId)
        assertEquals(0, shown)
        assertTrue("$earlier of $strokes strokes", earlier >= strokes - LAST_FIVE_SECONDS)
    }

    /** One bit in the log is another one, long after it was written. */
    @Test
    fun aDamagedLogCostsNoMoreThanTheLastFiveSeconds() {
        val (docId, pageId, strokes) = writeAndDie(28_000)
        val log = File(app.files.pageFile(docId, pageId).path + ".log")
        RandomAccessFile(log, "rw").use {
            it.seek(200)
            val old = it.read()
            it.seek(200)
            it.write(old xor 0x10)
        }
        val (shown, _) = nextProcess(docId, pageId)
        assertTrue("$shown of $strokes strokes", shown >= strokes - LAST_FIVE_SECONDS)
    }

    /** An earlier state is a file that was replaced, and this ink never was in one. */
    @Test
    fun whatIsClearedRightAfterItWasWrittenIsAnEarlierState() {
        val (docId, pageId) = newPage()
        val real = RealPages()
        var strokes = 0
        runTest {
            val store = store(real, app.earlierStates)
            val page = store.acquire(docId, pageId)
            strokes = writeOn(store, page, 4_500)
            assertEquals(0, real.saves)
            clear(store, page)
            delay(PageStore.SAVE_DEBOUNCE_MS + 1)
            assertEquals("the page as it was, then as it is", 2, real.saves)
            assertFalse(real.isDirty(page.handle))
            store.release(page)
        }
        assertEquals(strokes, strokesIn(app.earlierStates.of(docId, pageId).single().file))
    }

    /** Somebody who cannot decide gives the page more states between two saves than it remembers. */
    @Test
    fun whatWasErasedIsNotForgottenForUndoAndRedo() {
        val (docId, pageId) = newPage()
        var strokes = 0
        runTest {
            val store = store(RealPages(), app.earlierStates)
            val page = store.acquire(docId, pageId)
            strokes = writeOn(store, page, 4_500)
            clear(store, page)
            RealInk.scribble(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 70f, 700f)
            store.markChanged(page)
            repeat(40) {
                delay(2)
                assertTrue(NativeEngine.undo(page.handle, FloatArray(4)))
                store.markChanged(page)
                assertTrue(NativeEngine.redo(page.handle, FloatArray(4)))
                store.markChanged(page)
            }
            delay(PageStore.SAVE_DEBOUNCE_MS + 1)
            store.release(page)
        }
        assertEquals(strokes, app.earlierStates.of(docId, pageId).maxOf { strokesIn(it.file) })
    }

    private companion object {
        /** So many strokes of [writeOn] at most. */
        const val LAST_FIVE_SECONDS = 13
    }
}
