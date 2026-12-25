package de.finnbusse.betternotes.feature.share

import de.finnbusse.betternotes.core.data.DurableFiles
import java.io.File

/**
 * Says in the folder of a share on which page its pictures go. Only an editor can lay them there,
 * and the process may end before one shows the notebook. What lies on its page goes from the folder.
 * All of it is blocking.
 */
internal object PictureNote {
    private const val NAME = "page"

    fun write(dir: File, docId: String, pageId: String, pictures: List<File>) =
        DurableFiles.write(File(dir, NAME), (listOf(docId, pageId) + pictures.map { it.name }).joinToString("\n"))

    /** Where the share in [dir] has gone, with the pictures that do not lie there yet; null when it says nothing. */
    fun read(dir: File): Arrival? {
        val lines = File(dir, NAME).takeIf { it.isFile }?.readLines().orEmpty()
        if (lines.size < 2) return null
        return Arrival(dir.name, lines[0], onPage = lines[1], pictures = lines.drop(2).map { File(dir, it) }.filter { it.isFile })
    }

    fun isNote(file: File): Boolean = file.name == NAME

    /** Whether pictures in [dir] still wait for their page. */
    fun isWaiting(dir: File): Boolean = read(dir)?.pictures.orEmpty().isNotEmpty()
}
