package de.finnbusse.betternotes.feature.welcome.setup

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.canvas.SpringAxis
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import de.finnbusse.betternotes.feature.news.stage.Writing
import kotlin.math.max
import kotlin.math.min

/**
 * What stands on a label, written by hand, letter by letter as it is typed: the pen is as fast as whoever types. What is deleted goes
 * the way it came. Letters are [SIZE] pt high, and all of them get smaller when there are too many for [width].
 */
internal class BookHand(private val width: Float) {
    /** One letter, or a whole word in a script that joins its letters. [there] of it is written. */
    private class Letter(val text: String, val writing: Writing?, val print: Path?, val advance: Float) {
        val x = SpringAxis(500f, .9f)
        var there = 0f
        var isGoing = false
    }

    private val letters = ArrayList<Letter>()
    private val shrink = SpringAxis(420f, .9f).apply { snapTo(1f) }
    private val path = Path()

    /** All letters as one shape, once nothing moves any more. */
    private val whole = Path()
    private var isWhole = false

    var text = ""
        private set
    val isEmpty: Boolean get() = letters.isEmpty()

    fun write(text: String, atOnce: Boolean) {
        val words = text.trimStart().replace('\'', '’').take(MOST)
        if (words != this.text) {
            this.text = words
            isWhole = false
            val parts = if (words.any(::joins)) listOf(words) else words.map(Char::toString)
            // Only what is new between two equal beginnings and ends is written.
            val old = letters.filter { !it.isGoing }
            var same = 0
            while (same < min(old.size, parts.size) && old[same].text == parts[same]) same++
            var end = 0
            while (end < min(old.size, parts.size) - same && old[old.size - 1 - end].text == parts[parts.size - 1 - end]) end++
            for (i in same until old.size - end) old[i].isGoing = true
            val at = if (same == 0) 0 else letters.indexOf(old[same - 1]) + 1
            letters.addAll(at, parts.subList(same, parts.size - end).map(::letter))
            var x = 0f
            for (letter in letters) {
                if (letter.isGoing) continue
                letter.x.target = x
                if (letter.there == 0f) letter.x.snapTo(x)
                x += letter.advance
            }
            shrink.target = min(1f, width / max(x, 1f))
        }
        if (atOnce) settle()
    }

    fun settle() {
        letters.removeAll { it.isGoing }
        letters.forEach {
            it.there = 1f
            it.x.snapTo(it.x.target)
        }
        shrink.snapTo(shrink.target)
        finish()
    }

    fun advance(dt: Float): Boolean {
        if (isWhole) return false
        var moves = shrink.step(dt, .001f, .01f)
        // The farther the pen is behind, the faster it is.
        var left = 0f
        for (letter in letters) if (!letter.isGoing) left += 1f - letter.there
        var written = dt * max(SPEED, left * CATCHES_UP)
        val gone = letters.iterator()
        while (gone.hasNext()) {
            val letter = gone.next()
            if (letter.isGoing) {
                letter.there -= dt * DELETES
                if (letter.there <= 0f) gone.remove()
                moves = true
                continue
            }
            if (letter.x.step(dt, .1f, 1f)) moves = true
            if (letter.there < 1f && written > 0f) {
                val more = min(1f - letter.there, written)
                letter.there += more
                written -= more
                moves = true
            }
        }
        if (!moves) finish()
        return moves
    }

    private fun finish() {
        whole.rewind()
        for (letter in letters) {
            letter.writing?.strokes?.forEach { whole.addPath(it.whole, letter.x.value, 0f) }
            letter.print?.let { whole.addPath(it, letter.x.value, 0f) }
        }
        isWhole = true
    }

    /** Draws it with the beginning of its line at (0, 0). */
    fun draw(canvas: Canvas, paint: Paint) {
        if (letters.isEmpty()) return
        canvas.save()
        canvas.scale(shrink.value, shrink.value)
        if (isWhole) canvas.drawPath(whole, paint) else for (letter in letters) {
            if (letter.there <= 0f) continue
            canvas.save()
            canvas.translate(letter.x.value, 0f)
            letter.print?.let {
                val solid = paint.alpha
                paint.alpha = (solid * letter.there).toInt()
                canvas.drawPath(it, paint)
                paint.alpha = solid
            }
            for (stroke in letter.writing?.strokes.orEmpty()) {
                if (letter.there <= stroke.from) break
                if (letter.there >= stroke.to) canvas.drawPath(stroke.whole, paint) else {
                    path.rewind()
                    stroke.into(path, letter.there)
                    canvas.drawPath(path, paint)
                }
            }
            canvas.restore()
        }
        canvas.restore()
    }

    private companion object {
        const val SIZE = 118f
        const val MOST = 40

        /** Letters a second at least; and how much of what is left to write in a second. */
        const val SPEED = 9f
        const val CATCHES_UP = 5f
        const val DELETES = 14f

        /** Made once for every letter there is on a label. */
        val made = HashMap<String, Letter>()
        val pen by lazy { Paint().apply { typeface = TextFonts.typeface(TextFont.HAND) } }

        fun letter(text: String): Letter {
            val one = made[text] ?: make(text).also { if (text.length == 1) made[text] = it }
            return Letter(one.text, one.writing, one.print, one.advance)
        }

        fun make(text: String): Letter {
            if (Writing.knows(text)) return Writing(text, 0f, 0f, SIZE, thick = 1.05f).let { Letter(text, it, null, it.end) }
            pen.textSize = SIZE
            val print = Path().also { pen.getTextPath(text, 0, text.length, 0f, 0f, it) }
            return Letter(text, null, print, pen.measureText(text))
        }

        /** Letters that cannot stand for themselves: joined scripts, and signs of two halves. */
        fun joins(c: Char): Boolean = c.isSurrogate() || c.code in 0x0300..0x036F || c.code in 0x0590..0x1FFF && c.code !in 0x1E00..0x1FFF || c.code == 0x200D || c.code == 0xFE0F
    }
}
