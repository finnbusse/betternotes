package de.finnbusse.betternotes.feature.handwriting

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.UserPresence
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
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
import de.finnbusse.betternotes.feature.audio.AudioState
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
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

    /** Saves what is only in memory so far, so that changed pages can be told from the database. */
    suspend fun flush() = Unit
}

internal class EnginePageContentSource(private val pageStore: PageStore) : PageContentSource {
    override suspend fun read(docId: String, pageId: String, includeInk: Boolean): PageSnapshot =
        pageStore.withPage(docId, pageId) { page ->
            withContext(Dispatchers.IO) {
                Meter.sink?.add(Count.PAGE_READ)
                Meter.spend(Count.PAGE_READ) {
                    val json = NativeEngine.elementsJson(page.handle, NativeEngine.KIND_TEXT)
                    val lines = if (includeInk) InkParser.parse(NativeEngine.handwritingLines(page.handle, false)) else emptyList()
                    PageSnapshot(json, lines)
                }
            }
        }

    override suspend fun flush() {
        pageStore.flushAll()
    }
}

/** Tunables of the indexer; tests shrink them. */
internal data class IndexerTiming(
    /** Beside the user nothing is read before the screen was left alone for this long. */
    val quietMs: Long = 10_000,
    /** An open notebook is left alone for this long after it was last written in. */
    val leftMs: Long = 3 * 60_000,
    /** A notebook that is not open (any more) is left alone for this long after its last change. */
    val settleMs: Long = 30_000,
    /** From the app leaving the screen to the work that is done then. */
    val hiddenSettleMs: Long = 1_500,
    /** How long that work may take; the process may be frozen or killed at any time after. */
    val burstMs: Long = 8_000,
    /** Pause between two pages. */
    val throttleMs: Long = 150,
    /** Up to this many pages that wait from earlier are simply done; more are a backlog, done in portions of this size. */
    val batchSize: Int = 10,
    /** The user must be idle for this long before a portion of a backlog, which is also the pause between two of them. */
    val restMs: Long = 60_000,
)

/**
 * Keeps the search index current: the text of the text boxes and, when enabled and the model is
 * on the device, the recognised handwriting. Recognition is the most expensive thing the app
 * does, so it happens when it makes sense and never beside the pen:
 *
 * - **Never for what is being worked on**: not for a page on the screen, and not for an open
 *   notebook that was written in during the last minutes.
 * - **When something comes to rest**: a notebook was closed, a page of an open notebook was left
 *   some minutes ago, or the app left the screen (then in one short burst; what it does not get
 *   to is done another time). In front, work begins only after the screen was not touched for a
 *   while and stops at the next line when it is.
 * - **A backlog** (an imported library, a new language, a new model) is worked off in small
 *   portions while the user is idle and the battery charges or is well filled, the rest by
 *   `Upkeep` on the charger while the app is not in front. What was typed on those
 *   pages does not wait for that.
 * - **When somebody searches**, [catchUp] does everything that is missing at once, latest change
 *   first. So a search never misses something because of the rules above.
 *
 * Nothing is polled: without pages to index the worker sleeps until something happens
 * ([UserPresence.changes], a save, a new language or model).
 *
 * `PageIndexStateEntity` records what was indexed: the recognition language when recognition
 * really ran, `TEXT_ONLY` otherwise. [LineMemory] remembers the text of every line, so a page
 * costs only the lines that are new on it, and what the index holds, so it is not written again
 * unchanged. Without a model, or with the switch off, no ink is read at all.
 *
 * A line that cannot be read does not hold up the others: they are stored, and the page stays
 * `TEXT_ONLY`, so that the line is asked for again with the next search or when the app leaves
 * the screen. After [MAX_REFUSALS] times it is let be until the page changes. Times when the
 * recogniser could read nothing at all do not count.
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
    /** Monotonic milliseconds, the same clock as that of [presence]. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Suspends until the stored settings (and with them the recogniser language) are known. */
    private val awaitSettings: suspend () -> Unit = {},
    /** Held while a restore replaces the library; no page is read and nothing is written meanwhile. */
    private val restoreLock: Mutex = Mutex(),
    /** Unless told otherwise: in front, no notebook open. */
    private val presence: UserPresence = UserPresence(clock).apply { shown() },
    private val memory: LineMemory? = null,
    /** True while a recording is played. */
    private val playing: () -> Boolean = { false },
    /** True when the battery charges or is well filled. */
    private val powered: () -> Boolean = { true },
    /** Has [workOff] called on the charger. */
    private val scheduleBacklog: () -> Unit = {},
    /** Where files are read and written. */
    private val io: CoroutineContext = Dispatchers.IO,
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
        presence = app.presence,
        memory = LineMemory(File(app.context.cacheDir, "handwriting")),
        playing = { (app.audio.state.value as? AudioState.Playing)?.playing == true },
        powered = { app.context.hasPowerToSpare() },
        scheduleBacklog = { app.upkeep.onBacklog() },
    )

    private val started = AtomicBoolean(false)
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val settingsKnown = CompletableDeferred<Unit>()

    /** Where pages are worked on; a search calls from the main thread. */
    private val background = scope.coroutineContext.minusKey(Job)

    /** One page at a time, whoever asks (the worker, a search, the backlog). */
    private val onePage = Mutex()

    /** How many searches are being caught up for; everything else waits. */
    private val searches = AtomicInteger()

    /** When each notebook was last saved in this process. */
    private val savedAt = ConcurrentHashMap<String, Long>()

    /** When anything was. Keys of the keyboard on the screen reach no window of the app: typing shows only here. */
    @Volatile
    private var lastSaveAt = Long.MIN_VALUE / 2

    /** Notebooks that were saved since the worker last looked for pages in them. */
    private val unseen: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Pages saved in this process and not indexed since: what the user worked on, never a backlog. */
    private val written: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Pages that could not be indexed (completely), with the `modifiedAt` they had: left alone until something changes. */
    private val failed = ConcurrentHashMap<String, Long>()

    /** Something happened that may have left pages to index. */
    @Volatile
    private var look = true

    /** [scheduleBacklog] was called and the backlog is not worked off yet. */
    @Volatile
    private var backlogScheduled = false

    // Of the worker alone.
    private var busyRounds = 0
    private var burstOf: Long? = null
    private var pruned = false

    private val _revision = MutableStateFlow(0L)

    /** Grows whenever the index changed; whoever shows search results looks again then. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private enum class Outcome {
        DONE,

        /** The typed text is in the index, the handwriting is still to come. */
        TEXT_DONE,

        /** Stopped, or the page or the language changed meanwhile: still to be done. */
        AGAIN,

        /** Stored without a line that could not be read. */
        INCOMPLETE,
        FAILED,
    }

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

    private fun lookAgain() {
        look = true
        wake.trySend(Unit)
    }

    private suspend fun run() {
        try {
            coroutineScope {
                launch { saved.collect(::onSaved) }
                // Until the stored language is known, the default would mark recognised pages as stale.
                awaitSettings()
                settingsKnown.complete(Unit)
                launch { watchAvailability() }
                launch { presence.changes.collect { lookAgain() } }
                while (true) {
                    val next = step()
                    val wait = if (next == null) null else next - clock()
                    when {
                        wait == null -> wake.receive()
                        wait > 0 -> withTimeoutOrNull(wait) { wake.receive() }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "indexer stopped: ${e.javaClass.simpleName}")
            started.set(false)
        }
    }

    private fun onSaved(page: PageSaved) {
        written += page.pageId
        unseen += page.docId
        val now = clock()
        lastSaveAt = now
        val rested = restsAt(page.docId, savedAt.put(page.docId, now)) <= now
        // While a notebook is written in, the worker sleeps through its saves.
        if (rested) wake.trySend(Unit)
    }

    /** From when on the notebook [docId], last saved at [saved], is no longer being worked on. */
    private fun restsAt(docId: String, saved: Long?): Long = when {
        saved == null -> Long.MIN_VALUE
        presence.isOpen(docId) -> saved + timing.leftMs
        else -> maxOf(saved, presence.closedAt(docId) ?: saved) + timing.settleMs
    }

    private data class Availability(val language: String, val handwriting: Boolean)

    /**
     * Wakes the worker when the language changes or handwriting recognition becomes (un)available.
     * No index state is cleared: [SearchDao.pagesNeedingIndex] compares each page's stored
     * language with the current one, so only pages that really need it are recognised again.
     */
    private suspend fun watchAvailability() {
        var first = true
        combine(recognizer.language, settings, recognizer.readyLanguage) { language, s, ready ->
            Availability(language, s.handwritingIndexing && ready == language)
        }.distinctUntilChanged().collect {
            if (!first) failed.clear()
            first = false
            lookAgain()
        }
    }

    // ------------------------------------------------------------------- when

    /** Does what can be done now. Returns when to look again, null = when something happens. */
    private suspend fun step(): Long? = try {
        when {
            // It wakes the worker when it is through.
            searches.get() > 0 -> null
            presence.inFront -> besideTheUser()
            else -> afterTheAppLeft()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.w(LOG_TAG, "looking for pages to index failed: ${e.javaClass.simpleName}")
        null
    }

    private fun lastActivityAt(): Long = maxOf(presence.lastInputAt, lastSaveAt)

    private suspend fun besideTheUser(): Long? {
        val now = clock()
        val resting = savedAt.mapValues { restsAt(it.key, it.value) }.filterValues { it > now }
        val nextRested = resting.values.minOrNull()
        val rested = unseen.filterNot { it in resting }
        if (!look && rested.isEmpty()) return nextRested

        val quietAt = lastActivityAt() + timing.quietMs
        if (quietAt > now || playing()) {
            // Whoever keeps writing is asked less and less often.
            val pause = if (busyRounds == 0) 0 else (timing.quietMs shl minOf(busyRounds, 3)).coerceAtMost(timing.restMs)
            busyRounds++
            return maxOf(quietAt, now + pause, now + 1)
        }
        busyRounds = 0
        look = false
        unseen -= rested.toSet()

        val handwriting = handwritingWanted()
        suspend fun waiting(handwriting: Boolean) =
            due(handwriting, skipDocs = resting.keys.toList()).filterNot { presence.isOnScreen(it.id) }
        val due = waiting(handwriting)
        if (due.isEmpty()) return nextRested
        val (fresh, earlier) = due.partition { it.id in written }
        val since = lastActivityAt()
        val undisturbed = { presence.inFront && lastActivityAt() == since && searches.get() == 0 && !playing() }
        // Reading typed text costs next to nothing: only handwriting makes a backlog.
        val backlog = handwriting && earlier.size > timing.batchSize
        val cheap = if (backlog) fresh.ifEmpty { waiting(handwriting = false) } else due
        if (cheap.isNotEmpty()) {
            work(cheap, handwriting && (!backlog || fresh.isNotEmpty()), undisturbed)
            look = true
            return clock()
        }
        if (!powered()) return nextRested
        val idleAt = since + timing.restMs
        look = true
        if (idleAt > now) return idleAt
        work(earlier.take(timing.batchSize), handwriting = true, undisturbed)
        return clock() + timing.restMs
    }

    private suspend fun afterTheAppLeft(): Long? {
        // A process without a window (a backup in the background) does not index on the side.
        val since = presence.hiddenAt ?: return null
        if (burstOf == since) return null
        val from = since + timing.hiddenSettleMs
        if (from > clock()) return from
        burstOf = since
        failed.clear()
        val until = from + timing.burstMs
        val stillAway = { presence.hiddenAt == since && searches.get() == 0 && clock() < until }
        // Costs nothing when it already happened: what was written last is to be in the database.
        source.flush()
        while (stillAway()) {
            val handwriting = handwritingWanted()
            val due = due(handwriting)
            val (fresh, earlier) = due.partition { it.id in written }
            val backlog = handwriting && earlier.size > timing.batchSize
            if (backlog) handOverBacklog()
            val pages = if (backlog) fresh else due
            if (pages.isEmpty()) break
            work(pages, handwriting, stillAway)
        }
        if (stillAway()) prune()
        // Nobody recognises anything for now.
        if (!presence.inFront) recognizer.release()
        return null
    }

    private fun handOverBacklog() {
        if (backlogScheduled) return
        backlogScheduled = true
        scheduleBacklog()
    }

    /**
     * Works off a backlog for up to [forMs]. False when the time was too short for all of it.
     * True when nothing is left to do or somebody opened the app: then it goes on beside the user,
     * and what is left is handed over again when the app leaves the screen.
     */
    internal suspend fun workOff(forMs: Long): Boolean {
        if (!started.get()) return false
        settingsKnown.await()
        val until = clock() + forMs
        val going = { !presence.inFront && searches.get() == 0 && clock() < until }
        try {
            while (!presence.inFront) {
                val handwriting = handwritingWanted()
                val due = due(handwriting)
                if (due.isEmpty()) break
                if (!going()) return false
                work(due, handwriting, going)
            }
            backlogScheduled = false
            lookAgain()
            return true
        } finally {
            recognizer.release()
        }
    }

    /**
     * Somebody searches (only in [docId] when given): indexes at once whatever was not yet,
     * latest change first. [revision] tells when there is something new to find. Returns when
     * nothing is missing; cancel it when the search is left, what was done stays done.
     */
    suspend fun catchUp(docId: String? = null) = withContext(background) {
        if (!started.get()) return@withContext
        settingsKnown.await()
        searches.incrementAndGet()
        try {
            source.flush()
            failed.clear()
            // Typed text is there in no time: no page waits for the handwriting of another one.
            val handwriting = handwritingWanted()
            if (handwriting && due(false, docId).size > 1) catchUp(docId, false)
            catchUp(docId, handwriting)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "catching up failed: ${e.javaClass.simpleName}")
        } finally {
            if (searches.decrementAndGet() == 0) lookAgain()
        }
    }

    private suspend fun catchUp(docId: String?, handwriting: Boolean) {
        while (true) {
            // The language or the model may change meanwhile; the change itself starts a new round.
            if (handwriting && !handwritingAvailable(recognizer.language.value)) return
            val due = due(handwriting, docId)
            if (due.isEmpty()) return
            for (page in due) indexPage(page, handwriting) { true }
        }
    }

    // ------------------------------------------------------------------- what

    /** Pages to index, latest change first, without those that failed as they are now. */
    private suspend fun due(handwriting: Boolean, docId: String? = null, skipDocs: List<String> = emptyList()): List<PageEntity> =
        searchDao.pagesNeedingIndex(recognizer.language.value, handwriting, DUE_LIMIT + failed.size, docId, skipDocs)
            .filter { failed[it.id] != it.modifiedAt }

    /** True when handwriting can be indexed in [language] now. */
    private fun handwritingAvailable(language: String): Boolean =
        settings.value.handwritingIndexing && recognizer.language.value == language && recognizer.readyLanguage.value == language

    private suspend fun handwritingWanted(): Boolean {
        if (!settings.value.handwritingIndexing) return false
        recognizer.settle()
        return handwritingAvailable(recognizer.language.value)
    }

    private suspend fun work(pages: List<PageEntity>, handwriting: Boolean, going: () -> Boolean) {
        for (page in pages) {
            if (!going()) return
            indexPage(page, handwriting, going)
            delay(timing.throttleMs)
        }
    }

    private suspend fun indexPage(page: PageEntity, handwriting: Boolean, going: () -> Boolean) {
        val outcome = try {
            onePage.withLock { indexNow(page, handwriting, going) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "indexing a page failed: ${e.javaClass.simpleName}")
            Outcome.FAILED
        }
        when (outcome) {
            Outcome.DONE -> written -= page.id
            Outcome.TEXT_DONE, Outcome.AGAIN -> Unit
            Outcome.INCOMPLETE, Outcome.FAILED -> failed[page.id] = page.modifiedAt
        }
    }

    /**
     * Reads, recognises and stores one page. [restoreLock] is only held for reading and for
     * writing: recognition can take seconds, and a backup that starts when the app leaves the
     * screen is skipped when it finds the lock taken. What was read is therefore compared with
     * the database again before anything is written.
     */
    private suspend fun indexNow(page: PageEntity, handwriting: Boolean, going: () -> Boolean): Outcome {
        val language = recognizer.language.value
        val withInk = handwriting && handwritingAvailable(language)
        var before: PageIndexStateEntity? = null
        val snapshot = restoreLock.withLock {
            if (!isCurrent(page)) return Outcome.AGAIN
            before = searchDao.getIndexState(page.id)
            source.read(page.docId, page.id, withInk)
        }
        val typed = extractTypedText(snapshot.textElementsJson)
        var known = memory?.let { withContext(io) { it.load(page.id) } } ?: PageMemory(language)
        var textStored = known.holdsText(before, typed)

        if (!withInk) {
            if (handwriting) return Outcome.AGAIN
            // Remembered on disk, so the page is not read again after the next app start.
            val state = PageIndexStateEntity(page.id, page.docId, page.modifiedAt, PageIndexStateEntity.TEXT_ONLY)
            val stored = store(page, state, typed.takeUnless { textStored }, null) {
                remember(page.id, known.indexed(before, state, typed, null))
            }
            return if (stored == Outcome.DONE && handwritingAvailable(language)) Outcome.TEXT_DONE else stored
        }

        val keys = if (memory == null) emptyList() else snapshot.lines.map(LineKey::of)
        val sameLanguage = known.language == language
        val texts: MutableList<String?> =
            if (sameLanguage) keys.mapTo(ArrayList()) { known.textOf(it) } else keys.mapTo(ArrayList()) { null }
        if (!textStored && snapshot.lines.indices.any { texts.getOrNull(it) == null }) {
            // Typed text does not wait for the handwriting. The note goes first: should the
            // process end in between, it must not vouch for a text that is no longer there.
            remember(page.id, known.withoutText())
            known = known.withoutText()
            restoreLock.withLock {
                if (!isCurrent(page)) return Outcome.AGAIN
                search.setPageText(page.docId, page.id, SearchKind.TEXT, typed)
            }
            textStored = true
            _revision.update { it + 1 }
        }

        fun learned() = known.withLines(language, keys.indices.mapNotNull { i -> texts[i]?.let { keys[i] to it } })
        var unsaved = 0
        val found = try {
            recognizer.texts(snapshot.lines, language, texts.toList(), going) { index, text ->
                if (memory == null) return@texts
                texts[index] = text
                // A process that is killed loses at most this many lines of work.
                if (++unsaved == SAVE_EVERY_LINES) {
                    memory.save(page.id, learned())
                    unsaved = 0
                }
            }
        } finally {
            if (unsaved > 0) remember(page.id, learned())
        }
        // Null: the language or its model changed meanwhile, which starts a new round by itself.
        if (found == null || !found.finished || !handwritingAvailable(language)) return Outcome.AGAIN

        val whole = null !in found.texts
        val refusals = if (whole) 0 else (if (sameLanguage) known.refusalsAt(page.modifiedAt) else 0) + (if (found.works) 1 else 0)
        val done = whole || refusals >= MAX_REFUSALS
        val lines = recognizer.assemble(snapshot.lines, found.texts)
        val ink = IndexedInk(lines.joinToString("\n") { it.text }, WordRegions.toRegionsJson(lines))
        val state = PageIndexStateEntity(page.id, page.docId, page.modifiedAt, if (done) language else PageIndexStateEntity.TEXT_ONLY)
        val stored = store(page, state, typed.takeUnless { textStored }, ink.takeUnless { known.holdsInk(before, it) }) {
            remember(page.id, learned().indexed(before, state, typed, ink, refusals))
        }
        return if (stored == Outcome.DONE && !done) Outcome.INCOMPLETE else stored
    }

    /** Writes the result of [page] unless the page changed or went away since it was read; [then] runs after it was written. */
    private suspend fun store(page: PageEntity, state: PageIndexStateEntity, text: String?, ink: IndexedInk?, then: suspend () -> Unit): Outcome {
        restoreLock.withLock {
            if (!isCurrent(page)) return Outcome.AGAIN
            search.setPageContent(state, text, ink?.text, ink?.regions)
        }
        then()
        if (text != null || ink != null) _revision.update { it + 1 }
        return Outcome.DONE
    }

    /** False when [page] changed, was deleted or is in the trash (or a restore replaced it). */
    private suspend fun isCurrent(page: PageEntity): Boolean {
        val now = pageDao.get(page.id)
        if (now == null) memory?.let { withContext(io) { it.forget(page.id) } }
        return now?.modifiedAt == page.modifiedAt && documentDao.get(page.docId)?.let { it.trashedAt == null } == true
    }

    private suspend fun remember(pageId: String, what: PageMemory) {
        if (memory != null) withContext(NonCancellable + io) { memory.save(pageId, what) }
    }

    /** Once per process: what is remembered about pages that no longer exist goes. */
    private suspend fun prune() {
        if (memory == null || pruned) return
        pruned = true
        for (ids in withContext(io) { memory.pages() }.chunked(500)) {
            val there = pageDao.getMany(ids).mapTo(HashSet()) { it.id }
            withContext(io) { ids.forEach { if (it !in there) memory.forget(it) } }
        }
    }

    internal companion object {
        /** Pages looked up at a time. */
        private const val DUE_LIMIT = 64

        /** So often a line may be refused before the page counts as indexed without it. */
        private const val MAX_REFUSALS = 3

        /** New lines after which the memory of a page is written although the page is not finished. */
        private const val SAVE_EVERY_LINES = 20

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

/** The first value at once, later ones [ms] apart at least; only the latest counts. */
internal fun <T> Flow<T>.paced(ms: Long): Flow<T> = conflate().transform {
    emit(it)
    delay(ms)
}

/** Charging, or at least half full and not in the system's battery saver. */
private fun Context.hasPowerToSpare(): Boolean {
    val battery = getSystemService(BatteryManager::class.java) ?: return false
    if (battery.isCharging) return true
    val saving = getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    return !saving && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) >= 50
}
