package de.finnbusse.betternotes.core.data.safety

import de.finnbusse.betternotes.core.data.DurableFiles
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.zip.CRC32

/**
 * The small files of the data-safety code (`docs/DATA-SAFETY.md`, "The library can be rebuilt"):
 * one line of JSON and one line with its checksum. They are written durably and are optional for
 * reading: a file that is missing, cut off or damaged anywhere reads as null, never as something
 * that is nearly right.
 */
internal object SafetyFile {
    private const val MARK = "\ncrc32 "

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    fun <T> encode(serializer: KSerializer<T>, value: T): String {
        val text = json.encodeToString(serializer, value)
        return text + MARK + checksum(text) + "\n"
    }

    fun <T> decode(serializer: KSerializer<T>, text: String): T? {
        val end = text.lastIndexOf(MARK)
        if (end < 0) return null
        val body = text.substring(0, end)
        if (text.substring(end + MARK.length).trim() != checksum(body)) return null
        return try {
            json.decodeFromString(serializer, body)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    fun <T> read(file: File, serializer: KSerializer<T>): T? = try {
        if (file.isFile) decode(serializer, file.readText()) else null
    } catch (e: IOException) {
        null
    }

    @Throws(IOException::class)
    fun <T> write(file: File, serializer: KSerializer<T>, value: T) = DurableFiles.write(file, encode(serializer, value))

    private fun checksum(text: String): String = CRC32().apply { update(text.toByteArray()) }.value.toString(16).padStart(8, '0')
}
