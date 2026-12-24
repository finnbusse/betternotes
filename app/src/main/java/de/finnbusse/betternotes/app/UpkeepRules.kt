package de.finnbusse.betternotes.app

import de.finnbusse.betternotes.feature.settings.backup.AutoBackupRules
import de.finnbusse.betternotes.feature.settings.backup.AutoBackupState
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.settings.backup.TabletCopyState

/** The heavy work of the app, in the order in which it is done. */
enum class UpkeepJob {
    /** Check and copy of the database, once a day of use. */
    DATABASE,

    /** The copy of the changed notebooks in the shared storage of the tablet, read back. */
    COPY,

    /** The way to the server, with the archives the copy has just made. */
    SERVER,

    /** The complete backup into a folder the user chose. */
    FOLDER,

    /** Handwriting that was never read for the search. */
    INDEX,

    /** Every file of the library is read and verified, once for the library check and for the copies. */
    CHECK,
}

/** What the system starts the work with: each waits for something else. */
enum class UpkeepWork(val id: String) {
    /** The battery is not low: what cannot wait any longer. */
    DUE("upkeep-due"),

    /** The tablet charges. */
    CHARGING("upkeep-charging"),

    /** There is a network the user allows. A tablet whose battery is low may be switched off next: then the server has to have it. */
    SERVER("server-backup"),

    /** Nothing but its time, for the same reason: a backup into the folder that is a day old. */
    FOLDER("folder-backup"),
}

/** [low]: the system calls the battery low. */
data class Power(val charging: Boolean, val low: Boolean = false)

enum class Network { NONE, METERED, UNMETERED }

/** Everything [UpkeepRules] decides by; null for what is switched off or cannot be done. */
data class UpkeepState(
    /** When the app left the screen the last time; 0 when that is not known (an earlier process). */
    val leftAt: Long = 0,
    /** Somebody looks at the app, or records a lesson. */
    val disturbed: Boolean = false,
    /** The user is looking for a backup to restore: none is made meanwhile. */
    val heldOff: Boolean = false,
    /** The database was checked and copied today. */
    val databaseDone: Boolean = true,
    val copy: Copy? = null,
    val server: Server? = null,
    val folder: Folder? = null,
    /** Pages wait for their handwriting to be read. */
    val backlog: Boolean = false,
    /** When every file was read the last time, and when the app was left first after that. */
    val checkedAt: Long? = null,
    val usedAt: Long? = null,
    /** Done or tried since the system started the work, or under way elsewhere. */
    val tried: Set<UpkeepJob> = emptySet(),
    /** What was only tried and shall be tried again now, without its pause. */
    val again: UpkeepJob? = null,
    /** "Back up now": the user waits for the server backup. */
    val asked: Boolean = false,
) {
    /** [changed]: the library is not what it was at the last success. */
    data class Copy(val state: TabletCopyState, val changed: Boolean)

    /**
     * [endedAt]: when the last backup began that came to its end. [restsUntil]: only large notebooks
     * are left to do, and they rest until then. [refusedAt]: when the server refused all that is left
     * to do, in a way that only the user can change. [failing]: the last backup ended with a problem.
     */
    data class Server(
        val endedAt: Long?,
        val changed: Boolean,
        val wifiOnly: Boolean,
        val restsUntil: Long? = null,
        val refusedAt: Long? = null,
        val failing: Boolean = false,
    )
    data class Folder(val state: AutoBackupState, val changed: Boolean)
}

/**
 * Decides what [Upkeep] does and when. Pure: the same state, power, network and time give the same
 * answer, whatever started the process.
 */
object UpkeepRules {
    /**
     * On battery there is a pause between two backups to the server: who looks at something else for a
     * moment does not cost one. After that everything is there when a tablet that was just covered
     * leaves the network with whoever carries it, but for a large notebook ([restOf]).
     */
    const val SERVER_PAUSE_MS = 5 * 60_000L

    /** No notebook rests longer. */
    const val SERVER_LATEST_MS = 60 * 60_000L
    private const val SENT_IN_A_MINUTE = 2L * 1024 * 1024

    /**
     * How long an archive of [bytes] rests on battery after it was sent: a minute for every two
     * megabytes. A notebook with recordings is sent as a whole, and not with every line.
     */
    fun restOf(bytes: Long): Long = (bytes / SENT_IN_A_MINUTE * 60_000).coerceAtMost(SERVER_LATEST_MS)

    /** On battery the server is asked again for what it refused after so long: only the user can change it, and that ends the pause. */
    const val REFUSED_PAUSE_MS = 60 * 60_000L

    /**
     * The copy on the tablet goes along with a backup to the server when its own time comes this soon:
     * the archives are made once for both. It does not do so each time, because its two versions of a
     * notebook would then be minutes apart.
     */
    private const val GOES_ALONG_MS = 15 * 60_000L

    /** On the charger every file is read again so long after the last time: whoever charges every evening has it done every evening. */
    const val CHECK_AFTER_MS = 18 * 60 * 60_000L

    /** Without a charger so long after it. The copies have read everything by then; only without them there is something left. */
    const val CHECK_LATEST_MS = 7 * 24 * 60 * 60_000L

    /**
     * What was read within this time is not read again on the charger. The copies read whatever they
     * have not seen for a day (`LibraryScan`), so after a night on the charger they read nothing but
     * what changed all through a school day.
     */
    const val CHECK_FRESH_MS = 8 * 60 * 60_000L

    /** What copies the library to another place. */
    private val COPIES = setOf(UpkeepJob.COPY, UpkeepJob.SERVER, UpkeepJob.FOLDER)

    /** What to do now; null when nothing is to be done as things are. */
    fun next(state: UpkeepState, power: Power, network: Network, now: Long): UpkeepJob? = order(state).firstOrNull { job ->
        job !in state.tried && mayRun(job, state, power, network, now) && isDue(job, state, power, network, now)
    }

    /** What the user waits for goes before everything else. */
    private fun order(state: UpkeepState) = if (state.asked) listOf(UpkeepJob.SERVER) + (UpkeepJob.entries - UpkeepJob.SERVER) else UpkeepJob.entries

    /**
     * What has to be waited for, and from when on it is worth it ([now] or later). Whatever starts
     * first does what it can; the other one finds nothing to do then.
     */
    fun waits(state: UpkeepState, charging: Boolean, now: Long): Map<UpkeepWork, Long> {
        // A backup that left notebooks behind for their rest is not over.
        val rests = state.server?.restsUntil?.let { it > now } == true
        val left = UpkeepJob.entries.filter { it !in state.tried || (it == UpkeepJob.SERVER && rests) }
        val withoutAll = listOf(UpkeepJob.SERVER, UpkeepJob.FOLDER)
        fun onBattery(job: UpkeepJob) = if (job in left) dueAt(job, state, charging = false, now) else null
        fun onCharger(job: UpkeepJob) = if (job in left) dueAt(job, state, charging = true, now) else null
        return buildMap {
            (UpkeepJob.entries - withoutAll).mapNotNull(::onBattery).minOrNull()?.let { put(UpkeepWork.DUE, it) }
            onBattery(UpkeepJob.FOLDER)?.let { put(UpkeepWork.FOLDER, it) }
            // On the charger already, the server waits for nothing but its network.
            (if (charging) UpkeepJob.entries - UpkeepJob.SERVER else UpkeepJob.entries).mapNotNull { job ->
                val without = onBattery(job)
                onCharger(job)?.takeIf { without == null || without > maxOf(it, now) }
            }.minOrNull()?.let { put(UpkeepWork.CHARGING, it) }
            (if (charging) onCharger(UpkeepJob.SERVER) else onBattery(UpkeepJob.SERVER))?.let { put(UpkeepWork.SERVER, it) }
        }.mapValues { maxOf(it.value, now) }
    }

    /** What takes the library off the tablet does so with a low battery, too. The rest stays on it anyway, and waits. */
    private fun mayRun(job: UpkeepJob, state: UpkeepState, power: Power, network: Network, now: Long): Boolean = when (job) {
        in COPIES if state.heldOff -> false
        // What the user writes meanwhile goes first in it, see Upkeep.letThePenGoFirst.
        UpkeepJob.SERVER -> network == Network.UNMETERED || (network == Network.METERED && (state.asked || state.server?.wifiOnly == false))
        // On a tablet that is never left alone for long it would otherwise never come to its end.
        UpkeepJob.FOLDER -> !state.disturbed || state.folder?.let { AutoBackupRules.isLate(it.state, now) } == true
        UpkeepJob.INDEX -> !power.low && !state.disturbed
        else -> (!power.low || power.charging) && !state.disturbed
    }

    private fun isDue(job: UpkeepJob, state: UpkeepState, power: Power, network: Network, now: Long): Boolean {
        val at = dueAt(job, state, power.charging, now) ?: return false
        if (at <= now) return true
        // The server gets the archives of the copy: when its time has come, the copy goes first. Not for one that may well refuse them.
        return job == UpkeepJob.COPY && at - now <= GOES_ALONG_MS && !TabletCopy.restsLonger(state.copy!!.state, now) && state.server?.failing == false &&
            UpkeepJob.SERVER !in state.tried && mayRun(UpkeepJob.SERVER, state, power, network, now) && isDue(UpkeepJob.SERVER, state, power, network, now)
    }

    /** From when on [job] is worth it; null when there is nothing to do, or not without the charger. */
    private fun dueAt(job: UpkeepJob, state: UpkeepState, charging: Boolean, now: Long): Long? = when (job) {
        UpkeepJob.DATABASE -> now.takeIf { !state.databaseDone }
        UpkeepJob.COPY -> state.copy?.let { TabletCopy.dueAt(it.state, now, state.leftAt, it.changed, charging) }?.let { if (state.again == job) now else it }
        UpkeepJob.SERVER -> state.server?.let { server ->
            when {
                state.asked -> now
                !server.changed -> null
                charging || state.again == job -> now
                else -> maxOf(
                    after(server.endedAt, SERVER_PAUSE_MS, now),
                    after(server.refusedAt, REFUSED_PAUSE_MS, now),
                    server.restsUntil?.takeIf { it - now <= SERVER_LATEST_MS } ?: now,
                )
            }
        }
        UpkeepJob.FOLDER -> state.folder?.let { AutoBackupRules.dueAt(it.state, now, it.changed, charging) }
        UpkeepJob.INDEX -> now.takeIf { state.backlog && charging }
        UpkeepJob.CHECK -> when {
            state.checkedAt == null || state.checkedAt > now -> if (charging) now else state.usedAt?.let { minOf(it, now) + CHECK_LATEST_MS }
            // Whoever does not use the app changes nothing.
            state.usedAt == null || state.usedAt < state.checkedAt -> null
            else -> state.checkedAt + if (charging) CHECK_AFTER_MS else CHECK_LATEST_MS
        }
    }

    /** When a [pause] that began [since] is over; [now] when it is, or the clock was put back. */
    private fun after(since: Long?, pause: Long, now: Long): Long = since?.takeIf { now - it in 0 until pause }?.let { it + pause } ?: now
}
