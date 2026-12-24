package de.finnbusse.betternotes.day

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.feature.audio.AudioCore
import de.finnbusse.betternotes.feature.audio.AudioPlatform
import de.finnbusse.betternotes.feature.audio.DefaultAudioController
import de.finnbusse.betternotes.feature.audio.PlayerEngine
import de.finnbusse.betternotes.feature.audio.RecorderEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import kotlin.random.Random

/** Stands in a room in which somebody speaks. What it records is silent. */
internal class Microphone : AudioPlatform {
    fun controller(app: AppContainer): DefaultAudioController {
        val watched = MutableStateFlow(false)
        val core = AudioCore(
            app.files, app.db.recordingDao(), this, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), Dispatchers.IO,
            watched = watched, moveToTrash = { app.trash.deleteRecording(it) },
        )
        return DefaultAudioController(core, watched)
    }

    private var recorded = 0L
    private val voice = Random(3)

    private inner class Recorder : RecorderEngine {
        private var since = 0L

        override fun start(file: File) {
            file.writeBytes(ByteArray(64) { 1 })
            since = System.currentTimeMillis()
        }

        override fun maxAmplitude() = voice.nextInt(500, 20_000)

        override fun stop() {
            recorded = System.currentTimeMillis() - since
        }

        override fun release() = Unit
    }

    private class Player(override val durationMs: Long) : PlayerEngine {
        private var from = 0L
        private var since: Long? = null
        override val positionMs: Long get() = (from + (since?.let { System.currentTimeMillis() - it } ?: 0)).coerceAtMost(durationMs)

        override fun start() {
            since = System.currentTimeMillis()
        }

        override fun pause() {
            from = positionMs
            since = null
        }

        override fun seekTo(ms: Long) {
            from = ms
            if (since != null) start()
        }

        override fun setSpeed(speed: Float) = Unit
        override fun release() = Unit
    }

    override fun hasMicPermission() = true
    override fun createRecorder(onError: () -> Unit): RecorderEngine = Recorder()
    override suspend fun openPlayer(file: File, onCompleted: () -> Unit, onError: () -> Unit): PlayerEngine = Player(recorded)
    override fun probeDurationMs(file: File) = recorded
    override fun requestFocus(onLoss: () -> Unit) = true
    override fun abandonFocus() = Unit
    override fun registerNoisy(onNoisy: () -> Unit) = Unit
    override fun unregisterNoisy() = Unit
    override fun startForegroundService() = Unit
    override fun stopForegroundService() = Unit
    override fun defaultTitle(index: Int, startedAt: Long) = "Aufnahme $index"
    override fun wallClockMs() = System.currentTimeMillis()
    override fun monotonicMs() = System.currentTimeMillis()
}
