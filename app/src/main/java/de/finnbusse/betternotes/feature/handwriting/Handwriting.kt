package de.finnbusse.betternotes.feature.handwriting

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.EnginePage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class HwrModelStatus { MISSING, DOWNLOADING, READY, FAILED }

/**
 * On-device handwriting recognition (ML Kit Digital Ink). Placeholder until the implementation
 * lands. The language follows `AppSettings.handwritingLanguage`.
 */
class HandwritingRecognizer(private val app: AppContainer) {
    val status: StateFlow<HwrModelStatus> = MutableStateFlow(HwrModelStatus.MISSING)

    /** Starts downloading the language model (about 20 MB); progress is reflected in [status]. */
    fun downloadModel() = Unit

    suspend fun deleteModel() = Unit

    /** Recognises the selected ink of [page]; null when the model is missing or nothing was recognised. */
    suspend fun recognizeSelection(page: EnginePage): String? = null
}

/**
 * Keeps the search index current: after a page is saved it indexes the text of its text boxes
 * and (when the model is available and enabled) its recognised handwriting.
 */
class ContentIndexer(private val app: AppContainer) {
    fun start() = Unit
}
