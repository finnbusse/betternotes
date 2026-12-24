package de.finnbusse.betternotes.feature.measure

import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

/** The parts of the app that have threads of their own, by the names of these. */
internal enum class Part(private val thread: String?) {
    MAIN(null),
    DRAWING("RenderThread"),
    TILES("bn-tiles"),
    IMAGES("bn-images"),
    SELECTION("bn-selection"),
    PDF("pdf-render"),
    REST(null);

    companion object {
        fun of(tid: Int, pid: Int, name: String): Part = if (tid == pid) MAIN else entries.firstOrNull { it.thread != null && name.startsWith(it.thread) } ?: REST
    }
}

/** How long the threads of this process have been on a processor, from what the kernel says about them. */
internal object ThreadTimes {
    private val tickMs: Long by lazy { 1_000 / Os.sysconf(OsConstants._SC_CLK_TCK).coerceAtLeast(1) }

    /** Since the process has started, ms by [Part]. Threads that are gone belong to the [Part.REST]. */
    fun read(self: File = File("/proc/self"), pid: Int = Process.myPid()): LongArray {
        val times = LongArray(Part.entries.size)
        for (thread in File(self, "task").listFiles().orEmpty()) {
            // Threads come and go meanwhile.
            val (name, ms) = stat(File(thread, "stat")) ?: continue
            times[Part.of(thread.name.toIntOrNull() ?: continue, pid, name).ordinal] += ms
        }
        val all = stat(File(self, "stat"))?.second ?: return times
        times[Part.REST.ordinal] = (all - times.sum() + times[Part.REST.ordinal]).coerceAtLeast(0)
        return times
    }

    private fun stat(file: File): Pair<String, Long>? = try {
        parse(file.readText())?.let { (name, ticks) -> name to ticks * tickMs }
    } catch (e: IOException) {
        null
    }

    /** The name of a thread and its ticks in the app and in the kernel, from its `stat` line. The name may hold anything. */
    fun parse(line: String): Pair<String, Long>? {
        val open = line.indexOf('(')
        val close = line.lastIndexOf(')')
        if (open < 0 || close < open) return null
        val fields = line.substring(close + 1).trim().split(' ')
        val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
        val system = fields.getOrNull(12)?.toLongOrNull() ?: return null
        return line.substring(open + 1, close) to user + system
    }
}
