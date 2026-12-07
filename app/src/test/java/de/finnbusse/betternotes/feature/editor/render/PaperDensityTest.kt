package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.pow

/**
 * Rulings must never beat against the pixel grid: infinite boards switch to coarser levels when
 * zooming out, finite pages fade their rulings before they get too dense.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class PaperDensityTest {
    private val painter = PaperPainter()

    /** A board of [w] x [h] px at [zoom] on a display of [density] px per dp; its origin sits in the middle of the bitmap. */
    private fun board(
        template: PaperTemplate, zoom: Float, density: Float = 2f,
        w: Int = 640, h: Int = 400, color: Int = PaperColors.WHITE, adaptive: Boolean = true,
    ): Bitmap {
        val scale = zoom * density
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(w / 2f, h / 2f)
        canvas.scale(scale, scale)
        val halfW = w / 2f / scale
        val halfH = h / 2f / scale
        painter.draw(canvas, template, template.defaultSpacing, color, 0f, 0f, -halfW, -halfH, halfW, halfH, scale, adaptive = adaptive, density = density)
        return bmp
    }

    /** Centres (px) of the runs of non-paper pixels along the row [y]. */
    private fun marks(bmp: Bitmap, y: Int, paper: Int = PaperColors.WHITE): List<Float> {
        val out = ArrayList<Float>()
        var start = -1
        for (x in 0..bmp.width) {
            val ink = x < bmp.width && bmp.getPixel(x, y) != paper
            if (ink && start < 0) start = x
            if (!ink && start >= 0) {
                out += (start + x - 1) / 2f
                start = -1
            }
        }
        return out
    }

    private fun minGap(marks: List<Float>): Float = marks.zipWithNext { a, b -> b - a }.minOrNull() ?: Float.MAX_VALUE

    @Test
    fun levelKeepsRulingsApartAndWeightsMeetAtTheSwitch() {
        val spacing = 14.17f
        for (density in listOf(1f, 1.5f, 2f, 3f)) {
            val limit = PaperGeometry.lodSpacing(density)
            assertTrue(limit >= PaperGeometry.LOD_MIN_SCREEN_SPACING)
            var scale = 0.02f
            while (scale < 40f) {
                val level = PaperGeometry.lodLevel(spacing, scale, limit)
                val px = spacing * (1 shl level) * scale
                assertTrue("scale $scale", px >= limit)
                if (level > 0) assertTrue("scale $scale", px < 2f * limit + 1e-3f)
                scale *= 1.07f
            }
            // just before a level is dropped it has faded out completely, and the level that takes over is at full weight
            val switch = limit / spacing
            assertEquals(0, PaperGeometry.lodLevel(spacing, switch * 1.001f, limit))
            assertEquals(1, PaperGeometry.lodLevel(spacing, switch * 0.999f, limit))
            assertEquals(0f, PaperGeometry.lodWeight(spacing, switch * 1.001f, limit), 0.01f)
            assertEquals(1f, PaperGeometry.lodWeight(spacing * 2f, switch * 0.999f, limit), 0f)
            // at 100 % (1 pt = 1 dp) every display shows only the real ruling, for every template
            for (template in PaperTemplate.entries) {
                val real = if (template == PaperTemplate.GRAPH_MM) template.defaultSpacing * 10f else template.defaultSpacing
                if (real <= 0f || template == PaperTemplate.MUSIC) continue
                assertEquals("$template at density $density", 0, PaperGeometry.lodLevel(real, density, limit))
                assertEquals("$template at density $density", 1f, PaperGeometry.lodWeight(real, density, limit), 0f)
            }
        }
    }

    @Test
    fun boardRulingsNeverGetDenserThanTheLimit() {
        for (template in listOf(PaperTemplate.GRID, PaperTemplate.DOTTED, PaperTemplate.GRAPH_MM)) {
            for (zoom in listOf(1f, 0.7f, 0.5f, 0.33f, 0.16f, 0.1f)) {
                for (density in listOf(1f, 2f, 3f)) {
                    // 1 mm and 5 mm lines of graph paper fade instead of thinning out; they are gone below 3.5 px
                    if (template == PaperTemplate.GRAPH_MM && template.defaultSpacing * 5f * zoom * density >= PaperGeometry.MIN_SCREEN_SPACING) continue
                    val bmp = board(template, zoom, density)
                    val gap = minGap(marks(bmp, bmp.height / 2))
                    assertTrue("$template zoom $zoom density $density: gap $gap", gap >= PaperGeometry.lodSpacing(density) - 1.5f)
                }
            }
        }
    }

    @Test
    fun boardAtNormalZoomIsUnchanged() {
        // 100 % on a 2x tablet: every grid line, 14.17 pt apart, all in the same tone
        val bmp = board(PaperTemplate.GRID, 1f)
        val row = 7 // between two horizontal lines
        val marks = marks(bmp, row)
        assertTrue(marks.size > 15)
        for ((a, b) in marks.zipWithNext()) assertEquals(28.34f, b - a, 1.01f)
        val plain = board(PaperTemplate.GRID, 1f, adaptive = false)
        for (x in 0 until bmp.width) assertEquals(plain.getPixel(x, row), bmp.getPixel(x, row))
    }

    @Test
    fun zoomedOutBoardShowsACoarserLevelOfTheSameGrid() {
        // 16 % on a 2x tablet: the real grid would be 4.5 px apart; every fourth line remains (18.1 px)
        val bmp = board(PaperTemplate.GRID, 0.16f)
        val marks = marks(bmp, 3)
        assertTrue(marks.size >= 30)
        for ((a, b) in marks.zipWithNext()) assertEquals(14.17f * 4f * 0.32f, b - a, 1.01f)
        // the levels share the lines through the origin, so nothing slides while zooming
        assertTrue(marks.any { abs(it - bmp.width / 2f) <= 1f })
    }

    @Test
    fun ruledBoardContinuesAboveTheOrigin() {
        val bmp = board(PaperTemplate.RULED, 1f)
        val lines = (0 until bmp.height).count { bmp.getPixel(11, it) != PaperColors.WHITE }
        val upper = (0 until bmp.height / 2 - 4).count { bmp.getPixel(11, it) != PaperColors.WHITE }
        assertTrue(lines > 0)
        assertTrue("lines above the origin: $upper", upper >= 3)
    }

    @Test
    fun vectorOutputKeepsTheRealRuling() {
        // PDF export: no pixel grid, so nothing is thinned out or faded
        val bmp = board(PaperTemplate.GRID, 0.3f, adaptive = false)
        val marks = marks(bmp, 2)
        assertEquals(14.17f * 0.6f, (marks.last() - marks.first()) / (marks.size - 1), 0.2f)
    }

    @Test
    fun pageRulingsFadeBeforeTheyVanish() {
        assertEquals(1f, PaperGeometry.densityAlpha(PaperGeometry.FADE_SCREEN_SPACING), 0f)
        assertEquals(1f, PaperGeometry.densityAlpha(40f), 0f)
        assertEquals(0f, PaperGeometry.densityAlpha(PaperGeometry.MIN_SCREEN_SPACING), 0f)
        var last = 0f
        var px = PaperGeometry.MIN_SCREEN_SPACING
        while (px <= PaperGeometry.FADE_SCREEN_SPACING) {
            val a = PaperGeometry.densityAlpha(px)
            assertTrue(a >= last)
            last = a
            px += 0.1f
        }
        // a finite grid page keeps its real ruling (pages are paper, not a board) but draws it lighter
        fun page(scale: Float): Bitmap {
            val bmp = Bitmap.createBitmap((595 * scale).toInt(), (842 * scale).toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(scale, scale)
            painter.draw(canvas, PaperTemplate.GRID, 14.17f, PaperColors.WHITE, 595f, 842f, 0f, 0f, 595f, 842f, scale)
            return bmp
        }
        fun darkest(bmp: Bitmap): Int = (0 until bmp.width).minOf { bmp.getPixel(it, bmp.height / 2 + 3) and 0xFF }
        val normal = darkest(page(0.6f)) // 8.5 px
        val dense = darkest(page(0.32f)) // 4.5 px
        val gone = darkest(page(0.2f)) // 2.8 px
        assertTrue("normal $normal dense $dense", dense > normal + 6)
        assertEquals(255, gone)
    }

    /** Boards of every template from 100 % down to 10 % (2x tablet), light and dark, for visual review. */
    @Test
    fun boardZoomSheet() {
        val templates = listOf(PaperTemplate.DOTTED, PaperTemplate.GRID, PaperTemplate.RULED, PaperTemplate.ISOMETRIC, PaperTemplate.GRAPH_MM, PaperTemplate.MUSIC)
        val zooms = listOf(1f, 0.6f, 0.4f, 0.25f, 0.16f, 0.1f)
        val cellW = 360
        val cellH = 240
        val gap = 8
        val sheet = Bitmap.createBitmap((cellW + gap) * zooms.size + gap, (cellH + gap) * templates.size * 2 + gap, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(0xFF8A8A8A.toInt())
        for ((half, color) in listOf(PaperColors.WHITE, PaperColors.SLATE).withIndex()) {
            for ((row, template) in templates.withIndex()) {
                for ((col, zoom) in zooms.withIndex()) {
                    val cell = board(template, zoom, 2f, cellW, cellH, color)
                    canvas.drawBitmap(cell, gap + col * (cellW + gap).toFloat(), gap + (half * templates.size + row) * (cellH + gap).toFloat(), null)
                }
            }
        }
        val out = File("build/outputs/roborazzi/canvas_board_zoom_levels.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // a continuous zoom never changes the average tone of the paper abruptly (no popping levels)
        var previous = -1.0
        var zoom = 1.0
        while (zoom > 0.1) {
            val bmp = board(PaperTemplate.GRID, zoom.toFloat(), 2f, 420, 420)
            var sum = 0L
            for (y in 0 until bmp.height step 2) for (x in 0 until bmp.width step 2) sum += bmp.getPixel(x, y) and 0xFF
            val mean = sum / (210.0 * 210.0)
            if (previous >= 0) assertTrue("tone jumps at zoom $zoom: $previous -> $mean", abs(mean - previous) < 2.5)
            previous = mean
            zoom *= 0.5.pow(1.0 / 12)
        }
    }
}
