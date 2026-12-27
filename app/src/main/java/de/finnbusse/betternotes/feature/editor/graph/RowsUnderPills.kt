package de.finnbusse.betternotes.feature.editor.graph

/**
 * What the [covers] over the page and the sides of the [stage] do to the rows of writing on it, for the search for
 * the place where it looks best ([PlotView]). That tries thousands of places on the main thread, just when the
 * keyboard comes in. So what a row costs is worked out once for all places at which it stands to the pills in the same way.
 */
internal class RowsUnderPills(private val stage: PlotStage, rows: List<InkRow>, private val covers: List<Cover>) {
    private val tops = FloatArray(rows.size) { rows[it].top }
    private val bottoms = FloatArray(rows.size) { rows[it].bottom }
    private val isLine = BooleanArray(rows.size) { rows[it].isLine }

    /** The words of row i are those from [first] i up to that of the next one. */
    private val first = IntArray(rows.size + 1)
    private val from: FloatArray
    private val to: FloatArray

    /** Between these all words of the page lie. */
    private val inkLeft: Float
    private val inkRight: Float

    private var scale = 1f
    private var top = 0f
    private var lefts = FloatArray(0)
    private var reachesOut = false

    /** What the rows cost wherever the page lies from left to right. */
    private var always = 0f

    /** The lines that may cost something where the page is now. */
    private val lines = IntArray(rows.size)
    private var count = 0

    /** How each line stands to the pills, and what it costs then at each of the [lefts]; negative as long as nobody has asked. */
    private val stands = IntArray(rows.size)
    private var costs = FloatArray(0)

    /** So many words have been compared with what lies over them. */
    var looks = 0
        private set

    init {
        for (i in rows.indices) first[i + 1] = first[i] + rows[i].words.size
        val words = rows.flatMap { it.words }
        from = FloatArray(words.size) { words[it].from }
        to = FloatArray(words.size) { words[it].to }
        inkLeft = from.minOrNull() ?: 0f
        inkRight = to.maxOrNull() ?: 0f
    }

    /** From now on the page has [scale] dp per pt, and its left edge at one of the [lefts]. */
    fun size(scale: Float, lefts: FloatArray) {
        this.scale = scale
        this.lefts = lefts
        reachesOut = lefts.any { it + inkLeft * scale < stage.left || it + inkRight * scale > stage.right }
        if (costs.size < tops.size * lefts.size) costs = FloatArray(tops.size * lefts.size)
        stands.fill(-1)
    }

    /** From now on it has its upper edge at [top]. */
    fun lay(top: Float) {
        var isRead = false
        var half = 0
        always = 0f
        count = 0
        for (i in tops.indices) {
            val a = top + tops[i] * scale
            val b = top + bottoms[i] * scale
            if (b <= 0f) continue
            val isBelow = a >= stage.barBottom
            if (isBelow) isRead = true
            if (isBelow && a < stage.barBottom + CLEAR) always += CLOSE
            val isHalf = !isBelow && b > stage.barBottom
            if (!isLine[i]) {
                if (isHalf) always += CUT
                continue
            }
            // on a page that has room from side to side nothing cuts a word below the pills
            if (isBelow && !reachesOut) continue
            val stand = stand(a, b)
            if (stand != stands[i]) {
                stands[i] = stand
                costs.fill(-1f, i * lefts.size, (i + 1) * lefts.size)
            }
            // where most is cut it is known soonest that another place was better
            lines[count] = if (isHalf) lines[half] else i
            if (isHalf) lines[half++] = i
            count++
        }
        if (!isRead) always += NOTHING_READ
        this.top = top
    }

    /** One number for all lines that stand to the pills and to the upper edge of the window as one from [top] to [bottom] does. */
    private fun stand(top: Float, bottom: Float): Int {
        var stand = if (top < 0f) 1 else 0
        for (i in covers.indices) {
            val c = covers[i]
            stand = stand * 3 + if (bottom <= c.top || top >= c.bottom) 0 else if (top >= c.top && bottom <= c.bottom) 1 else 2
        }
        return stand * 3 + if (top >= stage.barBottom) 0 else if (bottom <= stage.barBottom) 1 else 2
    }

    /** How bad it looks with the left edge at the one of the lefts with the number [at]: what is cut counts most. From [enough] on it is not worked out further. */
    fun harm(at: Int, enough: Float): Float {
        var harm = always
        for (n in 0 until count) {
            if (harm >= enough) return harm
            val row = lines[n]
            val place = row * lefts.size + at
            if (costs[place] < 0f) costs[place] = cost(row, lefts[at])
            harm += costs[place]
        }
        return harm
    }

    private fun cost(row: Int, left: Float): Float {
        val a = top + tops[row] * scale
        val b = top + bottoms[row] * scale
        val isBelow = a >= stage.barBottom
        val cut = if (!isBelow && b > stage.barBottom) CUT + HALF_BELOW else CUT
        var harm = 0f
        for (w in first[row] until first[row + 1]) {
            looks++
            val from = left + from[w] * scale
            val to = left + to[w] * scale
            when (sight(from, a, to, b)) {
                Sight.CUT -> harm += cut
                Sight.WHOLE -> if (!isBelow) harm += BESIDE_PILLS + if (touches(from, a, to, b)) CLOSE else 0f
                Sight.HIDDEN -> Unit
            }
        }
        return harm
    }

    enum class Sight { WHOLE, HIDDEN, CUT }

    /** What is seen of a word from ([left], [top]) to ([right], [bottom]) in dp between and beside the covers. */
    fun sight(left: Float, top: Float, right: Float, bottom: Float): Sight {
        if (bottom <= 0f || right <= stage.left || left >= stage.right) return Sight.HIDDEN
        // counted loops here and in [touches]: an iterator for each word would be hundreds of thousands
        for (i in covers.indices) {
            val cover = covers[i]
            if (bottom <= cover.top || top >= cover.bottom) continue
            var isInGap = false
            var looksOut = false
            for (g in cover.gaps.indices) {
                val gap = cover.gaps[g]
                if (left >= gap.from && right <= gap.to) isInGap = true
                if (left < gap.to && right > gap.from) looksOut = true
            }
            if (isInGap) continue
            return if (!looksOut && top >= cover.top && bottom <= cover.bottom) Sight.HIDDEN else Sight.CUT
        }
        return if (top < 0f || left < stage.left || right > stage.right) Sight.CUT else Sight.WHOLE
    }

    /** A word that is seen in one of the gaps ends less than [BESIDE] from the pill or the bar beside it. */
    private fun touches(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        for (i in covers.indices) {
            val cover = covers[i]
            if (bottom <= cover.top || top >= cover.bottom) continue
            for (g in cover.gaps.indices) {
                val gap = cover.gaps[g]
                if (left < gap.from || right > gap.to) continue
                if (gap.to < stage.right && gap.to - right < BESIDE || gap.from > stage.left && left - gap.from < BESIDE) return true
            }
        }
        return false
    }

    companion object {
        /** A line is whole when it begins at least so far below the pills. */
        const val CLEAR = 6f

        /** So far from an edge that would have cut it a word comes to stand. */
        const val BESIDE = 8f

        // Where there are two rows of pills no place may be right for all that is written. So much it counts …

        /** … that a word is cut, … */
        private const val CUT = 10f

        /** … that the lower half of it stands below them, where one looks first, … */
        private const val HALF_BELOW = 4f

        /** … that no line at all is read below them, … */
        private const val NOTHING_READ = 6f

        /** … that a word stands whole beside a pill or above it, … */
        private const val BESIDE_PILLS = 1f

        /** … and that a line begins at once below them, or a word ends at the side of one. */
        private const val CLOSE = 1f
    }
}
