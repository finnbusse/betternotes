package de.finnbusse.betternotes.feature.editor.graph

import de.finnbusse.betternotes.feature.editor.canvas.InkMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lines of what is written, found in a map of a page whose squares are 2 pt wide. */
class InkRowsTest {
    private val map = InkMap(100, 120, 2f)

    /** Ink from the row of squares [from] to before [to], [wide] squares of it in each. */
    private fun ink(from: Int, to: Int, wide: Int = 40, left: Int = 10) {
        for (y in from until to) map.ink.fill(-1, y * map.width + left, y * map.width + left + wide)
    }

    private fun rows() = InkRows.of(map).map { it.top to it.bottom }

    @Test
    fun wherePaperIsBetweenThemOneLineEndsAndTheNextBegins() {
        assertTrue("an empty page has none", rows().isEmpty())
        ink(10, 20)
        ink(23, 30)
        // in the same row, far to the right
        ink(12, 19, wide = 8, left = 85)
        assertEquals(listOf(20f to 40f, 46f to 60f), rows())
    }

    /** The tail of a g reaches into the b below it: there is little ink where they meet, and none of the two is taken for the other. */
    @Test
    fun linesThatReachIntoEachOtherArePartedWhereTheLeastInkIs() {
        ink(10, 21)
        ink(21, 24, wide = 3)
        ink(24, 35)
        val (first, second) = rows()
        assertEquals(20f, first.first)
        assertTrue("$first", first.second in 42f..48f)
        assertTrue("$second", second.first in first.second..50f)
        assertEquals(70f, second.second)
        assertEquals(2, rows().size)
    }

    /** A heading and a date at the other end of the line are two; between the letters of a word there is less. */
    @Test
    fun whatStandsFarApartIsNotOneWord() {
        ink(10, 20, wide = 6, left = 10)
        ink(12, 18, wide = 5, left = 20)
        ink(12, 19, wide = 8, left = 85)
        assertEquals(listOf(Reach(20f, 50f), Reach(170f, 186f)), InkRows.of(map).single().words)
    }

    @Test
    fun aPictureIsNotCutIntoLines() {
        ink(10, 90)
        assertEquals(listOf(20f to 180f), rows())
    }

    @Test
    fun aSpeckIsNoLine() {
        ink(10, 11, wide = 1)
        ink(40, 50)
        assertEquals(listOf(80f to 100f), rows())
    }
}
