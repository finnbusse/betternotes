package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import de.finnbusse.betternotes.testing.HandLettering
import de.finnbusse.betternotes.testing.RealInk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Where the set square and a pair of axes come to lie. All sizes in dp, one px per dp. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FreePlaceTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** The chrome of a tablet of 1280 x 800 dp. */
    private val chrome = listOf(
        Rect(16f, 16f, 228f, 72f), Rect(1032f, 16f, 1264f, 72f),
        Rect(268f, 729f, 1010f, 784f), Rect(1196f, 740f, 1264f, 784f),
    )
    private val covered = Rect(904f, 358f, 1264f, 716f)
    private val grid = PrintedGrid.of(PaperTemplate.GRID, 14.17f, 595f, 842f)

    /** Notes as one writes them, seen on that tablet; the picture has one px per square of the map. */
    private fun notes(name: String) = InkMap.of(1280, 800, 1f).also { map ->
        val picture = ImageIO.read(javaClass.getResource("/freeplace/$name.png"))
        assertEquals(map.width, picture.width)
        assertEquals(map.height, picture.height)
        for (i in map.ink.indices) map.ink[i] = picture.raster.getSample(i % map.width, i / map.width, 0).toByte()
    }

    /** An A4 page [left], [top] on the screen, [scale] dp per pt. */
    private class View(val left: Float, val top: Float, val scale: Float, val screen: Rect = Rect(0f, 0f, 1280f, 800f)) {
        val page = Rect(left, top, left + 595f * scale, top + 842f * scale).intersect(screen)
        val perMm = scale * 72f / 25.4f
        fun crossings(grid: PrintedGrid) = grid.crossings(left, top, scale, page, FreePlace.CLOSEST_CELLS * InkMap.CELL_DP)

        /** The number of the crossing at [spot], counted on the page. */
        fun number(spot: FreeSpot, grid: PrintedGrid) =
            Pair((((spot.x - left) / scale - grid.x0) / grid.dx).roundToInt(), (((spot.y - top) / scale - grid.y0) / grid.dy).roundToInt())
    }

    @Test
    fun theSetSquareLiesWhereThePictureOfTheDesignShowsIt() {
        val view = View(12f, 92f, 1256f / 595f)
        val spot = FreePlace(notes("slope"), FreeArea(view.page, chrome, FreeArea.GAP_DP)).forSetSquare(view.crossings(grid), view.perMm)
        assertTrue(spot.fits)
        assertEquals(774.6f, spot.x, 0.1f)
        assertEquals(636.7f, spot.y, 0.1f)
        assertEquals("beside the calculation, with its edge on a line", 25 to 18, view.number(spot, grid))
    }

    @Test
    fun axesComeBesideWhatLiesOverThePageAndBelowTheHeading() {
        val view = View((1280 - 595 * 1.69f) / 2, 92f, 1.69f)
        // -5..5 by -4..4 with names and handles
        val spot = FreePlace(notes("curve"), FreeArea(view.page, chrome + covered, FreeArea.GAP_DP)).forRect(view.crossings(grid), 269f, 256f, 300f, 222f)
        assertTrue(spot.fits)
        assertEquals(18 to 16, view.number(spot, grid))
        assertTrue("clear of it", spot.x + 300 <= covered.left - 12)
    }

    /** What the fast search finds is what trying everything slowly finds. */
    @Test
    fun nothingLiesFreer() {
        val view = View(12f, 92f, 1256f / 595f)
        val map = notes("slope")
        val area = FreeArea(view.page, chrome, FreeArea.GAP_DP)
        val crossings = view.crossings(grid)
        val spot = FreePlace(map, area).forSetSquare(crossings, view.perMm)
        fun covers(zx: Float, zy: Float, x: Float, y: Float): Boolean {
            val up = (zy - y) / view.perMm
            val aside = (x - zx) / view.perMm
            return up > -5f && up < 80f && kotlin.math.abs(aside) < 80f - kotlin.math.max(0f, up)
        }
        fun ink(zx: Float, zy: Float): Int {
            var sum = 0
            for (r in 0 until map.height) for (c in 0 until map.width) if (covers(zx, zy, c * 4f + 2, r * 4f + 2)) sum += map.ink[r * map.width + c].toInt() and 0xFF
            return sum
        }
        val best = ink(spot.x, spot.y)
        for (r in 0 until crossings.rows step 2) for (c in 0 until crossings.columns step 3) {
            val x = crossings.x0 + c * crossings.dx
            val y = crossings.y0 + r * crossings.dy
            val free = (0..40).all { i ->
                val w = 80f * view.perMm * i / 40
                listOf(Offset(x - w, y), Offset(x + w, y), Offset(x - w, y + 5 * view.perMm), Offset(x + w, y + 5 * view.perMm), Offset(x - w, y - 80 * view.perMm + w), Offset(x + w, y - 80 * view.perMm + w))
                    .all { p -> view.page.contains(p) && chrome.none { it.inflate(12f).contains(p) } }
            }
            if (free) assertTrue("less ink at $c, $r", ink(x, y) >= best * 0.98f)
        }
    }

    @Test
    fun onAnEmptyPageItLiesInTheMiddleOfWhatIsFree() {
        val view = View(12f, 92f, 1256f / 595f)
        val area = FreeArea(view.page, chrome, FreeArea.GAP_DP)
        val middle = area.middle(8f)
        // the toolbar takes a little off at the bottom
        assertEquals(640f, middle.x, 12f)
        assertEquals(420f, middle.y, 8f)
        val square = FreePlace(InkMap.of(1280, 800, 1f), area).forSetSquare(view.crossings(grid), view.perMm)
        assertTrue(square.fits)
        assertTrue(hypot(square.x - middle.x, square.y - 27 * view.perMm - middle.y) <= 0.72f * 14.17f * view.scale)
        val rect = FreePlace(InkMap.of(1280, 800, 1f), area).forRect(view.crossings(grid), 100f, 50f, 300f, 50f)
        assertTrue(hypot(rect.x + 100 - middle.x, rect.y - middle.y) <= 0.72f * 14.17f * view.scale)
    }

    @Test
    fun whereNothingFitsTheMiddleOfItComesToTheMiddle() {
        // 300 %: the glass is larger than the window
        val view = View(-1200f, -900f, 3 * 1256f / 595f)
        val area = FreeArea(view.page, chrome, FreeArea.GAP_DP)
        val spot = FreePlace(notes("slope"), area).forSetSquare(view.crossings(grid), view.perMm)
        val middle = area.middle(8f)
        assertFalse(spot.fits)
        assertTrue(kotlin.math.abs(spot.x - middle.x) <= 14.17f * view.scale / 2 + 0.1f)
        assertTrue(kotlin.math.abs(spot.y - 27 * view.perMm - middle.y) <= 14.17f * view.scale / 2 + 0.1f)
    }

    /** Free is what is not covered by chrome, to the last dp: beside the tip there may be a pill, beside the foot not. */
    @Test
    fun theTipMayReachBetweenThePills() {
        val screen = Rect(0f, 0f, 1000f, 600f)
        val full = InkMap.of(1000, 600, 1f)
        // everything is written on, except where the glass has to go up to the top
        full.addBox(Rect(0f, 0f, 1000f, 600f))
        for (r in 0 until 60) full.ink.fill(0, r * full.width, (r + 1) * full.width)
        val pills = listOf(Rect(0f, 0f, 380f, 50f), Rect(620f, 0f, 1000f, 50f))
        val points = Crossings(20f, 20f, 49, 20f, 20f, 29)
        val spot = FreePlace(full, FreeArea(screen, pills, 12f)).forSetSquare(points, 3f)
        assertTrue(spot.fits)
        assertEquals("the tip between the pills", 500f, spot.x, 60f)
        // at the height of the pills the triangle is narrower than the gap between them
        val halfAtPills = 240f - (spot.y - 62f)
        assertTrue(spot.x - halfAtPills >= 392f && spot.x + halfAtPills <= 608f)
    }

    @Test
    fun imagesAndHighlighterAreNotCoveredEither() {
        val map = InkMap.of(400, 400, 1f)
        map.addBox(Rect(0f, 0f, 199f, 400f))
        assertEquals(255.toByte(), map.ink[49])
        assertEquals(0.toByte(), map.ink[50])
        val spot = FreePlace(map, FreeArea(Rect(0f, 0f, 400f, 400f), emptyList(), 12f)).forRect(Crossings(0f, 10f, 41, 0f, 10f, 41), 50f, 50f, 50f, 50f)
        assertEquals(FreeSpot(250f, 200f, true), spot)
    }

    /** The map of a page that reaches far beyond the canvas says the same about each place as one of the canvas alone. */
    @Test
    fun aMapCanBeginAnywhere() {
        val window = InkMap.of(400, 400, 1f)
        val whole = InkMap.of(Rect(-200f, -1000f, 600f, 1400f), 1f)
        assertEquals(window.cell, whole.cell, 0f)
        for (map in listOf(window, whole)) {
            map.addBox(Rect(0f, 0f, 200f, 400f))
            // a disc
            map.addWhere { l, t, r, b -> hypot(300f - 300f.coerceIn(l, r), 100f - 100f.coerceIn(t, b)) < 40f }
        }
        fun InkMap.at(x: Int, y: Int) = ink[((y - top) / cell).toInt() * width + ((x - left) / cell).toInt()].toInt() and 0xFF
        for (y in 2 until 400 step 4) for (x in 2 until 400 step 4) assertEquals("$x $y", window.at(x, y), whole.at(x, y))
        assertEquals(listOf(255, 255, 0, 0), listOf(window.at(300, 100), window.at(272, 100), window.at(266, 66), window.at(300, 150)))
        val area = FreeArea(Rect(0f, 0f, 400f, 400f), emptyList(), 12f)
        val points = Crossings(0f, 10f, 41, 0f, 10f, 41)
        for (map in listOf(window, whole)) {
            assertEquals(FreeSpot(250f, 200f, true), FreePlace(map, area).forRect(points, 50f, 50f, 50f, 50f))
            assertEquals(FreeSpot(280f, 230f, true), FreePlace(map, area).forSetSquare(points, 1f))
        }
        // further down there is all of the page
        val below = FreePlace(whole, FreeArea(Rect(0f, 400f, 400f, 1200f), emptyList(), 0f), near = Offset(100f, 200f))
        assertEquals(FreeSpot(100f, 450f, true), below.forRect(Crossings(0f, 10f, 41, 400f, 10f, 81), 50f, 50f, 50f, 50f))
        assertTrue("a board has very many squares otherwise", InkMap.of(Rect(-3000f, -3000f, 6000f, 6000f), 1f).ink.size < 500_000)
    }

    @Test
    fun grownInkKeepsWhatLiesBesideItAway() {
        val map = InkMap.of(400, 400, 1f)
        map.addBox(Rect(200f, 200f, 204f, 204f))
        val grown = map.grown(10f)
        assertEquals("the map stays as it is", 1, map.ink.count { it != 0.toByte() })
        assertEquals(7 * 7, grown.ink.count { it != 0.toByte() })
        assertEquals(listOf(0, -1, -1, 0), listOf(46, 47, 53, 54).map { grown.ink[50 * grown.width + it].toInt() })
        val corner = InkMap.of(40, 40, 1f).apply { addBox(Rect(0f, 0f, 4f, 4f)) }.grown(4f)
        assertEquals(4, corner.ink.count { it != 0.toByte() })
    }

    /** What belongs to a task stands right below it and begins where it begins, and stands in the middle where nothing is written. */
    @Test
    fun aRectangleCanFollowWhatIsWritten() {
        val map = InkMap.of(400, 800, 1f)
        val area = FreeArea(Rect(0f, 0f, 400f, 800f), emptyList(), 0f)
        val points = Crossings(0f, 10f, 41, 0f, 10f, 81)
        fun place(begin: Float = 80f) = FreePlace(map, area).forRect(points, 100f, 100f, 100f, 100f, begin)
        assertEquals(FreeSpot(200f, 400f, true), place())
        map.addBox(Rect(40f, 60f, 300f, 100f))
        assertEquals("the middle of what is free", FreeSpot(200f, 400f, true), place(Float.NaN))
        assertEquals("right below it", FreeSpot(120f, 200f, true), place())
        assertEquals("on the page", FreeSpot(100f, 200f, true), place(begin = 20f))
        val wide = FreePlace(map, area).forRect(points, 40f, 100f, 40f, 100f, 40f)
        assertEquals("not beside it, though there is room", FreeSpot(80f, 200f, true), wide)
        // a heading above it: there is room between the two on the right, but only beside the lower one
        map.addBox(Rect(40f, 0f, 80f, 20f))
        val narrow = FreePlace(map, area).forRect(points, 20f, 30f, 20f, 100f, 20f)
        assertEquals("below the last line", FreeSpot(60f, 130f, true), narrow)
        map.addBox(Rect(160f, 260f, 300f, 300f))
        assertEquals("between the two there is no room", FreeSpot(240f, 400f, true), place())
    }

    /** The places lie on the lines that are printed: on every one of them the paper has a mark. */
    @Test
    fun placesLieOnPrintedLines() {
        val scale = 4f
        for (template in PaperTemplate.entries) for (board in listOf(false, true)) {
            val w = if (board) 0f else 595f
            val h = if (board) 0f else 842f
            val g = PrintedGrid.of(template, template.defaultSpacing, w, h)
            // a part of the page, somewhere in it
            val bmp = Bitmap.createBitmap(900, 900, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(scale, scale)
            canvas.translate(-150f, -300f)
            PaperPainter().draw(canvas, template, template.defaultSpacing, PaperColors.WHITE, w, h, 150f, 300f, 375f, 525f, scale)
            val points = g.crossings(-150 * scale, -300 * scale, scale, Rect(2f, 2f, 898f, 898f), 8f)
            assertTrue("$template: ${points.columns} x ${points.rows}", points.columns >= 7 && points.rows >= 7)
            val lines = template != PaperTemplate.BLANK && template != PaperTemplate.MUSIC
            assertEquals("$template", lines, g.forEngine() != null)
            if (!lines) continue
            var marks = 0
            for (r in 0 until points.rows) for (c in 0 until points.columns) {
                val x = (points.x0 + c * points.dx).toInt()
                val y = (points.y0 + r * points.dy).toInt()
                if ((-1..1).any { dx -> (-1..1).any { dy -> bmp.getPixel((x + dx).coerceIn(0, 899), (y + dy).coerceIn(0, 899)) != PaperColors.WHITE } }) marks++
            }
            assertEquals("$template board=$board", points.rows * points.columns, marks)
        }
        // nothing above the first line of ruled paper and nothing below the last one
        val ruled = PrintedGrid.of(PaperTemplate.RULED, 25.5f, 595f, 842f)
        val all = ruled.crossings(0f, 0f, 1f, Rect(0f, 0f, 595f, 842f), 1f)
        assertEquals(76.5f, all.y0, 0.01f)
        assertEquals(29, all.rows - 1)
        assertArrayEquals(floatArrayOf(ruled.x0, 76.5f, 0f, 25.5f, 0f, 76.5f, 595f, 816.5f), ruled.forEngine(), 0.001f)
        // a board has no end
        assertTrue(PrintedGrid.of(PaperTemplate.GRID, 14.17f, 0f, 0f).forEngine()!!.drop(4).all { it.isInfinite() })
        assertNull(PrintedGrid.of(PaperTemplate.BLANK, 0f, 595f, 842f).forEngine())
    }

    @Test
    fun farAwayOnlySomeOfTheLinesAreTried() {
        val board = PrintedGrid.of(PaperTemplate.GRID, 14.17f, 0f, 0f)
        val points = board.crossings(-300f, 200f, 0.1f, Rect(0f, 0f, 1280f, 800f), 8f)
        assertEquals("every eighth", 8 * 1.417f, points.dx, 0.01f)
        val k = (points.x0 + 300f) / points.dx
        assertEquals("counted from the origin", k.roundToInt().toFloat(), k, 0.001f)
        assertTrue(points.x0 >= 0f && points.x0 + (points.columns - 1) * points.dx <= 1280f)
    }

    /** The rows the workers draw fit together, and both layers count. */
    @Test
    fun theInkOfThePageIsInTheMap() {
        val page = NativeEngine.pageOpen(File(folder.root, "ink.bnp").path)
        try {
            // across all rows, and a highlighter beside it
            RealInk.line(page, NativeEngine.BRUSH_BALLPOINT, 0xFF000000.toInt(), 12f, 100.3f, 20f, 100.3f, 380f)
            RealInk.line(page, NativeEngine.BRUSH_HIGHLIGHTER, 0xFFFFE14D.toInt(), 14f, 200f, 200f, 300f, 200f)
            val map = InkMap.of(800, 798, 2f)
            runBlocking { map.addPage(page, 0f, 0f, 2f) }
            fun at(x: Float, y: Float) = map.ink[(y / 4).toInt() * map.width + (x / 4).toInt()].toInt() and 0xFF
            for (y in 24..372 step 4) assertEquals("at $y", 255, at(100f, y.toFloat()))
            assertTrue("a highlighter is ink", at(250f, 200f) > 60)
            assertEquals(0, at(150f, 200f))
            assertEquals(0, at(100f, 392f))
        } finally {
            NativeEngine.pageClose(page)
        }
    }

    /** From the tap to the answer: drawing the ink of a page that is written on from top to bottom, and both searches. */
    @Test
    fun aFullPageTakesLessThanTwoFrames() {
        val page = NativeEngine.pageOpen(File(folder.root, "full.bnp").path)
        try {
            for (line in 0 until 29) writeLine(page, 40f, 76.5f + 25.5f * line - 2f)
            // the whole page on a phone, a tablet lying and standing, and 100 % where a part of it is in view
            val views = mapOf(
                "phone" to View(0f, 160f, 412f / 595f, Rect(0f, 0f, 412f, 915f)),
                "lying" to View((1280 - 595 * 0.92f) / 2, 12f, 0.92f),
                "standing" to View(0f, 80f, 800f / 595f, Rect(0f, 0f, 800f, 1280f)),
                "100 %" to View(12f, -400f, 1256f / 595f),
            )
            val report = StringBuilder()
            var worst = 0.0
            for ((name, v) in views) {
                val bars = listOf(Rect(16f, 16f, 200f, 72f), Rect(v.screen.right - 200f, 16f, v.screen.right - 16f, 72f), Rect(60f, v.screen.bottom - 71f, v.screen.right - 100f, v.screen.bottom - 16f))
                var draw = Double.MAX_VALUE
                var square = Double.MAX_VALUE
                var axes = Double.MAX_VALUE
                var first = 0.0
                var tries = 0
                repeat(30) { i ->
                    val t0 = System.nanoTime()
                    val map = InkMap.of(v.screen.width.toInt(), v.screen.height.toInt(), 1f)
                    runBlocking { map.addPage(page, -v.left / v.scale, -v.top / v.scale, v.scale) }
                    val t1 = System.nanoTime()
                    val area = FreeArea(v.page, bars, FreeArea.GAP_DP)
                    val points = v.crossings(grid)
                    val a = FreePlace(map, area).forSetSquare(points, v.perMm)
                    val t2 = System.nanoTime()
                    val b = FreePlace(map, area).forRect(points, 100f, 80f, 100f, 80f)
                    val t3 = System.nanoTime()
                    assertTrue(name, a.x.isFinite() && b.fits)
                    assertNotEquals("the page is full", 0, map.ink.count { it != 0.toByte() })
                    tries = points.rows * points.columns
                    if (i == 0) first = (t2 - t0) / 1e6
                    draw = minOf(draw, (t1 - t0) / 1e6)
                    square = minOf(square, (t2 - t1) / 1e6)
                    axes = minOf(axes, (t3 - t2) / 1e6)
                }
                worst = maxOf(worst, draw + maxOf(square, axes))
                report.append("%-9s %5d places: ink %.2f ms, set square %.2f ms, axes %.2f ms (the first time ever %.1f ms)\n".format(name, tries, draw, square, axes, first))
            }
            File("build/outputs/roborazzi").mkdirs()
            File("build/outputs/roborazzi/kit_free_place_times.txt").writeText(report.toString())
            // a tablet is up to four times as slow, two frames are 33 ms
            assertTrue("$report", worst * 4 < 33.3)
        } finally {
            NativeEngine.pageClose(page)
        }
    }

    private fun writeLine(page: Long, x: Float, y: Float) {
        val text = "Die Normalkraft FN steht senkrecht auf der Ebene und"
        for (s in HandLettering.strokes(text, x, y, 7.4f)) {
            val pts = FloatArray(s.xs.size * 5) { k ->
                val i = k / 5
                when (k % 5) { 0 -> s.xs[i]; 1 -> s.ys[i]; 2 -> s.ps[i]; 3 -> 0f; else -> 8f * i }
            }
            val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.4f, 1f, 0, 1L)
            NativeEngine.strokeAdd(stroke, pts, s.xs.size, null, 0)
            NativeEngine.strokeEnd(stroke, FloatArray(4))
        }
    }
}
