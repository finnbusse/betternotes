package de.finnbusse.betternotes.feature.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.appContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service (type microphone) that keeps a recording alive in the background. It is
 * started by the audio controller right after the recorder started (the app is in the foreground
 * and holds RECORD_AUDIO then, which Android 14+ requires), shows an ongoing notification with a
 * chronometer and a Stop action and ends itself as soon as the recording is over.
 *
 * The notification is a courtesy: when the user denied POST_NOTIFICATIONS the service still runs.
 */
class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val audio = appContainer.audio
        if (intent?.action == ACTION_STOP) {
            audio.stopRecording()
            shutDown()
            return START_NOT_STICKY
        }
        val current = audio.state.value as? AudioState.Recording
        if (current == null) {
            // Nothing to keep alive, but startForegroundService() obliges us to call startForeground.
            enterForeground(buildNotification(this, null))
            shutDown()
            return START_NOT_STICKY
        }
        if (!enterForeground(buildNotification(this, current))) {
            shutDown()
            return START_NOT_STICKY
        }
        observer?.cancel()
        observer = scope.launch {
            audio.state
                .map { (it as? AudioState.Recording)?.let { r -> Triple(r.recordingId, r.paused, r.startedAt) } }
                .distinctUntilChanged()
                .collect { key ->
                    val rec = audio.state.value as? AudioState.Recording
                    if (key == null || rec == null) {
                        shutDown()
                    } else {
                        getSystemService(NotificationManager::class.java)
                            ?.notify(NOTIFICATION_ID, buildNotification(this@RecordingService, rec))
                    }
                }
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(notification: Notification): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (android.os.Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
        )
        foreground = true
        true
    } catch (e: Exception) {
        // Not allowed to run as a microphone foreground service right now (e.g. app in background).
        false
    }

    private fun shutDown() {
        observer?.cancel()
        if (foreground) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 4711
        private const val ACTION_STOP = "de.finnbusse.betternotes.audio.STOP"

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.audio_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.audio_channel_description)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        private fun buildNotification(context: Context, rec: AudioState.Recording?): Notification {
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val stop = PendingIntent.getService(
                context,
                1,
                Intent(context, RecordingService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val paused = rec?.paused == true
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ms_mic_fill)
                .setContentTitle(context.getString(R.string.audio_notification_title))
                .setContentText(
                    context.getString(if (paused) R.string.audio_notification_paused else R.string.audio_notification_text),
                )
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(open)
                .apply {
                    if (rec != null && !paused) {
                        setUsesChronometer(true)
                        setShowWhen(true)
                        setWhen(rec.startedAt)
                    } else {
                        setShowWhen(false)
                    }
                }
                .addAction(R.drawable.ms_stop_fill, context.getString(R.string.audio_stop), stop)
                .build()
        }
    }
}
