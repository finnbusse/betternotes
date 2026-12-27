package de.finnbusse.betternotes.core.data.safety

import de.finnbusse.betternotes.core.data.DurableFiles
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/**
 * Lines on their way from one page to another, noted before the first of them can be on the disk in
 * both places and until they are only in one (`docs/DATA-SAFETY.md`, "Lines that move between
 * pages"). Two page files cannot change at one moment. With the note a start that finds the lines on
 * both pages knows which of the two is the copy ([HalfwayLines]).
 *
 * The file lies inside the `docs` folder, like the notes of deletions, and is there only while
 * something is on its way. Blocking.
 */
class ArrivalNotes internal constructor(docsRoot: File) {
    /**
     * The elements [ids] of the page [from] go to another page of [document], on which there were the
     * elements [others] before. That page was made for them, unless it [stays] also without them.
     */
    @Serializable
    data class Note(val document: String, val from: String, val ids: List<Long>, val others: List<Long> = emptyList(), val stays: Boolean = false)

    /**
     * Both by the page they go to. 1.3 reads [pages] only, and takes a page there for one that was made for the lines
     * and goes with them: one that [Note.stays] is not to be found there.
     */
    @Serializable
    internal data class Content(val pages: Map<String, Note> = emptyMap(), val staying: Map<String, Note> = emptyMap())

    private val file = File(docsRoot, FILE_NAME)

    /** What is on its way, by the page it goes to. */
    @Synchronized
    fun read(): Map<String, Note> = SafetyFile.read(file, Content.serializer())?.let { it.pages + it.staying }.orEmpty()

    @Throws(IOException::class)
    private fun write(notes: Map<String, Note>) = SafetyFile.write(file, Content.serializer(), Content(notes.filterValues { !it.stays }, notes.filterValues { it.stays }))

    /** [note] is on its way to the page [to]. On the disk when this returns. */
    @Synchronized
    @Throws(IOException::class)
    fun coming(to: String, note: Note) = write(read() + (to to note))

    /** What was on its way to the page [to] is in one place only, wherever that is. */
    @Synchronized
    fun settled(to: String) {
        val now = read()
        if (to !in now) return
        // a note that stays does no harm: the next start looks at both pages and finds nothing to do
        if (now.size == 1) DurableFiles.delete(file) else runCatching { write(now - to) }
    }

    companion object {
        /** Inside `docs/`. The dot keeps it from being taken for a document. */
        const val FILE_NAME = ".arriving.json"
    }
}
