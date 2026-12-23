package de.finnbusse.betternotes.feature.handwriting

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.testing.HandLettering
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** [LineKey] with the lines the engine really hands out: written, saved, opened again, moved. */
@RunWith(AndroidJUnit4::class)
class LineKeyEngineTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val path get() = folder.root.resolve("page.bnp").absolutePath
    private val dirty = FloatArray(4)
    private var page = 0L
    private var now = 1_700_000_000_000L

    @Before
    fun open() {
        page = NativeEngine.pageOpen(path)
    }

    @After
    fun close() = NativeEngine.pageClose(page)

    private fun reopen() {
        assertTrue(NativeEngine.pageSave(page))
        NativeEngine.pageClose(page)
        page = NativeEngine.pageOpen(path)
    }

    private fun write(text: String, y: Float) {
        for (stroke in HandLettering.strokes(text, 60f, y, 9f)) {
            val n = stroke.xs.size
            val points = FloatArray(n * 5) { k ->
                val i = k / 5
                when (k % 5) { 0 -> stroke.xs[i]; 1 -> stroke.ys[i]; 2 -> stroke.ps[i]; 3 -> 0f; else -> i * 6f }
            }
            val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 1f, 0, now)
            NativeEngine.strokeAdd(s, points, n, null, 0)
            NativeEngine.strokeEnd(s, dirty)
            now += n * 6 + 180
        }
        now += 20_000
    }

    private fun lines() = InkParser.parse(NativeEngine.handwritingLines(page, false))

    @Test
    fun aLineKeepsItsKeyWhenThePageIsSavedAndWhenItIsMoved() {
        val texts = listOf("Der Strahl geht durch die Mitte", "der Linse", "Brennweite", "nicht vergessen", "zwei Wellen")
        texts.forEachIndexed { i, text -> write(text, 100f + 60f * i) }
        val written = lines()
        assertEquals(texts.size, written.size)
        var memory = PageMemory("de-DE").withLines("de-DE", written.mapIndexed { i, line -> LineKey.of(line) to texts[i] })
        fun known() = lines().map { memory.textOf(LineKey.of(it)) }
        assertEquals(texts, known())

        reopen()
        assertEquals("saved and opened again", texts, known())
        write("noch eine Zeile", 420f)
        assertEquals("only the new line is unknown", texts + null, known())

        // Moved again and again: rounding does not add up against the remembered key of each time.
        repeat(5) {
            NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty)
            NativeEngine.selectionTransform(page, floatArrayOf(1f, 0f, 0f, 1f, 13.37f, 41.93f), dirty)
            assertEquals("moved", texts + null, known())
            memory = memory.withLines("de-DE", lines().mapIndexed { i, line -> LineKey.of(line) to (texts + null)[i] }.mapNotNull { (key, text) -> text?.let { key to it } })
            reopen()
        }

        NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty)
        NativeEngine.selectionTransform(page, floatArrayOf(1.1f, 0f, 0f, 1.1f, 0f, 0f), dirty)
        assertTrue("larger ink is recognised again", known().all { it == null })
    }

    @Test
    fun aSmallStrokeThatMovesWithinItsLineIsNoticed() {
        val text = "der Preis betragt genau zwei Mark und zwanzig Pfennig"
        write(text, 100f)
        // A comma in the middle of the line, as in 1,25.
        val comma = longArrayOf(dot(x = 300f, y = 101f))
        fun line() = lines().single { line -> line.strokes.any { it.id == comma[0] } }
        val line = line()
        assertTrue("${line.strokes.size} strokes of ${lines().map { it.strokes.size }}", line.strokes.size > 50)
        val memory = PageMemory("de-DE").withLines("de-DE", listOf(LineKey.of(line) to text))
        fun known() = memory.textOf(LineKey.of(line()))
        assertEquals(text, known())

        // To and fro: the line is the old one again when the comma is back in its place.
        for (by in listOf(1f, 3f, 6f, 12f, 30f)) for ((dx, dy) in listOf(by to 0f, 0f to -by.coerceAtMost(6f))) {
            NativeEngine.selectIds(page, comma, dirty)
            NativeEngine.selectionTransform(page, floatArrayOf(1f, 0f, 0f, 1f, dx, dy), dirty)
            assertEquals("the comma still belongs to the line", line.strokes.size, line().strokes.size)
            assertNull("moved by $dx, $dy", known())
            NativeEngine.selectionTransform(page, floatArrayOf(1f, 0f, 0f, 1f, -dx, -dy), dirty)
            assertEquals("moved back by $dx, $dy", text, known())
        }

        // The whole line, comma and all.
        NativeEngine.selectAll(page, NativeEngine.KIND_ALL, dirty)
        NativeEngine.selectionTransform(page, floatArrayOf(1f, 0f, 0f, 1f, 7.77f, 123.45f), dirty)
        reopen()
        assertEquals(text, known())
    }

    /** A short stroke of ten points; returns its id. */
    private fun dot(x: Float, y: Float): Long {
        val before = lines().flatMap { it.strokes }.map { it.id }.toSet()
        val points = FloatArray(50) { k -> when (k % 5) { 0 -> x - k / 5 * 0.1f; 1 -> y + k / 5 * 0.3f; 2 -> 0.5f; 3 -> 0f; else -> k / 5 * 6f } }
        val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 1f, 0, now)
        NativeEngine.strokeAdd(s, points, 10, null, 0)
        NativeEngine.strokeEnd(s, dirty)
        now += 240
        return lines().flatMap { it.strokes }.map { it.id }.single { it !in before }
    }

    @Test
    fun linesThatDifferInOneLetterHaveDifferentKeys() {
        // The same number of strokes and points now and then, as in imported ink without real times.
        val texts = listOf("n", "u", "a", "o", "e", "c", "v", "l", "b", "d", "p", "q", "h", "m", "w")
        texts.forEachIndexed { i, text -> write(text, 40f + 50f * i) }
        val lines = lines()
        assertEquals(texts.size, lines.size)
        val shapes = lines.map { line -> LineKey(0, LineKey.of(line).form) }
        for (i in shapes.indices) for (j in 0 until i) assertFalse("${texts[i]} and ${texts[j]}", shapes[i].matches(shapes[j]))
    }
}
