package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PaperColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Builds the [Backdrop] of pages and remembers the latest ones. One instance serves the canvas,
 * thumbnails and exports, so they agree, and a page one comes back to has its backdrop at once.
 *
 * A backdrop is a pure function of its [Request]: what lies under the ink is drawn small (about
 * 2 pt per cell, coarser on very large pictures) with the painter of the canvas, the engine
 * reduces that to light and dark ground (`NativeEngine.backdropField`), and the borders that
 * come from an image or box itself are taken from its exact outline. Only what is there costs
 * anything: a PDF page is looked at as a whole, on paper only the surroundings of images and
 * filled boxes, and a page without any of them needs no backdrop at all.
 */
class BackdropSource(private val app: AppContainer) {
    /** Everything the backdrop of a page depends on. Equal requests have equal backdrops. */
    @ConsistentCopyVisibility
    data class Request internal constructor(
        val docId: String,
        val paper: Int,
        internal val pdf: Pdf?,
        internal val boxes: List<Box>,
    )

    internal data class Pdf(val asset: String, val page: Int, val width: Float, val height: Float)

    /** An image, or the fill of a text box. */
    internal data class Box(val image: ImagePayload?, val fill: Int, val radius: Float, val m: List<Float>, val w: Float, val h: Float) {
        val matrix: Matrix get() = Matrix().apply { setValues(floatArrayOf(m[0], m[2], m[4], m[1], m[3], m[5], 0f, 0f, 1f)) }

        /** The exact outline on the page. */
        fun outline(): Path = Path().apply {
            if (radius > 0f) addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW) else addRect(0f, 0f, w, h, Path.Direction.CW)
            transform(matrix)
        }
    }

    /**
     * The backdrop of a request (null: the page is seen like plain paper). [complete] is false
     * when a picture could not be drawn (yet): then it is not remembered, and asking again later
     * can give another answer.
     */
    class Result internal constructor(val backdrop: Backdrop?, val complete: Boolean)

    private val done = object : LruCache<Request, Result>(REMEMBERED) {}
    private val building = Mutex()
    private val images by lazy { ImageCache(app.context, app.files, IMAGE_BYTES) }

    /**
     * What the backdrop of [page] on [paper] depends on, given its box elements in z-order, or
     * null when nothing but paper lies under its ink.
     */
    fun request(page: PageEntity, paper: Int, items: List<BoxItem>): Request? {
        val pdf = page.pdfAsset?.takeUnless { page.isInfinite }?.let { Pdf(it, page.pdfPageIndex, page.width, page.height) }
        var boxes: ArrayList<Box>? = null
        for (item in items) {
            val image = item.image?.takeIf { it.opacity > 0f }
            val text = item.text?.takeIf { it.background ushr 24 != 0 }
            if (image == null && text == null || item.element.w <= 0f || item.element.h <= 0f || item.m.any { !it.isFinite() }) continue
            val box = Box(image, text?.background ?: 0, image?.cornerRadius ?: text?.cornerRadius ?: 0f, item.m.asList(), item.element.w, item.element.h)
            (boxes ?: ArrayList<Box>().also { boxes = it }) += box
        }
        if (pdf == null && boxes == null) return null
        return Request(page.docId, paper, pdf, boxes ?: emptyList())
    }

    /** The finished backdrop of [request] if it is remembered. */
    fun remembered(request: Request): Result? = done.get(request)

    /** The backdrop of [request], built off the main thread unless it is remembered. */
    suspend fun of(request: Request): Result {
        done.get(request)?.let { return it }
        return withContext(Dispatchers.Default) {
            // one at a time: windows and thumbnails often ask for the same page
            building.withLock {
                done.get(request) ?: buildSafely(request).also { if (it.complete) done.put(request, it) }
            }
        }
    }

    /** What the ink of [page] is seen on with these box elements (thumbnails and exports). */
    suspend fun ground(page: PageEntity, paper: Int, items: List<BoxItem>, adapts: Boolean): InkGround =
        InkGround(paper, request(page, paper, items)?.let { of(it).backdrop }, adapts)

    // ------------------------------------------------------------------ building

    private class Patch(val area: RectF, val boxes: List<Box>)

    /** Without a backdrop the page is simply seen like its paper: never a reason to fail. */
    private suspend fun buildSafely(request: Request): Result = try {
        build(request)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result(null, complete = false)
    } catch (e: LinkageError) {
        Result(null, complete = false)
    } catch (e: OutOfMemoryError) {
        Result(null, complete = false)
    }

    private suspend fun build(request: Request): Result {
        val total = Array(LEVELS) { Path().apply { fillType = Path.FillType.EVEN_ODD } }
        var complete = true
        for (patch in patches(request)) {
            if (!addPatch(request, patch, total)) complete = false
        }
        return Result(finish(request, total), complete)
    }

    /** The page areas to look at: all of a PDF page, otherwise groups of boxes that touch. */
    private fun patches(request: Request): List<Patch> {
        request.pdf?.let { return listOf(Patch(RectF(0f, 0f, it.width, it.height), request.boxes)) }
        class Group(val area: RectF, val members: ArrayList<Int>)
        val groups = ArrayList<Group>()
        request.boxes.forEachIndexed { index, box ->
            val area = RectF(0f, 0f, box.w, box.h)
            box.matrix.mapRect(area)
            area.inset(-MARGIN, -MARGIN)
            val group = Group(area, arrayListOf(index))
            // a new box can connect groups that were apart, and the larger area touch further ones
            while (true) {
                val other = groups.firstOrNull { RectF.intersects(it.area, group.area) } ?: break
                groups.remove(other)
                group.area.union(other.area)
                group.members += other.members
            }
            groups += group
        }
        return groups.map { g -> Patch(g.area, g.members.sorted().map { request.boxes[it] }) }
    }

    /** Adds the flipped ground of one patch to [total]; false when a picture is missing. */
    private suspend fun addPatch(request: Request, patch: Patch, total: Array<Path>): Boolean {
        val area = patch.area
        val cell = max(CELL, max(area.width(), area.height()) / MAX_CELLS)
        val w = ceil(area.width() / cell).toInt().coerceAtLeast(1)
        val h = ceil(area.height() / cell).toInt().coerceAtLeast(1)
        val pxPerPt = OVERSAMPLE / cell
        val pw = w * OVERSAMPLE
        val ph = h * OVERSAMPLE
        var complete = true

        // The picture of the ground, and which box is on top at every pixel of it.
        val colors = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val tops = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(colors)
        canvas.drawColor(request.paper)
        val top = Canvas(tops)
        val topPaint = Paint().apply { color = LAYER }
        val pdf = request.pdf
        if (pdf != null) {
            val background = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            if (renderPdf(request.docId, pdf, RectF(area.left, area.top, area.left + pw / pxPerPt, area.top + ph / pxPerPt), background)) {
                canvas.drawBitmap(background, 0f, 0f, null)
            } else {
                complete = false
            }
            background.recycle()
        } else {
            top.drawColor(LAYER)
        }
        for (c in arrayOf(canvas, top)) {
            c.scale(pxPerPt, pxPerPt)
            c.translate(-area.left, -area.top)
        }
        if (pdf != null) top.drawRect(area, topPaint)
        val painter = BoxPainter(images)
        val outlines = ArrayList<Path>()
        for (box in patch.boxes) {
            val drawn = painter.drawGround(canvas, request.docId, box, pxPerPt)
            if (!drawn) {
                complete = false
                continue
            }
            if (outlines.size == MAX_LAYERS) break
            outlines += box.outline()
            topPaint.color = LAYER or outlines.size
            top.drawPath(outlines.last(), topPaint)
        }
        val field = NativeEngine.backdropField(
            pixels(colors), pixels(tops), outlines.size + 1, w, h, OVERSAMPLE, area.left, area.top, cell, request.paper,
        )
        colors.recycle()
        tops.recycle()

        val read = ByteBuffer.wrap(field).order(ByteOrder.LITTLE_ENDIAN)
        for (level in 0 until LEVELS) {
            // From the bottom up: every box replaces what the ground under it was.
            val region = Path()
            for (layer in 0..outlines.size) {
                val outline = if (layer == 0) Path().apply { addRect(area, Path.Direction.CW) } else outlines[layer - 1]
                when (read.int) {
                    NativeEngine.AREA_NONE -> if (!region.isEmpty) region.op(outline, Path.Op.DIFFERENCE)
                    NativeEngine.AREA_ALL -> region.op(outline, Path.Op.UNION)
                    NativeEngine.AREA_OUTLINED -> {
                        val part = readPolygons(read)
                        part.op(outline, Path.Op.INTERSECT)
                        if (!region.isEmpty) region.op(outline, Path.Op.DIFFERENCE)
                        region.op(part, Path.Op.UNION)
                    }
                    else -> Unit // covered, or too thin to matter
                }
            }
            total[level].addPath(region)
        }
        return complete
    }

    /** False when the page cannot be drawn: it is white paper then, and what lies on it still counts. */
    private suspend fun renderPdf(docId: String, pdf: Pdf, region: RectF, dst: Bitmap): Boolean = try {
        app.pdfSource.render(docId, pdf.asset, pdf.page, region, dst)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    } catch (e: LinkageError) {
        false
    }

    private fun pixels(bitmap: Bitmap): IntArray =
        IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }

    private fun readPolygons(read: ByteBuffer): Path {
        val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
        repeat(read.int) {
            repeat(read.int) { i -> if (i == 0) path.moveTo(read.float, read.float) else path.lineTo(read.float, read.float) }
            path.close()
        }
        return path
    }

    private fun finish(request: Request, areas: Array<Path>): Backdrop? {
        if (areas.all { it.isEmpty }) return null
        val polygons = areas.map { Polygons.of(it, FLATTEN) }
        val bytes = NativeEngine.backdropBuild(polygons[0].points(), polygons[0].counts(), polygons[1].points(), polygons[1].counts())
        val native = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.LITTLE_ENDIAN).put(bytes).apply { rewind() }
        // Paths compute their bounds on demand: done now, they are only read from here on.
        val bounds = RectF()
        areas.forEach { @Suppress("DEPRECATION") it.computeBounds(bounds, true) }
        return Backdrop(request.paper, native, areas, overall(request, native), regions(polygons.flatMap { it.bounds() }.distinct()))
    }

    /** Whether more than half of a PDF page is of the other kind than white paper. */
    private fun overall(request: Request, native: ByteBuffer): Int {
        val pdf = request.pdf ?: return request.paper
        var flipped = 0
        for (row in 0 until PROBES) for (column in 0 until PROBES) {
            val x = pdf.width * (column + 0.5f) / PROBES
            val y = pdf.height * (row + 0.5f) / PROBES
            if (NativeEngine.backdropPlace(native, NativeEngine.LEVEL_DARK, x, y, x, y) == NativeEngine.PLACE_FLIPPED) flipped++
        }
        val other = if (PaperColors.isDark(request.paper)) InkContrast.LIGHT_GROUND else InkContrast.DARK_GROUND
        return if (flipped * 2 > PROBES * PROBES) other else request.paper
    }

    companion object {
        private const val LEVELS = 2

        /** Edge of a cell in pt, and the most cells along one side of a picture. */
        private const val CELL = 2f
        private const val MAX_CELLS = 512f

        /** Pixels per cell and direction. */
        private const val OVERSAMPLE = 2

        /** Free paper around a group of boxes, in pt. */
        private const val MARGIN = 8f
        private const val MAX_LAYERS = 4000
        private const val LAYER = Color.BLACK

        /** Deviation of flattened curves (round corners) in pt. */
        private const val FLATTEN = 0.03f
        private const val PROBES = 16
        private const val REMEMBERED = 48
        private const val IMAGE_BYTES = 6 * 1024 * 1024

        /**
         * The page areas in which [old] and [new] differ: ink there may have another colour now.
         * Off the main thread, unless one of them is null.
         */
        fun changes(old: Backdrop?, new: Backdrop?): List<RectF> {
            if (old === new) return emptyList()
            if (old == null) return new!!.regions
            if (new == null) return old.regions
            val out = ArrayList<RectF>()
            for (level in 0 until LEVELS) {
                val diff = Path(old.area(level))
                // (never leave a tile behind when the difference cannot be computed)
                if (!diff.op(new.area(level), Path.Op.XOR)) return regions(old.regions + new.regions)
                out += Polygons.of(diff, FLATTEN).bounds()
            }
            return regions(out.distinct())
        }

        /** [parts], or one region around all of them when there are many. */
        private fun regions(parts: List<RectF>): List<RectF> =
            if (parts.size <= MAX_REGIONS) parts else listOf(RectF(parts[0]).apply { parts.forEach { union(it) } })

        private const val MAX_REGIONS = 48
    }
}
