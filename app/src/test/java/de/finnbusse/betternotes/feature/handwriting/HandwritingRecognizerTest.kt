package de.finnbusse.betternotes.feature.handwriting

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HandwritingRecognizerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val language = MutableStateFlow("de-DE")

    @After
    fun tearDown() = scope.cancel()

    private fun recognizer(backend: FakeBackend) = HandwritingRecognizer(scope, language, backend)

    private suspend fun HandwritingRecognizer.awaitStatus(expected: HwrModelStatus) =
        eventually(message = "status $expected, is ${status.value}") { status.value == expected }

    @Test
    fun statusIsMissingWithoutModelAndReadyWithIt() = runBlocking {
        val missing = recognizer(FakeBackend())
        val ready = recognizer(FakeBackend(downloaded = setOf("de-DE")))
        ready.awaitStatus(HwrModelStatus.READY)
        assertEquals(HwrModelStatus.MISSING, missing.status.value)
    }

    @Test
    fun downloadGoesThroughDownloadingToReady() = runBlocking {
        val backend = FakeBackend().apply { downloadGate = CompletableDeferred() }
        val r = recognizer(backend)
        r.awaitStatus(HwrModelStatus.MISSING)
        r.downloadModel()
        assertEquals(HwrModelStatus.DOWNLOADING, r.status.value)
        // A second request while downloading is ignored.
        r.downloadModel()
        backend.downloadGate!!.complete(Unit)
        r.awaitStatus(HwrModelStatus.READY)
        assertTrue("de-DE" in backend.downloadedTags)
    }

    @Test
    fun failedDownloadEndsInFailedAndCanBeRetried() = runBlocking {
        val backend = FakeBackend().apply { downloadFailure = IOException("offline") }
        val r = recognizer(backend)
        r.awaitStatus(HwrModelStatus.MISSING)
        r.downloadModel()
        r.awaitStatus(HwrModelStatus.FAILED)
        backend.downloadFailure = null
        r.downloadModel()
        r.awaitStatus(HwrModelStatus.READY)
    }

    @Test
    fun aFailedDownloadSaysWhatWasInTheWay() = runBlocking {
        val backend = FakeBackend().apply { downloadFailure = ModelDownloadException(HwrModelProblem.OFFLINE) }
        val r = recognizer(backend)
        r.awaitStatus(HwrModelStatus.MISSING)
        r.downloadModel()
        r.awaitStatus(HwrModelStatus.FAILED)
        assertEquals(HwrModelProblem.OFFLINE, r.problem.value)
        backend.downloadFailure = IOException("something else")
        r.downloadModel()
        eventually(message = "the second reason") { r.status.value == HwrModelStatus.FAILED && r.problem.value == HwrModelProblem.UNKNOWN }
    }

    @Test
    fun deleteReturnsToMissing() = runBlocking {
        val backend = FakeBackend(downloaded = setOf("de-DE"))
        val r = recognizer(backend)
        r.awaitStatus(HwrModelStatus.READY)
        r.deleteModel()
        assertEquals(HwrModelStatus.MISSING, r.status.value)
        assertFalse("de-DE" in backend.downloadedTags)
    }

    @Test
    fun failingDeleteIsFailedNotACrash() = runBlocking {
        val backend = FakeBackend(downloaded = setOf("de-DE")).apply { deleteFailure = IllegalStateException("boom") }
        val r = recognizer(backend)
        r.awaitStatus(HwrModelStatus.READY)
        r.deleteModel()
        assertEquals(HwrModelStatus.FAILED, r.status.value)
    }

    @Test
    fun mlKitThatCannotInitialiseIsFailed() = runBlocking {
        val backend = FakeBackend().apply { stateFailure = IllegalStateException("MlKitContext has not been initialized") }
        recognizer(backend).awaitStatus(HwrModelStatus.FAILED)
    }

    @Test
    fun linkageErrorsAreContainedToo() = runBlocking {
        val backend = FakeBackend().apply { stateFailure = NoClassDefFoundError("play services") }
        recognizer(backend).awaitStatus(HwrModelStatus.FAILED)
    }

    @Test
    fun unsupportedLanguageIsFailed() = runBlocking {
        language.value = "xx-XX"
        recognizer(FakeBackend()).awaitStatus(HwrModelStatus.FAILED)
    }

    @Test
    fun statusFollowsLanguageChanges() = runBlocking {
        val r = recognizer(FakeBackend(downloaded = setOf("de-DE")))
        r.awaitStatus(HwrModelStatus.READY)
        language.value = "en-US"
        r.awaitStatus(HwrModelStatus.MISSING)
        language.value = "de-DE"
        r.awaitStatus(HwrModelStatus.READY)
    }

    @Test
    fun languagesAreFilteredToSupportedTagsGermanFirst() {
        val backend = FakeBackend(supported = setOf("de-DE", "fr-FR", "ja"))
        val r = recognizer(backend)
        assertEquals(listOf("de-DE", "fr-FR", "ja"), r.languages.map { it.tag })
        assertEquals("Deutsch", r.languages.first().displayName)
    }

    @Test
    fun curatedListStartsWithGermanAndHasNativeNames() {
        val tags = HandwritingRecognizer.CURATED_LANGUAGES
        assertEquals("de-DE", tags.first().tag)
        assertEquals(tags.size, tags.map { it.tag }.toSet().size)
        assertTrue(tags.any { it.tag == "en-GB" && it.displayName.contains("UK") })
        assertTrue(tags.any { it.displayName == "Français" })
    }

    @Test
    fun recognizeIsEmptyUntilReady() = runBlocking {
        val r = recognizer(FakeBackend())
        r.awaitStatus(HwrModelStatus.MISSING)
        assertTrue(r.recognize(listOf(inkLine(0f))).isEmpty())
    }

    @Test
    fun recognizesLinesWithPreContextAndWordBoxes() = runBlocking {
        val backend = FakeBackend(downloaded = setOf("de-DE"))
        backend.texts[0f] = "  Hello   world "
        backend.texts[100f] = null
        backend.texts[200f] = "Bye"
        val r = recognizer(backend)
        r.awaitStatus(HwrModelStatus.READY)
        val result = r.recognize(listOf(inkLine(0f), inkLine(100f, top = 30f), inkLine(200f, top = 60f)))
        assertEquals(listOf("Hello world", "Bye"), result.map { it.text })
        assertEquals(listOf("Hello", "world"), result[0].words.map { it.text })
        // A single stroke cannot be split into two words: both get the line box.
        assertEquals(result[0].bounds.left, result[0].words[1].left, 0f)
        assertEquals(result[0].bounds.right, result[0].words[1].right, 0f)
        // Pre-context is the previous recognised line.
        assertEquals(listOf("", "Hello world", "Hello world"), backend.preContexts.toList())
    }

    @Test
    fun totalFailureThrowsButEmptyTextIsNotAnError() = runBlocking {
        val backend = FakeBackend(downloaded = setOf("de-DE"))
        val r = recognizer(backend)
        r.awaitStatus(HwrModelStatus.READY)
        backend.recognizeFailure = IllegalStateException("native")
        val e = runCatching { r.recognize(listOf(inkLine(0f))) }.exceptionOrNull()
        assertTrue(e is RecognitionFailedException)
        // Not an error: recognised nothing.
        backend.recognizeFailure = null
        backend.texts[0f] = ""
        assertTrue(r.recognize(listOf(inkLine(0f))).isEmpty())
        backend.recognizeFailure = IllegalStateException("native")
        val again = runCatching { r.recognize(listOf(inkLine(0f), inkLine(50f))) }.exceptionOrNull()
        assertTrue(again is RecognitionFailedException)
    }

    @Test
    fun aModelThatIsGoneAlthoughItWasWrittenDownIsNoticed() = runBlocking {
        val notes = object : ModelNotes {
            val known = java.util.concurrent.ConcurrentHashMap(mapOf("de-DE" to true))
            override fun isReady(tag: String) = known[tag]
            override fun note(tag: String, ready: Boolean?) {
                if (ready == null) known.remove(tag) else known[tag] = ready
            }
        }
        val backend = FakeBackend().apply { recognizeFailure = IOException("model not found") }
        val r = HandwritingRecognizer(scope, language, backend, notes = notes)
        r.awaitStatus(HwrModelStatus.READY)
        assertTrue(runCatching { r.recognize(listOf(inkLine(0f))) }.isFailure)
        assertEquals("the settings offer the download again", HwrModelStatus.MISSING, r.status.value)
        assertEquals(false, notes.isReady("de-DE"))
        r.downloadModel()
        r.awaitStatus(HwrModelStatus.READY)
        backend.recognizeFailure = null
        assertEquals(1, r.recognize(listOf(inkLine(0f))).size)
    }
}
