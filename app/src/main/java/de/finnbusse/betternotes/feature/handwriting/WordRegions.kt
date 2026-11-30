package de.finnbusse.betternotes.feature.handwriting

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A recognised word with its box in page coordinates. */
data class RecognizedWord(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** A recognised line of handwriting. */
data class RecognizedLine(val text: String, val bounds: InkBounds, val words: List<RecognizedWord>)

/** Word box approximation and index region serialisation. */
internal object WordRegions {
    /** Gaps wider than this fraction of the line height separate words. */
    private const val GAP_FACTOR = 0.3f

    private class Cluster(var l: Float, var t: Float, var r: Float, var b: Float) {
        fun absorb(o: Cluster) {
            l = minOf(l, o.l); t = minOf(t, o.t); r = maxOf(r, o.r); b = maxOf(b, o.b)
        }
    }

    /**
     * Approximates one box per entry of [words] for [line]: strokes are grouped by horizontal
     * gaps into clusters; with as many clusters as words they map in order, with more clusters
     * the narrowest gaps are closed first. When there are fewer clusters than words every word
     * gets the whole line box.
     */
    fun approximate(line: InkLine, words: List<String>): List<InkBounds> {
        if (words.isEmpty()) return emptyList()
        val whole = line.bounds
        if (words.size == 1) return listOf(whole)
        val strokes = line.strokes.filter { it.points.isNotEmpty() }.map { stroke ->
            Cluster(
                stroke.points.minOf { it.x }, stroke.points.minOf { it.y },
                stroke.points.maxOf { it.x }, stroke.points.maxOf { it.y },
            )
        }.sortedBy { it.l }
        if (strokes.isEmpty()) return words.map { whole }
        val threshold = maxOf(whole.height, 1f) * GAP_FACTOR
        val clusters = ArrayList<Cluster>()
        for (s in strokes) {
            val last = clusters.lastOrNull()
            if (last != null && s.l - last.r <= threshold) last.absorb(s) else clusters += s
        }
        while (clusters.size > words.size) {
            var best = 0
            var bestGap = Float.MAX_VALUE
            for (i in 0 until clusters.size - 1) {
                val gap = clusters[i + 1].l - clusters[i].r
                if (gap < bestGap) {
                    bestGap = gap
                    best = i
                }
            }
            clusters[best].absorb(clusters.removeAt(best + 1))
        }
        if (clusters.size < words.size) return words.map { whole }
        return clusters.map { InkBounds(it.l, it.t, it.r, it.b) }
    }

    /** `[{"s":"word","l":..,"t":..,"r":..,"b":..}]` as documented on `SearchIndexEntity.regions`. */
    fun toRegionsJson(lines: List<RecognizedLine>): String? {
        val items = lines.flatMap { it.words }.map { w ->
            JsonObject(
                mapOf(
                    "s" to JsonPrimitive(w.text),
                    "l" to JsonPrimitive(w.left),
                    "t" to JsonPrimitive(w.top),
                    "r" to JsonPrimitive(w.right),
                    "b" to JsonPrimitive(w.bottom),
                ),
            )
        }
        return if (items.isEmpty()) null else JsonArray(items).toString()
    }
}
