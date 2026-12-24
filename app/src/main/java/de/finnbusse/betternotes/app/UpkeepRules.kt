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

    /** There is a network the user allows, and the battery is not low. */
    SERVER("server-backup"),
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
    data class Server(val lastSuccessAt: Long?, val changed: Boolean, val wifiOnly: Boolean)
    data class Folder(val state: AutoBackupState, val changed: Boolean)
}

/**
 * Decides what [Upkeep] does and when. Pure: the same state, power, network and time give the same
 * answer, whatever started the process.
 */
object UpkeepRules {
    /** On battery, so long after the last backup to the server the next one is made. */
    const val SERVER_PAUSE_MS = 60 * 60_000L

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
        val left = UpkeepJob.entries - state.tried
        fun onBattery(job: UpkeepJob) = if (job in left) dueAt(job, state, charging = false, now) else null
        fun onCharger(job: UpkeepJob) = if (job in left) dueAt(job, state, charging = true, now) else null
        return buildMap {
            (UpkeepJob.entries - UpkeepJob.SERVER).mapNotNull(::onBattery).minOrNull()?.let { put(UpkeepWork.DUE, it) }
            // On the charger already, the server waits for nothing but its network.
            (if (charging) UpkeepJob.entries - UpkeepJob.SERVER else UpkeepJob.entries).mapNotNull { job ->
                val without = onBattery(job)
                onCharger(job)?.takeIf { without == null || without > maxOf(it, now) }
            }.minOrNull()?.let { put(UpkeepWork.CHARGING, it) }
            (if (charging) onCharger(UpkeepJob.SERVER) else onBattery(UpkeepJob.SERVER))?.let { put(UpkeepWork.SERVER, it) }
        }.mapValues { maxOf(it.value, now) }
    }

    private fun mayRun(job: UpkeepJob, state: UpkeepState, power: Power, network: Network, now: Long): Boolean {
        if (job == UpkeepJob.SERVER && state.asked) return network != Network.NONE
        if (power.low && (!power.charging || job == UpkeepJob.INDEX)) return false
        return when (job) {
            // What the user writes meanwhile goes first in it, see Upkeep.letThePenGoFirst.
            UpkeepJob.SERVER -> network == Network.UNMETERED || (network == Network.METERED && state.server?.wifiOnly == false)
            // On a tablet that is never left alone for long it would otherwise never come to its end.
            UpkeepJob.FOLDER -> !state.disturbed || state.folder?.let { AutoBackupRules.isLate(it.state, now) } == true
            else -> !state.disturbed
        }
    }

    private fun isDue(job: UpkeepJob, state: UpkeepState, power: Power, network: Network, now: Long): Boolean {
        val at = dueAt(job, state, power.charging, now) ?: return false
        if (at <= now) return true
        // The server gets the archives of the copy: when its time has come, the copy goes first.
        return job == UpkeepJob.COPY && !TabletCopy.restsLonger(state.copy!!.state, now) &&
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
                else -> server.lastSuccessAt?.takeIf { now - it in 0 until SERVER_PAUSE_MS }?.let { it + SERVER_PAUSE_MS } ?: now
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
}
