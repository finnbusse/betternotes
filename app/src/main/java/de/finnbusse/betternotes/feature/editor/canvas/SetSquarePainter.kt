package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.annotation.WorkerThread
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.render.GpuUploads
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Everything that decides what the set square looks like in one frame. px are those of the canvas;
 * the parts that come and go are 0..1.
 */
internal class SetSquareLook {
    /** The zero mark (px), and how far it is turned clockwise about it (degrees). */
    var x = 0f
    var y = 0f
    var turn = 0f

    /** Where its cross stands, seen from the zero mark: mm to the right along the long edge, and mm towards the tip. */
    var crossX = 0f
    var crossY = SetSquareShape.CROSS_MM

    /** dp per mm of the page now, and when the zoom last rested: for that one the print is made. */
    var k = 1f
    var printK = 1f

    /** The paper it lies on, opaque. */
    var paper = Color.WHITE

    /** Its page (px); infinite to the right and below for a board. */
    val page = RectF()

    var alpha = 1f
    var size = 1f
    var held = 0f
    var read = 0f
    var inner = 0f
    var flatRight = 0f
    var flatLeft = 0f
    var flip = 0f

    /** How much of each step of [PrintSteps] is there, by its number. */
    val steps = FloatArray(PrintSteps.LAST + 1)

    /** The drawn millimetres. */
    var inked = 0f
    var inkedFrom = 0f
    var inkedTo = 0f

    fun set(o: SetSquareLook) {
        x = o.x
        y = o.y
        turn = o.turn
        crossX = o.crossX
        crossY = o.crossY
        k = o.k
        printK = o.printK
        paper = o.paper
        page.set(o.page)
        alpha = o.alpha
        size = o.size
        held = o.held
        read = o.read
        inner = o.inner
        flatRight = o.flatRight
        flatLeft = o.flatLeft
        flip = o.flip
        o.steps.copyInto(steps)
        inked = o.inked
        inkedFrom = o.inkedFrom
        inkedTo = o.inkedTo
    }
}

/**
 * Draws the set square: clear glass with print, true to the page. The print is made for one zoom
 * ([SetSquareLook.printK]) and kept in arrays, so a frame is some twenty calls that hand over
 * whole arrays, and the numerals. While it moves these come from small pictures that were made
 * once for their size and tone; [draw] with `sharp` writes them as text, for a picture that stays.
 *
 * What it needs is made by the first drawing for a zoom, or before that by [prepare]. After that
 * nothing is allocated. One thread at a time; the picture that is shown at rest is made by another
 * painter on a worker ([SetSquarePicture]).
 *
 * [density] is px per dp.
 */
internal class SetSquarePainter(private val density: Float) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = LINE_DP * density
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadeLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val crossLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = CROSS_STROKE_DP * density
    }
    private val cross = Path().apply {
        val r = CROSS_ARM_DP * density
        moveTo(-r, -r)
        lineTo(r, r)
        moveTo(-r, r)
        lineTo(r, -r)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = TextFonts.typeface(TextFont.SANS)
        fontVariationSettings = "'wght' 450, 'opsz' 14, 'ROND' 100, 'slnt' 0"
        fontFeatureSettings = "tnum"
    }
    private val halo = Paint(text).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val stamp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dashes = DashedGuide(density)

    // ---- the print, in px from the zero mark; y grows downwards
    private var madeFor = Float.NaN

    /** px per mm of the page the print is made for. */
    private var mm = 0f

    /** One millimetre of print in px. */
    private var unit = 0f
    private val body = Path()
    private val outline = Path()

    /** The marks of one kind from left to right (edge) or from 10 to 170 degrees (ring), four values each. */
    private class Marks(size: Int) {
        val at = FloatArray(4 * size)
        var count = 0

        /** So many lie before the middle ([before]) or before 20 degrees; the last [behind] behind it or behind 160. */
        var before = 0
        var behind = 0

        fun clear() {
            count = 0
            before = 0
            behind = 0
        }

        fun add(x0: Float, y0: Float, x1: Float, y1: Float) {
            val o = 4 * count++
            at[o] = x0
            at[o + 1] = y0
            at[o + 2] = x1
            at[o + 3] = y1
        }
    }

    private val edge = Array(4) { Marks(EDGE_COUNT[it]) }
    private val ring = Array(4) { Marks(RING_COUNT[it]) }
    private val middle = Marks(1)
    private val parallels = Marks(3)

    /** The nine degrees at each end that are not printed at rest: 1 to 9, 171 to 179. */
    private val missing = Marks(18)

    /** Every mark of the long edge that is printed, from left to right; [edgeAt] says where each half mm begins. */
    private val inkedEdge = Marks(2 * EDGE_HALVES + 1)
    private val edgeAt = IntArray(2 * EDGE_HALVES + 2)

    /** Every whole degree that is printed, and the missing ones; [ringAt] says where each degree begins. */
    private val inkedRing = Marks(180)
    private val ringAt = IntArray(182)
    private var inkedLevel = -1

    /** Size of the numerals of the edge and the ring, px. */
    private var edgeSize = 0f
    private var ringSize = 0f
    private var edgeNumerals = 0f
    private var outerRow = 0f
    private var innerRow = 0f

    /** The numerals with their halos as pictures: 0 to 7 above, 20 to 160 below. */
    private var atlas: Bitmap? = null
    private var atlasEdge = 0f
    private var atlasRing = 0f
    private var atlasPaper = 0
    private var cellW = 0
    private var cellH = 0
    private val src = Rect()
    private val dst = RectF()

    private val corner = Path()

    /** Makes the print for [k] dp per mm on [paper], and the pictures of its numerals. Any thread, but not while it draws. */
    fun prepare(k: Float, paper: Int) {
        print(k)
        numerals(paper)
    }

    private fun print(k: Float) {
        if (k == madeFor) return
        madeFor = k
        mm = k * density
        unit = PrintSteps.unit(k) * density
        val u = unit
        shape(body, 0f)
        shape(outline, OUTLINE_INSET_DP * density)

        for (m in edge) m.clear()
        for (h in -EDGE_HALVES..EDGE_HALVES) {
            val m = edge[kind(h)]
            val x = h / 2f * mm
            m.add(x, 0f, x, -EDGE_LENGTH[kind(h)] * u)
            if (h < 0) m.before++ else if (h > 0) m.behind++
        }
        val r = SetSquareShape.RING_MM * mm
        for (m in ring) m.clear()
        for (h in 2 * RING_FROM..2 * RING_TO) {
            val m = ring[kind(h)]
            radial(m, h / 2f, r - RING_LENGTH[kind(h)] * u, r)
            if (h < 2 * RING_FEW_FROM) m.before++ else if (h > 2 * RING_FEW_TO) m.behind++
        }
        missing.clear()
        for (d in 1..9) radial(missing, d.toFloat(), r - RING_LENGTH[kind(2 * d)] * u, r)
        for (d in 171..179) radial(missing, d.toFloat(), r - RING_LENGTH[kind(2 * d)] * u, r)

        val dp = density
        edgeSize = (2.05f * u / dp).coerceIn(9f, 15f) * dp
        ringSize = (1.85f * u / dp).coerceIn(9f, 13.5f) * dp
        edgeNumerals = EDGE_LENGTH[TEN] * u + 0.86f * edgeSize
        outerRow = r - RING_LENGTH[TEN] * u - 0.95f * ringSize
        innerRow = outerRow - 1.3f * ringSize
        middle.clear()
        middle.add(0f, -(EDGE_LENGTH[TEN] * u + 1.7f * edgeSize), 0f, -(r - RING_LENGTH[TEN] * u - 1.7f * ringSize))
        parallels.clear()
        for (cm in 1..3) parallels.add(-(40 - 10 * cm) * mm, -10 * cm * mm, (40 - 10 * cm) * mm, -10 * cm * mm)
        inkedLevel = -1
    }

    /** The marks that can be inked are those that are there at step [level]. */
    private fun inkable(level: Int) {
        if (level == inkedLevel) return
        inkedLevel = level
        val u = unit
        inkedEdge.clear()
        for (h in -EDGE_HALVES..EDGE_HALVES) {
            edgeAt[h + EDGE_HALVES] = inkedEdge.count
            if (level < STEP_OF[kind(h)]) continue
            inkedEdge.add(h / 2f * mm, 0f, h / 2f * mm, -EDGE_LENGTH[kind(h)] * u)
        }
        edgeAt[2 * EDGE_HALVES + 1] = inkedEdge.count
        val r = SetSquareShape.RING_MM * mm
        inkedRing.clear()
        for (d in 0..180) {
            ringAt[d] = inkedRing.count
            if (d == 0 || d == 180 || level < STEP_OF[kind(2 * d)]) continue
            radial(inkedRing, d.toFloat(), r - RING_LENGTH[kind(2 * d)] * u, r)
        }
        ringAt[181] = inkedRing.count
    }

    private fun radial(m: Marks, degrees: Float, from: Float, to: Float) {
        val a = Math.toRadians(degrees.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        m.add(from * c, -from * s, to * c, -to * s)
    }

    /** The triangle with its rounded corners, [inset] px smaller on all sides. */
    private fun shape(path: Path, inset: Float) {
        val r = CORNER_MM * mm
        path.rewind()
        for (i in 0..2) {
            val cx = cornerX(i, inset)
            val cy = cornerY(i, inset)
            path.arcTo(cx - r, cy - r, cx + r, cy + r, NORMAL[(i + 2) % 3], CORNER_SWEEP[i], false)
        }
        path.close()
    }

    /** The centre of the rounding of corner [i]: left, tip, right. */
    private fun cornerX(i: Int, inset: Float): Float = (i - 1) * (SetSquareShape.HALF_MM * mm - (CORNER_MM * mm + inset) * WIDE)

    private fun cornerY(i: Int, inset: Float): Float =
        if (i == 1) -SetSquareShape.HALF_MM * mm + (CORNER_MM * mm + inset) * SQRT2 else -inset - CORNER_MM * mm

    // ---------------------------------------------------------------- numerals

    private fun numerals(paper: Int) {
        if (atlas != null && atlasEdge == edgeSize && atlasRing == ringSize && atlasPaper == paper) return
        atlasEdge = edgeSize
        atlasRing = ringSize
        atlasPaper = paper
        inks(paper)
        val size = max(edgeSize, ringSize)
        text.textSize = size
        cellW = ceil(text.measureText("000") + HALO * size).toInt() + 2 * CELL_ROOM
        cellH = ceil(1.1f * size + HALO * size).toInt() + 2 * CELL_ROOM
        // a new one each time: the frame that is on its way may still show the old one
        val bitmap = Bitmap.createBitmap(cellW * ATLAS_COLUMNS, cellH * ATLAS_ROWS, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        for (i in NUMERALS.indices) write(c, i, cellW * (i % ATLAS_COLUMNS + 0.5f), cellH * (i / ATLAS_COLUMNS + 0.5f))
        atlas = bitmap
    }

    private fun inks(paper: Int) {
        text.color = PageGuide.color(paper)
        halo.color = PageGuide.faded(paper or OPAQUE, HALO_ALPHA)
    }

    private fun write(canvas: Canvas, i: Int, x: Float, y: Float) {
        val size = if (i < EDGE_NUMERALS) edgeSize else ringSize
        text.textSize = size
        halo.textSize = size
        halo.strokeWidth = HALO * size
        canvas.drawText(NUMERALS[i], x, y + BASELINE * size, halo)
        canvas.drawText(NUMERALS[i], x, y + BASELINE * size, text)
    }

    /** Numeral [i] with its middle at ([x], [y]), turned by [turn]; those that would stand on their head turn over. */
    private fun numeral(canvas: Canvas, i: Int, x: Float, y: Float, turn: Float, alpha: Float, flip: Float, sharp: Boolean) {
        if (flip < 1f) put(canvas, i, x, y, turn, alpha * (1f - flip), sharp)
        if (flip > 0f) put(canvas, i, x, y, turn + 180f, alpha * flip, sharp)
    }

    private fun put(canvas: Canvas, i: Int, x: Float, y: Float, turn: Float, alpha: Float, sharp: Boolean) {
        val a = (alpha * 255f + 0.5f).toInt()
        if (a <= 0) return
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(turn)
        if (sharp) {
            dst.set(-cellW / 2f, -cellH / 2f, cellW / 2f, cellH / 2f)
            // the halo and the numeral fade as one
            canvas.saveLayerAlpha(dst, min(a, 255))
            write(canvas, i, 0f, 0f)
            canvas.restore()
        } else {
            val l = cellW * (i % ATLAS_COLUMNS)
            val t = cellH * (i / ATLAS_COLUMNS)
            src.set(l, t, l + cellW, t + cellH)
            dst.set(-cellW / 2f, -cellH / 2f, cellW - cellW / 2f, cellH - cellH / 2f)
            stamp.alpha = min(a, 255)
            canvas.drawBitmap(atlas!!, src, dst, stamp)
        }
        canvas.restore()
    }

    // ---------------------------------------------------------------- drawing

    /** Puts the canvas onto the glass: px of the print from the zero mark, turned with it. */
    private fun enter(canvas: Canvas, look: SetSquareLook) {
        canvas.save()
        canvas.translate(look.x, look.y)
        canvas.rotate(look.turn)
        // during a pinch the old print is scaled
        val s = look.k / look.printK
        if (s != 1f) canvas.scale(s, s)
        if (look.size != 1f) canvas.scale(look.size, look.size, 0f, -SetSquareShape.MIDDLE_MM * mm)
    }

    /** All of it but its shadow and the drawn millimetres. */
    fun draw(canvas: Canvas, look: SetSquareLook, sharp: Boolean = false) {
        if (look.alpha <= SEEN) return
        print(look.printK)
        numerals(look.paper)
        if (sharp) inks(look.paper)
        enter(canvas, look)
        val dark = PaperColors.isDark(look.paper)
        fill.color = glass(look.paper, dark, look.held, look.alpha)
        canvas.drawPath(body, fill)
        val s = look.steps
        val ink = PageGuide.color(look.paper)
        val all = look.alpha
        // both halves of the edge, one of them paler while the horizontal runs along it
        for (t in HALF..TEN) {
            val there = s[STEP_OF[t]] * all
            val m = edge[t]
            val left = there * mix(EDGE_ALPHA[t], EDGE_PALE[t], look.flatLeft)
            val right = there * mix(EDGE_ALPHA[t], EDGE_PALE[t], look.flatRight)
            if (left == right) {
                marks(canvas, m, 0, m.count, ink, left)
            } else {
                marks(canvas, m, 0, m.before, ink, left)
                marks(canvas, m, m.before, m.count - m.behind, ink, there * EDGE_ALPHA[t])
                marks(canvas, m, m.count - m.behind, m.count, ink, right)
            }
        }
        for (cm in -7..7) {
            val there = s[if (cm % 5 == 0) PrintSteps.FIVES else PrintSteps.ONES]
            val flat = if (cm > 0) look.flatRight else if (cm < 0) look.flatLeft else 0f
            numeral(canvas, abs(cm), cm * 10 * mm, -edgeNumerals, 0f, NUMERAL_ALPHA * there * (1f - flat) * all, look.flip, sharp)
        }
        // the ring reaches from 20 to 160 degrees first, then to its ends
        for (t in HALF..TEN) {
            val m = ring[t]
            val a = RING_ALPHA[t] * s[STEP_OF[t]] * all
            val ends = if (STEP_OF[t] >= PrintSteps.ONES) 1f else s[PrintSteps.ONES]
            if (ends == 1f) {
                marks(canvas, m, 0, m.count, ink, a)
            } else {
                marks(canvas, m, 0, m.before, ink, a * ends)
                marks(canvas, m, m.before, m.count - m.behind, ink, a)
                marks(canvas, m, m.count - m.behind, m.count, ink, a * ends)
            }
        }
        degrees(canvas, look, all, sharp)
        marks(canvas, parallels, 0, parallels.count, ink, PARALLEL_ALPHA * s[PrintSteps.SECOND_ROW] * all)
        marks(canvas, middle, 0, 1, ink, MIDDLE_ALPHA * s[PrintSteps.FIVES] * all)
        if (look.read > SEEN) horizontal(canvas, look, ink, all)
        val a = CROSS_ALPHA * s[PrintSteps.FIVES] * all
        if (a > SEEN) {
            canvas.save()
            canvas.translate(look.crossX * mm, -look.crossY * mm)
            canvas.rotate(-look.turn)
            crossLine.color = PageGuide.faded(ink, a)
            canvas.drawPath(cross, crossLine)
            canvas.restore()
        }
        line.color = PageGuide.faded(ink, ((if (dark) OUTLINE_DARK else OUTLINE_LIGHT) + OUTLINE_HELD * look.held) * all)
        canvas.drawPath(outline, line)
        canvas.restore()
    }

    /** The two rows of degrees: from the right outside, from the left inside. The one that is read stands in front. */
    private fun degrees(canvas: Canvas, look: SetSquareLook, all: Float, sharp: Boolean) {
        val second = look.steps[PrintSteps.SECOND_ROW]
        val inner = look.inner
        // with room for one row only it is the one that is read
        val outerAlpha = second * mix(NUMERAL_ALPHA, OTHER_ALPHA, inner) + (1f - second) * NUMERAL_ALPHA * (1f - inner)
        val innerAlpha = second * mix(OTHER_ALPHA, NUMERAL_ALPHA, inner)
        val insteadAlpha = (1f - second) * NUMERAL_ALPHA * inner
        for (d in 20..160 step 10) {
            val there = all * look.steps[if (d % 30 == 0) PrintSteps.FIVES else PrintSteps.ONES]
            if (there <= SEEN) continue
            val a = Math.toRadians(d.toDouble())
            val c = cos(a).toFloat()
            val s = -sin(a).toFloat()
            val i = EDGE_NUMERALS + d / 10 - 2
            val other = EDGE_NUMERALS + (180 - d) / 10 - 2
            val turn = 90f - d
            if (d == 90) {
                numeral(canvas, i, outerRow * c, outerRow * s, turn, NUMERAL_ALPHA * there, look.flip, sharp)
                continue
            }
            if (outerAlpha > SEEN) numeral(canvas, i, outerRow * c, outerRow * s, turn, outerAlpha * there, look.flip, sharp)
            if (insteadAlpha > SEEN) numeral(canvas, other, outerRow * c, outerRow * s, turn, insteadAlpha * there, look.flip, sharp)
            if (innerAlpha > SEEN) numeral(canvas, other, innerRow * c, innerRow * s, turn, innerAlpha * there, look.flip, sharp)
        }
    }

    /** The horizontal of the page through the zero mark, and the degrees between it and the edge. */
    private fun horizontal(canvas: Canvas, look: SetSquareLook, ink: Int, all: Float) {
        val d = look.turn % 180f
        val a = look.read * all
        val s = look.steps
        val level = levelOf(s)
        inkable(level)
        val pale = MISSING_ALPHA * s[PrintSteps.ONES] * all
        marks(canvas, missing, 0, 9, ink, pale * look.flatRight)
        marks(canvas, missing, 9, 18, ink, pale * look.flatLeft)
        val first = if (level >= PrintSteps.ONES) RING_FROM else RING_FEW_FROM
        val last = if (level >= PrintSteps.ONES) RING_TO else RING_FEW_TO
        // counted from the right up to it, or from it to the left
        inked(canvas, max(first, 0), min(last, floor(d).toInt()), ink, a * (1f - look.inner))
        inked(canvas, max(first, ceil(d).toInt()), last, ink, a * look.inner)
        inked(canvas, 1, min(9, floor(d).toInt()), ink, a * look.flatRight)
        inked(canvas, max(171, ceil(d).toInt()), 179, ink, a * look.flatLeft)
        val r = SetSquareShape.RING_MM * mm + BEYOND_RING * unit
        val at = Math.toRadians(d.toDouble())
        dashes.draw(canvas, 0f, 0f, r * cos(at).toFloat(), -r * sin(at).toFloat(), ink, a)
    }

    private fun inked(canvas: Canvas, from: Int, to: Int, ink: Int, alpha: Float) {
        if (to < from) return
        marks(canvas, inkedRing, ringAt[from], ringAt[to + 1], ink, alpha)
    }

    /**
     * The drawn millimetres, from [SetSquareLook.inkedFrom] to [SetSquareLook.inkedTo]: one call.
     * [prepareInk] makes them ready.
     */
    fun drawInked(canvas: Canvas, look: SetSquareLook) {
        if (look.inked <= SEEN) return
        val from = ceil(look.inkedFrom * 2 - ROUNDING).toInt().coerceIn(-EDGE_HALVES, EDGE_HALVES + 1)
        val to = floor(look.inkedTo * 2 + ROUNDING).toInt().coerceIn(-EDGE_HALVES - 1, EDGE_HALVES)
        if (to < from) return
        prepareInk(look)
        enter(canvas, look)
        marks(canvas, inkedEdge, edgeAt[from + EDGE_HALVES], edgeAt[to + EDGE_HALVES + 1], PageGuide.color(look.paper), look.inked * look.alpha)
        canvas.restore()
    }

    /** Adds to [out] (px of the canvas) where [drawInked] draws. */
    fun coverInked(look: SetSquareLook, out: RectF) {
        if (look.inked <= SEEN) return
        val scale = look.k * density
        val a = Math.toRadians(look.turn.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val up = EDGE_LENGTH[TEN] * PrintSteps.unit(look.printK) * density * (look.k / look.printK)
        val room = LINE_DP * density
        for (mm in 0..1) for (high in 0..1) {
            val along = (if (mm == 0) look.inkedFrom else look.inkedTo) * scale
            val x = look.x + along * c + high * up * s
            val y = look.y + along * s - high * up * c
            out.union(x - room, y - room, x + room, y + room)
        }
    }

    /** Whether [covered] says no for all that [drawInked] draws. */
    fun isInkedFree(look: SetSquareLook, covered: Covered): Boolean {
        if (look.inked <= SEEN) return true
        val scale = look.k * density
        val a = Math.toRadians(look.turn.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val up = EDGE_LENGTH[TEN] * PrintSteps.unit(look.printK) * density * (look.k / look.printK)
        val room = LINE_DP * density
        val from = min(look.inkedFrom, look.inkedTo) * scale - room
        val to = max(look.inkedFrom, look.inkedTo) * scale + room
        return isFree(look.x + from * c, look.y + from * s, c, s, to - from, low = -up - room, high = room, covered)
    }

    /** Fills the array of the drawn millimetres for this zoom: when the pen is caught, not while it draws. */
    fun prepareInk(look: SetSquareLook) {
        print(look.printK)
        inkable(levelOf(look.steps))
    }

    private fun levelOf(steps: FloatArray): Int {
        var l = PrintSteps.LAST
        while (l > 0 && steps[l] < 0.5f) l--
        return l
    }

    private fun marks(canvas: Canvas, m: Marks, from: Int, to: Int, ink: Int, alpha: Float) {
        if (to <= from || alpha <= SEEN) return
        line.color = PageGuide.faded(ink, alpha)
        canvas.drawLines(m.at, 4 * from, 4 * (to - from), line)
    }

    /**
     * Its shadow, only outside of it: on the clear part it would grey the notes. Three outlines,
     * each a little larger, moved down on the screen however it is turned.
     */
    fun drawShadow(canvas: Canvas, look: SetSquareLook) {
        if (look.alpha <= SEEN) return
        print(look.printK)
        enter(canvas, look)
        val turn = Math.toRadians(look.turn.toDouble())
        val downX = sin(turn).toFloat()
        val downY = cos(turn).toFloat()
        val alphas = if (PaperColors.isDark(look.paper)) SHADOW_DARK else SHADOW_LIGHT
        val r = CORNER_MM * mm
        for (n in SHADOW_GROWS_DP.indices) {
            val grown = r + SHADOW_GROWS_DP[n] * density
            val fall = SHADOW_FALLS_DP[n] * density
            val color = PageGuide.faded(Color.BLACK, alphas[n] * look.alpha)
            shade.color = color
            shadeLine.color = color
            // Edge i runs from corner i to the next one. Beside each lies a band, around each corner a
            // piece between two arcs: small areas, however large the glass is.
            for (i in 0..2) {
                val next = (i + 1) % 3
                val nx = NORMAL_X[i]
                val ny = NORMAL_Y[i]
                val wide = grown - r + fall * (nx * downX + ny * downY)
                val out = r + wide / 2
                shadeLine.strokeWidth = wide
                canvas.drawLine(
                    cornerX(i, 0f) + nx * out, cornerY(i, 0f) + ny * out,
                    cornerX(next, 0f) + nx * out, cornerY(next, 0f) + ny * out, shadeLine,
                )
                val from = (i + 2) % 3
                val cx = cornerX(i, 0f)
                val cy = cornerY(i, 0f)
                val ox = cx + fall * downX
                val oy = cy + fall * downY
                val wideFrom = grown + fall * (NORMAL_X[from] * downX + NORMAL_Y[from] * downY)
                corner.rewind()
                corner.arcTo(cx - r, cy - r, cx + r, cy + r, NORMAL[from], CORNER_SWEEP[i], false)
                corner.lineTo(cx + nx * (r + wide), cy + ny * (r + wide))
                corner.arcTo(ox - grown, oy - grown, ox + grown, oy + grown, NORMAL[from] + CORNER_SWEEP[i], -CORNER_SWEEP[i], false)
                corner.lineTo(cx + NORMAL_X[from] * wideFrom, cy + NORMAL_Y[from] * wideFrom)
                corner.close()
                canvas.drawPath(corner, shade)
            }
        }
        canvas.restore()
    }

    companion object {
        // The four kinds of marks, by their number in the tables below.
        private const val HALF = 0
        private const val FIVE = 2
        private const val TEN = 3

        /** Marks of the long edge from -70 to 70 mm, in half millimetres. */
        private const val EDGE_HALVES = 140
        private val EDGE_COUNT = intArrayOf(140, 112, 14, 15)

        /** The ring from 10 to 170 degrees; at small sizes from 20 to 160. */
        private const val RING_FROM = 10
        private const val RING_TO = 170
        private const val RING_FEW_FROM = 20
        private const val RING_FEW_TO = 160
        private val RING_COUNT = intArrayOf(160, 128, 16, 17)

        /** Lengths in millimetres of print: half, one, five, ten. */
        private val EDGE_LENGTH = floatArrayOf(1.2f, 1.9f, 2.9f, 4f)
        private val RING_LENGTH = floatArrayOf(1f, 1.6f, 2.4f, 3.3f)

        private val EDGE_ALPHA = floatArrayOf(0.34f, 0.5f, 0.62f, 0.86f)
        private val EDGE_PALE = floatArrayOf(0.14f, 0.2f, 0.25f, 0.34f)
        private val RING_ALPHA = floatArrayOf(0.3f, 0.44f, 0.6f, 0.82f)

        /** The step of [PrintSteps] with which each kind comes. */
        private val STEP_OF = intArrayOf(PrintSteps.HALVES, PrintSteps.ONES, PrintSteps.FIVES, PrintSteps.TENS)

        private const val NUMERAL_ALPHA = 0.84f

        /** The row of degrees that is not read. */
        private const val OTHER_ALPHA = 0.5f
        private const val MIDDLE_ALPHA = 0.5f
        private const val PARALLEL_ALPHA = 0.34f
        private const val CROSS_ALPHA = 0.62f

        /** The degrees that are printed only while the horizontal runs along the centimetres. */
        private const val MISSING_ALPHA = 0.44f

        /** The horizontal ends so many millimetres of print beyond the ring. */
        private const val BEYOND_RING = 2.4f

        private const val LINE_DP = 1f

        /** The outline lies inside the shape: ink beside the edge touches it. */
        private const val OUTLINE_INSET_DP = 0.5f
        private const val OUTLINE_LIGHT = 0.5f
        private const val OUTLINE_DARK = 0.56f

        /** In the hand the outline is so much stronger, and the wash has this opacity. */
        private const val OUTLINE_HELD = 0.2f
        private const val WASH_HELD = 0.12f

        /** A wash in the colour of the paper, over it a breath of ink. */
        private const val WASH_LIGHT = 0.28f
        private const val WASH_DARK = 0.3f
        private const val TINT_LIGHT = 0.022f
        private const val TINT_DARK = 0.055f

        /** Rounding of the corners. Only for the eye: a line may run to the sharp corner. */
        private const val CORNER_MM = 0.6f

        private val SHADOW_GROWS_DP = floatArrayOf(3.9f, 2.6f, 1.3f)
        private val SHADOW_FALLS_DP = floatArrayOf(1.5f, 1.2f, 0.9f)
        private val SHADOW_LIGHT = floatArrayOf(0.032f, 0.048f, 0.064f)
        private val SHADOW_DARK = floatArrayOf(0.1f, 0.15f, 0.2f)

        /** So far the shadow and the lines reach beyond the shape, in dp. */
        private const val REACH_DP = 6.5f

        /** The cross of `ms_close` at 20 dp: two lines with round ends. */
        private const val CROSS_ARM_DP = 224f / 960f * 20f
        private const val CROSS_STROKE_DP = 59.6f / 960f * 20f

        /** The halo around a numeral, by its size. */
        private const val HALO = 0.3f
        private const val HALO_ALPHA = 0.85f

        /** From the middle of a numeral down to its baseline, by its size. */
        private const val BASELINE = 0.355f

        private const val EDGE_NUMERALS = 8
        private val NUMERALS = Array(EDGE_NUMERALS + 15) { if (it < EDGE_NUMERALS) "$it" else "${(it - EDGE_NUMERALS + 2) * 10}" }
        private const val ATLAS_COLUMNS = 8
        private const val ATLAS_ROWS = 3

        /** Empty px around each picture, so that turning one never shows its neighbour. */
        private const val CELL_ROOM = 2

        private const val SQRT2 = 1.4142135f

        /** By how much a corner of 45 degrees is wider than what is taken off its sides. */
        private const val WIDE = 1f + SQRT2

        private const val LONG = 2

        // The three edges (left, right, long): where their outer side looks, in degrees clockwise from the right, and as a vector.
        private val NORMAL = floatArrayOf(225f, 315f, 90f)
        private val NORMAL_X = floatArrayOf(-SQRT2 / 2, SQRT2 / 2, 0f)
        private val NORMAL_Y = floatArrayOf(-SQRT2 / 2, -SQRT2 / 2, 1f)

        /** How far the outer side turns at each corner (left, tip, right). */
        private val CORNER_SWEEP = floatArrayOf(135f, 90f, 135f)

        private const val OPAQUE = 0xFF000000.toInt()

        /** Less than this cannot be seen. */
        private const val SEEN = 0.002f

        /** A millimetre that is reached counts, however its number was rounded. */
        private const val ROUNDING = 1e-3f

        /** Half millimetres or half degrees: the kind of the mark that stands there. */
        private fun kind(halves: Int): Int = if (halves % 20 == 0) TEN else if (halves % 10 == 0) FIVE else if (halves % 2 == 0) 1 else HALF

        private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

        /** The clear part: the wash with the breath of ink over it, as one colour. */
        private fun glass(paper: Int, dark: Boolean, held: Float, alpha: Float): Int {
            val wash = mix(if (dark) WASH_DARK else WASH_LIGHT, WASH_HELD, held)
            val tint = if (dark) TINT_DARK else TINT_LIGHT
            val ink = PageGuide.color(paper)
            val a = wash + tint - wash * tint
            fun part(shift: Int): Int =
                (((ink shr shift and 0xFF) * tint + (paper shr shift and 0xFF) * wash * (1f - tint)) / a + 0.5f).toInt().coerceIn(0, 255) shl shift
            return ((a * alpha * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or part(16) or part(8) or part(0)
        }

        /**
         * The set square or its shadow reaches into the area from ([left], [top]) to ([right],
         * [bottom]) (px of the canvas). Beside its slanting edges is free paper, half of [bounds].
         */
        fun touches(look: SetSquareLook, density: Float, left: Float, top: Float, right: Float, bottom: Float): Boolean {
            val size = look.k * density * max(1f, look.size)
            val room = REACH_DP * density
            // to the middle of the area, and half of its size
            val x = (left + right) / 2 - look.x
            val y = (top + bottom) / 2 - look.y
            val w = (right - left) / 2
            val h = (bottom - top) / 2
            val a = Math.toRadians(look.turn.toDouble())
            val c = cos(a).toFloat()
            val s = sin(a).toFloat()
            // apart when all of it lies beyond one of the edges
            for (i in NORMAL_X.indices) {
                val nx = c * NORMAL_X[i] - s * NORMAL_Y[i]
                val ny = s * NORMAL_X[i] + c * NORMAL_Y[i]
                val edge = if (i == LONG) 0f else SetSquareShape.HALF_LEG_MM * size
                if (nx * x + ny * y - abs(nx) * w - abs(ny) * h > edge + room) return false
            }
            // or beside it, above it or below it
            val r = SetSquareShape.HALF_MM * size
            return x - w < max(abs(c), s) * r + room && x + w > min(-abs(c), s) * r - room &&
                y - h < max(abs(s), -c) * r + room && y + h > min(-abs(s), -c) * r - room
        }

        /** The area (px of the canvas) in which the set square and its shadow lie. */
        fun bounds(look: SetSquareLook, density: Float, out: RectF) {
            val r = SetSquareShape.HALF_MM * look.k * density * max(1f, look.size)
            val a = Math.toRadians(look.turn.toDouble())
            val c = cos(a).toFloat() * r
            val s = sin(a).toFloat() * r
            val room = REACH_DP * density
            // the corners: (-1, 0), (1, 0) and the tip (0, 1) above
            out.set(
                look.x + min(-abs(c), s) - room, look.y + min(-abs(s), -c) - room,
                look.x + max(abs(c), s) + room, look.y + max(abs(s), -c) + room,
            )
        }
    }
}

/**
 * The set square at rest as a picture of what is in view, as sharp as the display. While nothing
 * about it changes, and above all while a stroke runs, that picture is all that is drawn.
 *
 * The canvas asks [draw] first. When that says false the picture does not show what is to be seen:
 * it is drawn live, and [make] on a worker gives a new one to [show]. Everything else is called on
 * the main thread.
 */
internal class SetSquarePicture(private val density: Float) {
    /** One finished picture, in parts no wider than [WIDEST]. */
    internal class Made(val look: SetSquareLook, val left: Int, val top: Int, val width: Int, val height: Int, val parts: Array<Bitmap>)

    private var made: Made? = null
    private val bounds = RectF()
    private val area = Rect()
    private val painter by lazy(LazyThreadSafetyMode.NONE) { SetSquarePainter(density) }

    /**
     * The part of the glass of [look] that is in view on a canvas of [width] x [height] px, into
     * [area]; false when there is nothing.
     */
    fun isInView(look: SetSquareLook, width: Int, height: Int): Boolean {
        SetSquarePainter.bounds(look, density, bounds)
        area.set(
            max(0, floor(bounds.left).toInt()), max(0, floor(bounds.top).toInt()),
            min(width, ceil(bounds.right).toInt()), min(height, ceil(bounds.bottom).toInt()),
        )
        return area.left < area.right && area.top < area.bottom
    }

    /** Draws the picture where the glass of [look] lies now; false when it shows something else or not all of it. */
    fun draw(canvas: Canvas, look: SetSquareLook): Boolean {
        val m = made ?: return false
        if (!isAlike(m.look, look)) return false
        if (!isInView(look, canvas.width, canvas.height)) return true
        // It is moved by whole px, or it would be blurred.
        val dx = (look.x - m.look.x).roundToInt()
        val dy = (look.y - m.look.y).roundToInt()
        val l = m.left + dx
        val t = m.top + dy
        if (!holds(m, l, t)) return false
        var x = l
        for (part in m.parts) {
            canvas.drawBitmap(part, x.toFloat(), t.toFloat(), null)
            x += part.width
        }
        return true
    }

    /** [draw] would show the glass exactly where it lies, not half a px beside it. */
    fun isExact(look: SetSquareLook, width: Int, height: Int): Boolean {
        val m = made ?: return false
        if (!isAlike(m.look, look)) return false
        val dx = look.x - m.look.x
        val dy = look.y - m.look.y
        if (abs(dx - dx.roundToInt()) > SAME_PX || abs(dy - dy.roundToInt()) > SAME_PX) return false
        if (!isInView(look, width, height)) return true
        return holds(m, m.left + dx.roundToInt(), m.top + dy.roundToInt())
    }

    /** The picture with its corner at ([l], [t]) px has all of [area]. The px at its rim are empty, and one more or less comes from rounding. */
    private fun holds(m: Made, l: Int, t: Int): Boolean =
        area.left >= l - 1 && area.top >= t - 1 && area.right <= l + m.width + 1 && area.bottom <= t + m.height + 1

    private fun isAlike(a: SetSquareLook, b: SetSquareLook): Boolean =
        a.turn == b.turn && a.k == b.k && b.k == b.printK && a.paper == b.paper && a.flip == b.flip && a.steps.contentEquals(b.steps)

    /** Shows [picture] from now on, null = none. */
    fun show(picture: Made?) {
        made = picture
    }

    /**
     * Makes the picture for [look], which nobody changes any more, on a canvas of [width] x
     * [height] px; null when nothing of it is in view. One call at a time.
     */
    @WorkerThread
    fun make(look: SetSquareLook, width: Int, height: Int): Made? {
        val bounds = RectF()
        SetSquarePainter.bounds(look, density, bounds)
        val l = max(0, floor(bounds.left).toInt())
        val t = max(0, floor(bounds.top).toInt())
        val w = min(width, ceil(bounds.right).toInt()) - l
        val h = min(height, ceil(bounds.bottom).toInt()) - t
        if (w <= 0 || h <= 0) return null
        val n = (w + WIDEST - 1) / WIDEST
        val parts = Array(n) { i ->
            val from = w * i / n
            val bitmap = Bitmap.createBitmap(w * (i + 1) / n - from, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.translate(-(l + from).toFloat(), -t.toFloat())
            // On its own page the shadow lies under the ink; beside it nothing else draws it.
            canvas.save()
            canvas.clipOutRect(look.page)
            painter.drawShadow(canvas, look)
            canvas.restore()
            painter.draw(canvas, look, sharp = true)
            GpuUploads.shared.upload(bitmap)
            bitmap
        }
        return Made(look, l, t, w, h, parts)
    }

    companion object {
        /** No part of a picture is wider, in px. */
        const val WIDEST = 2048
        private const val SAME_PX = 0.1f
    }
}
