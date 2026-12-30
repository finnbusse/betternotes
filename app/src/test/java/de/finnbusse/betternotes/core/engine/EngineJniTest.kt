package de.finnbusse.betternotes.core.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.BoxElement
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan
import de.finnbusse.betternotes.testing.Devices
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlinx.serialization.builtins.ListSerializer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Exercises the real native library end to end through [NativeEngine]: every call below crosses
 * JNI into the Rust engine built for the host.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class EngineJniTest {
    private lateinit var dir: File
    private val dirty = FloatArray(4)
    private val openPages = mutableListOf<Long>()

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("bn-engine-jni").toFile()
    }

    @After
    fun tearDown() {
        openPages.forEach { runCatching { NativeEngine.pageClose(it) } }
        dir.deleteRecursively()
    }

    private fun open(name: String = "page.bnp"): Long = NativeEngine.pageOpen(File(dir, name).path).also { openPages += it }

    /** `x, y` pairs to `strokeAdd` samples with neutral pressure, 4 ms apart starting at [startMs]. */
    private fun samples(xy: FloatArray, startMs: Float = 0f): FloatArray {
        val out = FloatArray(xy.size / 2 * 5)
        for (i in 0 until xy.size / 2) {
            out[i * 5] = xy[i * 2]
            out[i * 5 + 1] = xy[i * 2 + 1]
            out[i * 5 + 2] = 0.5f
            out[i * 5 + 3] = 0f
            out[i * 5 + 4] = startMs + i * 4f
        }
        return out
    }

    /** Points about 2 pt apart along the polyline through [corners] (`x, y` pairs). */
    private fun trace(vararg corners: Float): FloatArray {
        val points = mutableListOf(corners[0], corners[1])
        for (i in 0 until corners.size / 2 - 1) {
            val (x0, y0, x1, y1) = listOf(corners[i * 2], corners[i * 2 + 1], corners[i * 2 + 2], corners[i * 2 + 3])
            val steps = maxOf(1, (Math.hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()) / 2.0).toInt())
            for (s in 1..steps) {
                points += x0 + (x1 - x0) * s / steps
                points += y0 + (y1 - y0) * s / steps
            }
        }
        return points.toFloatArray()
    }

    /** Draws a stroke through [xy] in batches of four samples and returns its element id. */
    private fun draw(
        page: Long,
        xy: FloatArray,
        brush: Int = NativeEngine.BRUSH_BALLPOINT,
        argb: Int = 0xFF000000.toInt(),
        width: Float = 4f,
        timeMs: Long = 1_000,
        flags: Int = 0,
    ): Long {
        val stroke = NativeEngine.strokeBegin(page, brush, argb, width, 1f, flags, timeMs)
        assertNotEquals(0L, stroke)
        val all = samples(xy)
        val n = xy.size / 2
        var at = 0
        while (at < n) {
            val batch = minOf(4, n - at)
            val delta = NativeEngine.strokeAdd(stroke, all.copyOfRange(at * 5, (at + batch) * 5), batch, null, 0)
            checkWire(delta)
            at += batch
        }
        val id = NativeEngine.strokeEnd(stroke, dirty)
        assertTrue("stroke was added", id > 0)
        assertTrue("dirty rect is set", dirty.none { it.isNaN() } && dirty[0] < dirty[2] && dirty[1] < dirty[3])
        return id
    }

    /** Validates the `strokeAdd` wire format and returns `(reset, frozenCount, tailCount)`. */
    private fun checkWire(delta: FloatArray): Triple<Boolean, Int, Int> {
        assertTrue(delta.size >= 3)
        val frozen = delta[1].toInt()
        val tail = delta[2].toInt()
        var at = 3
        repeat(frozen + tail) {
            val vertices = delta[at].toInt()
            assertTrue("a contour has at least three vertices", vertices >= 3)
            at += 1 + vertices * 2
        }
        assertEquals("contours fill the array exactly", delta.size, at)
        assertTrue(delta.all { it.isFinite() })
        return Triple(delta[0] != 0f, frozen, tail)
    }

    private fun tile(page: Long, layer: Int, w: Int = 128, h: Int = 96, scale: Float = 1f, flags: Int = 0): Pair<Int, ByteBuffer> {
        val buffer = ByteBuffer.allocateDirect(w * h * 4)
        // Garbage in: the engine must overwrite everything.
        while (buffer.hasRemaining()) buffer.put(0x5A)
        buffer.clear()
        return NativeEngine.renderTile(page, layer, 0f, 0f, scale, w, h, buffer, flags) to buffer
    }

    /** Premultiplied RGBA pixel as `0xRRGGBBAA`. */
    private fun ByteBuffer.pixel(x: Int, y: Int, w: Int = 128): Long {
        val at = (y * w + x) * 4
        return (0 until 4).fold(0L) { acc, i -> (acc shl 8) or (get(at + i).toLong() and 0xFF) }
    }

    private fun bytes(buffer: ByteBuffer): ByteArray = ByteArray(buffer.capacity()).also { buffer.duplicate().apply { clear() }.get(it) }

    @Test
    fun drawRenderSaveReopen() {
        assertEquals(NativeEngine.ABI, NativeEngine.abiVersion())
        val file = File(dir, "page.bnp")
        val page = open()
        assertNotEquals(0L, page)
        assertEquals("same path, same handle", page, NativeEngine.pageOpen(File(dir, "./page.bnp").path))
        NativeEngine.pageClose(page) // drop the second reference again
        assertFalse(NativeEngine.pageIsDirty(page))
        assertFalse("a clean page writes no file", NativeEngine.pageSave(page))
        assertFalse(file.exists())
        assertFalse(NativeEngine.pageContentBounds(page, dirty))
        assertEquals(0, tile(page, NativeEngine.LAYER_INK).first)

        val line = draw(page, trace(10f, 20f, 110f, 20f))
        val marker = draw(page, trace(10f, 60f, 110f, 60f), brush = NativeEngine.BRUSH_HIGHLIGHTER, argb = 0x80FFE000.toInt(), width = 12f)
        assertTrue(marker > line)
        assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_STROKE))
        assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_HIGHLIGHT))
        assertEquals(2, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertEquals(2L, NativeEngine.pageRevision(page))
        assertTrue(NativeEngine.pageContentBounds(page, dirty))
        assertTrue(dirty[0] < 10f && dirty[2] > 110f && dirty[1] < 20f && dirty[3] > 60f)

        val (inkDrawn, ink) = tile(page, NativeEngine.LAYER_INK)
        assertEquals(1, inkDrawn)
        assertEquals("opaque black ink", 0x000000FFL, ink.pixel(60, 20))
        assertEquals("transparent paper", 0L, ink.pixel(60, 40))
        assertEquals("the highlighter is on its own layer", 0L, ink.pixel(60, 60))
        val (highlightDrawn, highlight) = tile(page, NativeEngine.LAYER_HIGHLIGHT)
        assertEquals(1, highlightDrawn)
        assertEquals("highlights are rendered opaque", 0xFFE000FFL, highlight.pixel(60, 60))
        assertEquals(0L, highlight.pixel(60, 20))

        assertTrue(NativeEngine.pageIsDirty(page))
        assertTrue(NativeEngine.pageSave(page))
        assertTrue(file.length() > 20)
        assertFalse(NativeEngine.pageIsDirty(page))
        assertFalse(NativeEngine.pageSave(page))

        NativeEngine.pageClose(page)
        openPages.clear()
        assertThrows(IllegalStateException::class.java) { NativeEngine.pageRevision(page) }
        val reopened = open()
        assertNotEquals("handles are not reused", page, reopened)
        assertEquals(2, NativeEngine.pageElementCount(reopened, NativeEngine.KIND_ALL))
        assertEquals(0L, NativeEngine.pageRevision(reopened))
        assertArrayEquals("the reloaded page renders identically", bytes(ink), bytes(tile(reopened, NativeEngine.LAYER_INK).second))
        assertArrayEquals(bytes(highlight), bytes(tile(reopened, NativeEngine.LAYER_HIGHLIGHT).second))
        // New ids continue after the stored ones.
        assertTrue(draw(reopened, trace(10f, 80f, 50f, 80f)) > marker)
    }

    @Test
    fun wetInkDeltasFreezeAndPredict() {
        val page = open()
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF102030.toInt(), 2f, 1f, 0, 5)
        val path = samples(trace(10f, 10f, 200f, 40f, 40f, 80f))
        var frozenTotal = 0
        var at = 0
        while (at < path.size / 5) {
            val batch = minOf(3, path.size / 5 - at)
            val predicted = path.copyOfRange(at * 5, minOf(path.size, (at + batch + 2) * 5))
            val (reset, frozen, tail) = checkWire(
                NativeEngine.strokeAdd(stroke, path.copyOfRange(at * 5, (at + batch) * 5), batch, predicted, predicted.size / 5),
            )
            assertFalse(reset)
            assertTrue("there is always a tail while drawing", tail >= 1)
            frozenTotal += frozen
            at += batch
        }
        assertTrue("long strokes freeze geometry while the pen is down", frozenTotal >= 1)
        NativeEngine.strokeCancel(stroke)
        assertEquals(0, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeEnd(stroke, dirty) }
    }

    @Test
    fun samplesFedWithTheirEventsShowInTheNextGeometry() {
        val page = open()
        val path = samples(trace(10f, 10f, 200f, 40f, 40f, 80f))
        val n = path.size / 5
        val (whole, events) = List(2) { NativeEngine.strokeBegin(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF102030.toInt(), 2f, 1f, 0, 5) }
        for (at in 0 until n) NativeEngine.strokeFeed(events, path.copyOfRange(at * 5, at * 5 + 5), 1)
        val ink = NativeEngine.strokeAdd(whole, path, n, null, 0)
        assertArrayEquals(ink, NativeEngine.strokeAdd(events, path, 0, null, 0), 0f)
        assertTrue(checkWire(ink).second >= 1)
        assertEquals("nothing new since", 0, checkWire(NativeEngine.strokeAdd(events, path, 0, null, 0)).second)
        NativeEngine.strokeCancel(whole)
        assertTrue(NativeEngine.strokeEnd(events, dirty) > 0)
    }

    @Test
    fun undoRedoAndErasers() {
        val page = open()
        assertFalse(NativeEngine.canUndo(page))
        assertFalse(NativeEngine.undo(page, dirty))
        assertTrue("nothing changed: NaN", dirty.all { it.isNaN() })
        val first = draw(page, trace(10f, 20f, 110f, 20f))
        draw(page, trace(10f, 60f, 110f, 60f))
        assertTrue(NativeEngine.canUndo(page))

        assertTrue(NativeEngine.undo(page, dirty))
        assertTrue("only the second stroke is dirty", dirty[1] > 40f && dirty[3] > 60f)
        assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_STROKE))
        assertTrue(NativeEngine.canRedo(page))
        assertTrue(NativeEngine.redo(page, dirty))
        assertFalse(NativeEngine.redo(page, dirty))
        assertEquals(2, NativeEngine.pageElementCount(page, NativeEngine.KIND_STROKE))

        // Stroke eraser: one gesture across both lines is one undo step.
        val erase = NativeEngine.eraseBegin(page, NativeEngine.ERASE_STROKE, 3f, NativeEngine.KIND_STROKE)
        assertFalse(NativeEngine.eraseMove(erase, floatArrayOf(60f, 5f), 1, dirty))
        assertTrue(dirty.all { it.isNaN() })
        assertTrue(NativeEngine.eraseMove(erase, floatArrayOf(60f, 30f, 60f, 70f), 2, dirty))
        assertTrue(dirty[0] < 10f && dirty[2] > 110f)
        assertTrue(NativeEngine.eraseEnd(erase))
        assertEquals(0, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertEquals(0, tile(page, NativeEngine.LAYER_INK).first)
        assertTrue(NativeEngine.undo(page, dirty))
        assertEquals(2, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))

        // Pixel eraser: cuts the first line in two.
        val pixel = NativeEngine.eraseBegin(page, NativeEngine.ERASE_PIXEL, 6f, NativeEngine.KIND_ALL)
        assertTrue(NativeEngine.eraseMove(pixel, floatArrayOf(60f, 20f), 1, dirty))
        assertTrue(NativeEngine.eraseEnd(pixel))
        assertEquals(3, NativeEngine.pageElementCount(page, NativeEngine.KIND_STROKE))
        val (_, ink) = tile(page, NativeEngine.LAYER_INK)
        assertEquals("the gap is empty", 0L, ink.pixel(60, 20))
        assertEquals(0x000000FFL, ink.pixel(30, 20))
        assertEquals(0x000000FFL, ink.pixel(95, 20))
        assertEquals("the original stroke is gone", 0L, NativeEngine.elementHit(page, 60f, 20f, 1f, NativeEngine.KIND_ALL))
        assertNotEquals(first, NativeEngine.elementHit(page, 30f, 20f, 1f, NativeEngine.KIND_ALL))
        assertTrue(NativeEngine.undo(page, dirty))
        assertEquals(first, NativeEngine.elementHit(page, 60f, 20f, 1f, NativeEngine.KIND_ALL))
    }

    @Test
    fun selectionTransformAndClipboard() {
        val page = open()
        val top = draw(page, trace(10f, 20f, 110f, 20f), timeMs = 100)
        val bottom = draw(page, trace(10f, 60f, 110f, 60f), timeMs = 200)
        val marker = draw(page, trace(10f, 80f, 110f, 80f), brush = NativeEngine.BRUSH_HIGHLIGHTER, argb = 0xFF00FF00.toInt(), width = 10f)

        // A lasso around the top line.
        val lasso = floatArrayOf(0f, 5f, 125f, 5f, 125f, 35f, 0f, 35f)
        assertEquals(1, NativeEngine.selectLasso(page, lasso, 4, NativeEngine.KIND_ALL, dirty))
        assertArrayEquals(longArrayOf(top), NativeEngine.selectionIds(page))
        val bounds = FloatArray(4)
        assertEquals(NativeEngine.KIND_STROKE, NativeEngine.selectionBounds(page, bounds))
        assertTrue(bounds[0] in 7f..10f && bounds[2] in 110f..113f && bounds[1] in 17f..18.5f && bounds[3] in 21.5f..23f)

        // The selection sprite and the tiles without the selection.
        val sprite = ByteBuffer.allocateDirect(128 * 96 * 4)
        assertEquals(1, NativeEngine.renderSelection(page, 0f, 0f, 1f, 128, 96, sprite))
        assertEquals(0x000000FFL, sprite.pixel(60, 20))
        assertEquals(0L, sprite.pixel(60, 60))
        val (_, rest) = tile(page, NativeEngine.LAYER_INK, flags = NativeEngine.RENDER_SKIP_SELECTED)
        assertEquals(0L, rest.pixel(60, 20))
        assertEquals(0x000000FFL, rest.pixel(60, 60))

        // Move it down by 20 pt and make it red and thinner.
        assertTrue(NativeEngine.selectionTransform(page, floatArrayOf(1f, 0f, 0f, 1f, 0f, 20f), dirty))
        assertTrue("old and new place are dirty", dirty[1] < 19f && dirty[3] > 41f)
        assertTrue(NativeEngine.selectionSetColor(page, 0xFFFF0000.toInt(), dirty))
        assertFalse(NativeEngine.selectionSetColor(page, 0xFFFF0000.toInt(), dirty))
        assertTrue(NativeEngine.selectionScaleWidth(page, 0.5f, dirty))
        var ink = tile(page, NativeEngine.LAYER_INK).second
        assertEquals(0L, ink.pixel(60, 20))
        assertEquals("red at the new place", 0xFF0000FFL, ink.pixel(60, 40))
        assertEquals(top, NativeEngine.elementHit(page, 60f, 40f, 0.5f, NativeEngine.KIND_STROKE))

        // Other ways to select.
        assertEquals(1, NativeEngine.selectAt(page, 60f, 61f, 2f, NativeEngine.KIND_ALL, dirty))
        assertArrayEquals(longArrayOf(bottom), NativeEngine.selectionIds(page))
        assertEquals(2, NativeEngine.selectRect(page, 0f, 30f, 120f, 70f, NativeEngine.KIND_STROKE, dirty))
        assertEquals(3, NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty))
        assertEquals(NativeEngine.KIND_STROKE or NativeEngine.KIND_HIGHLIGHT, NativeEngine.selectionBounds(page, bounds))
        assertEquals(2, NativeEngine.selectIds(page, longArrayOf(marker, top, 9999), dirty))
        assertArrayEquals(longArrayOf(top, marker), NativeEngine.selectionIds(page))

        // Duplicate, reorder, delete.
        assertEquals(2, NativeEngine.selectionDuplicate(page, 0f, 100f, dirty))
        val copies = NativeEngine.selectionIds(page)
        assertEquals(2, copies.size)
        assertTrue(copies.all { it > marker })
        assertEquals(5, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertTrue(NativeEngine.selectionReorder(page, false, dirty))
        assertFalse(NativeEngine.selectionReorder(page, false, dirty))
        assertTrue(NativeEngine.selectionDelete(page, dirty))
        assertEquals(3, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertEquals(0, NativeEngine.selectionIds(page).size)
        assertFalse(NativeEngine.selectionClear(page, dirty))

        // Copy to another page; the clipboard is shared by all pages.
        assertEquals(1, NativeEngine.selectIds(page, longArrayOf(bottom), dirty))
        assertEquals(1, NativeEngine.selectionCopy(page))
        assertEquals(1, NativeEngine.clipboardCount())
        val other = open("other.bnp")
        assertEquals(1, NativeEngine.clipboardPaste(other, 300f, 300f, 4242, dirty))
        assertTrue(dirty[0] < 300f && dirty[2] > 300f)
        val pasted = NativeEngine.selectionIds(other).single()
        assertEquals(4242L, NativeEngine.elementTime(other, pasted))
        assertEquals(200L, NativeEngine.elementTime(page, bottom))
        assertEquals(0L, NativeEngine.elementTime(page, 987654))
        assertEquals(pasted, NativeEngine.elementHit(other, 300f, 300f, 1f, NativeEngine.KIND_STROKE))
        assertTrue(NativeEngine.selectionClear(other, dirty))

        // Selection is not undoable, edits are; undo clears the selection.
        ink = tile(page, NativeEngine.LAYER_INK).second
        assertEquals(0xFF0000FFL, ink.pixel(60, 40))
        while (NativeEngine.canUndo(page)) NativeEngine.undo(page, dirty)
        assertEquals(0, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        assertEquals(0, NativeEngine.selectionIds(page).size)
    }

    @Test
    fun boxElementsRoundTripThroughJson() {
        val page = open()
        val image = ImagePayload(asset = "photo \"1\".jpg", crop = listOf(0.1f, 0f, 0.9f, 1f), opacity = 0.5f)
        val text = TextPayload(
            text = "Zeile 1\nZeile \"2\" \\ ✓ 😀\tTab",
            spans = listOf(TextSpan(start = 0, end = 5, bold = true, color = 0xFF112233.toInt())),
            fontSize = 18f,
        )
        val imageJson = ElementJson.encodeToString(ImagePayload.serializer(), image)
        val textJson = ElementJson.encodeToString(TextPayload.serializer(), text)
        val matrix = floatArrayOf(1f, 0f, 0f, 1f, 30f, 40f)
        val imageId = NativeEngine.elementAdd(page, NativeEngine.KIND_IMAGE, matrix, 120f, 80f, imageJson, 1_700_000_000_000)
        val textId = NativeEngine.elementAdd(page, NativeEngine.KIND_TEXT, floatArrayOf(0f, 1f, -1f, 0f, 300f, 50f), 100f, 40f, textJson, 1_700_000_000_500)
        assertTrue(imageId > 0 && textId > imageId)
        assertThrows(IllegalStateException::class.java) { NativeEngine.elementAdd(page, NativeEngine.KIND_STROKE, matrix, 1f, 1f, "", 0) }

        fun elements(mask: Int = NativeEngine.KIND_ALL): List<BoxElement> =
            ElementJson.decodeFromString(ListSerializer(BoxElement.serializer()), NativeEngine.elementsJson(page, mask))

        val all = elements()
        assertEquals(listOf(imageId, textId), all.map { it.id })
        assertEquals(BoxElement(imageId, NativeEngine.KIND_IMAGE, matrix.toList(), 120f, 80f, imageJson, 1_700_000_000_000), all[0])
        assertEquals(image, ElementJson.decodeFromString(ImagePayload.serializer(), all[0].payload))
        assertEquals(text, ElementJson.decodeFromString(TextPayload.serializer(), all[1].payload))
        assertEquals(listOf(0f, 1f, -1f, 0f, 300f, 50f), all[1].m)
        assertEquals(listOf(textId), elements(NativeEngine.KIND_TEXT).map { it.id })
        assertEquals(emptyList<BoxElement>(), elements(NativeEngine.KIND_STROKE))
        assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_IMAGE))

        // Hit testing respects the matrix: the text box is rotated by 90° around (300, 50).
        assertEquals(imageId, NativeEngine.elementHit(page, 100f, 100f, 0f, NativeEngine.KIND_ALL))
        assertEquals(textId, NativeEngine.elementHit(page, 280f, 100f, 0f, NativeEngine.KIND_ALL))
        assertEquals(0L, NativeEngine.elementHit(page, 280f, 100f, 0f, NativeEngine.KIND_IMAGE))
        assertEquals(1_700_000_000_500, NativeEngine.elementTime(page, textId))

        // Selection and replay flags.
        assertEquals(1, NativeEngine.selectAt(page, 100f, 100f, 0f, NativeEngine.KIND_ALL, dirty))
        assertEquals(NativeEngine.KIND_IMAGE, NativeEngine.selectionBounds(page, dirty))
        assertArrayEquals(floatArrayOf(30f, 40f, 150f, 120f), dirty, 0f)
        assertTrue(NativeEngine.replaySet(page, 1_699_999_999_000, 1_700_000_001_000, 1_700_000_000_200, dirty))
        assertFalse("same cursor, nothing changes", NativeEngine.replaySet(page, 1_699_999_999_000, 1_700_000_001_000, 1_700_000_000_200, dirty))
        assertEquals(listOf(true to false, false to true), elements().map { it.sel to it.dim })
        assertTrue(NativeEngine.replayClear(page, dirty))
        assertFalse(NativeEngine.replayClear(page, dirty))

        // Transforming the selection pre-multiplies the box matrix.
        assertTrue(NativeEngine.selectionTransform(page, floatArrayOf(2f, 0f, 0f, 2f, 0f, 0f), dirty))
        assertEquals(listOf(2f, 0f, 0f, 2f, 60f, 80f), elements()[0].m)
        assertTrue(NativeEngine.selectionClear(page, dirty))

        // Editing boxes.
        val newText = ElementJson.encodeToString(TextPayload.serializer(), text.copy(text = "neu"))
        assertTrue(NativeEngine.elementSetPayload(page, textId, newText))
        assertFalse(NativeEngine.elementSetPayload(page, textId, newText))
        assertFalse(NativeEngine.elementSetPayload(page, 4711, newText))
        assertTrue(NativeEngine.elementSetBox(page, textId, 150f, 60f, null))
        assertTrue(NativeEngine.elementSetBox(page, textId, 150f, 60f, floatArrayOf(1f, 0f, 0f, 1f, 5f, 6f)))
        val edited = elements(NativeEngine.KIND_TEXT).single()
        assertEquals("neu", ElementJson.decodeFromString(TextPayload.serializer(), edited.payload).text)
        assertEquals(listOf(150f, 60f) to listOf(1f, 0f, 0f, 1f, 5f, 6f), listOf(edited.w, edited.h) to edited.m)

        assertTrue(NativeEngine.elementRemove(page, imageId, dirty))
        assertFalse(NativeEngine.elementRemove(page, imageId, dirty))
        assertEquals(listOf(textId), elements().map { it.id })
        assertTrue(NativeEngine.undo(page, dirty))
        assertEquals(2, elements().size)

        // Boxes survive saving.
        assertTrue(NativeEngine.pageSave(page))
        NativeEngine.pageClose(page)
        openPages.clear()
        val reopened = open()
        val restored = ElementJson.decodeFromString(ListSerializer(BoxElement.serializer()), NativeEngine.elementsJson(reopened, NativeEngine.KIND_ALL))
        assertEquals(listOf(imageId, textId), restored.map { it.id })
        assertEquals(image, ElementJson.decodeFromString(ImagePayload.serializer(), restored[0].payload))
    }

    @Test
    fun shapesOutlinesAndHandwriting() {
        val page = open()
        // Hold-to-shape: a rough rectangle becomes a clean one.
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF0000FF.toInt(), 2f, 1f, 0, 10)
        val rough = samples(trace(20f, 20f, 120f, 22f, 121f, 80f, 19f, 79f, 20f, 21f))
        checkWire(NativeEngine.strokeAdd(stroke, rough, rough.size / 5, null, 0))
        assertEquals(NativeEngine.SHAPE_NONE, NativeEngine.strokeSnapShape(stroke, 1 shl NativeEngine.SHAPE_LINE, 0.35f, null, NativeEngine.SNAP_CATCHES))
        assertEquals(NativeEngine.SHAPE_RECTANGLE, NativeEngine.strokeSnapShape(stroke, NativeEngine.SHAPE_MASK_ALL, 0.35f, null, NativeEngine.SNAP_CATCHES))
        val (reset, frozen, tail) = checkWire(NativeEngine.strokeAdd(stroke, samples(floatArrayOf(20f, 21f), 900f), 1, null, 0))
        assertTrue(reset && frozen == 0 && tail >= 1)
        val rectangle = NativeEngine.strokeEnd(stroke, dirty)
        assertTrue(rectangle > 0)
        val (_, ink) = tile(page, NativeEngine.LAYER_INK, w = 160, h = 100)
        assertTrue("top edge", (18..24).any { ink.pixel(70, it, 160) == 0x0000FFFFL })
        assertEquals("inside is empty", 0L, ink.pixel(70, 50, 160))

        // Shape tool: drag an ellipse.
        val drag = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_SHAPE, 0xFF000000.toInt(), 2f, 1f, 0, 20)
        NativeEngine.strokeAdd(drag, samples(floatArrayOf(200f, 20f)), 1, null, 0)
        NativeEngine.strokeSetShape(drag, NativeEngine.SHAPE_ELLIPSE, 0.35f, null, NativeEngine.SNAP_CATCHES)
        val (dragReset, _, dragTail) = checkWire(NativeEngine.strokeAdd(drag, samples(floatArrayOf(300f, 80f), 4f), 1, null, 0))
        assertTrue(dragReset && dragTail >= 1)
        assertTrue(NativeEngine.strokeEnd(drag, dirty) > rectangle)
        assertArrayEquals(floatArrayOf(199f, 19f, 301f, 81f), dirty, 1.5f)

        // Straightened highlighter and some handwriting on two lines.
        draw(page, trace(20f, 150f, 80f, 152f, 150f, 149f, 220f, 151f), brush = NativeEngine.BRUSH_HIGHLIGHTER, width = 14f, flags = NativeEngine.STROKE_STRAIGHTEN)
        val words = mutableListOf<Long>()
        for (line in 0 until 2) {
            for (letter in 0 until 3) {
                val x = 20f + letter * 30f
                val y = 220f + line * 40f
                words += draw(page, trace(x, y, x + 8f, y + 14f, x + 16f, y, x + 24f, y + 14f), brush = NativeEngine.BRUSH_FOUNTAIN, width = 1.5f, timeMs = 1_000L * (line * 3 + letter + 1))
            }
        }

        // exportOutlines: u32 count, then per stroke argb, contour count, contours.
        val inkOutlines = ByteBuffer.wrap(NativeEngine.exportOutlines(page, NativeEngine.LAYER_INK)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8, inkOutlines.int)
        val colours = mutableListOf<Int>()
        repeat(8) {
            colours += inkOutlines.int
            val contours = inkOutlines.int
            assertTrue(contours >= 1)
            repeat(contours) {
                val vertices = inkOutlines.int
                assertTrue(vertices >= 3)
                repeat(vertices * 2) { assertTrue(inkOutlines.float.isFinite()) }
            }
        }
        assertFalse(inkOutlines.hasRemaining())
        assertEquals(0xFF0000FF.toInt(), colours[0])
        val highlightOutlines = ByteBuffer.wrap(NativeEngine.exportOutlines(page, NativeEngine.LAYER_HIGHLIGHT)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, highlightOutlines.int)
        highlightOutlines.int // argb
        assertEquals("a straightened highlighter stroke is a single contour", 1, highlightOutlines.int)

        // handwritingLines: shapes and highlighters are skipped, two lines in reading order.
        val lines = ByteBuffer.wrap(NativeEngine.handwritingLines(page, false)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, lines.int)
        val ids = mutableListOf<Long>()
        repeat(2) { line ->
            val (l, t, r, b) = List(4) { lines.float }
            assertTrue(l in 19f..21f && r in 103f..105f && t >= 219f + line * 40f && b <= 235f + line * 40f)
            assertEquals(3, lines.int)
            var previous = -1L
            repeat(3) {
                ids += lines.long
                val n = lines.int
                assertTrue(n >= 2)
                repeat(n) {
                    assertTrue(lines.float in 19f..105f)
                    assertTrue(lines.float in 219f..275f)
                    val time = lines.int.toLong()
                    assertTrue("time runs forward within a line", time >= previous)
                    previous = time
                }
            }
        }
        assertFalse(lines.hasRemaining())
        assertEquals(words, ids)
        assertEquals(1, NativeEngine.selectIds(page, longArrayOf(words[4]), dirty))
        val selected = ByteBuffer.wrap(NativeEngine.handwritingLines(page, true)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, selected.int)
    }

    @Test
    fun pencilStrokesHaveGrainAndTone() {
        val page = open()
        val graphite = 0xFF262628.toInt()
        // A broad band drawn with neutral pressure (a device without pressure information).
        val band = samples(trace(10f, 30f, 118f, 30f))
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_PENCIL, graphite, 12f, 1f, 0, 1_000)
        checkWire(NativeEngine.strokeAdd(stroke, band, band.size / 5, null, 0))
        val wet = NativeEngine.strokeColor(stroke)
        val tone = wet ushr 24
        assertEquals("the tone goes into the alpha only", graphite and 0xFFFFFF, wet and 0xFFFFFF)
        assertTrue("neutral pressure leaves about 62 % of the lead: $tone", tone in 152..164)
        assertEquals(NativeEngine.PENCIL_WET_ALPHA, NativeEngine.pencilGain(wet), 0.02f)
        assertTrue(NativeEngine.strokeEnd(stroke, dirty) > 0)
        assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_STROKE))
        assertEquals(0, NativeEngine.pageElementCount(page, NativeEngine.KIND_HIGHLIGHT))

        // Light and firm strokes: the tone follows the pressure, the gain the tone.
        fun wetColour(pressure: Float): Int {
            val session = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_PENCIL, graphite, 12f, 1f, 0, 1_000)
            val pressed = band.copyOf().also { for (i in 2 until it.size step 5) it[i] = pressure }
            NativeEngine.strokeAdd(session, pressed, pressed.size / 5, null, 0)
            return NativeEngine.strokeColor(session).also { NativeEngine.strokeCancel(session) }
        }
        val (light, firm) = wetColour(0f) to wetColour(1f)
        assertTrue("light ${light ushr 24}, firm ${firm ushr 24}", (light ushr 24) in 80..98 && (firm ushr 24) in 220..238)
        assertTrue(NativeEngine.pencilGain(light) in 0.5f..0.6f && NativeEngine.pencilGain(firm) in 1.65f..1.95f)
        assertEquals(0f, NativeEngine.pencilGain(0x00262628), 0f)
        assertEquals("only the alpha counts", NativeEngine.pencilGain(wet), NativeEngine.pencilGain((tone shl 24) or 0x1F5FBF), 0f)
        val felt = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_FELT, 0x80ABCDEF.toInt(), 2f, 1f, 0, 0)
        assertEquals("other pens keep their colour", 0x80ABCDEF.toInt(), NativeEngine.strokeColor(felt))
        NativeEngine.strokeCancel(felt)

        // The grain tile: seamless, deterministic, with the documented mean and no clean spots.
        for (size in intArrayOf(256, 200, 64)) {
            val grain = NativeEngine.pencilGrain(size)
            assertEquals(size * size, grain.size)
            val values = IntArray(grain.size) { grain[it].toInt() and 0xFF }
            assertTrue("size $size: ${values.min()}..${values.max()}", values.min() >= 30 && values.max() > 200)
            assertEquals(0.62, values.average() / 255.0, 0.02)
            // Mean step between neighbouring columns/rows; the last entry is the step across the border.
            fun steps(columns: Boolean) = DoubleArray(size) { i ->
                (0 until size).sumOf { j ->
                    val (a, b) = if (columns) (j * size + i) to (j * size + (i + 1) % size) else (i * size + j) to (((i + 1) % size) * size + j)
                    Math.abs(values[a] - values[b])
                } / size.toDouble()
            }
            for (step in listOf(steps(true), steps(false))) {
                val inside = step.copyOfRange(0, size - 1)
                assertTrue("size $size: seam ${step.last()}, inside ${inside.min()}..${inside.max()}", step.last() in 0.9 * inside.min()..1.1 * inside.max())
            }
        }
        val grain = NativeEngine.pencilGrain(256)
        assertArrayEquals(grain, NativeEngine.pencilGrain(256))

        // The committed stroke is on the ink layer and is exactly "outline x min(1, gain x grain)":
        // at 4 px/pt a tile pixel is one texel of the 256 px grain tile.
        val (drew, ink) = tile(page, NativeEngine.LAYER_INK, w = 512, h = 256, scale = 4f)
        assertEquals(1, drew)
        assertEquals(0, tile(page, NativeEngine.LAYER_HIGHLIGHT).first)
        val gain = Math.round(NativeEngine.pencilGain(wet) * 256)
        val opacities = mutableListOf<Int>()
        for (y in 104..136 step 4) {
            for (x in 130..370 step 7) {
                val pixel = ink.pixel(x, y, 512)
                val alpha = (pixel and 0xFF).toInt()
                assertEquals("pixel $x,$y", minOf(255, ((grain[(y % 256) * 256 + x % 256].toInt() and 0xFF) * gain) shr 8), alpha)
                assertEquals("premultiplied red", 0x26 * alpha / 255.0, (pixel ushr 24).toDouble(), 1.0)
                opacities += alpha
            }
        }
        assertTrue("a texture, not a flat fill", opacities.distinct().size > 60)
        assertEquals("the stored alpha is the average opacity", tone / 255.0, opacities.average() / 255.0, 0.04)
        assertEquals("nothing outside the band", 0L, ink.pixel(240, 220, 512))

        // The grain belongs to the page: a neighbouring tile continues it, a reopened page shows it again.
        val right = ByteBuffer.allocateDirect(128 * 256 * 4)
        assertEquals(1, NativeEngine.renderTile(page, NativeEngine.LAYER_INK, 64f, 0f, 4f, 128, 256, right, 0))
        for (y in 100..140 step 3) {
            for (x in 0 until 112 step 5) assertEquals("pixel $x,$y", ink.pixel(x + 256, y, 512), right.pixel(x, y, 128))
        }
        assertTrue(NativeEngine.pageSave(page))
        File(dir, "page.bnp").copyTo(File(dir, "copy.bnp"))
        val (_, reopened) = tile(open("copy.bnp"), NativeEngine.LAYER_INK, w = 512, h = 256, scale = 4f)
        assertArrayEquals(bytes(ink), bytes(reopened))

        // Vector export carries the stored colour; selection reports the colour without the tone,
        // and recolouring keeps the tone.
        fun exportedColour() = ByteBuffer.wrap(NativeEngine.exportOutlines(page, NativeEngine.LAYER_INK)).order(ByteOrder.LITTLE_ENDIAN).let {
            assertEquals(1, it.int)
            it.int
        }
        assertEquals(wet, exportedColour())
        assertEquals(1, NativeEngine.selectAt(page, 60f, 34f, 1f, NativeEngine.KIND_STROKE, dirty))
        val style = FloatArray(1)
        assertEquals(graphite, NativeEngine.selectionStrokeStyle(page, style))
        assertEquals(12f, style[0], 0f)
        assertTrue(NativeEngine.selectionSetColor(page, 0x40C62828, dirty))
        assertEquals((tone shl 24) or 0xC62828, exportedColour())
        assertEquals(0xFFC62828.toInt(), NativeEngine.selectionStrokeStyle(page, style))

        // Erasers treat it as a pen stroke.
        val erase = NativeEngine.eraseBegin(page, NativeEngine.ERASE_PIXEL, 4f, NativeEngine.KIND_STROKE)
        assertTrue(NativeEngine.eraseMove(erase, floatArrayOf(60f, 30f), 1, dirty))
        assertTrue(NativeEngine.eraseEnd(erase))
        assertEquals(2, NativeEngine.pageElementCount(page, NativeEngine.KIND_STROKE))
        assertTrue(NativeEngine.undo(page, dirty))
        assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_STROKE))

        assertThrows(IllegalStateException::class.java) { NativeEngine.pencilGrain(0) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.pencilGrain(-1) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.pencilGrain(4096) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeColor(stroke) }
    }

    @Test
    fun aTileIsBroughtUpToDateAndInkLeavesTheBoxesAlone() {
        val page = open()
        val text = NativeEngine.elementAdd(page, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 5f, 60f), 40f, 20f, "{}", 5)
        val boxes = NativeEngine.pageBoxesRevision(page)
        draw(page, floatArrayOf(10f, 10f, 100f, 12f))

        val view = longArrayOf(0)
        val kept = ByteBuffer.allocateDirect(128 * 96 * 4)
        fun update(layer: Int = NativeEngine.LAYER_INK) = NativeEngine.updateTile(page, layer, 0f, 0f, 1f, 128, 96, kept, 0, null, view)
        assertEquals(NativeEngine.TILE_DRAWN, update())
        assertArrayEquals(bytes(tile(page, NativeEngine.LAYER_INK).second), bytes(kept))
        val first = view[0]
        assertTrue(first != 0L)
        assertEquals("nothing happened", NativeEngine.TILE_SAME, update())
        assertEquals(first, view[0])

        draw(page, floatArrayOf(20f, 5f, 90f, 50f), NativeEngine.BRUSH_PENCIL)
        assertEquals(NativeEngine.TILE_DRAWN, update())
        assertTrue(view[0] != first)
        assertArrayEquals(bytes(tile(page, NativeEngine.LAYER_INK).second), bytes(kept))
        draw(page, floatArrayOf(20f, 5f, 90f, 50f), NativeEngine.BRUSH_HIGHLIGHTER)
        assertEquals("the other layer", NativeEngine.TILE_SAME, update())

        val erase = NativeEngine.eraseBegin(page, NativeEngine.ERASE_STROKE, 40f, NativeEngine.KIND_STROKE)
        assertTrue(NativeEngine.eraseMove(erase, floatArrayOf(10f, 10f, 100f, 40f), 2, dirty))
        assertTrue(NativeEngine.eraseEnd(erase))
        assertEquals(NativeEngine.TILE_EMPTY, update())
        assertTrue(bytes(kept).all { it == 0.toByte() })
        assertEquals("ink came and went", boxes, NativeEngine.pageBoxesRevision(page))
        assertTrue(NativeEngine.elementSetPayload(page, text, "{\"t\":1}"))
        assertTrue(boxes != NativeEngine.pageBoxesRevision(page))

        assertThrows(IllegalStateException::class.java) {
            NativeEngine.updateTile(page, 0, 0f, 0f, 1f, 128, 96, kept, 0, null, LongArray(0))
        }
    }

    @Test
    fun programmingErrorsBecomeExceptions() {
        val page = open()
        val bogus = page + 1_000_000
        assertThrows(IllegalStateException::class.java) { NativeEngine.pageSave(bogus) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeBegin(bogus, 0, 0, 1f, 1f, 0, 0) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeBegin(page, 42, 0, 1f, 1f, 0, 0) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.eraseMove(bogus, floatArrayOf(0f, 0f), 1, dirty) }
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_FELT, 0, 1f, 1f, 0, 0)
        val short = assertThrows(IllegalStateException::class.java) { NativeEngine.strokeAdd(stroke, FloatArray(9), 2, null, 0) }
        assertTrue(short.message.orEmpty().contains("points"))
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeAdd(stroke, FloatArray(5), -1, null, 0) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeFeed(stroke, FloatArray(9), 2) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeFeed(bogus, FloatArray(5), 1) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.strokeEnd(stroke, FloatArray(3)) }
        // The failed strokeEnd did not consume the session.
        checkWire(NativeEngine.strokeAdd(stroke, samples(floatArrayOf(5f, 5f)), 1, null, 0))
        assertTrue(NativeEngine.strokeEnd(stroke, dirty) > 0)

        assertThrows(IllegalStateException::class.java) { NativeEngine.selectLasso(page, FloatArray(4), 3, NativeEngine.KIND_ALL, dirty) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.selectionTransform(page, FloatArray(5), dirty) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.renderTile(page, 7, 0f, 0f, 1f, 8, 8, ByteBuffer.allocateDirect(256), 0) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.renderTile(page, 0, 0f, 0f, 1f, 8, 8, ByteBuffer.allocateDirect(255), 0) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.renderTile(page, 0, 0f, 0f, 1f, 8, 8, ByteBuffer.allocate(256), 0) }
        assertThrows(IllegalStateException::class.java) { NativeEngine.renderTile(page, 0, 0f, 0f, 0f, 8, 8, ByteBuffer.allocateDirect(256), 0) }

        // A corrupt file is not a crash and never an empty page one can write on. Since ABI 3 it
        // opens read-only instead of failing to open (PageStore.acquire still refuses it by
        // default): nothing can be changed, nothing is saved, the file stays as it is.
        val garbage = ByteArray(64) { it.toByte() }
        val broken = File(dir, "broken.bnp").apply { writeBytes(garbage) }
        val damaged = NativeEngine.pageOpen(broken.path)
        assertEquals(NativeEngine.HEALTH_DAMAGED, NativeEngine.pageHealth(damaged))
        assertEquals(0, NativeEngine.pageElementCount(damaged, NativeEngine.KIND_ALL))
        val refused = assertThrows(IllegalStateException::class.java) {
            NativeEngine.strokeBegin(damaged, NativeEngine.BRUSH_BALLPOINT, 0xFF000000.toInt(), 1f, 1f, 0, 0L)
        }
        assertTrue(refused.message.orEmpty().contains("read-only"))
        assertTrue("a read-only page writes nothing", !NativeEngine.pageSave(damaged))
        NativeEngine.pageClose(damaged)
        assertTrue("the unreadable file is untouched", garbage.contentEquals(broken.readBytes()))
        assertEquals(listOf("broken.bnp"), dir.list().orEmpty().filter { it.startsWith("broken") })
        assertEquals(NativeEngine.FILE_DAMAGED, NativeEngine.pageFileCheck(broken.path, true))
        assertEquals(NativeEngine.HEALTH_OK, NativeEngine.pageHealth(page))
        // The engine still works afterwards.
        assertEquals(1, NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
    }
}
