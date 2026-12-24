package de.finnbusse.betternotes.feature.settings.backup

import kotlinx.serialization.Serializable
import java.io.InputStream

/** Why the copy on this tablet does not hold everything, in words the settings can explain. */
enum class CopyProblem {
    /** Android 8 and 9: the user has not allowed the app to use the shared storage. */
    NOT_ALLOWED,

    /** The shared storage is not there or does not let the app write. */
    UNAVAILABLE,

    /** Not enough free storage for everything; what is there stays. */
    SPACE,

    /** Reading or writing failed; tried again. */
    FAILED,
}

/** How a run of the copy ended. */
sealed interface CopyOutcome {
    /** The folder holds the library as it is. */
    data object Done : CopyOutcome

    /** Switched off, running already, or there is nothing to copy (an empty library never replaces a copy). */
    data object Skipped : CopyOutcome

    /** The user came back, or a restore got in between; the next run goes on from here. */
    data object Interrupted : CopyOutcome

    /** Some notebooks could not be copied this time ([TabletCopyStatus.waiting]). */
    data class Partial(val waiting: Int) : CopyOutcome
    data class Failed(val problem: CopyProblem) : CopyOutcome
}

/**
 * A time for "30 days" and "once a week" that no wrong date of the tablet can hurry: it goes on
 * with the tablet's clock, but by [MAX_STEP_MS] at most from one look to the next, and never
 * back. Whoever sets the date a year ahead makes it two days older. A tablet that lies in a
 * drawer for weeks keeps everything longer, which is the right side to be wrong on.
 */
@Serializable
data class UsageClock(val time: Long = 0, val seen: Long = 0) {
    fun at(now: Long): UsageClock = if (seen == 0L) UsageClock(now, now) else UsageClock(time + (now - seen).coerceIn(0, MAX_STEP_MS), now)

    companion object {
        const val MAX_STEP_MS = 2L * 24 * 60 * 60 * 1000
    }
}

/** What this app knows about an archive it wrote into the folder. */
@Serializable
data class ArchiveNote(
    val size: Long,
    val sha256: String,
    /** [UsageClock] time of the last complete comparison with [sha256]. */
    val verifiedAt: Long,
    /** That comparison failed. The archive stays until it was made again, or its time is over. */
    val damaged: Boolean = false,
    /** An index in the folder names it. One that is not is left from an interrupted run. */
    val indexed: Boolean = false,
)

/**
 * An archive that need not be made again: [open] reads it, and what comes out has to be [size] bytes
 * with the checksum [sha256]. Whoever finds something else says so ([onDamaged]).
 */
internal class ReadyArchive(val size: Long, val sha256: String, val open: () -> InputStream, val onDamaged: () -> Unit)

/**
 * Bookkeeping of the copy on this tablet (`no_backup/tablet_copy.json`): never copied to another
 * device, gone after "clear storage". Losing it costs a new folder with a new copy, nothing else.
 */
@Serializable
data class TabletCopyState(
    /** Null: the user did not touch the switch; on, where that needs no permission. */
    val enabled: Boolean? = null,
    val deviceId: String = "",
    /** The folder of this installation below `Documents/BetterNotes`; null until the first copy. */
    val folder: String? = null,
    val clock: UsageClock = UsageClock(),
    /** When the folder last held everything, by the tablet's clock (shown to the user). */
    val lastSuccessAt: Long? = null,
    val problem: CopyProblem? = null,
    /** When it began, by the tablet's clock; until there is a complete copy again. */
    val problemSince: Long? = null,
    /** The problem the user was told about in the library, until there is a complete copy again. */
    val toldProblem: CopyProblem? = null,
    /** What the last run wrote, and when one last wrote anything and came to its end, whether everything had room or not. */
    val lastBytes: Long = 0,
    val wroteAt: Long? = null,
    /**
     * Runs in a row that ended before the copy was complete although nothing was wrong: the user
     * came back, or the system stopped the app. [cutSince] is when the first of them began (time of
     * [clock]: a tablet that lies in a drawer is not a copy that fails), [cutAt] when the last did.
     * Noted when a run begins, and taken back when it comes to its end.
     */
    val cutRuns: Int = 0,
    val cutSince: Long? = null,
    val cutAt: Long? = null,
    /** About how much of what the last of them wrote is written again: see `TabletCopy.Run.writing`. */
    val cutBytes: Long = 0,
    /** The user was told that nothing gets finished, until there is a complete copy again. */
    val toldCut: Boolean = false,
    /** Archives are due for their weekly check that the last run did not get to. */
    val checksWaiting: Boolean = false,
    /** [AutoBackup.fingerprint] at the last complete copy: nothing changed while it matches. */
    val libraryFingerprint: String? = null,
    /** An index of this installation is in [folder]. */
    val indexWritten: Boolean = false,
    /** By archive name. */
    val notes: Map<String, ArchiveNote> = emptyMap(),
    /** Counts how often a restore replaced the library; a run notices one in between. */
    val libraryGeneration: Int = 0,
    /** A restore replaced the library since the last index was written. */
    val libraryReplaced: Boolean = false,
    /** Notebooks of the library, and how many of them are in the folder as they are now. */
    val notebooks: Int = 0,
    val copied: Int = 0,
    val bytes: Long = 0,
    /** Every current archive has been read back and was right, the last time within about a week of use. */
    val verified: Boolean = false,
    /** Notebooks that vanished here in large number: they stay in the copy until the user answers. */
    val missing: Set<String> = emptySet(),
    val missingConfirmed: Set<String> = emptySet(),
    /** Notebooks that came back after the database had lost them ([TabletCopy.onNotebooksRebuilt]) and were not copied since. */
    val rebuilt: Set<String> = emptySet(),
    /** Titles of notebooks that are not copied as they are now. */
    val waiting: List<String> = emptyList(),
    /** Titles of notebooks with pages that cannot be read here; their good archives stay. */
    val damaged: List<String> = emptyList(),
)

/** What the settings show about the copy on this tablet. */
data class TabletCopyStatus(
    val enabled: Boolean = true,
    /** False on Android 8 and 9 until the user allows the app to use the shared storage. */
    val allowed: Boolean = true,
    val running: Boolean = false,
    val lastSuccessAt: Long? = null,
    val problem: CopyProblem? = null,
    val notebooks: Int = 0,
    val copied: Int = 0,
    val bytes: Long = 0,
    val verified: Boolean = false,
    val missing: Int = 0,
    val waiting: List<String> = emptyList(),
    val damaged: List<String> = emptyList(),
)
