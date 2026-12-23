package de.finnbusse.betternotes.feature.settings.backup

import android.content.Context
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.finnbusse.betternotes.appContainer
import java.util.concurrent.TimeUnit

/**
 * Brings the copy on this tablet up to date in the background, never while the app is on the
 * screen: it ends as soon as the user is back, and leaving the app queues it again.
 */
class TabletCopyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        when (applicationContext.appContainer.tabletCopy.run(mayGoOn = { !onScreen() })) {
            // Ink that was not on disk yet, or a file that could not be read just then.
            is CopyOutcome.Partial -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
            // The settings say what is the matter; the next time the app is left it is tried again.
            else -> Result.success()
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("TabletCopyWorker", "copy failed: ${e.javaClass.simpleName}")
        Result.success()
    }

    companion object {
        /** Unique work name: at most one run is queued. */
        const val WORK_NAME = "tablet-copy"
        private const val MAX_ATTEMPTS = 3

        fun onScreen(): Boolean = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

        /** Queues a run in [delayMinutes]; one that is waiting already starts its time anew. */
        fun schedule(context: Context, delayMinutes: Long) {
            runCatching {
                val request = OneTimeWorkRequestBuilder<TabletCopyWorker>()
                    .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                    .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
            }.onFailure { Log.w("TabletCopyWorker", "could not schedule: ${it.javaClass.simpleName}") }
        }
    }
}
