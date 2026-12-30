package de.finnbusse.betternotes.feature.news.stage

import android.graphics.BlurMaskFilter
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.annotation.StringRes
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.render.PaperPainter

/** A notebook of the library in a film: what it is called, the colour of its spine and what stands on its first page. */
internal class Book(@param:StringRes val title: Int, val mood: Mood, val paper: PaperTemplate, vararg val lines: Prop<Writing>)

/** The library as films show it: a wide shelf with the notebooks as cards in three columns, each a small page with its spine. */
internal object Shelf {
    /** A card shows its page this much smaller, so that a [Sheet] can come out of it and go back into it. */
    const val SMALL = .231f
    const val WIDE = Sheet.WIDTH * SMALL
    const val HIGH = Sheet.HEIGHT * SMALL
    private const val CORNER = 13f
    private const val LABEL = 38f
    private const val SPINE = 7f

    const val WIDTH = 480f
    const val HEIGHT = 580f

    /** The middle of card number [i], seen from the middle of the shelf. */
    fun x(i: Int): Float = (i % 3 - 1) * (WIDE + 22f)
    fun y(i: Int): Float = -HEIGHT / 2f + 92f + HIGH / 2f + (i / 3) * (HIGH + LABEL + 26f)

    /** The shelf with its [books]; the place of a null is empty. */
    fun shelf(@StringRes title: Int, books: List<Book?>) = Picture(WIDTH + 4f, HEIGHT + 4f, 34f, near = 1.4f) {
        surface(WIDTH, HEIGHT, 34f)
        text(string(title), x(0) - WIDE / 2f, -HEIGHT / 2f + 48f, 26f, weight = 650)
        books.forEachIndexed { i, book ->
            if (book == null) return@forEachIndexed
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.color = 0x50000000
            paint.maskFilter = BlurMaskFilter(5f, BlurMaskFilter.Blur.NORMAL)
            canvas.drawRoundRect(x(i) - WIDE / 2f, y(i) - HIGH / 2f + 4f, x(i) + WIDE / 2f, y(i) + HIGH / 2f + 4f, CORNER, CORNER, paint)
            paint.maskFilter = null
            book(book, x(i), y(i))
        }
    }

    /** One notebook by itself, its name below it. */
    fun card(book: Book, named: Boolean = true) = Picture(
        WIDE + 4f, HIGH + 4f + 2 * LABEL,
        outline = Path().apply { addRoundRect(-WIDE / 2f, -HIGH / 2f, WIDE / 2f, HIGH / 2f, CORNER, CORNER, Path.Direction.CW) },
    ) { book(book, 0f, 0f, named) }

    /** The card of [book] with its middle at ([x], [y]). */
    fun Painter.book(book: Book, x: Float, y: Float, named: Boolean = true) {
        paper(x, y, WIDE, HIGH, CORNER)
        canvas.save()
        canvas.translate(x, y)
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(-WIDE / 2f, -HIGH / 2f, WIDE / 2f, HIGH / 2f, CORNER, CORNER, Path.Direction.CW) })
        canvas.save()
        canvas.scale(SMALL, SMALL)
        canvas.translate(-Sheet.WIDTH / 2f, -Sheet.HEIGHT / 2f)
        PaperPainter().draw(canvas, book.paper, book.paper.defaultSpacing, -0x1, Sheet.WIDTH, Sheet.HEIGHT, 0f, 0f, Sheet.WIDTH, Sheet.HEIGHT, 1f)
        canvas.translate(Sheet.WIDTH / 2f, Sheet.HEIGHT / 2f)
        for (line in book.lines) write(line.make(this))
        canvas.restore()
        spine(book.mood)
        canvas.restore()
        if (named) text(string(book.title), -WIDE / 2f + 2f, HIGH / 2f + 18f, 14.5f, weight = 600)
        canvas.restore()
    }

    /** The back of a folder with its tab, as large as a card. What lies in it comes over it, and the [pocket] over that. */
    fun folder(mood: Mood) = Picture(WIDE + 4f, HIGH + 4f, outline = back) {
        paint.color = StageScope.between(mood.ink, Color.BLACK, if (colors.dark) .42f else .14f)
        canvas.drawPath(back, paint)
    }

    /** The front of a folder, [on] it what is written there. It lies [POCKET] below the middle of the folder. */
    fun pocket(mood: Mood, on: Painter.() -> Unit = {}) = Picture(WIDE + 4f, HIGH * .54f + 4f, CORNER, near = 1.6f) {
        front(mood, 0f)
        on()
    }

    const val POCKET = HIGH * .23f

    /** How notebooks stand in a folder: aside, up (in parts of a card) and their turn, the front one last. */
    val stands = arrayOf(floatArrayOf(-.03f, .02f, -4.2f), floatArrayOf(.035f, .07f, 3.2f), floatArrayOf(-.01f, .15f, -1.6f))

    /** They stand so much higher than the folder and are so much smaller than a card. */
    const val STAND = .14f
    const val IN_FOLDER = .8f

    /** A folder with what lies in it, its name below it. */
    fun folderCard(@StringRes title: Int, mood: Mood, vararg books: Book) = Picture(WIDE + 4f, HIGH + 4f + 2 * LABEL, outline = back) {
        paint.color = StageScope.between(mood.ink, Color.BLACK, if (colors.dark) .42f else .14f)
        canvas.drawPath(back, paint)
        books.forEachIndexed { i, book ->
            val stand = stands[i + stands.size - books.size]
            canvas.save()
            canvas.translate(stand[0] * WIDE, (stand[1] - STAND) * HIGH)
            canvas.rotate(stand[2])
            canvas.scale(IN_FOLDER, IN_FOLDER)
            book(book, 0f, 0f, named = false)
            canvas.restore()
        }
        front(mood, POCKET)
        text(string(title), -WIDE / 2f + 2f, HIGH / 2f + 18f, 14.5f, weight = 600)
    }

    private fun Painter.front(mood: Mood, y: Float) {
        round(0f, y, WIDE, HIGH * .54f, CORNER, StageScope.between(mood.ink, if (colors.dark) Color.BLACK else Color.WHITE, if (colors.dark) .2f else .14f))
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = 0x38FFFFFF
        canvas.drawRoundRect(-WIDE / 2f + .5f, y - HIGH * .27f + .5f, WIDE / 2f - .5f, y + HIGH * .27f - .5f, CORNER, CORNER, paint)
        paint.style = Paint.Style.FILL
    }

    private val back = Path().apply {
        val w = WIDE / 2f
        val h = HIGH / 2f
        moveTo(-w, -h + 9f)
        quadTo(-w, -h, -w + 9f, -h)
        lineTo(-w + .36f * WIDE, -h)
        cubicTo(-w + .41f * WIDE, -h, -w + .41f * WIDE, -h + .07f * HIGH, -w + .46f * WIDE, -h + .07f * HIGH)
        lineTo(w - CORNER, -h + .07f * HIGH)
        quadTo(w, -h + .07f * HIGH, w, -h + .07f * HIGH + CORNER)
        lineTo(w, h - CORNER)
        quadTo(w, h, w - CORNER, h)
        lineTo(-w + CORNER, h)
        quadTo(-w, h, -w, h - CORNER)
        close()
    }

    private fun Painter.spine(mood: Mood) = round(-WIDE / 2f + SPINE / 2f, 0f, SPINE, HIGH, 0f, mood.ink)
}

/** Handwriting as part of a picture. */
internal fun Painter.write(writing: Writing) {
    paint.shader = null
    paint.style = Paint.Style.FILL
    paint.color = when (writing.color) {
        0 -> StageScope.INK
        Pencil.COLOURED -> colors.light.ink
        else -> writing.color
    }
    for (stroke in writing.strokes) canvas.drawPath(stroke.whole, paint)
}

/** The notebooks that lie in the library of the films. */
internal object Books {
    private const val LEFT = -Sheet.WIDTH / 2f + 48f

    /** A first page: its title in the first of [rows], the rest below it. */
    private fun book(@StringRes title: Int, mood: Mood, paper: PaperTemplate, @StringRes heading: Int, vararg rows: Prop<Writing>) =
        Book(title, mood, paper, hand(heading, LEFT, row(0), 64f), *rows)

    /** Where row number [i] of a first page stands. */
    private fun row(i: Int) = -Sheet.HEIGHT / 2f + 122f + 88f * i

    private fun small(text: String, i: Int, size: Float = 54f) = hand(text, LEFT, row(i), size)
    private fun small(@StringRes text: Int, i: Int, size: Float = 54f) = hand(text, LEFT, row(i), size)

    val biology = book(R.string.film_biology, Mood.PINE, PaperTemplate.RULED, R.string.film_breathing, small("C₆H₁₂O₆ + 6 O₂", 1), small(R.string.film_nucleus, 2))
    val maths = book(R.string.film_maths, Mood.NIGHT, PaperTemplate.GRID, R.string.film_parabolas, small("f(x) = x² - 3", 1), small("f(2) = 1", 2))
    val physics = book(R.string.film_physics, Mood.CLAY, PaperTemplate.GRID, R.string.film_forces, small("F = m · a", 1), small("m = 4 kg", 2))
    val history = book(R.string.film_history, Mood.DAWN, PaperTemplate.RULED, R.string.film_weimar, small(R.string.film_weimar_1919, 1, 48f), small(R.string.film_weimar_1923, 2, 48f))
    val english = Book(R.string.film_english, Mood.PLUM, PaperTemplate.RULED, small("Macbeth", 0, 64f), small("Act 1, Scene 3", 1), small("What are these?", 2))
    val chemistry = book(R.string.film_chemistry, Mood.SEA, PaperTemplate.GRID, R.string.film_water, small("2 H₂ + O₂ = 2 H₂O", 1, 48f))

    /** All of them in their order. */
    val all = listOf(biology, maths, physics, history, english, chemistry)
}
