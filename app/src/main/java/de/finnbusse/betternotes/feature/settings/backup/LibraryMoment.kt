package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.safety.FilesBefore

/**
 * The library at one moment, for whoever copies it file by file while the app is used. A line that goes
 * from one page to another meanwhile would be on neither, when the one page was read before that and the
 * other after it. So everything is saved first, and until this is closed [files] has every page as it was
 * before anything moved, with the text that is just being typed on it.
 */
internal class LibraryMoment(private val app: AppContainer) : AutoCloseable {
    /** Whoever reads a file of the library reads it through this. */
    val files: FilesBefore.Session = app.files.before.begin()

    /** Those before the moment this is about. */
    private var moves = -1

    /** Whether everything that was in memory is in the files. */
    var isSaved = true
        private set

    /**
     * What [find] sees of files and rows. When something moved while it looked they do not belong together: then
     * it is another moment, and it looks once more. What it found in vain is given to [drop].
     */
    suspend fun <T> look(drop: (T) -> Unit = {}, find: suspend () -> T): T {
        var rounds = 0
        while (true) {
            if (files.moves != moves) begin()
            val found = find()
            if (files.moves == moves || ++rounds == MOST_ROUNDS) return found
            drop(found)
        }
    }

    private suspend fun begin() {
        moves = files.startOver()
        app.pageStore.awaitMoved()
        isSaved = app.pageStore.flushAll()
        files.take(app.pageStore::openTexts)
    }

    override fun close() = files.close()

    private companion object {
        /** The rows can be a little newer than the files then: a page more or less, but no line less. */
        const val MOST_ROUNDS = 5
    }
}
