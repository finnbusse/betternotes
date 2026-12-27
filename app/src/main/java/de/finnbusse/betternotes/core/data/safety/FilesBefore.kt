package de.finnbusse.betternotes.core.data.safety

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Page files as they were before content went from one page to another, for whoever copies the files
 * of the whole library one after the other while the app is used (a backup). Such a copy takes
 * minutes: it would have the page the lines left as it is now and the one they went to as it was,
 * and the lines on neither.
 *
 * A copy that is being made is a [Session]. As long as there is one, whoever moves content calls
 * [keep] before the first of the files changes. Without one that costs nothing.
 *
 * What is being typed is not in the page files at all until it is left. The copy has it when it takes
 * the pages with an open text from where they were written with it ([Session.take]).
 */
class FilesBefore(private val dir: File) {
    private val sessions = CopyOnWriteArrayList<Session>()

    /** Somebody copies the library just now. */
    val isAsked: Boolean get() = sessions.isNotEmpty()

    /** Content is about to go from one of [files] to another. Blocking; one that is not there has nothing to keep. */
    fun keep(files: List<File>) {
        for (s in sessions) s.keep(files)
    }

    @Synchronized
    fun begin(): Session {
        // of a copy during which the system has ended the app
        if (sessions.isEmpty()) dir.listFiles { file -> file.name.startsWith(FOLDER) }?.forEach { it.deleteRecursively() }
        return Session(File(dir, FOLDER + System.nanoTime())).also { sessions += it }
    }

    /** The files of one copy. Close it when the copy is made. */
    inner class Session internal constructor(private val dir: File) : AutoCloseable {
        private val copies = HashMap<File, File>()
        private var isClosed = false

        /** Goes up each time something moves. */
        @get:Synchronized
        var moves = 0
            private set

        @Synchronized
        internal fun keep(files: List<File>) {
            moves++
            if (isClosed) return
            for (file in files) {
                if (file in copies || !file.isFile) continue
                val copy = File(dir.apply { mkdirs() }, copies.size.toString())
                try {
                    file.copyTo(copy, overwrite = true)
                    copies[file] = copy
                } catch (e: IOException) {
                    // no room for it: this page is copied as it will be then
                    copy.delete()
                }
            }
        }

        /** Forgets what was kept: the files as they are now belong together. The number of [moves] so far. */
        @Synchronized
        fun startOver(): Int {
            copies.values.forEach(File::delete)
            copies.clear()
            return moves
        }

        /**
         * Lets [write] put other files in place of some of the library into a folder of this copy, by
         * the file each stands for. One that was kept meanwhile stays: what moved is not on it any more.
         */
        fun take(write: (dir: File) -> Map<File, File>) {
            val written = write(File(dir, "typed"))
            synchronized(this) { for ((file, copy) in written) if (copies.putIfAbsent(file, copy) != null) copy.delete() }
        }

        /** What stands for [file] in this copy; null when it can be read itself. */
        @Synchronized
        fun of(file: File): File? = copies[file]

        /** [file] as it was at [startOver], or later as long as nothing moved. */
        fun open(file: File): InputStream {
            // opened first: from here on it stays the same, whatever takes its place
            val now = try {
                file.inputStream()
            } catch (e: IOException) {
                return of(file)?.inputStream() ?: throw e
            }
            val before = of(file) ?: return now
            now.close()
            return before.inputStream()
        }

        override fun close() {
            sessions -= this
            synchronized(this) {
                isClosed = true
                dir.deleteRecursively()
            }
        }
    }

    private companion object {
        const val FOLDER = "backup-pages-"
    }
}
