package de.finnbusse.betternotes.feature.handwriting

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InkParserTest {
    /** Builds the engine's little endian format. */
    private class Builder {
        private val out = java.io.ByteArrayOutputStream()
        private fun buf(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        fun u32(v: Long) = apply { out.write(buf(4).putInt(v.toInt()).array()) }
        fun f32(v: Float) = apply { out.write(buf(4).putFloat(v).array()) }
        fun u64(v: Long) = apply { out.write(buf(8).putLong(v).array()) }
        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun sample(): ByteArray = Builder()
        .u32(2)
        // line 1: two strokes
        .f32(10f).f32(20f).f32(110f).f32(60f).u32(2)
        .u64(7).u32(2).f32(10f).f32(30f).u32(0).f32(12f).f32(31.5f).u32(16)
        .u64(8).u32(1).f32(100f).f32(55f).u32(40)
        // line 2: one empty stroke
        .f32(0f).f32(100f).f32(50f).f32(140f).u32(1)
        .u64(9).u32(0)
        .bytes()

    @Test
    fun parsesLinesStrokesAndPoints() {
        val lines = InkParser.parse(sample())
        assertEquals(2, lines.size)
        assertEquals(InkBounds(10f, 20f, 110f, 60f), lines[0].bounds)
        assertEquals(2, lines[0].strokes.size)
        assertEquals(7L, lines[0].strokes[0].id)
        assertEquals(listOf(InkPoint(10f, 30f, 0), InkPoint(12f, 31.5f, 16)), lines[0].strokes[0].points)
        assertEquals(InkPoint(100f, 55f, 40), lines[0].strokes[1].points.single())
        assertEquals(40f, lines[1].bounds.height, 0f)
        assertTrue(lines[1].strokes.single().points.isEmpty())
    }

    @Test
    fun zeroLinesIsEmpty() {
        assertTrue(InkParser.parse(Builder().u32(0).bytes()).isEmpty())
    }

    @Test
    fun nullAndTinyInputAreEmpty() {
        assertTrue(InkParser.parse(null).isEmpty())
        assertTrue(InkParser.parse(ByteArray(0)).isEmpty())
        assertTrue(InkParser.parse(ByteArray(3)).isEmpty())
    }

    @Test
    fun everyTruncationIsEmptyAndNeverThrows() {
        val full = sample()
        for (n in 0 until full.size) {
            assertTrue("prefix $n", InkParser.parse(full.copyOf(n)).isEmpty())
        }
    }

    @Test
    fun hugeCountsDoNotAllocateOrThrow() {
        assertTrue(InkParser.parse(Builder().u32(0xFFFFFFFFL).bytes()).isEmpty())
        val hugeStrokes = Builder().u32(1).f32(0f).f32(0f).f32(1f).f32(1f).u32(0xFFFFFFFFL).bytes()
        assertTrue(InkParser.parse(hugeStrokes).isEmpty())
        val hugePoints = Builder().u32(1).f32(0f).f32(0f).f32(1f).f32(1f).u32(1).u64(1).u32(0x7FFFFFFFL).bytes()
        assertTrue(InkParser.parse(hugePoints).isEmpty())
    }

    @Test
    fun nonFiniteValuesAreRejected() {
        val bad = Builder().u32(1).f32(Float.NaN).f32(0f).f32(1f).f32(1f).u32(0).bytes()
        assertTrue(InkParser.parse(bad).isEmpty())
    }

    @Test
    fun trailingBytesAreIgnored() {
        assertEquals(2, InkParser.parse(sample() + ByteArray(5)).size)
    }
}
