package de.finnbusse.betternotes.feature.welcome.setup

import de.finnbusse.betternotes.feature.welcome.WelcomePlace
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Where the notebooks lie in a room of [width] x [height] px. The first one is one's own. */
internal class BookForm(val width: Float, val height: Float, private val density: Float) {
    /** What does not fit runs out softly at the lower or at the upper edge of the room. */
    var isCutBelow = false
        private set
    var isCutAbove = false
        private set

    /** The poses at [place], one's own first and then [others] in their order. */
    fun lay(place: WelcomePlace, others: Int): List<BookPose> {
        isCutBelow = false
        isCutAbove = false
        val all = List(others + 1) { BookPose() }
        when (place) {
            WelcomePlace.LANDER, WelcomePlace.NAME, WelcomePlace.LOOK -> closed(all[0])
            WelcomePlace.PEN, WelcomePlace.PAPER -> open(all[0])
            WelcomePlace.NOTEBOOKS -> if (others == 0) closed(all[0], .84f) else group(all)
            WelcomePlace.READY -> if (others == 0) closed(all[0], .84f) else rows(all)
        }
        return all
    }

    private fun closed(own: BookPose, part: Float = 1f) {
        own.turn = -5f
        own.tilt = 26f
        val whole = min(width * .84f / (BookSize.WIDTH * 1.12f), height * .9f / (BookSize.HEIGHT * .97f))
        val scale = min(max(whole, min(LEAST_BOOK * density, width * .7f) / BookSize.WIDTH), MOST * density) * part
        // what one writes on is the label: that is what stays in sight in a low room
        place(own, scale, width / 2f, BookSize.LABEL_TOP + BookSize.LABEL_HEIGHT / 2f, .97f)
    }

    private fun open(own: BookPose) {
        val whole = min(width * .92f / BookSize.WIDTH, height * .95f / BookSize.HEIGHT)
        val scale = min(max(whole, min(LEAST_PAGE * density, width * .8f) / BookSize.WIDTH), MOST * density)
        val page = BookSize.WIDTH * scale
        // The open cover lies at the left. As much of it is in the room as the page leaves over.
        val right = min(page / 2f, max(0f, (width * .97f - page) / 2f))
        place(own, scale, width / 2f + right, (BookSize.OWNER_LINE + BookSize.SIGN_LINE) / 2f, 1f)
    }

    /** In the middle of the room if it fits; else from the upper edge on, and so that the line [focus] of the page is in sight. */
    private fun place(own: BookPose, scale: Float, x: Float, focus: Float, higher: Float) {
        own.scale = scale
        own.x = x
        val tall = BookSize.HEIGHT * higher * scale
        val room = MARGIN * density
        var top = (height - tall) / 2f
        if (top < 0f) {
            top = min(room, height * .5f - (focus + BookSize.OVER) * scale)
            isCutBelow = true
            isCutAbove = top < 0f
        }
        own.y = top + tall / 2f
    }

    /** They lie loosely on the desk: one's own in front, the others in rows behind it, each with its label in sight. */
    private fun group(all: List<BookPose>) {
        val n = all.size - 1
        var share = 1f
        var front: Float
        var back: Float
        var across: Int
        var rows: Int
        do {
            front = min(min(height * .62f, width * .54f / RATIO), 400f * density) * share
            back = front * .8f
            across = max(1, ((width * .95f - back * RATIO) / (back * RATIO * APART)).toInt() + 1)
            rows = ceil(n / across.toFloat()).toInt()
            share -= .03f
        } while (front + rows * back * STRIP > height * .95f && share > .3f)
        val tall = front + rows * back * STRIP
        val top = (height - tall) / 2f + rows * back * STRIP
        all[0].run {
            scale = front / BookSize.HEIGHT
            x = width / 2f
            y = top + front / 2f
            turn = -3.5f
            tilt = LYING
        }
        for (i in 0 until n) {
            val row = i / across
            val here = if (row == rows - 1) n - row * across else across
            // beside each other as loosely as there is room
            val step = if (here == 1) 0f else min(back * RATIO * 1.16f, (width * .95f - back * RATIO) / (here - 1))
            val single = if (here == 1 && rows == 1) back * RATIO * .5f else 0f
            all[i + 1].run {
                scale = back / BookSize.HEIGHT
                x = width / 2f + (i - row * across - (here - 1) / 2f) * step + single + LOOSE_X[i % LOOSE_X.size] * back * .03f
                y = top - (row + 1) * back * STRIP + back / 2f + LOOSE_Y[i % LOOSE_Y.size] * back * .02f
                turn = LOOSE_TURN[i % LOOSE_TURN.size]
                tilt = LYING
            }
        }
    }

    /** Beside and below each other, as large as the room allows; rather beside each other when that is as large. */
    private fun rows(all: List<BookPose>) {
        val free = Best(0, 0f, 0f, 0f)
        fun look(pitch: Float, atLeast: Float) {
            for (across in 1..all.size) {
                val rows = ceil(all.size / across.toFloat())
                val wide = width * .94f / (across + (across - 1) * GAP)
                val high = height * .94f / (1f + (rows - 1f) * pitch)
                val book = min(min(wide, high * RATIO), 236f * density)
                if (book > max(free.book + .5f, atLeast) || book > max(free.book * .985f, atLeast) && rows < free.rows) {
                    free.across = across
                    free.rows = rows
                    free.book = book
                    free.pitch = pitch
                }
            }
        }
        look(1f + GAP * RATIO, 0f)
        // Before the titles get too small to read, a row covers the lower halves of the one behind it.
        if (free.book < SMALL_BOOK * density) look(.56f, free.book * 1.15f)
        val high = free.book / RATIO
        val rows = ceil(all.size / free.across.toFloat()).toInt()
        val top = (height - high * (1f + (rows - 1) * free.pitch)) / 2f
        all.forEachIndexed { i, book ->
            val row = i / free.across
            val here = min(free.across, all.size - row * free.across)
            book.scale = high / BookSize.HEIGHT
            book.x = width / 2f + (i - row * free.across - (here - 1) / 2f) * free.book * (1f + GAP)
            book.y = top + high / 2f + row * high * free.pitch
            book.tilt = NEAT
        }
    }

    private class Best(var across: Int, var rows: Float, var book: Float, var pitch: Float)

    private companion object {
        const val RATIO = BookSize.WIDTH / BookSize.HEIGHT

        /** Not smaller than this while one writes on it, not larger than this at all (dp, dp per pt). */
        const val LEAST_BOOK = 214f
        const val LEAST_PAGE = 300f
        const val MOST = 1.04f
        const val MARGIN = 10f
        const val SMALL_BOOK = 104f

        const val LYING = 22f
        const val NEAT = 18f

        /** How close they lie beside each other at least, and how much of one is seen above the row before it. */
        const val APART = .92f
        const val STRIP = .5f
        const val GAP = .12f

        val LOOSE_TURN = floatArrayOf(4f, -5.5f, 2.5f, -2f, 6f, -4f, 1.5f)
        val LOOSE_X = floatArrayOf(.4f, -.6f, .8f, -.2f, -1f)
        val LOOSE_Y = floatArrayOf(-.6f, .7f, .1f, -1f, .5f, .9f, -.3f)
    }
}
