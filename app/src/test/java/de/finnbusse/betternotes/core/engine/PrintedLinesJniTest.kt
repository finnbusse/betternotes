package de.finnbusse.betternotes.core.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files
import kotlin.math.hypot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The lines of the paper hold a figure where they are printed, and nowhere else: that has to come across JNI as well. */
@RunWith(AndroidJUnit4::class)
class PrintedLinesJniTest {
    private val dir: File = Files.createTempDirectory("bn-lines").toFile()
    private val page = NativeEngine.pageOpen(File(dir, "page.bnp").path)

    @After
    fun tearDown() {
        NativeEngine.pageClose(page)
        dir.deleteRecursively()
    }

    /** A line whose end is brought near a crossing at (300, 200), slowly, and whether it lies on it then. */
    private fun isHeld(grid: FloatArray): Boolean {
        val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF102030.toInt(), 1.5f, 1f, 0, 1_000)
        NativeEngine.strokeFeed(stroke, floatArrayOf(107f, 87f, 0.5f, 0f, 0f), 1)
        NativeEngine.strokeSetShape(stroke, NativeEngine.SHAPE_LINE, 0.35f, null, 0)
        NativeEngine.strokeFeed(stroke, floatArrayOf(107f, 87f, 0.5f, 0f, 0f, 290f, 212f, 0.5f, 0f, 8f), 2)
        val id = NativeEngine.strokeEnd(stroke, FloatArray(4))
        val pull = NativeEngine.figureBegin(page, id, 1, 290f, 212f, 0.35f, grid, NativeEngine.SNAP_CATCHES)
        var state = FloatArray(0)
        for (i in 0..100) state = NativeEngine.figureMove(pull, 290f + 11.2f * i / 100, 212f - 11.3f * i / 100, 16f * i)
        NativeEngine.figureCancel(pull)
        return hypot(state[7] - 300f, state[8] - 200f) < 0.02f
    }

    @Test
    fun linesHoldOnlyWhereTheyArePrinted() {
        val lines = floatArrayOf(0f, 0f, 20f, 20f)
        assertEquals("without an end", true, isHeld(lines))
        assertEquals("on the whole page", true, isHeld(lines + floatArrayOf(0f, 0f, 595f, 842f)))
        assertEquals("below a head of the paper", false, isHeld(lines + floatArrayOf(0f, 230f, 595f, 842f)))
        val inf = Float.POSITIVE_INFINITY
        assertEquals("on a board", true, isHeld(lines + floatArrayOf(-inf, -inf, inf, inf)))
    }
}
