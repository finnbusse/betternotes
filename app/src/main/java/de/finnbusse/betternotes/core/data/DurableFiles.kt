package de.finnbusse.betternotes.core.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * File operations that survive a power cut (`docs/DATA-SAFETY.md`). Without them the system may
 * write the name of a file, a rename or a deletion to the storage before the bytes they are about.
 */
internal object DurableFiles {
    /** Forces the names in [dir] (new files, renames, deletions) to disk. */
    fun syncDirectory(dir: File) {
        // A file system that cannot sync folders already orders these changes.
        runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
    }

    /**
     * Makes [dir] with the folders above it. The name of each new folder is on disk before
     * anything inside is relied on: a file is lost with a folder that a power cut took back.
     */
    fun makeDirectory(dir: File): Boolean {
        if (dir.isDirectory) return true
        val parent = dir.absoluteFile.parentFile ?: return dir.mkdirs()
        if (!makeDirectory(parent)) return false
        if (!dir.mkdir()) return dir.isDirectory
        syncDirectory(parent)
        return true
    }

    /** Forces the content of [file] to disk. */
    @Throws(IOException::class)
    fun sync(file: File) = FileChannel.open(file.toPath(), StandardOpenOption.READ).use { it.force(true) }

    /** Forces [root] and everything below it, files and folders, to disk. [onFile] is told after each file. */
    @Throws(IOException::class)
    fun syncTree(root: File, onFile: () -> Unit = {}) {
        for (file in root.walkBottomUp()) {
            if (file.isDirectory) {
                syncDirectory(file)
            } else {
                sync(file)
                onFile()
            }
        }
        root.parentFile?.let(::syncDirectory)
    }

    /**
     * Copies [from] to [to] so that after a power loss [to] is either absent or complete: the
     * bytes are forced to disk before the rename, and the rename itself before returning. Only
     * then may the caller commit a database change that relies on it (and delete the source).
     */
    @Throws(IOException::class)
    fun copy(from: File, to: File) = replace(to) { output -> from.inputStream().use { it.copyTo(output, 64 * 1024) } }

    /** Writes [text] to [to] with the same guarantee as [copy]. */
    @Throws(IOException::class)
    fun write(to: File, text: String) = replace(to) { it.write(text.toByteArray()) }

    private inline fun replace(to: File, write: (FileOutputStream) -> Unit) {
        val dir = to.parentFile!!
        makeDirectory(dir)
        val temp = File(dir, ".${to.name}.part")
        try {
            FileOutputStream(temp).use { output ->
                write(output)
                output.flush()
                output.fd.sync()
            }
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
        if (!temp.renameTo(to)) {
            temp.delete()
            throw IOException("could not write ${to.name}")
        }
        syncDirectory(dir)
    }
}
