package de.finnbusse.betternotes.core.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import kotlin.math.abs

/**
 * How long ago something was put into the trash (a notebook, a page, a recording), without taking the date of the device at its word:
 * a tablet whose clock is set to next year (by hand, by an empty battery) must not empty its trash.
 *
 * The clock keeps the time that has *provably or plausibly* passed. While the device is switched on
 * that is what its uptime says, whatever the date does. Across a restart it is the difference of the
 * dates, but never more than [RESTART_CREDIT_MS] at once (or the uptime since the restart, if that
 * is longer): a tablet that spent the summer in a cupboard keeps its trash longer, never shorter.
 * Wherever the date jumped, a new [Stretch] begins; [age] adds up the time along the stretches.
 *
 * The state is one small file. Of the time before its first look the clock knows nothing: without
 * the file (first start after an update, unreadable, a restored library) everything starts anew,
 * so what lies in the trash stays longer then, never shorter.
 */
class RetentionClock(
    private val file: File,
    private val wall: () -> Long = System::currentTimeMillis,
    private val uptime: () -> Long = SystemClock::elapsedRealtime,
    /** Number of the current boot, or -1 when unknown. */
    private val boot: () -> Int = { -1 },
) {
    constructor(file: File, context: Context) : this(
        file,
        boot = { runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1) },
    )

    /** From the date [wall] on the date ran evenly; [elapsed] is the time that had passed at its start. */
    @Serializable
    internal data class Stretch(val wall: Long, val elapsed: Long)

    @Serializable
    internal data class State(val wall: Long, val elapsed: Long, val uptime: Long, val boot: Int, val stretches: List<Stretch>)

    private var state: State? = null
    private var loaded = false
    private var written = 0L

    /** Looks at the date and the uptime. Blocking (a file is read once, and written now and then). */
    @Synchronized
    fun observe() {
        if (!loaded) {
            state = read()
            written = state?.elapsed ?: 0L
            loaded = true
        }
        val now = wall()
        val up = uptime()
        val boots = boot()
        val last = state
        if (last == null) {
            state = State(now, 0L, up, boots, listOf(Stretch(now, 0L))).also(::write)
            return
        }
        val sameBoot = boots == last.boot && up >= last.uptime
        val byDate = now - last.wall
        // What the device can prove (its uptime) and what is believed across a restart.
        val proven = if (sameBoot) up - last.uptime else up
        val passed = if (sameBoot) proven else minOf(byDate.coerceAtLeast(0), maxOf(proven, RESTART_CREDIT_MS))
        val even = abs(byDate - passed) <= TOLERANCE_MS
        val elapsed = last.elapsed + if (even) byDate.coerceAtLeast(0) else passed
        val stretches = if (even) last.stretches else (last.stretches + Stretch(now, elapsed)).takeLast(MAX_STRETCHES)
        val next = State(now, elapsed, up, boots, stretches)
        state = next
        if (!even || !sameBoot || elapsed - written >= WRITE_EVERY_MS) write(next)
    }

    /**
     * The time that has passed since the date [stamp], as far as it can be believed; where that is
     * ambiguous (the date was set back, or jumped over [stamp]) the shorter time.
     */
    @Synchronized
    fun age(stamp: Long): Long {
        val state = state ?: return 0
        val stretches = state.stretches
        // The newest stretch in which the date showed [stamp]; else the start of the next one.
        for (i in stretches.indices.reversed()) {
            val start = stretches[i]
            val end = stretches.getOrNull(i + 1)
            val length = (end?.elapsed ?: state.elapsed) - start.elapsed
            if (stamp >= start.wall && stamp <= start.wall + length + TOLERANCE_MS) {
                return (state.elapsed - start.elapsed - (stamp - start.wall)).coerceAtLeast(0)
            }
        }
        // From before the first look, too: the date alone is no proof.
        val next = stretches.firstOrNull { it.wall > stamp } ?: return 0
        return state.elapsed - next.elapsed
    }

    /** The library was exchanged for another one, and with it the file. */
    @Synchronized
    fun reload() {
        state = null
        loaded = false
    }

    private fun read(): State? = try {
        json.decodeFromString(State.serializer(), file.readText()).takeIf { it.stretches.isNotEmpty() }
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun write(state: State) {
        try {
            DurableFiles.write(file, json.encodeToString(State.serializer(), state))
            written = state.elapsed
        } catch (e: IOException) {
            // Storage full: the next look tries again, and the older state only counts less time.
        }
    }

    companion object {
        private const val HOUR_MS = 3_600_000L

        /** A restart is believed to have taken at most this long. */
        const val RESTART_CREDIT_MS = 24 * HOUR_MS

        /** Corrections of the date up to this size are not a jump. */
        private const val TOLERANCE_MS = HOUR_MS
        private const val WRITE_EVERY_MS = 6 * HOUR_MS

        /** Jumps of the date that are remembered; what lies before the oldest one is long past its time. */
        private const val MAX_STRETCHES = 200
        private val json = Json { ignoreUnknownKeys = true }
    }
}
