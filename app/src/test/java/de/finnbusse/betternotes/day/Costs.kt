package de.finnbusse.betternotes.day

import androidx.compose.runtime.Recomposer
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.MeterSink
import de.finnbusse.betternotes.core.data.DurableFiles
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

/** Files that the app itself forces to the storage, or folders: how often each has got its name, by the name. */
internal class OwnFiles : (DurableFiles.Step) -> Unit {
    private val times = HashMap<String, Int>()

    override fun invoke(step: DurableFiles.Step) {
        if (step is DurableFiles.Step.Rename) synchronized(times) { times.merge(step.to.name, 1, Int::plus) }
    }

    fun copy(): Map<String, Int> = synchronized(times) { HashMap(times) }
}

/** What had been spent at one moment. The difference of two is what the time between them has cost. */
internal class Costs private constructor(
    private val counted: LongArray,
    private val disk: LongArray,
    /** What [OwnFiles] has counted. */
    val ownFiles: Map<String, Int>,
    val commits: Long,
    /** Windows that were drawn, times at which Compose worked something out for them, moments at which anything of the app ran. */
    val frames: Long,
    val compositions: Long,
    val wakeUps: Long,
) {
    operator fun get(what: Count): Long = counted[what.ordinal]

    /** Bytes of page files and page logs, and how often the storage was forced to have them. */
    val pageBytes: Long get() = disk[0]
    val forced: Long get() = disk[1]

    operator fun minus(before: Costs) = Costs(
        LongArray(counted.size) { counted[it] - before.counted[it] },
        LongArray(disk.size) { disk[it] - before.disk[it] },
        ownFiles.mapValues { (name, times) -> times - (before.ownFiles[name] ?: 0) }.filterValues { it > 0 },
        commits - before.commits,
        frames - before.frames,
        compositions - before.compositions,
        wakeUps - before.wakeUps,
    )

    companion object {
        fun now(tally: Tally, files: OwnFiles, database: File, frames: Long) = Costs(
            tally.copy(),
            LongArray(3).also(NativeEngine::diskCounters),
            files.copy(),
            commitsOf(database),
            frames,
            Recomposer.runningRecomposers.value.sumOf { it.changeCount },
            VirtualDay.wakeUps,
        )
    }
}

/** What was counted beside what it may be. When one line is not within its budget, all of them are shown. */
internal class Budget(private val title: String) {
    private class Row(val what: String, val count: Double, val limit: Double, val isMost: Boolean, val because: String) {
        val isKept: Boolean get() = if (isMost) count <= limit else count >= limit
    }

    private val rows = ArrayList<Row>()

    /** [because]: why it is this number, where it is not the one that was planned. */
    fun atMost(what: String, count: Number, most: Number, because: String = "") {
        rows += Row(what, count.toDouble(), most.toDouble(), isMost = true, because)
    }

    /** What has to have happened: without it all the rest would be cheap for the wrong reason. */
    fun atLeast(what: String, count: Number, least: Number, because: String = "") {
        rows += Row(what, count.toDouble(), least.toDouble(), isMost = false, because)
    }

    fun check() {
        if (rows.any { !it.isKept }) fail(toString())
        println(this)
    }

    override fun toString(): String {
        fun number(x: Double) = if (x == Math.rint(x)) "%,.0f".format(Locale.ROOT, x) else "%.2f".format(Locale.ROOT, x)
        return rows.joinToString("\n", prefix = "$title\n") {
            val sign = if (it.isKept) "" else if (it.isMost) "OVER" else "LESS"
            "%-4s %-80s %10s  %s %10s  %s".format(Locale.ROOT, sign, it.what, number(it.count), if (it.isMost) "of" else "at least", number(it.limit), it.because).trimEnd()
        }
    }
}
