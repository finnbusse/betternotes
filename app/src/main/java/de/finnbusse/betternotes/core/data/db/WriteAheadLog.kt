package de.finnbusse.betternotes.core.data.db

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads the schema version out of SQLite's write-ahead log the way SQLite would find it: the
 * newest committed page 1 whose checksums are right (https://www.sqlite.org/fileformat2.html#walformat).
 * Only reads and needs no storage, so the question can be answered on a tablet that is full.
 */
internal object WriteAheadLog {
    private const val MAGIC_LITTLE = 0x377f0682
    private const val MAGIC_BIG = 0x377f0683
    private const val HEADER = 32
    private const val FRAME_HEADER = 24
    private const val USER_VERSION_OFFSET = 60

    /**
     * The `PRAGMA user_version` that is committed in [log]; null when the log holds nothing newer
     * about it than the database file.
     *
     * @throws IOException when the log cannot be read.
     */
    @Throws(IOException::class)
    fun userVersion(log: File): Int? {
        if (log.length() <= HEADER) return null
        DataInputStream(BufferedInputStream(log.inputStream(), 64 * 1024)).use { input ->
            val header = ByteArray(HEADER).also(input::readFully)
            val fields = ByteBuffer.wrap(header)
            val order = when (fields.getInt(0)) {
                MAGIC_LITTLE -> ByteOrder.LITTLE_ENDIAN
                MAGIC_BIG -> ByteOrder.BIG_ENDIAN
                else -> return null
            }
            val pageSize = fields.getInt(8).let { if (it == 1) 65536 else it }
            if (pageSize < 512 || pageSize > 65536 || pageSize and (pageSize - 1) != 0) return null
            val sum = Checksum(order)
            sum.add(header, 24)
            if (sum.a != fields.getInt(24) || sum.b != fields.getInt(28)) return null

            var committed: Int? = null
            var pending: Int? = null
            val frame = ByteArray(FRAME_HEADER)
            val page = ByteArray(pageSize)
            val frameFields = ByteBuffer.wrap(frame)
            while (true) {
                try {
                    input.readFully(frame)
                    input.readFully(page)
                } catch (e: EOFException) {
                    break
                }
                // Frames of an earlier round of the log, or one that was cut short, end it.
                if (frameFields.getInt(8) != fields.getInt(16) || frameFields.getInt(12) != fields.getInt(20)) break
                sum.add(frame, 8)
                sum.add(page, pageSize)
                if (sum.a != frameFields.getInt(16) || sum.b != frameFields.getInt(20)) break
                if (frameFields.getInt(0) == 1) pending = ByteBuffer.wrap(page).getInt(USER_VERSION_OFFSET)
                if (frameFields.getInt(4) != 0) committed = pending
            }
            return committed
        }
    }

    private class Checksum(private val order: ByteOrder) {
        var a = 0
        var b = 0

        fun add(bytes: ByteArray, length: Int) {
            val words = ByteBuffer.wrap(bytes, 0, length).order(order)
            var i = 0
            while (i < length) {
                a += words.getInt(i) + b
                b += words.getInt(i + 4) + a
                i += 8
            }
        }
    }
}
