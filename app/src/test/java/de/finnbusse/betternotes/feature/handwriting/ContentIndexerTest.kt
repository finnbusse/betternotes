package de.finnbusse.betternotes.feature.handwriting

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity.Companion.TEXT_ONLY
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.PageSaved
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.testContainer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private class FakeSource : PageContentSource {
    val snapshots = ConcurrentHashMap<String, PageSnapshot>()
    val failing = ConcurrentHashMap.newKeySet<String>()
    val reads = ConcurrentHashMap<String, AtomicInteger>()
    val inkRequests = ConcurrentHashMap<String, AtomicInteger>()

    fun readCount(pageId: String) = reads[pageId]?.get() ?: 0

    override suspend fun read(docId: String, pageId: String, includeInk: Boolean): PageSnapshot {
        reads.getOrPut(pageId) { AtomicInteger() }.incrementAndGet()
        if (includeInk) inkRequests.getOrPut(pageId) { AtomicInteger() }.incrementAndGet()
        if (pageId in failing) throw IllegalStateException("cannot open")
        return snapshots[pageId] ?: PageSnapshot("[]", emptyList())
    }
}

@RunWith(AndroidJUnit4::class)
class ContentIndexerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val container = testContainer()
    private val db = container.db
    private val backend = FakeBackend(downloaded = setOf("de-DE"))
    private val language = MutableStateFlow("de-DE")
    private val settings = MutableStateFlow(AppSettings(handwritingLanguage = "de-DE", handwritingIndexing = true))
    private val recognizer = HandwritingRecognizer(scope, language, backend)
    private val source = FakeSource()
    private val saved = MutableSharedFlow<PageSaved>(extraBufferCapacity = 64)
    private val timing = IndexerTiming(quietMs = 0, throttleMs = 1, settleMs = 0, leftMs = 0, hiddenSettleMs = 0)

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun indexer(timing: IndexerTiming = this.timing) = ContentIndexer(
        scope, db.searchDao(), container.search, db.pageDao(), db.documentDao(),
        settings, recognizer, source, saved, timing,
    )

    private fun setLanguage(tag: String) {
        settings.value = settings.value.copy(handwritingLanguage = tag)
        language.value = tag
    }

    private suspend fun addDocument(docId: String, vararg pageIds: String, modifiedAt: Long = 1_000) {
        db.documentDao().insert(
            DocumentEntity(docId, null, DocumentType.NOTEBOOK, "Doc $docId", 0, 1, modifiedAt, null),
        )
        db.pageDao().insert(
            pageIds.mapIndexed { i, id ->
                PageEntity(id, docId, i, 595f, 842f, PaperTemplate.RULED, -1, 25f, createdAt = 1, modifiedAt = modifiedAt + i)
            },
        )
    }

    private fun textJson(vararg texts: String): String = texts.mapIndexed { i, t ->
        """{"id":$i,"kind":8,"m":[1,0,0,1,10,${50 * i}],"w":100,"h":20,"payload":"{\"text\":\"$t\"}"}"""
    }.joinToString(",", "[", "]")

    private suspend fun awaitReady() = eventually(message = "model ready") { recognizer.status.value == HwrModelStatus.READY }

    @Test
    fun indexesTypedTextWithoutAModelAndLeavesHandwritingPending() = runBlocking {
        val noModel = FakeBackend()
        val r = HandwritingRecognizer(scope, language, noModel)
        addDocument("d1", "p1")
        source.snapshots["p1"] = PageSnapshot(textJson("Einkaufsliste", "Milch"), listOf(inkLine(0f)))
        ContentIndexer(scope, db.searchDao(), container.search, db.pageDao(), db.documentDao(), settings, r, source, saved, timing).start()

        eventually(message = "text indexed") { container.search.getPageText("p1", SearchKind.TEXT) != null }
        assertEquals("Einkaufsliste\nMilch", container.search.getPageText("p1", SearchKind.TEXT))
        assertNull(container.search.getPageText("p1", SearchKind.HANDWRITING))
        assertEquals("handwriting must stay pending", TEXT_ONLY, db.searchDao().getIndexState("p1")?.language)
        assertEquals(0, noModel.recognizeCalls.get())
        assertEquals("page without model is not asked for ink", 0, source.inkRequests["p1"]?.get() ?: 0)
        // Pages that cannot be handwriting-indexed yet are not re-read in a loop.
        delay(300)
        assertEquals(1, source.readCount("p1"))
    }

    @Test
    fun indexesHandwritingWhenReadyAndMarksThePage() = runBlocking {
        addDocument("d1", "p1")
        backend.texts[0f] = "Hello world"
        backend.texts[100f] = "Second line"
        source.snapshots["p1"] = PageSnapshot(textJson("typed"), listOf(inkLine(0f), inkLine(100f, top = 30f)))
        awaitReady()
        indexer().start()

        eventually(message = "handwriting indexed") { db.searchDao().getIndexState("p1") != null }
        assertEquals("Hello world\nSecond line", container.search.getPageText("p1", SearchKind.HANDWRITING))
        assertEquals("typed", container.search.getPageText("p1", SearchKind.TEXT))
        val state = db.searchDao().getIndexState("p1")!!
        assertEquals("d1", state.docId)
        assertEquals("de-DE", state.language)
        assertEquals(db.pageDao().get("p1")!!.modifiedAt, state.indexedModifiedAt)
        val hit = container.search.search("second").single()
        assertEquals(SearchKind.HANDWRITING, hit.kind)
        assertNotNull("regions are stored", hit.regions)
        assertTrue(hit.regions!!.contains("\"s\":\"Second\""))
    }

    @Test
    fun picksPagesUpAgainWhenTheModelArrives() = runBlocking {
        val lateBackend = FakeBackend()
        val r = HandwritingRecognizer(scope, language, lateBackend)
        addDocument("d1", "p1")
        lateBackend.texts[0f] = "late words"
        source.snapshots["p1"] = PageSnapshot("[]", listOf(inkLine(0f)))
        ContentIndexer(scope, db.searchDao(), container.search, db.pageDao(), db.documentDao(), settings, r, source, saved, timing).start()
        eventually(message = "first pass") { db.searchDao().getIndexState("p1") != null }
        assertEquals(TEXT_ONLY, db.searchDao().getIndexState("p1")?.language)

        lateBackend.downloadedTags += "de-DE"
        r.refreshStatus()
        eventually(message = "handwriting indexed after model arrived") { db.searchDao().getIndexState("p1")?.language == "de-DE" }
        assertEquals("late words", container.search.getPageText("p1", SearchKind.HANDWRITING))
    }

    @Test
    fun disabledHandwritingIndexingOnlyIndexesText() = runBlocking {
        settings.value = settings.value.copy(handwritingIndexing = false)
        addDocument("d1", "p1")
        source.snapshots["p1"] = PageSnapshot(textJson("only text"), listOf(inkLine(0f)))
        awaitReady()
        indexer().start()
        eventually(message = "text") { container.search.getPageText("p1", SearchKind.TEXT) == "only text" }
        assertEquals(0, backend.recognizeCalls.get())
        assertEquals(TEXT_ONLY, db.searchDao().getIndexState("p1")?.language)

        // Enabling it later indexes the page without any edit.
        backend.texts[0f] = "now ink"
        settings.value = settings.value.copy(handwritingIndexing = true)
        eventually(message = "ink after enabling") { container.search.getPageText("p1", SearchKind.HANDWRITING) == "now ink" }
    }

    @Test
    fun skipsTrashedDocuments() = runBlocking {
        addDocument("d1", "p1")
        addDocument("d2", "p2")
        db.documentDao().setTrashed(listOf("d1"), 5)
        source.snapshots["p2"] = PageSnapshot(textJson("kept"), emptyList())
        awaitReady()
        indexer().start()
        eventually(message = "p2") { container.search.getPageText("p2", SearchKind.TEXT) == "kept" }
        assertEquals(0, source.readCount("p1"))
    }

    @Test
    fun aFailingPageDoesNotStopOthersAndIsNotRetriedInALoop() = runBlocking {
        addDocument("d1", "p1", "p2", "p3")
        source.failing += "p1"
        source.snapshots["p2"] = PageSnapshot(textJson("two"), emptyList())
        source.snapshots["p3"] = PageSnapshot(textJson("three"), emptyList())
        awaitReady()
        indexer().start()
        eventually(message = "p2 and p3") {
            container.search.getPageText("p2", SearchKind.TEXT) == "two" && container.search.getPageText("p3", SearchKind.TEXT) == "three"
        }
        delay(300)
        assertEquals(1, source.readCount("p1"))
        assertNull(db.searchDao().getIndexState("p1"))
    }

    @Test
    fun recognitionFailureLeavesHandwritingPending() = runBlocking {
        addDocument("d1", "p1")
        source.snapshots["p1"] = PageSnapshot(textJson("t"), listOf(inkLine(0f)))
        backend.recognizeFailure = IllegalStateException("native crash")
        awaitReady()
        indexer().start()
        eventually(message = "text") { container.search.getPageText("p1", SearchKind.TEXT) == "t" }
        assertNull(db.searchDao().getIndexState("p1"))
        assertNull(container.search.getPageText("p1", SearchKind.HANDWRITING))
    }

    @Test
    fun editedPagesAreIndexedAgain() = runBlocking {
        addDocument("d1", "p1")
        source.snapshots["p1"] = PageSnapshot(textJson("v1"), emptyList())
        awaitReady()
        val indexer = indexer()
        indexer.start()
        eventually(message = "v1") { container.search.getPageText("p1", SearchKind.TEXT) == "v1" }

        source.snapshots["p1"] = PageSnapshot(textJson("v2"), emptyList())
        db.pageDao().touch("p1", 50_000)
        saved.emit(PageSaved("d1", "p1"))
        eventually(message = "v2") { container.search.getPageText("p1", SearchKind.TEXT) == "v2" }
    }

    @Test
    fun languageChangeReindexesHandwriting() = runBlocking {
        backend.downloadedTags += "en-US"
        addDocument("d1", "p1")
        backend.texts[0f] = "text"
        source.snapshots["p1"] = PageSnapshot("[]", listOf(inkLine(0f)))
        awaitReady()
        indexer().start()
        eventually(message = "de index") { db.searchDao().getIndexState("p1")?.language == "de-DE" }

        setLanguage("en-US")
        eventually(message = "en index") { db.searchDao().getIndexState("p1")?.language == "en-US" }
        assertEquals(2, source.inkRequests["p1"]!!.get())
    }

    /**
     * The language changes before the recogniser has looked at its model: what it knows then is
     * about the model of the old language. Nothing is recognised, or marked as such, on that.
     */
    @Test
    fun readinessOfTheOldLanguageDoesNotCountForTheNewOne() = runBlocking {
        val thread = Executors.newSingleThreadExecutor()
        val held = CountDownLatch(1)
        try {
            // The recogniser runs on a thread of its own, so it can be late.
            val r = HandwritingRecognizer(CoroutineScope(scope.coroutineContext + thread.asCoroutineDispatcher()), language, backend)
            addDocument("d1", "p1")
            backend.texts[0f] = "text"
            source.snapshots["p1"] = PageSnapshot("[]", listOf(inkLine(0f)))
            eventually(message = "model ready") { r.status.value == HwrModelStatus.READY }
            ContentIndexer(scope, db.searchDao(), container.search, db.pageDao(), db.documentDao(), settings, r, source, saved, timing).start()
            eventually(message = "de index") { db.searchDao().getIndexState("p1")?.language == "de-DE" }

            thread.execute { held.await() }
            // The English model is not on the device.
            setLanguage("en-US")
            saved.emit(PageSaved("d1", "p1"))
            delay(400)
            assertEquals("de-DE", db.searchDao().getIndexState("p1")?.language)
            assertEquals(1, source.inkRequests["p1"]!!.get())
            assertEquals(1, backend.recognizeCalls.get())

            held.countDown()
            eventually(message = "model missing") { r.status.value == HwrModelStatus.MISSING }
            r.downloadModel()
            eventually(message = "en index") { db.searchDao().getIndexState("p1")?.language == "en-US" }
            assertEquals(2, source.inkRequests["p1"]!!.get())
        } finally {
            held.countDown()
            thread.shutdown()
        }
    }

    /** The language changes while a page is being recognised: its result is not kept, and the page is taken up again without waiting for the next save. */
    @Test
    fun aPageRecognizedDuringALanguageChangeIsTakenUpAgain() = runBlocking {
        backend.downloadedTags += "en-US"
        addDocument("d1", "p1")
        backend.texts[0f] = "text"
        source.snapshots["p1"] = PageSnapshot("[]", listOf(inkLine(0f)))
        awaitReady()
        val gate = CompletableDeferred<Unit>()
        backend.recognizeGate = gate
        indexer().start()
        eventually(message = "recognition began") { backend.recognizeCalls.get() == 1 }
        setLanguage("en-US")
        awaitReady()
        backend.recognizeGate = null
        gate.complete(Unit)
        eventually(message = "en index") { db.searchDao().getIndexState("p1")?.language == "en-US" }
        assertEquals("text", container.search.getPageText("p1", SearchKind.HANDWRITING))
    }

    @Test
    fun textOnlyPagesAreNotReadAgainAfterARestart() = runBlocking {
        val noModel = FakeBackend()
        val r = HandwritingRecognizer(scope, language, noModel)
        addDocument("d1", "p1", "p2")
        val first = ContentIndexer(scope, db.searchDao(), container.search, db.pageDao(), db.documentDao(), settings, r, source, saved, timing)
        first.start()
        eventually(message = "both pages") { source.readCount("p1") == 1 && source.readCount("p2") == 1 }
        // The latest change comes first, so p1 is the last one to be written down.
        eventually(message = "states stored") { listOf("p1", "p2").all { db.searchDao().getIndexState(it) != null } }
        first.stop()

        // Next app start: a new indexer must not open every page again.
        ContentIndexer(scope, db.searchDao(), container.search, db.pageDao(), db.documentDao(), settings, r, source, saved, timing).start()
        delay(400)
        assertEquals(1, source.readCount("p1"))
        assertEquals(1, source.readCount("p2"))
    }

    @Test
    fun coldStartWithAnotherLanguageKeepsTheIndex() = runBlocking {
        backend.downloadedTags += "en-US"
        addDocument("d1", "p1")
        val modified = db.pageDao().get("p1")!!.modifiedAt
        db.searchDao().upsertIndexState(PageIndexStateEntity("p1", "d1", modified, "en-US"))
        // DataStore not read yet: the flows still hold the default language.
        settings.value = settings.value.copy(handwritingLanguage = "de-DE")
        language.value = "de-DE"
        awaitReady()
        ContentIndexer(
            scope, db.searchDao(), container.search, db.pageDao(), db.documentDao(),
            settings, recognizer, source, saved, timing,
            awaitSettings = { language.first { it == "en-US" } },
        ).start()
        delay(100)
        setLanguage("en-US")
        delay(400)
        assertEquals("the stored index is still valid", 0, source.readCount("p1"))
        assertEquals("en-US", db.searchDao().getIndexState("p1")?.language)
    }

    @Test
    fun waitsWhileTheUserKeepsSavingThenCatchesUp() = runBlocking {
        addDocument("d1", "p1")
        source.snapshots["p1"] = PageSnapshot(textJson("later"), emptyList())
        awaitReady()
        indexer(timing.copy(quietMs = 400, settleMs = 400)).start()
        repeat(16) {
            delay(50)
            saved.emit(PageSaved("d1", "p1"))
        }
        assertEquals("nothing indexed while saves keep arriving", 0, source.readCount("p1"))
        eventually(message = "caught up") { container.search.getPageText("p1", SearchKind.TEXT) == "later" }
    }

    @Test
    fun startIsIdempotent() = runBlocking {
        addDocument("d1", "p1")
        source.snapshots["p1"] = PageSnapshot(textJson("once"), emptyList())
        awaitReady()
        val indexer = indexer()
        indexer.start()
        indexer.start()
        indexer.start()
        eventually(message = "indexed") { container.search.getPageText("p1", SearchKind.TEXT) == "once" }
        delay(300)
        assertEquals(1, source.readCount("p1"))
    }

    @Test
    fun drainsMoreThanOneBatch() = runBlocking {
        addDocument("d1", "p1", "p2", "p3", "p4", "p5")
        for (i in 1..5) source.snapshots["p$i"] = PageSnapshot(textJson("page$i"), emptyList())
        awaitReady()
        indexer().start()
        eventually(message = "all pages") { (1..5).all { container.search.getPageText("p$it", SearchKind.TEXT) == "page$it" } }
    }

    @Test
    fun extractsTypedTextInReadingOrder() {
        val json = """[
            {"id":1,"kind":8,"m":[1,0,0,1,10,200],"w":1,"h":1,"payload":"{\"text\":\"bottom\"}"},
            {"id":2,"kind":8,"m":[1,0,0,1,10,10],"w":1,"h":1,"payload":"{\"text\":\"  top  \"}"},
            {"id":3,"kind":8,"m":[1,0,0,1,10,100],"w":1,"h":1,"payload":"{\"text\":\"   \"}"},
            {"id":4,"kind":4,"m":[1,0,0,1,10,5],"w":1,"h":1,"payload":"{\"asset\":\"x.png\"}"},
            {"id":5,"kind":8,"m":[1,0,0,1,10,150],"w":1,"h":1,"payload":"not json"}
        ]"""
        assertEquals("top\nbottom", ContentIndexer.extractTypedText(json))
        assertEquals("", ContentIndexer.extractTypedText("garbage"))
        assertEquals("", ContentIndexer.extractTypedText("[]"))
    }
}
