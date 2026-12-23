package de.finnbusse.betternotes.feature.handwriting

import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val LOG_TAG = "BnHandwriting"

enum class HwrModelStatus { MISSING, DOWNLOADING, READY, FAILED }

/** A recognition language offered in the settings. [tag] is a BCP-47 tag understood by ML Kit. */
data class HwrLanguage(val tag: String, val displayName: String)

/** Thrown internally when every line of a request failed to recognise (as opposed to "no text"). */
internal class RecognitionFailedException(cause: Throwable?) : Exception("handwriting recognition failed", cause)

/**
 * On-device handwriting recognition (ML Kit Digital Ink). The language follows
 * `AppSettings.handwritingLanguage`; [status] describes the model of that language.
 *
 * Nothing here throws into callers and nothing blocks the main thread: devices without Play
 * services or network end in [HwrModelStatus.FAILED] / [HwrModelStatus.MISSING].
 */
class HandwritingRecognizer internal constructor(
    private val scope: CoroutineScope,
    languageFlow: StateFlow<String>,
    private val backend: InkRecognizerBackend,
    candidateLanguages: List<HwrLanguage> = CURATED_LANGUAGES,
) {
    constructor(app: AppContainer) : this(
        app.scope,
        app.settings.settings.map { it.handwritingLanguage }.distinctUntilChanged()
            .stateIn(app.scope, SharingStarted.Eagerly, app.settings.settings.value.handwritingLanguage),
        MlKitInkBackend(),
    )

    private val _status = MutableStateFlow(HwrModelStatus.MISSING)

    /** State of the model for the currently selected language. */
    val status: StateFlow<HwrModelStatus> = _status

    private val _readyLanguage = MutableStateFlow<String?>(null)

    /**
     * The language whose model was found ready, null when none is. [status] follows a change of
     * [language] with a delay; whoever recognises for a certain language compares with this
     * instead, so the model of the old language is never taken for the new one's.
     */
    internal val readyLanguage: StateFlow<String?> = _readyLanguage

    /** The language tag the recogniser currently works for (`AppSettings.handwritingLanguage`). */
    val language: StateFlow<String> = languageFlow

    /** Languages the user can choose from (only ones ML Kit has a model for). */
    val languages: List<HwrLanguage> = candidateLanguages.filter { safeSupported(it.tag) }

    private val stateLock = Any()
    private var downloadingTag: String? = null
    private var downloadJob: Job? = null

    init {
        scope.launch {
            var previous: String? = null
            language.collect { tag ->
                // The model of the new language is unknown until checked.
                if (previous != null && previous != tag && !synchronized(stateLock) { downloadingTag == tag }) {
                    publish(tag, HwrModelStatus.MISSING)
                }
                previous = tag
                refreshFor(tag)
            }
        }
    }

    /** Sets [status] to what was found out about the model of [tag], unless the language changed meanwhile. */
    private fun publish(tag: String, status: HwrModelStatus) = synchronized(stateLock) {
        if (language.value != tag) return@synchronized
        _readyLanguage.value = tag.takeIf { status == HwrModelStatus.READY }
        _status.value = status
    }

    /** Re-reads the model state of the current language (cheap; call when a screen opens). */
    fun refreshStatus() {
        scope.launch { refreshFor(language.value) }
    }

    /** Starts downloading the language model (about 20 MB); progress is reflected in [status]. */
    fun downloadModel() {
        val tag = language.value
        synchronized(stateLock) {
            if (downloadingTag == tag) return
            downloadingTag = tag
        }
        publish(tag, HwrModelStatus.DOWNLOADING)
        downloadJob = scope.launch {
            try {
                if (!backend.isSupported(tag)) throw IllegalArgumentException("unsupported language")
                backend.downloadModel(tag)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(LOG_TAG, "model download failed: ${e.javaClass.simpleName}")
                synchronized(stateLock) { if (downloadingTag == tag) downloadingTag = null }
                publish(tag, HwrModelStatus.FAILED)
                return@launch
            }
            synchronized(stateLock) { if (downloadingTag == tag) downloadingTag = null }
            refreshFor(language.value)
        }
    }

    suspend fun deleteModel() {
        val tag = language.value
        try {
            backend.deleteModel(tag)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "model delete failed: ${e.javaClass.simpleName}")
            publish(tag, HwrModelStatus.FAILED)
            return
        }
        refreshFor(language.value)
    }

    /**
     * Recognises the selected ink of [page] and joins the lines with newlines; null when the
     * model is not [HwrModelStatus.READY] or nothing was recognised. The ink is read before the
     * first suspension: what is selected at the call is recognised, whatever is selected later.
     */
    suspend fun recognizeSelection(page: EnginePage): String? {
        if (_status.value != HwrModelStatus.READY) return null
        return try {
            val ink = NativeEngine.handwritingLines(page.handle, true)
            val lines = withContext(Dispatchers.IO) { InkParser.parse(ink) }
            recognize(lines).joinToString("\n") { it.text }.ifBlank { null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "selection recognition failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * Recognises the handwriting of [page] (or only the selected strokes) line by line. Empty when
     * the model is not ready. Throws when the engine or the recogniser failed for every line.
     */
    suspend fun recognizeLines(page: EnginePage, selectionOnly: Boolean = false): List<RecognizedLine> {
        if (_status.value != HwrModelStatus.READY) return emptyList()
        val lines = withContext(Dispatchers.IO) {
            InkParser.parse(NativeEngine.handwritingLines(page.handle, selectionOnly))
        }
        return recognize(lines)
    }

    /** Recognises already parsed [lines] in the current language; empty when its model is not ready. */
    internal suspend fun recognize(lines: List<InkLine>): List<RecognizedLine> = recognize(lines, language.value).orEmpty()

    /**
     * Recognises already parsed [lines] in the language [tag]; used by the indexer after the page
     * was released. Null when the model of that language is not ready, which is something else
     * than ink without words.
     */
    internal suspend fun recognize(lines: List<InkLine>, tag: String): List<RecognizedLine>? {
        if (_readyLanguage.value != tag) return null
        if (lines.isEmpty()) return emptyList()
        val result = ArrayList<RecognizedLine>(lines.size)
        var failure: Throwable? = null
        var successes = 0
        var preContext = ""
        for (line in lines) {
            val text = try {
                backend.recognize(tag, line, preContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e
                continue
            }
            successes++
            val normalized = text?.trim()?.replace(WHITESPACE, " ").orEmpty()
            if (normalized.isEmpty()) continue
            val words = normalized.split(' ')
            val boxes = WordRegions.approximate(line, words)
            result += RecognizedLine(
                text = normalized,
                bounds = line.bounds,
                words = words.mapIndexed { i, w -> RecognizedWord(w, boxes[i].left, boxes[i].top, boxes[i].right, boxes[i].bottom) },
            )
            preContext = normalized
        }
        if (successes == 0 && failure != null) {
            Log.w(LOG_TAG, "recognition failed: ${failure.javaClass.simpleName}")
            throw RecognitionFailedException(failure)
        }
        return result
    }

    private suspend fun refreshFor(tag: String) {
        val newStatus = try {
            when {
                synchronized(stateLock) { downloadingTag == tag } -> HwrModelStatus.DOWNLOADING
                !backend.isSupported(tag) -> HwrModelStatus.FAILED
                backend.isModelDownloaded(tag) -> HwrModelStatus.READY
                else -> HwrModelStatus.MISSING
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(LOG_TAG, "model state unavailable: ${e.javaClass.simpleName}")
            HwrModelStatus.FAILED
        }
        publish(tag, newStatus)
    }

    private fun safeSupported(tag: String): Boolean = try {
        backend.isSupported(tag)
    } catch (_: Throwable) {
        false
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")

        /** Tags ML Kit has models for, with native names; filtered by [languages] at runtime. */
        internal val CURATED_LANGUAGES: List<HwrLanguage> = listOf(
            HwrLanguage("de-DE", "Deutsch"),
            HwrLanguage("en-US", "English (US)"),
            HwrLanguage("en-GB", "English (UK)"),
            HwrLanguage("fr-FR", "Français"),
            HwrLanguage("es-ES", "Español"),
            HwrLanguage("it-IT", "Italiano"),
            HwrLanguage("nl-NL", "Nederlands"),
            HwrLanguage("pl", "Polski"),
            HwrLanguage("pt-PT", "Português (Portugal)"),
            HwrLanguage("pt-BR", "Português (Brasil)"),
            HwrLanguage("tr-TR", "Türkçe"),
            HwrLanguage("sv-SE", "Svenska"),
            HwrLanguage("da", "Dansk"),
            HwrLanguage("no", "Norsk"),
            HwrLanguage("fi", "Suomi"),
            HwrLanguage("cs", "Čeština"),
            HwrLanguage("uk", "Українська"),
            HwrLanguage("ru", "Русский"),
            HwrLanguage("el", "Ελληνικά"),
            HwrLanguage("zh-Hani-CN", "简体中文"),
            HwrLanguage("ja", "日本語"),
            HwrLanguage("ko", "한국어"),
        )
    }
}
