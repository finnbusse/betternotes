package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.util.LruCache
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PaperColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Finds out what lies under the ink of pages ([Backdrop]) and remembers it. One instance serves
 * the canvas, thumbnails and exports, so they agree, and a page one comes back to has its
 * backdrop at once.
 *
 * A backdrop is a pure function of its [Request]. It is found in three steps, each of which is
 * remembered on its own, so that a change costs what it changes:
 *
 * 1. The *look* of a single image or of the PDF page: it is drawn small (about 2 pt per cell)
 *    with the painter of the canvas, and the engine reduces that to light and dark ground
 *    (`NativeEngine.backdropField`). This is the expensive part. It does not depend on where the
 *    image lies or on the paper, unless one can see through it. A note needs no picture, its
 *    ground is its fill.
 * 2. A *piece* of the page, a group of images and notes that touch: their looks, each cut with
 *    the exact outline of its box and covering what is below. A piece that is moved as a whole
 *    stays the same.
 * 3. The backdrop of the page: its pieces, each at its place.
 *
 * On paper without images or filled boxes there is nothing to do at all.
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

    internal data class Pdf(val asset: String, val page: Int, val width: Float, val height: Float) {
        val area: RectF get() = RectF(0f, 0f, width, height)
    }

    /** An image, or the fill of a text box. */
    internal data class Box(val image: ImagePayload?, val fill: Int, val radius: Float, val m: List<Float>, val w: Float, val h: Float) {
        val matrix: Matrix get() = Matrix().apply { setValues(floatArrayOf(m[0], m[2], m[4], m[1], m[3], m[5], 0f, 0f, 1f)) }

        /** Its bounds on the page. */
        val area: RectF get() = RectF(0f, 0f, w, h).also { matrix.mapRect(it) }

        /** How many pt of the page a unit of its own coordinates takes. */
        val scaleX: Float get() = hypot(m[0], m[1])
        val scaleY: Float get() = hypot(m[2], m[3])

        /** The exact outline on the page. */
        fun outline(): Path = Path().apply {
            if (radius > 0f) addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW) else addRect(0f, 0f, w, h, Path.Direction.CW)
            transform(matrix)
        }

        /** Print too small to write on is no ground of its own. */
        val isSmall: Boolean get() = w * scaleX * h * scaleY < MIN_AREA || min(w * scaleX, h * scaleY) < MIN_EDGE
    }

    /** The backdrop of a request as far as it is known. */
    class Result internal constructor(
        /** Null: the page is seen like plain paper. */
        val backdrop: Backdrop?,
        /** Page areas with images or notes that were not looked at yet (missing in [backdrop]). */
        val unknown: List<RectF>,
        /** The images whose file is not there (yet). They count as if they did not exist. */
        val missing: Set<String>,
        /** Nothing is left to be looked at. */
        val isFinal: Boolean,
    ) {
        /** Nothing could change this any more: only then it is remembered. */
        val complete: Boolean get() = isFinal && missing.isEmpty()
    }

    /** The flipped ground of one box or PDF page in its own coordinates. */
    private class Look(
        /** Per level the flipped part of it on dark and on light paper: [NONE], [ALL], or where. */
        val onDark: List<Path>,
        val onLight: List<Path>,
    ) {
        fun flipped(level: Int, paper: Int): Path = (if (InkContrast.isBelow(paper, level)) onDark else onLight)[level]

        fun isPlain(paper: Int) = (0 until LEVELS).all { flipped(it, paper) === NONE }

        /** Roughly the bytes it takes up. */
        var size = 256
    }

    /** What a look depends on: the image or fill without its place, or everything [beneath] it as well when one sees through it. */
    private data class LookKey(val docId: String, val image: ImagePayload?, val fill: Int, val w: Float, val h: Float, val scaleX: Int, val scaleY: Int, val beneath: PieceKey?)

    /** A group of boxes that touch, relative to the origin of the piece. */
    private data class PieceKey(val docId: String, val paper: Int, val pdf: Pdf?, val boxes: List<Box>)

    private class Piece(val key: PieceKey, val dx: Float, val dy: Float, val area: RectF, val boxes: List<Box>)

    /** What was found out about a piece; [part] is null when it looks like the paper. */
    private class Found(val part: GroundPart?, val missing: Set<String>)

    private val done = object : LruCache<Request, Result>(REMEMBERED_BYTES) {
        override fun sizeOf(key: Request, value: Result) = 512 + 256 * key.boxes.size + (value.backdrop?.native?.capacity() ?: 0)
    }
    private val pieces = object : LruCache<PieceKey, Found>(REMEMBERED_BYTES) {
        override fun sizeOf(key: PieceKey, value: Found) = 512 + 256 * key.boxes.size + (value.part?.size ?: 0)
    }
    private val looks = object : LruCache<LookKey, Look>(REMEMBERED_BYTES) {
        override fun sizeOf(key: LookKey, value: Look) = 512 + 256 * (key.beneath?.boxes?.size ?: 0) + value.size
    }

    /** Decoding and looking at pictures, a few at a time and in turn for all who ask: nobody waits for more than one picture of another page. */
    private val workers = Semaphore(WORKERS)
    private val images by lazy { ImageCache(app.context, app.files, IMAGE_BYTES) }

    /** Tests hold back or count the looks at pictures with it; it is given the name of the image. */
    @Volatile internal var beforeLook: (suspend (asset: String?) -> Unit)? = null

    /**
     * What the backdrop of [page] on [paper] depends on, given its box elements in z-order, or
     * null when nothing but paper lies under its ink.
     */
    fun request(page: PageEntity, paper: Int, items: List<BoxItem>): Request? {
        val pdf = page.pdfAsset?.takeUnless { page.isInfinite }?.let { Pdf(it, page.pdfPageIndex, page.width, page.height) }
        var boxes: ArrayList<Box>? = null
        for (item in items) {
            val image = item.image?.takeIf { it.opacity > VEIL }
            val text = item.text?.takeIf { it.background ushr 24 > VEIL * 255 }
            if (image == null && text == null || item.element.w <= 0f || item.element.h <= 0f || item.m.any { !it.isFinite() }) continue
            val box = Box(image, text?.background ?: 0, image?.cornerRadius ?: text?.cornerRadius ?: 0f, item.m.asList(), item.element.w, item.element.h)
            (boxes ?: ArrayList<Box>().also { boxes = it }) += box
        }
        if (pdf == null && boxes == null) return null
        return Request(page.docId, paper, pdf, boxes ?: emptyList())
    }

    /** The finished backdrop of [request] if it is remembered. */
    fun remembered(request: Request): Result? = done.get(request)

    /**
     * What can be said about [request] at once: from memory, and what follows from it with a
     * little geometry (a known image over another one, a note of another colour). Meant for the
     * main thread; no picture is looked at.
     */
    fun known(request: Request): Result {
        done.get(request)?.let { return it }
        var effort = 0
        return Search(request).apply {
            fill { piece ->
                val key = piece.key
                pieces.get(key) ?: key.boxes.indices.map { rememberedLook(key, it) }.takeIf { looks -> looks.all { it != null } }?.let { looks ->
                    val cost = looks.sumOf { it!!.size + 1024 }
                    if (effort + cost > MAX_EFFORT) null else compose(key, base, looks.map { it!! }).also { effort += cost; pieces.put(key, it) }
                }
            }
        }.result()
    }

    /**
     * Looks at everything [request] consists of, off the main thread: first at what touches the
     * page area [first]. Emits what is known from time to time and in the end.
     */
    fun look(request: Request, first: RectF? = null): Flow<Result> = flow {
        val remembered = done.get(request)
        if (remembered != null) {
            emit(remembered)
            return@flow
        }
        var search = Search(request)
        if (!search.baseKnown) {
            val pdf = request.pdf!!
            search = Search(request, lookAt(pdfKey(request)) { pdfLook(request.docId, pdf) }, looked = true)
        }
        search.fill { pieces.get(it.key) }
        // what is visible, told at once; then the rest, told from time to time
        var near = first
        var pause = PROGRESS_MS
        var last = 0L
        while (true) {
            val open = search.open(near)
            if (open.isEmpty() && near == null) break
            if (open.isEmpty() || (near == null && last != 0L && System.nanoTime() - last > pause * 1_000_000)) {
                if (search.open(null).isNotEmpty()) emit(search.result())
                if (last != 0L) pause += pause / 2
                last = System.nanoTime()
                near = null
            }
            coroutineScope {
                open.take(WORKERS).map { async { it to find(it.key, search.base) } }.awaitAll()
            }.forEach { (piece, what) -> search.found(piece, what) }
        }
        emit(search.result())
    }.flowOn(Dispatchers.Default)

    /** The whole backdrop of [request]. */
    suspend fun of(request: Request): Result = look(request).last()

    /** What the ink of [page] is seen on with these box elements (thumbnails and exports). */
    suspend fun ground(page: PageEntity, paper: Int, items: List<BoxItem>, adapts: Boolean): InkGround =
        InkGround(paper, request(page, paper, items)?.let { of(it).backdrop }, adapts)

    // ------------------------------------------------------------------ the page

    /** The pieces of a request and what is known about them. */
    private inner class Search(val request: Request, base: Look? = null, looked: Boolean = false) {
        /** The look of the PDF page; null when it is seen like its paper. */
        val base: Look? = (base ?: request.pdf?.let { looks.get(pdfKey(request)) })?.takeUnless { it.isPlain(request.paper) }
        val baseKnown = looked || request.pdf == null || looks.get(pdfKey(request)) != null
        private val pageMissing: Set<String> = if (looked && base == null) setOf(request.pdf!!.asset) else emptySet()
        private val all: List<Piece> = split(request, this.base != null)
        private val found = arrayOfNulls<Found>(all.size)

        /** A PDF page of its own ground without the boxes on it: known before they are. */
        private val page: GroundPart? by lazy(LazyThreadSafetyMode.NONE) {
            this.base?.let { compose(all[0].key.copy(boxes = emptyList()), it, emptyList()).part }
        }

        inline fun fill(find: (Piece) -> Found?) {
            if (baseKnown) for (i in all.indices) if (found[i] == null) found[i] = find(all[i])
        }

        fun found(piece: Piece, what: Found) { found[all.indexOf(piece)] = what }

        /** The pieces nothing is known about, in the page area [near]. */
        fun open(near: RectF?): List<Piece> = all.filterIndexed { i, piece -> found[i] == null && (near == null || RectF.intersects(piece.area, near)) }

        fun result(): Result {
            val placed = all.indices.mapNotNullTo(ArrayList()) { i ->
                found[i]?.let { what -> what.part?.let { Backdrop.Placed(it, all[i].dx, all[i].dy, all[i].boxes, what.missing.isEmpty()) } }
            }
            var unknown = open(null).map { it.area }
            if (base != null && unknown.isNotEmpty()) {
                // the one piece is the page: what is unknown are the boxes on it
                unknown = split(request, false).map { it.area }
                page?.let { placed += Backdrop.Placed(it, 0f, 0f) }
            }
            val missing = found.flatMapTo(HashSet(pageMissing)) { it?.missing ?: emptySet() }
            val backdrop = if (placed.isEmpty()) null else Backdrop(request.paper, placed, request.pdf?.area)
            return Result(backdrop, unknown, missing, baseKnown && unknown.isEmpty()).also { if (it.complete) done.put(request, it) }
        }
    }

    /** The groups of boxes that touch, or a single one with everything on the [whole] page. */
    private fun split(request: Request, whole: Boolean): List<Piece> {
        val boxes = request.boxes
        val pdf = request.pdf
        if (whole) return listOf(Piece(PieceKey(request.docId, request.paper, pdf, boxes), 0f, 0f, pdf!!.area, boxes))
        class Group(val area: RectF, val members: ArrayList<Int>)
        val groups = ArrayList<Group>()
        boxes.forEachIndexed { index, box ->
            val group = Group(box.area.apply { inset(-MARGIN, -MARGIN) }, arrayListOf(index))
            // a new box can connect groups that were apart, and the larger area touch further ones
            while (true) {
                val other = groups.firstOrNull { RectF.intersects(it.area, group.area) } ?: break
                groups.remove(other)
                group.area.union(other.area)
                group.members += other.members
            }
            groups += group
        }
        return groups.map { group ->
            val members = group.members.sorted().map { boxes[it] }
            val area = RectF(group.area).apply { inset(MARGIN, MARGIN) }
            // One can see the PDF page through an image: there its place matters.
            if (pdf != null) return@map Piece(PieceKey(request.docId, request.paper, pdf, members), 0f, 0f, area, members)
            val (dx, dy) = members[0].m[4] to members[0].m[5]
            Piece(PieceKey(request.docId, request.paper, null, members.map { moved(it, dx, dy) }), dx, dy, area, members)
        }
    }

    /** [box] relative to ([dx], [dy]), rounded: boxes that were moved together are still the same then. */
    private fun moved(box: Box, dx: Float, dy: Float): Box {
        fun round(v: Float) = (v * GRID).roundToInt() / GRID
        return box.copy(m = listOf(box.m[0], box.m[1], box.m[2], box.m[3], round(box.m[4] - dx), round(box.m[5] - dy)))
    }

    // ------------------------------------------------------------------ pieces

    private suspend fun find(key: PieceKey, base: Look?): Found {
        pieces.get(key)?.let { return it }
        val missing = HashSet<String>()
        val looks = key.boxes.indices.chunked(WORKERS).flatMap { some ->
            coroutineScope { some.map { i -> async { look(key, i) } }.awaitAll() }
        }.mapIndexed { i, look -> look ?: PLAIN.also { missing += key.boxes[i].image?.asset ?: "" } }
        currentCoroutineContext().ensureActive()
        val part = safely { compose(key, base, looks).part }
        return Found(part, missing).also { if (missing.isEmpty()) pieces.put(key, it) }
    }

    /** A connected part of the flipped area of one level. */
    private class Shape(val path: Path) {
        val bounds = RectF().also { @Suppress("DEPRECATION") path.computeBounds(it, true) }

        fun touches(area: RectF) = bounds.left <= area.right && bounds.right >= area.left && bounds.top <= area.bottom && bounds.bottom >= area.top
    }

    /** From the bottom up: every box replaces what the ground under it was. */
    private fun compose(key: PieceKey, base: Look?, looks: List<Look>): Found {
        val outlines = key.boxes.map { if (it.isSmall) null else it.outline() }
        val levels = List(LEVELS) { level ->
            val shapes = ArrayList<Shape>()
            when (val flipped = base?.flipped(level, key.paper)) {
                null, NONE -> Unit
                ALL -> shapes += Shape(Path().apply { addRect(key.pdf!!.area, Path.Direction.CW) })
                else -> shapes += Shape(Path(flipped))
            }
            for ((i, box) in key.boxes.withIndex()) {
                val outline = outlines[i] ?: continue
                val area = box.area
                val flipped = looks[i].flipped(level, key.paper)
                val under = shapes.filter { it.touches(area) }
                shapes.removeAll(under.toSet())
                val shape = when {
                    flipped === ALL -> Path(outline)
                    flipped === NONE -> null
                    else -> Path(flipped).apply {
                        transform(box.matrix)
                        if (box.radius > 0f) op(outline, Path.Op.INTERSECT)
                    }
                }
                for (below in under) {
                    if (flipped !== ALL) below.path.op(outline, Path.Op.DIFFERENCE)
                    if (below.path.isEmpty) continue
                    // in one piece with its neighbours: there is no border between two flipped boxes
                    if (shape == null || !shape.op(below.path, Path.Op.UNION)) shapes += Shape(below.path)
                }
                if (shape != null) shapes += Shape(shape)
            }
            Polygons().also { out -> shapes.forEach { Polygons.of(it.path, FLATTEN, out) } }
        }
        return Found(if (levels.all { it.isEmpty }) null else GroundPart(levels), emptySet())
    }

    // ------------------------------------------------------------------ looks

    /** The key of the look of box [i] of a piece, by itself or with what is [beneath] it. */
    private fun lookKey(key: PieceKey, i: Int, beneath: PieceKey?): LookKey {
        val box = key.boxes[i]
        fun round(v: Float) = (v * GRID).roundToInt()
        return LookKey(key.docId, box.image?.let { if (it.cornerRadius == 0f) it else it.copy(cornerRadius = 0f) }, box.fill, box.w, box.h, round(box.scaleX), round(box.scaleY), beneath)
    }

    private fun pdfKey(request: Request): LookKey = LookKey(request.docId, null, 0, 0f, 0f, 0, 0, PieceKey(request.docId, PaperColors.WHITE, request.pdf, emptyList()))

    /** Box [i] of a piece with what one can see through it, or null when that is nothing but paper. */
    private fun beneath(key: PieceKey, i: Int): PieceKey? {
        val area = key.boxes[i].area
        val below = key.boxes.subList(0, i).filter { RectF.intersects(it.area, area) }
        if (below.isEmpty() && key.pdf == null) return null
        if (key.pdf != null) return key.copy(boxes = below + key.boxes[i])
        val (dx, dy) = key.boxes[i].m[4] to key.boxes[i].m[5]
        return key.copy(boxes = (below + key.boxes[i]).map { moved(it, dx, dy) })
    }

    /** The look of box [i] of a piece when it takes no picture, or null. */
    private fun plainLook(key: PieceKey, i: Int): Look? {
        val box = key.boxes[i]
        if (box.isSmall) return PLAIN
        if (box.image != null) return null
        if (box.fill ushr 24 == 0xFF) return uniform(box.fill)
        return if (beneath(key, i) == null) uniform(InkContrast.under(box.fill, key.paper)) else null
    }

    private fun rememberedLook(key: PieceKey, i: Int): Look? {
        plainLook(key, i)?.let { return it }
        val alone = if (key.boxes[i].image == null) SEE_THROUGH else looks.get(lookKey(key, i, null)) ?: return null
        return if (alone !== SEE_THROUGH) alone else looks.get(lookKey(key, i, beneath(key, i) ?: onPaper(key)))
    }

    private suspend fun look(key: PieceKey, i: Int): Look? {
        plainLook(key, i)?.let { return it }
        val box = key.boxes[i]
        val alone = if (box.image == null) SEE_THROUGH else lookAt(lookKey(key, i, null)) { boxLook(key.docId, box, null) } ?: return null
        if (alone !== SEE_THROUGH) return alone
        val beneath = beneath(key, i) ?: onPaper(key)
        return lookAt(lookKey(key, i, beneath)) { boxLook(key.docId, box, if (beneath.boxes.isEmpty()) beneath else beneath.copy(boxes = beneath.boxes.dropLast(1)), beneath.boxes.lastOrNull() ?: box) }
    }

    private fun onPaper(key: PieceKey) = PieceKey(key.docId, key.paper, null, emptyList())

    private suspend fun lookAt(key: LookKey, look: suspend () -> Look?): Look? = looks.get(key) ?: workers.withPermit {
        beforeLook?.invoke(key.image?.asset)
        currentCoroutineContext().ensureActive()
        // somebody else may have looked at it meanwhile
        looks.get(key) ?: safely { look() }?.also { looks.put(key, it) }
    }

    /** A page whose ground cannot be found out is simply seen like its paper: never a reason to fail. */
    private inline fun <T : Any> safely(block: () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    } catch (e: LinkageError) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** A small picture of [width] x [height] pt that starts at its own origin. */
    private class Frame(val width: Float, val height: Float) {
        val cell = max(CELL, max(width, height) / MAX_CELLS)
        val columns = ceil(width / cell).toInt().coerceAtLeast(1)
        val rows = ceil(height / cell).toInt().coerceAtLeast(1)
        val pxPerPt = OVERSAMPLE / cell
        fun bitmap(): Bitmap = Bitmap.createBitmap(columns * OVERSAMPLE, rows * OVERSAMPLE, Bitmap.Config.ARGB_8888)
    }

    /**
     * Looks at [box]: by itself ([SEE_THROUGH] when that is not enough), or on what is [beneath]
     * it, to which [placed] is its position. Null when its picture is missing.
     */
    private suspend fun boxLook(docId: String, box: Box, beneath: PieceKey?, placed: Box = box): Look? {
        val (sx, sy) = box.scaleX to box.scaleY
        val frame = Frame(box.w * sx, box.h * sy)
        val painter = BoxPainter(images)
        val picture = frame.bitmap()
        val canvas = Canvas(picture)
        canvas.scale(frame.pxPerPt * sx, frame.pxPerPt * sy)
        val flat = if (box.radius == 0f) box else box.copy(radius = 0f, image = box.image?.copy(cornerRadius = 0f))
        if (!painter.drawGround(canvas, docId, flat, frame.pxPerPt * max(sx, sy))) return null
        if (beneath == null) {
            val pixels = pixels(picture)
            picture.recycle()
            if (!isOpaque(frame, pixels)) return SEE_THROUGH
            return look(frame, pixels, Color.BLACK, PaperColors.WHITE, 1f / sx, 1f / sy)
        }
        val inverse = Matrix()
        val seen = frame.bitmap()
        val under = Canvas(seen)
        under.drawColor(beneath.paper)
        if ((beneath.pdf != null || beneath.boxes.isNotEmpty()) && placed.matrix.invert(inverse)) {
            under.save()
            under.scale(frame.pxPerPt * sx, frame.pxPerPt * sy)
            under.concat(inverse)
            beneath.pdf?.let { pdf ->
                val area = placed.area
                if (area.intersect(pdf.area)) {
                    val part = Bitmap.createBitmap(ceil(area.width() * frame.pxPerPt).toInt().coerceIn(1, MAX_PIXELS), ceil(area.height() * frame.pxPerPt).toInt().coerceIn(1, MAX_PIXELS), Bitmap.Config.ARGB_8888)
                    if (renderPdf(docId, pdf, area, part)) under.drawBitmap(part, null, area, null)
                    part.recycle()
                }
            }
            for (below in beneath.boxes) {
                under.save()
                under.concat(below.matrix)
                painter.drawGround(under, docId, below, frame.pxPerPt * max(below.scaleX, below.scaleY))
                under.restore()
            }
            under.restore()
        }
        under.drawBitmap(picture, 0f, 0f, null)
        val pixels = pixels(seen)
        picture.recycle()
        seen.recycle()
        return look(frame, pixels, beneath.paper, beneath.paper, 1f / sx, 1f / sy)
    }

    /** Null when the page cannot be drawn: it is white paper then, and what lies on it still counts. */
    private suspend fun pdfLook(docId: String, pdf: Pdf): Look? {
        val frame = Frame(pdf.width, pdf.height)
        val picture = Bitmap.createBitmap(frame.columns * OVERSAMPLE, frame.rows * OVERSAMPLE, Bitmap.Config.ARGB_8888)
        val region = RectF(0f, 0f, picture.width / frame.pxPerPt, picture.height / frame.pxPerPt)
        if (!renderPdf(docId, pdf, region, picture)) return null
        val seen = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        Canvas(seen).apply { drawColor(Color.WHITE, PorterDuff.Mode.SRC); drawBitmap(picture, 0f, 0f, null) }
        val pixels = pixels(seen)
        picture.recycle()
        seen.recycle()
        return look(frame, pixels, PaperColors.WHITE, PaperColors.WHITE, 1f, 1f)
    }

    private suspend fun renderPdf(docId: String, pdf: Pdf, region: RectF, dst: Bitmap): Boolean =
        safely { app.pdfSource.render(docId, pdf.asset, pdf.page, region, dst) } ?: false

    /** Whether nothing that counts can be seen through the picture: round corners and smoothed edges are too small to be a ground of their own. */
    private fun isOpaque(frame: Frame, pixels: IntArray): Boolean {
        val stride = frame.columns * OVERSAMPLE
        val right = (frame.width * frame.pxPerPt).toInt() - 1
        val bottom = (frame.height * frame.pxPerPt).toInt() - 1
        val limit = min(MIN_AREA * frame.pxPerPt * frame.pxPerPt, right * bottom * 0.02f)
        var open = 0
        for (y in 1 until bottom) {
            for (x in 1 until right) if (pixels[y * stride + x] ushr 24 < OPAQUE) open++
            if (open > limit) return false
        }
        return true
    }

    /** The light and dark ground of a picture, seen from a dark and from a light paper; the result is scaled to the coordinates of its box. */
    private fun look(frame: Frame, pixels: IntArray, dark: Int, light: Int, scaleX: Float, scaleY: Float): Look {
        val stride = frame.columns * OVERSAMPLE
        val right = min(stride, (frame.width * frame.pxPerPt + 0.5f).toInt())
        val bottom = min(frame.rows * OVERSAMPLE, (frame.height * frame.pxPerPt + 0.5f).toInt())
        val layers = IntArray(pixels.size)
        for (y in 0 until bottom) layers.fill(LAYER, y * stride, y * stride + right)
        val outline = Path().apply { addRect(0f, 0f, frame.width * scaleX, frame.height * scaleY, Path.Direction.CW) }
        var points = 0
        fun side(paper: Int): List<Path> {
            val field = NativeEngine.backdropField(pixels, layers, 1, frame.columns, frame.rows, OVERSAMPLE, 0f, 0f, frame.cell, paper)
            points += field.size
            val read = ByteBuffer.wrap(field).order(ByteOrder.LITTLE_ENDIAN)
            return List(LEVELS) {
                when (read.int) {
                    NativeEngine.AREA_ALL -> ALL
                    NativeEngine.AREA_OUTLINED -> readPolygons(read, scaleX, scaleY).apply { op(outline, Path.Op.INTERSECT) }
                    else -> NONE
                }
            }
        }
        val onDark = side(dark)
        return Look(onDark, if (light == dark) onDark else side(light)).also { it.size += points }
    }

    private fun pixels(bitmap: Bitmap): IntArray =
        IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }

    private fun readPolygons(read: ByteBuffer, scaleX: Float, scaleY: Float): Path {
        val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
        repeat(read.int) {
            repeat(read.int) { i ->
                val x = read.float * scaleX
                val y = read.float * scaleY
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
        }
        return path
    }

    companion object {
        private const val LEVELS = NativeEngine.LEVELS

        /** Edge of a cell in pt, and the most cells along one side of a picture. */
        private const val CELL = 2f
        private const val MAX_CELLS = 512f

        /** Pixels per cell and direction. */
        private const val OVERSAMPLE = 2
        private const val MAX_PIXELS = 1024
        private const val LAYER = Color.BLACK

        /** An alpha that counts as opaque. */
        private const val OPAQUE = 250

        /** Up to this opacity one sees the ground through an image or fill rather than the image or fill. */
        private const val VEIL = 0.3f

        /** The smallest box that is a ground of its own: 1 cm2 (like the islands of the engine), 3 mm wide. */
        private const val MIN_AREA = 803.5f
        private const val MIN_EDGE = 8f

        /** Boxes closer than this belong to one piece, in pt. */
        private const val MARGIN = 4f

        /** Places within a piece are rounded to this fraction of a pt. */
        private const val GRID = 256f

        /** Deviation of flattened curves (round corners) in pt. */
        private const val FLATTEN = 0.03f
        private const val REMEMBERED_BYTES = 6 * 1024 * 1024
        private const val IMAGE_BYTES = 6 * 1024 * 1024
        private const val WORKERS = 2

        /** How much [known] may put together itself (sum of the sizes of looks): a few milliseconds. */
        private const val MAX_EFFORT = 64 * 1024

        /** Time between two emissions of [look] once everything visible is known. */
        private const val PROGRESS_MS = 250L

        private val NONE = Path()
        private val ALL = Path()
        private val PLAIN = Look(List(LEVELS) { NONE }, List(LEVELS) { NONE })

        /** Not a look: one sees through this image, so what is beneath it belongs to its look. */
        private val SEE_THROUGH = Look(List(LEVELS) { NONE }, List(LEVELS) { NONE })

        /** Ground of one colour. */
        private fun uniform(argb: Int) = Look(
            List(LEVELS) { if (InkContrast.isBelow(argb, it)) NONE else ALL },
            List(LEVELS) { if (InkContrast.isBelow(argb, it)) ALL else NONE },
        )

        /**
         * The page areas in which [old] and [new] differ: ink there may have another colour now.
         * Whatever flipped ground there is inside of boxes that came, went or changed places.
         */
        fun changes(old: Backdrop?, new: Backdrop?): List<RectF> {
            if (old === new) return emptyList()
            if (old == null) return new!!.regions
            if (new == null) return old.regions
            val gone = old.parts.filter { a -> new.parts.none { it.isLike(a) } }
            val came = new.parts.filter { b -> old.parts.none { it.isLike(b) } }
            val regions = (gone + came).flatMap { it.regions }
            if (regions.isEmpty()) return emptyList()
            val boxes = if (gone.all { it.settled }) differences(gone.flatMap { it.boxes }, came.flatMap { it.boxes }) else null
            // the same boxes, seen differently: a picture arrived, or there is another PDF page
            if (boxes == null || old.paper != new.paper) return capped(GroundPart.outermost(regions))
            return capped(GroundPart.outermost(boxes.flatMap { box -> regions.mapNotNull { r -> RectF(r).takeIf { it.intersect(box) && !it.isEmpty } } }))
        }

        /** Where the boxes that are only in one of the lists lie, and where two overlap that are in another order; null when there is no difference. */
        private fun differences(old: List<Box>, new: List<Box>): List<RectF>? {
            val left = new.withIndex().groupByTo(HashMap(), { it.value }, { it.index })
            val out = ArrayList<RectF>()
            val common = ArrayList<IndexedValue<RectF>>()
            for (box in old) {
                val index = left[box]?.removeFirstOrNull()
                if (index == null) out += box.area else common += IndexedValue(index, box.area)
            }
            left.values.forEach { rest -> rest.forEach { out += new[it].area } }
            for (i in common.indices) for (j in 0 until i) {
                if (common[j].index > common[i].index) RectF(common[i].value).let { if (it.intersect(common[j].value)) out += it }
            }
            return out.ifEmpty { null }
        }

        /** [parts], or one region around all of them when there are many. */
        private fun capped(parts: List<RectF>): List<RectF> =
            if (parts.size <= MAX_REGIONS) parts else listOf(RectF(parts[0]).apply { parts.forEach { union(it) } })

        private const val MAX_REGIONS = 48
    }
}
