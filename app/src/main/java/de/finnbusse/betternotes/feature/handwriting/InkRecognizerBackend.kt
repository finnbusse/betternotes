package de.finnbusse.betternotes.feature.handwriting

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import com.google.mlkit.vision.digitalink.recognition.RecognitionContext
import com.google.mlkit.vision.digitalink.recognition.WritingArea
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The small surface of ML Kit Digital Ink that the rest of the feature depends on, so recognition
 * and model management can be replaced by a fake in tests. Every method may throw; callers treat
 * any exception as "not available".
 */
internal interface InkRecognizerBackend {
    /** True when ML Kit knows a model for the BCP-47 [tag]. */
    fun isSupported(tag: String): Boolean

    suspend fun isModelDownloaded(tag: String): Boolean

    /** Downloads the model (any network); returns when it is usable or throws. */
    suspend fun downloadModel(tag: String)

    suspend fun deleteModel(tag: String)

    /**
     * Recognises [line] and returns the best candidate, or null when there is none. [preContext]
     * is the text before the line (may be empty).
     */
    suspend fun recognize(tag: String, line: InkLine, preContext: String): String?

    /** Releases cached native recognisers. */
    fun close()
}

/** [InkRecognizerBackend] on top of ML Kit. Nothing touches ML Kit before the first call. */
internal class MlKitInkBackend : InkRecognizerBackend {
    private val lock = Any()
    private val recognizers = HashMap<String, DigitalInkRecognizer>()

    private fun model(tag: String): DigitalInkRecognitionModel {
        val id = DigitalInkRecognitionModelIdentifier.fromLanguageTag(tag)
            ?: throw IllegalArgumentException("unsupported language")
        return DigitalInkRecognitionModel.builder(id).build()
    }

    override fun isSupported(tag: String): Boolean = try {
        DigitalInkRecognitionModelIdentifier.fromLanguageTag(tag) != null
    } catch (_: Exception) {
        false
    }

    override suspend fun isModelDownloaded(tag: String): Boolean =
        RemoteModelManager.getInstance().isModelDownloaded(model(tag)).await()

    override suspend fun downloadModel(tag: String) {
        // Wi-Fi is deliberately not required; the user asked for the download explicitly.
        RemoteModelManager.getInstance().download(model(tag), DownloadConditions.Builder().build()).await()
    }

    override suspend fun deleteModel(tag: String) {
        synchronized(lock) { recognizers.remove(tag) }?.close()
        RemoteModelManager.getInstance().deleteDownloadedModel(model(tag)).await()
    }

    override suspend fun recognize(tag: String, line: InkLine, preContext: String): String? {
        val recognizer = synchronized(lock) {
            recognizers.getOrPut(tag) {
                DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model(tag)).setMaxResultCount(1).build())
            }
        }
        val ink = Ink.builder().apply {
            for (stroke in line.strokes) {
                if (stroke.points.isEmpty()) continue
                val sb = Ink.Stroke.builder()
                for (p in stroke.points) sb.addPoint(Ink.Point.create(p.x, p.y, p.t))
                addStroke(sb.build())
            }
        }.build()
        val context = RecognitionContext.builder()
            .setWritingArea(WritingArea(maxOf(line.bounds.width, 1f), maxOf(line.bounds.height, 1f)))
            .setPreContext(preContext)
            .build()
        return recognizer.recognize(ink, context).await().candidates.firstOrNull()?.text
    }

    override fun close() {
        val all = synchronized(lock) { recognizers.values.toList().also { recognizers.clear() } }
        all.forEach { runCatching { it.close() } }
    }
}

/** Suspends until the task completes; cancelling the coroutine abandons (not cancels) the task. */
private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
