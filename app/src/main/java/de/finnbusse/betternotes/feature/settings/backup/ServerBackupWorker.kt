package de.finnbusse.betternotes.feature.settings.backup

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.finnbusse.betternotes.appContainer
import java.util.concurrent.TimeUnit

/**
 * Runs one server sync in the background (WorkManager keeps it going after the app left the
 * screen). Gets everything from the [de.finnbusse.betternotes.app.AppContainer]; starts no UI.
 */
class ServerBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        when (val outcome = applicationContext.appContainer.serverBackup.sync()) {
            SyncOutcome.Done, SyncOutcome.Skipped -> Result.success()
            // Held-back notebooks (unsaved ink, a damaged page) are tried again later.
            SyncOutcome.Busy, is SyncOutcome.Partial -> Result.retry()
            is SyncOutcome.Failed -> if (outcome.problem.transient) Result.retry() else Result.failure()
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("ServerBackupWorker", "sync failed: ${e.javaClass.simpleName}")
        Result.retry()
    }

    companion object {
        /** Unique work name: at most one sync is queued or running. */
        const val WORK_NAME = "server-backup"

        /**
         * Queues a sync. [wifiOnly] waits for an unmetered network; [now] ("Back up now") replaces
         * a sync that is still waiting for its network, since the user asked for it at once.
         */
        fun schedule(context: Context, wifiOnly: Boolean, now: Boolean = false) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly && !now) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build()
                val request = OneTimeWorkRequestBuilder<ServerBackupWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    WORK_NAME,
                    if (now) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                    request,
                )
            }.onFailure { Log.w("ServerBackupWorker", "could not schedule: ${it.javaClass.simpleName}") }
        }
    }
}
