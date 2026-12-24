package de.finnbusse.betternotes.feature.audio

import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * How recordings are written (`<id>.aac`): AAC frames one after the other, each with a small header
 * of its own (ADTS). There is no index at the end that a killed process could not write any more:
 * at every moment the file is a recording of everything up to its last whole frame.
 */
internal object AdtsAudio {
    const val EXTENSION = ".aac"

    /** No frame is longer than this (its length has 13 bits). */
    const val MAX_FRAME_BYTES = 8191

    private const val HEADER_BYTES = 7
    private const val SAMPLES_PER_BLOCK = 1024
    private val SAMPLE_RATES = intArrayOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350)

    fun isAdts(file: File): Boolean = file.name.endsWith(EXTENSION)

    /**
     * How long the whole frames of [file] play, 0 when there is none. Reads the file once (a lesson
     * of 45 minutes has 32 MB); blocking. What a power cut left behind the last whole frame is ignored.
     */
    fun durationMs(file: File): Long = try {
        file.inputStream().use(::durationMs)
    } catch (e: IOException) {
        0
    }

    private fun durationMs(input: InputStream): Long {
        val buffer = ByteArray(64 * 1024)
        var start = 0
        var end = 0

        /** Makes [n] bytes from [start] on available; false at the end of the file. */
        fun have(n: Int): Boolean {
            if (end - start >= n) return true
            buffer.copyInto(buffer, 0, start, end)
            end -= start
            start = 0
            while (end < n) {
                val read = input.read(buffer, end, buffer.size - end)
                if (read < 0) return false
                end += read
            }
            return true
        }

        var samples = 0L
        var rate = 0
        while (have(HEADER_BYTES)) {
            fun byte(i: Int) = buffer[start + i].toInt() and 0xFF
            if (byte(0) != 0xFF || byte(1) and 0xF6 != 0xF0) break
            val frameRate = SAMPLE_RATES.getOrNull(byte(2) shr 2 and 0xF) ?: break
            val length = (byte(3) and 3 shl 11) or (byte(4) shl 3) or (byte(5) shr 5)
            val blocks = (byte(6) and 3) + 1
            if (length < HEADER_BYTES || !have(length)) break
            if (rate == 0) rate = frameRate
            samples += blocks * SAMPLES_PER_BLOCK
            start += length
        }
        return if (rate == 0) 0 else samples * 1000 / rate
    }
}
