package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.text.SpannableStringBuilder
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.ParagraphFormat
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan
import de.finnbusse.betternotes.feature.editor.canvas.SpanEdits
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class RenderLogicTest {

    @Test
    fun payloadSurvivesSpanRoundTrip() {
        val payload = TextPayload(
            text = "Hello bold world\nsecond line\nthird",
            spans = listOf(
                TextSpan(6, 10, bold = true),
                TextSpan(11, 16, italic = true, underline = true, color = 0xFFD9483B.toInt()),
                TextSpan(17, 23, size = 21f, highlight = 0xFFFFE14D.toInt()),
                TextSpan(29, 34, strike = true),
            ),
            paragraphs = listOf(ParagraphFormat(17, 28, align = 1, list = 2), ParagraphFormat(29, 34, list = 4)),
            fontSize = 14f,
            font = TextFont.SERIF,
            background = 0xFFFFF3B0.toInt(),
            cornerRadius = 10f,
            padding = 14f,
        )
        val back = RichText.toPayload(RichText.toSpannable(payload), payload)
        assertEquals(payload.text, back.text)
        assertEquals(payload.spans, back.spans)
        assertEquals(payload.paragraphs, back.paragraphs)
        assertEquals(payload.font, back.font)
        assertEquals(payload.background, back.background)
    }

    @Test
    fun highlighterKeepsTextUnderItLegibleOnEveryPaper() {
        val yellow = 0xFFFFE14D.toInt()
        fun diff(a: Int, b: Int) = Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.green(a) - Color.green(b)) + Math.abs(Color.blue(a) - Color.blue(b))
        for (paper in PaperColors.all) {
            for (text in listOf(0xFF1F1F1F.toInt(), Color.WHITE)) {
                if (diff(paper, text) < 120) continue
                // pixel 0 is paper, pixel 1 is a text pixel; the opaque highlighter tile covers both
                val page = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
                page.setPixel(0, 0, paper)
                page.setPixel(1, 0, text)
                val tile = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(yellow) }
                val paint = android.graphics.Paint().also { InkGeometry.highlighterBlend(it, paper) }
                Canvas(page).drawBitmap(tile, 0f, 0f, paint)
                val after = diff(page.getPixel(0, 0), page.getPixel(1, 0))
                assertTrue(
                    "paper ${Integer.toHexString(paper)} text ${Integer.toHexString(text)}: contrast ${diff(paper, text)} -> $after",
                    after >= diff(paper, text) / 2,
                )
            }
        }
    }

    @Test
    fun adjacentEqualStylesMerge() {
        val sb = SpannableStringBuilder("abcdef")
        SpanEdits.set(sb, 0, 3, SpanEdits.Prop.BOLD, true)
        SpanEdits.set(sb, 3, 6, SpanEdits.Prop.BOLD, true)
        val p = RichText.toPayload(sb, TextPayload())
        assertEquals(listOf(TextSpan(0, 6, bold = true)), p.spans)
    }

    @Test
    fun removingStyleSplitsSpans() {
        val sb = SpannableStringBuilder("abcdefgh")
        SpanEdits.set(sb, 0, 8, SpanEdits.Prop.BOLD, true)
        SpanEdits.set(sb, 2, 5, SpanEdits.Prop.BOLD, null)
        SpanEdits.set(sb, 1, 3, SpanEdits.Prop.COLOR, Color.RED)
        val p = RichText.toPayload(sb, TextPayload())
        assertEquals(
            listOf(
                TextSpan(0, 1, bold = true),
                TextSpan(1, 2, bold = true, color = Color.RED),
                TextSpan(2, 3, color = Color.RED),
                TextSpan(5, 8, bold = true),
            ),
            p.spans,
        )
        assertTrue(SpanEdits.all(sb, 5, 8, SpanEdits.Prop.BOLD, 14f))
        assertFalse(SpanEdits.all(sb, 4, 8, SpanEdits.Prop.BOLD, 14f))
    }

    @Test
    fun numberedListsAreRenumbered() {
        val payload = TextPayload(
            text = "a\nb\nc\nd",
            paragraphs = listOf(ParagraphFormat(0, 1, list = 2), ParagraphFormat(2, 3, list = 2), ParagraphFormat(6, 7, list = 2)),
        )
        val sp = RichText.toSpannable(payload)
        val numbers = sp.getSpans(0, sp.length, ListMarkerSpan::class.java).sortedBy { sp.getSpanStart(it) }.map { it.number }
        assertEquals(listOf(1, 2, 1), numbers)
    }

    @Test
    fun layoutHeightGrowsWithText() {
        val short = TextPayload(text = "One line")
        val long = TextPayload(text = "A much longer text that certainly wraps over several lines in a narrow box of text")
        val hShort = RichText.measuredHeight(RichText.layout(RichText.toSpannable(short), short, 120f), short)
        val hLong = RichText.measuredHeight(RichText.layout(RichText.toSpannable(long), long, 120f), long)
        assertTrue(hLong > hShort * 2)
    }

    @Test
    fun outlinesParseLittleEndian() {
        val buf = ByteBuffer.allocate(4 + 8 + 4 + 3 * 8).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(1)
        buf.putInt(0xFF102030.toInt()); buf.putInt(1)
        buf.putInt(3)
        buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(10f); buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(10f)
        val strokes = InkGeometry.parseOutlines(buf.array())
        assertEquals(1, strokes.size)
        assertEquals(0xFF102030.toInt(), strokes[0].argb)
        val b = RectF()
        @Suppress("DEPRECATION")
        strokes[0].path.computeBounds(b, true)
        assertEquals(10f, b.right, 1e-4f)
        // truncated input is tolerated
        assertTrue(InkGeometry.parseOutlines(buf.array().copyOf(10)).isEmpty())
    }

    @Test
    fun wetContoursAppend() {
        val data = floatArrayOf(1f, 1f, 1f, 3f, 0f, 0f, 5f, 0f, 0f, 5f, 2f, 1f, 1f, 2f, 2f)
        val path = Path()
        // header [reset, frozen, tail] then contours
        val end = InkGeometry.appendContours(data, 3, 2, path)
        assertEquals(data.size, end)
        assertEquals(-1, InkGeometry.appendContours(floatArrayOf(5f, 1f), 0, 1, Path()))
    }

    /** Renders every paper template on light and dark paper into one sheet for visual review. */
    @Test
    fun paperTemplatesSheet() {
        val templates = PaperTemplate.entries
        val cellW = 300
        val cellH = 400
        val sheet = Bitmap.createBitmap(cellW * templates.size, cellH * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(0xFFE9E6DF.toInt())
        val painter = PaperPainter()
        val scale = cellW / 595f
        for ((i, t) in templates.withIndex()) {
            for ((row, color) in listOf(PaperColors.IVORY, PaperColors.SLATE).withIndex()) {
                canvas.save()
                canvas.translate(i * cellW + 0f, row * cellH + 0f)
                canvas.scale(scale * 0.96f, scale * 0.96f)
                painter.draw(canvas, t, t.defaultSpacing, color, 595f, 842f, 0f, 0f, 595f, 842f, scale)
                canvas.restore()
            }
        }
        // something was drawn on the ruled page besides the paper colour
        val ruled = templates.indexOf(PaperTemplate.RULED)
        var differs = false
        for (y in 0 until cellH - 10) if (sheet.getPixel(ruled * cellW + 100, y) != sheet.getPixel(ruled * cellW + 100, 2)) differs = true
        assertTrue(differs)
        val out = File("build/outputs/roborazzi/canvas_paper_templates.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
