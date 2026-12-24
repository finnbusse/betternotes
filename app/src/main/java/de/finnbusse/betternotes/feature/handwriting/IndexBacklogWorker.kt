package de.finnbusse.betternotes.feature.handwriting

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.finnbusse.betternotes.appContainer
import java.util.concurrent.TimeUnit

/**
 * Works off a large number of pages that were never recognised (an imported library, a new
 * language) while the tablet charges and the app is not in front. Queued by the [ContentIndexer]
 * only when the app leaves the screen with such a backlog, and gone when it is done or somebody
 * opens the app.
 */
class IndexBacklogWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = applicationContext.appContainer
        container.awaitLibrary()
        container.indexer.start()
        return if (container.indexer.workOff(PORTION_MS)) Result.success() else Result.retry()
    }

    companion object {
        /** Unique work name: at most one is queued or running. */
        const val WORK_NAME = "index-backlog"

        /** The system stops a job after ten minutes. */
        private const val PORTION_MS = 8 * 60_000L

        fun schedule(context: Context) {
            runCatching {
                // Not "device idle": a tablet that is used every evening on its charger never is.
                val request = OneTimeWorkRequestBuilder<IndexBacklogWorker>()
                    .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
            }.onFailure { Log.w(LOG_TAG, "could not schedule the backlog: ${it.javaClass.simpleName}") }
        }
    }
}
