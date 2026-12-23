package de.finnbusse.betternotes.feature.settings.backup

import android.content.Context
import android.os.BatteryManager
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.feature.audio.AudioState
import java.util.concurrent.TimeUnit

/**
 * Brings the copy on this tablet up to date in the background, never while the app is on the
 * screen or records a lesson: it ends as soon as the user is back, and leaving the app queues it
 * again. A thin shell: everything it does is one call of [TabletCopy.run].
 */
class TabletCopyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val app = applicationContext.appContainer
        val sparing = !isCharging(applicationContext)
        val outcome = app.tabletCopy.run(mayGoOn = { !onScreen() && app.audio.state.value !is AudioState.Recording }, sparing = sparing)
        // What is left of the weekly check can wait for the charger.
        if (sparing && app.tabletCopy.checksWaiting()) scheduleCheck(applicationContext)
        when (outcome) {
            // Ink that was not on disk yet, or a file that could not be read just then.
            is CopyOutcome.Partial -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
            // The settings say what is the matter; the next time the app is left it is tried again.
            else -> Result.success()
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "copy failed: ${e.javaClass.simpleName}")
        Result.success()
    }

    companion object {
        private const val TAG = "TabletCopyWorker"

        /** Unique work name: at most one run is queued. */
        const val WORK_NAME = "tablet-copy"

        /** The same run once more, on the charger. */
        const val CHECK_WORK_NAME = "tablet-copy-check"
        private const val MAX_ATTEMPTS = 3

        fun onScreen(): Boolean = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

        fun isCharging(context: Context): Boolean = context.getSystemService(BatteryManager::class.java)?.isCharging == true

        /** Queues a run in [delayMinutes]; one that is waiting already starts its time anew. */
        fun schedule(context: Context, delayMinutes: Long) = enqueue(context, WORK_NAME, ExistingWorkPolicy.REPLACE) {
            setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build())
            setInitialDelay(delayMinutes, TimeUnit.MINUTES)
        }

        private fun scheduleCheck(context: Context) = enqueue(context, CHECK_WORK_NAME, ExistingWorkPolicy.KEEP) {
            setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresCharging(true).build())
        }

        private fun enqueue(context: Context, name: String, policy: ExistingWorkPolicy, configure: OneTimeWorkRequest.Builder.() -> Unit) {
            runCatching {
                val request = OneTimeWorkRequestBuilder<TabletCopyWorker>().apply(configure).build()
                WorkManager.getInstance(context).enqueueUniqueWork(name, policy, request)
            }.onFailure { Log.w(TAG, "could not schedule: ${it.javaClass.simpleName}") }
        }
    }
}
