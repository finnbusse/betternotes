package de.finnbusse.betternotes.feature.audio

import de.finnbusse.betternotes.core.data.DocumentFiles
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Thin wrapper around `MediaRecorder`; one instance per recorded segment. */
internal interface RecorderEngine {
    /** Starts writing AAC/M4A into [file]. Throws when the recorder cannot start. */
    fun start(file: File)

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
 * kept when the file can still be finalised, otherwise the partial file is deleted.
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
    )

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

    override fun observeRecordings(docId: String): Flow<List<RecordingEntity>> = dao.observeForDocument(docId)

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
            files.audioFile(s.docId, "$id.m4a")
        } catch (e: Exception) {
            return false
        }
        val recorder = platform.createRecorder { scope.launch { onRecorderError(id) } }
        try {
            recorder.start(file)
        } catch (e: Throwable) {
            runCatching { recorder.release() }
            file.delete()
            return false
        }
        val seg = Segment(id, file, recorder, platform.wallClockMs(), platform.monotonicMs())
        segment = seg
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

    /** Stops the running segment and stores it asynchronously. */
    private fun finishSegment() {
        val seg = segment ?: return
        val s = session ?: return
        segment = null
        recordTick?.cancel()
        val elapsed = platform.monotonicMs() - seg.startMono
        val ok = runCatching { seg.recorder.stop() }.isSuccess
        runCatching { seg.recorder.release() }
        scope.launch { store(s, seg, elapsed, ok) }
    }

    private suspend fun store(s: Session, seg: Segment, elapsed: Long, finalised: Boolean) {
        storeLock.withLock {
            withContext(io) {
                try {
                    if (!finalised || !seg.file.exists() || seg.file.length() == 0L) {
                        seg.file.delete()
                        return@withContext
                    }
                    val probed = platform.probeDurationMs(seg.file)
                    val duration = if (probed > 0) probed else elapsed
                    val index = dao.getForDocument(s.docId).size + 1
                    dao.upsert(
                        RecordingEntity(
                            id = seg.id,
                            docId = s.docId,
                            pageId = s.pageId,
                            title = platform.defaultTitle(index, seg.startedAt),
                            fileName = seg.file.name,
                            startedAt = seg.startedAt,
                            durationMs = duration,
                            sizeBytes = seg.file.length(),
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    seg.file.delete()
                }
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
            withContext(io) {
                val rec = dao.get(recordingId) ?: return@withContext
                dao.delete(recordingId)
                files.audioFile(rec.docId, rec.fileName).delete()
            }
        }
    }

    private companion object {
        const val RECORD_TICK_MS = 50L
        const val PLAY_TICK_MS = 33L
        const val END_SLACK_MS = 50L
    }
}
