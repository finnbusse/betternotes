package de.finnbusse.betternotes.feature.handwriting

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordRegionsTest {
    /** A stroke covering x in [l, r] at the line's vertical middle. */
    private fun stroke(id: Long, l: Float, r: Float, top: Float = 0f, bottom: Float = 40f) =
        InkStroke(id, listOf(InkPoint(l, top, 0), InkPoint((l + r) / 2, bottom, 5), InkPoint(r, top, 10)))

    private fun line(vararg strokes: InkStroke) =
        InkLine(InkBounds(strokes.minOf { s -> s.points.minOf { it.x } }, 0f, strokes.maxOf { s -> s.points.maxOf { it.x } }, 40f), strokes.toList())

    @Test
    fun oneWordGetsTheLineBox() {
        val l = line(stroke(1, 0f, 30f), stroke(2, 32f, 60f))
        assertEquals(listOf(l.bounds), WordRegions.approximate(l, listOf("Hello")))
    }

    @Test
    fun clustersMapToWordsInOrder() {
        // Letter strokes closer than 12 (0.3 * 40) belong together; word gaps are 40.
        val l = line(
            stroke(1, 0f, 20f), stroke(2, 22f, 40f),
            stroke(3, 80f, 100f), stroke(4, 102f, 120f),
            stroke(5, 160f, 190f),
        )
        val boxes = WordRegions.approximate(l, listOf("ab", "cd", "e"))
        assertEquals(3, boxes.size)
        assertEquals(0f, boxes[0].left, 0f)
        assertEquals(40f, boxes[0].right, 0f)
        assertEquals(80f, boxes[1].left, 0f)
        assertEquals(120f, boxes[1].right, 0f)
        assertEquals(160f, boxes[2].left, 0f)
        assertEquals(190f, boxes[2].right, 0f)
    }

    @Test
    fun strokesAreOrderedByPositionNotByWritingOrder() {
        val l = line(stroke(1, 100f, 130f), stroke(2, 0f, 30f))
        val boxes = WordRegions.approximate(l, listOf("a", "b"))
        assertEquals(0f, boxes[0].left, 0f)
        assertEquals(100f, boxes[1].left, 0f)
    }

    @Test
    fun surplusClustersAreMergedAcrossTheNarrowestGaps() {
        // Gaps: 20, 60, 25 -> two words: the 20 and 25 gaps close, the 60 gap stays.
        val l = line(stroke(1, 0f, 10f), stroke(2, 30f, 40f), stroke(3, 100f, 110f), stroke(4, 135f, 145f))
        val boxes = WordRegions.approximate(l, listOf("ab", "cd"))
        assertEquals(0f, boxes[0].left, 0f)
        assertEquals(40f, boxes[0].right, 0f)
        assertEquals(100f, boxes[1].left, 0f)
        assertEquals(145f, boxes[1].right, 0f)
    }

    @Test
    fun tooFewClustersFallBackToTheWholeLine() {
        val l = line(stroke(1, 0f, 30f), stroke(2, 32f, 60f))
        val boxes = WordRegions.approximate(l, listOf("one", "two", "three"))
        assertEquals(List(3) { l.bounds }, boxes)
    }

    @Test
    fun lineWithoutPointsFallsBackToTheWholeLine() {
        val l = InkLine(InkBounds(0f, 0f, 50f, 20f), listOf(InkStroke(1, emptyList())))
        assertEquals(List(2) { l.bounds }, WordRegions.approximate(l, listOf("a", "b")))
    }

    @Test
    fun noWordsNoBoxes() {
        assertEquals(emptyList<InkBounds>(), WordRegions.approximate(line(stroke(1, 0f, 5f)), emptyList()))
    }

    @Test
    fun regionsJsonMatchesTheIndexFormat() {
        val json = WordRegions.toRegionsJson(
            listOf(
                RecognizedLine(
                    "Hello \"you\"", InkBounds(1f, 2f, 9f, 8f),
                    listOf(RecognizedWord("Hello", 1f, 2f, 4f, 8f), RecognizedWord("\"you\"", 5f, 2f, 9f, 8f)),
                ),
            ),
        )!!
        val array = Json.parseToJsonElement(json).jsonArray
        assertEquals(2, array.size)
        val first = array[0].jsonObject
        assertEquals("Hello", first.getValue("s").jsonPrimitive.content)
        assertEquals(1f, first.getValue("l").jsonPrimitive.content.toFloat(), 0f)
        assertEquals(2f, first.getValue("t").jsonPrimitive.content.toFloat(), 0f)
        assertEquals(4f, first.getValue("r").jsonPrimitive.content.toFloat(), 0f)
        assertEquals(8f, first.getValue("b").jsonPrimitive.content.toFloat(), 0f)
        assertEquals("\"you\"", array[1].jsonObject.getValue("s").jsonPrimitive.content)
    }

    @Test
    fun noWordsNoRegions() {
        assertNull(WordRegions.toRegionsJson(emptyList()))
    }
}
