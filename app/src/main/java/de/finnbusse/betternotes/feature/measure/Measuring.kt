package de.finnbusse.betternotes.feature.measure

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.MeterSink
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.engine.NativeEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLongArray

/**
 * What the hidden measuring page switches on ([MeasuringSheet]). Until then there is nothing of it:
 * no listener, no thread, and nobody hears of what the app counts ([Meter]). It ends with [stop],
 * after [LIMIT_MS] or with the process. Numbers only, in memory only. Main thread.
 */
class Measuring(private val app: AppContainer) {
    private val _isOn = MutableStateFlow(false)
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    /** What is measured, or was measured the last time. */
    internal var measurement: Measurement? = null
        private set
    private var limit: Job? = null

    /** Follows the windows of the app, and ends what has gone on for too long: the timer stands still while the tablet sleeps. */
    private val windows = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            measurement?.let { if (it.lasted() >= LIMIT_MS) stop() else it.frames.watch(activity) }
        }

        override fun onActivityStopped(activity: Activity) {
            measurement?.frames?.unwatch(activity)
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /** Begins anew; [activity] is on the screen. */
    fun start(activity: Activity) {
        stop()
        val measurement = Measurement(app).also { this.measurement = it }
        measurement.start()
        measurement.frames.watch(activity)
        (app.context as Application).registerActivityLifecycleCallbacks(windows)
        Meter.sink = measurement
        limit = app.scope.launch(Dispatchers.Main) {
            delay(LIMIT_MS)
            stop()
        }
        _isOn.value = true
    }

    fun stop() {
        if (!_isOn.value) return
        Meter.sink = null
        limit?.cancel()
        (app.context as Application).unregisterActivityLifecycleCallbacks(windows)
        measurement?.stop()
        _isOn.value = false
    }

    companion object {
        const val LIMIT_MS = 2 * 60 * 60_000L
    }
}

/** What is counted from one [start] to the [stop]. Fixed arrays: counting allocates nothing. */
internal class Measurement(private val app: AppContainer) : MeterSink {
    val frames = Frames()
    val battery = Battery(app.context)
    private val counts = AtomicLongArray(Count.entries.size)
    private val busy = AtomicLongArray(Count.entries.size)

    /** Work of `Upkeep`, the last [JOBS] of it. */
    class Work(val name: String, val at: Long, val ms: Long, val bytes: Long)

    private val names = arrayOfNulls<String>(JOBS)
    private val began = LongArray(JOBS)
    private val ended = LongArray(JOBS)
    private val moved = LongArray(JOBS)
    private var jobs = 0

    private val since = SystemClock.elapsedRealtime()
    private var until = 0L
    private val atStart = Spent()
    private var atEnd: Spent? = null

    /** What only grows while the process is there. */
    private inner class Spent {
        val threads = ThreadTimes.read()
        val disk = LongArray(3).also(NativeEngine::diskCounters)
        val commits = commitsOf(app.context.getDatabasePath(AppDatabase.NAME))
    }

    fun start() = battery.start()

    fun stop() {
        until = SystemClock.elapsedRealtime()
        atEnd = Spent()
        frames.stop()
        battery.stop()
    }

    override fun add(what: Count, n: Long) {
        counts.addAndGet(what.ordinal, n)
    }

    override fun spent(what: Count, nanos: Long) {
        busy.addAndGet(what.ordinal, nanos)
    }

    override fun ink(sampledAt: Long, shownUntil: Long) = frames.ink(sampledAt, shownUntil)

    override fun job(name: String, begins: Boolean) {
        val bytes = counts[Count.ARCHIVE_BYTES.ordinal] + counts[Count.SENT_BYTES.ordinal]
        val now = System.currentTimeMillis()
        synchronized(names) {
            if (begins) {
                val at = jobs++ % JOBS
                names[at] = name
                began[at] = now
                ended[at] = 0
                moved[at] = bytes
            } else {
                // One that began before the measuring is not known.
                val at = names.indices.firstOrNull { names[it] == name && ended[it] == 0L } ?: return
                ended[at] = now
                moved[at] = bytes - moved[at]
            }
        }
    }

    /** How long it has been measured, ms. */
    fun lasted(): Long = (if (until == 0L) SystemClock.elapsedRealtime() else until) - since

    /** The numbers as they are now. */
    inner class Result {
        private val now = atEnd ?: Spent()
        operator fun get(what: Count): Long = counts[what.ordinal]
        fun busyMs(what: Count): Long = busy[what.ordinal] / 1_000_000
        fun threadMs(part: Part): Long = now.threads[part.ordinal] - atStart.threads[part.ordinal]
        val pageBytes: Long get() = now.disk[0] - atStart.disk[0]
        val forced: Long get() = now.disk[1] - atStart.disk[1]
        val commits: Long get() = now.commits - atStart.commits
        val work: List<Work> = synchronized(names) {
            (0 until minOf(jobs, JOBS)).filter { ended[it] != 0L }
                .map { Work(names[it]!!, began[it], ended[it] - began[it], moved[it]) }.sortedBy { it.at }
        }
    }

    private companion object {
        const val JOBS = 24
    }
}

/**
 * Transactions that have changed the [database] so far, from the number SQLite keeps for its readers
 * (`iChange` in the header of the WAL index); 0 while there is none.
 */
internal fun commitsOf(database: File): Long = try {
    RandomAccessFile(File(database.path + "-shm"), "r").use {
        it.seek(8)
        Integer.reverseBytes(it.readInt()).toLong() and 0xFFFFFFFFL
    }
} catch (e: IOException) {
    0
}
