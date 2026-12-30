package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Where something new on the page covers the least: the set square, the axes of a graph. Once per
// tap, in this order:
// 1. main thread: what is in view, a FreeArea (the page without the chrome) and the
//    PrintedGrid.crossings on which the thing may lie;
// 2. a worker: InkMap.addPage lets the engine draw the ink, addPdf looks at the page of a PDF, addBox
//    adds images and text boxes, addWhere what else lies there, then FreePlace.forSetSquare or forRect answers;
// 3. main thread: the thing appears there.
// Only `inkInView` and `printedLines` at the end know the canvas, and nothing is kept for the next time.

/** pt per mm of the page. */
private const val PT_PER_MM = 72f / 25.4f

/**
 * The ink on the part of the page in view or on all of it, coarse: one byte for each square of
 * [cell] px of the screen, 0 where there is none, 255 where it is covered. ([width], [height] in
 * squares; the first one lies at ([left], [top]) px of the canvas.) One at a time adds something to it.
 */
internal class InkMap(val width: Int, val height: Int, val cell: Float, val left: Float = 0f, val top: Float = 0f) {
    init {
        require(width > 0 && height > 0 && cell > 0f) { "$width x $height, $cell" }
    }

    val ink = ByteArray(width * height)

    /**
     * Adds both layers of [page]. ([left], [top]) is the page point in the top left corner of the
     * canvas, [scale] its px per pt. Several workers share the map, each draws some of its rows.
     * The engine page must stay open until this returns. [flags]: what is left out (`NativeEngine.RENDER_…`).
     */
    suspend fun addPage(page: Long, left: Float, top: Float, scale: Float, flags: Int = 0) = coroutineScope {
        val rows = (height + WORKERS - 1) / WORKERS
        val x = left + this@InkMap.left / scale
        val y = top + this@InkMap.top / scale
        for (first in 0 until height step rows) {
            launch(Dispatchers.Default) { addRows(page, x, y + first * cell / scale, scale / cell, first, min(rows, height - first), flags) }
        }
    }

    private fun addRows(page: Long, left: Float, top: Float, scale: Float, first: Int, rows: Int, flags: Int) {
        val rgba = ByteBuffer.allocateDirect(4 * width * rows).order(ByteOrder.LITTLE_ENDIAN)
        val pixels = IntArray(width * rows)
        val from = first * width
        for (layer in LAYERS) {
            if (NativeEngine.renderTile(page, layer, left, top, scale, width, rows, rgba, flags) == 0) continue
            rgba.asIntBuffer().get(pixels)
            for (i in pixels.indices) {
                // only the opacity counts, the last of the four bytes
                val a = pixels[i] ushr 24
                if (a > (ink[from + i].toInt() and 0xFF)) ink[from + i] = a.toByte()
            }
        }
    }

    /** Something that is no ink but should not be covered either lies in [area] (px): an image, a text box. */
    fun addBox(area: Rect) {
        val l = floor((area.left - left) / cell).toInt().coerceIn(0, width)
        val r = ceil((area.right - left) / cell).toInt().coerceIn(l, width)
        for (y in max(0, floor((area.top - top) / cell).toInt()) until min(height, ceil((area.bottom - top) / cell).toInt())) {
            ink.fill(FULL, y * width + l, y * width + r)
        }
    }

    /** The same for something of any shape: [covers] says whether it lies in a part of the canvas (px). */
    fun addWhere(covers: (left: Float, top: Float, right: Float, bottom: Float) -> Boolean) = addWhere(0, 0, width, height, covers)

    // asked about a quarter only where all four are not free
    private fun addWhere(l: Int, t: Int, r: Int, b: Int, covers: (Float, Float, Float, Float) -> Boolean) {
        if (l >= r || t >= b || !covers(left + l * cell, top + t * cell, left + r * cell, top + b * cell)) return
        if (r - l == 1 && b - t == 1) {
            ink[t * width + l] = FULL
            return
        }
        val x = (l + r + 1) / 2
        val y = (t + b + 1) / 2
        addWhere(l, t, x, y, covers)
        addWhere(x, t, r, y, covers)
        addWhere(l, y, x, b, covers)
        addWhere(x, y, r, b, covers)
    }

    /**
     * Adds what is printed on a page: [picture] of all of it, with its top left corner at ([left], [top])
     * px of the canvas, one of its pixels [pixel] px large. Print is what is clearly darker or lighter than the paper
     * around it, so a tinted box counts by its edge and what stands in it, and a faint grid not at all.
     */
    suspend fun addPdf(picture: Bitmap, left: Float, top: Float, pixel: Float) = withContext(Dispatchers.Default) {
        val c0 = floor((this@InkMap.left - left) / pixel).toInt().coerceIn(0, picture.width)
        val c1 = ceil((this@InkMap.left + width * cell - left) / pixel).toInt().coerceIn(c0, picture.width)
        val r0 = floor((this@InkMap.top - top) / pixel).toInt().coerceIn(0, picture.height)
        val r1 = ceil((this@InkMap.top + height * cell - top) / pixel).toInt().coerceIn(r0, picture.height)
        val w = c1 - c0
        val h = r1 - r0
        if (w == 0 || h == 0) return@withContext
        val light = IntArray(w * h)
        picture.getPixels(light, 0, w, c0, r0, w, h)
        for (i in light.indices) light[i] = light[i].let { (3 * (it shr 16 and 0xFF) + 6 * (it shr 8 and 0xFF) + (it and 0xFF)) / 10 }
        val counts = IntArray(256)
        for (y0 in 0 until h step PAPER_PX) for (x0 in 0 until w step PAPER_PX) {
            val x1 = min(w, x0 + PAPER_PX)
            val y1 = min(h, y0 + PAPER_PX)
            counts.fill(0)
            for (y in y0 until y1) for (x in x0 until x1) counts[light[y * w + x]]++
            // the paper is what there is most of
            var paper = 0
            var most = 0
            for (v in 0..255) {
                val n = counts[v] + (if (v > 0) counts[v - 1] else 0) + (if (v < 255) counts[v + 1] else 0)
                if (n > most) {
                    most = n
                    paper = v
                }
            }
            for (y in y0 until y1) for (x in x0 until x1) {
                val apart = abs(light[y * w + x] - paper)
                if (apart < PRINT) continue
                addBox(Rect(left + (c0 + x) * pixel, top + (r0 + y) * pixel, left + (c0 + x + 1) * pixel, top + (r0 + y + 1) * pixel))
            }
        }
    }

    /** How much of [area] (px) has something in it: 0 for nothing, 1 for all of it. */
    fun under(area: Rect): Float {
        val l = floor((area.left - left) / cell + SLIVER).toInt().coerceIn(0, width)
        val r = ceil((area.right - left) / cell - SLIVER).toInt().coerceIn(l, width)
        val t = floor((area.top - top) / cell + SLIVER).toInt().coerceIn(0, height)
        val b = ceil((area.bottom - top) / cell - SLIVER).toInt().coerceIn(t, height)
        if (l == r || t == b) return 0f
        var n = 0
        for (y in t until b) for (x in l until r) if (ink[y * width + x] != NONE) n++
        return n.toFloat() / ((r - l) * (b - t))
    }

    /** The same with [by] px more around everything that is there. */
    fun grown(by: Float): InkMap {
        val n = ceil(by / cell).toInt()
        val along = InkMap(width, height, cell, left, top)
        val all = InkMap(width, height, cell, left, top)
        for (y in 0 until height) for (x in 0 until width) {
            val a = ink[y * width + x]
            if (a != NONE) for (i in max(0, x - n)..min(width - 1, x + n)) along.ink[y * width + i] = FULL
        }
        for (y in 0 until height) for (x in 0 until width) {
            if (along.ink[y * width + x] != NONE) for (i in max(0, y - n)..min(height - 1, y + n)) all.ink[i * width + x] = FULL
        }
        return all
    }

    companion object {
        /** The side of a square in dp: fine enough to see every line of writing. */
        const val CELL_DP = 4f
        private const val FULL = 255.toByte()
        private const val NONE = 0.toByte()

        /** A map of a whole page has at most about so many squares: they are larger then. */
        private const val MOST = 400_000f
        private const val WORKERS = 4

        /** A square of the map counts only when more than this part of it is asked for. */
        private const val SLIVER = 0.01f

        /** The paper of a printed page is looked for in squares of so many pixels, … */
        private const val PAPER_PX = 48

        /** … and what is so much darker or lighter than it (of 255) is print. */
        private const val PRINT = 48
        private val LAYERS = intArrayOf(NativeEngine.LAYER_INK, NativeEngine.LAYER_HIGHLIGHT)

        /** An empty map for a canvas of [widthPx] x [heightPx]. */
        fun of(widthPx: Int, heightPx: Int, density: Float): InkMap {
            val cell = CELL_DP * density
            return InkMap(max(1, ceil(widthPx / cell).toInt()), max(1, ceil(heightPx / cell).toInt()), cell)
        }

        /** An empty map for [area] (px of the canvas), which may reach far beyond the canvas. */
        fun of(area: Rect, density: Float): InkMap {
            val cell = max(CELL_DP * density, sqrt(area.width * area.height / MOST))
            return InkMap(max(1, ceil(area.width / cell).toInt()), max(1, ceil(area.height / cell).toInt()), cell, area.left, area.top)
        }
    }
}

/**
 * Where something may lie: the part of a page that is in view, [page], without the [taken] places
 * (the pills at the top, the toolbar, a keyboard) and [gap] around each of them. All of it in px of
 * the canvas.
 */
internal class FreeArea(val page: Rect, taken: List<Rect>, gap: Float) {
    internal val blocked = Array(taken.size) { taken[it].inflate(gap) }

    /** The middle of what is free, each part by its size. Looked for on a grid of [step] px. */
    fun middle(step: Float): Offset {
        var sx = 0.0
        var sy = 0.0
        var n = 0
        var y = page.top + step / 2
        while (y < page.bottom) {
            var x = page.left + step / 2
            while (x < page.right) {
                if (isFree(x, y)) {
                    sx += x
                    sy += y
                    n++
                }
                x += step
            }
            y += step
        }
        return if (n == 0) page.center else Offset((sx / n).toFloat(), (sy / n).toFloat())
    }

    private fun isFree(x: Float, y: Float): Boolean {
        for (t in blocked) if (x > t.left && x < t.right && y > t.top && y < t.bottom) return false
        return true
    }

    companion object {
        /** What stays free around the chrome, in dp. */
        const val GAP_DP = 12f
    }
}

/**
 * Points in rows and columns on the screen (px): ([x0] + column * [dx], [y0] + row * [dy]). Those
 * from 0 on are in view; the page goes on with [allColumns] and [allRows].
 */
internal class Crossings(
    val x0: Float, val dx: Float, val columns: Int,
    val y0: Float, val dy: Float, val rows: Int,
    val allColumns: IntRange = 0 until columns, val allRows: IntRange = 0 until rows,
) {
    /** The one of the whole page that is nearest to ([x], [y]); that point itself when there are none. */
    fun nearest(x: Float, y: Float): Offset {
        if (allColumns.isEmpty() || allRows.isEmpty()) return Offset(x, y)
        return Offset(
            x0 + dx * ((x - x0) / dx).roundToInt().coerceIn(allColumns),
            y0 + dy * ((y - y0) / dy).roundToInt().coerceIn(allRows),
        )
    }
}

/**
 * The lines printed on a page, as places for things: they cross at `x0 + i * dx`, `y0 + k * dy` for
 * whole i and k, as far as ([right], [bottom]) (page pt; infinite on a board). Where the paper has
 * no lines in a direction, there is a place every 5 mm ([printedX], [printedY] are false then).
 */
internal class PrintedGrid private constructor(
    val x0: Float, val dx: Float, val printedX: Boolean,
    val y0: Float, val dy: Float, val printedY: Boolean,
    val right: Float, val bottom: Float,
    /** Distance of the upright lines, where not all of them have a crossing in each row. */
    private val upright: Float = dx,
    /** The lines begin here on a page: what is printed lies between this and ([right], [bottom]). */
    private val left: Float = 0f, private val top: Float = 0f,
) {
    /**
     * `[x0, y0, dx, dy, left, top, right, bottom]` for `NativeEngine.setSquareSnap` and the figures: where the lines are, and the
     * area they are printed in, which has no end on a board. Null without a printed line.
     */
    fun forEngine(): FloatArray? = if (printedX || printedY) printed else null

    private val printed = floatArrayOf(
        x0, y0, if (printedX) upright else 0f, if (printedY) dy else 0f,
        if (right.isInfinite()) -right else left, if (right.isInfinite()) -right else top, right, bottom,
    )

    /**
     * Those in [view] (px of the canvas) when the page lies at ([left], [top]) px and is shown with
     * [scale] px per pt. Where they are closer than [closest] px only every second, fourth … one.
     */
    fun crossings(left: Float, top: Float, scale: Float, view: Rect, closest: Float): Crossings {
        val sx = apart(dx, scale, closest)
        val sy = apart(dy, scale, closest)
        val board = right.isInfinite()
        val range = IntArray(2)
        // on a board the lines go on in every direction, on a page they begin at x0, y0
        fun all(first: Float, step: Float, end: Float): IntRange {
            if (board) return -BOARD_LINES..BOARD_LINES
            PaperGeometry.lineRange(first, step, first, end, range)
            return range[0]..range[1]
        }
        fun seen(first: Float, step: Float, from: Float, to: Float, all: IntRange): IntRange {
            PaperGeometry.lineRange(first, step, from, to, range)
            return max(range[0], all.first)..min(range[1], all.last)
        }
        val columns = all(x0, sx, right)
        val rows = all(y0, sy, bottom)
        val c = seen(x0, sx, (view.left - left) / scale, (view.right - left) / scale, columns)
        val r = seen(y0, sy, (view.top - top) / scale, (view.bottom - top) / scale, rows)
        return Crossings(
            left + (x0 + c.first * sx) * scale, sx * scale, max(0, c.last - c.first + 1),
            top + (y0 + r.first * sy) * scale, sy * scale, max(0, r.last - r.first + 1),
            columns.first - c.first..columns.last - c.first, rows.first - r.first..rows.last - r.first,
        )
    }

    private fun apart(step: Float, scale: Float, closest: Float): Float {
        var s = step
        while (s * scale < closest) s *= 2
        return s
    }

    companion object {
        /** Distance of the places on paper without lines. */
        private const val PLAIN = 5f * PT_PER_MM

        /** Lines of a board in each direction: farther out than one can go. */
        private const val BOARD_LINES = 1_000_000

        /** The lines of [template], see `PaperPainter`. A page of 0 x 0 pt is a board without an end. */
        fun of(template: PaperTemplate, spacing: Float, width: Float, height: Float): PrintedGrid {
            val board = width <= 0f || height <= 0f
            val w = if (board) Float.POSITIVE_INFINITY else width
            val h = if (board) Float.POSITIVE_INFINITY else height
            fun origin(size: Float, step: Float) = if (board) 0f else PaperGeometry.centredOrigin(size, step)
            fun plain() = PrintedGrid(origin(width, PLAIN), PLAIN, false, origin(height, PLAIN), PLAIN, false, w, h)
            fun ruled(first: Float, last: Float) =
                if (board) PrintedGrid(0f, PLAIN, false, 0f, spacing, true, w, h)
                else PrintedGrid(origin(width, PLAIN), PLAIN, false, first, spacing, true, w, last, top = first)
            fun squares(step: Float, major: Float = step, inset: Float = 0f): PrintedGrid {
                val i = if (board) 0f else inset
                return PrintedGrid(
                    i + origin(width - 2 * i, major), step, true,
                    i + origin(height - 2 * i, major), step, true, w - i, h - i, left = i, top = i,
                )
            }
            if (spacing <= 0f) return plain()
            return when (template) {
                PaperTemplate.BLANK, PaperTemplate.MUSIC -> plain()
                PaperTemplate.RULED, PaperTemplate.RULED_MARGIN -> ruled(PaperGeometry.ruledTop(spacing), height - spacing)
                PaperTemplate.CORNELL ->
                    ruled(PaperGeometry.cornellHeader(height, spacing) + spacing, PaperGeometry.cornellSummaryTop(height) - spacing * 0.5f)
                PaperTemplate.GRID, PaperTemplate.DOTTED -> squares(spacing)
                PaperTemplate.GRID_MARGIN -> squares(spacing, inset = PaperGeometry.GRID_INSET)
                // millimetres: every fifth line, counted from the centimetres
                PaperTemplate.GRAPH_MM -> squares(5 * spacing, major = 10 * spacing)
                // every second upright line meets the slanted ones in the same rows
                PaperTemplate.ISOMETRIC -> {
                    val upright = spacing * sqrt(3f) / 2
                    PrintedGrid(0f, 2 * upright, true, 0f, spacing, false, w, h, upright)
                }
            }
        }
    }
}

/** The place that was found, on a crossing. [fits]: all of it lies in the free area; [ink]: how much it covers there, 0 for nothing. */
internal data class FreeSpot(val x: Float, val y: Float, val fits: Boolean, val ink: Int = 0) {
    val isFree: Boolean get() = fits && ink == 0
}

/**
 * Looks for the place with the least ink under it, trying every crossing where the whole shape is
 * in the free area. Where several cover the same, mostly nothing, it is the one nearest to the
 * middle of the free area, or to [near]. Where the shape fits nowhere, its middle comes to that
 * place, on the nearest crossing.
 *
 * The ink is added up once, then a place costs four look-ups for a rectangle and two per row for
 * the set square. Any thread, one at a time; throw it away afterwards.
 */
internal class FreePlace(private val map: InkMap, private val area: FreeArea, near: Offset? = null) {
    private val middle = near ?: area.middle(MIDDLE_CELLS * map.cell)

    /** For each square of the map the ink of its row up to there, without it. One more column than the map. */
    private val rows by lazy(LazyThreadSafetyMode.NONE) {
        val w = map.width
        val sums = IntArray((w + 1) * map.height)
        for (y in 0 until map.height) {
            var sum = 0
            val o = y * (w + 1)
            for (x in 0 until w) {
                sum += map.ink[y * w + x].toInt() and 0xFF
                sums[o + x + 1] = sum
            }
        }
        sums
    }

    /** For each square the ink above and left of it. One more row and column than the map. */
    private val table by lazy(LazyThreadSafetyMode.NONE) {
        val w = map.width
        val sums = IntArray((w + 1) * (map.height + 1))
        for (y in 0 until map.height) {
            var row = 0
            val o = (y + 1) * (w + 1)
            for (x in 0 until w) {
                row += map.ink[y * w + x].toInt() and 0xFF
                sums[o + x + 1] = sums[o - w + x] + row
            }
        }
        sums
    }

    /** For each row of squares the last one up to there with something in it, -1 before the first. */
    private val written by lazy(LazyThreadSafetyMode.NONE) {
        var last = -1
        IntArray(map.height) { y ->
            if (rows[y * (map.width + 1) + map.width] > 0) last = y
            last
        }
    }

    /** For each row of squares the first column of what is written there, together with the rows right above it that have something in them. */
    private val begins by lazy(LazyThreadSafetyMode.NONE) {
        val w = map.width
        var first = w
        IntArray(map.height) { y ->
            val here = (0 until w).firstOrNull { map.ink[y * w + it].toInt() != 0 } ?: w
            first = if (here == w) w else min(first, here)
            first
        }
    }

    /**
     * For a rectangle that reaches [left], [top], [right] and [bottom] px from the crossing it hangs on:
     * the origin of a pair of axes. The answer is where that crossing is. With [begin] it is, of places
     * that cover the same, the one closest below something written and with nothing beside it, and of those
     * that are less than a row apart in that the one where that begins [begin] px left of the crossing, or as
     * near to that and to the middle as there is one.
     */
    fun forRect(crossings: Crossings, left: Float, top: Float, right: Float, bottom: Float, begin: Float = Float.NaN): FreeSpot =
        search(crossings, (right - left) / 2, (bottom - top) / 2, top, bottom, begin) { x, y, least ->
            if (isFreeRect(x - left, y - top, x + right, y + bottom)) inkInRect(x - left, y - top, x + right, y + bottom) else least
        }

    /** The last row of squares above [top] with something in it; -1 where there is none, or where something is written between [top] and [bottom]. */
    private fun writtenAbove(top: Float, bottom: Float): Int {
        val first = floor((top - map.top) / map.cell + EDGE).toInt()
        val end = ceil((bottom - map.top) / map.cell - EDGE).toInt().coerceAtMost(map.height)
        val last = if (end <= 0) -1 else written[end - 1]
        return if (last < first) last else -1
    }

    /**
     * For the set square, upright, with its long edge on a printed line, at [pxPerMm] px per mm of
     * the page: the triangle and a strip below the long edge, where one wants to draw. The answer is
     * where the zero mark is.
     */
    fun forSetSquare(crossings: Crossings, pxPerMm: Float): FreeSpot {
        val half = SQUARE_HALF_MM * pxPerMm
        val strip = SQUARE_STRIP_MM * pxPerMm
        return search(crossings, 0f, -SQUARE_MIDDLE_MM * pxPerMm) { x, y, least ->
            if (isFreeSquare(x, y, half, strip)) inkUnderSquare(x, y, half, strip, least) else least
        }
    }

    /**
     * Asks [ink] how much lies under the shape at each crossing; where it may not lie, or is sure to
     * cover more than the best place so far, it answers with what it was given. ([cx], [cy]) is the
     * middle of the shape as seen from the crossing. With [begin] what is written above it counts
     * first, and its beginning, [begin] px to the left of the crossing, among equals; [up] and [down]
     * are the ways to its upper and its lower edge then. Where nothing is written it is the middle.
     */
    private inline fun search(
        crossings: Crossings, cx: Float, cy: Float, up: Float = 0f, down: Float = 0f, begin: Float = Float.NaN,
        ink: (x: Float, y: Float, over: Int) -> Int,
    ): FreeSpot {
        var least = Int.MAX_VALUE
        var closest = Float.POSITIVE_INFINITY
        var nearest = Float.MAX_VALUE
        var bestX = 0f
        var bestY = 0f
        for (r in 0 until crossings.rows) {
            val y = crossings.y0 + r * crossings.dy
            val row = if (begin.isNaN()) -1 else writtenAbove(y - up, y + down)
            val below = if (begin.isNaN()) 0f else if (row < 0) Float.POSITIVE_INFINITY else floor(max(0f, y - up - map.top - (row + 1) * map.cell) / crossings.dy)
            val beside = if (row < 0) Float.NaN else map.left + begins[row] * map.cell + begin
            for (c in 0 until crossings.columns) {
                val x = crossings.x0 + c * crossings.dx
                // one more than the least: as much ink as the best place is still worth a look
                val over = if (least == Int.MAX_VALUE) least else least + 1
                val covered = ink(x, y, over)
                if (covered >= over) continue
                val ox = if (beside.isNaN()) x + cx - middle.x else x - beside
                val oy = y + cy - middle.y
                val away = ox * ox + oy * oy
                if (covered < least || below < closest || below == closest && away < nearest) {
                    least = covered
                    closest = below
                    nearest = away
                    bestX = x
                    bestY = y
                }
            }
        }
        if (least != Int.MAX_VALUE) return FreeSpot(bestX, bestY, fits = true, least)
        val spot = crossings.nearest(middle.x - cx, middle.y - cy)
        return FreeSpot(spot.x, spot.y, fits = false)
    }

    private fun isFreeRect(l: Float, t: Float, r: Float, b: Float): Boolean {
        val p = area.page
        if (l < p.left - TOUCH || t < p.top - TOUCH || r > p.right + TOUCH || b > p.bottom + TOUCH) return false
        for (o in area.blocked) if (l < o.right && r > o.left && t < o.bottom && b > o.top) return false
        return true
    }

    private fun isFreeSquare(x: Float, y: Float, half: Float, strip: Float): Boolean {
        val p = area.page
        if (x - half < p.left - TOUCH || y - half < p.top - TOUCH || x + half > p.right + TOUCH || y + strip > p.bottom + TOUCH) return false
        for (o in area.blocked) {
            if (o.bottom <= y - half || o.top >= y + strip) continue
            // where the obstacle ends at the bottom the triangle beside it is widest
            val w = half - max(0f, y - o.bottom)
            if (x - w < o.right && x + w > o.left) return false
        }
        return true
    }

    private fun inkInRect(l: Float, t: Float, r: Float, b: Float): Int {
        val table = table
        val stride = map.width + 1
        val c0 = floor((l - map.left) / map.cell + EDGE).toInt().coerceIn(0, map.width)
        val c1 = ceil((r - map.left) / map.cell - EDGE).toInt().coerceIn(c0, map.width)
        val r0 = floor((t - map.top) / map.cell + EDGE).toInt().coerceIn(0, map.height)
        val r1 = ceil((b - map.top) / map.cell - EDGE).toInt().coerceIn(r0, map.height)
        return table[r1 * stride + c1] - table[r0 * stride + c1] - table[r1 * stride + c0] + table[r0 * stride + c0]
    }

    /** Gives up, with [over] or more, as soon as there is that much. */
    private fun inkUnderSquare(zeroX: Float, zeroY: Float, half: Float, strip: Float, over: Int): Int {
        val x = zeroX - map.left
        val y = zeroY - map.top
        val rows = rows
        val cell = map.cell
        val stride = map.width + 1
        val first = floor((y - half) / cell).toInt().coerceIn(0, map.height)
        val last = ceil((y + strip) / cell).toInt().coerceIn(first, map.height)
        var sum = 0
        // from the wide end to the tip: that way it is soon too much
        for (r in last - 1 downTo first) {
            val w = half - max(0f, y - (r + 0.5f) * cell)
            if (w <= 0f) break
            val c0 = ((x - w) / cell + 0.5f).toInt().coerceIn(0, map.width)
            val c1 = ((x + w) / cell + 0.5f).toInt().coerceIn(c0, map.width)
            sum += rows[r * stride + c1] - rows[r * stride + c0]
            if (sum >= over) return over
        }
        return sum
    }

    companion object {
        /** Crossings that are closer than this many squares of the map look the same in it. */
        const val CLOSEST_CELLS = 2f

        /** Half of the long edge of the set square, which is also its height, in mm of the page. */
        private const val SQUARE_HALF_MM = NativeEngine.SET_SQUARE_LENGTH / PT_PER_MM / 2

        /** The strip below the long edge that should be free as well. */
        private const val SQUARE_STRIP_MM = 5f

        /** The middle of the set square lies so far above its zero mark. */
        const val SQUARE_MIDDLE_MM = 27f

        /** The middle of the free area is looked for in steps of so many squares. */
        private const val MIDDLE_CELLS = 2f

        /** So much (px) may a shape that just fits be larger than its place, and no more is lost when px are rounded. */
        private const val TOUCH = 0.5f

        /** A square of the map counts only when more than this part of it is under the shape. */
        private const val EDGE = 0.01f
    }
}

/**
 * What new things should not cover on the part of [ps] in view, or in [area] (px of the canvas) when it
 * lies at [view]: its ink, what is printed on it, its images, its text boxes, and the guests that lie there,
 * but not one [of] the same kind. With another [view] than that of now the guests are left out: they are only
 * where they are. [flags]: ink that is left out (`NativeEngine.RENDER_…`). [cell]: the side of a square of the
 * map in px, when it is not to be chosen by the area. Main thread; workers draw it.
 */
internal suspend fun CanvasEditorController.inkInView(
    ps: PageSlot, of: Class<out PageGuest>? = null, view: PageView = viewOf(ps), area: Rect? = null, flags: Int = 0,
    cell: Float = 0f,
): InkMap {
    val map = when {
        area == null -> InkMap.of(viewport.width, viewport.height, density)
        cell > 0f -> InkMap(ceil(area.width / cell).toInt(), ceil(area.height / cell).toInt(), cell, area.left, area.top)
        else -> InkMap.of(area, density)
    }
    if (view == viewOf(ps)) map.addWhere { l, t, r, b -> guests.covers(l, t, r, b, but = of) }
    val scale = view.scale
    val left = -view.left / scale
    val top = -view.top / scale
    refreshBoxes(ps)
    for (box in ps.boxes) {
        val b = box.bounds
        map.addBox(Rect((b[0] - left) * scale, (b[1] - top) * scale, (b[2] - left) * scale, (b[3] - top) * scale))
    }
    // held while it is drawn: it may scroll out of sight meanwhile
    if (ps.engine != null) app.pageStore.withPage(docId, ps.id, allowReadOnly = true) { map.addPage(it.handle, left, top, scale, flags) }
    // one that has not been drawn yet is not seen either
    ps.pdfPreview?.let { map.addPdf(it, view.left, view.top, ps.entity.width * scale / it.width) }
    return map
}

/** The lines printed on this page. One with a PDF has none of its own. */
internal val PageSlot.printedLines: PrintedGrid
    get() = PrintedGrid.of(if (entity.pdfAsset != null) PaperTemplate.BLANK else entity.template, entity.spacing, clipW, clipH)
