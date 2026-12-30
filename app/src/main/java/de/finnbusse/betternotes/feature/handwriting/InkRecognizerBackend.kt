package de.finnbusse.betternotes.feature.handwriting

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKit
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
import kotlin.coroutines.cancellation.CancellationException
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

    /** Downloads the model (any network); returns when it is usable or throws, a [ModelDownloadException] when the reason is known. */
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

/** The model is not here because of [problem]. */
internal class ModelDownloadException(val problem: HwrModelProblem, cause: Throwable? = null) : Exception("model download failed: $problem", cause)

/**
 * Starts ML Kit when something needs it. Its own provider, which did so at every app start, is
 * left out in the manifest; `MlKit.initialize` is the documented replacement
 * (https://developers.google.com/android/reference/com/google/mlkit/common/MlKit).
 */
internal object MlKitStarter {
    /** True once something needed ML Kit in this process. */
    @get:Synchronized
    var started = false
        private set

    /** Before the first use of anything of ML Kit; later calls do nothing. */
    @Synchronized
    fun ensure(context: Context) {
        if (started) return
        MlKit.initialize(context.applicationContext)
        started = true
    }

    /**
     * The document scanner brings an activity of its own. When the system killed the process below
     * it, it recreates that activity without any code of ours having run: ML Kit is started first.
     */
    fun watchOwnActivities(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private fun prepare(activity: Activity) {
                if (activity.javaClass.name.startsWith("com.google.mlkit.")) runCatching { ensure(activity) }
            }

            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = prepare(activity)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = prepare(activity)
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}

/** [InkRecognizerBackend] on top of ML Kit. Nothing touches ML Kit before the first call. */
internal class MlKitInkBackend(
    private val context: Context,
    private val freeBytes: () -> Long = { context.filesDir.usableSpace },
) : InkRecognizerBackend {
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

    private fun models(): RemoteModelManager {
        MlKitStarter.ensure(context)
        return RemoteModelManager.getInstance()
    }

    override suspend fun isModelDownloaded(tag: String): Boolean = models().isModelDownloaded(model(tag)).await()

    override suspend fun downloadModel(tag: String) {
        // Without a network ML Kit does not fail: it waits for one, without a word and without an end.
        obstacle(afterFailure = false)?.let { throw ModelDownloadException(it) }
        try {
            // Wi-Fi is deliberately not required; the user asked for the download explicitly.
            models().download(model(tag), DownloadConditions.Builder().build()).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ModelDownloadException(obstacle(afterFailure = true) ?: HwrModelProblem.UNKNOWN, e)
        }
    }

    private fun obstacle(afterFailure: Boolean): HwrModelProblem? = when {
        !isOnline(proven = afterFailure) -> HwrModelProblem.OFFLINE
        freeBytes() < MODEL_ROOM_BYTES -> HwrModelProblem.STORAGE
        else -> null
    }

    /** Whether there is a network; [proven]: one that the system reached the internet through. */
    private fun isOnline(proven: Boolean): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!proven || network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }

    override suspend fun deleteModel(tag: String) {
        synchronized(lock) { recognizers.remove(tag) }?.close()
        models().deleteDownloadedModel(model(tag)).await()
    }

    override suspend fun recognize(tag: String, line: InkLine, preContext: String): String? {
        val recognizer = synchronized(lock) {
            recognizers.getOrPut(tag) {
                MlKitStarter.ensure(context)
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

    private companion object {
        /** What a language takes while it is unpacked, about 14 MB as they come and 26 MB unpacked, and some air. */
        const val MODEL_ROOM_BYTES = 50_000_000L
    }
}

/**
 * Suspends until the task completes; cancelling the coroutine abandons (not cancels) the task. A
 * task that ML Kit itself cancels is a failure like any other: as the cancellation of the waiting
 * coroutine it would end the indexer, which nobody ended.
 */
internal suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.resumeWithException(IllegalStateException("cancelled by ML Kit")) }
}
