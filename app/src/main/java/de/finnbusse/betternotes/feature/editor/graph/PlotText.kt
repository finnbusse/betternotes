package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE

// The description of a graph that lies on a page (`NativeEngine.plotAt`), and what becomes of it while
// a finger pulls one of its sliders. Only its words are moved about here: terms, colours and all that is
// rubbed out go back to the engine letter by letter.

/**
 * A slider as the line `slider` of a description says it.
 *
 * @property x where its 0 mark lies on the page, and
 * @property y its line, in pt
 * @property stretchX how much longer it is than it was drawn, and
 * @property stretchY how much higher
 */
@Immutable
internal data class SliderInk(
    val argb: Int, val width: String, val letter: Char, val line: SliderLine,
    val x: Double, val y: Double, val stretchX: Double = 1.0, val stretchY: Double = 1.0,
) {
    /** How long a tick is on the page, in pt. */
    val tickPt: Float get() = CENTIMETRE * stretchX.toFloat()

    /** Where a tick lies on the page. */
    fun tickX(tick: Float): Float = x.toFloat() + tick * tickPt

    /** The same slider when a pull has left it at [rest]. */
    fun at(rest: KnobRest): SliderInk = copy(line = rest.line, x = x + rest.zero * CENTIMETRE * stretchX)

    fun words(): String {
        val stretch = if (stretchX == 1.0 && stretchY == 1.0) "" else " $stretchX $stretchY"
        return "slider ${argb.toUInt().toString(16).padStart(8, '0')} $width $letter ${line.from} ${line.to} ${line.tick.term} $x $y$stretch"
    }

    companion object {
        /**
         * The line `gap` or `without` for a slider whose 0 mark has gone [by] ticks: what is rubbed out stays
         * where it was on the page, and the ticks are counted from another place.
         */
        fun partMoved(part: String, by: Int): String {
            if (by == 0) return part
            if (part.startsWith("gap ")) return part.split(' ').drop(1).joinToString(" ", "gap ") { (it.toDouble() - by).toString() }
            val words = part.split(' ')
            val tick = words.getOrNull(3)?.toIntOrNull() ?: return part
            return "${words[0]} ${words[1]} ${words[2]} ${tick - by}"
        }

        /** Null for a line the app has never written. */
        fun read(line: String): SliderInk? {
            val w = line.split(' ')
            if (w.size != 9 && w.size != 11 || w[3].length != 1) return null
            fun number(i: Int) = w[i].toDoubleOrNull()
            return SliderInk(
                argb = w[1].toUIntOrNull(16)?.toInt() ?: return null,
                width = w[2],
                letter = w[3][0],
                line = SliderLine(w[4].toIntOrNull() ?: return null, w[5].toIntOrNull() ?: return null, Exact.read(w[6]) ?: return null),
                x = number(7) ?: return null,
                y = number(8) ?: return null,
                stretchX = if (w.size == 9) 1.0 else number(9) ?: return null,
                stretchY = if (w.size == 9) 1.0 else number(10) ?: return null,
            )
        }
    }
}

/**
 * The description of one graph, taken apart for a pull at the slider of [letter].
 *
 * While it is pulled the graph is drawn in pieces: what stands ([still]), the curves with the letter
 * ([moving]) and the sliders ([sliders]). Together they are what [whole] is as ink, but for the knob
 * that is held and its name.
 */
internal class PlotText private constructor(
    private val lines: List<Line>, val letter: Char, val value: Exact, val slider: SliderInk, val area: PlotArea,
    private val places: PullPlaces?,
) {
    private enum class Kind { HEAD, AXES, LET, STILL, MOVING, SLIDER, SLIDER_PART, KEPT, REST }

    /** What follows the values: the crosses and tangents with a line, what is missing in a graph, what has no line yet, and the words for what is not there. */
    private enum class Part { MARK, TANGENT, GAPS, MORE, WORDS }

    /** One line; [of] is the slider it belongs to. The [part] with [number] says what it is at the moment, and [text] what it was. */
    private class Line(val text: String, val kind: Kind, val of: Char? = null, val part: Part? = null, val number: Int = 0)

    private val values: Map<Char, Exact> = lines.filter { it.kind == Kind.LET }.mapNotNull { l -> Exact.read(l.text.substringAfterLast(' '))?.let { l.of!! to it } }.toMap()

    /** The other sliders of the graph. */
    val others: List<SliderInk> = lines.filter { it.kind == Kind.SLIDER && it.of != letter }.mapNotNull { SliderInk.read(it.text) }

    /** Its ink has the same colours on every ground. */
    val isExact: Boolean = lines.any { it.text == "exact" }

    /** The sign between whole and broken numbers. */
    val decimal: Char = if (lines.any { it.text == "decimal ." }) '.' else ','

    /** What the value is before anything is pulled. */
    val start: KnobRest get() = KnobRest(value, slider.line, 0)

    /** Beside its axes a slider has lines as wide as theirs; alone they are half of its own width, so that is what it is drawn with. */
    private val drawnWidth: String? = lines.firstOrNull { it.kind == Kind.AXES }?.text?.substringAfterLast(' ')?.toDoubleOrNull()?.let { (2 * it).toString() }

    /** The letter goes in whole numbers, as it stands in the first term that has it. */
    val isWhole: Boolean = lines.firstNotNullOfOrNull { l -> l.text.takeIf { l.kind == Kind.MOVING }?.let(::termOf) }
        ?.let { LetterRole.of(Formula.of(it), letter).isWhole } ?: false

    /** All of it with the slider at [rest], as it becomes ink. */
    fun whole(rest: KnobRest): String = text { changed(it, rest) }

    /**
     * Axes, writing and the curves the letter does not move. Numbers give way to the curves as they are
     * at [rest]. The sliders are not in it.
     */
    fun still(rest: KnobRest): String = text { line ->
        when (line.kind) {
            Kind.HEAD, Kind.AXES, Kind.STILL, Kind.REST -> line.text
            Kind.LET -> changed(line, rest)
            Kind.MOVING -> changed(line, rest)?.let(::avoided)
            Kind.SLIDER, Kind.SLIDER_PART, Kind.KEPT -> null
        }
    }

    /** The curves the letter moves, with their crosses and names, at [rest]; null when it moves none. */
    fun moving(rest: KnobRest): String? = if (lines.none { it.kind == Kind.MOVING && it.text.isNotEmpty() }) null else text { line ->
        when (line.kind) {
            Kind.HEAD, Kind.REST -> line.text
            Kind.LET, Kind.MOVING -> changed(line, rest)
            else -> null
        }
    }

    /** All sliders of the graph, that of the letter at [rest] without its knob and its name. */
    fun sliders(rest: KnobRest): String = text { line ->
        when (line.kind) {
            Kind.HEAD, Kind.LET, Kind.SLIDER_PART -> changed(line, rest)
            Kind.SLIDER -> alone(changed(line, rest)!!)
            else -> null
        }
    } + "without $letter ring\nwithout $letter name\n"

    /** The slider of the letter alone and whole, also when some of it has been rubbed out. */
    fun named(rest: KnobRest): String = text { line ->
        when {
            line.kind == Kind.HEAD || line.kind == Kind.LET -> changed(line, rest)
            line.kind == Kind.SLIDER && line.of == letter -> alone(changed(line, rest)!!)
            else -> null
        }
    }

    /** The line of a slider for a description without axes. */
    private fun alone(slider: String): String {
        val width = drawnWidth ?: return slider
        return slider.split(' ').toMutableList().also { it[2] = width }.joinToString(" ")
    }

    private inline fun text(line: (Line) -> String?): String = buildString {
        for (l in lines) line(l)?.let { append(it).append('\n') }
    }

    /** What a line is at [rest], one for a [Part] also several or none; every other than these, the slider and the value of the letter stays as it is. */
    private fun changed(line: Line, rest: KnobRest): String? = when {
        line.part != null -> partOf(line, places!!.at(values + (letter to rest.value)))
        line.of != letter -> line.text
        line.kind == Kind.LET -> "let $letter ${rest.value.term}"
        line.kind == Kind.SLIDER -> slider.at(rest).words()
        else -> SliderInk.partMoved(line.text, rest.zero)
    }

    private fun partOf(line: Line, now: PullPlaces.Now): String? = when (line.part!!) {
        Part.MARK -> now.marks[line.number]?.let { place ->
            val (word, argb, width, what) = line.text.split(' ', limit = 4)
            "$word $argb $width $place; ${what.substringAfter("; ")}"
        }
        Part.TANGENT -> line.text.takeIf { now.tangents[line.number] }
        Part.GAPS -> now.gaps[line.number].joinToString("\n")
        Part.MORE -> now.more.joinToString("\n")
        Part.WORDS -> if (now.words.isEmpty()) null else "keep ${now.words}"
    }?.takeIf { it.isNotEmpty() }

    companion object {
        /** What the engine wants to know before it draws any part of a graph. */
        private val HEADS = setOf("origin", "ticks", "units", "area", "stretch", "decimal", "exact")
        private val CURVES = setOf("graph", "derivative", "tangent")
        private val MARKS = setOf("mark", "mark-derivative")

        /**
         * Takes [text] apart for the slider of [letter]; null when there is none in it. [letters] says which
         * letters of a term stand for numbers (`NativeEngine.plotLetters`). With [places] its crosses go with
         * the curves; without, they keep their x.
         */
        fun read(text: String, letter: Char, letters: (term: String) -> String, places: PullPlaces? = null): PlotText? {
            val lines = ArrayList<Line>()
            var slider: SliderInk? = null
            var value: Exact? = null
            var area: PlotArea? = null
            var behind = Kind.REST
            var of: Char? = null
            var graphs = 0
            var tangents = 0
            var marks = 0
            var isInGraph = false
            var isInCurves = false
            for (l in text.lineSequence()) {
                if (l.isBlank()) continue
                val word = l.substringBefore(' ')
                if (places != null && isInGraph && word != "gap") lines += Line("", Kind.MOVING, part = Part.GAPS, number = graphs++)
                if (word != "gap") isInGraph = word == "graph"
                if (places != null && isInCurves && word != "gap" && word !in CURVES && word !in MARKS) lines += Line("", Kind.MOVING, part = Part.MORE)
                if (word != "gap") isInCurves = word in CURVES || word in MARKS
                if (word == "gap") {
                    // a gap belongs to the line before it; where a curve only keeps writing away it has none
                    lines += Line(l, if (behind == Kind.SLIDER) Kind.SLIDER_PART else behind, of)
                    continue
                }
                of = null
                val line = when (word) {
                    in HEADS -> Line(l, Kind.HEAD)
                    "axes" -> Line(l, Kind.AXES)
                    "let" -> Line(l, Kind.LET, l.split(' ')[1][0])
                    "slider" -> Line(l, Kind.SLIDER, l.split(' ').getOrNull(3)?.firstOrNull())
                    "without" -> l.split(' ').let { w ->
                        if (w.size > 2 && w[2] in SLIDER_PARTS) Line(l, Kind.SLIDER_PART, w[1][0]) else Line(l, Kind.REST)
                    }
                    in CURVES, in MARKS, "name" -> {
                        val part = if (places == null) null else if (word in MARKS) Part.MARK else if (word == "tangent") Part.TANGENT else null
                        val number = if (part == Part.MARK) marks++ else if (part == Part.TANGENT) tangents++ else 0
                        val moves = letter in letters(termOf(l) ?: "") || part == Part.MARK && places!!.moves(number)
                        Line(l, if (moves) Kind.MOVING else Kind.STILL, part = part.takeIf { moves }, number = number)
                    }
                    // it is written anew, behind everything else
                    "keep" -> if (places == null) Line(l, Kind.KEPT) else continue
                    else -> Line(l, Kind.REST)
                }
                if (word == "area") area = l.split(' ').drop(1).mapNotNull { it.toFloatOrNull() }.takeIf { it.size == 4 }?.let { PlotArea(it[0], it[1], it[2], it[3]) }
                if (line.of == letter && line.kind == Kind.SLIDER) slider = SliderInk.read(l)
                if (line.of == letter && line.kind == Kind.LET) value = Exact.read(l.substringAfterLast(' '))
                behind = line.kind
                of = line.of
                lines += line
            }
            if (places != null) lines += Line("", Kind.KEPT, part = Part.WORDS)
            return PlotText(lines, letter, value ?: return null, slider ?: return null, area ?: return null, places)
        }

        private val SLIDER_PARTS = setOf("slider", "ring", "name", "tick", "number")

        /** The term at the end of a line that draws a curve, a cross or a name. */
        private fun termOf(line: String): String? = when (line.substringBefore(' ')) {
            "graph", "derivative" -> line.split(' ', limit = 5).getOrNull(4)
            "tangent" -> line.split(' ', limit = 5).getOrNull(4)?.substringAfter("; ")
            "mark", "mark-derivative" -> line.split(' ', limit = 4).getOrNull(3)?.substringAfter("; ")
            "name" -> line.split(' ', limit = 4).getOrNull(3)
            else -> null
        }

        /** What keeps writing away as if [lines] were drawn; null for a name, which keeps nothing away, and for a gap, of which the curve is there. */
        private fun avoided(lines: String): String? = lines.split('\n').mapNotNull(::avoidedOne).joinToString("\n").ifEmpty { null }

        private fun avoidedOne(line: String): String? {
            val word = line.substringBefore(' ')
            return when (word) {
                "graph", "derivative", "tangent" -> line.split(' ', limit = 5).let { w -> "avoid${if (word == "graph") "" else "-$word"} ${w[2]} ${w[4]}" }
                "mark", "mark-derivative" -> "avoid-$word ${line.split(' ', limit = 4)[3]}"
                else -> null
            }
        }
    }
}
