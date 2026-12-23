package de.finnbusse.betternotes.feature.handwriting

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.app.UserPresence
import de.finnbusse.betternotes.core.data.SearchRepository
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.PageSaved
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import java.io.File
import java.util.concurrent.Executor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher

/** Notes at which moments of the virtual time anything ran on it: what wakes the processor. */
@OptIn(InternalCoroutinesApi::class)
internal class WatchedDispatcher(private val inner: TestDispatcher) : CoroutineDispatcher(), Delay by (inner as Delay) {
    val moments = sortedSetOf<Long>()

    override fun dispatch(context: CoroutineContext, block: Runnable) = inner.dispatch(
        context,
        Runnable {
            moments += inner.scheduler.currentTime
            block.run()
        },
    )
}

/**
 * A recogniser that takes [lineMs] per line and says what it was asked. The stroke by which the
 * app finds out whether it works at all has a negative number and is not counted.
 */
internal class SlowBackend(downloaded: Set<String> = setOf("de-DE"), var lineMs: Long = 40) : InkRecognizerBackend {
    val downloadedTags = downloaded.toMutableSet()

    /** The lines that were recognised, by their left edge. */
    val lines = ArrayList<Float>()
    var stateQuestions = 0
    var closed = 0
    var onLine: suspend () -> Unit = {}

    /** Every line of a page it was asked for (the number of the line), read or refused. */
    val asked = ArrayList<Long>()

    /** Lines it cannot read, by their number. */
    var refuses: (Long) -> Boolean = { false }

    /** It can read nothing at all. */
    var broken = false

    override fun isSupported(tag: String) = true

    override suspend fun isModelDownloaded(tag: String): Boolean {
        stateQuestions++
        return tag in downloadedTags
    }

    override suspend fun downloadModel(tag: String) {
        downloadedTags += tag
    }

    override suspend fun deleteModel(tag: String) {
        downloadedTags -= tag
    }

    override suspend fun recognize(tag: String, line: InkLine, preContext: String): String {
        delay(lineMs)
        onLine()
        val number = line.strokes.first().id
        if (number >= 0) asked += number
        if (broken) throw IllegalStateException("out of memory")
        if (number < 0) return "l"
        if (refuses(number)) throw IllegalStateException("cannot read line $number")
        lines += line.bounds.left
        return "wort$number"
    }

    override fun close() {
        closed++
    }
}

/**
 * The content indexer with a real database and a real line memory under virtual time: the user
 * writes, turns pages and leaves, and the tests count what it cost.
 */
internal class IndexerRig(
    private val scheduler: TestCoroutineScheduler,
    folder: File,
    val backend: SlowBackend = SlowBackend(),
    notes: ModelNotes? = null,
) : PageContentSource {
    private val direct = Executor { it.run() }
    val db: AppDatabase = Room
        .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().setQueryExecutor(direct).setTransactionExecutor(direct).build()
    val search = SearchRepository(db)
    val watched = WatchedDispatcher(StandardTestDispatcher(scheduler))
    var scope = CoroutineScope(SupervisorJob() + watched)
        private set
    val clock = { scheduler.currentTime }
    var presence = UserPresence(clock)
        private set
    val memory = LineMemory(folder)
    val language = MutableStateFlow("de-DE")
    val settings = MutableStateFlow(AppSettings(handwritingLanguage = "de-DE", handwritingIndexing = true))
    val restoreLock = Mutex()
    var playing = false
    var powered = true
    var backlogs = 0
    private val saved = MutableSharedFlow<PageSaved>(extraBufferCapacity = 64)
    private val notes = notes
    var recognizer = HandwritingRecognizer(scope, language, backend, notes = notes)
        private set
    var indexer = newIndexer()
        private set

    /** What lies on the pages. */
    val ink = HashMap<String, List<InkLine>>()
    val typed = HashMap<String, String>()

    /** Every page read so far, and those that asked for ink. */
    val reads = ArrayList<String>()
    val inkReads = ArrayList<String>()

    private fun newIndexer() = ContentIndexer(
        scope, db.searchDao(), search, db.pageDao(), db.documentDao(), settings, recognizer, this, saved,
        clock = clock, restoreLock = restoreLock, presence = presence, memory = memory,
        playing = { playing }, powered = { powered }, scheduleBacklog = { backlogs++ }, io = EmptyCoroutineContext,
    )

    override suspend fun read(docId: String, pageId: String, includeInk: Boolean): PageSnapshot {
        reads += pageId
        if (includeInk) inkReads += pageId
        val text = typed[pageId]?.let { """[{"id":1,"kind":8,"m":[1,0,0,1,10,10],"w":1,"h":1,"payload":"{\"text\":\"$it\"}"}]""" }
        return PageSnapshot(text ?: "[]", if (includeInk) ink[pageId].orEmpty() else emptyList())
    }

    suspend fun notebook(docId: String, vararg pageIds: String, modifiedAt: Long = 1) {
        db.documentDao().insert(DocumentEntity(docId, null, DocumentType.NOTEBOOK, docId, 0, 1, 1, null))
        db.pageDao().insert(
            pageIds.mapIndexed { i, id ->
                PageEntity(id, docId, i, 595f, 842f, PaperTemplate.RULED, -1, 25f, createdAt = 1, modifiedAt = modifiedAt + i)
            },
        )
    }

    /** The page as it lies in [ink] and [typed] is saved, as the page store does it. */
    suspend fun save(docId: String, pageId: String) {
        db.pageDao().touch(pageId, 1_000_000 + scheduler.currentTime)
        saved.emit(PageSaved(docId, pageId))
    }

    /** The pen writes one more line on [pageId]. */
    suspend fun write(docId: String, pageId: String, n: Int) {
        presence.touched()
        ink[pageId] = ink[pageId].orEmpty() + line(n)
        save(docId, pageId)
    }

    suspend fun handwriting(pageId: String) = db.searchDao().getText(pageId, SearchKind.HANDWRITING)
    suspend fun languageOf(pageId: String) = db.searchDao().getIndexState(pageId)?.language

    /** The process is killed, and the app is opened again. */
    fun restart() {
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + watched)
        presence = UserPresence(clock)
        recognizer = HandwritingRecognizer(scope, language, backend, notes = notes)
        indexer = newIndexer()
    }

    fun close() {
        scope.cancel()
        db.close()
    }

    companion object {
        /** Line [n] of a text; no two are alike. [strokes] of them are written so far. */
        fun line(n: Int, strokes: Int = 4, dx: Float = 0f, dy: Float = 0f): InkLine {
            val left = n.toFloat() + dx
            val top = 25f * n + dy
            val all = List(strokes) { s ->
                InkStroke(n.toLong(), List(12) { i -> InkPoint(left + s * 40 + i * (3f + n * 0.02f), top + (i * 7 + n) % 18, s * 900L + i * (8L + n % 5)) })
            }
            val points = all.flatMap { it.points }
            return InkLine(InkBounds(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y }), all)
        }
    }
}
