package de.finnbusse.betternotes.feature.audio

import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Placeholder until the audio implementation lands. */
class DefaultAudioController(private val app: AppContainer) : AudioController {
    override val state: StateFlow<AudioState> = MutableStateFlow(AudioState.Idle)
    override fun observeRecordings(docId: String): Flow<List<RecordingEntity>> = app.db.recordingDao().observeForDocument(docId)
    override fun startRecording(docId: String, pageId: String?): Boolean = false
    override fun pauseRecording() = Unit
    override fun resumeRecording() = Unit
    override fun stopRecording() = Unit
    override fun play(recordingId: String, positionMs: Long) = Unit
    override fun pause() = Unit
    override fun resume() = Unit
    override fun seekTo(positionMs: Long) = Unit
    override fun setSpeed(speed: Float) = Unit
    override fun stopPlayback() = Unit
    override suspend fun rename(recordingId: String, title: String) = Unit
    override suspend fun delete(recordingId: String) = Unit
}

/** Foreground service (type microphone) that keeps a recording alive in the background. */
class RecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}

/**
 * Floating audio pill for the editor: recording indicator with timer and level meter while
 * recording, transport controls (play/pause, scrubber, speed) during playback. Renders nothing
 * while idle. Requests the microphone permission itself when needed.
 */
@Composable
fun AudioBar(docId: String, modifier: Modifier = Modifier) = Unit

/** Bottom sheet listing the recordings of [docId]: start a new one, play, rename, delete, share. */
@Composable
fun RecordingsSheet(docId: String, currentPageId: String?, onDismiss: () -> Unit) = Unit
