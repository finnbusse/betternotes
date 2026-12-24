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
import java.util.concurrent.Executor
import kotlin.random.Random

/**
 * When a page file is written while somebody writes (`docs/DATA-SAFETY.md`, "When pages are
 * written"), on a clock of its own: often enough that nothing depends on a log that does not have
 * it, and not in the middle of every line when the log has everything.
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

    /** One page: when each stroke was made, and how many of them the log and the file have. */
    private class Paper(private val now: () -> Long) : PageStore.Engine {
        val made = ArrayList<Long>()
        val saves = ArrayList<Long>()
        var syncs = 0

        /** False: the log cannot be written. */
        var logWorks = true
        private var appended = 0
        private var inLog = 0
        private var inFile = 0

        /** The longest any stroke was not in the page file, and neither there nor in the log. */
        var behind = 0L
        var unsafe = 0L

        fun stroke() {
            made += now()
        }

        override fun open(path: String): Long = 1
        override fun close(handle: Long) = Unit
        override fun isDirty(handle: Long): Boolean = inFile < made.size
        override fun save(handle: Long): Boolean {
            if (!isDirty(handle)) return false
            behind = maxOf(behind, now() - made[inFile])
            made.getOrNull(maxOf(inFile, inLog))?.let { unsafe = maxOf(unsafe, now() - it) }
            inFile = made.size
            saves += now()
            return true
        }

        override fun log(handle: Long, sync: Boolean): Boolean {
            check(logWorks) { "os error 28" }
            appended = made.size
            if (sync) {
                syncs++
                inLog = appended
            }
            return maxOf(inLog, inFile) == made.size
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
            paper = Paper { testScheduler.currentTime }
            paper.logWorks = logWorks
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
    fun aLessonIsSavedInItsPausesAndNotInTheMiddleOfEveryLine() {
        for (seed in 0 until 5) {
            val paper = writeALesson(seed, logWorks = true)
            val withoutLog = writeALesson(seed, logWorks = false)
            assertEquals("the same lesson", withoutLog.made, paper.made)
            val what = "${paper.made.size} strokes: ${paper.saves.size} saves, ${withoutLog.saves.size} without a log, ${paper.syncs} syncs of the log"
            println(what)
            val pauses = 1 + paper.made.zipWithNext().count { (a, b) -> b - a >= PageStore.SAVE_DEBOUNCE_MS }
            assertTrue("$what, $pauses pauses", paper.saves.size <= pauses + pauses / 5 && paper.saves.size * 3 < withoutLog.saves.size)
            assertTrue(what, paper.syncs <= paper.made.size)
            assertTrue("${paper.behind}", paper.behind <= PageStore.SAVE_MAX_WAIT_LOGGED_MS)
        }
    }

    @Test
    fun withoutALogNoStrokeWaitsLongerThanItAlwaysDid() {
        val paper = writeALesson(1, logWorks = false)
        assertTrue("${paper.saves.size} saves", paper.saves.size > 150)
        assertTrue("${paper.behind}", paper.behind <= PageStore.SAVE_MAX_WAIT_MS)
        assertEquals(paper.behind, paper.unsafe)
    }

    @Test
    fun aLogThatFailsInTheMiddleOfALineIsNotWaitedFor() = runTest {
        val paper = Paper { testScheduler.currentTime }
        val store = store(paper)
        val page = store.acquire("d", "p")
        suspend fun write(ms: Long) {
            val end = testScheduler.currentTime + ms
            while (testScheduler.currentTime < end) {
                paper.stroke()
                store.markChanged(page)
                delay(400)
            }
        }
        write(12_000)
        assertEquals("the log has it", emptyList<Long>(), paper.saves)
        paper.logWorks = false
        write(20_000)
        assertTrue("${paper.saves}", paper.saves.first() <= 12_000 + PageStore.SAVE_MAX_WAIT_MS)
        assertTrue("${paper.unsafe}", paper.unsafe <= PageStore.SAVE_MAX_WAIT_MS)
        val before = paper.saves.size
        paper.logWorks = true
        write(35_000)
        assertTrue("and it is trusted again: ${paper.saves}", paper.saves.size <= before + 2)
        store.release(page)
    }

    /** The disk is busy for so long that a sync does not come back. */
    @Test
    fun aSyncThatHangsIsNotTakenForOneThatIsDone() = runTest {
        val paper = Paper { testScheduler.currentTime }
        val hanging = object : PageStore.Engine by paper {
            // What it has appended may be gone after a power cut, so this is not a yes.
            override fun log(handle: Long, sync: Boolean): Boolean = false
        }
        val store = store(hanging)
        val page = store.acquire("d", "p")
        repeat(50) {
            paper.stroke()
            store.markChanged(page)
            delay(400)
        }
        assertTrue("${paper.behind}", paper.saves.size >= 3 && paper.behind <= PageStore.SAVE_MAX_WAIT_MS)
        store.release(page)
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
        override fun log(handle: Long, sync: Boolean): Boolean = NativeEngine.pageLog(handle, sync)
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

    private fun strokesOn(page: EnginePage): Int = NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_STROKE)

    @Test
    fun halfAMinuteWithoutThePageFileIsBackWhenTheAppWasKilled() {
        val (docId, pageId) = newPage()
        val real = RealPages()
        var strokes = 0
        runTest {
            val store = store(real)
            strokes = writeOn(store, store.acquire(docId, pageId), 29_000)
            assertEquals("only the log has it", 0, real.saves)
            store.invalidateAll(save = false)
        }
        assertFalse(app.files.pageFile(docId, pageId).exists())
        runBlocking {
            val page = app.pageStore.acquire(docId, pageId)
            assertEquals(strokes, strokesOn(page))
            app.pageStore.release(page)
        }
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
            strokes = writeOn(store, page, 25_000)
            assertEquals(0, real.saves)
            NativeEngine.selectAll(page.handle, NativeEngine.KIND_ALL, FloatArray(4))
            assertTrue(NativeEngine.selectionDelete(page.handle, FloatArray(4)))
            store.markChanged(page)
            delay(PageStore.SAVE_DEBOUNCE_MS + 1)
            assertEquals("the page as it was, then as it is", 2, real.saves)
            assertFalse(real.isDirty(page.handle))
            store.release(page)
        }
        val state = app.earlierStates.of(docId, pageId).single()
        val handle = NativeEngine.pageOpen(state.file.path)
        assertEquals(strokes, NativeEngine.pageElementCount(handle, NativeEngine.KIND_STROKE))
        NativeEngine.pageClose(handle)
    }
}
