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
import java.util.concurrent.atomic.AtomicInteger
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
import kotlinx.coroutines.launch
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
 * Typed text is always indexed. A page counts as handwriting-indexed (`PageIndexStateEntity`) only
 * when recognition really ran, so pages are picked up again once the model arrives, indexing is
 * enabled or the language changes.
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
    )

    private val started = AtomicBoolean(false)
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lastSaveAt = AtomicLong(Long.MIN_VALUE / 2)

    /** Bumped when handwriting availability or language changes; the worker then forgets [handled]. */
    private val epoch = AtomicInteger(0)
    private var seenEpoch = 0

    /**
     * pageId -> `modifiedAt` of pages whose text was indexed while handwriting recognition was
     * inactive; they are not looked at again until availability changes. Worker only.
     */
    private val handled = HashMap<String, Long>()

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

    /** Re-indexes when the language changes or handwriting recognition becomes (un)available. */
    private suspend fun watchAvailability() {
        var previous: Availability? = null
        combine(recognizer.language, settings, recognizer.status) { language, s, status ->
            Availability(language, s.handwritingIndexing && status == HwrModelStatus.READY)
        }.distinctUntilChanged().collect { now ->
            val before = previous
            previous = now
            if (before != null && before.language != now.language) {
                try {
                    searchDao.clearIndexState()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(LOG_TAG, "clearing index state failed: ${e.javaClass.simpleName}")
                }
            }
            if (before != null) {
                epoch.incrementAndGet()
                wake.trySend(Unit)
            }
        }
    }

    private suspend fun drain() {
        skippedThisRound.clear()
        while (true) {
            if (seenEpoch != epoch.get()) {
                seenEpoch = epoch.get()
                handled.clear()
            }
            awaitQuiet()
            val language = recognizer.language.value
            val candidates = try {
                searchDao.pagesNeedingIndex(language, timing.batchSize + handled.size + skippedThisRound.size)
                    .filter { handled[it.id] != it.modifiedAt && skippedThisRound[it.id] != it.modifiedAt }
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
            val document = documentDao.get(page.docId)
            if (document == null || document.trashedAt != null || pageDao.get(page.id) == null) {
                Outcome.RETRY_LATER
            } else {
                val withInk = settings.value.handwritingIndexing && recognizer.status.value == HwrModelStatus.READY
                val snapshot = source.read(page.docId, page.id, withInk)
                search.setPageText(page.docId, page.id, SearchKind.TEXT, extractTypedText(snapshot.textElementsJson))
                if (!withInk) {
                    Outcome.TEXT_ONLY
                } else {
                    val lines = recognizer.recognize(snapshot.lines)
                    val stillValid = recognizer.status.value == HwrModelStatus.READY && recognizer.language.value == language
                    if (!stillValid) {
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "indexing a page failed: ${e.javaClass.simpleName}")
            Outcome.RETRY_LATER
        }
        when (outcome) {
            Outcome.COMPLETE -> Unit
            Outcome.TEXT_ONLY -> handled[page.id] = page.modifiedAt
            Outcome.RETRY_LATER -> skippedThisRound[page.id] = page.modifiedAt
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
