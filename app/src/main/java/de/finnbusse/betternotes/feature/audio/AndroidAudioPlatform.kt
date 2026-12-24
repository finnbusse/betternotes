package de.finnbusse.betternotes.feature.audio

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import de.finnbusse.betternotes.R
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * `MediaRecorder`: AAC, mono, 44.1 kHz, 96 kbit/s, frame by frame ([AdtsAudio]). An MPEG-4 file
 * (.m4a, versions up to 1.1) gets its index when it is stopped and cannot be played without.
 */
internal class AndroidRecorder(context: Context, private val onError: () -> Unit) : RecorderEngine {
    private val recorder: MediaRecorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()

    /** The file the system writes into, held open to force it to the disk. */
    @Volatile private var output: RandomAccessFile? = null

    override fun start(file: File) {
        val output = RandomAccessFile(file, "rw").also { output = it }
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        recorder.setAudioChannels(1)
        recorder.setAudioSamplingRate(44_100)
        recorder.setAudioEncodingBitRate(96_000)
        recorder.setOutputFile(output.fd)
        recorder.setOnErrorListener { _, _, _ -> onError() }
        recorder.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
            ) {
                onError()
            }
        }
        recorder.prepare()
        recorder.start()
        recorder.maxAmplitude // reset the peak counter
    }

    override fun sync() {
        output?.fd?.sync()
    }

    override fun maxAmplitude(): Int = recorder.maxAmplitude

    override fun stop() = recorder.stop()

    override fun release() = try {
        recorder.release()
    } finally {
        output?.close()
    }
}

/** `MediaPlayer` with speed handled around the "setting a speed starts playback" quirk. */
internal class AndroidPlayer(private val player: MediaPlayer, framesOnly: Boolean) : PlayerEngine {
    /** In a file of frames the system can only go to a frame that exists; the end of the last one is an error. */
    private val lastPosition = if (framesOnly) (durationMs - END_MARGIN_MS).coerceAtLeast(0) else Long.MAX_VALUE
    private var speed = 1f
    private var started = false

    override val durationMs: Long get() = player.duration.toLong().coerceAtLeast(0)
    override val positionMs: Long get() = player.currentPosition.toLong()

    override fun start() {
        player.start()
        started = true
        applySpeed()
    }

    override fun pause() {
        player.pause()
    }

    override fun seekTo(ms: Long) {
        val to = ms.coerceAtMost(lastPosition)
        if (Build.VERSION.SDK_INT >= 26) player.seekTo(to, MediaPlayer.SEEK_CLOSEST) else player.seekTo(to.toInt())
    }

    override fun setSpeed(speed: Float) {
        this.speed = speed
        // Changing playback params on a paused player resumes it on several Android versions.
        if (started && player.isPlaying) applySpeed()
    }

    private fun applySpeed() {
        player.playbackParams = PlaybackParams().setSpeed(speed)
    }

    override fun release() = player.release()

    private companion object {
        /** A little more than one frame (23 ms). */
        const val END_MARGIN_MS = 50L
    }
}

internal class AndroidAudioPlatform(
    private val context: Context,
    private val io: CoroutineDispatcher,
) : AudioPlatform {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var noisyReceiver: BroadcastReceiver? = null

    override fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun createRecorder(onError: () -> Unit): RecorderEngine = AndroidRecorder(context, onError)

    override suspend fun openPlayer(file: File, onCompleted: () -> Unit, onError: () -> Unit): PlayerEngine {
        // Prepare off the main thread and never abandon a prepared player when cancelled meanwhile.
        val player = withContext(io + NonCancellable) {
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(file.absolutePath)
                mp.prepare()
                mp
            } catch (e: Throwable) {
                mp.release()
                throw e
            }
        }
        try {
            currentCoroutineContext().ensureActive()
        } catch (e: CancellationException) {
            player.release()
            throw e
        }
        player.setOnCompletionListener { onCompleted() }
        player.setOnErrorListener { _, _, _ ->
            onError()
            true
        }
        return AndroidPlayer(player, framesOnly = AdtsAudio.isAdts(file))
    }

    override fun probeDurationMs(file: File): Long {
        if (AdtsAudio.isAdts(file)) return AdtsAudio.durationMs(file)
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    override fun requestFocus(onLoss: () -> Unit): Boolean {
        abandonFocus()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLoss()
            }
            .build()
        focusRequest = request
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    override fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    override fun registerNoisy(onNoisy: () -> Unit) {
        unregisterNoisy()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = onNoisy()
        }
        noisyReceiver = receiver
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun unregisterNoisy() {
        noisyReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        noisyReceiver = null
    }

    override fun startForegroundService() {
        // Recording works without the service (the app is in the foreground); a refusal is not fatal.
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java))
        }
    }

    override fun stopForegroundService() {
        runCatching { context.stopService(Intent(context, RecordingService::class.java)) }
    }

    override fun defaultTitle(index: Int, startedAt: Long): String = recordingTitle(context, index, startedAt)

    override fun wallClockMs(): Long = System.currentTimeMillis()

    override fun monotonicMs(): Long = SystemClock.elapsedRealtime()
}

internal fun recordingTitle(context: Context, index: Int, startedAt: Long): String {
    val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(startedAt))
    return context.getString(R.string.audio_default_title, index, time)
}
