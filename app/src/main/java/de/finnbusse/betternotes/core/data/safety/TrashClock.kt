package de.finnbusse.betternotes.core.data.safety

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/**
 * Tells how long a document has really been in the trash. The date of a tablet can be wrong for a
 * while or jump by years (an empty battery, a wrong setting), and must never be the reason that
 * notes are deleted (`docs/DATA-SAFETY.md`, "Trash").
 *
 * The clock counts the time the tablet was switched on, which nobody can set
 * ([SystemClock.elapsedRealtime]); for the unknown time around a restart it adds what the date
 * says, [RESTART_MS] at most and never less than nothing. So it can be late, but hardly early. For
 * every document in the trash it remembers where it stood when it first saw it there.
 *
 * Automatic emptying takes both: [RETENTION_MS] on this clock and on the calendar, with a date of
 * the deletion that is not in the future. What the clock does not know starts anew, so after an
 * update of the app, a restore or a lost file everything stays another 30 days.
 */
class TrashClock(
    private val file: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val wall: () -> Long = System::currentTimeMillis,
    private val sinceBoot: () -> Long = SystemClock::elapsedRealtime,
    /** Number of the current start of the system. */
    private val boot: () -> Int,
) {
    constructor(context: Context) : this(
        File(context.noBackupFilesDir, FILE_NAME),
        boot = { runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(0) },
    )

    @Serializable
    internal data class State(
        /** Milliseconds this clock has counted. */
        val counted: Long = 0,
        val boot: Int = 0,
        val sinceBoot: Long = 0,
        val wall: Long = 0,
        val trash: Map<String, Entry> = emptyMap(),
    )

    @Serializable
    internal data class Entry(
        /** `DocumentEntity.trashedAt` of this stay in the trash. */
        val trashedAt: Long,
        /** Where the clock stood when the document was first seen there. */
        val from: Long,
    )

    private val lock = Mutex()

    /**
     * Looks at the documents that are in the [trash] now and returns for each how many full days it
     * has been there for certain. Call it whenever the trash changes and when it is to be emptied.
     */
    suspend fun days(trash: List<DocumentEntity>): Map<String, Int> = withContext(io) {
        lock.withLock {
            val before = SafetyFile.read(file, State.serializer()) ?: State()
            val state = tick(before)
            val entries = trash.mapNotNull { document -> document.trashedAt?.let { document.id to it } }.associate { (id, trashedAt) ->
                id to (before.trash[id]?.takeIf { it.trashedAt == trashedAt && it.from <= state.counted } ?: Entry(trashedAt, state.counted))
            }
            val next = state.copy(trash = entries)
            // Otherwise once an hour is often enough: what is not written yet only makes the clock late.
            if (next.trash != before.trash || next.boot != before.boot || next.counted - before.counted !in 0 until WRITE_MS) {
                try {
                    if (next.trash.isNotEmpty() || file.exists()) SafetyFile.write(file, State.serializer(), next)
                } catch (e: IOException) {
                    Log.w(TAG, "the trash clock could not be saved: ${e.javaClass.simpleName}")
                }
            }
            val today = wall()
            entries.mapValues { (_, entry) ->
                val calendar = today - entry.trashedAt
                (minOf(state.counted - entry.from, calendar).coerceAtLeast(0) / DAY_MS).toInt()
            }
        }
    }

    private fun tick(before: State): State {
        val boot = boot()
        val running = sinceBoot()
        val date = wall()
        val passed = when {
            before.wall == 0L -> 0
            // Within one start of the system nobody can set the counter. Where starts are not numbered (0),
            // one is recognised by the time it began.
            boot == before.boot && running >= before.sinceBoot && (boot != 0 || (date - running) - (before.wall - before.sinceBoot) in -DAY_MS..DAY_MS) ->
                running - before.sinceBoot
            else -> (date - before.wall).coerceIn(0, RESTART_MS)
        }
        return before.copy(counted = before.counted + passed, boot = boot, sinceBoot = running, wall = date)
    }

    companion object {
        private const val TAG = "TrashClock"
        const val FILE_NAME = "trash-clock.json"
        const val DAY_MS = 24L * 60 * 60 * 1000

        /** What a restart of the tablet can add at most, however long it was off. */
        const val RESTART_MS = DAY_MS
        private const val WRITE_MS = 60L * 60 * 1000
    }
}
