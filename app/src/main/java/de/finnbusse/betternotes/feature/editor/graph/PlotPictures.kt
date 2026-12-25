package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Path
import android.graphics.RectF
import android.util.Log
import de.finnbusse.betternotes.core.engine.NativeEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max

// From the description of a graph to paths. The engine is asked on one background thread, because
// nobody knows beforehand how long a term takes; the paths go back to the main thread, which only
// draws them (PlotPainter).

/** Which curve a name belongs to: that of [function] with this [generation] (see [TermGlide.generation]). */
internal data class NameOf(val function: GraphLine.Function, val generation: Int)

/**
 * One stroke of the axes, or of the name of a graph, as an outline, with its corners
 * `x0, y0, x1, y1 …` to tell it from others.
 *
 * @property name null for the axes and their numbers
 */
internal class AxisStroke(val argb: Int, val name: NameOf?, val path: Path, private val corners: FloatArray) {
    /** Where it lies on the page. */
    val area: RectF by lazy(LazyThreadSafetyMode.NONE) { RectF().also { path.computeBounds(it, true) } }

    /** True when [other], moved by ([dx], [dy]), looks like this one. */
    fun looksLike(other: AxisStroke, dx: Float, dy: Float): Boolean {
        val a = corners
        val b = other.corners
        if (argb != other.argb || name != other.name || a.size != b.size) return false
        for (i in a.indices) if (abs(a[i] - b[i] - (if (i and 1 == 0) dx else dy)) > SAME_PT) return false
        return true
    }

    private companion object {
        /** Nobody sees a fiftieth of a point, and rounding stays far below it. */
        const val SAME_PT = 0.02f
    }
}

/**
 * The axes with their numbers and the names of the graphs, in page pt. ([movedX], [movedY]) is how
 * far the graph had been moved when they were described: what was added since then is still to be
 * added to them.
 *
 * @property area the ends of the axes
 */
internal class AxesPicture(
    val strokes: List<AxisStroke>,
    val originX: Float,
    val originY: Float,
    val area: PlotArea,
    val movedX: Float,
    val movedY: Float,
)

/**
 * One curve in page pt, see [AxesPicture] for [movedX] and [movedY].
 *
 * @property generation see [TermGlide.generation]
 * @property point where a tangent touches, null for other curves and where there is no curve to touch
 */
internal class CurvePicture(
    val line: GraphLine,
    val generation: Int,
    val path: Path,
    val bounds: RectF,
    val point: PagePoint?,
    val movedX: Float,
    val movedY: Float,
)

/** A place on the page, in pt. */
internal class PagePoint(val x: Float, val y: Float)

/** What the engine made of one [PlotFrame]. [fades]: numbers that are others than before cross-fade. */
internal class PlotPicture(val axes: AxesPicture, val curves: List<CurvePicture>, val fades: Boolean)

/**
 * A curve of a [PlotFrame]: [curve] with [term] and [place] as they are now. Without a [term] it
 * stays as it was drawn last.
 */
internal class CurveFrame(val curve: PlotCurve, val generation: Int, val term: MixedTerm?, val place: String?, val x0: Double)

/** All that is to be drawn for one frame. Nothing in it changes any more. */
internal class PlotFrame(
    val sheet: PlotSheet,
    /** See [PlotSheet.axesText]. */
    val numbersOf: PlotArea?,
    /** The axes stay as they were drawn last, with all their numbers. */
    val keepsAxes: Boolean,
    val curves: List<CurveFrame>,
    /** The curves the [PlotSheet.names] belong to, in their order. */
    val names: List<NameOf>,
    val fades: Boolean,
    val movedX: Float,
    val movedY: Float,
)

/** What a [PlotDrawer] asks of the engine; called on its background thread. */
internal interface PlotOutlines {
    fun preview(spec: String): ByteArray
    fun tangent(term: String, x0: Double, out: DoubleArray): Boolean
    fun reach(term: String, from: Double, to: Double, out: DoubleArray): Boolean

    /** The engine of the app. */
    object Native : PlotOutlines {
        override fun preview(spec: String): ByteArray = NativeEngine.plotPreview(spec)
        override fun tangent(term: String, x0: Double, out: DoubleArray) = NativeEngine.plotTangent(term, x0, out)
        override fun reach(term: String, from: Double, to: Double, out: DoubleArray) = NativeEngine.plotReach(term, from, to, out)
    }
}

/**
 * Makes pictures of a graph, one after the other. When frames come faster than they can be drawn
 * only the newest is: a wild term makes the curve move in larger steps, but never late, and the
 * frames of the canvas never wait for it.
 *
 * @param background where the engine works; one [Runnable] at a time is given to it
 * @param main brings the pictures to the main thread, in their order
 * @param show takes them there
 */
internal class PlotDrawer(
    private val background: Executor,
    private val main: Executor,
    private val engine: PlotOutlines = PlotOutlines.Native,
    private val show: (PlotPicture) -> Unit,
) {
    private val lock = Any()
    private var waiting: PlotFrame? = null
    private var working = false

    @Volatile
    private var closed = false

    // Only touched by the one Runnable that works.
    private var axesText = ""
    private var names = emptyList<NameOf>()
    private var axes: AxesPicture? = null
    private var curveTexts = HashMap<GraphLine, String>()
    private var curves = HashMap<GraphLine, CurvePicture>()
    private val pair = DoubleArray(2)
    private val four = DoubleArray(4)

    /** [frame] is what is to be seen from now on. Main thread. */
    fun draw(frame: PlotFrame) {
        synchronized(lock) {
            waiting = frame
            if (working) return
            working = true
        }
        background.execute(::work)
    }

    /** Nothing comes any more, also not what is being drawn now. */
    fun close() {
        closed = true
        synchronized(lock) { waiting = null }
    }

    private fun work() {
        while (true) {
            val frame = synchronized(lock) {
                val next = waiting
                waiting = null
                if (next == null) working = false
                next
            } ?: return
            val picture = picture(frame)
            if (!closed) main.execute { if (!closed) show(picture) }
        }
    }

    private fun picture(frame: PlotFrame): PlotPicture {
        val before = axes
        val keeps = frame.keepsAxes && before != null
        val text = if (keeps) axesText else frame.sheet.axesText(frame.numbersOf)
        val seen = if (before != null && text == axesText && (keeps || frame.names == names)) {
            before
        } else {
            val s = frame.sheet
            // without axes, when they are ink already, and also when the engine refuses them, the graph has its place all the same
            AxesPicture(outlines(text)?.let { strokes(it, frame.names) } ?: before?.strokes.orEmpty(), s.originX, s.originY, s.area, frame.movedX, frame.movedY)
        }
        axes = seen
        axesText = text
        if (!keeps) names = frame.names
        val texts = HashMap<GraphLine, String>()
        val pictures = HashMap<GraphLine, CurvePicture>()
        val shown = ArrayList<CurvePicture>(frame.curves.size)
        for (c in frame.curves) {
            val line = c.curve.line
            val last = curves[line]
            val term = c.term?.text
            val next = if (term == null) last else frame.sheet.curveText(c.curve, term, c.place).let { spec ->
                texts[line] = spec
                if (last != null && last.generation == c.generation && curveTexts[line] == spec) last else curve(frame, c, term, spec) ?: last
            }
            if (next != null) {
                pictures[line] = next
                shown += next
            }
        }
        curves = pictures
        curveTexts = texts
        return PlotPicture(seen, shown, frame.fades)
    }

    private fun curve(frame: PlotFrame, c: CurveFrame, term: String, spec: String): CurvePicture? {
        val path = path(outlines(spec) ?: return null)
        val bounds = RectF().also { path.computeBounds(it, true) }
        return CurvePicture(c.curve.line, c.generation, path, bounds, if (c.place == null) null else point(frame.sheet, term, c.x0), frame.movedX, frame.movedY)
    }

    /** Where the graph of [term] is at [x0], also where it has no tangent there; null where it has no value. */
    private fun point(sheet: PlotSheet, term: String, x0: Double): PagePoint? {
        val y = when {
            engine.tangent(term, x0, pair) -> pair[0] * x0 + pair[1]
            engine.reach(term, x0, x0 + NEXT_TO * max(1.0, abs(x0)), four) -> four[0]
            else -> return null
        }
        return PagePoint(
            (sheet.originX + x0 / sheet.unitX.value * sheet.tickX).toFloat(),
            (sheet.originY - y / sheet.unitY.value * sheet.tickY).toFloat(),
        )
    }

    /** Null, and what is there stays, when the engine cannot draw it. */
    private fun outlines(spec: String): ByteArray? = try {
        engine.preview(spec)
    } catch (e: RuntimeException) {
        Log.w("PlotDrawer", "the engine does not draw this graph", e)
        null
    }

    private companion object {
        /** A place that is not told apart from another one. */
        const val NEXT_TO = 1e-9
    }
}

/** Calls [stroke] for each stroke in the layout of `NativeEngine.exportOutlines`, and [corner] for each corner of its contours. */
private inline fun readOutlines(bytes: ByteArray, stroke: (argb: Int) -> Unit, contour: () -> Unit, corner: (x: Float, y: Float, isFirst: Boolean) -> Unit, end: () -> Unit) {
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    repeat(buf.int) {
        stroke(buf.int)
        repeat(buf.int) {
            val n = buf.int
            for (i in 0 until n) corner(buf.float, buf.float, i == 0)
            if (n > 0) contour()
        }
        end()
    }
}

/** The strokes in [bytes], in their order; those of a [PlotSheet.axesText] with these [names]. */
internal fun strokes(bytes: ByteArray, names: List<NameOf> = emptyList()): List<AxisStroke> {
    val out = ArrayList<AxisStroke>()
    var corners = FloatArray(256)
    var n = 0
    var path = Path()
    var colour = 0
    readOutlines(
        bytes,
        stroke = {
            colour = it
            path = Path().apply { fillType = Path.FillType.WINDING }
            n = 0
        },
        contour = { path.close() },
        corner = { x, y, isFirst ->
            if (isFirst) path.moveTo(x, y) else path.lineTo(x, y)
            if (n + 2 > corners.size) corners = corners.copyOf(2 * corners.size)
            corners[n++] = x
            corners[n++] = y
        },
        end = { out += AxisStroke(colour or OPAQUE, names.getOrNull(PlotSheet.nameOf(colour)), path, corners.copyOf(n)) },
    )
    return out
}

private const val OPAQUE = 0xFF shl 24

/** All pieces of a curve as one path: they have one colour and do not lie on each other. */
private fun path(bytes: ByteArray): Path {
    val path = Path().apply { fillType = Path.FillType.WINDING }
    readOutlines(bytes, stroke = {}, contour = { path.close() }, corner = { x, y, isFirst -> if (isFirst) path.moveTo(x, y) else path.lineTo(x, y) }, end = {})
    return path
}
