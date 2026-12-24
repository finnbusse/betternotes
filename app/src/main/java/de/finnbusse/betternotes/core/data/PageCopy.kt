package de.finnbusse.betternotes.core.data

import de.finnbusse.betternotes.core.engine.NativeEngine
import java.io.File
import java.io.IOException

/**
 * Copies the file of a page that stays where it is to the place of its copy ([copy] does it, file
 * by file). A page file that is damaged goes with the state before it, from which the engine
 * mends the copy like the page itself when it is opened: the copy would be unreadable without it.
 * For a healthy page the state before says nothing about the copy. Blocking.
 */
@Throws(IOException::class)
internal fun copyPageFile(from: File, to: File, copy: (File, File) -> Unit) {
    if (from.isFile) copy(from, to)
    val previous = File(from.path + DocumentFiles.PREVIOUS_SUFFIX)
    if (!previous.isFile) return
    val healthy = try {
        NativeEngine.pageFileCheck(from.path, true) == NativeEngine.FILE_VALID
    } catch (e: LinkageError) {
        false
    }
    if (!healthy) copy(previous, File(to.path + DocumentFiles.PREVIOUS_SUFFIX))
}
