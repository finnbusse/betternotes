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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    /** A page whose ground right of x = 100 lies in the band [other]. */
    private fun halfAndHalf(paper: Int, other: Int): Backdrop {
        val home = InkContrast.band(paper)
        val levels = List(NativeEngine.LEVELS) { level ->
            Polygons().apply {
                if (level in home until other || level in other until home) {
                    point(100f, -10f); point(400f, -10f); point(400f, 1500f); point(100f, 1500f)
                    close()
                }
            }
        }
        return Backdrop(paper, listOf(Backdrop.Placed(GroundPart(levels), 0f, 0f)))
    }

    @Test
    fun canvasAndEngineGiveEveryInkTheSameColours() {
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
        val papers = PaperColors.all + listOf(0xFF6D6D6D.toInt(), 0xFF6E6E6E.toInt(), 0xFF808080.toInt(), 0xFF8A8A8A.toInt(), 0xFF9A9A9A.toInt(), 0xFF000000.toInt())
        for (paper in papers) for (other in 0..NativeEngine.LEVELS) {
            val home = InkContrast.band(paper)
            if (other == home) continue
            val ground = InkGround(paper, halfAndHalf(paper, other), true)
            val outlines = InkGeometry.parseOutlines(NativeEngine.exportOutlinesOver(page, NativeEngine.LAYER_INK, ground.flags, ground.native), toned = true)
            assertEquals(inks.size * 3, outlines.size)
            for ((i, ink) in inks.withIndex()) {
                val at = "ink %08X on %08X beside band %d".format(ink, paper, other)
                val y = 10f + i * 12f
                fun tone(x: Float) = InkTone().apply { set(ground, ink, false, x - 2f, y - 2f, x + 22f, y + 2f) }
                val (dry, across, over) = outlines.subList(i * 3, i * 3 + 3)
                assertEquals("$at: on the paper", InkContrast.forPaper(ink, paper), dry.argb)
                assertFalse(at, dry.isSplit)
                assertEquals("$at: on the other ground", InkContrast.onGround(ink, other, paper), over.argb)
                assertFalse(at, over.isSplit)
                assertEquals("$at: wet, on the paper", dry.argb, tone(10f).argb)
                assertEquals("$at: wet, on the other ground", over.argb, tone(200f).argb)
                assertEquals("$at: across", dry.argb, across.argb)
                assertEquals("$at: across", over.argb, across.beyond!![if (other > home) other - 1 else other])
                assertEquals("$at: across", across.isSplit, tone(90f).isSplit)
                assertTrue("$at: across", dry.argb == over.argb || across.isSplit)
                // ink that is to keep its colour, or an app in which nothing adapts
                assertEquals(ink, InkTone().apply { set(ground, ink, true, 90f, y, 110f, y) }.argb)
                assertEquals(ink, InkTone().apply { set(InkGround(paper, ground.backdrop, false), ink, false, 200f, y, 220f, y) }.argb)
            }
        }
        NativeEngine.pageClose(page)
    }

    /** What text of these colours is drawn on: each paper [GroundPainter.text] draws it for. */
    private fun papersUnder(ground: InkGround, box: TextPayload, l: Float, r: Float): List<Int> {
        val out = ArrayList<Int>()
        GroundPainter().text(Canvas(Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)), ground, box, floatArrayOf(l, 150f, r, 200f)) { out += it }
        return out
    }

    @Test
    fun inkAndTextHaveTheSameColourOnEveryGround() {
        val inks = (0..255 step 5).map { Color.rgb(it, it, it) }
        for (paper in PaperColors.all) for (other in 0..NativeEngine.LEVELS) {
            if (other == InkContrast.band(paper)) continue
            val ground = InkGround(paper, halfAndHalf(paper, other), true)
            for (ink in inks) {
                val at = "%08X on %08X beside band %d".format(ink, paper, other)
                fun ink(l: Float, r: Float) = InkTone().apply { set(ground, ink, false, l, 150f, r, 200f) }.argb
                val box = TextPayload(color = ink)
                assertEquals(at, listOf(ink(10f, 80f)), papersUnder(ground, box, 10f, 80f).map { InkContrast.shown(ink, it) })
                assertEquals(at, listOf(ink(150f, 300f)), papersUnder(ground, box, 150f, 300f).map { InkContrast.shown(ink, it) })
                val across = papersUnder(ground, box, 50f, 300f).map { InkContrast.shown(ink, it) }
                assertEquals("$at: only the colours there are", setOf(ink(10f, 80f), ink(150f, 300f)), across.toSet())
            }
        }
    }

    @Test
    fun greyInkIsReadableOnMediumGrey() {
        for (grey in listOf(0xFF767676, 0xFF808080, 0xFF8C8C8C).map { it.toInt() }) for (paper in listOf(PaperColors.WHITE, PaperColors.INK)) {
            val ground = InkGround(paper, backdrop(paper, image(plain(grey, "g%08X.png".format(grey)), 100f, 100f, 200f, 150f)), true)
            for (ink in listOf(0xFF5F6368, 0xFF8E8E93).map { it.toInt() }) {
                val exact = InkContrast.forPaper(ink, grey)
                assertEquals("%08X on %08X".format(ink, grey), exact, InkTone().apply { set(ground, ink, false, 150f, 150f, 250f, 200f) }.argb)
                assertEquals(exact, InkContrast.shown(ink, papersUnder(ground, TextPayload(color = ink), 150f, 250f).single()))
            }
        }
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
        for (level in 0 until NativeEngine.LEVELS) assertEquals("one light area without holes", NativeEngine.PLACE_FLIPPED, sheet.place(level, 112f, 112f, 418f, 318f))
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

    /** A board full of photos, five in a row and close enough to touch their neighbours. */
    private fun photoWall(count: Int): MutableList<BoxItem> = MutableList(count) { i ->
        val name = "busy${i % 6}.png"
        if (i < 6) Backdrops.save(app, docId, name, Backdrops.busyPhoto(i.toLong()))
        image(ImagePayload(name), 40f + i % 5 * 405f, 30f + i / 5 * 305f, 400f, 300f)
    }

    private fun moved(item: BoxItem, dx: Float, dy: Float): BoxItem {
        val m = item.m.toMutableList().also { it[4] += dx; it[5] += dy }
        return BoxItem(item.element.copy(m = m))
    }

    @Test
    fun aBoardFullOfPhotosIsComparedAtOnce() {
        val board = page(w = 0f, h = 0f)
        val photos = photoWall(20)
        val before = runBlocking { source.of(source.request(board, PaperColors.INK, photos)!!) }.backdrop!!
        photos[7] = moved(photos[7], 30f, 20f)
        val after = runBlocking { source.of(source.request(board, PaperColors.INK, photos)!!) }.backdrop!!
        val start = System.nanoTime()
        val changes = BackdropSource.changes(before, after)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("comparing took $ms ms", ms < 400)
        val area = RectF(photos[7].bounds[0] - 31f, photos[7].bounds[1] - 21f, photos[7].bounds[2] + 1f, photos[7].bounds[3] + 1f)
        assertTrue(changes.isNotEmpty())
        assertTrue("only around the photo that was moved: $changes", changes.all { area.contains(it) })
    }

    @Test
    fun whatIsKnownAboutAPictureIsNeverLookedAtAgain() {
        val looked = ArrayList<String?>()
        source.beforeLook = { synchronized(looked) { looked += it } }
        Backdrops.save(app, docId, "sheet.png", Backdrops.worksheet())
        Backdrops.save(app, docId, "night.png", Backdrops.nightPhoto())
        val a = image(ImagePayload("sheet.png"), 50f, 50f, 200f, 140f)
        val b = image(ImagePayload("night.png"), 300f, 300f, 200f, 140f)
        val note = note(0xFFFFF3B0.toInt(), 60f, 400f, 120f, 90f)
        fun known(paper: Int, vararg items: BoxItem) = source.known(source.request(page(paper), paper, items.toList())!!)
        assertFalse(known(PaperColors.INK, a, b, note).isFinal)
        assertTrue("a note needs no picture", known(PaperColors.INK, note).isFinal)
        val before = runBlocking { source.of(source.request(page(), PaperColors.INK, listOf(a, b, note))!!) }.backdrop!!
        assertEquals(setOf("sheet.png", "night.png"), looked.toSet())
        assertEquals("$looked", 2, looked.size)
        // moved, over each other in both orders, on another paper, removed: all of it is known at once
        fun flipped(result: BackdropSource.Result, x: Float, y: Float) = result.backdrop != null && result.backdrop!!.place(NativeEngine.LEVEL_DARK, x, y, x, y) == NativeEngine.PLACE_FLIPPED
        val away = known(PaperColors.INK, moved(a, 100f, 0f), b, note)
        assertTrue(away.isFinal)
        assertEquals(listOf(false, true), listOf(flipped(away, 100f, 120f), flipped(away, 300f, 120f)))
        val over = moved(a, 300f, 260f)
        for ((items, expected) in listOf(arrayOf(b, over) to true, arrayOf(over, b) to false)) {
            val result = known(PaperColors.INK, *items)
            assertTrue(result.isFinal)
            assertEquals(expected, flipped(result, 420f, 370f))
        }
        val white = known(PaperColors.WHITE, a, b, note)
        assertTrue(white.isFinal)
        assertEquals(listOf(false, true, false), listOf(flipped(white, 150f, 120f), flipped(white, 350f, 370f), flipped(white, 120f, 440f)))
        assertTrue(known(PaperColors.INK, b).isFinal)
        assertTrue(BackdropSource.changes(before, known(PaperColors.INK, a, b, note).backdrop).isEmpty())
        assertEquals("nothing was looked at again", 2, looked.size)
        // another size is another picture, and only that one
        runBlocking { source.of(source.request(page(), PaperColors.INK, listOf(image(ImagePayload("sheet.png"), 50f, 50f, 300f, 210f), b, note))!!) }
        assertEquals(listOf("sheet.png"), looked.drop(2))
    }

    @Test
    fun aLowNoteCountsHoweverManyPicturesTouch() {
        Backdrops.save(app, docId, "night.png", Backdrops.nightPhoto())
        for (count in listOf(1, 16, 24)) {
            val row = List(count) { image(ImagePayload("night.png"), it * 600f, 0f, 590f, 380f) }
            val seen = backdrop(PaperColors.INK, *row.toTypedArray(), note(0xFFFFF3B0.toInt(), 60f, 200f, 140f, 32f))
            assertTrue("$count photos", seen != null)
            assertEquals("$count photos", NativeEngine.PLACE_FLIPPED, seen!!.place(NativeEngine.LEVEL_DARK, 74f, 212f, 186f, 218f))
            assertTrue(seen.flips(65f, 204f) && seen.flips(195f, 228f))
        }
    }

    @Test
    fun aPictureNobodyWaitsForAnyMoreHoldsNobodyUp() {
        val board = page(w = 0f, h = 0f)
        val photos = photoWall(12)
        val gate = CompletableDeferred<Unit>()
        val looked = java.util.concurrent.atomic.AtomicInteger()
        source.beforeLook = { asset -> if (asset!!.startsWith("busy")) { looked.incrementAndGet(); gate.await() } }
        Backdrops.save(app, docId, "sheet.png", Backdrops.worksheet())
        val next = source.request(page(), PaperColors.INK, listOf(image(ImagePayload("sheet.png"), 50f, 50f, 200f, 140f)))!!
        runBlocking {
            val left = launch(Dispatchers.Default) { source.of(source.request(board, PaperColors.INK, photos)!!) }
            while (looked.get() == 0) delay(1)
            left.cancelAndJoin()
            assertTrue(withTimeout(5_000) { source.of(next) }.complete)
            assertTrue("the rest of the page that was left is not looked at: ${looked.get()}", looked.get() <= 2)
        }
        gate.complete(Unit)
    }

    @Test
    fun visiblePicturesComeFirstAndWhatIsMissingIsNamed() {
        val names = List(8) { "p$it.png".also { name -> plain(Color.WHITE, name) } }
        val items = names.mapIndexed { i, name -> image(ImagePayload(name), 50f, 100f * i, 80f, 60f) } + image(ImagePayload("gone.png"), 300f, 100f, 80f, 60f)
        val request = source.request(page(), PaperColors.INK, items)!!
        val order = ArrayList<String?>()
        source.beforeLook = { synchronized(order) { order += it } }
        assertEquals(9, source.known(request).unknown.size)
        val steps = runBlocking { source.look(request, first = RectF(0f, 590f, 595f, 790f)).toList() }
        assertEquals(setOf("p6.png", "p7.png"), order.take(2).toSet())
        assertFalse(steps.first().isFinal)
        assertEquals("the visible ones are known in the first step", 7, steps.first().unknown.size)
        assertEquals(NativeEngine.PLACE_FLIPPED, steps.first().backdrop!!.place(NativeEngine.LEVEL_DARK, 70f, 620f, 100f, 640f))
        assertTrue(steps.last().isFinal)
        assertFalse(steps.last().complete)
        assertEquals(setOf("gone.png"), steps.last().missing)
    }

    @Test
    fun aCutAreaIsTheWholeAreaWhereItIsUsed() {
        Backdrops.save(app, docId, "busy.png", Backdrops.busyPhoto(3))
        val seen = backdrop(PaperColors.WHITE, image(ImagePayload("busy.png"), 60f, 60f, 400f, 300f), note(0xFF222222.toInt(), 300f, 200f, 220f, 200f, radius = 30f))!!
        fun picture(area: android.graphics.Path) = Bitmap.createBitmap(1190, 1000, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply { scale(2f, 2f) }.drawPath(area, Paint().apply { color = Color.BLACK })
        }
        val random = java.util.Random(4)
        val cutter = AreaCutter()
        val cut = android.graphics.Path()
        for (level in 0 until NativeEngine.LEVELS) {
            val whole = picture(seen.area(level))
            repeat(25) {
                val l = random.nextFloat() * 500f
                val t = random.nextFloat() * 400f
                val r = l + random.nextFloat() * 90f
                val b = t + random.nextFloat() * 90f
                cutter.cut(seen, level, l, t, r, b, cut)
                val part = picture(cut)
                for (y in (t * 2).toInt()..(b * 2).toInt() step 3) for (x in (l * 2).toInt()..(r * 2).toInt() step 3) {
                    // (a pixel exactly on an outline may fall to either side)
                    if (part.getPixel(x, y) != whole.getPixel(x, y)) {
                        val near = (-1..1).flatMap { dy -> (-1..1).map { dx -> whole.getPixel((x + dx).coerceAtLeast(0), (y + dy).coerceAtLeast(0)) } }
                        assertTrue("level $level at $x, $y", near.distinct().size > 1)
                    }
                }
                part.recycle()
            }
        }
    }
}
