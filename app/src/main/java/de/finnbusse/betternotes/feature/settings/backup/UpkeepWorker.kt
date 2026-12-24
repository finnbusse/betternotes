package de.finnbusse.betternotes.feature.settings.backup

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import de.finnbusse.betternotes.app.Network
import de.finnbusse.betternotes.app.UpkeepWork
import de.finnbusse.betternotes.appContainer
import java.util.concurrent.TimeUnit

/** What the system is asked to start [de.finnbusse.betternotes.app.Upkeep] with, and when. */
internal interface UpkeepQueue {
    data class Request(
        /** Not before this time. */
        val at: Long,
        val network: Network = Network.NONE,
        /** Only while the storage is not low. */
        val room: Boolean = false,
        /** The user wants it now: it waits for nothing but the network. */
        val asked: Boolean = false,
        /** The first attempt was made as a part of other work and failed: this is the next one. */
        val again: Boolean = false,
        /** After the work of the same name that asks for this has come to its end. */
        val follows: Boolean = false,
    )

    /** [fixed]: it runs, waits for its next attempt, or the user asked for it. Nothing takes its place. */
    data class Queued(val at: Long, val network: Network, val fixed: Boolean)

    /**
     * What is queued as [work]; null when nothing is, or nothing of use: work of an earlier version
     * that has not begun, or a next attempt that waits for a time no attempt waits for. For that one
     * the clock was put back, and the system would wait until it is where it was.
     */
    fun queued(work: UpkeepWork, now: Long): Queued?

    /** Queues [work] in place of what is queued as it. */
    fun enqueue(work: UpkeepWork, request: Request, now: Long)
    fun cancel(work: UpkeepWork)
}

/**
 * The work of the app as work of the system, which goes on where the app itself would be frozen. A
 * thin shell: what is done, and in which order, is up to [de.finnbusse.betternotes.app.Upkeep].
 */
open class UpkeepWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    /** What is not in the input, for work that an earlier version queued (`EarlierWorkers.kt`). */
    protected open val work: UpkeepWork get() = UpkeepWork.FOLDER
    protected open val network: Network get() = Network.NONE

    override suspend fun doWork(): Result {
        val work = UpkeepWork.entries.firstOrNull { it.id == inputData.getString(WORK) } ?: work
        val network = Network.entries.firstOrNull { it.name == inputData.getString(NETWORK) } ?: network
        val attempt = runAttemptCount + if (AGAIN in tags) 1 else 0
        val done = applicationContext.appContainer.upkeep.carryOut(work, network, asked = ASKED in tags, attempt)
        return if (done) Result.success() else Result.retry()
    }

    internal companion object {
        const val WORK = "work"
        const val NETWORK = "network"

        /** Marks what the user asked for. */
        const val ASKED = "asked"

        /** See [UpkeepQueue.Request.again]. */
        const val AGAIN = "again"
    }
}

/** [UpkeepQueue] with the WorkManager of the system. */
internal class SystemQueue(private val context: Context) : UpkeepQueue {
    override fun queued(work: UpkeepWork, now: Long): UpkeepQueue.Queued? = runCatching {
        val info = WorkManager.getInstance(context).getWorkInfosForUniqueWork(work.id).get().lastOrNull { !it.state.isFinished } ?: return null
        val lost = info.runAttemptCount > 0 && info.nextScheduleTimeMillis - now > WorkRequest.MAX_BACKOFF_MILLIS
        if (info.state != WorkInfo.State.RUNNING && (lost || UpkeepWorker::class.java.name !in info.tags)) return null
        UpkeepQueue.Queued(
            at = info.nextScheduleTimeMillis,
            network = when (info.constraints.requiredNetworkType) {
                NetworkType.NOT_REQUIRED -> Network.NONE
                NetworkType.UNMETERED -> Network.UNMETERED
                else -> Network.METERED
            },
            fixed = info.state != WorkInfo.State.ENQUEUED || info.runAttemptCount > 0 || UpkeepWorker.ASKED in info.tags || UpkeepWorker.AGAIN in info.tags,
        )
    }.getOrNull()

    override fun enqueue(work: UpkeepWork, request: UpkeepQueue.Request, now: Long) = attempt {
        val constraints = Constraints.Builder()
            .setRequiresCharging(work == UpkeepWork.CHARGING)
            // Not "device idle": a tablet that is used every evening on its charger never is.
            .setRequiresBatteryNotLow(work == UpkeepWork.DUE)
            .setRequiresStorageNotLow(request.room)
            .setRequiredNetworkType(
                when (request.network) {
                    Network.NONE -> NetworkType.NOT_REQUIRED
                    Network.METERED -> NetworkType.CONNECTED
                    Network.UNMETERED -> NetworkType.UNMETERED
                },
            )
            .build()
        val next = OneTimeWorkRequestBuilder<UpkeepWorker>()
            .setInputData(workDataOf(UpkeepWorker.WORK to work.id, UpkeepWorker.NETWORK to request.network.name))
            .setConstraints(constraints)
            .setInitialDelay((request.at - now).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(if (work == UpkeepWork.SERVER) BackoffPolicy.EXPONENTIAL else BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
            .apply { if (request.asked) addTag(UpkeepWorker.ASKED) }
            .apply { if (request.again) addTag(UpkeepWorker.AGAIN) }
            .build()
        enqueueUniqueWork(work.id, if (request.follows) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, next)
    }

    override fun cancel(work: UpkeepWork) = attempt { cancelUniqueWork(work.id) }

    private fun attempt(what: WorkManager.() -> Unit) {
        runCatching { WorkManager.getInstance(context).what() }.onFailure { Log.w("UpkeepWorker", "could not queue: ${it.javaClass.simpleName}") }
    }
}
