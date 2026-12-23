package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What lies under the ink: how it is looked at, and that canvas and engine conclude the same from it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackdropTest {
    private lateinit var app: AppContainer
    private lateinit var source: BackdropSource
    private val docId = "doc"
    private val dir = File(System.getProperty("java.io.tmpdir"), "bn-backdrop-${System.nanoTime()}")

    @Before
    fun setUp() {
        dir.mkdirs()
        app = testContainer()
        source = BackdropSource(app)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
        app.db.close()
    }

    private fun page(paper: Int = PaperColors.INK, pdf: String? = null, w: Float = 595f, h: Float = 842f) =
        PageEntity("p", docId, 0, w, h, PaperTemplate.BLANK, paper, 0f, pdfAsset = pdf, createdAt = 0, modifiedAt = 0)

    private var ids = 1L
    private fun image(payload: ImagePayload, l: Float, t: Float, w: Float, h: Float, m: List<Float> = listOf(1f, 0f, 0f, 1f, l, t)) =
        BoxItem(BoxElement(ids++, NativeEngine.KIND_IMAGE, m, w, h, ElementJson.encodeToString(ImagePayload.serializer(), payload)))

    private fun note(fill: Int, l: Float, t: Float, w: Float, h: Float, radius: Float = 0f) =
        BoxItem(BoxElement(ids++, NativeEngine.KIND_TEXT, listOf(1f, 0f, 0f, 1f, l, t), w, h, ElementJson.encodeToString(TextPayload.serializer(), TextPayload(background = fill, cornerRadius = radius))))

    private fun plain(argb: Int, name: String, w: Int = 60, h: Int = 40): ImagePayload {
        Backdrops.save(app, docId, name, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(argb) })
        return ImagePayload(asset = name)
    }

    private fun backdrop(paper: Int, vararg items: BoxItem): Backdrop? = runBlocking { source.ground(page(paper), paper, items.toList(), true).backdrop }

    /** Whether black ink at this place is seen on ground of the other kind than the paper. */
    private fun Backdrop?.flips(x: Float, y: Float, level: Int = NativeEngine.LEVEL_DARK) =
        this != null && place(level, x, y, x, y) != NativeEngine.PLACE_PAPER && Polygons.of(area(level), 0.05f).bounds().any { it.contains(x, y) }

    @Test
    fun canvasAndEngineGiveEveryInkTheSameTwoColours() {
        val inks = (0..255 step 3).map { Color.rgb(it, it, it) } + listOf(
            0xFF1F1F1F.toInt(), 0xFFF1EFEA.toInt(), 0xFF141E3C.toInt(), 0xFFD9483B.toInt(), Color.rgb(100, 100, 137), Color.rgb(20, 20, 56), 0x80202020.toInt(),
        )
        val path = File(dir, "tones.bnp").path
        val page = NativeEngine.pageOpen(path)
        // every ink three times: on the paper, across the border at x = 100, on the other ground
        for ((i, ink) in inks.withIndex()) for (x in floatArrayOf(10f, 90f, 200f)) {
            val y = 10f + i * 12f
            val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_FELT, ink, 4f, 0f, 0, 0L)
            NativeEngine.strokeAdd(s, floatArrayOf(x, y, 0.5f, 0f, 0f, x + 10f, y, 0.5f, 0f, 8f, x + 20f, y, 0.5f, 0f, 16f), 3, null, 0)
            assertTrue(NativeEngine.strokeEnd(s, FloatArray(4)) != 0L)
        }
        val polygon = floatArrayOf(100f, -10f, 400f, -10f, 400f, 1500f, 100f, 1500f)
        val bytes = NativeEngine.backdropBuild(polygon, intArrayOf(4), polygon, intArrayOf(4))
        val native = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.LITTLE_ENDIAN).put(bytes).apply { rewind() }
        val area = android.graphics.Path().apply { addRect(100f, -10f, 400f, 1500f, android.graphics.Path.Direction.CW) }
        val papers = PaperColors.all + listOf(0xFF6D6D6D.toInt(), 0xFF6E6E6E.toInt(), 0xFF808080.toInt(), 0xFF8A8A8A.toInt(), 0xFF9A9A9A.toInt(), 0xFF000000.toInt())
        for (paper in papers) {
            val ground = InkGround(paper, Backdrop(paper, native, arrayOf(area, area), paper, listOf(RectF(100f, -10f, 400f, 1500f))), true)
            val outlines = InkGeometry.parseOutlines(NativeEngine.exportOutlinesOver(page, NativeEngine.LAYER_INK, ground.flags, native), toned = true)
            assertEquals(inks.size * 3, outlines.size)
            for ((i, ink) in inks.withIndex()) {
                val at = "ink %08X on %08X".format(ink, paper)
                val y = 10f + i * 12f
                fun tone(x: Float) = InkTone().apply { set(ground, ink, false, x - 2f, y - 2f, x + 22f, y + 2f) }
                val (dry, across, over) = outlines.subList(i * 3, i * 3 + 3)
                assertEquals("$at: on the paper", InkContrast.forPaper(ink, paper), dry.argb)
                assertEquals(at, dry.argb, dry.other)
                assertEquals("$at: on the other ground", InkContrast.flipped(ink, paper), over.argb)
                assertEquals(at, over.argb, over.other)
                assertEquals("$at: wet, on the paper", dry.argb, tone(10f).argb)
                assertEquals("$at: wet, on the other ground", over.argb, tone(200f).argb)
                assertEquals("$at: across", dry.argb, across.argb)
                assertEquals("$at: across", over.argb, across.other)
                assertEquals("$at: wet, across", dry.argb != over.argb, tone(90f).isSplit)
                if (across.argb != across.other) assertEquals("$at: the area that decides", InkContrast.level(ink), across.level)
                // ink that is to keep its colour, or an app in which nothing adapts
                assertEquals(ink, InkTone().apply { set(ground, ink, true, 90f, y, 110f, y) }.argb)
                assertEquals(ink, InkTone().apply { set(InkGround(paper, ground.backdrop, false), ink, false, 200f, y, 220f, y) }.argb)
            }
        }
        NativeEngine.pageClose(page)
    }

    @Test
    fun onlyWhatCoversThePaperIsLookedAt() {
        val p = page()
        val white = plain(Color.WHITE, "white.png")
        assertNull(source.request(p, PaperColors.INK, emptyList()))
        assertNull("text without a fill", source.request(p, PaperColors.INK, listOf(note(0, 10f, 10f, 100f, 50f))))
        assertNull("an invisible image", source.request(p, PaperColors.INK, listOf(image(white.copy(opacity = 0f), 10f, 10f, 100f, 50f))))
        val request = source.request(p, PaperColors.INK, listOf(image(white, 10f, 10f, 100f, 50f), note(0, 10f, 10f, 100f, 50f)))!!
        assertEquals("text on it changes nothing", request, source.request(p, PaperColors.INK, listOf(image(white, 10f, 10f, 100f, 50f))))
        assertFalse(request == source.request(p, PaperColors.INK, listOf(image(white, 11f, 10f, 100f, 50f))))
        val first = runBlocking { source.of(request) }
        assertTrue(first.complete)
        assertSame("remembered", first, runBlocking { source.of(source.request(p, PaperColors.INK, listOf(image(white, 10f, 10f, 100f, 50f)))!!) })
        assertNull("seen like the paper", backdrop(PaperColors.WHITE, image(white, 10f, 10f, 100f, 50f)))
    }

    @Test
    fun imagesAreSeenWithTheirEdgesTurnsCropsAndTransparency() {
        val white = plain(Color.WHITE, "white.png")
        val straight = backdrop(PaperColors.INK, image(white, 100f, 100f, 200f, 150f))!!
        val area = Polygons.of(straight.area(NativeEngine.LEVEL_DARK), 0.05f).bounds().single()
        assertEquals("exactly the edge of the image", RectF(100f, 100f, 300f, 250f), RectF(Math.round(area.left * 100) / 100f, Math.round(area.top * 100) / 100f, Math.round(area.right * 100) / 100f, Math.round(area.bottom * 100) / 100f))

        val c = 0.70710677f
        val turned = backdrop(PaperColors.INK, image(white, 0f, 0f, 200f, 200f, listOf(c, c, -c, c, 300f, 100f)))!!
        assertEquals(NativeEngine.PLACE_FLIPPED, turned.place(NativeEngine.LEVEL_DARK, 298f, 238f, 302f, 242f))
        assertEquals("beside the corner", NativeEngine.PLACE_PAPER, turned.place(NativeEngine.LEVEL_DARK, 175f, 115f, 185f, 125f))

        // left half black, right half white; cropped to its black half it is dark
        val half = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            Canvas(this).drawRect(100f, 0f, 200f, 100f, Paint().apply { color = Color.WHITE })
        }
        Backdrops.save(app, docId, "half.png", half)
        val both = backdrop(PaperColors.WHITE, image(ImagePayload("half.png"), 100f, 100f, 200f, 100f))!!
        assertEquals(NativeEngine.PLACE_FLIPPED, both.place(NativeEngine.LEVEL_DARK, 112f, 112f, 180f, 188f))
        assertEquals(NativeEngine.PLACE_PAPER, both.place(NativeEngine.LEVEL_DARK, 220f, 112f, 288f, 188f))
        assertNull(backdrop(PaperColors.WHITE, image(ImagePayload("half.png", crop = listOf(0.5f, 0f, 1f, 1f)), 100f, 100f, 200f, 100f)))
        val dark = backdrop(PaperColors.WHITE, image(ImagePayload("half.png", crop = listOf(0f, 0f, 0.5f, 1f)), 100f, 100f, 200f, 100f))!!
        assertEquals(NativeEngine.PLACE_FLIPPED, dark.place(NativeEngine.LEVEL_DARK, 112f, 112f, 288f, 188f))

        // hardly there, and a drawing without a background: the paper is what one sees
        assertNull(backdrop(PaperColors.INK, image(white.copy(opacity = 0.2f), 100f, 100f, 200f, 150f)))
        Backdrops.save(app, docId, "curves.png", Backdrops.transparentDrawing())
        assertNull(backdrop(PaperColors.INK, image(ImagePayload("curves.png"), 100f, 100f, 200f, 150f)))
        assertNull(backdrop(PaperColors.WHITE, image(ImagePayload("curves.png"), 100f, 100f, 200f, 150f)))
    }

    @Test
    fun printAndNoiseDoNotCount() {
        Backdrops.save(app, docId, "sheet.png", Backdrops.worksheet())
        val sheet = backdrop(PaperColors.INK, image(ImagePayload("sheet.png"), 100f, 100f, 330f, 230f))!!
        for (level in 0..1) assertEquals("one light area without holes", NativeEngine.PLACE_FLIPPED, sheet.place(level, 112f, 112f, 418f, 318f))
        assertNull("and like plain paper on white", backdrop(PaperColors.WHITE, image(ImagePayload("sheet.png"), 100f, 100f, 330f, 230f)))

        Backdrops.save(app, docId, "night.png", Backdrops.nightPhoto())
        val night = backdrop(PaperColors.WHITE, image(ImagePayload("night.png"), 100f, 100f, 320f, 226f))!!
        assertEquals("the noise of the sky", NativeEngine.PLACE_FLIPPED, night.place(NativeEngine.LEVEL_DARK, 112f, 112f, 300f, 314f))
        assertTrue("no islands: ${night.regions}", night.regions.size <= 4)
    }

    @Test
    fun boxesCoverEachOtherInTheirOrder() {
        val white = plain(Color.WHITE, "white.png")
        val black = plain(Color.BLACK, "black.png")
        val a = image(white, 100f, 100f, 200f, 200f)
        val b = image(black, 200f, 100f, 200f, 200f)
        val blackOnTop = backdrop(PaperColors.INK, a, b)
        assertTrue(blackOnTop.flips(150f, 200f))
        assertEquals(NativeEngine.PLACE_PAPER, blackOnTop!!.place(NativeEngine.LEVEL_DARK, 212f, 112f, 388f, 288f))
        val whiteOnTop = backdrop(PaperColors.INK, b, a)!!
        assertEquals(NativeEngine.PLACE_FLIPPED, whiteOnTop.place(NativeEngine.LEVEL_DARK, 112f, 112f, 288f, 288f))
        assertEquals(1, blackOnTop.regions.size)
        val moved = BackdropSource.changes(whiteOnTop, blackOnTop)
        assertEquals("only where one covered the other", 1, moved.size)
        assertEquals(200f, moved[0].left, 0.1f)
        assertEquals(300f, moved[0].right, 0.1f)
        assertTrue(BackdropSource.changes(whiteOnTop, whiteOnTop).isEmpty())
        assertEquals(whiteOnTop.regions, BackdropSource.changes(null, whiteOnTop))
        assertEquals(whiteOnTop.regions, BackdropSource.changes(whiteOnTop, null))
    }

    @Test
    fun aNoteKeepsItsRoundCornersAndItsColour() {
        val yellow = backdrop(PaperColors.INK, note(0xFFFFF3B0.toInt(), 100f, 100f, 150f, 120f, radius = 20f))!!
        assertEquals(NativeEngine.PLACE_FLIPPED, yellow.place(NativeEngine.LEVEL_DARK, 130f, 130f, 220f, 190f))
        val corner = android.graphics.Region().apply { setPath(yellow.area(NativeEngine.LEVEL_DARK), android.graphics.Region(0, 0, 595, 842)) }
        assertFalse("outside the round corner", corner.contains(102, 102))
        assertTrue(corner.contains(110, 110))
        assertNull(backdrop(PaperColors.WHITE, note(0xFFFFF3B0.toInt(), 100f, 100f, 150f, 120f)))
        // half transparent: seen together with the paper
        assertNull(backdrop(PaperColors.INK, note(0x40FFFFFF, 100f, 100f, 150f, 120f)))
    }

    @Test
    fun aMissingPictureIsAskedForAgain() {
        val late = image(ImagePayload("late.png"), 100f, 100f, 200f, 150f)
        val request = source.request(page(), PaperColors.INK, listOf(late))!!
        val before = runBlocking { source.of(request) }
        assertFalse(before.complete)
        assertNull(before.backdrop)
        assertNull("not remembered", source.remembered(request))
        plain(Color.WHITE, "late.png")
        val after = runBlocking { source.of(request) }
        assertTrue(after.complete)
        assertNotNull(after.backdrop)
        assertSame(after, source.remembered(request))
    }

    @Test
    fun aPdfPageThatCannotBeDrawnIsWhitePaper() {
        // (the PdfRenderer of the host fails with an error)
        File(app.files.assetsDir(docId).apply { mkdirs() }, "broken.pdf").writeText("no pdf")
        val black = image(plain(Color.BLACK, "black.png"), 100f, 100f, 200f, 200f)
        val request = source.request(page(PaperColors.WHITE, "broken.pdf"), PaperColors.WHITE, listOf(black))!!
        val seen = runBlocking { source.of(request) }
        assertFalse(seen.complete)
        assertEquals("the image on it counts", NativeEngine.PLACE_FLIPPED, seen.backdrop!!.place(NativeEngine.LEVEL_DARK, 112f, 112f, 288f, 288f))
        assertEquals(NativeEngine.PLACE_PAPER, seen.backdrop!!.place(NativeEngine.LEVEL_DARK, 320f, 112f, 580f, 288f))
    }

    @Test
    fun aPdfPageIsLookedAtAsItIsPrinted() {
        var dark = false
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, index, canvas ->
            Backdrops.printedPage(canvas, background = if (dark) 0xFF161B2E.toInt() else Color.WHITE, ink = if (dark) Color.WHITE else Color.BLACK, bar = index == 1)
        })
        fun of(index: Int) = runBlocking { source.ground(page(PaperColors.WHITE, "a$dark.pdf").copy(pdfPageIndex = index), PaperColors.WHITE, emptyList(), true) }
        assertNull("printed text is still white paper", of(0).backdrop)
        val bar = of(1)
        assertTrue(bar.backdrop.flips(300f, 45f))
        assertEquals(NativeEngine.PLACE_PAPER, bar.backdrop!!.place(NativeEngine.LEVEL_DARK, 0f, 110f, 595f, 842f))
        assertEquals(PaperColors.WHITE, bar.overall)
        dark = true
        val night = of(0)
        assertEquals(NativeEngine.PLACE_FLIPPED, night.backdrop!!.place(NativeEngine.LEVEL_DARK, 20f, 20f, 575f, 822f))
        assertEquals(InkContrast.DARK_GROUND, night.overall)
    }
}
