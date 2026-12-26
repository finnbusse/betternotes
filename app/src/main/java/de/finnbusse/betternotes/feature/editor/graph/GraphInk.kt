package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import de.finnbusse.betternotes.core.engine.NativeEngine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

// A graph that is ink and is opened again: its description (`NativeEngine.plotAt`) becomes a GraphMemo
// for the session, and what a session has no word for is kept beside it (InkLeft) and handed back.

/** A part of a curve between two x. */
@Immutable
internal data class Gap(val from: Double, val to: Double)

/**
 * What of the ink of a graph has been rubbed out, and how it was drawn. Nothing here changes while the
 * graph is open; whether a part of it still counts follows from what the graph has become: a curve with
 * another term is whole again, and so is an axis with other numbers.
 *
 * @property stretch how much longer and higher the graph lies on the page than it was drawn, as the engine wrote it
 */
@Immutable
internal class InkLeft(
    val stretchX: Float,
    val stretchY: Float,
    val stretch: String?,
    val axesWidth: Float,
    private val curves: Map<GraphLine, CurveLeft>,
    private val hidden: List<String>,
    private val sliders: Map<Char, SliderLeft>,
    private val unitX: TickUnit,
    private val unitY: TickUnit,
    private val range: GraphRange,
    private val hadNames: Boolean,
) {
    /** @property term of its function when it was opened, without the values */
    class CurveLeft(val width: Float, val term: String, val gaps: List<Gap>)

    /** @property parts the lines `gap` and `without` of it, counted from the 0 of [line] */
    class SliderLeft(val argb: Int, val width: String, val line: SliderLine, val stretchX: Double, val stretchY: Double, val parts: List<String>)

    /** How much larger than usual something new is drawn. */
    val scale: Float get() = sqrt(stretchX * stretchY)

    fun widthOf(line: GraphLine): Float? = curves[line]?.width

    /** The function of [line] in the ink, without the values. */
    fun termOf(line: GraphLine): String? = curves[line]?.term

    /** All that is rubbed out of the curve of [line] in the ink. */
    fun gapsIn(line: GraphLine): List<Gap> = curves[line]?.gaps.orEmpty()

    /** What is missing in the curve of [line], which has the function [term] now. */
    fun gapsOf(line: GraphLine, term: String, unitX: TickUnit, unitY: TickUnit, range: GraphRange): List<Gap> {
        val curve = curves[line] ?: return emptyList()
        val isSame = curve.term == PlotTerms.bare(term) && unitX == this.unitX && unitY == this.unitY && range == this.range
        return if (isSame) curve.gaps else emptyList()
    }

    /**
     * The lines `without` that still count. A number or tick is another one with another unit, the name of
     * an axis with another end: the engine draws those anew, and leaves the others as they are.
     */
    fun hidden(unitX: TickUnit, unitY: TickUnit, range: GraphRange): List<String> = hidden.filter { line ->
        val words = line.split(' ')
        val isName = words.size == 2
        when (words[1].substringBefore('-')) {
            "x" -> if (isName) range.right == this.range.right else unitX == this.unitX
            "y" -> if (isName) range.top == this.range.top else unitY == this.unitY
            else -> true
        }
    }

    /** A graph that had no names when it was opened gets them only with another curve. */
    fun namesCurves(count: Int): Boolean = hadNames || count > curves.keys.count { it !is GraphLine.Tangent }

    fun slider(letter: Char): SliderLeft? = sliders[letter]
    fun stretchOf(letter: Char): Float = sliders[letter]?.stretchX?.toFloat() ?: 1f

    /** The same for a graph with other [lines], which were read from a text: a function by its letter, a tangent by its place too. */
    fun on(lines: List<GraphLine>): InkLeft {
        val free = lines.toMutableList()
        val found = LinkedHashMap<GraphLine, CurveLeft>()
        for (isExact in listOf(true, false)) for ((line, curve) in curves) {
            if (curve in found.values) continue
            val one = free.firstOrNull { it::class == line::class && it.function.letter == line.function.letter && (!isExact || placeOf(it) == placeOf(line)) } ?: continue
            free -= one
            found[one] = curve
        }
        return InkLeft(stretchX, stretchY, stretch, axesWidth, found, hidden, sliders, unitX, unitY, range, hadNames)
    }

    private fun placeOf(line: GraphLine): Double? = (line as? GraphLine.Tangent)?.x0

    /** The slider of [letter] has nothing missing any more. */
    fun withWhole(letter: Char): InkLeft {
        val slider = sliders[letter]?.takeIf { it.parts.isNotEmpty() } ?: return this
        val whole = SliderLeft(slider.argb, slider.width, slider.line, slider.stretchX, slider.stretchY, emptyList())
        return InkLeft(stretchX, stretchY, stretch, axesWidth, curves, hidden, sliders + (letter to whole), unitX, unitY, range, hadNames)
    }
}

/**
 * A graph as its ink tells it.
 *
 * @property memo what a session begins with
 * @property left what goes back to the ink as it was
 * @property pen the colour of the axes and sliders as it is stored
 */
internal class GraphInk(
    val memo: GraphMemo,
    val left: InkLeft,
    val pen: Int,
    val penWidth: Float,
    val tickX: Float,
    val tickY: Float,
    val decimal: Char,
    val exact: Boolean,
    val area: PlotArea,
) {
    /** Whether [other] is the same graph at the same place, however it was described. */
    fun isAt(other: PlotArea): Boolean =
        abs(area.left - other.left) < SAME_PT && abs(area.top - other.top) < SAME_PT && abs(area.right - other.right) < SAME_PT && abs(area.bottom - other.bottom) < SAME_PT

    /** A session that begins with it. [palette], [paper] and [adaptInk] are those of the page now. */
    fun session(engine: PlotEngine, palette: List<Int>, paper: Int, adaptInk: Boolean): GraphSession = GraphSession(
        engine, pen, penWidth, palette, paper, decimal, adaptInk && !exact, isReopened = true,
        originX = memo.originX, originY = memo.originY, tickX = tickX, tickY = tickY, range = memo.range, unitX = memo.unitX, unitY = memo.unitY,
    ).also { it.startWith(memo, left) }

    companion object {
        /** Takes the description [text] apart; null for one the app has never written. */
        fun read(text: String, asks: Asks = NativeAsks): GraphInk? = runCatching { Reader(text, asks).read() }.getOrNull()
        private const val SAME_PT = 0.05f

        private const val WORD_OF_LINE = 1
        private const val HEX = 16
        private const val LETTERS = "fgh"

        /** A curve of which nothing is left has a gap that goes beyond both ends of the axis by so much. */
        private const val BEYOND = 1.0
        private val SLIDER_PARTS = setOf("slider", "ring", "name", "tick", "number")
    }

    /** What the reader has to know about the curves. */
    interface Asks {
        fun number(term: String): Double
        fun letters(term: String): String
        fun hasTangent(term: String, x0: Double): Boolean
        fun hasValues(term: String, from: Double, to: Double): Boolean
        fun derivative(term: String): String?
        fun places(question: PlacesQuestion): CurvePlaces
    }

    /** The engine of the app. */
    object NativeAsks : Asks {
        override fun number(term: String): Double = DoubleArray(NUMBERS).let { if (NativeEngine.plotReach(term.replace(',', '.'), 0.0, 1.0, it)) it[0] else error(term) }
        override fun letters(term: String): String = NativeEngine.plotLetters(term)
        override fun hasTangent(term: String, x0: Double): Boolean = NativeEngine.plotTangent(term, x0, DoubleArray(2))
        override fun hasValues(term: String, from: Double, to: Double): Boolean = NativeEngine.plotReach(term, from, to, DoubleArray(NUMBERS))
        override fun derivative(term: String): String? = NativeEngine.plotDerivative(PlotTerms.bare(term))?.let { term.dropLast(PlotTerms.bare(term).length) + it }
        override fun places(question: PlacesQuestion): CurvePlaces = PlotOutlines.Native.places(question)
        private const val NUMBERS = 4
    }

    private class Reader(private val text: String, private val asks: Asks) {
        private class Curve(val line: GraphLine, val argb: Int, val width: Float, val term: String, val place: String? = null) {
            val gaps = ArrayList<Gap>()
        }

        private val curves = ArrayList<Curve>()
        private val values = LinkedHashMap<Char, Exact>()
        private val hidden = ArrayList<String>()
        private val sliders = LinkedHashMap<Char, Pair<SliderInk, ArrayList<String>>>()
        private val marks = ArrayList<GraphCross>()
        private var kept = emptyList<KeptWord>()
        private val head = HashMap<String, List<String>>()

        fun read(): GraphInk {
            val lines = text.lines().filter { it.isNotBlank() }
            val names = lines.filter { it.startsWith("name ") }.map { it.split(' ', limit = 4) }
            lines.forEachIndexed { i, line -> read(line, lines.getOrNull(i - 1), names) }
            val origin = numbers("origin")
            val ticks = numbers("ticks")
            val units = numbers("units")
            val area = numbers("area")
            val stretch = head["stretch"]?.map { it.toDouble() } ?: listOf(1.0, 1.0)
            val unitX = TickUnit.near(units[0])
            val unitY = TickUnit.near(units[1])
            val range = GraphRange(
                left = -((origin[0] - area[0] - PlotArea.TAIL_PT * stretch[0]) / ticks[0]).roundToInt(),
                right = ((area[2] - origin[0] - PlotArea.HEAD_PT * stretch[0]) / ticks[0]).roundToInt(),
                bottom = -((area[3] - origin[1] - PlotArea.TAIL_PT * stretch[1]) / ticks[1]).roundToInt(),
                top = ((origin[1] - area[1] - PlotArea.HEAD_PT * stretch[1]) / ticks[1]).roundToInt(),
            )
            if (curves.isEmpty()) curves += Curve(GraphLine.Function(LETTERS[0], pen), pen, 2 * axesWidth, "")
            keptThings(range, unitX, unitY)
            val inOrder = curves.filter { it.line is GraphLine.Function }.flatMap { f -> listOf(f) + curves.filter { it !== f && it.line.function === f.line } }
            val memo = GraphMemo(
                inOrder.map(::line), inOrder.last().line, unitX, unitY, range, origin[0].toFloat(), origin[1].toFloat(),
                values.map { (letter, value) ->
                    val slider = sliders[letter]?.first
                    val place = slider?.let { SliderPlace((it.x - origin[0]).toFloat(), (it.y - origin[1]).toFloat(), isByHand = true) }
                    GraphMemo.Letter(letter, value, slider?.line ?: LetterRole.ELSEWHERE.line.typed(value) { _, _ -> true }, place, isChosen = true)
                },
                crosses(range, unitX, unitY),
            )
            val left = InkLeft(
                stretch[0].toFloat(), stretch[1].toFloat(), head["stretch"]?.joinToString(" "), axesWidth,
                curves.associate { it.line to InkLeft.CurveLeft(it.width, it.term, it.gaps) }, hidden,
                sliders.mapValues { (_, s) -> InkLeft.SliderLeft(s.first.argb, s.first.width, s.first.line, s.first.stretchX, s.first.stretchY, s.second) },
                unitX, unitY, range, names.isNotEmpty() || hidden.any { it.split(' ')[WORD_OF_LINE][0] in LETTERS && it.split(' ').size == 2 },
            )
            return GraphInk(
                memo, left, pen, curves.firstOrNull { it.line is GraphLine.Function }?.width ?: (2 * axesWidth),
                ticks[0].toFloat(), ticks[1].toFloat(), if (head["decimal"]?.first() == ".") '.' else ',', "exact" in head,
                PlotArea(area[0].toFloat(), area[1].toFloat(), area[2].toFloat(), area[3].toFloat()),
            )
        }

        private val pen: Int get() = head.getValue("axes")[0].toLong(HEX).toInt()
        private val axesWidth: Float get() = head.getValue("axes")[1].toFloat()
        private fun numbers(word: String) = head.getValue(word).map { it.toDoubleOrNull() ?: asks.number(it) }

        private fun read(line: String, before: String?, names: List<List<String>>) {
            val w = line.split(' ')
            when (w[0]) {
                "let" -> values[w[1][0]] = Exact.read(w[2])!!
                "graph" -> line.split(' ', limit = 5).let { curves += Curve(function(names, it[4], argb(it[1])), argb(it[1]), it[2].toFloat(), it[4]) }
                "derivative" -> line.split(' ', limit = 5).let { curves += Curve(GraphLine.Derivative(owner(names, it[4], argb(it[1]))), argb(it[1]), it[2].toFloat(), it[4]) }
                "tangent" -> line.split(' ', limit = 5).let {
                    val (place, term) = it[4].split("; ", limit = 2)
                    curves += Curve(GraphLine.Tangent(owner(names, term, argb(it[1]))), argb(it[1]), it[2].toFloat(), term, place)
                }
                "mark", "mark-derivative" -> line.split(' ', limit = 4).let {
                    val (place, term) = it[3].split("; ", limit = 2)
                    val owner = owner(names, term, argb(it[1]))
                    val on = if (w[0] == "mark") owner else curves.firstOrNull { c -> c.line is GraphLine.Derivative && c.line.function === owner }?.line ?: return
                    marks += GraphCross(Any(), on, asks.number(place), place)
                }
                "gap" -> if (before?.startsWith("slider ") == true || before?.startsWith("gap ") == true && isBehindSlider) lastSlider().second += line
                else curves.last().gaps += Gap(w[1].toDouble(), w[2].toDouble())
                "slider" -> SliderInk.read(line)!!.let { sliders[it.letter] = it to ArrayList() }
                "without" -> if (w.size > 2 && w[2] in SLIDER_PARTS) sliders[w[1][0]]?.second?.add(line) else hidden += line
                "keep" -> kept = KeptWords.read(line.substringAfter(' '))
                "name" -> Unit
                else -> head[w[0]] = w.drop(1)
            }
            if (w[0] != "gap") isBehindSlider = w[0] == "slider"
        }

        private var isBehindSlider = false
        private fun lastSlider() = sliders.entries.last().value
        private fun argb(word: String) = word.toLong(HEX).toInt()

        /** The function of [term], with the letter that stands at its curve. */
        private fun function(names: List<List<String>>, term: String, argb: Int): GraphLine.Function {
            val taken = curves.mapNotNull { (it.line as? GraphLine.Function)?.letter }
            val named = names.firstOrNull { it[3] == term && it[2].length == 1 && argb(it[1]) == argb && it[2][0] in LETTERS && it[2][0] !in taken }?.get(2)?.get(0)
            return GraphLine.Function(named ?: LETTERS.firstOrNull { it !in taken } ?: LETTERS.last(), argb)
        }

        /** The function a derivative, a tangent or a cross belongs to. When its own curve is all gone it is there, with nothing drawn. */
        private fun owner(names: List<List<String>>, term: String, argb: Int): GraphLine.Function {
            val all = curves.filter { it.line is GraphLine.Function && it.term == term }
            (all.firstOrNull { it.argb == argb } ?: all.firstOrNull())?.let { return it.line as GraphLine.Function }
            val function = function(names, term, argb)
            curves += Curve(function, argb, penWidth(), term).also { it.gaps += Gap(-Double.MAX_VALUE, Double.MAX_VALUE) }
            return function
        }

        private fun penWidth() = curves.firstOrNull { it.line is GraphLine.Function }?.width ?: (2 * axesWidth)

        /** Tangents and gaps that are only a word in the ink, because there is no curve for them at the moment. */
        private fun keptThings(range: GraphRange, unitX: TickUnit, unitY: TickUnit) {
            for (i in curves.indices) curves[i].gaps.replaceAll { gap ->
                // no numbers without an end in what goes back to the engine
                if (gap.to == Double.MAX_VALUE) Gap(range.left * unitX.value - BEYOND * unitX.value, range.right * unitX.value + BEYOND * unitX.value) else gap
            }
            val functions = curves.filter { it.line is GraphLine.Function }
            val now = inkPlaces(range, unitX, unitY).At(values)
            for (word in kept) {
                val curve = functions.getOrNull(word.function) ?: continue
                when (word) {
                    is KeptWord.Tangent -> {
                        val isThere = curves.any { it.line is GraphLine.Tangent && it.line.function === curve.line && it.place == word.place }
                        if (!isThere && !now.hasTangent(curve.term, word.place)) {
                            curves += Curve(GraphLine.Tangent(curve.line as GraphLine.Function), curve.argb, TANGENT_WIDTH, curve.term, word.place)
                        }
                    }
                    is KeptWord.Gap -> if (curve.gaps.none { it.from <= word.from && it.to >= word.to } && !now.hasValues(curve.term, word.from, word.to)) {
                        curve.gaps += Gap(word.from, word.to)
                    }
                    is KeptWord.Cross -> Unit
                }
            }
        }

        private fun inkPlaces(range: GraphRange, unitX: TickUnit, unitY: TickUnit) =
            InkPlaces(curves.mapNotNull { c -> (c.line as? GraphLine.Function)?.let { it to c.term } }, range, unitX, unitY, asks)

        /** The crosses that are drawn, each on its place, and those whose place is not there at the moment. */
        private fun crosses(range: GraphRange, unitX: TickUnit, unitY: TickUnit): List<GraphCross> {
            val ink = inkPlaces(range, unitX, unitY)
            val now = ink.At(values)
            val drawn = marks.map { cross ->
                val (question, places) = now.placesOf(cross.line) ?: return@map cross
                val place = places.at(cross.x, maxOf(question.same, SAME_TICKS * unitX.value))?.takeIf { it.kind.word != null } ?: return@map cross
                val other = ink.others(cross.line).indices.firstOrNull { place.kind == PlaceKind.CROSSING && place.isOn(it) } ?: -1
                GraphCross.at(place, places, cross.line, ink.others(cross.line).getOrNull(other)?.first, other, question.on)
            }
            val away = kept.filterIsInstance<KeptWord.Cross>().mapNotNull { word ->
                val function = ink.functions.getOrNull(word.function)?.first ?: return@mapNotNull null
                val line = if (word.isOnDerivative) curves.firstOrNull { it.line is GraphLine.Derivative && it.line.function === function }?.line ?: return@mapNotNull null else function
                val other = ink.functions.getOrNull(word.other)?.first
                val (question, places) = now.placesOf(line) ?: return@mapNotNull null
                val all = places.of(word.kind, ink.others(line).indexOfFirst { it.first === other })
                // its place is there and no cross on it: he has rubbed it out
                if (all.size > word.number && all.size >= word.of) return@mapNotNull null
                GraphCross(Any(), line, Double.NaN, "0", word.kind, other, word.number, question.on, isThere = false, count = word.of)
            }
            return drawn + away
        }

        private fun line(curve: Curve): GraphMemo.Line {
            val formula = when (curve.line) {
                is GraphLine.Function -> Formula.reopened(curve.term)
                is GraphLine.Tangent -> {
                    val x0 = asks.number(curve.place!!)
                    val isShort = curve.place.substringAfter('.', "").length <= SHOWN_DECIMALS
                    val written = Formula.of(if (isShort) curve.place else GraphSession.decimals(x0, 2))
                    return GraphMemo.Line(curve.line, written, written, 0, if (isShort) null else ExactPlace(x0, curve.place))
                }
                else -> null
            }
            return GraphMemo.Line(curve.line, formula, formula?.takeIf { !it.isEmpty }, if (curve.line is GraphLine.Function) curve.argb else 0)
        }

        private companion object {
            /** A cross can have been written with fewer digits, so that the text fits into the ink. */
            const val SAME_TICKS = 1e-3
            const val TANGENT_WIDTH = 0.9f

            /** A place with more decimals than this was caught, not typed. */
            const val SHOWN_DECIMALS = 4
        }
    }
}
