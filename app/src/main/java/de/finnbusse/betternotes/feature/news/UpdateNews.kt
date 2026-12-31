package de.finnbusse.betternotes.feature.news

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What is shown by itself after an update, once, and the note that it has been. The note is a small
 * file where neither a cloud backup nor a device transfer picks it up. It says up to which version
 * everything was shown, and how often the rest was opened without being closed.
 *
 * Nothing is read before somebody asks, and never on the main thread.
 */
class UpdateNews internal constructor(
    /** Made when it is needed: naming the folder is already a look at the disk. */
    file: () -> File,
    /** Whether another version of the app was here before this one. */
    private val wasUpdated: () -> Boolean,
    /** The version that is running. */
    internal val now: Version = Version.now,
) {
    constructor(context: Context) : this(
        { File(context.noBackupFilesDir, "news-seen") },
        {
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }
                .map { it.firstInstallTime != it.lastUpdateTime }.getOrDefault(false)
        },
    )

    private val file by lazy(file)
    private val access = Mutex()
    private var note: Note? = null

    /**
     * Everything up to [seen] was shown, what came after it has been [begun] so many times. [isNew]:
     * nothing was, because the app was new with that version.
     */
    private data class Note(val seen: Version, val begun: Int = 0, val isNew: Boolean = false)

    /** What is open right now, newest version first; it stays open when the window is made anew. */
    internal var open: List<Release> by mutableStateOf(emptyList())
        private set

    /** Changes when there may be something to show again. */
    internal var turn: Int by mutableIntStateOf(0)
        private set

    /**
     * Whether the app was opened for something: a notebook on a widget, a file, a new page. The news
     * then wait until the app is opened the next time.
     */
    @Volatile
    var isOpenedForSomething: Boolean = false

    /**
     * What has not been shown yet, newest version first. For somebody who has nothing in the library
     * ([isUsed]) nothing is new, or everything: then it is never shown.
     */
    internal suspend fun due(isUsed: Boolean): List<Release> = locked {
        val noted = note ?: read()
        val known = noted ?: if (isUsed && wasUpdated()) Note(NOTHING) else Note(now, isNew = true)
        val news = News.since(known.seen, now)
        if (news.isNotEmpty() && isUsed && known.begun < MOST_TIMES) {
            note = known
            news
        } else {
            // After an older version was put back the note stays: what was seen stays seen.
            val settled = if (known.seen < now) known.copy(seen = now, begun = 0) else known.copy(begun = 0)
            if (settled != noted) write(settled)
            note = settled
            emptyList()
        }
    }

    /** Whether this version is the first one that is here. */
    internal suspend fun wasNeverUpdated(): Boolean = locked { !wasUpdated() }

    /** Opens [news]. Should the app end before they are closed, they come once more and then never again. */
    internal suspend fun show(news: List<Release>) {
        locked { note?.let { write(it.copy(begun = it.begun + 1, isNew = false)) } }
        open = news
    }

    /** They were closed, however far one came. */
    internal suspend fun close() {
        open = emptyList()
        locked { write(Note(now)) }
    }

    /**
     * The whole library now comes from a backup or a copy that the app wrote when it was [version].
     * In an app that was new with this version its owner has come from that one, as with an update.
     */
    suspend fun onLibraryFrom(version: String) {
        val from = Version.of(version) ?: return
        locked {
            val noted = note ?: read()
            if (from < now && noted?.isNew != false) {
                write(Note(if (from < FIRST_TO_SHOW) NOTHING else from, isNew = true))
                turn++
            }
        }
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) { access.withLock { block() } }

    private fun read(): Note? = try {
        file.takeIf { it.isFile }?.readText()?.trim()?.split(' ')?.let { words ->
            Version.of(words[0])?.let { Note(it, words.getOrNull(1)?.toIntOrNull() ?: 0, isNew = NEW in words) }
        }
    } catch (e: IOException) {
        null
    }

    private fun write(next: Note) {
        note = next
        try {
            val part = File(file.path + ".part")
            part.writeText(listOfNotNull(next.seen, next.begun, NEW.takeIf { next.isNew }).joinToString(" "))
            if (!part.renameTo(file)) part.delete()
        } catch (e: IOException) {
            Log.w("BnNews", "note not written: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        /** Before every version. */
        val NOTHING = Version(0, 0)

        /** The versions before it showed nothing and wrote down nothing. */
        val FIRST_TO_SHOW = Version(1, 4, 2)

        /** So often the news come at most when the app ends while they are open. */
        const val MOST_TIMES = 2
        const val NEW = "new"
    }
}
