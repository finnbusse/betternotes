package de.finnbusse.betternotes.app

import androidx.work.WorkRequest
import de.finnbusse.betternotes.core.data.LibraryCheck
import de.finnbusse.betternotes.feature.settings.backup.AutoBackup
import de.finnbusse.betternotes.feature.settings.backup.LibraryVerifier
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.UpkeepQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking

/**
 * A tablet with its charger and its network, and a system that queues work as the WorkManager does:
 * it starts when its time has come and everything it waits for is there. Nothing happens by itself.
 */
internal abstract class SystemRig(
    protected val now: () -> Long,
    /** The process before this one: what it queued is still queued. */
    before: SystemRig?,
) : UpkeepQueue {
    var charging: Boolean = before?.charging ?: false
    var low: Boolean = before?.low ?: false
    var network: Network = before?.network ?: Network.UNMETERED

    /** What the app asked the system for and what the system started, in order. */
    val asked = ArrayList<UpkeepWork>()
    val started = ArrayList<UpkeepWork>()

    /** What waits for its time and its conditions. */
    val waiting: HashMap<UpkeepWork, UpkeepQueue.Request> = HashMap(before?.waiting.orEmpty())
    private val attempts: HashMap<UpkeepWork, Int> = HashMap(before?.attempts.orEmpty())
    private val followers = HashMap<UpkeepWork, UpkeepQueue.Request>()
    protected val running = HashMap<UpkeepWork, UpkeepQueue.Request>()

    override fun queued(work: UpkeepWork, now: Long): UpkeepQueue.Queued? {
        if (work in running) return UpkeepQueue.Queued(now, network, fixed = true)
        val next = attempts[work] != null
        return waiting[work]?.takeUnless { next && it.at - now > WorkRequest.MAX_BACKOFF_MILLIS }
            ?.let { UpkeepQueue.Queued(it.at, it.network, fixed = it.asked || it.again || next) }
    }

    override fun enqueue(work: UpkeepWork, request: UpkeepQueue.Request, now: Long) {
        asked += work
        if (request.follows && work in running) {
            followers[work] = request
        } else {
            waiting[work] = request
            attempts -= work
        }
    }

    override fun cancel(work: UpkeepWork) {
        waiting -= work
        attempts -= work
    }

    private fun mayStart(work: UpkeepWork, request: UpkeepQueue.Request) = work !in running && request.network <= network && when {
        work == UpkeepWork.CHARGING -> charging
        work == UpkeepWork.DUE -> !low
        else -> true
    }

    /** When the first of what waits for nothing but its time is due; null when there is nothing. */
    protected fun nextWorkAt(): Long? = waiting.filter { (work, request) -> mayStart(work, request) }.minOfOrNull { it.value.at }

    /** Starts the first of what may start now, if there is anything: its [work] is to be done and then [ended]. */
    protected fun begin(work: (UpkeepWork, UpkeepQueue.Request, attempt: Int) -> Unit): Boolean {
        val (next, request) = waiting.entries.sortedBy { it.key }.firstOrNull { it.value.at <= now() && mayStart(it.key, it.value) }?.toPair() ?: return false
        waiting -= next
        running[next] = request
        started += next
        work(next, request, (attempts[next] ?: 0) + if (request.again) 1 else 0)
        return true
    }

    protected fun ended(work: UpkeepWork, done: Boolean) {
        val request = running.remove(work)!!
        val attempt = attempts.remove(work) ?: 0
        followers.remove(work)?.let { waiting[work] = it }
        if (!done) {
            waiting[work] = request.copy(at = now() + 60_000L * (attempt + 1))
            attempts[work] = attempt + 1
        }
    }
}

/** One thing after the other, on a clock that [move] moves: [leave], [plugIn] and [pass] are the day of the tablet. */
internal class UpkeepRig(
    app: AppContainer,
    copy: () -> TabletCopy,
    server: () -> ServerBackup = { app.serverBackup },
    folder: () -> AutoBackup = { app.autoBackup },
    now: () -> Long,
    private val move: (Long) -> Unit,
    before: UpkeepRig? = null,
) : SystemRig(now, before) {
    var onScreen = true

    @Volatile
    private var job: Job? = null

    /** Called whenever the app asks about the power: before each job. */
    var onPower: () -> Unit = {}

    private val check: LibraryCheck by lazy { LibraryCheck(app.db, app.files, app.integrity, suspects = { verifier.suspects(it) }) }
    val verifier: LibraryVerifier = LibraryVerifier(app, clock = now, uptime = { MONTH_MS }, libraryCheck = { check })
    val upkeep = Upkeep(
        app, onScreen = { onScreen }, clock = now, power = { onPower(); Power(charging, low) }, queue = this,
        copy = copy, server = server, folder = folder, verifier = { verifier },
    )

    /** The system stops the work that runs, as it does when the charger or the network is gone. It starts it again later. */
    fun stop() {
        job?.cancel()
    }

    /** The system starts whatever it can, until there is nothing more. */
    fun settle() {
        repeat(100) {
            val any = begin { work, request, attempt ->
                val done = try {
                    runBlocking {
                        job = coroutineContext.job
                        upkeep.carryOut(work, request.network, request.asked, attempt)
                    }
                } catch (e: CancellationException) {
                    false
                }
                ended(work, done)
            }
            if (!any) return
        }
        error("work is started again and again: $started")
    }

    /** The app is closed, or the tablet covered. */
    fun leave() {
        onScreen = false
        runBlocking { upkeep.onAppLeft() }
        settle()
    }

    fun open() {
        onScreen = true
    }

    fun plugIn() {
        charging = true
        settle()
    }

    fun unplug() {
        charging = false
    }

    /** Time goes by, from one thing that waits to the next. */
    fun pass(ms: Long) {
        val end = now() + ms
        while (true) {
            val next = nextWorkAt()?.takeIf { it < end } ?: break
            move((next - now()).coerceAtLeast(1))
            settle()
        }
        move((end - now()).coerceAtLeast(0))
        settle()
    }

    private companion object {
        /** The tablet has been on for so long. */
        const val MONTH_MS = 30L * 24 * 60 * 60_000
    }
}
