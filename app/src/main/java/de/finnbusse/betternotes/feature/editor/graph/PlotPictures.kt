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

/** Which curve a name belongs to: that of [line] with this [generation] (see [TermGlide.generation]). */
internal data class NameOf(val line: GraphLine, val generation: Int)

/**
 * One stroke of the axes, or of the name of a graph, as an outline, with its corners
 * `x0, y0, x1, y1 …` to tell it from others.
 *
 * @property name null for the axes and their numbers
 */
internal class AxisStroke(val argb: Int, val name: NameOf?, val path: Path, private val corners: FloatArray) {
    /** Where it lies on the page. */
    val area: RectF by lazy(LazyThreadSafetyMode.NONE) { RectF().also { path.computeBounds(it, true) } }

    /** A digit or the name of an axis: arrows and ticks lie on one of the axes, writing on none. */
    fun isWriting(originX: Float, originY: Float): Boolean =
        !(originX in area.left..area.right && area.width() < 2 * area.height() + TICK_PT) && !(originY in area.top..area.bottom)

    /** True when [other], moved by ([dx], [dy]), looks like this one. */
    fun looksLike(other: AxisStroke, dx: Float, dy: Float): Boolean {
        val a = corners
        val b = other.corners
        if (argb != other.argb || name != other.name || a.size != b.size) return false
        for (i in a.indices) if (abs(a[i] - b[i] - (if (i and 1 == 0) dx else dy)) > SAME_PT) return false
        return true
    }

    private companion object {
        /** The ticks of the y axis are longer than high, a digit below its tail is not that long. */
        const val TICK_PT = 100f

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
 * @property whole the same with what has been rubbed out of its ink; null when nothing has
 */
internal class CurvePicture(
    val line: GraphLine,
    val generation: Int,
    val path: Path,
    val bounds: RectF,
    val point: PagePoint?,
    val movedX: Float,
    val movedY: Float,
    val whole: Path? = null,
)

/** A cross on the page, with its middle at ([x], [y]), see [AxesPicture] for [movedX] and [movedY]. */
internal class MarkPicture(val id: Any, val line: GraphLine, val argb: Int, val path: Path, val bounds: RectF, val movedX: Float, val movedY: Float) {
    val x: Float get() = bounds.centerX()
    val y: Float get() = bounds.centerY()
}

/**
 * The slider of [letter] in pieces, in pt from where its 0 mark lies or lay when a finger took its knob.
 *
 * @property slider its line there
 * @property name what is written above it, and the knob
 */
internal class LetterPicture(val letter: PlotLetter, val slider: SliderInk, val sliders: SliderPicture, val name: NamePicture) {
    val hasName: Boolean get() = "without ${letter.letter} name" !in letter.parts
    val hasKnob: Boolean get() = "without ${letter.letter} ring" !in letter.parts
}

/** A slider to be drawn: [letter], with its 0 mark [beside] pt beside where that was when a finger took its knob. */
internal data class LetterFrame(val letter: PlotLetter, val beside: Double = 0.0)

/** The places of a curve, and what was asked for. */
internal class FoundPlaces(val question: PlacesQuestion, val places: CurvePlaces)

/** A place on the page, in pt. */
internal class PagePoint(val x: Float, val y: Float)

/** What the engine made of one [PlotFrame]. [fades]: numbers that are others than before cross-fade. */
internal class PlotPicture(
    val axes: AxesPicture,
    val curves: List<CurvePicture>,
    val fades: Boolean,
    val marks: List<MarkPicture> = emptyList(),
    val letters: List<LetterPicture> = emptyList(),
    /** The crosses where they are for these curves. */
    val crosses: List<GraphCross> = emptyList(),
    /** What a finger can catch on them; for those that have been looked at. */
    val places: Map<GraphLine, FoundPlaces> = emptyMap(),
)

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
    val letters: List<LetterFrame> = emptyList(),
    /** Curves that change from frame to frame while the axes stay as they are: their names ride along at their ends. */
    val riding: List<GraphLine> = emptyList(),
    /** How many dots of the screen the x axis is long. */
    val steps: Int = 256,
    /** Nothing is on its way: what a finger can catch is worked out for it. */
    val isSettled: Boolean = false,
)

/** What a [PlotDrawer] asks of the engine; called on its background thread. */
internal interface PlotOutlines {
    fun preview(spec: String): ByteArray
    fun tangent(term: String, x0: Double, out: DoubleArray): Boolean
    fun reach(term: String, from: Double, to: Double, out: DoubleArray): Boolean
    fun places(question: PlacesQuestion): CurvePlaces = CurvePlaces.NONE

    /** The engine of the app. */
    object Native : PlotOutlines {
        override fun preview(spec: String): ByteArray = NativeEngine.plotPreview(spec)
        override fun tangent(term: String, x0: Double, out: DoubleArray) = NativeEngine.plotTangent(term, x0, out)
        override fun reach(term: String, from: Double, to: Double, out: DoubleArray) = NativeEngine.plotReach(term, from, to, out)
        override fun places(question: PlacesQuestion): CurvePlaces = with(question) {
            CurvePlaces.read(NativeEngine.plotPlaces(term, others.joinToString("\n"), from, to, steps, decimalsX, decimalsY, isPi))
        }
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
    private var places = HashMap<GraphLine, FoundPlaces>()
    private val letters = HashMap<Char, DrawnLetter>()
    private var marksText = ""
    private var marks = emptyList<MarkPicture>()

    /** Where each cross was drawn last, and where it sets out from while its curve bends. */
    private val crossWays = HashMap<Any, CrossWay>()

    private class CrossWay(var from: Double, var to: Double, var now: Double)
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
        val riding = if (keeps) frame.sheet.namesText(frame.riding) else null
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
        // the numbers stay, and the names of the curves that change go with their ends
        val ridden = if (riding == null) seen else AxesPicture(
            seen.strokes.filter { it.name == null || it.name.line !in frame.riding } + outlines(riding)?.let { strokes(it, frame.names) }.orEmpty(),
            seen.originX, seen.originY, seen.area, frame.movedX, frame.movedY,
        )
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
        val crosses = crosses(frame)
        return PlotPicture(ridden, shown, frame.fades, marks(frame, crosses), frame.letters.mapNotNull { letter(frame.sheet, it) }, crosses, places.toMap())
            .also { places.keys.retainAll { line -> frame.curves.any { it.curve.line === line } } }
    }

    /** What stands on the curve that [curve] will be, asked for once. */
    private fun placesOf(frame: PlotFrame, curve: PlotCurve): FoundPlaces? {
        val question = frame.sheet.placesOf(curve, frame.steps)
        if (question == null) places.remove(curve.line)
        val known = places[curve.line]
        return if (question == null || question == known?.question) known.takeIf { question != null } else FoundPlaces(question, engine.places(question)).also { places[curve.line] = it }
    }

    /** The crosses where they are now; looks for the places of all curves when a finger may come. */
    private fun crosses(frame: PlotFrame): List<GraphCross> {
        for (c in frame.curves) if (frame.isSettled || frame.sheet.marks.any { it.cross.line === c.curve.line }) placesOf(frame, c.curve)
        else if (frame.sheet.placesOf(c.curve, frame.steps) != places[c.curve.line]?.question) places.remove(c.curve.line)
        return frame.sheet.marks.map { mark ->
            val cross = mark.cross
            places[cross.line]?.let { found -> cross.on(found.places, found.question, frame.sheet.crossedBy(cross.line).indexOfFirst { it.line === cross.other }) } ?: cross
        }
    }

    private fun marks(frame: PlotFrame, crosses: List<GraphCross>): List<MarkPicture> {
        crossWays.keys.retainAll { id -> crosses.any { it.id === id } }
        val now = frame.sheet.marks.mapIndexedNotNull { i, mark ->
            val cross = crosses[i].takeIf { it.isThere } ?: return@mapIndexedNotNull null.also { crossWays.remove(crosses[i].id) }
            // a curve that is going keeps its crosses as they were drawn last
            val term = (frame.curves.firstOrNull { it.curve.line === cross.line } ?: return@mapIndexedNotNull null).term ?: return marks
            val way = crossWays.getOrPut(cross.id) { CrossWay(cross.x, cross.x, cross.x) }
            if (cross.x != way.to) {
                way.from = way.now
                way.to = cross.x
            }
            val isThere = term.parts >= PlotTerms.PARTS
            way.now = if (isThere) cross.x else way.from + (way.to - way.from) * term.parts / PlotTerms.PARTS
            PlotMark(if (isThere) cross else cross.copy(place = PlotTerms.number(way.now)), mark.argb, term.text)
        }
        if (now.isEmpty()) {
            marksText = ""
            marks = emptyList()
            return marks
        }
        val text = frame.sheet.marksText(now)
        if (text == marksText) return marks
        val drawn = arrayOfNulls<ArrayList<AxisStroke>>(now.size)
        for (stroke in outlines(text)?.let(::coded).orEmpty()) {
            val index = PlotSheet.nameOf(stroke.argb)
            if (index in drawn.indices) (drawn[index] ?: ArrayList<AxisStroke>().also { drawn[index] = it }) += stroke
        }
        marksText = text
        marks = now.mapIndexedNotNull { i, mark ->
            val strokes = drawn[i] ?: return@mapIndexedNotNull null
            val path = Path().apply { fillType = Path.FillType.WINDING }
            for (stroke in strokes) path.addPath(stroke.path)
            MarkPicture(mark.cross.id, mark.cross.line, mark.argb, path, RectF().also { path.computeBounds(it, true) }, frame.movedX, frame.movedY)
        }
        return marks
    }

    /** The slider of a letter as it was drawn last; [lines] describes what does not change with its value, [text] all of it. */
    private class DrawnLetter(val lines: String, val text: String, val picture: LetterPicture)

    private fun letter(sheet: PlotSheet, frame: LetterFrame): LetterPicture? {
        val l = frame.letter
        val last = letters[l.letter]
        val text = sheet.sliderText(l, frame.beside, hasKnob = false)
        val named = sheet.sliderText(l, frame.beside, hasKnob = true, isWhole = true)
        if (last != null && last.text == text + named) return last.picture
        val lines = text.lineSequence().filterNot { it.startsWith("let ") }.joinToString("\n")
        val slider = SliderInk(l.argb, "", l.letter, l.line, frame.beside, 0.0, l.stretchX, l.stretchY)
        val name = SliderStrokes.name(strokes(outlines(named) ?: return last?.picture), slider)
        val still = last?.takeIf { it.lines == lines }?.picture?.sliders ?: SliderStrokes.sliders(strokes(outlines(text) ?: return last?.picture), listOf(slider))
        return LetterPicture(l, slider, still, name).also { letters[l.letter] = DrawnLetter(lines, text + named, it) }
    }

    private fun curve(frame: PlotFrame, c: CurveFrame, term: String, spec: String): CurvePicture? {
        val path = path(outlines(spec) ?: return null)
        val whole = if (c.curve.gaps.isEmpty()) null else outlines(frame.sheet.curveText(c.curve, term, c.place, isWhole = true))?.let(::path)
        val bounds = RectF().also { (whole ?: path).computeBounds(it, true) }
        return CurvePicture(c.curve.line, c.generation, path, bounds, if (c.place == null) null else point(frame.sheet, term, c.x0), frame.movedX, frame.movedY, whole)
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
internal fun strokes(bytes: ByteArray, names: List<NameOf> = emptyList()): List<AxisStroke> = strokes(bytes, names, OPAQUE)

/** The strokes in [bytes] with their colours as they were asked for ([PlotSheet.marksText]). */
private fun coded(bytes: ByteArray): List<AxisStroke> = strokes(bytes, emptyList(), 0)

private fun strokes(bytes: ByteArray, names: List<NameOf>, opaque: Int): List<AxisStroke> {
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
        end = { out += AxisStroke(colour or opaque, names.getOrNull(PlotSheet.nameOf(colour)), path, corners.copyOf(n)) },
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
