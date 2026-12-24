package de.finnbusse.betternotes.core.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentDao
import de.finnbusse.betternotes.core.data.db.PageDao
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Stands in for the native engine; one handle per open, dirty until saved. */
private class FakeEngine : PageStore.Engine {
    private val next = AtomicInteger(1)
    val opened = ConcurrentHashMap<Long, String>()
    val closed = ConcurrentHashMap.newKeySet<Long>()
    val dirty = ConcurrentHashMap.newKeySet<Long>()
    val saves = AtomicInteger()
    @Volatile var failSaves = false
    @Volatile var blockOpen: CountDownLatch? = null
    @Volatile var blockPathContaining: String = ""

    /** Called at the beginning of every save, on its thread. */
    @Volatile var onSave: (Long) -> Unit = {}

    override fun open(path: String): Long {
        if (blockPathContaining.isNotEmpty() && path.contains(blockPathContaining)) blockOpen?.await(5, TimeUnit.SECONDS)
        return next.getAndIncrement().toLong().also { opened[it] = path }
    }

    override fun close(handle: Long) {
        closed += handle
    }

    override fun save(handle: Long): Boolean {
        saves.incrementAndGet()
        onSave(handle)
        if (failSaves) throw IllegalStateException("disk full")
        // like the engine
        check(handle !in closed) { "unknown page" }
        return dirty.remove(handle)
    }

    override fun isDirty(handle: Long): Boolean = handle in dirty
}

@RunWith(AndroidJUnit4::class)
class PageStoreTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val app: AppContainer = testContainer()
    private val engine = FakeEngine()
    private val store = PageStore(
        app.files, app.db.pageDao(), app.db.documentDao(), scope,
        engine = engine, retryDelaysMs = listOf(20, 20),
    )

    @After
    fun tearDown() {
        scope.cancel()
        app.db.close()
    }

    private suspend fun eventually(message: String, condition: () -> Boolean) {
        withTimeout(5_000) { while (!condition()) delay(10) }
        assertTrue(message, condition())
    }

    @Test
    fun aFailedSaveIsReportedAndTheUnsavedPageIsNotClosed() = runBlocking {
        val failure = async(start = CoroutineStart.UNDISPATCHED) { store.saveFailed.first() }
        val page = store.acquire("d1", "p1")
        engine.dirty += page.handle
        engine.failSaves = true
        store.markChanged(page, delayMs = 0)
        assertEquals(PageSaveFailed("d1", "p1"), withTimeout(5_000) { failure.await() })

        store.release(page)
        eventually("all retries done") { engine.saves.get() >= 4 }
        delay(100)
        assertTrue("the only copy of the ink must not be closed", page.handle !in engine.closed)

        // Storage is free again: the next flush saves and closes it.
        engine.failSaves = false
        store.flushAll()
        assertTrue(page.handle !in engine.dirty)
        assertTrue(page.handle in engine.closed)
    }

    @Test
    fun aFailedSaveOfAnOpenPageIsRetriedUntilItSucceedsWithoutAnotherChange() = runBlocking {
        val page = store.acquire("d1", "p1")
        engine.dirty += page.handle
        engine.failSaves = true
        store.markChanged(page, delayMs = 0)
        // Nobody touches the page again; the store keeps trying on its own, for longer than its list of pauses.
        eventually("retried") { engine.saves.get() >= 5 }
        assertTrue(store.hasUnsavedChanges("d1"))
        assertEquals(1, store.unsavedPageCount())
        assertFalse(store.flushAll())

        engine.failSaves = false
        eventually("saved by the next retry") { page.handle !in engine.dirty }
        assertFalse(store.hasUnsavedChanges("d1"))
        assertTrue(store.flushAll())
        assertTrue("an open page stays open", page.handle !in engine.closed)
        store.release(page)
    }

    /**
     * Leaving a notebook saves its pages and gives them back at the same moment. Whoever comes to a page
     * after it was saved and closed finds nothing to do: that is no failure, and nobody is told of one.
     */
    @Test
    fun aPageThatWasSavedAndClosedMeanwhileIsNoFailedSave() = runBlocking {
        val failures = CopyOnWriteArrayList<PageSaveFailed>()
        val watching = launch(start = CoroutineStart.UNDISPATCHED) { store.saveFailed.collect { failures += it } }
        val pages = listOf(store.acquire("d1", "p1"), store.acquire("d1", "p2"))
        val saving = CompletableDeferred<Long>()
        val goOn = CountDownLatch(1)
        engine.onSave = { handle -> if (saving.complete(handle)) goOn.await(5, TimeUnit.SECONDS) }
        engine.dirty += pages.map { it.handle }

        val flushed = async(Dispatchers.Default) { store.flushAll() }
        val first = withTimeout(5_000) { saving.await() }
        // Its turn has not come yet, and it is saved and closed by whoever gives it back.
        val other = pages.single { it.handle != first }
        store.release(other)
        eventually("closed") { other.handle in engine.closed }
        assertFalse(engine.isDirty(other.handle))
        goOn.countDown()

        assertTrue("everything is on disk", withTimeout(5_000) { flushed.await() })
        assertEquals(emptyList<PageSaveFailed>(), failures.toList())
        assertEquals(0, store.unsavedPageCount())
        watching.cancel()
        store.release(pages.single { it.handle == first })
    }

    /** Whoever leaves the app or copies the library reads the rows next: they must be as new as the files. */
    @Test
    fun aSaveThatIsUnderWayIsOverOnlyWhenItsRowsAreThere() = runBlocking {
        val writing = CompletableDeferred<Unit>()
        val written = CompletableDeferred<Unit>()
        val real = app.db.documentDao()
        val slow = object : DocumentDao by real {
            override suspend fun touchWithPage(id: String, pageId: String, pages: PageDao, now: Long) {
                writing.complete(Unit)
                written.await()
            }
        }
        val store = PageStore(app.files, app.db.pageDao(), slow, scope, engine = engine)
        val page = store.acquire("d1", "p1")
        engine.dirty += page.handle
        store.markChanged(page, delayMs = 0)
        withTimeout(5_000) { writing.await() }
        assertFalse("the file is written", engine.isDirty(page.handle))

        val flushed = async(Dispatchers.Default) { store.flushAll() }
        delay(200)
        assertFalse("the rows are still old", flushed.isCompleted)
        written.complete(Unit)
        assertTrue(withTimeout(5_000) { flushed.await() })
        store.release(page)
    }

    @Test
    fun changesThatKeepComingDoNotPutTheSaveOffForEver() = runBlocking {
        val eager = PageStore(app.files, app.db.pageDao(), app.db.documentDao(), scope, engine = engine, maxSaveDelayMs = 150)
        val page = eager.acquire("d1", "p1")
        engine.dirty += page.handle
        // A stroke every 20 ms, each asking for a save 10 s after it: without the upper bound nothing is ever written.
        val started = System.nanoTime()
        while (engine.saves.get() == 0 && System.nanoTime() - started < 3_000_000_000) {
            eager.markChanged(page, delayMs = 10_000)
            delay(20)
        }
        assertTrue("saved while changes kept coming", engine.saves.get() >= 1)
        assertTrue("and not before the bound", System.nanoTime() - started >= 100_000_000)
        eager.release(page)
    }

    @Test
    fun flushAllWaitsForAPageThatWasReleasedAMomentAgo() = runBlocking {
        val page = store.acquire("d1", "p1")
        engine.dirty += page.handle
        store.release(page)
        // The page is in nobody's hands while its last save runs; "everything is on disk" must include it.
        assertTrue(store.flushAll())
        assertTrue(page.handle !in engine.dirty)
        assertTrue(page.handle in engine.closed)
    }

    @Test
    fun readingAPageDoesNotBlockOtherPages() = runBlocking {
        val gate = CountDownLatch(1)
        engine.blockOpen = gate
        engine.blockPathContaining = "slow"
        val reader = thread { store.release(store.acquire("d1", "slow")) }
        delay(100)
        // While "slow" is being read, another page can be opened, changed and released.
        withTimeout(1_000) {
            val other = store.acquire("d1", "fast")
            store.markChanged(other, delayMs = 10_000)
            store.release(other)
        }
        gate.countDown()
        reader.join(5_000)
        assertEquals(2, engine.opened.size)
    }

    @Test
    fun aSecondAcquireOfAPageBeingReadSharesIt() = runBlocking {
        val gate = CountDownLatch(1)
        engine.blockOpen = gate
        engine.blockPathContaining = "p1"
        var first: EnginePage? = null
        val reader = thread { first = store.acquire("d1", "p1") }
        delay(100)
        var second: EnginePage? = null
        val waiter = thread { second = store.acquire("d1", "p1") }
        delay(100)
        gate.countDown()
        reader.join(5_000)
        waiter.join(5_000)
        assertTrue(first === second)
        assertEquals(1, engine.opened.size)
    }

    @Test
    fun aPageOpenedForWorkThatWasCancelledMeanwhileIsClosedAgain() = runBlocking {
        engine.blockOpen = CountDownLatch(1)
        engine.blockPathContaining = "p1"
        // A thumbnail that is out of date before its page was read, for example.
        val work = scope.launch { store.withPage("d1", "p1") { error("cancelled work must not run") } }
        eventually("being opened") { store.isOpen("p1") }
        work.cancel()
        engine.blockOpen!!.countDown()
        work.join()
        eventually("closed") { !store.isOpen("p1") && engine.closed == engine.opened.keys }
        assertFalse(store.isDocumentOpen("d1"))
    }

    @Test
    fun aDiscardedPageIsNeverWrittenAgain() = runBlocking {
        val page = store.acquire("d1", "p1")
        engine.dirty += page.handle
        store.markChanged(page, delayMs = 50)
        store.discard("p1")
        store.release(page)
        eventually("closed") { page.handle in engine.closed }
        delay(100)
        assertEquals(0, engine.saves.get())
    }

    @Test
    fun invalidateAllSavesClosesAndRereads() = runBlocking {
        val page = store.acquire("d1", "p1")
        engine.dirty += page.handle
        store.invalidateAll()
        assertEquals(1, engine.saves.get())
        assertTrue(page.handle in engine.closed)
        // Calls of the old holder are ignored; the next acquire reads the file again.
        store.markChanged(page, delayMs = 0)
        store.release(page)
        val again = store.acquire("d1", "p1")
        assertTrue(again !== page)
        assertEquals(2, engine.opened.size)
    }
}
