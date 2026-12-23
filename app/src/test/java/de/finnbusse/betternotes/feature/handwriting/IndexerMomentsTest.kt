package de.finnbusse.betternotes.feature.handwriting

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity.Companion.TEXT_ONLY
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** When the indexer works and when it leaves the user alone, under virtual time. */
@RunWith(AndroidJUnit4::class)
class IndexerMomentsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun rigTest(
        backend: SlowBackend = SlowBackend(),
        notes: ModelNotes? = null,
        test: suspend TestScope.(IndexerRig) -> Unit,
    ) = runTest {
        val rig = IndexerRig(testScheduler, folder.root, backend, notes)
        try {
            test(rig)
        } finally {
            rig.close()
        }
    }

    /** The app is open and everything there is was indexed. */
    private suspend fun IndexerRig.settled() {
        presence.shown()
        indexer.start()
        delay(5 * 60_000)
        reads.clear()
        inkReads.clear()
        backend.lines.clear()
    }

    private val minute = 60_000L

    // ------------------------------------------------------------ natural moments

    @Test
    fun aPageIsRecognizedSomeMinutesAfterItWasLeftAndNeverWhileItIsOnScreen() = rigTest { rig ->
        rig.notebook("d", "p0", "p1")
        rig.settled()
        val open = rig.presence.open("d")
        open.show(0, 0) { "p$it" }
        rig.write("d", "p0", 1)
        delay(2 * minute)
        open.show(1, 1) { "p$it" }
        rig.write("d", "p1", 2)
        delay(2 * minute)
        assertEquals("the pen was used within the last minutes", emptyList<String>(), rig.reads)
        delay(2 * minute)
        assertEquals("the page on screen is left alone", listOf("p0"), rig.reads)
        delay(60 * minute)
        assertEquals(listOf("p0"), rig.reads)

        // Once it is left as well, its turn comes.
        open.show(0, 0) { "p$it" }
        delay(minute)
        assertEquals(listOf("p0", "p1"), rig.reads)
        assertEquals("wort2", rig.handwriting("p1"))
    }

    @Test
    fun aClosedNotebookIsRecognizedOnceAndTheModelIsLetGo() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        val closedBefore = rig.backend.closed
        val open = rig.presence.open("d")
        open.show(0, 0) { "p$it" }
        repeat(3) { rig.write("d", "p0", it) }
        open.close()
        delay(20_000)
        assertEquals("not at once: it may be opened again", 0, rig.reads.size)
        delay(20_000)
        assertEquals("wort0\nwort1\nwort2", rig.handwriting("p0"))
        delay(60 * minute)
        assertEquals(listOf("p0"), rig.reads)
        assertEquals(closedBefore + 1, rig.backend.closed)
    }

    @Test
    fun theAppLeavingTheScreenIsOneShortBurst() = rigTest(SlowBackend(lineMs = 500)) { rig ->
        rig.notebook("d", "p0", "p1")
        rig.settled()
        val open = rig.presence.open("d")
        open.show(0, 1) { "p$it" }
        repeat(20) { rig.write("d", "p0", it) }
        delay(1_000)
        repeat(20) { rig.write("d", "p1", 100 + it) }
        val left = testScheduler.currentTime
        rig.presence.hidden()
        delay(60 * minute)
        val first = rig.backend.lines.size
        assertTrue("$first lines in one burst", first in 10..16)
        assertTrue("latest first", rig.backend.lines.first() >= 100f)
        val last = rig.watched.moments.last()
        assertTrue("over after ${last - left} ms", last - left <= 11_000)
        assertTrue("the model is let go at once", rig.backend.closed > 0)

        // The rest later, and nothing twice.
        rig.presence.shown()
        delay(1_000)
        rig.presence.hidden()
        delay(minute)
        rig.presence.shown()
        delay(1_000)
        rig.presence.hidden()
        delay(minute)
        assertEquals(40, rig.backend.lines.size)
        assertEquals(40, rig.backend.lines.toSet().size)
        assertEquals(20, rig.handwriting("p1")!!.lines().size)
    }

    @Test
    fun comingBackEndsTheBurstWithTheNextLine() = rigTest(SlowBackend(lineMs = 500)) { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        rig.presence.open("d").show(0, 0) { "p$it" }
        repeat(10) { rig.write("d", "p0", it) }
        rig.presence.hidden()
        delay(3_700)
        rig.presence.shown()
        val then = rig.backend.lines.size
        delay(5 * minute)
        assertTrue(then in 1..5)
        assertTrue("one line was under way", rig.backend.lines.size <= then + 1)
    }

    @Test
    fun aTouchInterruptsWorkOnAnotherNotebook() = rigTest(SlowBackend(lineMs = 500)) { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        repeat(30) { rig.write("d", "p0", it) }
        delay(33_000)
        val then = rig.backend.lines.size
        assertTrue("began: $then", then in 1..10)
        rig.presence.touched()
        delay(9_000)
        assertTrue(rig.backend.lines.size <= then + 1)
        delay(minute)
        assertEquals("goes on where it stopped", 30, rig.backend.lines.size)
        assertEquals(30, rig.handwriting("p0")!!.lines().size)
    }

    @Test
    fun typingOnTheKeyboardOfTheScreenCountsAsWritingToo() = rigTest { rig ->
        rig.notebook("a", "a0")
        rig.notebook("b", "b0")
        rig.settled()
        rig.write("a", "a0", 1)
        // Its keys reach no window of the app; the text box is saved every few seconds.
        rig.presence.open("b").show(0, 0) { "b0" }
        repeat(60) {
            rig.typed["b0"] = "Satz $it"
            rig.save("b", "b0")
            delay(5_000)
        }
        assertEquals(emptyList<String>(), rig.reads)
        delay(minute)
        assertEquals("wort1", rig.handwriting("a0"))
    }

    @Test
    fun nothingRunsBesidePlayback() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        rig.write("d", "p0", 1)
        rig.playing = true
        delay(10 * minute)
        assertEquals(0, rig.reads.size)
        rig.playing = false
        delay(2 * minute)
        assertEquals("wort1", rig.handwriting("p0"))
    }

    @Test
    fun withNothingToDoNothingWakesUp() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        val before = rig.watched.moments.size
        delay(24 * 60 * minute)
        assertEquals(before, rig.watched.moments.size)
    }

    @Test
    fun aProcessWithoutAWindowDoesNotIndex() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.ink["p0"] = listOf(IndexerRig.line(1))
        rig.indexer.start()
        delay(60 * minute)
        assertEquals(0, rig.reads.size)
    }

    // ------------------------------------------------------------ only what changed

    @Test
    fun oneMoreLineCostsOneLineAndAMovedLineNone() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        repeat(12) { rig.write("d", "p0", it) }
        delay(minute)
        assertEquals(12, rig.backend.lines.size)
        rig.write("d", "p0", 12)
        delay(minute)
        assertEquals(13, rig.backend.lines.size)

        // Moved, and one line rubbed out: nothing to recognise, but the index follows.
        rig.ink["p0"] = (1..12).map { IndexerRig.line(it, dx = 31.37f, dy = 212.71f) }
        rig.save("d", "p0")
        delay(minute)
        assertEquals(13, rig.backend.lines.size)
        assertEquals((1..12).joinToString("\n") { "wort$it" }, rig.handwriting("p0"))
    }

    @Test
    fun unchangedTypedTextIsNotWrittenAgain() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.typed["p0"] = "Hausaufgaben"
        rig.settled()
        fun row() = rig.db.openHelper.readableDatabase.query("SELECT rowid FROM search_index WHERE kind = 'text'").use {
            it.moveToFirst()
            it.getLong(0)
        }
        // A later row, so that a rewritten one would get another number.
        rig.search.setPageText("x", "x", "title", "x")
        val before = row()
        rig.write("d", "p0", 1)
        delay(minute)
        assertEquals("wort1", rig.handwriting("p0"))
        assertEquals(before, row())
        rig.typed["p0"] = "Hausaufgaben Seite 12"
        rig.save("d", "p0")
        delay(minute)
        assertEquals("Hausaufgaben Seite 12", rig.search.getPageText("p0", "text"))
    }

    // ------------------------------------------------------------ search

    @Test
    fun aSearchFindsWhatWasWrittenAMomentAgo() = rigTest { rig ->
        rig.notebook("d", "p0", "p1", "p2")
        rig.settled()
        rig.presence.open("d").show(0, 2) { "p$it" }
        rig.typed["p0"] = "getippt"
        for (page in 0..2) {
            repeat(5) { rig.write("d", "p$page", page * 100 + it) }
            delay(1_000)
        }
        val revision = rig.indexer.revision.value
        val begin = testScheduler.currentTime
        val search = launch { rig.indexer.catchUp() }
        delay(1)
        assertEquals("typed text at once", 1, rig.search.search("getippt").size)
        assertTrue(rig.indexer.revision.value > revision)
        delay(5 * 40)
        assertEquals("the page changed last comes first", 1, rig.search.search("wort204").size)
        assertEquals(0, rig.search.search("wort4").count { it.pageId == "p0" })
        search.join()
        assertEquals(15 * 40L, testScheduler.currentTime - begin)
        assertEquals("p0", rig.search.search("wort4").single().pageId)

        // Asked again, nothing is left to do.
        val reads = rig.reads.size
        rig.indexer.catchUp()
        assertEquals(reads, rig.reads.size)
    }

    @Test
    fun aSearchDoesNotWorkOnTheThreadOfTheScreen() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        rig.write("d", "p0", 1)
        val indexers = rig.scope.coroutineContext[ContinuationInterceptor]
        val used = HashSet<ContinuationInterceptor?>()
        rig.backend.onLine = { used += currentCoroutineContext()[ContinuationInterceptor] }
        rig.indexer.catchUp()
        assertEquals(setOf(indexers), used)
    }

    @Test
    fun aSearchInOneNotebookLeavesTheOthersForLater() = rigTest { rig ->
        rig.notebook("a", "a0")
        rig.notebook("b", "b0")
        rig.settled()
        rig.write("a", "a0", 1)
        rig.write("b", "b0", 2)
        rig.indexer.catchUp("a")
        assertEquals("wort1", rig.handwriting("a0"))
        assertNull(rig.handwriting("b0"))
        delay(minute)
        assertEquals("wort2", rig.handwriting("b0"))
    }

    @Test
    fun leavingTheSearchStopsItAndKeepsWhatWasDone() = rigTest(SlowBackend(lineMs = 1_000)) { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        val open = rig.presence.open("d")
        open.show(0, 0) { "p$it" }
        repeat(10) { rig.write("d", "p0", it) }
        val search = launch { rig.indexer.catchUp() }
        delay(4_500)
        search.cancel()
        assertEquals(4, rig.backend.lines.size)
        delay(minute)
        assertEquals(4, rig.backend.lines.size)
        rig.indexer.catchUp()
        assertEquals(10, rig.backend.lines.size)
    }

    // ------------------------------------------------------------ backlog

    private suspend fun IndexerRig.library(pages: Int) {
        notebook("d", *Array(pages) { "p$it" })
        repeat(pages) { ink["p$it"] = listOf(IndexerRig.line(it)) }
    }

    @Test
    fun aBacklogWaitsForPowerAndIsHandedOver() = rigTest { rig ->
        rig.library(40)
        rig.powered = false
        rig.typed["p7"] = "getippt"
        rig.presence.shown()
        rig.indexer.start()
        delay(60 * minute)
        assertEquals(0, rig.backend.lines.size)
        assertEquals("typed text does not wait for the handwriting", "getippt", rig.search.getPageText("p7", "text"))
        assertEquals("every page once", 40, rig.reads.size)
        assertEquals(emptyList<String>(), rig.inkReads)

        // At night, on the charger.
        rig.presence.hidden()
        delay(minute)
        assertEquals("not in the burst either", 0, rig.backend.lines.size)
        assertEquals(1, rig.backlogs)
        assertTrue(rig.indexer.workOff(8 * minute))
        assertEquals(40, rig.backend.lines.toSet().size)
        assertEquals("wort39", rig.handwriting("p39"))
    }

    @Test
    fun whoeverOpensTheAppEndsTheWorkOnTheCharger() = rigTest(SlowBackend(lineMs = 1_000)) { rig ->
        rig.library(30)
        rig.presence.shown()
        rig.indexer.start()
        delay(1_000)
        rig.presence.hidden()
        delay(minute)
        assertEquals(1, rig.backlogs)
        val work = async { rig.indexer.workOff(8 * minute) }
        delay(5_500)
        rig.presence.shown()
        assertTrue("nothing to come back for on a timer", work.await())
        val then = rig.backend.lines.size
        assertTrue(then in 1..6)
        delay(30_000)
        assertTrue(rig.backend.lines.size <= then + 1)
        // What is left is handed over once more when the app leaves, not at every glance at it.
        rig.presence.hidden()
        delay(minute)
        assertEquals(2, rig.backlogs)
        repeat(5) {
            rig.presence.shown()
            delay(1_000)
            rig.presence.hidden()
            delay(minute)
        }
        assertEquals(2, rig.backlogs)
        assertTrue(rig.indexer.workOff(8 * minute))
        assertEquals(30, rig.backend.lines.toSet().size)
    }

    @Test
    fun aBacklogIsDoneInPortionsWhileTheUserIsIdle() = rigTest { rig ->
        rig.library(35)
        rig.presence.shown()
        rig.indexer.start()
        delay(50_000)
        assertEquals("idle for less than a minute", 0, rig.backend.lines.size)
        delay(20_000)
        assertEquals(10, rig.backend.lines.size)
        rig.presence.touched()
        delay(55_000)
        assertEquals(10, rig.backend.lines.size)
        delay(10 * minute)
        assertEquals(35, rig.backend.lines.size)
    }

    @Test
    fun aLimitedRunSaysThatSomethingIsLeft() = rigTest(SlowBackend(lineMs = 1_000)) { rig ->
        rig.library(30)
        rig.presence.shown()
        rig.presence.hidden()
        rig.indexer.start()
        delay(minute)
        assertFalse(rig.indexer.workOff(10_000))
        assertTrue(rig.backend.lines.size in 5..10)
        assertTrue(rig.indexer.workOff(8 * minute))
    }

    // ------------------------------------------------------------ language and model

    @Test
    fun aNewLanguageRecognizesThePagesAgain() = rigTest(SlowBackend(setOf("de-DE", "en-US"))) { rig ->
        rig.notebook("d", "p0", "p1")
        rig.ink["p0"] = listOf(IndexerRig.line(1))
        rig.ink["p1"] = listOf(IndexerRig.line(2))
        rig.presence.shown()
        rig.indexer.start()
        delay(minute)
        assertEquals("de-DE", rig.languageOf("p0"))
        rig.settings.value = rig.settings.value.copy(handwritingLanguage = "en-US")
        rig.language.value = "en-US"
        delay(minute)
        assertEquals("en-US", rig.languageOf("p0"))
        assertEquals("en-US", rig.languageOf("p1"))
        assertEquals("what was remembered is of the other language", 4, rig.backend.lines.size)
    }

    @Test
    fun withoutAModelNoInkIsReadUntilItArrives() = rigTest(SlowBackend(emptySet())) { rig ->
        rig.notebook("d", "p0")
        rig.typed["p0"] = "nur Text"
        rig.settled()
        rig.write("d", "p0", 1)
        rig.presence.hidden()
        delay(minute)
        rig.presence.shown()
        rig.indexer.catchUp()
        assertEquals("nur Text", rig.search.getPageText("p0", "text"))
        assertEquals(TEXT_ONLY, rig.languageOf("p0"))
        assertEquals(emptyList<String>(), rig.inkReads)

        rig.recognizer.downloadModel()
        delay(minute)
        assertEquals("wort1", rig.handwriting("p0"))
        assertEquals("de-DE", rig.languageOf("p0"))
    }

    @Test
    fun withTheSwitchOffNoInkIsReadAndNothingIsAsked() = rigTest(notes = ForgetfulNotes()) { rig ->
        rig.settings.value = rig.settings.value.copy(handwritingIndexing = false)
        rig.notebook("d", "p0")
        rig.settled()
        rig.write("d", "p0", 1)
        rig.indexer.catchUp()
        rig.presence.hidden()
        delay(minute)
        assertEquals(emptyList<String>(), rig.inkReads)
        assertEquals(0, rig.backend.lines.size)
        assertEquals("ML Kit is not even started", 0, rig.backend.stateQuestions)
        assertEquals(0, rig.backend.closed)
    }

    @Test
    fun aModelNobodyWroteDownIsAskedForOnce() = rigTest(notes = ForgetfulNotes()) { rig ->
        rig.notebook("d", "p0")
        rig.presence.shown()
        rig.indexer.start()
        delay(5_000)
        assertEquals("not at the start of the app", 0, rig.backend.stateQuestions)
        rig.write("d", "p0", 1)
        delay(5 * minute)
        assertEquals("wort1", rig.handwriting("p0"))
        assertEquals(1, rig.backend.stateQuestions)
    }

    /** An older version of the app knew of no notes. */
    private class ForgetfulNotes : ModelNotes {
        private val known = HashMap<String, Boolean?>()
        override fun isReady(tag: String) = known[tag]
        override fun note(tag: String, ready: Boolean?) {
            known[tag] = ready
        }
    }

    // ------------------------------------------------------------ lines that cannot be read

    /** The user goes on, the app is left and opened again, somebody searches. */
    private suspend fun IndexerRig.aDayGoesBy() = repeat(3) {
        indexer.catchUp()
        presence.hidden()
        delay(minute)
        presence.shown()
        delay(5 * minute)
    }

    @Test
    fun aLineThatIsRefusedDoesNotHoldUpTheRestOfThePage() = rigTest(notes = ForgetfulNotes()) { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        rig.backend.refuses = { it == 2L }
        for (n in 1..3) rig.write("d", "p0", n)
        delay(minute)
        assertEquals("wort1\nwort3", rig.handwriting("p0"))

        // The first line is rubbed out: its word is not found any more, whatever the second one does.
        rig.ink["p0"] = listOf(IndexerRig.line(2), IndexerRig.line(3))
        rig.save("d", "p0")
        rig.indexer.catchUp()
        assertEquals("wort3", rig.handwriting("p0"))
        assertEquals(0, rig.search.search("wort1").size)

        // It is not asked for for ever, and nobody doubts that the model is there.
        rig.aDayGoesBy()
        assertEquals("de-DE", rig.languageOf("p0"))
        val asked = rig.backend.asked.size
        val reads = rig.reads.size
        assertTrue("asked for ${rig.backend.asked}", rig.backend.asked.count { it == 2L } <= 6)
        assertEquals(listOf(1L, 3L), rig.backend.asked.filter { it != 2L })
        rig.aDayGoesBy()
        assertEquals(asked, rig.backend.asked.size)
        assertEquals(reads, rig.reads.size)
        assertEquals("the model was asked for once", 1, rig.backend.stateQuestions)

        // Only refused lines are left.
        rig.ink["p0"] = listOf(IndexerRig.line(2))
        rig.save("d", "p0")
        rig.indexer.catchUp()
        assertEquals(0, rig.search.search("wort3").size)
        rig.aDayGoesBy()
        assertEquals("de-DE", rig.languageOf("p0"))
    }

    @Test
    fun aLineThatFailedOnceIsAskedForAgainAndTheOthersAreNot() = rigTest { rig ->
        rig.notebook("d", "p0", "p1")
        rig.settled()
        var failures = 1
        rig.backend.refuses = { it == 2L && failures-- > 0 }
        for (n in 1..3) rig.write("d", "p0", n)
        delay(minute)
        assertEquals("what could be read is found at once", "wort1\nwort3", rig.handwriting("p0"))
        delay(60 * minute)
        assertEquals("not again and again beside the user", listOf(1L, 2L, 3L), rig.backend.asked)

        rig.indexer.catchUp()
        assertEquals("p0", rig.search.search("wort2").single().pageId)
        assertEquals("wort1\nwort2\nwort3", rig.handwriting("p0"))
        assertEquals("de-DE", rig.languageOf("p0"))
        rig.aDayGoesBy()
        assertEquals(listOf(1L, 2L, 3L, 2L), rig.backend.asked)

        // The same without a search, and although the process was killed in between.
        failures = 1
        rig.ink["p1"] = listOf(IndexerRig.line(1), IndexerRig.line(2))
        rig.save("d", "p1")
        delay(minute)
        assertEquals("wort1", rig.handwriting("p1"))
        rig.restart()
        rig.presence.shown()
        rig.indexer.start()
        delay(minute)
        assertEquals("wort1\nwort2", rig.handwriting("p1"))
    }

    @Test
    fun aRecognizerThatDoesNotWorkIsNotTheFaultOfTheLines() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        for (n in 1..3) rig.write("d", "p0", n)
        delay(minute)
        rig.backend.broken = true
        rig.ink["p0"] = (2..5).map { IndexerRig.line(it) }
        rig.save("d", "p0")
        // Much longer than a line is given that only it cannot read.
        repeat(5) { rig.aDayGoesBy() }
        assertEquals("what is known is right all the same", "wort2\nwort3", rig.handwriting("p0"))
        rig.backend.broken = false
        rig.indexer.catchUp()
        assertEquals((2..5).joinToString("\n") { "wort$it" }, rig.handwriting("p0"))
        assertEquals("de-DE", rig.languageOf("p0"))
    }

    @Test
    fun aModelThatIsGoneIsNoticedOnAPageThatIsMostlyKnown() = rigTest(notes = ForgetfulNotes()) { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        for (n in 1..3) rig.write("d", "p0", n)
        delay(minute)
        // Google removed it; nobody told the app.
        rig.backend.downloadedTags.clear()
        rig.backend.broken = true
        rig.write("d", "p0", 4)
        repeat(5) { rig.aDayGoesBy() }
        assertEquals(HwrModelStatus.MISSING, rig.recognizer.status.value)

        rig.backend.broken = false
        rig.recognizer.downloadModel()
        delay(5 * minute)
        assertEquals((1..4).joinToString("\n") { "wort$it" }, rig.handwriting("p0"))
        assertEquals(1, rig.backend.asked.count { it == 1L })
    }

    // ------------------------------------------------------------ things that go on meanwhile

    @Test
    fun aClockThatWasSetBackHidesNoWords() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        rig.write("d", "p0", 1)
        // Saved while the clock of the tablet was a day ahead.
        rig.db.pageDao().touch("p0", 9_000_000_000)
        delay(minute)
        assertEquals("wort1", rig.handwriting("p0"))
        assertEquals(9_000_000_000, rig.db.searchDao().getIndexState("p0")?.indexedModifiedAt)

        rig.write("d", "p0", 2)
        delay(minute)
        assertEquals("wort1\nwort2", rig.handwriting("p0"))
        val reads = rig.reads.size
        rig.aDayGoesBy()
        assertEquals("once is enough", reads, rig.reads.size)
    }

    @Test
    fun aRestoreIsWaitedForAndABackupNeverWaits() = rigTest(SlowBackend(lineMs = 1_000)) { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        rig.restoreLock.lock()
        repeat(5) { rig.write("d", "p0", it) }
        delay(5 * minute)
        assertEquals("nothing is read during a restore", 0, rig.reads.size)
        rig.restoreLock.unlock()
        delay(2_500)
        assertTrue(rig.backend.lines.size in 1..4)
        assertTrue("free while a page is recognised", rig.restoreLock.tryLock())
        // A restore begins in the middle of it and brings another state of the page.
        delay(10_000)
        assertNull(rig.handwriting("p0"))
        rig.db.pageDao().touch("p0", 5)
        rig.ink["p0"] = listOf(IndexerRig.line(77))
        rig.db.searchDao().clearIndexState()
        rig.restoreLock.unlock()
        delay(minute)
        assertEquals("the page as it is now", "wort77", rig.handwriting("p0"))
    }

    @Test
    fun aPageDeletedMeanwhileLeavesNothingBehind() = rigTest(SlowBackend(lineMs = 1_000)) { rig ->
        rig.notebook("d", "p0", "p1")
        rig.settled()
        repeat(5) { rig.write("d", "p0", it) }
        delay(33_000)
        assertTrue(rig.backend.lines.size in 1..4)
        rig.db.pageDao().delete(listOf("p0"))
        rig.db.searchDao().deletePage("p0")
        rig.db.searchDao().deleteIndexStateForPages(listOf("p0"))
        delay(minute)
        assertNull(rig.handwriting("p0"))
        assertNull(rig.languageOf("p0"))
        assertFalse("p0" in rig.memory.pages())
    }

    @Test
    fun whatIsRememberedOfDeletedPagesGoes() = rigTest { rig ->
        rig.memory.save("gone", PageMemory("de-DE"))
        rig.notebook("d", "p0")
        rig.settled()
        assertTrue("gone" in rig.memory.pages())
        rig.presence.hidden()
        delay(minute)
        assertEquals(listOf("p0"), rig.memory.pages())
    }

    @Test
    fun aKilledProcessGoesOnWhereItWas() = rigTest(SlowBackend(lineMs = 100)) { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        repeat(50) { rig.write("d", "p0", it) }
        rig.presence.hidden()
        delay(1_500 + 45 * 100)
        val done = rig.backend.lines.size
        assertTrue("$done lines", done in 40..46)
        // Killed without another word: only what is on disk counts.
        val onDisk = folder.root.listFiles()!!.associate { it.name to it.readBytes() }
        rig.restart()
        folder.root.listFiles()!!.forEach { it.delete() }
        onDisk.forEach { (name, bytes) -> folder.root.resolve(name).writeBytes(bytes) }
        rig.presence.shown()
        rig.indexer.start()
        delay(minute)
        assertEquals(50, rig.handwriting("p0")!!.lines().size)
        assertTrue("${rig.backend.lines.size} lines in all", rig.backend.lines.size <= 50 + 20)
    }

    @Test
    fun aLostOrDamagedMemoryMeansRecognizingAgain() = rigTest { rig ->
        rig.notebook("d", "p0")
        rig.settled()
        repeat(3) { rig.write("d", "p0", it) }
        delay(minute)
        folder.root.resolve("p0").writeBytes(ByteArray(40) { it.toByte() })
        rig.write("d", "p0", 3)
        delay(minute)
        assertEquals(3 + 4, rig.backend.lines.size)
        assertEquals(4, rig.handwriting("p0")!!.lines().size)
        assertNotNull(rig.memory.load("p0"))
    }
}
