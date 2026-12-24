package de.finnbusse.betternotes.feature.audio

import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.db.RecordingDao
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeDao : RecordingDao {
    val rows = MutableStateFlow<List<RecordingEntity>>(emptyList())
    override fun observeForDocument(docId: String): Flow<List<RecordingEntity>> =
        rows.map { l -> l.filter { it.docId == docId }.sortedByDescending { it.startedAt } }

    override suspend fun getForDocument(docId: String) = rows.value.filter { it.docId == docId }.sortedBy { it.startedAt }
    override suspend fun get(id: String) = rows.value.firstOrNull { it.id == id }
    override suspend fun upsert(recording: RecordingEntity) {
        rows.value = rows.value.filter { it.id != recording.id } + recording
    }

    override suspend fun delete(id: String) {
        rows.value = rows.value.filter { it.id != id }
    }
}

private class FakeRecorder(private val platform: FakePlatform) : RecorderEngine {
    var started: File? = null
    var released = false
    var amplitude = 0
    var levelReads = 0
    override fun start(file: File) {
        if (platform.recorderFailsToStart) throw IllegalStateException("start failed")
        file.writeBytes(ByteArray(64) { 1 })
        started = file
    }

    override fun maxAmplitude() = amplitude.also { levelReads++ }
    override fun stop() {
        if (platform.recorderFailsToStop) throw RuntimeException("stop failed")
    }

    override fun release() {
        released = true
    }
}

private class FakePlayer(override val durationMs: Long) : PlayerEngine {
    var positionReads = 0
    override var positionMs: Long = 0
        get() = field.also { positionReads++ }
    var playing = false
    var appliedSpeed = 1f
    var released = false
    override fun start() {
        playing = true
    }

    override fun pause() {
        playing = false
    }

    override fun seekTo(ms: Long) {
        positionMs = ms
    }

    override fun setSpeed(speed: Float) {
        appliedSpeed = speed
    }

    override fun release() {
        released = true
    }
}

private class FakePlatform(private val testScope: TestScope) : AudioPlatform {
    var mic = true
    var recorderFailsToStart = false
    var recorderFailsToStop = false
    var probedDuration = 4_000L
    var focusGranted = true
    var openFails = false
    var serviceStarts = 0
    var serviceStops = 0
    var focusHeld = false
    var noisy: (() -> Unit)? = null
    var focusLoss: (() -> Unit)? = null
    var playerCompleted: (() -> Unit)? = null
    var playerError: (() -> Unit)? = null
    val recorders = mutableListOf<FakeRecorder>()
    val players = mutableListOf<FakePlayer>()
    var recorderError: (() -> Unit)? = null

    override fun hasMicPermission() = mic
    override fun createRecorder(onError: () -> Unit): RecorderEngine {
        recorderError = onError
        return FakeRecorder(this).also { recorders += it }
    }

    override suspend fun openPlayer(file: File, onCompleted: () -> Unit, onError: () -> Unit): PlayerEngine {
        if (openFails) throw java.io.IOException("cannot open")
        playerCompleted = onCompleted
        playerError = onError
        return FakePlayer(probedDuration).also { players += it }
    }

    override fun probeDurationMs(file: File) = probedDuration
    override fun requestFocus(onLoss: () -> Unit): Boolean {
        focusLoss = onLoss
        focusHeld = focusGranted
        return focusGranted
    }

    override fun abandonFocus() {
        focusHeld = false
    }

    override fun registerNoisy(onNoisy: () -> Unit) {
        noisy = onNoisy
    }

    override fun unregisterNoisy() {
        noisy = null
    }

    override fun startForegroundService() {
        serviceStarts++
    }

    override fun stopForegroundService() {
        serviceStops++
    }

    override fun defaultTitle(index: Int, startedAt: Long) = "Rec $index"
    override fun wallClockMs() = 1_700_000_000_000L + testScope.testScheduler.currentTime
    override fun monotonicMs() = testScope.testScheduler.currentTime
}

@OptIn(ExperimentalCoroutinesApi::class)
class AudioCoreTest {
    private lateinit var root: File
    private lateinit var files: DocumentFiles
    private val dao = FakeDao()
    private var ids = 0

    @Before
    fun setUp() {
        root = Files.createTempDirectory("audio-core").toFile()
        files = DocumentFiles(File(root, "files"), File(root, "cache"))
    }

    private fun TestScope.core(platform: FakePlatform, scope: CoroutineScope = backgroundScope) =
        AudioCore(files, dao, platform, scope, StandardTestDispatcher(testScheduler), newId = { "r${++ids}" })

    private fun TestScope.watchedController(platform: FakePlatform): DefaultAudioController {
        val watched = MutableStateFlow(false)
        val core = AudioCore(
            files, dao, platform, backgroundScope, StandardTestDispatcher(testScheduler), newId = { "r${++ids}" }, watched = watched,
        )
        return DefaultAudioController(core, watched)
    }

    private fun TestScope.settle() {
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
    }

    private fun TestScope.seedRecording(id: String = "seed", docId: String = "doc", durationMs: Long = 4_000): RecordingEntity {
        val file = files.audioFile(docId, "$id.m4a").also { it.writeBytes(ByteArray(10)) }
        val rec = RecordingEntity(id, docId, null, "Seed", file.name, 1_000, durationMs, 10)
        dao.rows.value = dao.rows.value + rec
        return rec
    }

    // ------------------------------------------------------------------ recording

    @Test
    fun startWithoutPermissionFailsAndStaysIdle() = runTest {
        val p = FakePlatform(this).apply { mic = false }
        val c = core(p)
        assertFalse(c.startRecording("doc", null))
        assertEquals(AudioState.Idle, c.state.value)
        assertEquals(0, p.serviceStarts)
    }

    @Test
    fun recorderStartFailureEndsIdleAndLeavesNoFile() = runTest {
        val p = FakePlatform(this).apply { recorderFailsToStart = true }
        val c = core(p)
        assertFalse(c.startRecording("doc", "page"))
        assertEquals(AudioState.Idle, c.state.value)
        assertEquals(0, p.serviceStarts)
        assertTrue(files.audioDir("doc").listFiles().orEmpty().isEmpty())
        assertTrue(p.recorders.single().released)
        // and a later attempt works
        p.recorderFailsToStart = false
        assertTrue(c.startRecording("doc", "page"))
    }

    @Test
    fun startStopStoresRecordingWithTimelineAndMetadata() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        assertTrue(c.startRecording("doc", "page1"))
        val rec = c.state.value as AudioState.Recording
        assertEquals("doc", rec.docId)
        assertEquals(p.wallClockMs(), rec.startedAt)
        assertEquals(1, p.serviceStarts)

        testScheduler.advanceTimeBy(2_000)
        testScheduler.runCurrent()
        val running = c.state.value as AudioState.Recording
        assertNear(2_000L, running.elapsedMs, 60)

        c.stopRecording()
        assertEquals(AudioState.Idle, c.state.value)
        assertEquals(1, p.serviceStops)
        settle()
        val stored = dao.rows.value.single()
        assertEquals(rec.recordingId, stored.id)
        assertEquals("doc", stored.docId)
        assertEquals("page1", stored.pageId)
        assertEquals(rec.startedAt, stored.startedAt)
        assertEquals(4_000L, stored.durationMs)
        assertEquals(64L, stored.sizeBytes)
        assertEquals("Rec 1", stored.title)
        assertTrue(files.audioFile("doc", stored.fileName).exists())
    }

    @Test
    fun durationFallsBackToElapsedWhenProbeFails() = runTest {
        val p = FakePlatform(this).apply { probedDuration = 0 }
        val c = core(p)
        c.startRecording("doc", null)
        testScheduler.advanceTimeBy(1_500)
        c.stopRecording()
        settle()
        assertEquals(1_500L, dao.rows.value.single().durationMs)
    }

    @Test
    fun amplitudeIsNormalisedPerceptually() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        c.startRecording("doc", null)
        p.recorders.single().amplitude = 32767
        testScheduler.advanceTimeBy(60)
        testScheduler.runCurrent()
        assertEquals(1f, (c.state.value as AudioState.Recording).amplitude, 0.001f)
        p.recorders.single().amplitude = 0
        testScheduler.advanceTimeBy(60)
        testScheduler.runCurrent()
        assertEquals(0f, (c.state.value as AudioState.Recording).amplitude, 0.001f)
        c.stopRecording()
    }

    @Test
    fun stopFailureDiscardsPartialFile() = runTest {
        val p = FakePlatform(this).apply { recorderFailsToStop = true }
        val c = core(p)
        c.startRecording("doc", null)
        c.stopRecording()
        settle()
        assertEquals(AudioState.Idle, c.state.value)
        assertTrue(dao.rows.value.isEmpty())
        assertTrue(files.audioDir("doc").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun recorderErrorEndsInIdleButKeepsFinalisableAudio() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        c.startRecording("doc", null)
        testScheduler.advanceTimeBy(500)
        p.recorderError!!.invoke()
        testScheduler.runCurrent()
        settle()
        assertEquals(AudioState.Idle, c.state.value)
        assertEquals(1, p.serviceStops)
        assertEquals(1, dao.rows.value.size)
    }

    @Test
    fun recorderErrorIsReportedOnceButAUserStopIsNot() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val seen = mutableListOf<AudioError>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.errors.collect { seen += it } }
        c.startRecording("doc", null)
        c.stopRecording()
        settle()
        assertTrue(seen.isEmpty())
        c.startRecording("doc", null)
        p.recorderError!!.invoke()
        testScheduler.runCurrent()
        settle()
        assertEquals(listOf(AudioError.RECORDING_FAILED), seen)
    }

    @Test
    fun recorderErrorWithBrokenFileRemovesIt() = runTest {
        val p = FakePlatform(this).apply { recorderFailsToStop = true }
        val c = core(p)
        c.startRecording("doc", null)
        p.recorderError!!.invoke()
        testScheduler.runCurrent()
        settle()
        assertEquals(AudioState.Idle, c.state.value)
        assertTrue(dao.rows.value.isEmpty())
        assertTrue(files.audioDir("doc").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun pauseSplitsRecordingSoTimelineStaysTruthful() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        c.startRecording("doc", "page")
        val first = c.state.value as AudioState.Recording
        testScheduler.advanceTimeBy(1_000)
        c.pauseRecording()
        settle()
        val paused = c.state.value as AudioState.Recording
        assertTrue(paused.paused)
        assertEquals(first.recordingId, paused.recordingId)
        assertEquals(1, dao.rows.value.size)
        assertEquals(0, p.serviceStops) // service stays up while paused

        testScheduler.advanceTimeBy(30_000) // pause is not recorded
        c.resumeRecording()
        val second = c.state.value as AudioState.Recording
        assertFalse(second.paused)
        assertTrue(second.recordingId != first.recordingId)
        assertTrue(second.startedAt - first.startedAt >= 31_000)
        assertEquals(0L, second.elapsedMs)
        assertEquals(1, p.serviceStarts)

        testScheduler.advanceTimeBy(500)
        c.stopRecording()
        settle()
        val rows = dao.rows.value.sortedBy { it.startedAt }
        assertEquals(listOf("Rec 1", "Rec 2"), rows.map { it.title })
        assertEquals(listOf("page", "page"), rows.map { it.pageId })
        assertEquals(1, p.serviceStops)
    }

    @Test
    fun stopWhilePausedEndsSession() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        c.startRecording("doc", null)
        c.pauseRecording()
        c.stopRecording()
        settle()
        assertEquals(AudioState.Idle, c.state.value)
        assertEquals(1, p.serviceStops)
        assertEquals(1, dao.rows.value.size)
    }

    @Test
    fun resumeWithoutMicPermissionEndsSession() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        c.startRecording("doc", null)
        c.pauseRecording()
        p.mic = false
        c.resumeRecording()
        assertEquals(AudioState.Idle, c.state.value)
        assertEquals(1, p.serviceStops)
    }

    @Test
    fun secondStartWhileRecordingIsIgnored() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        assertTrue(c.startRecording("doc", null))
        assertTrue(c.startRecording("doc", null))
        assertFalse(c.startRecording("other", null))
        assertEquals(1, p.recorders.size)
        c.stopRecording()
    }

    // ------------------------------------------------------------- nobody watches

    @Test
    fun aRecordedLessonTicksOnlyWhileSomebodySeesIt() = runTest {
        val p = FakePlatform(this)
        val c = watchedController(p)
        var changes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.state.collect { changes++ } }
        assertTrue(c.startRecording("doc", null))
        settle()
        val before = changes
        advanceTimeBy(45 * 60_000)
        assertEquals("the screen was off for the whole lesson", 0, p.recorders.single().levelReads)
        assertEquals(before, changes)

        // Uncovered: the clock is right at once and the level lively.
        p.recorders.single().amplitude = 20_000
        val watch = c.watch()
        runCurrent()
        val shown = c.state.value as AudioState.Recording
        assertNear(45 * 60_000, shown.elapsedMs, 5)
        assertTrue(shown.amplitude > 0f)
        advanceTimeBy(10_000)
        assertTrue("${p.recorders.single().levelReads} levels in ten seconds", p.recorders.single().levelReads in 195..205)

        // Two bars (a second window): it goes on until the last of them is gone, closed once or twice.
        val other = c.watch()
        watch.close()
        watch.close()
        advanceTimeBy(1_000)
        val reads = p.recorders.single().levelReads
        assertTrue(reads in 215..225)
        other.close()
        advanceTimeBy(60_000)
        assertTrue(p.recorders.single().levelReads <= reads + 1)

        // What is kept does not depend on who watched.
        c.pauseRecording()
        assertNear(45 * 60_000 + 71_000, (c.state.value as AudioState.Recording).elapsedMs, 5)
        c.stopRecording()
        settle()
        assertEquals(1, dao.rows.value.size)
    }

    @Test
    fun aPausedPlaybackDoesNotTick() = runTest {
        val p = FakePlatform(this)
        val c = watchedController(p)
        c.watch()
        val rec = seedRecording()
        c.play(rec.id, 0)
        settle()
        val player = p.players.single()
        player.positionMs = 700
        advanceTimeBy(100)
        assertEquals(700L, (c.state.value as AudioState.Playing).positionMs)
        c.pause()
        settle()
        val reads = player.positionReads
        advanceTimeBy(10 * 60_000)
        assertTrue(player.positionReads <= reads + 1)
        c.resume()
        player.positionMs = 900
        advanceTimeBy(100)
        assertEquals(900L, (c.state.value as AudioState.Playing).positionMs)
    }

    @Test
    fun aPlaybackNobodySeesDoesNotTickAndIsRightAgainWhenSeen() = runTest {
        val p = FakePlatform(this)
        val c = watchedController(p)
        val rec = seedRecording()
        c.play(rec.id, 0)
        settle()
        val player = p.players.single()
        val reads = player.positionReads
        player.positionMs = 2_345
        advanceTimeBy(60_000)
        assertEquals(reads, player.positionReads)
        c.watch()
        runCurrent()
        assertEquals(2_345L, (c.state.value as AudioState.Playing).positionMs)
    }

    // ------------------------------------------------------------------- playback

    @Test
    fun playTicksPositionAndPauseResumeSeekSpeed() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val rec = seedRecording()
        c.play(rec.id, 1_000)
        testScheduler.runCurrent()
        val player = p.players.single()
        var st = c.state.value as AudioState.Playing
        assertTrue(st.playing)
        assertEquals(1_000L, st.positionMs)
        assertTrue(player.playing)
        assertTrue(p.focusHeld)

        player.positionMs = 1_500
        testScheduler.advanceTimeBy(40)
        testScheduler.runCurrent()
        assertEquals(1_500L, (c.state.value as AudioState.Playing).positionMs)

        c.pause()
        st = c.state.value as AudioState.Playing
        assertFalse(st.playing)
        assertFalse(player.playing)
        assertFalse(p.focusHeld)

        c.seekTo(99_999)
        assertEquals(4_000L, (c.state.value as AudioState.Playing).positionMs)
        c.seekTo(-5)
        assertEquals(0L, (c.state.value as AudioState.Playing).positionMs)

        c.setSpeed(5f)
        assertEquals(2f, (c.state.value as AudioState.Playing).speed)
        c.setSpeed(0.1f)
        assertEquals(0.5f, player.appliedSpeed)

        c.resume()
        assertTrue((c.state.value as AudioState.Playing).playing)
        assertTrue(player.playing)
        c.stopPlayback()
        assertEquals(AudioState.Idle, c.state.value)
        assertTrue(player.released)
        assertFalse(p.focusHeld)
    }

    @Test
    fun endOfPlaybackStaysPausedAtEndAndResumeRestarts() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val rec = seedRecording()
        c.play(rec.id)
        testScheduler.runCurrent()
        p.playerCompleted!!.invoke()
        testScheduler.runCurrent()
        val st = c.state.value as AudioState.Playing
        assertFalse(st.playing)
        assertEquals(4_000L, st.positionMs)
        assertFalse(p.focusHeld)

        c.resume()
        val again = c.state.value as AudioState.Playing
        assertTrue(again.playing)
        assertEquals(0L, again.positionMs)
        assertEquals(0L, p.players.single().positionMs)
        c.stopPlayback()
    }

    @Test
    fun speedChosenIsKeptForNextPlayback() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val rec = seedRecording()
        c.play(rec.id)
        testScheduler.runCurrent()
        c.setSpeed(1.5f)
        c.stopPlayback()
        c.play(rec.id)
        testScheduler.runCurrent()
        assertEquals(1.5f, (c.state.value as AudioState.Playing).speed)
        assertEquals(1.5f, p.players.last().appliedSpeed)
        c.stopPlayback()
    }

    @Test
    fun focusLossAndBecomingNoisyPause() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        c.play(seedRecording().id)
        testScheduler.runCurrent()
        p.focusLoss!!.invoke()
        testScheduler.runCurrent()
        assertFalse((c.state.value as AudioState.Playing).playing)

        c.resume()
        assertTrue((c.state.value as AudioState.Playing).playing)
        p.noisy!!.invoke()
        testScheduler.runCurrent()
        assertFalse((c.state.value as AudioState.Playing).playing)
        c.stopPlayback()
    }

    @Test
    fun deniedFocusOrBrokenFileLeavesIdle() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val rec = seedRecording()
        p.focusGranted = false
        c.play(rec.id)
        testScheduler.runCurrent()
        assertEquals(AudioState.Idle, c.state.value)
        assertTrue(p.players.single().released)

        p.focusGranted = true
        p.openFails = true
        c.play(rec.id)
        testScheduler.runCurrent()
        assertEquals(AudioState.Idle, c.state.value)

        c.play("does-not-exist")
        testScheduler.runCurrent()
        assertEquals(AudioState.Idle, c.state.value)
    }

    @Test
    fun playerErrorStopsPlayback() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        c.play(seedRecording().id)
        testScheduler.runCurrent()
        p.playerError!!.invoke()
        testScheduler.runCurrent()
        assertEquals(AudioState.Idle, c.state.value)
        assertTrue(p.players.single().released)
    }

    @Test
    fun playingAnotherRecordingReleasesThePreviousPlayer() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val a = seedRecording("a")
        val b = seedRecording("b")
        c.play(a.id)
        testScheduler.runCurrent()
        c.play(b.id)
        testScheduler.runCurrent()
        assertTrue(p.players[0].released)
        assertEquals("b", (c.state.value as AudioState.Playing).recording.id)
        c.stopPlayback()
    }

    // ------------------------------------------------------ record <-> play, library

    @Test
    fun startingRecordingStopsPlayback() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        c.play(seedRecording().id)
        testScheduler.runCurrent()
        assertTrue(c.startRecording("doc", null))
        assertTrue(c.state.value is AudioState.Recording)
        assertTrue(p.players.single().released)
        assertFalse(p.focusHeld)
        c.stopRecording()
    }

    @Test
    fun playingStopsAndStoresRunningRecording() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val rec = seedRecording()
        c.startRecording("doc", null)
        testScheduler.advanceTimeBy(1_000)
        c.play(rec.id)
        testScheduler.runCurrent()
        settle()
        assertTrue(c.state.value is AudioState.Playing)
        assertEquals(2, dao.rows.value.size)
        assertEquals(1, p.serviceStops)
        c.stopPlayback()
    }

    @Test
    fun deleteWhilePlayingStopsPlaybackAndRemovesRowAndFile() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val rec = seedRecording()
        c.play(rec.id)
        testScheduler.runCurrent()
        val job = launchDelete(c, rec.id)
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        job.join()
        assertEquals(AudioState.Idle, c.state.value)
        assertNull(dao.get(rec.id))
        assertFalse(files.audioFile("doc", rec.fileName).exists())
        assertTrue(p.players.single().released)
    }

    private fun TestScope.launchDelete(c: AudioCore, id: String) = launch { c.delete(id) }

    @Test
    fun renameTrimsUpdatesRowAndPlayingState() = runTest {
        val p = FakePlatform(this)
        val c = core(p)
        val rec = seedRecording()
        c.play(rec.id)
        testScheduler.runCurrent()
        c.rename(rec.id, "  Lecture 4  ")
        assertEquals("Lecture 4", dao.get(rec.id)?.title)
        assertEquals("Lecture 4", (c.state.value as AudioState.Playing).recording.title)
        c.rename(rec.id, "   ")
        assertEquals("Lecture 4", dao.get(rec.id)?.title)
        assertNotNull(dao.get(rec.id))
        c.stopPlayback()
    }

    // ------------------------------------------------------------------- helpers

    @Test
    fun amplitudeCurve() {
        assertEquals(0f, AudioMath.normalizeAmplitude(0), 0f)
        assertEquals(1f, AudioMath.normalizeAmplitude(32767), 0.001f)
        assertEquals(1f, AudioMath.normalizeAmplitude(99999), 0.001f)
        val quiet = AudioMath.normalizeAmplitude(300)
        val loud = AudioMath.normalizeAmplitude(10_000)
        assertTrue(quiet in 0.1f..0.5f)
        assertTrue(loud > quiet)
        assertEquals(0f, AudioMath.normalizeAmplitude(50), 0f)
    }

    @Test
    fun speedCycleIsOneOnePointFiveTwoHalf() {
        assertEquals(1.5f, AudioMath.nextSpeed(1f))
        assertEquals(2f, AudioMath.nextSpeed(1.5f))
        assertEquals(0.5f, AudioMath.nextSpeed(2f))
        assertEquals(1f, AudioMath.nextSpeed(0.5f))
    }

    @Test
    fun clockAndSpeedFormatting() {
        assertEquals("0:00", formatClock(-1))
        assertEquals("0:59", formatClock(59_999))
        assertEquals("1:05", formatClock(65_000))
        assertEquals("1:01:01", formatClock(3_661_000))
        assertEquals("1×", formatSpeed(1f, java.util.Locale.US))
        assertEquals("1.5×", formatSpeed(1.5f, java.util.Locale.US))
        assertEquals("0,5×", formatSpeed(0.5f, java.util.Locale.GERMANY))
    }
}

private fun assertNear(expected: Long, actual: Long, tolerance: Long) {
    assertTrue("expected $expected ± $tolerance but was $actual", kotlin.math.abs(expected - actual) <= tolerance)
}
