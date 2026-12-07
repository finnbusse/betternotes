package de.finnbusse.betternotes.feature.audio

import de.finnbusse.betternotes.core.data.db.RecordingEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow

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
    val state: StateFlow<AudioState>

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
