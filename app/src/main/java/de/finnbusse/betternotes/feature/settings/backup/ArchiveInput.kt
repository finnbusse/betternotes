package de.finnbusse.betternotes.feature.settings.backup

import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The bytes of a ZIP archive on their way to a `ZipInputStream`: counts them ([count], for
 * progress) and remembers the last ones, where a complete archive says how many entries it has.
 *
 * `ZipInputStream` reads from entry to entry and simply stops when no further one follows. An
 * archive cut off exactly between two entries (a download or copy that ended early) looks to it
 * like a smaller but complete one; only the record at the end tells them apart.
 */
internal class ArchiveInput(input: InputStream) : FilterInputStream(input) {
    var count = 0L
        private set

    /** Ring buffer over the last bytes: the byte at position p of the archive is at p % size. */
    private val tail = ByteArray(TAIL)

    override fun read(): Int = super.read().also { if (it >= 0) keep(byteArrayOf(it.toByte()), 0, 1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) keep(b, off, it) }

    private fun keep(source: ByteArray, offset: Int, length: Int) {
        var from = offset + maxOf(0, length - TAIL)
        var at = count + (from - offset)
        while (from < offset + length) {
            val start = (at % TAIL).toInt()
            val n = minOf(offset + length - from, TAIL - start)
            System.arraycopy(source, from, tail, start, n)
            from += n
            at += n
        }
        count += length
    }

    /**
     * Reads what is left and returns the number of entries the archive says it has, or null when
     * the record at its end is missing: then the archive is not complete.
     */
    fun declaredEntries(): Long? {
        val rest = ByteArray(8 * 1024)
        while (read(rest, 0, rest.size) >= 0) Unit
        val length = minOf(count, TAIL.toLong()).toInt()
        val bytes = ByteArray(length) { tail[((count - length + it) % TAIL).toInt()] }
        val end = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // The record is followed by a comment of the length it gives (ours have none).
        val at = (length - END_SIZE downTo 0).firstOrNull { end.getInt(it) == END_SIGNATURE && it + END_SIZE + end.u16(it + 20) <= length } ?: return null
        val entries = end.u16(at + 10)
        if (entries != TOO_MANY) return entries.toLong()
        // More entries than the record can count: the ZIP64 record before it (and its locator) has the number.
        val large = at - LOCATOR_SIZE - LARGE_END_SIZE
        return if (large >= 0 && end.getInt(large) == LARGE_END_SIGNATURE) end.getLong(large + 32) else entries.toLong()
    }

    private fun ByteBuffer.u16(at: Int): Int = getShort(at).toInt() and 0xFFFF

    private companion object {
        /** The "end of central directory" record of the ZIP format (APPNOTE 4.3.16). */
        const val END_SIGNATURE = 0x06054b50
        const val END_SIZE = 22
        const val TOO_MANY = 0xFFFF

        /** The ZIP64 record (4.3.14) and the locator that follows it (4.3.15). */
        const val LARGE_END_SIGNATURE = 0x06064b50
        const val LARGE_END_SIZE = 56
        const val LOCATOR_SIZE = 20

        /** Room for these records and the longest comment. */
        const val TAIL = LARGE_END_SIZE + LOCATOR_SIZE + END_SIZE + 0xFFFF
    }
}
