package de.finnbusse.betternotes.day

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.compose.runtime.CompositionLocal
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.NativePdf
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.runners.model.FrameworkMethod
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.internal.bytecode.InstrumentationConfiguration
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.locks.LockSupport

/**
 * Runs the tests of this package: the app has its clock from Robolectric, as Android has it, and
 * its background threads from [Turns]. A sandbox of its own, as both are decided when classes are loaded.
 */
class VirtualTimeRunner(type: Class<*>) : RobolectricTestRunner(type) {
    override fun getExtraShadows(method: FrameworkMethod): Array<Class<*>> = super.getExtraShadows(method) + ShadowScheduler::class.java

    /** The native methods stay what they are: instrumented ones do nothing. */
    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration =
        InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method))
            .addInstrumentedPackage("de.finnbusse.betternotes.")
            .doNotInstrumentClass(NativeEngine::class.java.name)
            .doNotInstrumentClass(NativePdf::class.java.name)
            .build()
}

/** What goes on around the app: the system that starts work and draws, and threads that do not take [Turns]. */
interface World {
    /**
     * Threads of their own have done what they were asked for. What they bring may still wait: a window
     * that is to be laid out lets ordinary messages through only after its next frame.
     */
    val isAtRest: Boolean

    /** When the system does something next by itself; null while it waits for nothing. */
    val nextAt: Long?

    /** Does what the system has to do now. */
    fun moment()
}

/**
 * Time for the tests that [VirtualTimeRunner] runs. There is one clock, that of the main looper, and it stands
 * still until [advance] moves it: `System.currentTimeMillis()` and `nanoTime()` in the app,
 * `SystemClock`, handlers, frames, `delay` on every dispatcher, the clock of the library. While the clock stands, everything
 * that is due is done to its end, real files and real threads included. Nothing sleeps.
 */
object VirtualDay {
    var world: World? = null

    /** Moments at which anything of the app ran while the clock was moved. */
    var wakeUps = 0L
        private set

    init {
        // Read once, when the first coroutine waits: `delay` on the pool goes by the main looper as well.
        withProperty("kotlinx.coroutines.main.delay", "true") {
            val delay = Class.forName("kotlinx.coroutines.DefaultExecutorKt").getDeclaredField("DefaultDelay").apply { isAccessible = true }.get(null)
            check(delay !is Thread && "Executor" !in delay.javaClass.simpleName) { "somebody waited before: $delay" }
        }
        // `java.time` is not Android's and goes by the clock of the machine: "5 min ago" in the library does, too.
        val default = CompositionLocal::class.java.getDeclaredField("defaultValueHolder").apply { isAccessible = true }.get(LocalLibraryClock)!!
        default.javaClass.getDeclaredField("current\$delegate").apply { isAccessible = true }.set(default, lazyOf(clock(ZoneId.systemDefault())))
        // Room asks for threads of its own unless it is told otherwise.
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(work: Runnable) = Turns.execute(work)
            override fun postToMainThread(work: Runnable) {
                Handler(Looper.getMainLooper()).post(work)
            }
            override fun isMainThread(): Boolean = Looper.getMainLooper().isCurrentThread
        })
        // A library belongs to the first class loader that loads it, and this is not the only sandbox.
        val library = File(System.getProperty("bn.engine.lib")!!)
        val own = File.createTempFile("engine", ".so").apply { deleteOnExit() }
        library.copyTo(own, overwrite = true)
        withProperty("bn.engine.lib", own.path) { NativeEngine.ensureLoaded() }
    }

    private fun withProperty(name: String, value: String, work: () -> Unit) {
        val before = System.getProperty(name)
        System.setProperty(name, value)
        try {
            work()
        } finally {
            if (before == null) System.clearProperty(name) else System.setProperty(name, before)
        }
    }

    val now: Long get() = SystemClock.uptimeMillis()

    private fun clock(zone: ZoneId): Clock = object : Clock() {
        override fun getZone() = zone
        override fun withZone(zone: ZoneId) = clock(zone)
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }

    /** The clock jumps to [time] without anything happening in between. */
    fun startAt(time: Long) {
        SystemClock.setCurrentTimeMillis(time)
    }

    /** Does everything that is due now. */
    fun settle() {
        val looper = shadowOf(Looper.getMainLooper())
        var waited = 0
        while (true) {
            // Asked first: what a thread leaves for the main one before it rests is seen below.
            val atRest = world?.isAtRest != false
            var more = false
            if (!looper.isIdle) {
                looper.idle()
                more = true
            }
            if (Turns.drain()) more = true
            if (more) waited = 0
            if (more) continue
            if (atRest) return
            check(waited++ < PATIENCE) { "does not come to an end:\n" + threads() }
            LockSupport.parkNanos(100_000)
        }
    }

    private fun moment() {
        settle()
        world?.let {
            it.moment()
            settle()
        }
    }

    /** Lets [ms] pass, from one moment at which something is due to the next. */
    fun advance(ms: Long) {
        val until = now + ms
        val looper = shadowOf(Looper.getMainLooper())
        moment()
        while (true) {
            val due = nextOfTheApp()
            val next = minOf(due, world?.nextAt ?: Long.MAX_VALUE)
            if (next > until) break
            if (next > now) looper.idleFor(Duration.ofMillis(next - now)) else looper.idle()
            if (next == due) wakeUps++
            moment()
        }
        if (now < until) looper.idleFor(Duration.ofMillis(until - now))
    }

    /** When a message is due, or the frame that somebody has asked for: the looper does not know of it before it begins. */
    private fun nextOfTheApp(): Long {
        val message = shadowOf(Looper.getMainLooper()).nextScheduledTaskTime.toMillis()
        val frame = ShadowChoreographer.getNextVsyncTimeNanos() / 1_000_000
        return minOf(if (message > 0) message else Long.MAX_VALUE, if (frame > 0) maxOf(frame, now + 1) else Long.MAX_VALUE)
    }

    private fun threads() = Thread.getAllStackTraces().filterKeys { it.name.startsWith("bn-") }.entries
        .joinToString("\n\n") { (thread, at) -> "${thread.name} ${thread.state}\n" + at.joinToString("\n") }

    /** So often a thread is waited for, a tenth of a millisecond at least each time. */
    private const val PATIENCE = 60_000

    /** Lets [work] come to its end, in the time it takes. */
    fun <T> doing(work: suspend () -> T): T {
        val done = CoroutineScope(Dispatchers.Default).async { work() }
        settle()
        while (!done.isCompleted) advance(1)
        return runBlocking { done.await() }
    }
}
