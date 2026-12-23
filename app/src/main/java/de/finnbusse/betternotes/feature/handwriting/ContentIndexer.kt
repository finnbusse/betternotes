package de.finnbusse.betternotes.feature.handwriting

import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.SearchRepository
import de.finnbusse.betternotes.core.data.db.DocumentDao
import de.finnbusse.betternotes.core.data.db.PageDao
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import de.finnbusse.betternotes.core.data.db.SearchDao
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageSaved
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.TextPayload
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer

/** What the indexer needs from an opened page; read in one short step so the page is released at once. */
internal class PageSnapshot(
    /** `NativeEngine.elementsJson(handle, KIND_TEXT)`. */
    val textElementsJson: String,
    /** Handwriting lines; empty unless requested. */
    val lines: List<InkLine>,
)

/** Access to page content, hiding `NativeEngine`/`PageStore` so the indexer is testable. */
internal interface PageContentSource {
    suspend fun read(docId: String, pageId: String, includeInk: Boolean): PageSnapshot
}

internal class EnginePageContentSource(private val pageStore: PageStore) : PageContentSource {
    override suspend fun read(docId: String, pageId: String, includeInk: Boolean): PageSnapshot =
        pageStore.withPage(docId, pageId) { page ->
            withContext(Dispatchers.IO) {
                val json = NativeEngine.elementsJson(page.handle, NativeEngine.KIND_TEXT)
                val lines = if (includeInk) InkParser.parse(NativeEngine.handwritingLines(page.handle, false)) else emptyList()
                PageSnapshot(json, lines)
            }
        }
}

/** Tunables of the indexer; tests shrink them. */
internal data class IndexerTiming(
    /** Work waits until no page was saved for this long (the user is not writing). */
    val quietMs: Long = 2_000,
    /** Pause between two pages. */
    val throttleMs: Long = 150,
    /** Pages fetched per round. */
    val batchSize: Int = 8,
    /** Delay before the first round, so app start is not competing with indexing. */
    val startDelayMs: Long = 3_000,
    /** Safety re-check when nothing woke the worker. */
    val recheckMs: Long = 10 * 60_000,
)

/**
 * Keeps the search index current: after a page is saved (and the user paused writing) it indexes
 * the text of its text boxes and, when enabled and the model is available, its recognised
 * handwriting. One low-priority worker drains `SearchDao.pagesNeedingIndex` in small batches.
 *
 * Typed text is always indexed. `PageIndexStateEntity` records what was indexed: the recognition
 * language when recognition really ran, `TEXT_ONLY` otherwise. Text-only pages are picked up again
 * once the model arrives or indexing is enabled, recognised pages when the language changes, and
 * nothing is read again after an app start.
 */
class ContentIndexer internal constructor(
    private val scope: CoroutineScope,
    private val searchDao: SearchDao,
    private val search: SearchRepository,
    private val pageDao: PageDao,
    private val documentDao: DocumentDao,
    private val settings: StateFlow<AppSettings>,
    private val recognizer: HandwritingRecognizer,
    private val source: PageContentSource,
    private val saved: Flow<PageSaved>,
    private val timing: IndexerTiming = IndexerTiming(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Suspends until the stored settings (and with them the recogniser language) are known. */
    private val awaitSettings: suspend () -> Unit = {},
    /** Held while a restore replaces the library; no page is indexed meanwhile. */
    private val restoreLock: Mutex = Mutex(),
) {
    constructor(app: AppContainer) : this(
        scope = app.scope,
        searchDao = app.db.searchDao(),
        search = app.search,
        pageDao = app.db.pageDao(),
        documentDao = app.db.documentDao(),
        settings = app.settings.settings,
        recognizer = app.handwriting,
        source = EnginePageContentSource(app.pageStore),
        saved = app.pageStore.saved,
        awaitSettings = {
            // Until DataStore was read, settings (and the recogniser language) hold the defaults.
            val stored = app.settings.loaded()
            withTimeoutOrNull(5_000) { app.handwriting.language.first { it == stored.handwritingLanguage } }
        },
        restoreLock = app.restoreLock,
    )

    private val started = AtomicBoolean(false)
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lastSaveAt = AtomicLong(Long.MIN_VALUE / 2)

    /** Pages that failed or could not be finished; skipped for the rest of the current round. Worker only. */
    private val skippedThisRound = HashMap<String, Long>()

    private enum class Outcome { COMPLETE, TEXT_ONLY, RETRY_LATER }

    /** Starts the background work; calling it again does nothing. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        job = scope.launch { run() }
    }

    /** Stops the worker (tests; the process-wide indexer lives as long as the app). */
    internal fun stop() {
        job?.cancel()
        started.set(false)
    }

    /** Asks the worker to look for pages that need indexing. */
    internal fun poke() {
        wake.trySend(Unit)
    }

    private suspend fun run() {
        try {
            coroutineScope {
                launch {
                    saved.collect {
                        lastSaveAt.set(clock())
                        wake.trySend(Unit)
                    }
                }
                // Until the stored language is known, the default would mark recognised pages as stale.
                awaitSettings()
                launch { watchAvailability() }
                delay(timing.startDelayMs)
                while (true) {
                    drain()
                    withTimeoutOrNull(timing.recheckMs) { wake.receive() }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "indexer stopped: ${e.javaClass.simpleName}")
            started.set(false)
        }
    }

    private data class Availability(val language: String, val handwriting: Boolean)

    /**
     * Wakes the worker when the language changes or handwriting recognition becomes (un)available.
     * No index state is cleared: [SearchDao.pagesNeedingIndex] compares each page's stored
     * language with the current one, so only pages that really need it are recognised again.
     */
    private suspend fun watchAvailability() {
        var previous: Availability? = null
        combine(recognizer.language, settings, recognizer.readyLanguage) { language, s, ready ->
            Availability(language, s.handwritingIndexing && ready == language)
        }.distinctUntilChanged().collect { now ->
            val before = previous
            previous = now
            if (before != null) wake.trySend(Unit)
        }
    }

    private suspend fun drain() {
        skippedThisRound.clear()
        while (true) {
            awaitQuiet()
            val language = recognizer.language.value
            val withInk = handwritingAvailable(language)
            val candidates = try {
                searchDao.pagesNeedingIndex(language, withInk, timing.batchSize + skippedThisRound.size)
                    .filter { skippedThisRound[it.id] != it.modifiedAt }
                    .take(timing.batchSize)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(LOG_TAG, "index query failed: ${e.javaClass.simpleName}")
                return
            }
            if (candidates.isEmpty()) return
            for (page in candidates) {
                awaitQuiet()
                indexPage(page, language)
                delay(timing.throttleMs)
            }
        }
    }

    /** True when handwriting can be indexed in [language] now. */
    private fun handwritingAvailable(language: String): Boolean =
        settings.value.handwritingIndexing && recognizer.language.value == language && recognizer.readyLanguage.value == language

    /** Waits while the user is actively writing (pages keep being saved). */
    private suspend fun awaitQuiet() {
        while (true) {
            val remaining = timing.quietMs - (clock() - lastSaveAt.get())
            if (remaining <= 0) return
            delay(remaining)
        }
    }

    private suspend fun indexPage(page: PageEntity, language: String) {
        val outcome = try {
            restoreLock.withLock { indexPageLocked(page, language) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "indexing a page failed: ${e.javaClass.simpleName}")
            Outcome.RETRY_LATER
        }
        when (outcome) {
            Outcome.COMPLETE, Outcome.TEXT_ONLY -> Unit
            Outcome.RETRY_LATER -> skippedThisRound[page.id] = page.modifiedAt
        }
    }

    private suspend fun indexPageLocked(page: PageEntity, language: String): Outcome {
        val document = documentDao.get(page.docId)
        // A page that changed meanwhile (or was replaced by a restore) is looked at again with its new content.
        return if (document == null || document.trashedAt != null || pageDao.get(page.id)?.modifiedAt != page.modifiedAt) {
            Outcome.RETRY_LATER
        } else {
            val withInk = handwritingAvailable(language)
            val snapshot = source.read(page.docId, page.id, withInk)
            search.setPageText(page.docId, page.id, SearchKind.TEXT, extractTypedText(snapshot.textElementsJson))
            if (!withInk) {
                // Remembered on disk, so the page is not read again after the next app start.
                searchDao.upsertIndexState(PageIndexStateEntity(page.id, page.docId, page.modifiedAt, PageIndexStateEntity.TEXT_ONLY))
                Outcome.TEXT_ONLY
            } else {
                val lines = recognizer.recognize(snapshot.lines, language)
                if (lines == null || !handwritingAvailable(language)) {
                    // The language or its model changed meanwhile: look again right after this round,
                    // the change itself may have been announced before this page was skipped.
                    wake.trySend(Unit)
                    Outcome.RETRY_LATER
                } else {
                    search.setPageText(
                        page.docId, page.id, SearchKind.HANDWRITING,
                        lines.joinToString("\n") { it.text },
                        WordRegions.toRegionsJson(lines),
                    )
                    searchDao.upsertIndexState(PageIndexStateEntity(page.id, page.docId, page.modifiedAt, language))
                    Outcome.COMPLETE
                }
            }
        }
    }

    internal companion object {
        /** Plain text of all text boxes (reading order: top to bottom, then left to right), one box per line. */
        fun extractTypedText(elementsJson: String): String {
            val elements = try {
                ElementJson.decodeFromString(ListSerializer(BoxElement.serializer()), elementsJson)
            } catch (_: Exception) {
                return ""
            }
            return elements
                .filter { it.kind and NativeEngine.KIND_TEXT != 0 }
                .sortedWith(compareBy({ it.m.getOrElse(5) { 0f } }, { it.m.getOrElse(4) { 0f } }))
                .mapNotNull { element ->
                    try {
                        ElementJson.decodeFromString(TextPayload.serializer(), element.payload).text.trim().ifEmpty { null }
                    } catch (_: Exception) {
                        null
                    }
                }
                .joinToString("\n")
        }
    }
}
