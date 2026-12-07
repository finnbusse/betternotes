package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.ParagraphFormat
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan
import de.finnbusse.betternotes.feature.editor.canvas.saveForInspection
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bundled text faces: real weights/italics, one typeface per style, used by every text layout. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class TextFontsTest {
    @Before
    fun setUp() = TextFonts.install(ApplicationProvider.getApplicationContext())

    private fun sample(font: TextFont) = TextPayload(
        text = "${font.name.lowercase().replaceFirstChar { it.uppercase() }} – Calm notes, bold and italic\nFirst point\nSecond point",
        spans = listOf(TextSpan(font.name.length + 15, font.name.length + 19, bold = true), TextSpan(font.name.length + 24, font.name.length + 30, italic = true)),
        paragraphs = listOf(ParagraphFormat(font.name.length + 31, 200, list = 2)),
        font = font,
        fontSize = 18f,
    )

    private fun ink(bmp: Bitmap): Int {
        var n = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) if (Color.alpha(bmp.getPixel(x, y)) > 100) n++
        return n
    }

    private fun render(p: TextPayload, w: Float = 420f, scale: Float = 2f): Bitmap {
        val layout = RichText.layout(RichText.toSpannable(p), p, w)
        val bmp = Bitmap.createBitmap((w * scale).toInt(), ((layout.height + 2 * p.padding) * scale).toInt() + 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(scale, scale)
        canvas.translate(p.padding, p.padding)
        layout.draw(canvas)
        return bmp
    }

    @Test
    fun everyFontAndStyleIsABundledFace() {
        for (font in TextFont.entries) {
            val faces = listOf(false to false, true to false, false to true, true to true).map { (b, i) -> TextFonts.typeface(font, b, i) }
            faces.forEachIndexed { k, tf ->
                val key = TextFonts.keyOf(tf)
                assertNotNull("$font #$k is bundled", key)
                assertEquals(font, key!!.font)
            }
            assertEquals("cached", faces[0], TextFonts.typeface(font))
            assertNotSame(Typeface.SANS_SERIF, faces[0])
        }
    }

    @Test
    fun boldIsTheHeavierCutAndItalicDiffers() {
        for (font in TextFont.entries) {
            val regular = render(TextPayload(text = "Handwriting first", font = font, fontSize = 24f))
            val bold = render(TextPayload(text = "Handwriting first", font = font, fontSize = 24f, spans = listOf(TextSpan(0, 17, bold = true))))
            val italic = render(TextPayload(text = "Handwriting first", font = font, fontSize = 24f, spans = listOf(TextSpan(0, 17, italic = true))))
            assertTrue("$font bold is heavier", ink(bold) > ink(regular) * 1.15f)
            assertTrue("$font italic differs", !italic.sameAs(regular))
        }
    }

    @Test
    fun sampleSheet() {
        val parts = TextFont.entries.map { render(sample(it)) }
        val sheet = Bitmap.createBitmap(parts.maxOf { it.width }, parts.sumOf { it.height + 24 }, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        var y = 0f
        for (p in parts) {
            canvas.drawBitmap(p, 0f, y + 12f, null)
            y += p.height + 24
        }
        saveForInspection(sheet, "text_fonts_sample")
        assertTrue(ink(sheet) > 0)
    }
}
