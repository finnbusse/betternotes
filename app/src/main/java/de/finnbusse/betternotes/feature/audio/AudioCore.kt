package de.finnbusse.betternotes.feature.audio

import android.util.Log
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.DurableFiles
import de.finnbusse.betternotes.core.data.db.RecordingDao
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import java.io.File
import java.util.UUID
import kotlin.math.log10
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Thin wrapper around `MediaRecorder`; one instance per recorded segment. */
internal interface RecorderEngine {
    /** Starts writing AAC frames into [file] ([AdtsAudio]). Throws when the recorder cannot start. */
    fun start(file: File)

    /** Forces what was recorded so far to the disk. Blocking; any thread, also while the recorder is being stopped. */
    fun sync() = Unit

    /** Peak amplitude since the last call, 0..32767. */
    fun maxAmplitude(): Int

    /** Finalises the file. Throws when no valid audio was captured. */
    fun stop()

    fun release()
}

/** Thin wrapper around a prepared `MediaPlayer`. */
internal interface PlayerEngine {
    val durationMs: Long
    val positionMs: Long
    fun start()
    fun pause()
    fun seekTo(ms: Long)
    fun setSpeed(speed: Float)
    fun release()
}

/** Everything the audio state machine needs from the platform; faked in unit tests. */
internal interface AudioPlatform {
    fun hasMicPermission(): Boolean

    /** A fresh recorder; [onError] is invoked (any thread) when the recorder dies while recording. */
    fun createRecorder(onError: () -> Unit): RecorderEngine

    /**
     * Opens and prepares a player for [file] without blocking the caller. [onCompleted] fires at the
     * end of the audio, [onError] when playback breaks. Throws when the file cannot be played.
     */
    suspend fun openPlayer(file: File, onCompleted: () -> Unit, onError: () -> Unit): PlayerEngine

    /** Duration of a finished file in ms, 0 when unknown. Blocking; called off the main thread. */
    fun probeDurationMs(file: File): Long

    /** Requests audio focus for playback; [onLoss] when it is taken away. */
    fun requestFocus(onLoss: () -> Unit): Boolean
    fun abandonFocus()

    /** Headphones unplugged etc. */
    fun registerNoisy(onNoisy: () -> Unit)
    fun unregisterNoisy()

    fun startForegroundService()
    fun stopForegroundService()

    fun defaultTitle(index: Int, startedAt: Long): String

    /** Wall clock, epoch ms. */
    fun wallClockMs(): Long

    /** Monotonic clock in ms. */
    fun monotonicMs(): Long
}

internal object AudioMath {
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 2f

    /**
     * Maps a raw `MediaRecorder.getMaxAmplitude()` peak (0..32767) to a 0..1 meter value on a
     * perceptual (decibel) curve: -50 dBFS and below is 0, 0 dBFS is 1.
     */
    fun normalizeAmplitude(raw: Int): Float {
        if (raw <= 0) return 0f
        val db = 20f * log10(raw.coerceAtMost(32767) / 32767f)
        return ((db + 50f) / 50f).coerceIn(0f, 1f)
    }

    /** Speed cycle of the transport chip: 1x, 1.5x, 2x, 0.5x, back to 1x. */
    fun nextSpeed(current: Float): Float = when {
        current < 0.75f -> 1f
        current < 1.25f -> 1.5f
        current < 1.75f -> 2f
        else -> 0.5f
    }
}

/**
 * The record/playback state machine behind [DefaultAudioController]. Main-thread API; all platform
 * work goes through [AudioPlatform].
 *
 * Pause semantics: a recording's timeline is `[startedAt, startedAt + durationMs]` on the wall
 * clock, so audio must never silently skip time. Pausing therefore *ends* the current recording
 * (it is stored as a normal recording) and resuming starts a new recording for the same document
 * and page with a fresh `startedAt`. Ink written during the pause maps to no recording at all.
 * While paused the state is `Recording(paused = true)` and the foreground service stays alive.
 *
 * End of playback: the state stays `Playing(positionMs = duration, playing = false)` so the editor
 * keeps its replay overlay; [resume] at the end restarts from the beginning, [stopPlayback] closes.
 *
 * Recorder failures while recording end the session in `Idle`; whatever audio was captured is
 * kept. Only a file without any sound is deleted.
 *
 * A recording does not have to be stopped to be safe (`docs/DATA-SAFETY.md`): its file is complete
 * at every moment ([AdtsAudio]) and forced to the disk every second, and its row, still without a
 * duration, is written when it begins. If the process ends, [LeftoverRecordings] adds the duration
 * at the next start of the app.
 */
internal class AudioCore(
    private val files: DocumentFiles,
    private val dao: RecordingDao,
    private val platform: AudioPlatform,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** True while somebody sees the level meter or the position: nothing ticks otherwise. */
    private val watched: StateFlow<Boolean> = MutableStateFlow(true),
    /** Takes a recording out of the notebook (into the trash); without it the row and the file go for good (tests). */
    private val moveToTrash: (suspend (recordingId: String) -> Unit)? = null,
) : AudioController {

    private val _state = MutableStateFlow<AudioState>(AudioState.Idle)
    override val state: StateFlow<AudioState> = _state

    private val _errors = MutableSharedFlow<AudioError>(extraBufferCapacity = 8)
    override val errors: Flow<AudioError> = _errors

    private class Session(val docId: String, val pageId: String?)

    private class Segment(
        val id: String,
        val file: File,
        val recorder: RecorderEngine,
        val startedAt: Long,
        val startMono: Long,
    ) {
        /** Forces what is recorded to the disk, again and again. */
        var syncing: Job? = null

        // Under [storeLock]
        var entered = false
        var stored = false
    }

    private var session: Session? = null
    private var segment: Segment? = null
    private var recordTick: Job? = null
    private var serviceRunning = false

    private var player: PlayerEngine? = null
    private var playJob: Job? = null
    private var playTick: Job? = null
    private var speed = 1f

    /** Serialises "write recording row" so numbering and ordering stay consistent. */
    private val storeLock = Mutex()

    private val _unfinished = MutableStateFlow<Set<String>>(emptySet())

    /** Recordings of this process from their beginning until their row is complete. */
    val unfinished: StateFlow<Set<String>> = _unfinished

    override fun observeRecordings(docId: String): Flow<List<RecordingEntity>> =
        combine(dao.observeForDocument(docId), _unfinished) { rows, unfinished -> rows.filter { it.id !in unfinished } }.distinctUntilChanged()

    // ---------------------------------------------------------------- recording

    override fun startRecording(docId: String, pageId: String?): Boolean {
        (_state.value as? AudioState.Recording)?.let { return it.docId == docId && !it.paused }
        if (!platform.hasMicPermission()) return false
        teardownPlayback()
        session = Session(docId, pageId)
        if (!beginSegment()) {
            session = null
            return false
        }
        if (!serviceRunning) {
            serviceRunning = true
            platform.startForegroundService()
        }
        return true
    }

    private fun beginSegment(): Boolean {
        val s = session ?: return false
        val id = newId()
        val file = try {
            files.audioFile(s.docId, id + AdtsAudio.EXTENSION)
        } catch (e: Exception) {
            return false
        }
        _unfinished.update { it + id }
        val recorder = platform.createRecorder { scope.launch { onRecorderError(id) } }
        try {
            recorder.start(file)
        } catch (e: Throwable) {
            runCatching { recorder.release() }
            file.delete()
            _unfinished.update { it - id }
            return false
        }
        val seg = Segment(id, file, recorder, platform.wallClockMs(), platform.monotonicMs())
        segment = seg
        keepSafe(s, seg)
        _state.value = AudioState.Recording(s.docId, id, seg.startedAt, 0, 0f)
        recordTick?.cancel()
        recordTick = tickWhileWatched(RECORD_TICK_MS, ::updateRecording)
        return true
    }

    /** Calls [tick] every [everyMs] until it returns false; not at all while nobody watches, and at once when somebody does again. */
    private fun tickWhileWatched(everyMs: Long, tick: () -> Boolean): Job = scope.launch {
        do {
            if (watched.value) delay(everyMs) else watched.first { it }
        } while (tick())
    }

    private fun updateRecording(): Boolean {
        val s = session ?: return false
        val current = segment ?: return false
        val amp = AudioMath.normalizeAmplitude(runCatching { current.recorder.maxAmplitude() }.getOrDefault(0))
        _state.value = AudioState.Recording(
            s.docId, current.id, current.startedAt, platform.monotonicMs() - current.startMono, amp,
        )
        return true
    }

    private fun keepSafe(s: Session, seg: Segment) {
        scope.launch { enter(s, seg) }
        seg.syncing = scope.launch(io) {
            while (isActive) {
                delay(SYNC_MS)
                runCatching { seg.recorder.sync() }
            }
        }
    }

    /** Writes the row of a recording that has just begun. If that fails, [store] does it. */
    private suspend fun enter(s: Session, seg: Segment) = storeLock.withLock {
        if (seg.stored) return@withLock
        withContext(io) {
            try {
                // The name of the file is on the disk before the row that refers to it.
                seg.file.parentFile?.let(DurableFiles::syncDirectory)
                dao.upsert(newRow(s, seg))
                seg.entered = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "a recording was not entered at its beginning: ${e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun newRow(s: Session, seg: Segment) = RecordingEntity(
        id = seg.id,
        docId = s.docId,
        pageId = s.pageId,
        title = platform.defaultTitle(dao.getForDocument(s.docId).size + 1, seg.startedAt),
        fileName = seg.file.name,
        startedAt = seg.startedAt,
        durationMs = 0,
        sizeBytes = 0,
    )

    /** Stops the running segment and stores it asynchronously. */
    private fun finishSegment() {
        val seg = segment ?: return
        val s = session ?: return
        segment = null
        recordTick?.cancel()
        seg.syncing?.cancel()
        val elapsed = platform.monotonicMs() - seg.startMono
        val ok = runCatching { seg.recorder.stop() }.isSuccess
        runCatching { seg.recorder.release() }
        scope.launch {
            // The sound is safe in its file. What cannot be entered now (storage full) the next start of the app enters.
            var attempt = 0
            while (!store(s, seg, elapsed, ok) && attempt < STORE_RETRY_MS.size) delay(STORE_RETRY_MS[attempt++])
            _unfinished.update { it - seg.id }
        }
    }

    /** Completes the row of a recording that has ended. False when that has to be tried again. */
    private suspend fun store(s: Session, seg: Segment, elapsed: Long, stopped: Boolean): Boolean = storeLock.withLock {
        withContext(io) {
            try {
                val size = seg.file.length()
                // Only what is too short for a single frame and has none is certainly nothing.
                val nothing = size == 0L || (!stopped && size <= AdtsAudio.MAX_FRAME_BYTES && AdtsAudio.durationMs(seg.file) == 0L)
                val row = dao.get(seg.id)
                if (nothing) {
                    if (row != null) dao.delete(seg.id)
                    seg.file.delete()
                } else if (row != null || !seg.entered) {
                    DurableFiles.sync(seg.file)
                    val probed = platform.probeDurationMs(seg.file)
                    dao.upsert((row ?: newRow(s, seg)).copy(durationMs = if (probed > 0) probed else elapsed, sizeBytes = size))
                } // else its notebook was deleted meanwhile
                seg.stored = true
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "a recording could not be stored: ${e.javaClass.simpleName}")
                false
            }
        }
    }

    private fun endSession() {
        recordTick?.cancel()
        recordTick = null
        segment = null
        session = null
        if (_state.value is AudioState.Recording) _state.value = AudioState.Idle
        if (serviceRunning) {
            serviceRunning = false
            platform.stopForegroundService()
        }
    }

    private fun onRecorderError(segmentId: String) {
        if (segment?.id != segmentId) return
        finishSegment()
        endSession()
        _errors.tryEmit(AudioError.RECORDING_FAILED)
    }

    override fun pauseRecording() {
        if ((_state.value as? AudioState.Recording)?.paused != false || !updateRecording()) return
        val st = _state.value as? AudioState.Recording ?: return
        finishSegment()
        _state.value = st.copy(paused = true, amplitude = 0f)
    }

    override fun resumeRecording() {
        val st = _state.value as? AudioState.Recording ?: return
        if (!st.paused || session == null) return
        if (!platform.hasMicPermission() || !beginSegment()) {
            endSession()
            _errors.tryEmit(AudioError.RECORDING_FAILED)
        }
    }

    override fun stopRecording() {
        if (_state.value !is AudioState.Recording) return
        finishSegment()
        endSession()
    }

    // ----------------------------------------------------------------- playback

    override fun play(recordingId: String, positionMs: Long) {
        playJob?.cancel()
        playJob = scope.launch {
            val rec = withContext(io) { dao.get(recordingId) } ?: return@launch
            val file = files.audioFile(rec.docId, rec.fileName)
            val opened = try {
                platform.openPlayer(
                    file,
                    onCompleted = { scope.launch { onCompleted(recordingId) } },
                    onError = { scope.launch { onPlayerError(recordingId) } },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                teardownPlayback()
                return@launch
            }
            stopRecording()
            releasePlayer()
            val duration = opened.durationMs.takeIf { it > 0 } ?: rec.durationMs
            val start = positionMs.coerceIn(0, duration)
            player = opened
            if (!platform.requestFocus { scope.launch { pause() } }) {
                teardownPlayback()
                return@launch
            }
            platform.registerNoisy { scope.launch { pause() } }
            val started = runCatching {
                opened.setSpeed(speed)
                if (start > 0) opened.seekTo(start)
                opened.start()
            }
            if (started.isFailure) {
                teardownPlayback()
                return@launch
            }
            _state.value = AudioState.Playing(rec, start, playing = true, speed = speed)
            startPlayTick()
        }
    }

    private fun startPlayTick() {
        playTick?.cancel()
        playTick = tickWhileWatched(PLAY_TICK_MS, ::updatePosition)
    }

    private fun updatePosition(): Boolean {
        val p = player ?: return false
        // Paused: resume() starts the ticks again.
        val st = (_state.value as? AudioState.Playing)?.takeIf { it.playing } ?: return false
        val pos = runCatching { p.positionMs }.getOrDefault(st.positionMs)
        _state.value = st.copy(positionMs = pos.coerceIn(0, durationOf(st)))
        return true
    }

    private fun durationOf(st: AudioState.Playing): Long =
        player?.durationMs?.takeIf { it > 0 } ?: st.recording.durationMs

    override fun pause() {
        val st = _state.value as? AudioState.Playing ?: return
        val p = player ?: return
        if (!st.playing) return
        runCatching { p.pause() }
        val pos = runCatching { p.positionMs }.getOrDefault(st.positionMs)
        _state.value = st.copy(positionMs = pos.coerceIn(0, durationOf(st)), playing = false)
        platform.abandonFocus()
        platform.unregisterNoisy()
    }

    override fun resume() {
        val st = _state.value as? AudioState.Playing ?: return
        val p = player ?: return
        if (st.playing) return
        if (!platform.requestFocus { scope.launch { pause() } }) return
        platform.registerNoisy { scope.launch { pause() } }
        val atEnd = st.positionMs >= durationOf(st) - END_SLACK_MS
        val pos = if (atEnd) 0L else st.positionMs
        val started = runCatching {
            if (atEnd) p.seekTo(0)
            p.setSpeed(st.speed)
            p.start()
        }
        if (started.isFailure) {
            teardownPlayback()
            return
        }
        _state.value = st.copy(positionMs = pos, playing = true)
        startPlayTick()
    }

    override fun seekTo(positionMs: Long) {
        val st = _state.value as? AudioState.Playing ?: return
        val p = player ?: return
        val target = positionMs.coerceIn(0, durationOf(st))
        runCatching { p.seekTo(target) }
        _state.value = st.copy(positionMs = target)
    }

    override fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(AudioMath.MIN_SPEED, AudioMath.MAX_SPEED)
        this.speed = clamped
        val st = _state.value as? AudioState.Playing ?: return
        runCatching { player?.setSpeed(clamped) }
        _state.value = st.copy(speed = clamped)
    }

    override fun stopPlayback() {
        if (_state.value is AudioState.Playing || playJob?.isActive == true) teardownPlayback()
    }

    private fun onCompleted(recordingId: String) {
        val st = _state.value as? AudioState.Playing ?: return
        if (st.recording.id != recordingId) return
        playTick?.cancel()
        _state.value = st.copy(positionMs = durationOf(st), playing = false)
        platform.abandonFocus()
        platform.unregisterNoisy()
    }

    private fun onPlayerError(recordingId: String) {
        val st = _state.value as? AudioState.Playing ?: return
        if (st.recording.id == recordingId) teardownPlayback()
    }

    private fun releasePlayer() {
        playTick?.cancel()
        playTick = null
        player?.let { runCatching { it.release() } }
        player = null
    }

    /** Cancels any pending/active playback and returns to Idle (when not recording). */
    private fun teardownPlayback() {
        playJob?.cancel()
        playJob = null
        releasePlayer()
        platform.abandonFocus()
        platform.unregisterNoisy()
        if (_state.value is AudioState.Playing) _state.value = AudioState.Idle
    }

    // ------------------------------------------------------------------- library

    override suspend fun rename(recordingId: String, title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val renamed = withContext(io) {
            dao.get(recordingId)?.copy(title = clean)?.also { dao.upsert(it) }
        } ?: return
        (_state.value as? AudioState.Playing)?.let {
            if (it.recording.id == recordingId) _state.value = it.copy(recording = renamed)
        }
    }

    override suspend fun delete(recordingId: String) {
        (_state.value as? AudioState.Playing)?.let { if (it.recording.id == recordingId) stopPlayback() }
        storeLock.withLock {
            if (moveToTrash != null) return moveToTrash(recordingId)
            withContext(io) {
                val rec = dao.get(recordingId) ?: return@withContext
                dao.delete(recordingId)
                files.audioFile(rec.docId, rec.fileName).delete()
            }
        }
    }

    private companion object {
        const val TAG = "AudioCore"

        /** A power cut costs this much of a recording. */
        const val SYNC_MS = 1_000L
        val STORE_RETRY_MS = longArrayOf(1_000, 5_000, 30_000, 120_000, 600_000)
        const val RECORD_TICK_MS = 50L
        const val PLAY_TICK_MS = 33L
        const val END_SLACK_MS = 50L
    }
}
