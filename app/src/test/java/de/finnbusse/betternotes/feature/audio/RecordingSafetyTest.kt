package de.finnbusse.betternotes.feature.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.RecordingDao
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.testContainer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A lesson that is being recorded when the app or the tablet goes off (`docs/DATA-SAFETY.md`).
 * The recorder writes real AAC frames as the system does; time is simulated.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class RecordingSafetyTest {
    private val app: AppContainer = testContainer()
    private val time = TestCoroutineScheduler()
    private val microphone = Microphone()
    private val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(time))
    private val dao get() = app.db.recordingDao()
    private val docId = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Bio").id }

    @After
    fun tearDown() {
        scope.cancel()
        app.scope.cancel()
        app.db.close()
    }

    /** The microphone of the tablet and the clock. Writes a frame for every 1024 samples, like the system does. */
    private inner class Microphone : AudioPlatform {
        var file: File? = null
        var synced = 0L
        var failsToStop = false
        private var since = 0L
        private var frames = 0

        fun hear() {
            val to = file ?: return
            val due = ((time.currentTime - since) * 44_100 / 1000 / 1024).toInt()
            to.appendBytes(frames(due - frames))
            frames = due
        }

        override fun createRecorder(onError: () -> Unit) = object : RecorderEngine {
            override fun start(file: File) {
                file.createNewFile()
                this@Microphone.file = file
                since = time.currentTime
                frames = 0
                synced = 0
            }

            override fun sync() {
                hear()
                synced = file!!.length()
            }

            override fun maxAmplitude() = 0
            override fun stop() {
                hear()
                if (failsToStop) throw IllegalStateException("stop failed")
            }

            override fun release() {
                file = null
            }
        }

        override fun hasMicPermission() = true
        override suspend fun openPlayer(file: File, onCompleted: () -> Unit, onError: () -> Unit) = throw IOException()
        override fun probeDurationMs(file: File) = AdtsAudio.durationMs(file)
        override fun requestFocus(onLoss: () -> Unit) = true
        override fun abandonFocus() = Unit
        override fun registerNoisy(onNoisy: () -> Unit) = Unit
        override fun unregisterNoisy() = Unit
        override fun startForegroundService() = Unit
        override fun stopForegroundService() = Unit
        override fun defaultTitle(index: Int, startedAt: Long) = "Aufnahme $index"
        override fun wallClockMs() = 1_700_000_000_000L + time.currentTime
        override fun monotonicMs() = time.currentTime
    }

    private fun core(dao: RecordingDao = this.dao) = AudioCore(app.files, dao, microphone, scope, StandardTestDispatcher(time))

    /** Lets [ms] pass; the database answers on threads of its own. */
    private fun pass(ms: Long) {
        val until = time.currentTime + ms
        while (time.currentTime < until) {
            time.advanceTimeBy(minOf(1_000, until - time.currentTime))
            time.runCurrent()
            if (time.currentTime % 60_000 < 5_000) Thread.sleep(1)
        }
        repeat(20) {
            time.runCurrent()
            Thread.sleep(2)
        }
    }

    private fun nextStart(): Int = runBlocking { LeftoverRecordings(app.db, app.files, isUnfinished = { false }, title = { index, _ -> "Aufnahme $index" }).settle() }

    private fun rows() = runBlocking { dao.getForDocument(docId) }

    // ------------------------------------------------------------------

    @Test
    fun aLessonSurvivesTheEndOfTheProcess() {
        val core = core()
        assertTrue(core.startRecording(docId, "page"))
        val startedAt = (core.state.value as AudioState.Recording).startedAt
        pass(45 * 60 * 1000)
        microphone.hear()
        scope.cancel() // killed; nobody stops anything

        assertEquals("one recording is there from its beginning", 1, rows().size)
        assertEquals(1, nextStart())
        val row = rows().single()
        assertEquals("page", row.pageId)
        assertEquals(startedAt, row.startedAt)
        assertEquals("Aufnahme 1", row.title)
        assertEquals(45 * 60 * 1000.0, row.durationMs.toDouble(), 100.0)
        val file = app.files.audioFile(docId, row.fileName)
        assertEquals(file.length(), row.sizeBytes)
        assertEquals("a second look changes nothing", 0, nextStart())
        assertEquals(listOf(row), rows())
    }

    @Test
    fun anEmptyBatteryCostsAboutASecond() {
        val core = core()
        core.startRecording(docId, null)
        for (at in listOf(3_300L, 12_950L, 61_000L)) {
            pass(at - time.currentTime)
            microphone.hear()
            val file = microphone.file!!
            // What the disk has, and what a power cut leaves behind the last thing that was forced to it.
            val left = file.readBytes().copyOf(microphone.synced.toInt()) + ByteArray(300)
            val copy = File(app.context.cacheDir, "left.aac").apply { writeBytes(left) }
            assertTrue("$at ms: ${AdtsAudio.durationMs(copy)}", AdtsAudio.durationMs(copy) >= at - 1_100)
        }
    }

    @Test
    fun aRecordingShowsUpWhenItIsComplete() = runBlocking {
        val core = core()
        core.startRecording(docId, null)
        pass(2_000)
        assertEquals(1, rows().size)
        assertEquals(emptyList<RecordingEntity>(), core.observeRecordings(docId).first())
        core.stopRecording()
        pass(100)
        val shown = core.observeRecordings(docId).first().single()
        assertEquals(2_000.0, shown.durationMs.toDouble(), 50.0)
        assertTrue(core.unfinished.value.isEmpty())
    }

    @Test
    fun aRunningRecordingIsLeftAlone() {
        val core = core()
        core.startRecording(docId, null)
        pass(2_000)
        val settled = runBlocking {
            LeftoverRecordings(app.db, app.files, isUnfinished = { it in core.unfinished.value }, title = { _, _ -> "?" }).settle()
        }
        assertEquals(0, settled)
        assertEquals(0L, rows().single().durationMs)
    }

    /** The database cannot be written (storage full). */
    private inner class FullDao(var full: Boolean = true) : RecordingDao by dao {
        override suspend fun upsert(recording: RecordingEntity) = if (full) throw IOException("no space") else dao.upsert(recording)
    }

    @Test
    fun aRecordingNobodyCanEnterIsNeverDeleted() {
        val full = FullDao()
        val core = core(full)
        core.startRecording(docId, null)
        pass(5_000)
        val file = microphone.file!!
        core.stopRecording()
        pass(1_000)
        val sound = file.readBytes()
        assertTrue(sound.isNotEmpty())
        assertTrue(rows().isEmpty())
        // There is room again.
        full.full = false
        pass(6_000)
        assertEquals(5_000.0, rows().single().durationMs.toDouble(), 50.0)
        assertArrayEquals(sound, file.readBytes())

        // And when there is none until the app ends:
        full.full = true
        core.startRecording(docId, null)
        pass(3_000)
        core.stopRecording()
        pass(60_000)
        assertEquals(1, rows().size)
        assertEquals(1, nextStart())
        val found = rows().last { it.fileName != file.name }
        assertEquals("Aufnahme 2", found.title)
        assertEquals(3_000.0, found.durationMs.toDouble(), 50.0)
        assertEquals(app.files.audioFile(docId, found.fileName).lastModified() - found.durationMs, found.startedAt)
    }

    @Test
    fun aRecorderThatFailsKeepsWhatItHad() {
        microphone.failsToStop = true
        val core = core()
        core.startRecording(docId, null)
        pass(4_000)
        core.stopRecording()
        pass(100)
        assertEquals(4_000.0, rows().single().durationMs.toDouble(), 50.0)
        assertTrue(app.files.audioFile(docId, rows().single().fileName).length() > 0)
    }

    @Test
    fun onlyARecordingWithoutASingleByteGoes() = runBlocking {
        val audio = app.files.audioDir(docId)
        fun row(name: String, durationMs: Long = 0) = RecordingEntity(name, docId, null, name, name, 5, durationMs, 0)
        File(audio, "nothing.aac").createNewFile()
        File(audio, "noise.aac").writeBytes(ByteArray(5_000) { 7 })
        File(audio, "noise-without-a-row.aac").writeBytes(ByteArray(5_000) { 7 })
        File(audio, "old.m4a").writeBytes(ByteArray(5_000) { 7 })
        File(audio, "half.aac").writeBytes(frames(100) + frames(1).copyOf(50))
        for (name in listOf("nothing.aac", "noise.aac", "old.m4a", "half.aac", "gone.aac")) dao.upsert(row(name))
        assertEquals(1, nextStart())
        assertEquals(setOf("noise.aac", "noise-without-a-row.aac", "old.m4a", "half.aac"), audio.list()!!.toSet())
        assertNull(dao.get("nothing.aac"))
        assertEquals(100 * 1024 * 1000L / 44_100, dao.get("half.aac")!!.durationMs)
        // The library check says that this one is missing.
        assertEquals(row("gone.aac"), dao.get("gone.aac"))
        assertEquals(row("noise.aac"), dao.get("noise.aac"))
        assertEquals(row("old.m4a"), dao.get("old.m4a"))
    }

    @Test
    fun aCopyOfTheNotebookMadeDuringTheLessonHasTheLessonSoFar() = runBlocking {
        val core = core()
        core.startRecording(docId, null)
        pass(10_000)
        val copy = app.library.duplicateDocument(docId, "Bio (Kopie)")!!
        pass(10_000)
        core.stopRecording()
        pass(100)
        nextStart()
        assertEquals(20_000.0, rows().single().durationMs.toDouble(), 50.0)
        assertEquals(10_000.0, dao.getForDocument(copy).single().durationMs.toDouble(), 1_100.0)
    }

    @Test
    fun aDeletedNotebookTakesItsRunningRecordingAlong() = runBlocking {
        val core = core()
        core.startRecording(docId, null)
        pass(1_000)
        app.library.trashDocuments(listOf(docId))
        app.library.deleteDocumentsPermanently(listOf(docId))
        core.stopRecording()
        pass(800_000)
        assertTrue(rows().isEmpty())
        assertFalse(app.files.peekDocDir(docId).exists())
        assertTrue(core.unfinished.value.isEmpty())
    }

    @Test
    fun aBackupMadeDuringTheLessonHasTheLessonSoFar() = runBlocking {
        val core = core()
        core.startRecording(docId, null)
        pass(10_000)
        val archive = ByteArrayOutputStream()
        BackupManager(app).exportTo(archive)
        core.stopRecording()
        pass(100)
        assertTrue(BackupManager(app).restoreFrom(ByteArrayInputStream(archive.toByteArray())) is RestoreResult.Success)
        nextStart()
        val row = rows().single()
        assertEquals(10_000.0, row.durationMs.toDouble(), 1_100.0)
        assertEquals(row.sizeBytes, app.files.audioFile(docId, row.fileName).length())
    }

    // ------------------------------------------------------------------ the format

    @Test
    fun theLengthOfARealFileIsExact() {
        val file = File(app.context.cacheDir, "tone.aac")
        val bytes = javaClass.getResourceAsStream("/audio/tone.aac")!!.readBytes()
        file.writeBytes(bytes)
        // 109 frames according to ffprobe.
        assertEquals(109 * 1024 * 1000L / 44_100, AdtsAudio.durationMs(file))
        // Cut off anywhere, everything before the cut plays.
        for (cut in listOf(0, 1, 6, 7, 200, bytes.size / 2, bytes.size - 1)) {
            file.writeBytes(bytes.copyOf(cut))
            assertEquals("cut at $cut", cut.toDouble() / bytes.size * 2_530, AdtsAudio.durationMs(file).toDouble(), 120.0)
        }
        assertEquals(0L, AdtsAudio.durationMs(File("/does/not/exist.aac")))
    }

    private companion object {
        /** [n] frames of 1024 samples at 44.1 kHz, mono, with 278 bytes each (96 kbit/s). */
        fun frames(n: Int): ByteArray {
            val length = 278
            val frame = ByteArray(length) { (it * 31).toByte() }
            val header = intArrayOf(0xFF, 0xF1, 1 shl 6 or (4 shl 2), 1 shl 6 or (length shr 11), length shr 3 and 0xFF, (length and 7 shl 5) or 0x1F, 0xFC)
            header.forEachIndexed { i, b -> frame[i] = b.toByte() }
            return ByteArray(length * n.coerceAtLeast(0)) { frame[it % length] }
        }
    }
}
