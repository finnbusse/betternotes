package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.TextPayload
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * What lies under the ink of a page besides its paper: the areas where images, notes or a printed
 * PDF page are light although the paper is dark, or dark although it is light (*flipped* ground).
 * There is one area per level (`NativeEngine.LEVEL_BLACK` ... `LEVEL_WHITE`), because black, grey
 * and white ink stop being readable at different greys ([InkContrast.onGround]).
 *
 * It is put together from [parts] that do not touch, one for each group of images and notes.
 * Built by [BackdropSource], immutable, readable from every thread. Display state only: never
 * stored, not part of the undo history.
 */
class Backdrop internal constructor(
    /** The paper the areas refer to. */
    val paper: Int,
    internal val parts: List<Placed>,
    /** The printed PDF page, when there is one. */
    pdfPage: RectF? = null,
) {
    /**
     * A [part] whose origin lies at ([dx], [dy]) on the page; [boxes] are the images and notes it
     * shows, in z-order. It is [settled] when none of them was missing.
     */
    internal class Placed(val part: GroundPart, val dx: Float, val dy: Float, val boxes: List<BackdropSource.Box> = emptyList(), val settled: Boolean = true) {
        val regions: List<RectF> = part.regions.map { r -> RectF(r).apply { offset(dx, dy) } }

        fun isLike(other: Placed) = part === other.part && dx == other.dx && dy == other.dy
    }

    /** The areas for the engine (`NativeEngine.backdropPart`), a direct buffer no one writes to. */
    val native: ByteBuffer = assemble()

    /** The page areas in which any place is flipped (bounds of its outlines). */
    val regions: List<RectF> = parts.flatMap { it.regions }

    /** What most of the page looks like: [paper], or a paper of the other kind (a dark PDF page). */
    val overall: Int = pdfPage?.let(::overall) ?: paper

    /** Where the page area lies at [level]: `NativeEngine.PLACE_*`. */
    fun place(level: Int, l: Float, t: Float, r: Float, b: Float): Int = NativeEngine.backdropPlace(native, level, l, t, r, b)

    /** The flipped area of [level] in page units. */
    fun area(level: Int): Path = Cut().also { AreaCutter().cut(this, level, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, it) }.path

    /** The layout is documented at `NativeEngine.backdropPart`. */
    private fun assemble(): ByteBuffer {
        val out = ByteBuffer.allocateDirect(8 + parts.sumOf { HEADER_BYTES + it.part.bytes.size }).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(NativeEngine.BACKDROP_MAGIC).putInt(parts.size)
        for (p in parts) {
            val bounds = p.part.bounds
            out.putFloat(p.dx).putFloat(p.dy)
            out.putFloat(bounds.left + p.dx).putFloat(bounds.top + p.dy).putFloat(bounds.right + p.dx).putFloat(bounds.bottom + p.dy)
            out.putInt(p.part.bytes.size)
        }
        for (p in parts) out.put(p.part.bytes)
        out.rewind()
        return out
    }

    private fun overall(page: RectF): Int {
        var flipped = 0
        for (row in 0 until PROBES) for (column in 0 until PROBES) {
            val x = page.left + page.width() * (column + 0.5f) / PROBES
            val y = page.top + page.height() * (row + 0.5f) / PROBES
            if (place(NativeEngine.LEVEL_DARK, x, y, x, y) == NativeEngine.PLACE_FLIPPED) flipped++
        }
        val other = if (PaperColors.isDark(paper)) InkContrast.LIGHT_GROUND else InkContrast.DARK_GROUND
        return if (flipped * 2 > PROBES * PROBES) other else paper
    }

    private companion object {
        const val HEADER_BYTES = 28
        const val PROBES = 16
    }
}

/**
 * The flipped ground of one group of images and notes, in coordinates of its own: it stays the
 * same when they are moved together. [levels] holds the outlines of each level (even-odd).
 */
internal class GroundPart(levels: List<Polygons>) {
    val points: List<FloatArray> = levels.map { it.points() }
    val counts: List<IntArray> = levels.map { it.counts() }

    /** Per level the bounds of each polygon. */
    val boxes: List<List<RectF>> = levels.map { it.bounds() }

    /** For the engine. */
    val bytes: ByteArray = NativeEngine.backdropPart(
        FloatArray(points.sumOf { it.size }).also { all -> points.fold(0) { at, p -> p.copyInto(all, at); at + p.size } },
        counts.fold(IntArray(0)) { all, c -> all + c },
        IntArray(counts.size) { counts[it].size },
    )
    val regions: List<RectF> = outermost(boxes.flatten())
    val bounds: RectF = RectF(regions.firstOrNull() ?: RectF()).apply { regions.forEach { union(it) } }

    /** Bytes this takes up in memory, roughly. */
    val size: Int = 256 + bytes.size + points.sumOf { it.size } * 4

    companion object {
        /** The rectangles that do not lie inside another one. */
        fun outermost(all: List<RectF>): List<RectF> {
            val out = ArrayList<RectF>()
            for (r in all.sortedByDescending { it.width() * it.height() }) if (out.none { it.contains(r) }) out += r
            return out
        }
    }
}

/** The flipped area of a backdrop around one place ([path], page units, even-odd), kept from frame to frame. */
class Cut {
    val path = Path().apply { fillType = Path.FillType.EVEN_ODD }

    // what it was cut from, and where
    private var backdrop: Backdrop? = null
    private var level = 0
    private val at = RectF()

    /** False when this is what the path shows already. */
    internal fun begin(backdrop: Backdrop, level: Int, l: Float, t: Float, r: Float, b: Float): Boolean {
        if (this.backdrop === backdrop && this.level == level && at.left == l && at.top == t && at.right == r && at.bottom == b) return false
        this.backdrop = backdrop
        this.level = level
        at.set(l, t, r, b)
        path.rewind()
        path.fillType = Path.FillType.EVEN_ODD
        return true
    }
}

/**
 * Cuts the flipped area of a backdrop down to the surroundings of what is drawn: the outlines of
 * a photo have thousands of points, a tile or a stroke meets a few of them. Allocates nothing
 * once its buffers have grown, and does nothing while the surroundings stay the same. Not
 * thread-safe.
 */
class AreaCutter {
    private var a = FloatArray(512)
    private var b = FloatArray(512)

    /** Puts the flipped area of [level] around the page area into [into]. */
    fun cut(backdrop: Backdrop, level: Int, l: Float, t: Float, r: Float, b: Float, into: Cut) {
        // The cut itself must not be seen: it runs outside of what is drawn, and stays where it
        // is while a stroke or text grows a little.
        var grid = 16f
        while (grid < 1e6f && grid * 8f < r - l + b - t) grid *= 2f
        fun before(v: Float) = if (grid < 1e6f) (floor(v / grid) - 0.5f) * grid else v
        fun after(v: Float) = if (grid < 1e6f) (ceil(v / grid) + 0.5f) * grid else v
        val left = before(l)
        val top = before(t)
        val right = after(r)
        val bottom = after(b)
        if (!into.begin(backdrop, level, left, top, right, bottom)) return
        for (placed in backdrop.parts) {
            val part = placed.part
            val x0 = left - placed.dx
            val y0 = top - placed.dy
            val x1 = right - placed.dx
            val y1 = bottom - placed.dy
            if (part.bounds.left > x1 || part.bounds.right < x0 || part.bounds.top > y1 || part.bounds.bottom < y0) continue
            val points = part.points[level]
            val counts = part.counts[level]
            val boxes = part.boxes[level]
            var from = 0
            for (i in counts.indices) {
                val n = counts[i]
                val start = from
                from += n * 2
                val box = boxes[i]
                if (box.left > x1 || box.right < x0 || box.top > y1 || box.bottom < y0) continue
                polygon(points, start, n, x0, y0, x1, y1, placed.dx, placed.dy, into.path)
            }
        }
    }

    /** Sutherland-Hodgman: one polygon against the four sides, one after the other. */
    private fun polygon(points: FloatArray, start: Int, count: Int, x0: Float, y0: Float, x1: Float, y1: Float, dx: Float, dy: Float, into: Path) {
        // every side can add a point per crossing
        val room = (count + 4) * 2 * 4
        if (a.size < room) { a = FloatArray(room * 2); b = FloatArray(room * 2) }
        System.arraycopy(points, start, a, 0, count * 2)
        var n = count
        for (side in 0..3) {
            val axis = side and 1
            val limit = when (side) { 0 -> x0; 1 -> y0; 2 -> x1; else -> y1 }
            val sign = if (side < 2) 1f else -1f
            var m = 0
            for (i in 0 until n) {
                val p = i * 2
                val q = (if (i + 1 == n) 0 else i + 1) * 2
                val inP = (a[p + axis] - limit) * sign
                val inQ = (a[q + axis] - limit) * sign
                if (inP >= 0f) { b[m] = a[p]; b[m + 1] = a[p + 1]; m += 2 }
                if ((inP >= 0f) != (inQ >= 0f)) {
                    val k = inP / (inP - inQ)
                    val other = 1 - axis
                    b[m + axis] = limit
                    b[m + other] = a[p + other] + (a[q + other] - a[p + other]) * k
                    m += 2
                }
            }
            n = m / 2
            val swap = a; a = b; b = swap
            if (n < 3) return
        }
        into.moveTo(a[0] + dx, a[1] + dy)
        for (i in 1 until n) into.lineTo(a[2 * i] + dx, a[2 * i + 1] + dy)
        into.close()
    }
}

/**
 * What the ink and text of a page are seen on: its paper, its [backdrop] (null: nothing but
 * paper), and whether they adapt to it at all (`AppSettings.adaptInk`). Immutable, so tiles, wet
 * ink, the lifted selection and text always agree about it; the canvas exchanges it as a whole.
 */
class InkGround(
    val paper: Int,
    val backdrop: Backdrop?,
    val adapts: Boolean,
    /** Page areas with images or notes nobody has looked at yet: nothing is shown on them until then. */
    val unknown: List<RectF> = emptyList(),
) {
    /** The paper for [InkContrast.shown], [InkContrast.AS_STORED] when ink does not adapt. */
    val inkPaper: Int get() = if (adapts) paper else InkContrast.AS_STORED

    /** Engine render flags ([InkContrast.renderFlags]). */
    val flags: Int = InkContrast.renderFlags(inkPaper)

    /** The backdrop for the engine's render calls. */
    val native: ByteBuffer? get() = backdrop?.native

    /** What a pen is previewed on: the ground most of the page has. */
    val overall: Int get() = backdrop?.overall ?: paper

    /** The [unknown] areas that reach into the page area. */
    fun unknownIn(l: Float, t: Float, r: Float, b: Float): List<RectF> =
        if (unknown.isEmpty()) emptyList() else unknown.filter { it.left < r && it.right > l && it.top < b && it.bottom > t }

    /** The parts of the page area in which ink and text must wait to be shown. */
    fun hidden(l: Float, t: Float, r: Float, b: Float): List<RectF> = if (adapts) unknownIn(l, t, r, b) else emptyList()

    companion object {
        val NONE = InkGround(PaperColors.WHITE, null, false)
    }
}

/**
 * The colour of one piece of ink that is drawn as paths, or its colours where it lies across a
 * border of the backdrop: what `Paper::tone` and `fill_changing` of the engine do for tiles.
 */
class InkTone {
    /** The colour of the ink on ground like the paper, or its only one. */
    var argb = 0
        private set
    private val bands = IntArray(NativeEngine.LEVELS + 1)

    /** What covers [argb], one after the other: a colour, and where it is seen (page units). */
    private var changes = 0
    private val levels = IntArray(NativeEngine.LEVELS)
    private val colors = IntArray(NativeEngine.LEVELS)
    private val areas = Array(NativeEngine.LEVELS) { Cut() } // by level
    private val cutter = AreaCutter()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }

    val isSplit: Boolean get() = changes > 0

    /** Looks up ink stored as [stored] in the page area [l], [t], [r], [b]; [exact] ink keeps its colour. */
    fun set(ground: InkGround, stored: Int, exact: Boolean, l: Float, t: Float, r: Float, b: Float) {
        changes = 0
        argb = stored
        if (exact || !ground.adapts || !InkContrast.isNeutral(stored)) return
        argb = InkContrast.forPaper(stored, ground.paper)
        val backdrop = ground.backdrop ?: return
        for (band in bands.indices) bands[band] = InkContrast.onGround(stored, band, ground.paper)
        // only the bands there are in this area
        val home = InkContrast.band(ground.paper)
        val present = GroundBands.within(backdrop, home, l, t, r, b) { level -> bands[level] != bands[level + 1] }
        val darkest = GroundBands.darkest(present)
        val lightest = GroundBands.lightest(present)
        argb = bands[home.coerceIn(darkest, lightest)]
        var last = argb
        for (level in max(home, darkest) until lightest) last = change(backdrop, level, last, bands[level + 1], l, t, r, b)
        last = argb
        for (level in min(home, lightest) - 1 downTo darkest) last = change(backdrop, level, last, bands[level], l, t, r, b)
    }

    private fun change(backdrop: Backdrop, level: Int, from: Int, to: Int, l: Float, t: Float, r: Float, b: Float): Int {
        if (from != to) {
            cutter.cut(backdrop, level, l, t, r, b, areas[level])
            levels[changes] = level
            colors[changes++] = to
        }
        return to
    }

    /**
     * Gives the ink that was drawn opaque into the current layer its other colours where it has
     * them. Its coverage stays, so a border shows no seam and the edges no fringe.
     */
    fun recolor(canvas: Canvas) {
        for (i in 0 until changes) {
            paint.color = colors[i] or (0xFF shl 24)
            canvas.drawPath(areas[levels[i]].path, paint)
        }
    }
}

/** The bands of ground ([InkContrast.band]) there are in a page area, as one number: from the darkest to the lightest. */
@PublishedApi
internal object GroundBands {
    fun darkest(bands: Int) = bands shr 8
    fun lightest(bands: Int) = bands and 0xFF

    /**
     * The bands in the page area on a paper of the band [home]; levels that make no difference
     * ([matters]) are not looked at, so bands beyond them may be counted in.
     */
    inline fun within(backdrop: Backdrop, home: Int, l: Float, t: Float, r: Float, b: Float, matters: (Int) -> Boolean): Int {
        var darkest = 0
        var lightest = NativeEngine.LEVELS
        for (level in 0 until NativeEngine.LEVELS) {
            if (!matters(level)) continue
            val place = backdrop.place(level, l, t, r, b)
            if (place == NativeEngine.PLACE_BOTH) continue
            // on the lighter side of the level: like a paper that is, or flipped on a darker one
            if ((place == NativeEngine.PLACE_FLIPPED) == (level >= home)) darkest = max(darkest, level + 1) else lightest = min(lightest, level)
        }
        return (min(darkest, lightest) shl 8) or lightest
    }
}

/**
 * Draws highlighter, text and exported ink in parts when they lie across a border of the
 * backdrop. Without a border under them nothing is clipped and nothing is drawn twice. Not
 * thread-safe.
 */
class GroundPainter {
    private val light = Paint(Paint.FILTER_BITMAP_FLAG).also { InkGeometry.highlighterBlend(it, PaperColors.WHITE) }
    private val dark = Paint(Paint.FILTER_BITMAP_FLAG).also { InkGeometry.highlighterBlend(it, PaperColors.INK) }
    private val cutter = AreaCutter()
    private val cuts = Array(NativeEngine.LEVELS) { Cut() }
    private val area = Path()

    /** The paint that blends the highlighter layer with dark or light ground. */
    fun blend(onDark: Boolean): Paint = if (onDark) dark else light

    /**
     * Calls [draw] with the paint that blends the highlighter with the ground of the page area
     * [l], [t], [r], [b]: once, or once for the dark and once for the light part of it.
     * [toCanvas] maps page units to the coordinates of [canvas]; null when it is in page units.
     * [cut] is kept by whoever draws the same area again and again.
     */
    inline fun highlight(canvas: Canvas, ground: InkGround, l: Float, t: Float, r: Float, b: Float, toCanvas: Matrix? = null, cut: Cut? = null, draw: (Paint) -> Unit) {
        val onDark = PaperColors.isDark(ground.paper)
        val place = ground.backdrop?.place(NativeEngine.LEVEL_DARK, l, t, r, b) ?: NativeEngine.PLACE_PAPER
        if (place != NativeEngine.PLACE_BOTH) {
            draw(blend(onDark != (place == NativeEngine.PLACE_FLIPPED)))
            return
        }
        for (flipped in 0..1) {
            canvas.save()
            if (clip(canvas, ground, NativeEngine.LEVEL_DARK, flipped == 1, l, t, r, b, toCanvas, cut)) draw(blend(onDark != (flipped == 1)))
            canvas.restore()
        }
    }

    /**
     * The paper that text of the box [box] in the page area [l], [t], [r], [b] is seen on
     * (`InkContrast.shown`): the fill of the box, or the ground there; [MIXED] when it lies
     * across a border, [InkContrast.AS_STORED] when it keeps its colours. [anyColor]: the text
     * may have other colours than the box says (it is being edited).
     */
    fun paperUnder(ground: InkGround, box: TextPayload, l: Float, t: Float, r: Float, b: Float, anyColor: Boolean = false): Int {
        if (box.exactColor || !ground.adapts) return InkContrast.AS_STORED
        if (box.background ushr 24 == 0xFF) return box.background
        val bands = bands(ground, box, l, t, r, b, anyColor)
        val darkest = GroundBands.darkest(bands)
        val lightest = GroundBands.lightest(bands)
        if (borderIn(ground, box, darkest, lightest, anyColor)) return MIXED
        return paperIn(ground, box, darkest, lightest)
    }

    /**
     * Calls [draw] with [paperUnder] the text of [box] in [bounds] (`[l, t, r, b]`, page units):
     * once, or for each kind of ground there, clipped to that ground.
     */
    inline fun text(
        canvas: Canvas, ground: InkGround, box: TextPayload, bounds: FloatArray, toCanvas: Matrix? = null, anyColor: Boolean = false,
        draw: (paper: Int) -> Unit,
    ) {
        val paper = paperUnder(ground, box, bounds[0], bounds[1], bounds[2], bounds[3], anyColor)
        if (paper != MIXED) {
            draw(paper)
            return
        }
        val bands = bands(ground, box, bounds[0], bounds[1], bounds[2], bounds[3], anyColor)
        val lightest = GroundBands.lightest(bands)
        var from = GroundBands.darkest(bands)
        while (from <= lightest) {
            // together with the next bands as long as nothing in the text changes
            var to = from
            while (to < lightest && !differs(ground, box, to, anyColor)) to++
            canvas.save()
            val above = from == GroundBands.darkest(bands) || clipSide(canvas, ground, from - 1, true, bounds, toCanvas)
            if (above && (to == lightest || clipSide(canvas, ground, to, false, bounds, toCanvas))) draw(paperIn(ground, box, from, to))
            canvas.restore()
            from = to + 1
        }
    }

    @PublishedApi
    internal fun bands(ground: InkGround, box: TextPayload, l: Float, t: Float, r: Float, b: Float, anyColor: Boolean): Int {
        val home = InkContrast.band(ground.paper)
        val backdrop = ground.backdrop ?: return (home shl 8) or home
        return GroundBands.within(backdrop, home, l, t, r, b) { differs(ground, box, it, anyColor) }
    }

    private fun borderIn(ground: InkGround, box: TextPayload, darkest: Int, lightest: Int, anyColor: Boolean): Boolean {
        for (level in darkest until lightest) if (differs(ground, box, level, anyColor)) return true
        return false
    }

    /** Whether any colour of [box] is shown differently on the two sides of [level]. */
    @PublishedApi
    internal fun differs(ground: InkGround, box: TextPayload, level: Int, anyColor: Boolean): Boolean {
        if (anyColor) return true
        val below = InkContrast.ground(level, ground.paper)
        val above = InkContrast.ground(level + 1, ground.paper)
        if (InkContrast.forPaper(box.color, below) != InkContrast.forPaper(box.color, above)) return true
        for (i in box.spans.indices) {
            val span = box.spans[i]
            if (span.color == null && span.highlight == null) continue
            val color = span.color ?: box.color
            val marker = span.highlight ?: 0
            if (InkContrast.forPaper(color, InkContrast.under(marker, below)) != InkContrast.forPaper(color, InkContrast.under(marker, above))) return true
        }
        return false
    }

    /** The paper under the text of [box] where the ground lies in the bands [from] to [to], between which nothing in the text changes. */
    @PublishedApi
    internal fun paperIn(ground: InkGround, box: TextPayload, from: Int, to: Int): Int {
        val home = InkContrast.band(ground.paper)
        // (what else is there already includes a translucent fill of the box)
        return if (home in from..to) InkContrast.under(box.background, ground.paper) else InkContrast.ground(from, ground.paper)
    }

    /**
     * Calls [draw] with every colour of exported ink ([argb], [beyond]: `NativeEngine.exportOutlinesOver`)
     * in the page area [bounds], clipped to where it is seen.
     */
    inline fun ink(canvas: Canvas, ground: InkGround, argb: Int, beyond: IntArray, bounds: RectF, draw: (argb: Int) -> Unit) {
        val home = InkContrast.band(ground.paper)
        var darkest = 0
        var lightest = beyond.size
        // merged with the neighbours of the same colour, from the darkest band up
        val colorOf = { band: Int -> if (band == home) argb else if (band > home) beyond[band - 1] else beyond[band] }
        while (darkest <= lightest) {
            var to = darkest
            while (to < lightest && colorOf(to + 1) == colorOf(darkest)) to++
            canvas.save()
            val inside = (darkest == 0 || clip(canvas, ground, darkest - 1, darkest - 1 >= home, bounds.left, bounds.top, bounds.right, bounds.bottom)) &&
                (to == lightest || clip(canvas, ground, to, to < home, bounds.left, bounds.top, bounds.right, bounds.bottom))
            if (inside) draw(colorOf(darkest))
            canvas.restore()
            darkest = to + 1
        }
    }

    /** Clips to the ground on the lighter or darker side of [level]; false when nothing is left. */
    @PublishedApi
    internal fun clipSide(canvas: Canvas, ground: InkGround, level: Int, lighter: Boolean, bounds: FloatArray, toCanvas: Matrix?): Boolean {
        val home = InkContrast.band(ground.paper)
        return clip(canvas, ground, level, lighter == (level >= home), bounds[0], bounds[1], bounds[2], bounds[3], toCanvas)
    }

    /**
     * Clips [canvas] to the inside ([flipped]) or outside of the flipped area of [level]. Only
     * the page area [l], [t], [r], [b] may be drawn then. False when nothing of it is left.
     */
    fun clip(
        canvas: Canvas, ground: InkGround, level: Int, flipped: Boolean, l: Float, t: Float, r: Float, b: Float,
        toCanvas: Matrix? = null, cut: Cut? = null,
    ): Boolean {
        val backdrop = ground.backdrop ?: return !flipped
        val near = cut ?: cuts[level]
        cutter.cut(backdrop, level, l, t, r, b, near)
        val path = if (toCanvas == null) near.path else area.also { near.path.transform(toCanvas, it) }
        return if (flipped) canvas.clipPath(path) else canvas.clipOutPath(path)
    }

    companion object {
        /** [paperUnder] text that lies across a border. */
        const val MIXED = 1
    }
}

/** Closed polygons in the layout of `NativeEngine.backdropPart`, collected from paths and native results. */
internal class Polygons {
    var points = FloatArray(256)
        private set
    private var size = 0
    private var counts = IntArray(16)
    private var n = 0
    private var open = 0

    fun point(x: Float, y: Float) {
        if (size + 2 > points.size) points = points.copyOf(points.size * 2)
        points[size++] = x
        points[size++] = y
        open++
    }

    fun close() {
        if (open == 0) return
        if (n == counts.size) counts = counts.copyOf(n * 2)
        counts[n++] = open
        open = 0
    }

    val isEmpty: Boolean get() = n == 0
    fun points(): FloatArray = points.copyOf(size)
    fun counts(): IntArray = counts.copyOf(n)

    /** The bounds of each polygon. */
    fun bounds(): List<RectF> {
        var at = 0
        return List(n) { i ->
            val r = RectF(points[at], points[at + 1], points[at], points[at + 1])
            repeat(counts[i]) { r.union(points[at], points[at + 1]); at += 2 }
            r
        }
    }

    companion object {
        /** The contours of [path], curves flattened to within [error], added to [out]. */
        fun of(path: Path, error: Float, out: Polygons = Polygons()): Polygons {
            if (path.isEmpty) return out
            val a = path.approximate(error)
            var i = 0
            while (i + 2 < a.size) {
                // a new contour starts at the same length but at another place
                if (i > 0 && a[i] == a[i - 3] && (a[i + 1] != a[i - 2] || a[i + 2] != a[i - 1])) out.close()
                out.point(a[i + 1], a[i + 2])
                i += 3
            }
            out.close()
            return out
        }
    }
}
