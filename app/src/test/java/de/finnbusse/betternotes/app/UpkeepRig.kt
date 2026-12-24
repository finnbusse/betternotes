package de.finnbusse.betternotes.app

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
 * A tablet with its charger, its network, a clock, and a system that starts queued work as the
 * WorkManager does: when its time has come and everything it waits for is there. Nothing happens by
 * itself: [leave], [plugIn] and [pass] are the day of the tablet.
 */
internal class UpkeepRig(
    app: AppContainer,
    copy: () -> TabletCopy,
    server: () -> ServerBackup = { app.serverBackup },
    folder: () -> AutoBackup = { app.autoBackup },
    private val now: () -> Long,
    private val move: (Long) -> Unit,
    /** The process before this one: what it queued is still queued. */
    before: UpkeepRig? = null,
) : UpkeepQueue {
    var charging: Boolean = before?.charging ?: false
    var low: Boolean = before?.low ?: false
    var network: Network = before?.network ?: Network.UNMETERED
    var onScreen = true

    /** What the app asked the system for and what the system started, in order. */
    val asked = ArrayList<UpkeepWork>()
    val started = ArrayList<UpkeepWork>()

    /** What waits for its time and its conditions. */
    val waiting: HashMap<UpkeepWork, UpkeepQueue.Request> = HashMap(before?.waiting.orEmpty())
    private val attempts: HashMap<UpkeepWork, Int> = HashMap(before?.attempts.orEmpty())
    private val followers = HashMap<UpkeepWork, UpkeepQueue.Request>()
    private var running: UpkeepWork? = null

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

    override fun queued(work: UpkeepWork): UpkeepQueue.Queued? {
        if (work == running) return UpkeepQueue.Queued(now(), network, fixed = true)
        return waiting[work]?.let { UpkeepQueue.Queued(it.at, it.network, fixed = it.asked || attempts[work] != null) }
    }

    override fun enqueue(work: UpkeepWork, request: UpkeepQueue.Request, now: Long) {
        asked += work
        if (request.follows && work == running) {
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

    private fun mayStart(work: UpkeepWork, request: UpkeepQueue.Request) = request.at <= now() && request.network <= network && when {
        request.asked -> true
        work == UpkeepWork.CHARGING -> charging
        else -> !low
    }

    /** The system stops the work that runs, as it does when the charger or the network is gone. It starts it again later. */
    fun stop() {
        job?.cancel()
    }

    /** The system starts whatever it can, until there is nothing more. */
    fun settle() {
        repeat(100) {
            val (work, request) = waiting.entries.sortedBy { it.key }.firstOrNull { mayStart(it.key, it.value) }?.toPair() ?: return
            waiting -= work
            running = work
            started += work
            val attempt = attempts[work] ?: 0
            val done = try {
                runBlocking {
                    job = coroutineContext.job
                    upkeep.carryOut(work, request.network, request.asked, attempt)
                }
            } catch (e: CancellationException) {
                false
            }
            running = null
            attempts -= work
            followers.remove(work)?.let { waiting[work] = it }
            if (!done) {
                waiting[work] = request.copy(at = now() + 60_000L * (attempt + 1))
                attempts[work] = attempt + 1
            }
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
            val next = waiting.filter { (work, request) -> mayStart(work, request.copy(at = 0)) }.minOfOrNull { it.value.at }?.takeIf { it < end } ?: break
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
