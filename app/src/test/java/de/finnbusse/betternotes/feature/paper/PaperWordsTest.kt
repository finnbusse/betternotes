package de.finnbusse.betternotes.feature.paper

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import de.finnbusse.betternotes.core.model.Lengths
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "de")
class PaperWordsTest {
    private val words by lazy { PaperWords(ApplicationProvider.getApplicationContext<Context>().resources) }
    private val standards = PaperStandards()
    private fun mm(value: Float) = Lengths.ofMillimetres(value)
    private fun String.plain() = replace('\u00A0', ' ')

    @Test
    fun aPaperInWords() {
        assertEquals("Liniert mit Rand, 9 mm, A4", words.summary(standards.chosen()).plain())
        assertEquals("Blanko, A4", words.summary(standards.copy(pattern = PaperPattern.BLANK).chosen()).plain())
        val drawing = standards.copy(pattern = PaperPattern.SQUARED, margin = false, width = PaperSize.A3.height, height = PaperSize.A3.width).withDistance(PaperPattern.SQUARED, mm(7.5f))
        assertEquals("ohne Rand, 7,5 mm, A3 quer", words.details(drawing.chosen()).plain())
        assertEquals("200 × 260 mm", words.format(mm(200f), mm(260f)).plain())
        assertEquals("a size in whole points is rounded", "210 × 210,1 mm", words.format(PaperSize.A4.width, mm(210.1f)).plain())
        assertEquals("a whiteboard has neither margin nor format", "5 mm", words.details(standards.chosen(board = true)).plain())
    }

    @Test
    fun onlyWhatIsOtherwiseIsSaid() {
        val usual = standards.chosen()
        assertEquals("", words.differences(usual, usual))
        assertEquals("the colour is seen", "", words.differences(standards.withSide(true, false).chosen(), usual))
        val other = standards.copy(margin = false, width = PaperSize.A5.height, height = PaperSize.A5.width).withDistance(PaperPattern.LINED, mm(7.5f)).chosen()
        assertEquals("Ohne Rand, 7,5 mm, A5 quer", words.differences(other, usual).plain())
    }

    /** About a tenth of what is usual, as round as people count: the steps meet round values also from a crooked one. */
    @Test
    fun aStepIsRound() {
        val range = mm(1f)..mm(70f)
        fun steps(pattern: PaperPattern, from: Float, up: Boolean) = Lengths.toMillimetres(LengthSteps.next(mm(from), pattern.distance, up, range))
        assertEquals(10f, steps(PaperPattern.LINED, 9f, up = true), 0.01f)
        assertEquals(5.5f, steps(PaperPattern.SQUARED, 5f, up = true), 0.01f)
        assertEquals(5f, steps(PaperPattern.SQUARED, 5.3f, up = false), 0.01f)
        assertEquals(1.8f, steps(PaperPattern.MUSIC, 2f, up = false), 0.01f)
        assertEquals("not beyond the end", 70f, steps(PaperPattern.LINED, 69.8f, up = true), 0.01f)
    }

    /** A few lines are seen however wide they are, and the usual ones stay at the scale of the others. */
    @Test
    fun wideLinesAreStillLines() {
        val usual = standards.chosen()
        val near = commonScale(listOf(usual), 49.dp, 2f)
        assertEquals(near, lineScale(usual, near, 49.dp, 69.dp), 0f)
        val wide = standards.copy(width = PaperSize.A3.height, height = PaperSize.A3.width).withDistance(PaperPattern.LINED, mm(15f)).chosen()
        val scale = lineScale(wide, commonScale(listOf(wide, usual), 49.dp, 2f), 49.dp, 35.dp)
        assertTrue("four of them", PaperGeometry.ruledTop(wide.spacing) + 3 * wide.spacing < 35 / scale)
        assertTrue("not smaller than the whole sheet", scale >= 49 / wide.width)
    }

    /** The part of an own paper in a tile has the shape of the tile, from its head and its left edge on. */
    @Test
    fun aPictureIsNotPulledOutOfShape() {
        val tile = Size(76f, 56f)
        assertEquals(IntSize(1000, 737), headOf(1000, 1414, tile))
        assertEquals(IntSize(271, 200), headOf(1000, 200, tile))
        assertEquals("the whole sheet", IntSize(1000, 1414), headOf(1000, 1414, Size(100f, 141.4f)))
    }

    @Test
    fun eachSideKeepsItsTone() {
        val sand = standards.withTone(PaperColors.SAND, board = false)
        val dark = sand.withSide(true, board = false)
        assertEquals(PaperColors.SLATE, dark.chosen().paperColor)
        assertEquals(PaperColors.SAND, dark.withTone(PaperColors.INK, false).withSide(false, false).chosen().paperColor)
        val board = sand.withSide(true, board = true)
        assertTrue("a whiteboard changes nothing about notebooks", !board.dark && PaperColors.isDark(board.chosen(board = true).paperColor))
    }

    @Test
    fun theRowsOfDotsAreFull() {
        assertEquals(10, dotsPerRow(10, 345.dp, 24.dp, 33.dp))
        assertEquals("a narrow phone", 5, dotsPerRow(10, 312.dp, 24.dp, 33.dp))
        assertEquals("a tablet", 10, dotsPerRow(10, 592.dp, 24.dp, 33.dp))
        assertEquals("the panel beside the pages", 4, dotsPerRow(8, 268.dp, 30.dp, 40.dp))
        assertEquals(8, dotsPerRow(8, 376.dp, 39.dp, 48.dp))
        assertEquals("a finger needs the room of 48 dp", 4, dotsPerRow(8, 364.dp, 39.dp, 48.dp))
    }
}
