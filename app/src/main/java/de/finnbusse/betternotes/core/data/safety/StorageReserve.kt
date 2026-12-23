package de.finnbusse.betternotes.core.data.safety

import android.util.Log
import de.finnbusse.betternotes.core.data.DurableFiles
import java.io.File
import java.io.IOException
import java.util.Random

/**
 * A little storage put aside for the moment the tablet is full (`docs/DATA-SAFETY.md`, "Starting
 * without storage left"). SQLite cannot even read a database without room for its small working
 * files, and ink that is only in memory needs room to be saved: then this file gives way.
 *
 * It holds nothing and is made again when there is plenty of storage. Blocking, best effort.
 */
internal class StorageReserve(private val file: File) {
    /** Puts the storage aside; the caller has checked that there is enough. */
    fun fill() {
        if (file.length() >= BYTES) return
        val temp = File(file.path + ".part")
        try {
            if (!DurableFiles.makeDirectory(file.parentFile!!)) return
            // Bytes a file system cannot compress away.
            val block = ByteArray(64 * 1024).also { Random(1).nextBytes(it) }
            temp.outputStream().use { output -> repeat((BYTES / block.size).toInt()) { output.write(block) } }
            temp.renameTo(file)
        } catch (e: IOException) {
            Log.w(TAG, "no storage could be put aside: ${e.javaClass.simpleName}")
        } finally {
            temp.delete()
        }
    }

    fun giveWay() {
        if (file.delete()) Log.w(TAG, "the tablet is full; the storage put aside is free now")
    }

    companion object {
        private const val TAG = "StorageReserve"
        const val FILE_NAME = "reserve.bin"
        const val BYTES = 4L * 1024 * 1024
    }
}
