package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** What is printed on the page for a while: its colours, whole dashes, and handles that grow. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageGuideTest {
    private fun paper(width: Int, height: Int, color: Int, draw: (Canvas) -> Unit): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.eraseColor(color); draw(Canvas(it)) }

    @Test
    fun theColoursFollowThePaper() {
        for (paper in PaperColors.all) {
            val dark = paper == PaperColors.SLATE || paper == PaperColors.INK
            assertEquals(if (dark) 0xFFF1EFEA.toInt() else 0xFF1C1B19.toInt(), PageGuide.color(paper))
            assertEquals(if (dark) 0xFFF1EFEA.toInt() else 0xFFFFFFFF.toInt(), PageGuide.handleFill(paper))
        }
        assertEquals(0x991C1B19.toInt(), PageGuide.faded(PageGuide.ON_LIGHT, 0.6f))
        assertEquals("a spring may swing beyond 1", PageGuide.ON_LIGHT, PageGuide.faded(PageGuide.ON_LIGHT, 1.08f))
        assertEquals(0x001C1B19, PageGuide.faded(PageGuide.ON_LIGHT, -0.1f))
    }

    @Test
    fun aDashedGuideHasOnlyWholeDashes() {
        assertEquals(listOf(0, 0, 1, 1, 2, 2, 126), listOf(0f, 5.9f, 6f, 15.9f, 16f, 25.9f, 1256f).map(DashedGuide::dashes))
        assertEquals(1256f, DashedGuide.drawnLength(1256f), 0f)
        assertEquals(1246f, DashedGuide.drawnLength(1255f), 0f)
        assertEquals(0f, DashedGuide.drawnLength(3f), 0f)

        for (density in floatArrayOf(1f, 2f, 2.625f)) {
            val wide = (300 * density).toInt()
            val bmp = paper(wide, 20, Color.WHITE) { DashedGuide(density).draw(it, 0f, 10f, wide.toFloat(), 10f, PageGuide.ON_LIGHT) }
            var dashes = 0
            var last = -2
            for (x in 0 until wide) {
                val on = Color.red(bmp.getPixel(x, 10)) < 250
                if (on && last < x - 1) dashes++
                if (on) last = x
            }
            assertEquals("$density", 30, dashes)
            assertEquals("the last dash is whole", 296 * density, last + 1f, 1f)
        }
    }

    @Test
    fun handlesGrowInTheHand() {
        assertEquals(5.5f, PageHandle.radius(PageHandle.REST_DP, 0f), 0f)
        assertEquals(8f, PageHandle.radius(PageHandle.REST_DP, 1f), 0f)
        assertEquals(5f, PageHandle.radius(PageHandle.POINT_REST_DP, 0f), 0f)
        assertEquals(8f, PageHandle.radius(PageHandle.POINT_REST_DP, 1f), 0f)
        // as wide as its ring reaches, on both papers
        for (color in listOf(PaperColors.WHITE, PaperColors.INK)) for ((held, across) in listOf(0f to 12.5f, 1f to 17.5f)) {
            val bmp = paper(160, 160, color) { PageHandle(4f).draw(it, 80f, 80f, color, held) }
            val seen = (0 until 160).count { bmp.getPixel(it, 80).let { p -> abs(Color.red(p) - Color.red(color)) > 100 || (color == PaperColors.WHITE && it in 60..100) } }
            assertEquals("$held", across * 4, maxOf(seen, if (color == PaperColors.WHITE) reach(bmp) else 0).toFloat(), 1.5f)
        }
        // the inside is the paper's own white, also on ivory
        val ivory = paper(80, 80, PaperColors.IVORY) { PageHandle(2f).draw(it, 40f, 40f, PaperColors.IVORY, 0f) }
        assertEquals(Color.WHITE, ivory.getPixel(40, 40))
    }

    /** From the first to the last pixel of the middle row that is not the paper. */
    private fun reach(bmp: Bitmap): Int {
        val row = (0 until bmp.width).filter { Color.red(bmp.getPixel(it, bmp.height / 2)) < 128 }
        return row.last() - row.first() + 1
    }

    @Test
    fun growingComesToRest() {
        val look = HeldLook()
        assertFalse("nothing to do", look.step(0.008f))
        look.held = true
        var frames = 0
        var highest = 0f
        while (look.step(1f / 120f)) {
            frames++
            highest = maxOf(highest, look.value)
            assertTrue("it ends", frames < 120)
        }
        assertEquals(1f, look.value, 0f)
        assertTrue("$frames frames", frames in 20..70)
        assertTrue("a little too large on the way: $highest", highest in 1.03f..1.12f)
        assertFalse("and rests", look.step(1f / 120f))
        look.held = false
        look.step(1f / 120f)
        assertTrue(look.value < 1f)
    }

    @Test
    fun withoutAnimationsItIsThereAtOnce() {
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        val set = android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        set.invoke(null, 0f)
        try {
            val look = HeldLook()
            look.held = true
            assertEquals(1f, look.value, 0f)
            assertFalse(look.step(1f / 120f))
        } finally {
            set.invoke(null, 1f)
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    /** For looking at: axes with their handles, a tangent and a dashed guide, two px per dp. */
    @Test
    fun pictures() {
        val papers = listOf(PaperColors.WHITE, PaperColors.IVORY, PaperColors.SLATE, PaperColors.INK)
        val d = 2f
        val w = 300
        val h = 220
        val sheet = Bitmap.createBitmap((w * 2 * d).toInt(), (h * 2 * d).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        val guide = DashedGuide(d)
        val handle = PageHandle(d)
        papers.forEachIndexed { i, paper ->
            canvas.save()
            canvas.translate(i % 2 * w * d, i / 2 * h * d)
            canvas.clipRect(0f, 0f, w * d, h * d)
            canvas.save()
            canvas.scale(d * 2.1f, d * 2.1f)
            PaperPainter().draw(canvas, PaperTemplate.GRID, 14.17f, paper, 595f, 842f, 0f, 0f, 150f, 110f, d * 2.1f)
            canvas.restore()
            val color = PageGuide.color(paper)
            guide.draw(canvas, 16 * d, 40 * d, (w - 16) * d, 40 * d, color)
            guide.draw(canvas, 16 * d, 60 * d, (w - 16) * d, 80 * d, color, alpha = 0.5f)
            listOf(0f, 0.5f, 1f, 1.08f).forEachIndexed { k, held ->
                handle.draw(canvas, (40 + 50 * k) * d, 120 * d, paper, held)
                handle.drawPoint(canvas, (40 + 50 * k) * d, 170 * d, if (PaperColors.isDark(paper)) 0xFF8FA0FF.toInt() else 0xFF2B45C9.toInt(), paper, held)
            }
            handle.draw(canvas, 240 * d, 120 * d, paper, 0f, alpha = 0.4f)
            handle.drawPoint(canvas, 240 * d, 170 * d, 0xFFD9483B.toInt(), paper, 1f, alpha = 0.4f)
            canvas.restore()
        }
        val out = File("build/outputs/roborazzi").apply { mkdirs() }.resolve("kit_page_guide.png")
        out.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(out.length() > 0)
    }
}
