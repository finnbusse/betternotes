package de.finnbusse.betternotes.feature.handwriting

import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

/** Why a model could not be loaded, as far as the user can do something about it. */
enum class HwrModelProblem { OFFLINE, STORAGE, UNKNOWN }

/** A recognition language offered in the settings. [tag] is a BCP-47 tag understood by ML Kit. */
data class HwrLanguage(val tag: String, val displayName: String)

/** What [HandwritingRecognizer.texts] found out about the lines it was given. */
internal class LineTexts(
    /** One entry per line: its text, "" when it has no words, null when it failed or was not reached. */
    val texts: List<String?>,
    /** False when it was asked to stop before the last line. */
    val finished: Boolean,
    /** False when nothing at all can be recognised now: then lines without a text are not to blame. */
    val works: Boolean,
)

/** Thrown internally when nothing can be recognised now and nothing was known (as opposed to "no text"). */
internal class RecognitionFailedException(cause: Throwable?) : Exception("handwriting recognition failed", cause)

/**
 * On-device handwriting recognition (ML Kit Digital Ink). The language follows
 * `AppSettings.handwritingLanguage`; [status] describes the model of that language.
 *
 * Nothing here throws into callers and nothing blocks the main thread: devices without Play
 * services or network end in [HwrModelStatus.FAILED] / [HwrModelStatus.MISSING].
 *
 * ML Kit is only started for a reason: to recognise something, to download or delete a model, or
 * when [notes] cannot say whether a model is there. The loaded model is let go [releaseMs] after
 * the last recognition ([release] does it at once).
 */
class HandwritingRecognizer internal constructor(
    private val scope: CoroutineScope,
    languageFlow: StateFlow<String>,
    private val backend: InkRecognizerBackend,
    candidateLanguages: List<HwrLanguage> = CURATED_LANGUAGES,
    /** What is known about the models without asking [backend]; null = ask it right away. */
    private val notes: ModelNotes? = null,
    private val releaseMs: Long = 30_000,
) {
    constructor(app: AppContainer) : this(
        app.scope,
        app.settings.settings.map { it.handwritingLanguage }.distinctUntilChanged()
            .stateIn(app.scope, SharingStarted.Eagerly, app.settings.settings.value.handwritingLanguage),
        MlKitInkBackend(app.context),
        notes = FileModelNotes(app.context),
    )

    private val _status = MutableStateFlow(HwrModelStatus.MISSING)

    /** State of the model for the currently selected language. */
    val status: StateFlow<HwrModelStatus> = _status

    private val _problem = MutableStateFlow(HwrModelProblem.UNKNOWN)

    /** What was in the way while [status] is [HwrModelStatus.FAILED]. */
    val problem: StateFlow<HwrModelProblem> = _problem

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
    val languages: List<HwrLanguage> by lazy { candidateLanguages.filter { safeSupported(it.tag) } }

    private val stateLock = Any()
    private var downloadingTag: String? = null

    @Volatile
    private var settled: String? = null

    private val useLock = Any()
    private var uses = 0
    private var releaseJob: Job? = null

    init {
        scope.launch {
            var previous: String? = null
            language.collect { tag ->
                // The model of the new language is unknown until checked.
                if (previous != null && previous != tag && !synchronized(stateLock) { downloadingTag == tag }) {
                    publish(tag, HwrModelStatus.MISSING)
                }
                previous = tag
                // Not worth starting ML Kit for: whoever needs the answer asks (see [settle]).
                if (notes == null || notes.isReady(tag) != null) refreshFor(tag)
            }
        }
    }

    /** Sets [status] to what was found out about the model of [tag], unless the language changed meanwhile. */
    private fun publish(tag: String, status: HwrModelStatus, problem: HwrModelProblem = HwrModelProblem.UNKNOWN) = synchronized(stateLock) {
        if (language.value != tag) return@synchronized
        _readyLanguage.value = tag.takeIf { status == HwrModelStatus.READY }
        _problem.value = problem
        _status.value = status
    }

    /** Re-reads the model state of the current language (cheap; call when a screen opens). */
    fun refreshStatus() {
        scope.launch { refreshFor(language.value) }
    }

    /**
     * Finds out whether the model of the current language is ready if nobody knows yet. Only asks
     * ML Kit when there is no note about it, which is once after an update from an older version,
     * and not again in this process when it had no answer.
     */
    internal suspend fun settle() {
        val tag = language.value
        if (notes == null || notes.isReady(tag) != null || settled == tag) return
        settled = tag
        refreshFor(tag)
    }

    /** Starts downloading the language model (about 20 MB); progress is reflected in [status]. */
    fun downloadModel() {
        val tag = language.value
        synchronized(stateLock) {
            if (downloadingTag == tag) return
            downloadingTag = tag
        }
        publish(tag, HwrModelStatus.DOWNLOADING)
        scope.launch {
            // Play services may finish a download after this process is gone: ask next time.
            notes?.note(tag, null)
            try {
                if (!backend.isSupported(tag)) throw IllegalArgumentException("unsupported language")
                backend.downloadModel(tag)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val problem = (e as? ModelDownloadException)?.problem ?: HwrModelProblem.UNKNOWN
                Log.w(LOG_TAG, "model download failed: $problem, ${(e.cause ?: e).javaClass.simpleName}")
                synchronized(stateLock) { if (downloadingTag == tag) downloadingTag = null }
                publish(tag, HwrModelStatus.FAILED, problem)
                return@launch
            }
            synchronized(stateLock) { if (downloadingTag == tag) downloadingTag = null }
            notes?.note(tag, true)
            refreshFor(language.value)
        }
    }

    suspend fun deleteModel() {
        val tag = language.value
        try {
            notes?.note(tag, null)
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
     * Recognises already parsed [lines] in the language [tag]. Null when the model of that
     * language is not ready, which is something else than ink without words.
     */
    internal suspend fun recognize(lines: List<InkLine>, tag: String): List<RecognizedLine>? =
        texts(lines, tag)?.let { assemble(lines, it.texts) }

    /**
     * The text of each of [lines] in the language [tag]; null when its model is not ready. Lines
     * whose text is [known] are not recognised again. [keepGoing] is asked before every line that
     * needs work, [onText] hears of every line that was recognised. Throws when nothing can be
     * recognised at all and there is no text to return either.
     */
    internal suspend fun texts(
        lines: List<InkLine>,
        tag: String,
        known: List<String?> = emptyList(),
        keepGoing: () -> Boolean = { true },
        onText: (index: Int, text: String) -> Unit = { _, _ -> },
    ): LineTexts? {
        if (_readyLanguage.value != tag) return null
        val texts = ArrayList<String?>(lines.size)
        var failure: Throwable? = null
        var successes = 0
        var preContext = ""
        var finished = true
        var works = true
        beginUse()
        try {
            for ((index, line) in lines.withIndex()) {
                var text = known.getOrNull(index)
                if (text == null) {
                    if (!keepGoing()) {
                        finished = false
                        break
                    }
                    text = try {
                        Meter.sink?.add(Count.LINE)
                        backend.recognize(tag, line, preContext)?.trim()?.replace(WHITESPACE, " ").orEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        failure = e
                        null
                    }
                    if (text != null) {
                        successes++
                        onText(index, text)
                    }
                }
                texts += text
                if (!text.isNullOrEmpty()) preContext = text
            }
            // Lines may be refused; when none was read, the recogniser itself may be the reason.
            if (successes == 0 && failure != null && finished) works = canRead(tag)
        } finally {
            endUse()
        }
        if (!works) {
            Log.w(LOG_TAG, "recognition failed: ${failure?.javaClass?.simpleName}")
            // The model may be gone although it was noted as ready.
            if (notes != null) {
                notes.note(tag, null)
                refreshFor(tag)
            }
            if (texts.all { it == null }) throw RecognitionFailedException(failure)
        }
        while (texts.size < lines.size) texts += null
        return LineTexts(texts, finished, works)
    }

    /** Whether the recogniser reads anything now, asked with a plain stroke like an "l". */
    private suspend fun canRead(tag: String): Boolean = try {
        backend.recognize(tag, PLAIN_STROKE, "")
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }

    /** The recognised lines for [texts] (see [LineTexts.texts]) with the boxes of their words; lines without words are left out. */
    internal fun assemble(lines: List<InkLine>, texts: List<String?>): List<RecognizedLine> = lines.mapIndexedNotNull { index, line ->
        val text = texts[index]?.ifEmpty { null } ?: return@mapIndexedNotNull null
        val words = text.split(' ')
        val boxes = WordRegions.approximate(line, words)
        RecognizedLine(
            text = text,
            bounds = line.bounds,
            words = words.mapIndexed { i, w -> RecognizedWord(w, boxes[i].left, boxes[i].top, boxes[i].right, boxes[i].bottom) },
        )
    }

    private fun beginUse() = synchronized(useLock) {
        uses++
        releaseJob?.cancel()
        releaseJob = null
    }

    private fun endUse() = synchronized(useLock) {
        if (--uses > 0) return@synchronized
        releaseJob = scope.launch {
            delay(releaseMs)
            release()
        }
    }

    /** Lets go of the loaded model unless something is being recognised; the next recognition loads it again. */
    internal fun release() = synchronized(useLock) {
        // Without a pending release nothing was used since the last one.
        if (uses > 0 || releaseJob == null) return@synchronized
        releaseJob?.cancel()
        releaseJob = null
        backend.close()
    }

    /** Sets the state of the model of [tag] from [notes], or from ML Kit when they do not know. */
    private suspend fun refreshFor(tag: String) {
        val newStatus = try {
            val noted = notes?.isReady(tag)
            when {
                synchronized(stateLock) { downloadingTag == tag } -> HwrModelStatus.DOWNLOADING
                noted != null -> if (noted) HwrModelStatus.READY else HwrModelStatus.MISSING
                !backend.isSupported(tag) -> HwrModelStatus.FAILED
                else -> {
                    val ready = backend.isModelDownloaded(tag)
                    notes?.note(tag, ready)
                    if (ready) HwrModelStatus.READY else HwrModelStatus.MISSING
                }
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

        private val PLAIN_STROKE = InkLine(
            InkBounds(0f, 0f, 1f, 20f),
            listOf(InkStroke(-1, List(21) { InkPoint(it / 20f, it.toFloat(), it * 8L) })),
        )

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
