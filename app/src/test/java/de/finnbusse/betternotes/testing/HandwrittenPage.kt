package de.finnbusse.betternotes.testing

import de.finnbusse.betternotes.core.engine.NativeEngine

/**
 * A page of physics notes on ruled A4 paper, "Waagerechter Wurf", as pen strokes: line by line, from
 * the first printed line to the last but one, with gaps where a pupil leaves one. For everything
 * that has to see real lines of handwriting.
 */
object HandwrittenPage {
    /** Printed lines of ruled A4 paper: the one with number k lies at [FIRST] + k * [STEP]. */
    const val FIRST = 76.5f
    const val STEP = 25.5f

    /** The heading and the date of the page behind it. */
    const val NEXT_PAGE = 100
    private const val TITLE = 1
    private const val INK = 0xFF1F1F1F.toInt()

    /** Points of every stroke, by the number of the printed line it stands on. */
    private val strokes: Map<Int, List<FloatArray>> by lazy {
        checkNotNull(javaClass.getResourceAsStream("/room/wurf.txt")).bufferedReader().readLines().groupBy(
            { it.substringBefore(' ').let { row -> if (row == "next") NEXT_PAGE else row.toInt() } },
            { it.substringAfter(' ').split(' ', ',').map(String::toFloat).toFloatArray() },
        )
    }

    /** The numbers of the lines that are written on, from top to bottom. */
    val rows: List<Int> by lazy { strokes.keys.sorted() - NEXT_PAGE }

    fun line(k: Int): Float = FIRST + k * STEP

    /** Writes the lines [which] on [page] and returns the ids of each. Moved by [dx], [dy] pt after they were made [scale] as large; [later] seconds after what else was written. */
    fun write(page: Long, which: List<Int> = rows, ink: Int = INK, scale: Float = 1f, dx: Float = 0f, dy: Float = 0f, later: Int = 0): Map<Int, LongArray> {
        var time = 1_700_000_000_000L + later * 1000L
        return which.associateWith { row ->
            time += BETWEEN_LINES_MS
            strokes.getValue(row).map { xy ->
                val n = xy.size / 2
                val points = FloatArray(n * STRIDE)
                for (i in 0 until n) {
                    val at = i * STRIDE
                    points[at] = xy[2 * i] * scale + dx
                    points[at + 1] = xy[2 * i + 1] * scale + dy
                    points[at + 2] = 0.5f
                    points[at + 4] = i * SAMPLE_MS
                }
                val width = (if (row == TITLE || row == NEXT_PAGE) TITLE_WIDTH else WIDTH) * scale
                val stroke = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, ink, width, 0f, 0, time)
                NativeEngine.strokeAdd(stroke, points, n, null, 0)
                time += (n * SAMPLE_MS).toLong() + BETWEEN_STROKES_MS
                NativeEngine.strokeEnd(stroke, dirty)
            }.toLongArray()
        }
    }

    /** Values of one point: x, y, pressure, tilt, time. */
    private const val STRIDE = 5
    private const val WIDTH = 1.35f
    private const val TITLE_WIDTH = 1.65f
    private const val SAMPLE_MS = 8f
    private const val BETWEEN_STROKES_MS = 120L
    private const val BETWEEN_LINES_MS = 2_500L
    private val dirty = FloatArray(4)
}
