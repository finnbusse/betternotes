package de.finnbusse.betternotes.feature.audio

import de.finnbusse.betternotes.core.data.db.RecordingEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

sealed interface AudioState {
    data object Idle : AudioState

    data class Recording(
        val docId: String,
        val recordingId: String,
        /** Wall clock (epoch ms) of the first sample. */
        val startedAt: Long,
        val elapsedMs: Long,
        /** Current input level 0..1 for the level meter. */
        val amplitude: Float,
        val paused: Boolean = false,
    ) : AudioState

    data class Playing(
        val recording: RecordingEntity,
        val positionMs: Long,
        val playing: Boolean,
        val speed: Float = 1f,
    ) : AudioState
}

/** The notebook a recording or playback belongs to. */
internal val AudioState.docId: String?
    get() = when (this) {
        is AudioState.Recording -> docId
        is AudioState.Playing -> recording.docId
        AudioState.Idle -> null
    }

/** Only the changes that matter to who shows neither level, clock nor position. */
internal fun Flow<AudioState>.withoutTicks(): Flow<AudioState> = map { it.withoutTicks() }.distinctUntilChanged()

internal fun AudioState.withoutTicks(): AudioState = when (this) {
    is AudioState.Recording -> copy(elapsedMs = 0, amplitude = 0f)
    is AudioState.Playing -> copy(positionMs = 0)
    AudioState.Idle -> this
}

/** Something that ended a recording although the user did not stop it. */
enum class AudioError {
    /** The recorder failed (microphone taken by another app, storage full, …); captured audio is kept when possible. */
    RECORDING_FAILED,
}

/**
 * Records and plays the audio notes of documents. One recording or playback at a time for the
 * whole app. Recording continues in a foreground service while the app is in the background.
 * Main-thread only.
 */
interface AudioController {
    /**
     * What is going on. The level, the elapsed time and the position in it are only kept up to
     * date while somebody [watch]es; everything else always is.
     */
    val state: StateFlow<AudioState>

    /** Call while the level meter, the clock or the position is on screen, and close the result when it no longer is. */
    fun watch(): AutoCloseable = AutoCloseable {}

    /** Failures the user should be told about, emitted once each (hot; nothing is replayed). */
    val errors: Flow<AudioError> get() = emptyFlow()

    fun observeRecordings(docId: String): Flow<List<RecordingEntity>>

    /** Starts recording for [docId]; false when the microphone permission is missing or recording failed to start. */
    fun startRecording(docId: String, pageId: String?): Boolean
    fun pauseRecording()
    fun resumeRecording()

    /** Stops and stores the recording. */
    fun stopRecording()

    fun play(recordingId: String, positionMs: Long = 0)
    fun pause()
    fun resume()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float)
    fun stopPlayback()

    suspend fun rename(recordingId: String, title: String)
    suspend fun delete(recordingId: String)
}
