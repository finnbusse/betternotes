package de.finnbusse.betternotes.feature.editor.graph

/**
 * What in the ink of a graph follows the values of its letters while a finger pulls at one: a cross goes
 * with the place it is on, and a cross, a tangent and a gap for which there is no curve at a value are
 * only a word in the ink (see [KeptWords]), until the curve has them again. Whoever asks for one value
 * after the other sees each cross go to the nearest place of its kind. Any thread.
 */
internal class PullPlaces private constructor(
    private val places: InkPlaces,
    /** Those that are drawn at first, in the order of their lines, and behind them those that are only a word. */
    private var crosses: List<GraphCross>,
    private val drawn: Int,
    private val left: InkLeft,
    private val colors: Map<GraphLine, Int>,
    private val tangents: List<Tangent>,
    private val graphs: List<Graph>,
    letter: Char,
    private val letters: (String) -> String,
) {
    /** @property isDrawn it has a line of its own in the ink */
    private class Tangent(val word: KeptWord.Tangent, val isDrawn: Boolean)

    /** A function that is drawn, with its number, all that is rubbed out of it, and how many of these gaps are lines in the ink. */
    private class Graph(val function: Int, val gaps: List<Gap>, val drawn: Int)

    /**
     * What there is at one value.
     *
     * @property marks the place of each cross that has a line, in their order; null for one that is not there
     * @property tangents likewise, whether each tangent is there
     * @property more lines for what has none
     * @property gaps the same for each graph, in the order of their lines
     * @property words what is not there
     */
    class Now(val marks: List<String?>, val tangents: List<Boolean>, val more: List<String>, val gaps: List<List<String>>, val words: String)

    private var values: Map<Char, Exact>? = null
    private var now: Now? = null

    /** The curve of [cross] or the one it crosses has the letter that is pulled. */
    private val moves: List<Boolean> = crosses.map { cross ->
        (listOf(cross.line) + listOfNotNull(cross.other)).any { letter in letters(places.termOf(it)) }
    }

    fun moves(mark: Int): Boolean = moves[mark]

    @Synchronized
    fun at(values: Map<Char, Exact>): Now {
        now?.let { if (this.values == values) return it }
        val at = places.At(values)
        crosses = crosses.mapIndexed { i, cross ->
            if (cross.kind == null || !moves[i]) return@mapIndexed cross
            val (question, there) = at.placesOf(cross.line) ?: return@mapIndexed cross
            cross.on(there, question, places.others(cross.line).indexOfFirst { it.first === cross.other })
        }
        val words = ArrayList<KeptWord>()
        val more = ArrayList<String>()
        val here = tangents.map { t ->
            val (function, term) = places.functions[t.word.function]
            val isThere = at.hasTangent(term, t.word.place)
            if (!isThere) words += t.word
            else if (!t.isDrawn) more += "tangent ${color(function)} ${PlotSheet.TANGENT_PT * left.scale} ${CurveKind.TANGENT.style} ${t.word.place}; $term"
            isThere
        }
        crosses.forEachIndexed { i, cross ->
            if (!cross.isThere) words += cross.word { line -> places.functions.indexOfFirst { it.first === line } } ?: return@forEachIndexed
            else if (i >= drawn) more += "${if (cross.line is GraphLine.Function) "mark" else "mark-derivative"} ${color(cross.line)} ${PlotSheet.MARK_PT * left.scale} ${cross.place}; ${places.termOf(cross.line)}"
        }
        val gaps = graphs.map { graph ->
            val term = places.functions[graph.function].second
            val (seen, away) = graph.gaps.partition { at.hasValues(term, it.from, it.to) }
            words += away.map { KeptWord.Gap(it.from, it.to, graph.function) }
            seen.filter { it in graph.gaps.drop(graph.drawn) }.map { "gap ${it.from} ${it.to}" }
        }
        return Now(crosses.take(drawn).map { if (it.isThere) it.place else null }, here.take(tangents.count { it.isDrawn }), more, gaps, KeptWords.write(words)).also {
            this.values = values
            now = it
        }
    }

    private fun color(line: GraphLine) = colors.getValue(line.function).toUInt().toString(16).padStart(8, '0')

    companion object {
        /** Reads the description [text]; null when the app has never written it. */
        fun read(text: String, letter: Char, asks: GraphInk.Asks = GraphInk.NativeAsks): PullPlaces? {
            val ink = GraphInk.read(text, asks) ?: return null
            val lines = text.lines()
            val drawn = lines.count { it.startsWith("mark") }
            if (ink.memo.crosses.count { it.isThere } != drawn) return null
            val functions = ink.memo.lines.mapNotNull { it.line as? GraphLine.Function }.map { it to (ink.left.termOf(it) ?: return null) }
            val values = ink.memo.letters.associate { it.letter to it.value }
            val places = InkPlaces(functions, ink.memo.range, ink.memo.unitX ?: return null, ink.memo.unitY ?: return null, asks)
            val at = places.At(values)
            val colors = ink.memo.lines.filter { it.line is GraphLine.Function }.associate { it.line to it.argb }
            val kept = lines.firstOrNull { it.startsWith("keep ") }?.let { KeptWords.read(it.substringAfter(' ')) }.orEmpty().filter { it.function in functions.indices }
            val tangents = lines.filter { it.startsWith("tangent ") }.map { line ->
                val w = line.split(' ', limit = 5)
                val (place, term) = w[4].split("; ", limit = 2)
                val argb = w[1].toUInt(16).toInt()
                val own = functions.indices.filter { functions[it].second == term }
                Tangent(KeptWord.Tangent(place, own.firstOrNull { colors[functions[it].first] == argb } ?: own.first()), isDrawn = true)
            }
            // what has a place again and is not there was rubbed out
            val away = kept.filterIsInstance<KeptWord.Tangent>().filter { w ->
                tangents.none { it.word == w } && !at.hasTangent(functions[w.function].second, w.place)
            }
            val graphs = ArrayList<Graph>()
            lines.forEachIndexed { i, line ->
                if (!line.startsWith("graph ")) return@forEachIndexed
                val w = line.split(' ', limit = 5)
                val n = functions.indices.first { n -> functions[n].second == w[4] && colors[functions[n].first] == w[1].toUInt(16).toInt() && graphs.none { it.function == n } }
                graphs += Graph(n, ink.left.gapsIn(functions[n].first), lines.drop(i + 1).takeWhile { it.startsWith("gap ") }.size)
            }
            return PullPlaces(places, ink.memo.crosses, drawn, ink.left, colors, tangents + away.map { Tangent(it, isDrawn = false) }, graphs, letter, asks::letters)
        }
    }
}
