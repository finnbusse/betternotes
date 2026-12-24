package de.finnbusse.betternotes.day

import android.os.Handler
import android.os.Looper
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * What `Dispatchers.Default` and `Dispatchers.IO` do in the tests of this package: everything runs
 * on real threads beside the main one, but one after the other in the order it came, and only while
 * the test waits for it ([drain]). So the same day gives the same counts every time, however busy
 * the machine is, and the test knows when nothing is under way any more.
 */
object Turns : Executor {
    private val lock = Object()
    private val waiting = ArrayDeque<Runnable>()
    private val threads = Executors.newCachedThreadPool { work -> Thread(work, "day-pool").apply { isDaemon = true } }

    /** Somebody has the turn. */
    private var busy = false

    /** What comes may start by itself. */
    private var open = false

    /** The thread that has the turn, for the message when nothing moves. */
    private var at: Thread? = null

    /** Pieces of work done since the start. */
    @Volatile
    var done = 0L
        private set

    override fun execute(work: Runnable): Unit = synchronized(lock) {
        waiting += work
        if (open && !busy) next()
    }

    /** Does everything that waits, and what comes of it. False when there was nothing. */
    fun drain(): Boolean = synchronized(lock) {
        if (waiting.isEmpty() && !busy) return false
        open = true
        if (!busy) next()
        awaitRest()
        open = false
        true
    }

    /** For [work] that blocks the thread of the test until others have done theirs. */
    fun <T> meanwhile(work: () -> T): T {
        synchronized(lock) {
            open = true
            if (!busy && waiting.isNotEmpty()) next()
        }
        try {
            return work()
        } finally {
            synchronized(lock) {
                awaitRest()
                open = false
            }
        }
    }

    /** `Thread.sleep` in the time of the main looper; the others have the turn meanwhile. */
    fun sleep(ms: Long) {
        val back = Back()
        Handler(Looper.getMainLooper()).postDelayed({ execute(back) }, ms)
        synchronized(lock) {
            if (waiting.isEmpty()) rest() else next()
            while (!back.due) lock.wait()
            at = Thread.currentThread()
        }
    }

    /** Gives the turn to a thread that slept. */
    private class Back : Runnable {
        var due = false

        override fun run() = synchronized(lock) {
            due = true
            lock.notifyAll()
        }
    }

    private fun next() {
        busy = true
        threads.execute(::work)
    }

    private fun rest() {
        busy = false
        lock.notifyAll()
    }

    private fun awaitRest() {
        var before = done
        // Kotlin's clock is the real one here, `System.nanoTime()` is not.
        var since = TimeSource.Monotonic.markNow()
        while (busy) {
            lock.wait(PATIENCE.inWholeMilliseconds)
            if (done != before) {
                before = done
                since = TimeSource.Monotonic.markNow()
            }
            check(!busy || since.elapsedNow() < PATIENCE) { "nothing moves:\n" + at?.stackTrace?.joinToString("\n") }
        }
    }

    private fun work() {
        while (true) {
            val task = synchronized(lock) {
                at = Thread.currentThread()
                waiting.removeFirstOrNull().also { if (it == null) rest() }
            } ?: return
            task.run()
            done++
            if (task is Back) return
        }
    }

    /** No piece of work takes that long, on any machine; whatever does waits for something that never comes. */
    private val PATIENCE = 60.seconds
}

/** Puts [Turns] under kotlinx.coroutines. */
@Suppress("unused", "UNUSED_PARAMETER")
@Implements(className = "kotlinx.coroutines.scheduling.SchedulerCoroutineDispatcher", isInAndroidSdk = false)
class ShadowScheduler {
    @Implementation
    fun getExecutor(): Executor = Turns

    @Implementation
    fun dispatch(context: CoroutineContext, block: Runnable) = Turns.execute(block)

    @Implementation
    fun dispatchYield(context: CoroutineContext, block: Runnable) = Turns.execute(block)

    @Implementation
    fun `dispatchWithContext$kotlinx_coroutines_core`(block: Runnable, blocking: Boolean, fair: Boolean) = Turns.execute(block)
}
