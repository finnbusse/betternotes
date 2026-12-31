package de.finnbusse.betternotes.feature.welcome

import de.finnbusse.betternotes.feature.welcome.lander.OwnHand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A word written by somebody's own hand comes just as it was written. */
class OwnHandTest {
    private val word = OwnHand.of("einfällt")!!
    private val strokes = word.strokes(left = 10f, base = 100f, scale = 2f, thick = 4f)

    @Test
    fun itIsWrittenStrokeByStroke() {
        assertEquals(11, strokes.size)
        assertEquals(0f, strokes.first().from, 0f)
        assertEquals(1f, strokes.last().to, 1e-5f)
        strokes.forEach { stroke -> stroke.at.toList().zipWithNext { a, b -> assertTrue(b > a) } }
        // Between two strokes the pen is in the air.
        strokes.zipWithNext { a, b -> assertTrue(b.from > a.to) }
    }

    @Test
    fun itStaysInItsRoom() = strokes.forEach { stroke ->
        assertTrue(stroke.x.all { it in 9.9f..10.1f + word.width * 2f })
        assertTrue(stroke.y.all { it in 99.9f - word.ascent * 2f..100.1f + word.descent * 2f })
        assertTrue(stroke.width.all { it in 3f..4.8f })
    }

    @Test
    fun aWordNobodyWroteIsNotThere() = assertNull(OwnHand.of("have"))
}
