package de.finnbusse.betternotes.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.data.safety.SafetyFile
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.settings.backup.AutoBackup
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupRules
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.CopyOutcome
import de.finnbusse.betternotes.feature.settings.backup.LibraryVerifier
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import de.finnbusse.betternotes.feature.settings.backup.SystemQueue
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.UpkeepQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import kotlin.math.abs

/**
 * The one owner of everything heavy the app does by itself (`docs/DATA-SAFETY.md`, "One thing after
 * the other"). The parts bring the work, each as one bounded function; this carries it out, and
 * [UpkeepRules] decides what and when.
 *
 * - **At once**, in [onAppLeft]: what is only in memory goes to disk, then the descriptions. After
 *   that nothing can be lost any more. Short work follows directly: the widgets, which the user may
 *   be looking at now, the copy of the database, once a day of use, the age of the replaced
 *   libraries, and a second look at the widgets.
 * - **Heavy work waits for the system** ([UpkeepQueue]) to say that the tablet charges, that there is
 *   a network, or that something cannot wait any longer; [carryOut] then does one [UpkeepJob] after
 *   the other. Each can be stopped at any moment and goes on from there the next time.
 * - **It takes turns** ([inTurn]): the copy of the database, the copy on the tablet, the backup into a
 *   folder, the making of archives for a server, the reading of handwriting from earlier and the check
 *   of the library never run at the same time, whoever started them. Only the way to the server is
 *   outside of it, because it can take long.
 * - **The user comes first** ([undisturbed]): all of it but the backup to a server stops when the app
 *   is on the screen again, and is queued again when it is left. Whatever does go on lets the pen go
 *   first ([letThePenGoFirst]).
 */
class Upkeep internal constructor(
    private val app: AppContainer,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val onScreen: () -> Boolean = { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val power: () -> Power = { powerOf(app.context) },
    private val queue: UpkeepQueue = SystemQueue(app.context),
    private val copy: () -> TabletCopy = { app.tabletCopy },
    private val server: () -> ServerBackup = { app.serverBackup },
    private val folder: () -> AutoBackup = { app.autoBackup },
    private val verifier: () -> LibraryVerifier = { app.libraryVerifier },
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    /** What has to be known in the next process. */
    @Serializable
    internal data class Memory(
        /** See [UpkeepState.checkedAt] and [UpkeepState.usedAt]. */
        val checkedAt: Long? = null,
        val usedAt: Long? = null,
        /** The indexer left pages for the charger. */
        val backlog: Boolean = false,
    )

    /** Taken before `AppContainer.restoreLock`, never the other way round. */
    private val turn = Mutex()
    private val memoryFile: File get() = File(app.context.noBackupFilesDir, "upkeep.json")
    private var watching = false

    @Volatile
    private var leftAt = 0L

    /** Jobs that are being done right now: work that waited for something else may start meanwhile. */
    private val underWay = HashSet<UpkeepJob>()

    /** Waits until no other heavy work runs and does [work]. Not to be called from within [work], nor with the restore lock. */
    suspend fun <T> inTurn(work: suspend () -> T): T = turn.withLock { work() }

    /** Nobody opens the library before that. */
    private fun isOpen() = app.libraryState.value == LibraryState.READY

    /** True while nobody looks at the app and no lesson is being recorded. */
    fun undisturbed(): Boolean = !onScreen() && app.audio.state.value !is AudioState.Recording

    /**
     * Whoever compresses, hashes or verifies calls this before every piece of it, on a thread that may
     * wait: it returns at once unless somebody writes, and otherwise when the pen has rested for
     * [PEN_RESTS_MS]. [going] is asked all the while and may throw to give up.
     *
     * With [locked] the caller holds the restore lock. It is free during such a pause, for the
     * descriptions of what is being written. True when there was one: then the caller has to look
     * whether the library is still the same.
     */
    fun letThePenGoFirst(locked: Boolean = false, going: () -> Unit = {}): Boolean {
        going()
        if (app.presence.writesFor(PEN_RESTS_MS) == 0L) return false
        if (locked) app.restoreLock.unlock()
        try {
            while (true) {
                val left = app.presence.writesFor(PEN_RESTS_MS)
                if (left == 0L) return true
                sleep(minOf(left, PEN_ASKED_MS))
                going()
            }
        } finally {
            if (locked) runBlocking { app.restoreLock.lock() }
        }
    }

    /** Starts watching the app going to the background (idempotent; call from the main thread). */
    fun watch() {
        if (watching) return
        watching = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    app.scope.launch(io) { step("telling about a copy that stopped") { copy().onAppForeground() } }
                }

                override fun onStop(owner: LifecycleOwner) {
                    app.scope.launch(io) { onAppLeft() }
                }
            },
        )
    }

    /** Everything the app does because it was left, one step after the other. Never throws. */
    suspend fun onAppLeft() {
        leftAt = clock()
        step("saving") { app.pageStore.flushAll() }
        step("describing the library") { app.librarySafety.describe() }
        // Queued before anything that takes a while: the process may be stopped any moment. While
        // the user picks a backup to restore, none is started; the picker is another app.
        if (!folder().isHeldOff) {
            step("queueing") {
                noteUse()
                arrange(state())
            }
            step("making room") { copy().giveWay() }
        }
        if (onScreen()) return
        step("the widgets") { app.widgets.onAppLeft() }
        step("copying the database") { app.librarySafety.upkeep() }
        step("replaced libraries") { BackupManager(app, io).ageReplaced() }
        step("the widgets once more") { app.widgets.lookAgain() }
    }

    /** The indexer has more to read than it can do beside the user: the rest is done on the charger. */
    fun onBacklog() {
        app.scope.launch(io) {
            step("queueing the backlog") {
                remember { it.copy(backlog = true) }
                arrange(state())
            }
        }
    }

    /** "Back up now": the server backup starts with any network, whatever else is going on. */
    fun backUpNow() = queue.enqueue(UpkeepWork.SERVER, UpkeepQueue.Request(at = clock(), network = Network.METERED, asked = true), clock())

    // --------------------------------------------------------------------- work

    /**
     * The system started [work]: does one job after the other until there is nothing left to do now,
     * and queues what waits for something else. [network] is what the system promised, [asked] and
     * [attempt] belong to the [work]. False when it is to be started again soon.
     */
    internal suspend fun carryOut(work: UpkeepWork, network: Network = Network.NONE, asked: Boolean = false, attempt: Int = 0): Boolean = withContext(io) {
        // The work may be what started this process: nothing opens the library before it is whole again.
        if (!BackupManager(app, io).recoverInterruptedRestore() || !isOpen()) return@withContext work != UpkeepWork.SERVER
        val end = SystemClock.elapsedRealtime() + WINDOW_MS
        val tried = HashSet<UpkeepJob>()
        var again = false
        while (true) {
            val now = clock()
            // What the system started the work with counts: it may see that otherwise than the app.
            val power = power().let {
                when (work) {
                    UpkeepWork.CHARGING -> it.copy(charging = true)
                    UpkeepWork.DUE -> it.copy(low = false)
                    UpkeepWork.SERVER, UpkeepWork.FOLDER -> it
                }
            }
            val state = state().copy(
                tried = tried + synchronized(underWay) { underWay.toSet() },
                asked = asked && UpkeepJob.SERVER !in tried,
                again = if (attempt == 0) null else if (work == UpkeepWork.SERVER) UpkeepJob.SERVER else UpkeepJob.COPY,
            )
            val job = UpkeepRules.next(state, power, network, now)
            if (job == null) {
                // When the user is back, leaving the app queues the rest. A lesson that is recorded
                // with the display off has nobody who leaves.
                if (!onScreen()) arrange(state, ending = work, again)
                break
            }
            // The system stops a work after ten minutes: what needs more time gets it in the next one.
            val left = end - SystemClock.elapsedRealtime()
            if (left <= 0) return@withContext false
            tried += job
            if (!synchronized(underWay) { underWay.add(job) }) continue
            Meter.sink?.job(job.name, begins = true)
            // The system stops this work when the network is gone. The copy on the tablet needs none.
            val guest = job == UpkeepJob.COPY && work == UpkeepWork.SERVER
            try {
                val done = carryOut(job, power, state.asked, left, attempt, guest)
                if (!done && guest) tryCopyAgain() else if (!done) again = true
            } catch (e: CancellationException) {
                if (guest && !onScreen()) withContext(NonCancellable) { arrange(state()) }
                throw e
            } finally {
                synchronized(underWay) { underWay.remove(job) }
                Meter.sink?.job(job.name, begins = false)
            }
        }
        !again
    }

    /** A copy that lacks something and was the guest of other work goes on in its own, which waits for no network. */
    private fun tryCopyAgain() {
        val now = clock()
        if (queue.queued(UpkeepWork.DUE, now)?.fixed == true) return
        queue.enqueue(UpkeepWork.DUE, UpkeepQueue.Request(at = now + SOON_MS, room = true, again = true), now)
    }

    /** False when it is worth trying again soon. */
    private suspend fun carryOut(job: UpkeepJob, power: Power, asked: Boolean, forMs: Long, attempt: Int, guest: Boolean): Boolean = try {
        when (job) {
            UpkeepJob.DATABASE -> {
                app.librarySafety.upkeep()
                true
            }
            // Ink that was not on disk yet, or a file that could not be read just then.
            UpkeepJob.COPY -> copy().run(mayGoOn = ::undisturbed, sparing = !power.charging, guest) !is CopyOutcome.Partial || attempt >= COPY_ATTEMPTS
            UpkeepJob.SERVER -> when (val outcome = server().sync(sparing = !power.charging && !asked)) {
                SyncOutcome.Done, SyncOutcome.Resting, SyncOutcome.Skipped -> true
                SyncOutcome.Busy, is SyncOutcome.Partial -> false
                is SyncOutcome.Failed -> !outcome.problem.transient
            }
            UpkeepJob.FOLDER -> {
                folder().runIfDue(clock(), if (power.charging) AutoBackupRules.EARLY_MS else AutoBackupRules.INTERVAL_MS, ::undisturbed)
                true
            }
            UpkeepJob.INDEX -> {
                app.awaitLibrary()
                app.indexer.start()
                inTurn { app.indexer.workOff(forMs) }.also { done -> if (done) remember { it.copy(backlog = false) } }
            }
            UpkeepJob.CHECK -> {
                val at = clock()
                val olderThan = if (power.charging) UpkeepRules.CHECK_FRESH_MS else UpkeepRules.CHECK_LATEST_MS
                if (inTurn { verifier().verifyAll(olderThan, ::undisturbed) }) remember { it.copy(checkedAt = at) }
                true
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$job failed: ${e.javaClass.simpleName}")
        // The settings say what is the matter; the next time the app is left it is tried again.
        job != UpkeepJob.SERVER
    }

    // ------------------------------------------------------------------- queueing

    internal suspend fun state(): UpkeepState = withContext(io) {
        val memory = memory()
        val library = if (isOpen()) runCatching { folder().fingerprint() }.getOrNull() else null
        UpkeepState(
            leftAt = leftAt,
            disturbed = !undisturbed(),
            heldOff = folder().isHeldOff,
            databaseDone = app.librarySafety.isDoneForToday,
            copy = copy().need(library),
            server = server().need(library),
            folder = folder().need(library),
            backlog = memory.backlog,
            checkedAt = memory.checkedAt,
            usedAt = memory.usedAt,
        )
    }

    /**
     * Queues what [state] has to wait for, unless that is queued already. [ending] is the work that
     * comes to its end with this; the system starts it anew by itself when that is to be [again].
     */
    private fun arrange(state: UpkeepState, ending: UpkeepWork? = null, again: Boolean = false) {
        val now = clock()
        val charging = power().charging
        val waits = UpkeepRules.waits(state, charging, now)
        // What was just tried without success waits for the next time the app is left, or for what is queued.
        val all = UpkeepRules.waits(state.copy(tried = emptySet()), charging, now)
        for (work in UpkeepWork.entries) {
            val at = waits[work]
            if (work == ending) {
                // Never at once: whatever it could not do now it cannot do in a moment either.
                if (at != null && !again) queue.enqueue(work, request(work, state, if (at > now) at else now + AGAIN_MS).copy(follows = true), now)
                continue
            }
            // While the user looks for a backup, what is queued already stays; the next time the app is left there is more.
            if (state.heldOff) continue
            val queued = queue.queued(work, now)
            when {
                queued == null -> if (at != null) queue.enqueue(work, request(work, state, at), now)
                queued.fixed -> Unit
                work !in all -> queue.cancel(work)
                at != null && !(queued.network == request(work, state, at).network && listOf(at, all.getValue(work)).any { abs(it - maxOf(queued.at, now)) <= SAME_MS }) ->
                    queue.enqueue(work, request(work, state, at), now)
            }
        }
    }

    private fun request(work: UpkeepWork, state: UpkeepState, at: Long) = UpkeepQueue.Request(
        at = at,
        network = when {
            work != UpkeepWork.SERVER -> Network.NONE
            state.server?.wifiOnly == false -> Network.METERED
            else -> Network.UNMETERED
        },
        // The backup into a folder may go to another storage; all the rest needs room on this one.
        room = work == UpkeepWork.DUE || (work == UpkeepWork.CHARGING && state.folder == null),
    )

    // --------------------------------------------------------------------- memory

    private fun noteUse() {
        val now = clock()
        val known = memory()
        // What a clock says that was ahead of this one tells nothing, and would for as long as it was.
        val checkedAt = known.checkedAt?.takeIf { it <= now }
        val usedAt = known.usedAt?.takeIf { it <= now }
        // Once after every check, not each time the app is left.
        if (usedAt == null || checkedAt != known.checkedAt || (checkedAt != null && usedAt < checkedAt)) remember { it.copy(checkedAt = checkedAt, usedAt = now) }
    }

    @Synchronized
    private fun memory(): Memory = SafetyFile.read(memoryFile, Memory.serializer()) ?: Memory()

    @Synchronized
    private fun remember(change: (Memory) -> Memory) {
        val before = memory()
        val next = change(before)
        if (next == before) return
        try {
            SafetyFile.write(memoryFile, Memory.serializer(), next)
        } catch (e: IOException) {
            Log.w(TAG, "nothing could be written down: ${e.javaClass.simpleName}")
        }
    }

    /** One step that fails must not keep the next one from its turn. */
    private suspend fun step(name: String, work: suspend () -> Unit) {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$name failed: ${e.javaClass.simpleName}")
        }
    }

    internal companion object {
        private const val TAG = "Upkeep"

        /** So long the pen has rested before anything is compressed, hashed or verified beside it. */
        const val PEN_RESTS_MS = 2_000L
        private const val PEN_ASKED_MS = 250L

        /** In the last minutes of its ten a work starts nothing new. */
        private const val WINDOW_MS = 8 * 60_000L
        private const val AGAIN_MS = 15 * 60_000L

        /** After so long a first attempt is followed by the next, as with the system's own. */
        private const val SOON_MS = 60_000L
        private const val SAME_MS = 60_000L
        private const val COPY_ATTEMPTS = 3

        private fun powerOf(context: Context): Power {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            return Power(
                charging = context.getSystemService(BatteryManager::class.java)?.isCharging == true,
                low = level >= 0 && scale > 0 && level * 100 / scale <= LOW_PERCENT,
            )
        }

        private const val LOW_PERCENT = 15
    }
}
