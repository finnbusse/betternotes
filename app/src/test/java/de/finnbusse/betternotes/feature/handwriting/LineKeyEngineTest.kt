package de.finnbusse.betternotes.feature.handwriting

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.testing.HandLettering
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
