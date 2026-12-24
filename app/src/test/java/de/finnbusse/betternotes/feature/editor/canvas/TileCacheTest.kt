package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.render.EnginePixels
import de.finnbusse.betternotes.feature.editor.render.GpuUploads
import de.finnbusse.betternotes.feature.editor.render.InkGround
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.random.Random

/** The tile pipeline without an editor: a real engine page and a PDF that takes as long as the test wants. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileCacheTest {
    private val dir: File = createTempDirectory("tiles").toFile()
    private var page = 0L
    private var cache: TileCache? = null

    /** Closed: a PDF tile that is being rendered does not get done. */
    private var pdfGate = CountDownLatch(0)
    private val pdfAtWork = AtomicInteger()
    private val pdfMost = AtomicInteger()
    private val pdfDone = AtomicInteger()

    /** What was rendered, one after the other. */
    private val order: MutableList<String> = Collections.synchronizedList(ArrayList())

    private val source = object : TileSource {
        override fun engineHandle(slot: Int): Long = page.also { order += "ink" }
        override fun renderFlags(slot: Int): Int = 0
        override fun ground(slot: Int): InkGround = InkGround.NONE
        override fun renderPdf(slot: Int, region: RectF, dst: Bitmap): Boolean {
            order += "pdf"
            pdfMost.accumulateAndGet(pdfAtWork.incrementAndGet(), ::maxOf)
            pdfGate.await()
            pdfAtWork.decrementAndGet()
            pdfDone.incrementAndGet()
            return true
        }
    }

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        page = NativeEngine.pageOpen(File(dir, "page.bnp").path)
    }

    @After
    fun tearDown() {
        pdfGate.countDown()
        cache?.let { tiles ->
            waitUntil(message = "idle") { tiles.isIdle }
            tiles.shutdown()
        }
        NativeEngine.pageClose(page)
        dir.deleteRecursively()
    }

    private fun open(uploads: GpuUploads = GpuUploads(), workers: Int = 3): TileCache = TileCache(source, 64L shl 20, uploads, workers).also { cache = it }

    private fun key(layer: Int, col: Int, row: Int = 0) = TileGrid.key(SLOT, layer, LEVEL, col, row)

    /** Adds a straight stroke in page points. */
    private fun ink(x0: Float, y0: Float, x1: Float, y1: Float, brush: Int = NativeEngine.BRUSH_BALLPOINT) {
        val n = 30
        val points = FloatArray(n * 5)
        for (i in 0 until n) {
            points[i * 5] = x0 + (x1 - x0) * i / (n - 1)
            points[i * 5 + 1] = y0 + (y1 - y0) * i / (n - 1)
            points[i * 5 + 2] = 0.5f
            points[i * 5 + 4] = i * 4f
        }
        val stroke = NativeEngine.strokeBegin(page, brush, 0xFF203040.toInt(), 3f, 1f, 0, 1_000L)
        NativeEngine.strokeAdd(stroke, points, n, null, 0)
        assertTrue(NativeEngine.strokeEnd(stroke, FloatArray(4)) > 0)
    }

    @Test
    fun aPdfThatTakesItsTimeKeepsNoInkWaiting() {
        ink(20f, 20f, 200f, 60f)
        pdfGate = CountDownLatch(1)
        val tiles = open()
        tiles.beginFrame()
        // The PDF comes first in every respect: asked for earlier and nearer to the centre.
        for (col in 0 until 6) tiles.request(key(TileGrid.LAYER_PDF, col), 0, col.toFloat())
        waitUntil(message = "the PDF at work") { pdfAtWork.get() > 0 }
        tiles.request(key(TileGrid.LAYER_INK, 0), 0, 100f)
        waitUntil(2_000, "the ink while the PDF is at work") { tiles.get(key(TileGrid.LAYER_INK, 0))?.bitmap != null }
        assertEquals("a PDF renders one tile at a time, the others need no worker", 1, pdfMost.get())
        pdfGate.countDown()
        waitUntil(message = "all of the PDF") { pdfDone.get() == 6 && tiles.isIdle }
        assertTrue((0 until 6).all { tiles.get(key(TileGrid.LAYER_PDF, it))?.ready == true })
    }

    @Test
    fun aSingleWorkerDrawsTheInkFirst() {
        pdfGate = CountDownLatch(1)
        val tiles = open(workers = 1)
        tiles.beginFrame()
        for (col in 0 until 4) tiles.request(key(TileGrid.LAYER_PDF, col), 0, col.toFloat())
        waitUntil(message = "the PDF at work") { pdfAtWork.get() > 0 }
        for (col in 0 until 3) tiles.request(key(TileGrid.LAYER_INK, col), 0, 100f + col)
        tiles.request(key(TileGrid.LAYER_INK, 9), 1, 0f)
        pdfGate.countDown()
        waitUntil(message = "everything") { tiles.isIdle }
        assertEquals(listOf("pdf", "ink", "ink", "ink", "pdf", "pdf", "pdf", "ink"), order.toList())
    }

    @Test
    fun aPageIsLetGoAsSoonAsNobodyRendersIt() {
        // The GPU takes its time: that must not keep a page from being saved and closed.
        val gpu = CountDownLatch(1)
        ink(20f, 20f, 200f, 60f)
        val tiles = open(GpuUploads(prepare = { gpu.await() }))
        tiles.beginFrame()
        tiles.request(key(TileGrid.LAYER_INK, 0), 0, 0f)
        waitUntil(message = "the render") { order.isNotEmpty() }
        var released = false
        tiles.dropPage(SLOT) { released = true }
        waitUntil(message = "the release") { released }
        // The page is back with something else on it while the old tile is still on its way.
        ink(20f, 100f, 200f, 140f)
        var asked = 0
        tiles.onTileReady = { asked++ }
        tiles.beginFrame()
        tiles.request(key(TileGrid.LAYER_INK, 0), 0, 0f)
        gpu.countDown()
        waitUntil(message = "idle") { tiles.isIdle }
        assertEquals("the tile is asked for again", 1, asked)
        assertTrue("what the page was before is not shown", tiles.get(key(TileGrid.LAYER_INK, 0))!!.bitmap == null)
        tiles.beginFrame()
        tiles.request(key(TileGrid.LAYER_INK, 0), 0, 0f)
        waitUntil(message = "the new tile") { tiles.isIdle }
        assertTrue(fresh(key(TileGrid.LAYER_INK, 0))!!.sameAs(tiles.get(key(TileGrid.LAYER_INK, 0))!!.bitmap))
    }

    /** Leafed to a page and away again, twice, while one PDF tile takes its time: each time somebody waits to close it. */
    @Test
    fun everyoneWhoLetAPageGoIsToldWhenItIsFree() {
        pdfGate = CountDownLatch(1)
        val tiles = open()
        tiles.beginFrame()
        tiles.request(key(TileGrid.LAYER_PDF, 0), 0, 0f)
        waitUntil(message = "the PDF at work") { pdfAtWork.get() > 0 }
        val told = ArrayList<Int>()
        for (i in 1..3) tiles.dropPage(SLOT) { told += i }
        assertEquals(emptyList<Int>(), told)
        pdfGate.countDown()
        waitUntil(message = "idle") { tiles.isIdle }
        waitUntil(message = "the last one") { 3 in told }
        assertEquals(listOf(1, 2, 3), told)
    }

    @Test
    fun tilesAreOnTheirWayToTheGpuBeforeAnyFrameCanShowThem() {
        for (i in 0 until 8) ink(20f + 256f * i, 20f, 200f + 256f * i, 60f)
        val prepared = Collections.synchronizedList(ArrayList<Bitmap>())
        val tiles = open(GpuUploads(prepare = { prepared += it }))
        var installed = 0
        tiles.onTileReady = {
            val shown = (0 until 8).mapNotNull { tiles.get(key(TileGrid.LAYER_INK, it))?.bitmap }
            assertTrue("every bitmap was handed over first", prepared.containsAll(shown))
            installed = shown.size
        }
        tiles.beginFrame()
        for (col in 0 until 8) tiles.request(key(TileGrid.LAYER_INK, col), 0, col.toFloat())
        tiles.request(key(TileGrid.LAYER_HIGHLIGHT, 0), 0, 0f)
        waitUntil(message = "all tiles") { tiles.isIdle }
        assertEquals(8, installed)
        assertEquals("one upload per tile, none for the empty one", 8, prepared.size)
    }

    @Test
    fun aStaleTileIsCompletedWithExactlyThePixelsOfANewOne() {
        val prepared = Collections.synchronizedList(ArrayList<Bitmap>())
        val tiles = open(GpuUploads(prepare = { prepared += it }))
        val random = Random(5)
        val brushes = listOf(NativeEngine.BRUSH_BALLPOINT, NativeEngine.BRUSH_PENCIL, NativeEngine.BRUSH_HIGHLIGHTER, NativeEngine.BRUSH_FOUNTAIN)
        val keys = listOf(TileGrid.LAYER_INK, TileGrid.LAYER_HIGHLIGHT).flatMap { layer -> (0 until 2).map { key(layer, it) } }
        val dirty = FloatArray(4)
        var kept = 0
        for (step in 0 until 40) {
            fun x() = random.nextFloat() * 500f
            fun y() = random.nextFloat() * 250f
            when {
                step % 9 == 8 -> assertTrue(NativeEngine.undo(page, dirty))
                step % 7 == 6 -> {
                    val erase = NativeEngine.eraseBegin(page, NativeEngine.ERASE_PIXEL, 6f, NativeEngine.KIND_STROKE)
                    NativeEngine.eraseMove(erase, floatArrayOf(x(), y(), x(), y()), 2, dirty)
                    NativeEngine.eraseEnd(erase)
                }
                else -> ink(x(), y(), x(), y(), brushes[random.nextInt(brushes.size)])
            }
            // Everything is asked for again, whether it changed or not.
            tiles.invalidatePage(SLOT)
            repeat(4) { tiles.beginFrame() }
            val before = keys.map { tiles.get(it)?.bitmap }
            for (key in keys) tiles.request(key, 0, 0f)
            waitUntil(message = "step $step") { tiles.isIdle }
            keys.forEachIndexed { i, key ->
                val tile = tiles.get(key)!!
                assertTrue(tile.ready && !tile.stale)
                assertEquals(NativeEngine.pageRevision(page), tile.revision)
                val fresh = fresh(key)
                val bitmap = tile.bitmap
                if (fresh == null) assertTrue("step $step: nothing there", bitmap == null) else assertTrue("step $step, tile $i", fresh.sameAs(bitmap))
                if (bitmap != null && bitmap === before[i]) kept++
            }
        }
        assertTrue("a tile that did not change keeps its bitmap ($kept)", kept > 20)
        assertTrue("and is not uploaded again", prepared.size + kept <= keys.size * 40)
    }

    /** The tile [key] rendered from nothing, null when it is empty. */
    private fun fresh(key: Long): Bitmap? {
        val buffer = ByteBuffer.allocateDirect(TileGrid.TILE_PX * TileGrid.TILE_PX * 4)
        val layer = if (TileGrid.layerOf(key) == TileGrid.LAYER_INK) NativeEngine.LAYER_INK else NativeEngine.LAYER_HIGHLIGHT
        val drawn = NativeEngine.renderTile(page, layer, TileGrid.originX(key), TileGrid.originY(key), TileGrid.levelScale(LEVEL), TileGrid.TILE_PX, TileGrid.TILE_PX, buffer, InkGround.NONE.flags)
        if (drawn == 0) return null
        return Bitmap.createBitmap(TileGrid.TILE_PX, TileGrid.TILE_PX, Bitmap.Config.ARGB_8888).also { EnginePixels.copy(buffer, it) }
    }

    /** Quick writing: the next stroke makes the tile stale before it is on the screen, with the first stroke in it. */
    @Test
    fun aTileShowsTheStrokesItWasRenderedWithEvenWhenMoreHaveCome() {
        val gpu = CountDownLatch(1)
        ink(20f, 20f, 100f, 60f)
        val first = NativeEngine.pageRevision(page)
        val rendered = CountDownLatch(1)
        val tiles = open(GpuUploads(prepare = { rendered.countDown(); gpu.await() }))
        val key = key(TileGrid.LAYER_INK, 0)
        fun current(revision: Long) = tiles.isCurrent(SLOT, TileGrid.LAYER_INK, LEVEL, 20f, 20f, 100f, 60f, 0f, 0f, revision, IntArray(4))
        tiles.beginFrame()
        tiles.request(key, 0, 0f)
        waitUntil(message = "the first stroke rendered") { rendered.count == 0L }
        assertFalse(current(first))
        ink(20f, 70f, 100f, 90f)
        val second = NativeEngine.pageRevision(page)
        tiles.invalidateLayer(SLOT, TileGrid.LAYER_INK, 20f, 70f, 100f, 90f)
        gpu.countDown()
        waitUntil(message = "the tile") { tiles.isIdle }
        assertTrue("there is more to come", tiles.get(key)!!.stale)
        assertTrue("the first stroke is there", current(first))
        assertFalse("the second one is not", current(second))
    }

    @Test
    fun aPrefetchedTilePushesOutOldOnesButNotItsLike() {
        for (i in 0 until 40) ink(20f + 256f * i, 20f, 200f + 256f * i, 60f)
        val tiles = open()
        tiles.budgetBytes = 10L * TileGrid.TILE_PX * TileGrid.TILE_PX * 4
        fun ready(cols: IntRange) = cols.count { tiles.get(key(TileGrid.LAYER_INK, it))?.bitmap != null }

        /** Frames of a view of four tiles from [col] on, with as many beside it, until nothing more is asked for. */
        fun look(col: Int, beside: Int): Int {
            var frames = 0
            do {
                tiles.beginFrame()
                for (i in 0 until 4 + beside) {
                    val key = key(TileGrid.LAYER_INK, col + i)
                    val tile = tiles.get(key)
                    if (tile?.ready == true) tiles.touch(tile) else tiles.request(key, if (i < 4) 0 else 1, 0f)
                }
                val asked = !tiles.isIdle
                waitUntil(message = "idle") { tiles.isIdle }
                assertTrue("it never ends", ++frames < 20)
            } while (asked)
            return frames
        }
        look(0, beside = 4)
        assertEquals(8, ready(0..7))
        // somewhere else: what is old goes
        look(12, beside = 4)
        assertEquals("the view and what is beside it", 8, ready(12..19))
        // more than fits
        look(24, beside = 12)
        assertEquals("the view", 4, ready(24..27))
        assertEquals("and as many as there is room for", 10, ready(24..39))
        assertTrue(tiles.usedBytes <= tiles.budgetBytes)
    }

    @Test
    fun anEndlessPageDoesNotFillTheMemoryWithEmptyTiles() {
        val tiles = open()
        // Far over an empty whiteboard, a screen of 24 tiles at a time.
        for (screen in 0 until 400) {
            tiles.beginFrame()
            for (i in 0 until 24) tiles.request(key(TileGrid.LAYER_INK, screen * 6 + i % 6, i / 6), 0, 0f)
            waitUntil(message = "the screen") { tiles.isIdle }
        }
        val known = (0 until 400 * 24).count { tiles.get(key(TileGrid.LAYER_INK, it / 24 * 6 + it % 24 % 6, it % 24 / 6)) != null }
        assertTrue("$known tiles are remembered", known <= 2_100)
        for (i in 0 until 24) assertTrue("the screen is complete", tiles.get(key(TileGrid.LAYER_INK, 399 * 6 + i % 6, i / 6))!!.ready)
        assertEquals("nothing was drawn", 0L, tiles.usedBytes)
    }

    private companion object {
        const val SLOT = 1
        const val LEVEL = 2
    }
}
