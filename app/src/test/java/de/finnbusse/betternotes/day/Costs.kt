package de.finnbusse.betternotes.day

import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.MeterSink
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.measure.commitsOf
import org.junit.Assert.fail
import java.io.File
import java.util.Locale

/** Adds up what the app tells the `Meter`. */
internal class Tally : MeterSink {
    private val sums = LongArray(Count.entries.size)

    /** Hears of everything, on the thread that does it and in the middle of it. */
    var onCount: (Count) -> Unit = {}

    override fun add(what: Count, n: Long) {
        synchronized(sums) { sums[what.ordinal] += n }
        onCount(what)
    }

    fun copy(): LongArray = synchronized(sums) { sums.copyOf() }
}

/** What had been spent at one moment. The difference of two is what the time between them has cost. */
internal class Costs private constructor(private val counted: LongArray, private val disk: LongArray, val commits: Long, val frames: Long, val wakeUps: Long) {
    operator fun get(what: Count): Long = counted[what.ordinal]

    /** Bytes of page files and page logs, and how often the storage was forced to have them. */
    val pageBytes: Long get() = disk[0]
    val forced: Long get() = disk[1]

    operator fun minus(before: Costs) = Costs(
        LongArray(counted.size) { counted[it] - before.counted[it] },
        LongArray(disk.size) { disk[it] - before.disk[it] },
        commits - before.commits,
        frames - before.frames,
        wakeUps - before.wakeUps,
    )

    companion object {
        fun now(tally: Tally, database: File, frames: Long) =
            Costs(tally.copy(), LongArray(3).also(NativeEngine::diskCounters), commitsOf(database), frames, VirtualDay.wakeUps)
    }
}

/** What was counted beside what it may be. When one line is over its budget, all of them are shown. */
internal class Budget(private val title: String) {
    private class Row(val what: String, val count: Double, val most: Double, val because: String)

    private val rows = ArrayList<Row>()

    /** [because]: why it is this number, where it is not the one that was planned. */
    fun atMost(what: String, count: Number, most: Number, because: String = "") {
        rows += Row(what, count.toDouble(), most.toDouble(), because)
    }

    fun check() {
        if (rows.any { it.count > it.most }) fail(toString())
        println(this)
    }

    override fun toString(): String {
        fun number(x: Double) = if (x == Math.rint(x)) "%,.0f".format(Locale.ROOT, x) else "%.2f".format(Locale.ROOT, x)
        return rows.joinToString("\n", prefix = "$title\n") {
            "%-4s %-62s %12s  of %12s  %s".format(Locale.ROOT, if (it.count > it.most) "OVER" else "", it.what, number(it.count), number(it.most), it.because).trimEnd()
        }
    }
}
