package de.finnbusse.betternotes.feature.settings.backup

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.finnbusse.betternotes.appContainer

/**
 * The backup into a folder, after the app was left ([de.finnbusse.betternotes.app.Upkeep]): as work
 * of the system it goes on where the app itself would be frozen. It is due once a day at most, so
 * it waits for nothing but its turn.
 */
class UpkeepWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.appContainer
        try {
            // First, unless it is done for today: it is short, and what everything can be told from.
            app.librarySafety.upkeep()
            app.autoBackup.runIfDue(mayGoOn = app.upkeep::undisturbed)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "upkeep failed: ${e.javaClass.simpleName}")
        }
        // The settings say what is the matter; the next time the app is left it is tried again.
        return Result.success()
    }

    companion object {
        private const val TAG = "UpkeepWorker"

        /** Unique work name: at most one run is queued. */
        const val WORK_NAME = "folder-backup"

        fun schedule(context: Context) {
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<UpkeepWorker>().build())
            }.onFailure { Log.w(TAG, "could not schedule: ${it.javaClass.simpleName}") }
        }
    }
}
