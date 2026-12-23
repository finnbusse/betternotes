package de.finnbusse.betternotes.feature.handwriting

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Scripted [InkRecognizerBackend]: no ML Kit involved. */
internal class FakeBackend(
    var supported: Set<String> = setOf("de-DE", "en-US", "fr-FR"),
    downloaded: Set<String> = emptySet(),
) : InkRecognizerBackend {
    val downloadedTags: MutableSet<String> = downloaded.toMutableSet()

    /** When set, [downloadModel] waits for it. */
    @Volatile var downloadGate: CompletableDeferred<Unit>? = null
    @Volatile var downloadFailure: Throwable? = null
    @Volatile var stateFailure: Throwable? = null
    @Volatile var deleteFailure: Throwable? = null

    /** Text per line, keyed by the line's left edge; unknown lines give "?" . */
    val texts = HashMap<Float, String?>()
    @Volatile var recognizeFailure: Throwable? = null

    /** When set, [recognize] waits for it. */
    @Volatile var recognizeGate: CompletableDeferred<Unit>? = null
    val preContexts = java.util.Collections.synchronizedList(ArrayList<String>())
    val recognizeCalls = java.util.concurrent.atomic.AtomicInteger()

    override fun isSupported(tag: String) = tag in supported

    override suspend fun isModelDownloaded(tag: String): Boolean {
        stateFailure?.let { throw it }
        return tag in downloadedTags
    }

    override suspend fun downloadModel(tag: String) {
        downloadGate?.await()
        downloadFailure?.let { throw it }
        downloadedTags += tag
    }

    override suspend fun deleteModel(tag: String) {
        deleteFailure?.let { throw it }
        downloadedTags -= tag
    }

    override suspend fun recognize(tag: String, line: InkLine, preContext: String): String? {
        recognizeCalls.incrementAndGet()
        recognizeGate?.await()
        recognizeFailure?.let { throw it }
        preContexts += preContext
        return if (texts.containsKey(line.bounds.left)) texts[line.bounds.left] else "?"
    }

    override fun close() = Unit
}

/** Polls (in real time) until [condition] holds or fails after [timeoutMs]. */
internal suspend fun eventually(timeoutMs: Long = 5_000, message: String = "condition", condition: suspend () -> Boolean) {
    try {
        withContext(Dispatchers.Default) {
            withTimeout(timeoutMs) {
                while (!condition()) delay(10)
            }
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("timed out waiting for $message")
    }
}

/** A single horizontal line of ink for recognition tests. */
internal fun inkLine(left: Float, top: Float = 0f, width: Float = 60f, height: Float = 20f): InkLine = InkLine(
    InkBounds(left, top, left + width, top + height),
    listOf(InkStroke(1, listOf(InkPoint(left, top, 0), InkPoint(left + width, top + height, 10)))),
)
