package de.finnbusse.betternotes.core.data.safety

import android.content.Context
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.DatabaseSafety
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Everything the app keeps on the tablet, as it lies on the disk at one moment, with its times. */
internal class DiskImage(private val context: Context, private val at: File) {
    private fun places() = mapOf(
        "files" to context.filesDir,
        "databases" to context.getDatabasePath(AppDatabase.NAME).parentFile!!,
        "safety" to DatabaseSafety.directory(context),
    )

    fun take(): DiskImage {
        at.deleteRecursively()
        for ((name, dir) in places()) if (dir.isDirectory) copy(dir, File(at, name))
        return this
    }

    /** The app must not be running. */
    fun put() {
        for ((name, dir) in places()) {
            dir.deleteRecursively()
            File(at, name).takeIf { it.isDirectory }?.let { copy(it, dir) }
        }
    }

    fun file(place: String, path: String) = File(File(at, place), path)

    /** Where the image has [file]; null when it is none of what the app keeps. */
    fun of(file: File): File? = places().entries.firstOrNull { (_, dir) -> file.startsWith(dir) }?.let { (name, dir) -> file(name, file.relativeTo(dir).path) }

    companion object {
        /** While others may still write: what is gone meanwhile is not part of the copy. */
        fun copy(from: File, to: File) {
            to.mkdirs()
            for (file in from.listFiles().orEmpty()) {
                val target = File(to, file.name)
                if (file.isDirectory) {
                    copy(file, target)
                } else {
                    try {
                        Files.copy(file.toPath(), target.toPath(), COPY_ATTRIBUTES, REPLACE_EXISTING)
                    } catch (e: NoSuchFileException) {
                        continue
                    }
                }
            }
        }
    }
}
