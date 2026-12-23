package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.TextPaint
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ParagraphFormat
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan
import de.finnbusse.betternotes.testing.testContainer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The display-time rule for ink and text on a paper: the engine's tiles follow exactly
 * [InkContrast.forPaper], and text is drawn by it without its stored colours changing.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkOnPaperTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "bn-ink-paper-${System.nanoTime()}")
    private var page = 0L
    private lateinit var app: AppContainer

    @Before
    fun setUp() {
        dir.mkdirs()
        app = testContainer()
        TextFonts.install(app.context)
    }

    @After
    fun tearDown() {
        if (page != 0L) NativeEngine.pageClose(page)
        dir.deleteRecursively()
        app.db.close()
    }

    private val papers = PaperColors.all + listOf(
        0xFF000000.toInt(), 0xFF6D6D6D.toInt(), 0xFF6E6E6E.toInt(), 0xFF808080.toInt(), 0xFF9A9A9A.toInt(),
        0xFF0B1F4A.toInt(), 0xFF3A2A12.toInt(), 0xFFFFE14D.toInt(), 0xFF7F00FF.toInt(), 0x00123456,
    )

    @Test
    fun engineTilesShowEveryInkExactlyAsTheRuleSays() {
        // every grey, the edges of what counts as neutral, some colours; opaque and translucent
        val inks = ArrayList<Int>()
        for (v in 0..255) inks += Color.rgb(v, v, v)
        for (v in intArrayOf(0, 20, 60, 110, 128, 180, 200)) {
            inks += Color.rgb(v, v, v + 36); inks += Color.rgb(v, v, v + 37)
            inks += Color.rgb(v + 36, v, v); inks += Color.rgb(v + 37, v + 1, v); inks += Color.rgb(v + 18, v + 36, v)
        }
        inks += listOf(0xFFD9483B.toInt(), 0xFF1B4FD8.toInt(), 0xFF1E8E5A.toInt(), 0xFF0B1F4A.toInt(), 0xFF141E3C.toInt())
        page = NativeEngine.pageOpen(File(dir, "sweep.bnp").path)
        val dirty = FloatArray(4)
        val cell = 12f
        inks.forEachIndexed { i, ink ->
            val x = i * cell
            val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_FELT, ink, 8f, 0f, 0, 0L)
            NativeEngine.strokeAdd(s, floatArrayOf(x + 2f, 8f, 0.5f, 0f, 0f, x + 6f, 8f, 0.5f, 0f, 8f, x + 10f, 8f, 0.5f, 0f, 16f), 3, null, 0)
            assertTrue(NativeEngine.strokeEnd(s, dirty) != 0L)
        }
        val w = (inks.size * cell).toInt()
        val h = 16
        val buffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        fun tile(flags: Int): IntArray {
            buffer.clear()
            assertEquals(1, NativeEngine.renderTile(page, NativeEngine.LAYER_INK, 0f, 0f, 1f, w, h, buffer, flags))
            // the centre pixel of every stroke: opaque, so premultiplied RGBA is the colour itself
            return IntArray(inks.size) { i ->
                val at = (8 * w + (i * cell + 6f).toInt()) * 4
                Color.argb(buffer.get(at + 3).toInt() and 0xFF, buffer.get(at).toInt() and 0xFF, buffer.get(at + 1).toInt() and 0xFF, buffer.get(at + 2).toInt() and 0xFF)
            }
        }
        assertEquals("stored colours without a paper", inks, tile(0).toList())
        for (paper in papers) {
            val shown = tile(NativeEngine.renderPaper(paper))
            for (i in inks.indices) {
                assertEquals("ink %08X on paper %08X".format(inks[i], paper), "%08X".format(InkContrast.forPaper(inks[i], paper)), "%08X".format(shown[i]))
            }
            assertEquals(shown.toList(), tile(InkContrast.renderFlags(paper or 0xFF000000.toInt())).toList())
        }
        // The paper travels in the flags next to the other bits and never reaches the stored page.
        assertEquals(NativeEngine.RENDER_PAPER or (0x16181C shl 8), NativeEngine.renderPaper(PaperColors.INK))
        assertEquals(NativeEngine.renderPaper(PaperColors.INK), InkContrast.renderFlags(PaperColors.INK))
        assertEquals(0, InkContrast.renderFlags(InkContrast.AS_STORED))
        assertEquals(tile(NativeEngine.renderPaper(PaperColors.INK)).toList(), tile(NativeEngine.renderPaper(PaperColors.INK) or NativeEngine.RENDER_SKIP_SELECTED).toList())
        assertEquals(inks, tile(NativeEngine.RENDER_SKIP_SELECTED).toList())
    }

    @Test
    fun selectionSpriteShowsLiftedInkLikeTheTiles() {
        page = NativeEngine.pageOpen(File(dir, "sprite.bnp").path)
        val dirty = FloatArray(4)
        fun line(brush: Int, argb: Int, y: Float): Long {
            val s = NativeEngine.strokeBegin(page, brush, argb, 8f, 0f, 0, 0L)
            NativeEngine.strokeAdd(s, floatArrayOf(10f, y, 0.5f, 0f, 0f, 60f, y, 0.5f, 0f, 8f, 110f, y, 0.5f, 0f, 16f), 3, null, 0)
            return NativeEngine.strokeEnd(s, dirty)
        }
        val black = line(NativeEngine.BRUSH_FELT, 0xFF1F1F1F.toInt(), 12f)
        val red = line(NativeEngine.BRUSH_FELT, 0xFFD9483B.toInt(), 30f)
        val marker = line(NativeEngine.BRUSH_HIGHLIGHTER, 0xFF202020.toInt(), 50f)
        assertEquals(3, NativeEngine.selectIds(page, longArrayOf(black, red, marker), dirty))
        val w = 120
        val h = 64
        fun pixels(render: (ByteBuffer) -> Int): (Int, Int) -> Int {
            val buffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            assertEquals(1, render(buffer))
            return { x, y -> val at = (y * w + x) * 4; Color.argb(buffer.get(at + 3).toInt() and 0xFF, buffer.get(at).toInt() and 0xFF, buffer.get(at + 1).toInt() and 0xFF, buffer.get(at + 2).toInt() and 0xFF) }
        }
        val stored = pixels { NativeEngine.renderSelection(page, 0f, 0f, 1f, w, h, it) }
        val asStored = pixels { NativeEngine.renderSelectionOn(page, 0f, 0f, 1f, w, h, it, 0) }
        val onDark = pixels { NativeEngine.renderSelectionOn(page, 0f, 0f, 1f, w, h, it, NativeEngine.renderPaper(PaperColors.INK)) }
        val onLight = pixels { NativeEngine.renderSelectionOn(page, 0f, 0f, 1f, w, h, it, NativeEngine.renderPaper(PaperColors.WHITE)) }
        assertEquals(0xFF1F1F1F.toInt(), stored(60, 12))
        assertEquals(0xFF1F1F1F.toInt(), asStored(60, 12))
        assertEquals(InkContrast.ON_DARK, onDark(60, 12))
        assertEquals(0xFF1F1F1F.toInt(), onLight(60, 12))
        for (sprite in listOf(stored, asStored, onDark, onLight)) {
            assertEquals(0xFFD9483B.toInt(), sprite(60, 30))
            assertEquals("the highlighter of a selection is the stored one at half opacity", stored(60, 50), sprite(60, 50))
        }
        assertEquals(128, Color.alpha(stored(60, 50)))
    }

    // ------------------------------------------------------------------ text

    private val dark = InkContrast.ON_LIGHT
    private val red = 0xFFD9483B.toInt()
    private val marker = 0xFFFFE14D.toInt()

    private fun isLight(c: Int) = Color.alpha(c) > 200 && Color.red(c) > 200 && Color.green(c) > 200 && Color.blue(c) > 190
    private fun isDark(c: Int) = Color.alpha(c) > 200 && Color.red(c) < 90 && Color.green(c) < 90 && Color.blue(c) < 90
    private fun isRed(c: Int) = Color.alpha(c) > 200 && Color.red(c) > 170 && Color.green(c) < 110 && Color.blue(c) < 100

    private fun count(bmp: Bitmap, l: Int = 0, r: Int = bmp.width, p: (Int) -> Boolean): Int {
        var n = 0
        for (y in 0 until bmp.height) for (x in l until r) if (p(bmp.getPixel(x, y))) n++
        return n
    }

    private fun item(payload: TextPayload, w: Float = 360f, h: Float = 60f) =
        BoxItem(BoxElement(id = 1, kind = NativeEngine.KIND_TEXT, m = listOf(1f, 0f, 0f, 1f, 0f, 0f), w = w, h = h, payload = ElementJson.encodeToString(TextPayload.serializer(), payload)))

    private fun draw(painter: BoxPainter, item: BoxItem, paper: Int, background: Int = paper): Bitmap {
        val bmp = Bitmap.createBitmap(360, 60, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(background)
        painter.draw(Canvas(bmp), "doc", item, 1f, 1f, blocking = true, paper = paper)
        return bmp
    }

    private fun painter() = BoxPainter(ImageCache(app.context, app.files, 1 shl 20))

    @Test
    fun textIsDrawnReadableOnItsPaperAndStoredAsItWas() {
        val payload = TextPayload(
            text = "Dunkel rot markiert", fontSize = 30f, color = dark,
            spans = listOf(TextSpan(7, 10, color = red), TextSpan(11, 19, highlight = marker)),
        )
        val item = item(payload)
        val painter = painter()
        val layout = painter.layoutFor(item, payload, 360f)
        // "Dunkel " | "rot" | " " | "markiert"
        val plainEnd = (payload.padding + layout.getPrimaryHorizontal(7)).toInt() - 2
        val markedStart = (payload.padding + layout.getPrimaryHorizontal(11)).toInt() + 3
        val onWhite = draw(painter, item, PaperColors.WHITE)
        val words = count(onWhite, r = plainEnd, p = ::isDark)
        val reds = count(onWhite, p = ::isRed)
        val marked = count(onWhite, l = markedStart) { it == dark }
        assertTrue("dark text on white ($words, $reds, $marked)", words > 150 && reds > 60 && marked > 100)

        // the same item on dark paper: its plain text is light, red stays red, text on the marker stays dark
        val onInk = draw(painter, item, PaperColors.INK)
        assertSame("no new layout for another paper", layout, item.layout)
        val lightWords = count(onInk, r = plainEnd, p = ::isLight)
        assertTrue("light text on dark paper ($lightWords of $words)", lightWords in (words / 2)..(words * 13 / 10))
        assertTrue(count(onInk, p = ::isRed) in (reds * 6 / 10)..(reds * 14 / 10))
        assertEquals("text on a marker does not depend on the paper", marked, count(onInk, l = markedStart) { it == dark })
        assertEquals(0, count(onInk, l = markedStart, p = ::isLight))
        // and on white again exactly as before; without a paper as stored
        assertTrue(draw(painter, item, PaperColors.WHITE).sameAs(onWhite))
        assertTrue(draw(painter, item, InkContrast.AS_STORED, background = Color.WHITE).sameAs(onWhite))
        assertEquals(0, count(draw(painter, item, InkContrast.AS_STORED, background = PaperColors.INK), r = plainEnd, p = ::isLight))

        // nothing about the stored text changed: the spans still hold the stored colours
        val text = RichText.toSpannable(payload, InkContrastSpan(PaperColors.INK))
        assertEquals(payload, RichText.toPayload(text, payload))
        assertEquals(item.element.payload, ElementJson.encodeToString(TextPayload.serializer(), RichText.toPayload(text, payload)))
    }

    @Test
    fun aFrameOfTextDoesTheWorkItDidBefore() {
        // plain text gets no span at all: the paint of its layout carries the colour it is shown in
        val plain = TextPayload(text = "Nur Text\nzwei Zeilen", fontSize = 22f, color = dark, paragraphs = listOf(ParagraphFormat(0, 8, 0, 1)))
        val painter = painter()
        val plainItem = item(plain)
        val layout = painter.layoutFor(plainItem, plain, 360f)
        val text = layout.text as android.text.Spanned
        assertEquals(0, text.getSpans(0, text.length, CharacterStyle::class.java).size)
        draw(painter, plainItem, PaperColors.INK)
        assertEquals(InkContrast.ON_DARK, layout.paint.color)
        draw(painter, plainItem, PaperColors.WHITE)
        assertEquals(dark, layout.paint.color)
        draw(painter, plainItem, InkContrast.AS_STORED, background = Color.WHITE)
        assertEquals(dark, layout.paint.color)

        // with a red and a marked word only those two runs carry one span more than they did
        val black = 0xFF000000.toInt()
        val rich = TextPayload(text = "Dunkel rot markiert", fontSize = 30f, color = black, spans = listOf(TextSpan(7, 10, color = red), TextSpan(11, 19, highlight = marker)))
        val richItem = item(rich)
        val richLayout = painter.layoutFor(richItem, rich, 360f)
        val richText = richLayout.text as android.text.Spanned
        assertEquals(0, richText.getSpans(0, 6, CharacterStyle::class.java).size)
        assertEquals(2, richText.getSpans(8, 9, CharacterStyle::class.java).size)
        assertEquals(2, richText.getSpans(12, 18, CharacterStyle::class.java).size)
        // and each run is judged with its stored colour: black on the marker stays this black on any paper
        val markedStart = (rich.padding + richLayout.getPrimaryHorizontal(11)).toInt() + 3
        val plainEnd = (rich.padding + richLayout.getPrimaryHorizontal(7)).toInt() - 2
        val onWhite = draw(painter, richItem, PaperColors.WHITE)
        val onInk = draw(painter, richItem, PaperColors.INK)
        val marked = count(onWhite, l = markedStart) { it == black }
        assertTrue("black on the marker ($marked)", marked > 100)
        assertEquals(marked, count(onInk, l = markedStart) { it == black })
        assertEquals(0, count(onInk, l = markedStart) { it == dark })
        assertTrue(count(onInk, r = plainEnd, p = ::isLight) > 150)
        val plainBlack = count(onWhite, r = plainEnd) { it == black }
        assertTrue("plain text keeps its own black on white paper ($plainBlack)", plainBlack > 100)
        assertEquals(0, count(onInk, r = plainEnd) { it == black })
        assertTrue(draw(painter, richItem, PaperColors.WHITE).sameAs(onWhite))
    }

    @Test
    fun textOnTheFillOfItsBoxIsJudgedAgainstThatFill() {
        val note = TextPayload(text = "Merkzettel", fontSize = 30f, color = dark, background = 0xFFFFF3B0.toInt())
        val painter = painter()
        val onWhite = draw(painter, item(note), PaperColors.WHITE)
        val onInk = draw(painter, item(note), PaperColors.INK)
        assertTrue(count(onWhite) { it == dark } > 100)
        assertEquals("dark text stays dark on a light note", count(onWhite) { it == dark }, count(onInk) { it == dark })
        assertEquals(0, count(onInk, p = ::isLight))
        // a dark note with dark text is as unreadable on any paper, so the text is drawn light on it
        val slate = TextPayload(text = "Merkzettel", fontSize = 30f, color = dark, background = PaperColors.SLATE)
        assertTrue(count(draw(painter, item(slate), PaperColors.WHITE), p = ::isLight) > 150)

        assertEquals(PaperColors.INK, InkContrast.under(0, PaperColors.INK))
        assertEquals(0xFFFFF3B0.toInt(), InkContrast.under(0xFFFFF3B0.toInt(), PaperColors.INK))
        assertEquals(0xFF808080.toInt(), InkContrast.under(0x80FFFFFF.toInt(), 0xFF000000.toInt()))
        assertEquals(InkContrast.AS_STORED, InkContrast.under(0xFFFFF3B0.toInt(), InkContrast.AS_STORED))
    }

    @Test
    fun listMarkersFollowTheText() {
        val list = TextPayload(text = "eins\nzwei", fontSize = 26f, color = dark, paragraphs = listOf(ParagraphFormat(0, 4, 0, 1), ParagraphFormat(5, 9, 0, 2)))
        val painter = painter()
        val item = item(list, h = 90f)
        fun draw(paper: Int) = Bitmap.createBitmap(360, 90, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(paper)
            painter.draw(Canvas(it), "doc", item, 1f, 1f, blocking = true, paper = paper)
        }
        val margin = (26f * 1.7f).toInt()
        val onWhite = draw(PaperColors.WHITE)
        val markers = count(onWhite, r = margin, p = ::isDark)
        assertTrue("bullet and number ($markers)", markers > 20)
        val onInk = draw(PaperColors.INK)
        val lightMarkers = count(onInk, r = margin, p = ::isLight)
        assertTrue("light markers on dark paper ($lightMarkers of $markers)", lightMarkers in (markers / 2)..(markers * 14 / 10))
        assertTrue(draw(PaperColors.WHITE).sameAs(onWhite))
    }

    @Test
    fun editingKeepsTheContrastAfterEveryNewColour() {
        val payload = TextPayload(text = "Schreiben auf Papier", fontSize = 30f, color = dark, spans = listOf(TextSpan(0, 9, color = 0xFF000000.toInt())))
        val contrast = InkContrastSpan(PaperColors.INK)
        val et = EditText(app.context)
        et.setText(RichText.toSpannable(payload))
        contrast.attach(et.text)
        fun shownAt(index: Int): Int {
            // what a layout does: the base paint, then every character style over the position in order
            val tp = TextPaint().apply { color = payload.color }
            for (span in et.text.getSpans(index, index + 1, CharacterStyle::class.java)) span.updateDrawState(tp)
            return tp.color
        }
        assertEquals(InkContrast.ON_DARK, shownAt(2))
        assertEquals(InkContrast.ON_DARK, shownAt(15))
        // formatting while editing adds colour spans after the contrast span was attached
        et.text.setSpan(ForegroundColorSpan(0xFF101010.toInt()), 10, 13, android.text.Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
        et.text.setSpan(ForegroundColorSpan(red), 14, 20, android.text.Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
        assertSame(contrast, et.text.getSpans(0, et.text.length, CharacterStyle::class.java).last())
        assertEquals(InkContrast.ON_DARK, shownAt(11))
        assertEquals(red, shownAt(16))
        // a text marker under dark text keeps it dark
        et.text.setSpan(BackgroundColorSpan(marker), 0, 9, android.text.Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
        assertEquals(0xFF000000.toInt(), shownAt(2))

        // what is stored are the colours that were chosen
        val stored = RichText.toPayload(et.text, payload)
        assertEquals(dark, stored.color)
        assertEquals(listOf(0xFF000000.toInt(), 0xFF101010.toInt(), red), stored.spans.mapNotNull { it.color })
        // another paper, same text
        contrast.paper = PaperColors.WHITE
        assertEquals(0xFF101010.toInt(), shownAt(11))
        contrast.paper = InkContrast.AS_STORED
        assertEquals(0xFF101010.toInt(), shownAt(11))
        // typed text is covered as well
        contrast.paper = PaperColors.INK
        et.text.insert(0, "Neu ")
        et.text.append(" neu")
        assertEquals(0, et.text.getSpanStart(contrast))
        assertEquals(et.text.length, et.text.getSpanEnd(contrast))
        assertEquals(InkContrast.ON_DARK, shownAt(1))
    }
}
