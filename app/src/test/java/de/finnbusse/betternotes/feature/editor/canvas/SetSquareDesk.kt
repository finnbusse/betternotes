package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * An A4 page with a real engine page behind it, as a canvas of [width] x [height] px shows it, and
 * a set square on it: what the editor's canvas does with its guests and helpers, without an editor.
 * [scale] is px per pt, and the page begins at ([left], [top]) px.
 */
internal class SetSquareDesk(
    folder: File,
    override val density: Float,
    override val width: Int,
    override val height: Int,
    var left: Float,
    var top: Float,
    var scale: Float,
    val paper: Int = PaperColors.WHITE,
    template: PaperTemplate = PaperTemplate.GRID,
    spacing: Float = 14.17f,
    board: Boolean = false,
) : SetSquareCanvas, AutoCloseable {
    val page = NativeEngine.pageOpen(File(folder, "page${count++}.bnp").path)
    val ps = PageSlot(
        PageEntity("p", "d", 0, if (board) 0f else 595f, if (board) 0f else 842f, template, paper, spacing, createdAt = 0, modifiedAt = 0), 1,
    ).apply { engine = EnginePage(page, "d", "p") }

    init {
        // the numerals of the glass are the app's own font
        TextFonts.install(ApplicationProvider.getApplicationContext())
    }

    var pagesDrawn = 0
    var overlaysDrawn = 0
    var inksDrawn = 0
    val felt = ArrayList<Tick>()
    var penNear = false
    private var frameAsked = false
    var there = true

    val pill = MeasurePillState()
    val guests = PageGuests({ false }) { overlaysDrawn++ }
    override val scope = CoroutineScope(Dispatchers.Unconfined)
    override var worker: CoroutineDispatcher = Dispatchers.Unconfined
    val squares = SetSquares(this, guests, pill)
    val assists = StrokeAssists(squares.assist)
    val square: SetSquare get() = checkNotNull(squares.square)

    override fun page(): PageSlot = ps
    override fun isThere(ps: PageSlot): Boolean = there
    override fun sight(ps: PageSlot, into: PageSight) {
        into.set(left, top, scale, width.toFloat(), height.toFloat(), ps.clipW, ps.clipH)
    }

    override suspend fun ink(ps: PageSlot): InkMap =
        InkMap.of(width, height, density).also { runBlocking { it.addPage(page, -left / scale, -top / scale, scale) } }

    override fun redraw(pages: Boolean) {
        overlaysDrawn++
        if (pages) pagesDrawn++
    }

    override fun redrawInk() {
        inksDrawn++
    }

    override fun requestFrame() {
        frameAsked = true
    }

    override fun feel(tick: Tick) {
        felt += tick
    }

    override val isPenNear: Boolean get() = penNear

    // ---- frames

    override var now = 0L

    /** The time goes on, by one frame if somebody asked for it. */
    fun frame(dt: Float = 1f / 120f): Boolean {
        now += (dt * 1000).toLong()
        if (!frameAsked) return false
        frameAsked = guests.step(dt)
        return true
    }

    /** Frames until nobody asks for one any more; how many there were. */
    fun settle(): Int {
        var n = 0
        while (frame()) check(++n < 1000) { "it never comes to rest" }
        return n
    }

    // ---- where things are

    /** px of a line of the grid. */
    fun gridX(n: Int): Float = left + (595f % 14.17f / 2 + n * 14.17f) * scale
    fun gridY(n: Int): Float = top + (842f % 14.17f / 2 + n * 14.17f) * scale

    /** px of a point ([x], [y]) in mm on the glass when its zero mark is at ([zx], [zy]) px and it is turned by [turn] degrees; y towards the tip. */
    fun on(zx: Float, zy: Float, turn: Float, x: Float, y: Float): Pair<Float, Float> {
        val a = Math.toRadians(turn.toDouble())
        val s = SetSquareShape.PT_PER_MM * scale
        return Pair(zx + ((x * cos(a) + y * sin(a)) * s).toFloat(), zy + ((x * sin(a) - y * cos(a)) * s).toFloat())
    }

    /** Lays the set square down with its zero mark at ([zx], [zy]) px, at rest. */
    fun lay(zx: Float, zy: Float) {
        // onto the place it finds, and then moved by one finger, exactly
        squares.set(true, emptyList())
        settle()
        val pose = square.pose
        val x = left + pose[0] * scale
        val y = top + pose[1] * scale
        val (fx, fy) = on(x, y, 0f, 0f, 20f)
        check(guests.claim(fx, fy, PointerKind.FINGER))
        guests.move(fx + zx - x, fy + zy - y)
        guests.end(fx + zx - x, fy + zy - y, 0f, 0f, tap = false, cancelled = false)
        settle()
        felt.clear()
    }

    /** Two fingers on ([x0], [y0]) and ([x1], [y1]) mm of the glass turn it about its zero mark by [by] degrees in [moves] moves; they stay on it. */
    fun turn(by: Float, x0: Float, y0: Float, x1: Float, y1: Float, moves: Int = 60) {
        val pose = square.pose
        val zx = left + pose[0] * scale
        val zy = top + pose[1] * scale
        val from = pose[2]
        val a = on(zx, zy, from, x0, y0)
        val b = on(zx, zy, from, x1, y1)
        check(guests.claim(a.first, a.second, PointerKind.FINGER))
        check(guests.pairBegin(a.first, a.second, b.first, b.second))
        for (i in 1..moves) {
            val turn = from + by * i / moves
            val p = on(zx, zy, turn, x0, y0)
            val q = on(zx, zy, turn, x1, y1)
            guests.pairMove(p.first, p.second, q.first, q.second)
            frame()
        }
    }

    /** Lifts the finger that came second at ([x1], [y1]) px, then the other one, without moving. */
    fun letGo(x: Float, y: Float) {
        guests.pairEnd(x, y)
        guests.end(x, y, 0f, 0f, tap = false, cancelled = false)
    }

    // ---- strokes

    private var time = 1_700_000_000_000L

    /** Draws from ([x0], [y0]) to ([x1], [y1]) px like the canvas does; [during] is called while the pen is still down, with its ink on the page. Returns the element. */
    fun stroke(
        x0: Float, y0: Float, x1: Float, y1: Float, tool: Tool = Tool.PEN, width: Float = 1.4f, argb: Int = 0xFF1F1F1F.toInt(), samples: Int = 60,
        wobble: Float = 0f, cancel: Boolean = false, replayed: Boolean = false, during: () -> Unit = {},
    ): Long {
        pill.still = true
        guests.onStrokeStarting(ps)
        time += 1000
        val brush = when (tool) {
            Tool.HIGHLIGHTER -> NativeEngine.BRUSH_HIGHLIGHTER
            Tool.SHAPE -> NativeEngine.BRUSH_SHAPE
            else -> NativeEngine.BRUSH_BALLPOINT
        }
        val stroke = NativeEngine.strokeBegin(page, brush, argb, width, 0f, 0, time)
        val pts = FloatArray(5 * 4)
        val way = hypot(x1 - x0, y1 - y0)
        fun sample(i: Int, o: Int) {
            val t = i.toFloat() / samples
            val off = if (i == 0) 0f else wobble * sin(i * 1.7f)
            pts[o] = (x0 + (x1 - x0) * t - (y1 - y0) / way * off - left) / scale
            pts[o + 1] = (y0 + (y1 - y0) * t + (x1 - x0) / way * off - top) / scale
            pts[o + 2] = 0.5f
            pts[o + 3] = 0f
            pts[o + 4] = i * 4f
        }
        sample(0, 0)
        assists.stroke.replayed = replayed
        assists.stroke.begin(ps, stroke, tool, PenStyle.BALLPOINT, PointerKind.STYLUS, WetStroke(ps, argb, tool == Tool.HIGHLIGHTER), width, 0L, glassMmPerPt(scale, density), pts, 1)
        assists.begin()
        NativeEngine.strokeFeed(stroke, pts, 1)
        assists.moved(pts, 1)
        var i = 1
        while (i <= samples) {
            val n = minOf(4, samples + 1 - i)
            for (k in 0 until n) sample(i + k, 5 * k)
            NativeEngine.strokeFeed(stroke, pts, n)
            assists.moved(pts, n)
            i += n
        }
        if (cancel) {
            during()
            assists.cancelled()
            NativeEngine.strokeCancel(stroke)
            pill.still = false
            return 0
        }
        val id = NativeEngine.strokeEnd(stroke, FloatArray(4))
        during()
        assists.ended(id)
        pill.still = false
        return id
    }

    /** The handwriting of `setsquare/[name].txt`, only the [parts], as ink of the engine. */
    fun write(name: String, vararg parts: String) {
        val text = checkNotNull(javaClass.getResource("/setsquare/$name.txt")).readText()
        for (row in text.lineSequence()) {
            val f = row.split(' ')
            if (f.size < 5 || f[0] !in parts) continue
            val points = f.drop(3).map { p -> p.split(',').map(String::toFloat) }
            val pts = FloatArray(5 * points.size)
            points.forEachIndexed { i, (x, y) ->
                pts[5 * i] = x
                pts[5 * i + 1] = y
                pts[5 * i + 2] = 0.5f
                pts[5 * i + 4] = i * 8f
            }
            time += 1000
            val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF000000.toInt() or f[1].toInt(16), f[2].toFloat(), 0f, 0, time)
            NativeEngine.strokeAdd(s, pts, points.size, null, 0)
            NativeEngine.strokeEnd(s, FloatArray(4))
        }
    }

    // ---- pictures

    private val paint = Paint()

    /** The page with its paper, what lies under the ink, and its ink; around it [backdrop]. */
    fun drawPages(canvas: Canvas, backdrop: Int) {
        canvas.drawColor(backdrop)
        canvas.save()
        val e = ps.entity
        if (!ps.infinite) canvas.clipRect(left, top, left + e.width * scale, top + e.height * scale)
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(scale, scale)
        PaperPainter().draw(
            canvas, e.template, e.spacing, e.paperColor, ps.clipW, ps.clipH,
            -left / scale, -top / scale, (width - left) / scale, (height - top) / scale, scale, density = density,
        )
        canvas.restore()
        guests.drawUnderInk(canvas, ps)
        val bytes = ByteBuffer.allocateDirect(4 * width * height)
        for (layer in listOf(NativeEngine.LAYER_HIGHLIGHT, NativeEngine.LAYER_INK)) {
            // the canvas may only write down what to draw: each layer keeps its own picture
            val ink = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            NativeEngine.renderTile(page, layer, -left / scale, -top / scale, scale, width, height, bytes, InkContrast.renderFlags(InkContrast.paperOf(e)))
            if (isTurnedRound) for (i in 0 until 4 * width * height step 4) {
                val red = bytes.get(i)
                bytes.put(i, bytes.get(i + 2))
                bytes.put(i + 2, red)
            }
            bytes.rewind()
            ink.copyPixelsFromBuffer(bytes)
            canvas.drawBitmap(ink, 0f, 0f, paint)
            bytes.rewind()
        }
        canvas.restore()
    }

    fun draw(canvas: Canvas, backdrop: Int = Color.LTGRAY) {
        drawPages(canvas, backdrop)
        guests.draw(canvas)
        guests.drawWithInk(canvas)
    }

    override fun close() {
        NativeEngine.pageClose(page)
    }

    companion object {
        private var count = 0

        /** On the computer the bytes of a bitmap are blue, green, red, not the other way round as on a device. */
        private val isTurnedRound by lazy {
            val red = ByteBuffer.allocateDirect(4).put(-1).put(0).put(0).put(-1)
            red.rewind()
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(red) }.getPixel(0, 0) != Color.RED
        }

        /** The chrome of a tablet of 1280 x 800 dp, in px. */
        fun chrome(density: Float) = listOf(
            Rect(16f, 16f, 228f, 72f), Rect(1032f, 16f, 1264f, 72f),
            Rect(268f, 729f, 1010f, 784f), Rect(1196f, 740f, 1264f, 784f),
        ).map { Rect(it.left * density, it.top * density, it.right * density, it.bottom * density) }

        /** The pills and the toolbar of a phone that lies, 915 x 412 dp, in px. */
        fun chromeLying(density: Float) = listOf(Rect(16f, 40f, 659f, 96f), Rect(667f, 40f, 899f, 96f), Rect(85f, 104f, 828f, 160f))
            .map { Rect(it.left * density, it.top * density, it.right * density, it.bottom * density) }

        /** A page as wide as a phone that lies, 915 x 412 dp, somewhat scrolled. */
        fun lying(folder: File, density: Float = 2f, paper: Int = PaperColors.WHITE): SetSquareDesk =
            SetSquareDesk(folder, density, (915 * density).toInt(), (412 * density).toInt(), 12 * density, -120 * density, 891f / 595f * density, paper, PaperTemplate.RULED, 22.68f)

        /** The page as wide as a tablet of 1280 dp times [zoom], below the pills at the top. */
        fun tablet(folder: File, zoom: Float, paper: Int = PaperColors.WHITE, density: Float = 2f, template: PaperTemplate = PaperTemplate.GRID): SetSquareDesk {
            val s = 1256f / 595f * zoom
            return SetSquareDesk(
                folder, density, (1280 * density).toInt(), (800 * density).toInt(),
                (640 - 595 * s / 2) * density, 92 * density, s * density, paper, template,
            )
        }
    }
}

/** The points of the stroke [id] as the engine keeps them: x, y of each. */
internal fun strokePoints(page: Long, id: Long): List<Pair<Float, Float>> {
    val b = ByteBuffer.wrap(NativeEngine.handwritingLines(page, false)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    repeat(b.getInt()) {
        repeat(4) { b.getFloat() }
        repeat(b.getInt()) {
            val stroke = b.getLong()
            val points = List(b.getInt()) { Pair(b.getFloat(), b.getFloat()).also { b.getInt() } }
            if (stroke == id) return points
        }
    }
    return emptyList()
}
