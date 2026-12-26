package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.InkMap
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.inkInView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Finds the lines of what is written and printed on a page, so that none is cut when the page glides to
 * a graph: rows with nothing in them part one line from the next, and where the strokes of two reach
 * into each other they part where the least ink is.
 */
internal object InkRows {
    /** So far from its edges a line is not parted: there are the tails and the tops of its letters. */
    private const val EDGE = 9f

    /** Two lines meet where there is less than this part of the ink a row of them has otherwise. */
    private const val THIN = .45f

    /** Specks that are lower than this are no line. */
    private const val SPECK = 2.5f

    /** Between two words is more than this, in pt. */
    private const val SPACE = 12f

    /** The lines in the [map], whose px are pt of the page. Any thread. */
    fun of(map: InkMap): List<InkRow> {
        val ink = IntArray(map.height) { y ->
            val from = y * map.width
            (from until from + map.width).sumOf { map.ink[it].toInt() and 0xFF }
        }
        val rows = ArrayList<InkRow>()
        fun add(from: Int, to: Int) {
            val height = (to - from) * map.cell
            // two lines may reach into each other
            if (height > InkRow.LINE) {
                val edge = (EDGE / map.cell).toInt()
                val at = (from + edge until to - edge).minByOrNull { ink[it] }
                if (at != null && ink[at] < THIN * (from until to).sumOf { ink[it] } / (to - from)) {
                    add(from, at)
                    add(at + 1, to)
                    return
                }
            }
            if (height >= SPECK) rows += InkRow(map.top + from * map.cell, map.top + to * map.cell, words(map, from, to))
        }
        var y = 0
        while (y < map.height) {
            val from = y
            while (y < map.height && ink[y] > 0) y++
            if (y > from) add(from, y)
            y++
        }
        return rows
    }

    /** What stands in the rows [from] to before [to] of the [map]. */
    private fun words(map: InkMap, from: Int, to: Int): List<Reach> {
        val words = ArrayList<Reach>()
        for (x in 0 until map.width) {
            if ((from until to).none { map.ink[it * map.width + x] != 0.toByte() }) continue
            val left = map.left + x * map.cell
            val last = words.lastOrNull()
            if (last != null && left - last.to <= SPACE) words[words.lastIndex] = Reach(last.from, left + map.cell) else words += Reach(left, left + map.cell)
        }
        return words
    }
}

/** So far to each side and upwards of its origin a board is looked at. */
private const val BOARD_PT = 600f

/** The lines on the page [ps], or on the part of a board around ([x], [y]), without a graph that is open again. Main thread; the work is done elsewhere. */
internal suspend fun CanvasEditorController.inkRows(ps: PageSlot, x: Float, y: Float): List<InkRow> {
    val area = if (ps.infinite) Rect(x - BOARD_PT, y - BOARD_PT, x + BOARD_PT, y) else Rect(0f, 0f, ps.clipW, ps.clipH)
    val map = inkInView(ps, view = PageView(1f, 0f, 0f), area = area, flags = NativeEngine.RENDER_SKIP_LIFTED, cell = CELL_PT)
    return withContext(Dispatchers.Default) { InkRows.of(map) }
}

/** A line of writing is a few of these high. */
private const val CELL_PT = 2f
