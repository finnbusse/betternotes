package de.finnbusse.betternotes.app

import de.finnbusse.betternotes.feature.settings.backup.AutoBackup
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.UpkeepQueue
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
) : UpkeepQueue {
    var charging = false
    var low = false
    var network = Network.UNMETERED
    var onScreen = true

    /** What the app asked the system for and what the system started, in order. */
    val asked = ArrayList<UpkeepWork>()
    val started = ArrayList<UpkeepWork>()

    /** What waits for its time and its conditions. */
    val waiting = HashMap<UpkeepWork, UpkeepQueue.Request>()
    private val attempts = HashMap<UpkeepWork, Int>()
    private val followers = HashMap<UpkeepWork, UpkeepQueue.Request>()
    private var running: UpkeepWork? = null

    val upkeep = Upkeep(app, onScreen = { onScreen }, clock = now, power = { Power(charging, low) }, queue = this, copy = copy, server = server, folder = folder)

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

    /** The system starts whatever it can, until there is nothing more. */
    fun settle() {
        repeat(100) {
            val (work, request) = waiting.entries.sortedBy { it.key }.firstOrNull { mayStart(it.key, it.value) }?.toPair() ?: return
            waiting -= work
            running = work
            started += work
            val attempt = attempts[work] ?: 0
            val done = runBlocking { upkeep.carryOut(work, request.network, request.asked, attempt) }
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
}
