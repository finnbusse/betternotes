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

/**
 * What lies under the ink of a page besides its paper: the areas where images, notes or a printed
 * PDF page are light although the paper is dark, or dark although it is light (*flipped* ground).
 * There is one area per level, because black and white ink stop being readable at different
 * greys ([InkContrast.level]).
 *
 * Built by [BackdropSource], immutable, readable from every thread. Display state only: never
 * stored, not part of the undo history.
 */
class Backdrop internal constructor(
    /** The paper the areas refer to. */
    val paper: Int,
    /** The areas for the engine (`NativeEngine.backdropBuild`), a direct buffer no one writes to. */
    val native: ByteBuffer,
    private val areas: Array<Path>,
    /** What most of the page looks like: [paper], or a paper of the other kind (a dark PDF page). */
    val overall: Int,
    /** The page areas in which any place is flipped (bounds of its parts). */
    val regions: List<RectF>,
) {
    /** The flipped area of [level] in page units. Must not be changed. */
    fun area(level: Int): Path = areas[level]

    /** Where the page area lies at [level]: `NativeEngine.PLACE_*`. */
    fun place(level: Int, l: Float, t: Float, r: Float, b: Float): Int = NativeEngine.backdropPlace(native, level, l, t, r, b)
}

/**
 * What the ink and text of a page are seen on: its paper, its [backdrop] (null: nothing but
 * paper), and whether they adapt to it at all (`AppSettings.adaptInk`). Immutable, so tiles, wet
 * ink, the lifted selection and text always agree about it; the canvas exchanges it as a whole.
 */
class InkGround(val paper: Int, val backdrop: Backdrop?, val adapts: Boolean) {
    /** The paper for [InkContrast.shown], [InkContrast.AS_STORED] when ink does not adapt. */
    val inkPaper: Int get() = if (adapts) paper else InkContrast.AS_STORED

    /** Engine render flags ([InkContrast.renderFlags]). */
    val flags: Int = InkContrast.renderFlags(inkPaper)

    /** The backdrop for the engine's render calls. */
    val native: ByteBuffer? get() = backdrop?.native

    /** What a pen is previewed on: the ground most of the page has. */
    val overall: Int get() = backdrop?.overall ?: paper

    companion object {
        val NONE = InkGround(PaperColors.WHITE, null, false)
    }
}

/**
 * The colour of one piece of ink that is drawn as paths, or its two colours where it lies across
 * a border of the backdrop: what `Paper::tone` and `fill_two_tone` of the engine do for tiles.
 */
class InkTone {
    /** The colour of the ink; outside [area] when there are two. */
    var argb = 0
        private set
    private var other = 0

    /** Where the ink has its other colour (page units); null when it has only one. */
    private var area: Path? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }

    val isSplit: Boolean get() = area != null

    /** Looks up ink stored as [stored] in the page area [l], [t], [r], [b]; [exact] ink keeps its colour. */
    fun set(ground: InkGround, stored: Int, exact: Boolean, l: Float, t: Float, r: Float, b: Float) {
        area = null
        argb = stored
        if (exact || !ground.adapts) return
        argb = InkContrast.forPaper(stored, ground.paper)
        val backdrop = ground.backdrop ?: return
        val flipped = InkContrast.flipped(stored, ground.paper)
        if (flipped == argb) return
        val level = InkContrast.level(stored)
        when (backdrop.place(level, l, t, r, b)) {
            NativeEngine.PLACE_FLIPPED -> argb = flipped
            NativeEngine.PLACE_BOTH -> {
                other = flipped
                area = backdrop.area(level)
            }
        }
    }

    /**
     * Gives the ink that was drawn opaque into the current layer its other colour where it has
     * one. Its coverage stays, so the border shows no seam and the edges no fringe.
     */
    fun recolor(canvas: Canvas) {
        val area = area ?: return
        paint.color = other or (0xFF shl 24)
        canvas.drawPath(area, paint)
    }
}

/**
 * Draws highlighter and text in parts when they lie across a border of the backdrop. Without a
 * border under them nothing is clipped and nothing is drawn twice. Not thread-safe.
 */
class GroundPainter {
    private val light = Paint(Paint.FILTER_BITMAP_FLAG).also { InkGeometry.highlighterBlend(it, PaperColors.WHITE) }
    private val dark = Paint(Paint.FILTER_BITMAP_FLAG).also { InkGeometry.highlighterBlend(it, PaperColors.INK) }
    private val moved = Path()

    /** The paint that blends the highlighter layer with dark or light ground. */
    fun blend(onDark: Boolean): Paint = if (onDark) dark else light

    /**
     * Calls [draw] with the paint that blends the highlighter with the ground of the page area
     * [l], [t], [r], [b]: once, or once for the dark and once for the light part of it.
     * [toCanvas] maps page units to the coordinates of [canvas]; null when it is in page units.
     */
    inline fun highlight(canvas: Canvas, ground: InkGround, l: Float, t: Float, r: Float, b: Float, toCanvas: Matrix? = null, draw: (Paint) -> Unit) {
        val onDark = PaperColors.isDark(ground.paper)
        val place = ground.backdrop?.place(NativeEngine.LEVEL_DARK, l, t, r, b) ?: NativeEngine.PLACE_PAPER
        if (place != NativeEngine.PLACE_BOTH) {
            draw(blend(onDark != (place == NativeEngine.PLACE_FLIPPED)))
            return
        }
        for (flipped in 0..1) {
            canvas.save()
            clip(canvas, ground, NativeEngine.LEVEL_DARK, flipped == 1, toCanvas)
            draw(blend(onDark != (flipped == 1)))
            canvas.restore()
        }
    }

    /**
     * The paper that text of the box [box] in the page area [l], [t], [r], [b] is seen on
     * (`InkContrast.shown`): the fill of the box, or the ground there; [MIXED] when it lies
     * across a border, [InkContrast.AS_STORED] when it keeps its colours.
     */
    fun paperUnder(ground: InkGround, box: TextPayload, l: Float, t: Float, r: Float, b: Float): Int {
        if (box.exactColor || !ground.adapts) return InkContrast.AS_STORED
        if (box.background ushr 24 == 0xFF) return box.background
        val backdrop = ground.backdrop ?: return InkContrast.under(box.background, ground.paper)
        val d = backdrop.place(NativeEngine.LEVEL_DARK, l, t, r, b)
        val m = backdrop.place(NativeEngine.LEVEL_LIGHT, l, t, r, b)
        if (d == NativeEngine.PLACE_BOTH || m == NativeEngine.PLACE_BOTH) return MIXED
        return paperIn(ground, box, d == NativeEngine.PLACE_FLIPPED, m == NativeEngine.PLACE_FLIPPED)
    }

    /**
     * Calls [draw] with [paperUnder] the text of [box] in [bounds] (`[l, t, r, b]`, page units):
     * once, or for each kind of ground there, clipped to that ground.
     */
    inline fun text(canvas: Canvas, ground: InkGround, box: TextPayload, bounds: FloatArray, toCanvas: Matrix? = null, draw: (paper: Int) -> Unit) {
        val paper = paperUnder(ground, box, bounds[0], bounds[1], bounds[2], bounds[3])
        if (paper != MIXED) {
            draw(paper)
            return
        }
        for (part in 0..3) {
            val inDark = part and 1 != 0
            val inLight = part and 2 != 0
            if (!has(ground, NativeEngine.LEVEL_DARK, inDark, bounds) || !has(ground, NativeEngine.LEVEL_LIGHT, inLight, bounds)) continue
            canvas.save()
            clip(canvas, ground, NativeEngine.LEVEL_DARK, inDark, toCanvas)
            clip(canvas, ground, NativeEngine.LEVEL_LIGHT, inLight, toCanvas)
            draw(paperIn(ground, box, inDark, inLight))
            canvas.restore()
        }
    }

    /** The paper under the text of [box] inside or outside the flipped areas of the two levels. */
    fun paperIn(ground: InkGround, box: TextPayload, inDark: Boolean, inLight: Boolean): Int {
        val paper = ground.paper
        return when {
            // (what else is there already includes a translucent fill of the box)
            !inDark && !inLight -> InkContrast.under(box.background, paper)
            inDark && !InkContrast.isBelow(paper, NativeEngine.LEVEL_DARK) -> InkContrast.DARK_GROUND
            inLight && InkContrast.isBelow(paper, NativeEngine.LEVEL_LIGHT) -> InkContrast.LIGHT_GROUND
            else -> InkContrast.MIDDLE_GROUND
        }
    }

    /** Whether a part of [bounds] lies inside ([flipped]) or outside the flipped area of [level]. */
    fun has(ground: InkGround, level: Int, flipped: Boolean, bounds: FloatArray): Boolean {
        val place = ground.backdrop?.place(level, bounds[0], bounds[1], bounds[2], bounds[3]) ?: NativeEngine.PLACE_PAPER
        return place != if (flipped) NativeEngine.PLACE_PAPER else NativeEngine.PLACE_FLIPPED
    }

    /** Clips [canvas] to the inside ([flipped]) or outside of the flipped area of [level]. */
    fun clip(canvas: Canvas, ground: InkGround, level: Int, flipped: Boolean, toCanvas: Matrix? = null) {
        var area = ground.backdrop?.area(level) ?: return
        if (toCanvas != null) {
            area.transform(toCanvas, moved)
            area = moved
        }
        if (flipped) canvas.clipPath(area) else canvas.clipOutPath(area)
    }

    companion object {
        /** [paperUnder] text that lies across a border. */
        const val MIXED = 1
    }
}

/** Closed polygons in the layout of `NativeEngine.backdropBuild`, collected from paths and native results. */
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

    /** The bounds of each polygon, `[l, t, r, b]`. */
    fun bounds(): List<RectF> {
        var at = 0
        return List(n) { i ->
            val r = RectF(points[at], points[at + 1], points[at], points[at + 1])
            repeat(counts[i]) { r.union(points[at], points[at + 1]); at += 2 }
            r
        }
    }

    companion object {
        /** The contours of [path], curves flattened to within [error]. */
        fun of(path: Path, error: Float): Polygons {
            val out = Polygons()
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
