package de.finnbusse.betternotes.feature.handwriting

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Axis aligned box in page coordinates (pt). */
data class InkBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** One sampled pen position; [t] is milliseconds relative to the first stroke of its line. */
data class InkPoint(val x: Float, val y: Float, val t: Long)

data class InkStroke(val id: Long, val points: List<InkPoint>)

/** A line of handwriting as grouped by the engine, strokes in writing order. */
data class InkLine(val bounds: InkBounds, val strokes: List<InkStroke>)

/** Parser for the binary result of `NativeEngine.handwritingLines`. Pure Kotlin. */
object InkParser {
    private const val LINE_HEADER_BYTES = 4 * 4 + 4
    private const val STROKE_HEADER_BYTES = 8 + 4
    private const val POINT_BYTES = 12

    /**
     * Parses [data] (little endian). Malformed or truncated input yields an empty list; the
     * parser never throws and never allocates more than the input can actually contain.
     */
    fun parse(data: ByteArray?): List<InkLine> {
        if (data == null || data.size < 4) return emptyList()
        return try {
            read(ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN))
        } catch (_: BufferUnderflowException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun read(buf: ByteBuffer): List<InkLine> {
        val lineCount = buf.int.toLong() and 0xFFFFFFFFL
        if (lineCount * LINE_HEADER_BYTES > buf.remaining()) return emptyList()
        val lines = ArrayList<InkLine>(lineCount.toInt())
        for (lineIndex in 0 until lineCount.toInt()) {
            if (buf.remaining() < LINE_HEADER_BYTES) return emptyList()
            val l = buf.float
            val t = buf.float
            val r = buf.float
            val b = buf.float
            if (!(l.isFinite() && t.isFinite() && r.isFinite() && b.isFinite())) return emptyList()
            val strokeCount = buf.int.toLong() and 0xFFFFFFFFL
            if (strokeCount * STROKE_HEADER_BYTES > buf.remaining()) return emptyList()
            val strokes = ArrayList<InkStroke>(strokeCount.toInt())
            for (strokeIndex in 0 until strokeCount.toInt()) {
                if (buf.remaining() < STROKE_HEADER_BYTES) return emptyList()
                val id = buf.long
                val n = buf.int.toLong() and 0xFFFFFFFFL
                if (n * POINT_BYTES > buf.remaining()) return emptyList()
                val points = ArrayList<InkPoint>(n.toInt())
                for (pointIndex in 0 until n.toInt()) {
                    val x = buf.float
                    val y = buf.float
                    val ms = buf.int.toLong() and 0xFFFFFFFFL
                    if (!(x.isFinite() && y.isFinite())) return emptyList()
                    points += InkPoint(x, y, ms)
                }
                strokes += InkStroke(id, points)
            }
            lines += InkLine(InkBounds(l, t, r, b), strokes)
        }
        return lines
    }
}
