package de.finnbusse.betternotes.feature.news

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Picture
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import de.finnbusse.betternotes.feature.news.stage.Show
import de.finnbusse.betternotes.feature.news.stage.Writing
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

/** The films about new features, moment by moment. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w384dp-h832dp-port-xhdpi")
class FilmsTest {
    /** Every film in five moments: its beginning, its best one, and the way between. */
    @Test
    fun strips() {
        for (id in Scenes.ids) {
            val scene = Scenes.of(id)!!
            FilmStrips.strip("film_$id", scene, listOf(0f, .15f, .3f, .5f, .75f, 1f).map { it * scene.seconds }.plus(scene.still).sorted().take(6))
        }
    }

    /** A film that fails gives way to a calmer picture and says so only in the log. */
    @After
    fun noFilmFailed() = assertEquals(emptyList<String>(), ShadowLog.getLogsForTag("BnNews").orEmpty().map { "${it.msg}: ${it.throwable}" })

    /** The moment that says most in the rooms of a tablet, and in the light theme. */
    @Test
    fun rooms() {
        val stills = Scenes.ids.map { Scenes.of(it)!! }
        FilmStrips.save("films_beside", stills.map { FilmStrips.still(it, it.still, 440, 480, 1f) }, 4, 1f)
        FilmStrips.save("films_upright", stills.map { FilmStrips.still(it, it.still, 560, 300, 1f) }, 3, 1f)
        FilmStrips.save("films_light", stills.map { FilmStrips.still(it, it.still, density = 1.2f, colors = FilmStrips.light) }, 4, 1.2f)
    }

    @Test
    fun aFeatureWithoutAFilmHasItsIcon() {
        FilmStrips.strip("film_sign", Scenes.sign(R.drawable.ms_shapes), listOf(0f, 4f, 7.5f))
    }

    /** What stands on the pages is written with letters the hand has, in both languages. */
    @Test
    fun theHandKnowsAllItWrites() {
        for (language in listOf("de", "en")) {
            RuntimeEnvironment.setQualifiers("+$language")
            val context = ApplicationProvider.getApplicationContext<Context>()
            for (field in R.string::class.java.fields.filter { it.name.startsWith("film_") && !it.name.startsWith("film_print_") }) {
                val text = context.getString(field.getInt(null))
                assertTrue("${field.name} in $language: $text", Writing.knows(text))
            }
            assertTrue(Writing.knows(context.getString(R.string.welcome_first_notebook)))
        }
    }

    /** A name stands on the notebook as somebody wrote it, and never half or with a letter missing. */
    @Test
    fun theLabelCarriesTheNameOrThatOfTheNotebook() {
        val names = mapOf(
            "Ada" to "Ada", " Jörg " to "Jörg", "Ada Lovelace" to "Ada Lovelace", "Maximilian Mustermann" to "Maximilian",
            "" to "Heft", "   " to "Heft", "Δημήτρης" to "Heft", "Ada ❤" to "Ada", "Donaudampfschiff" to "Heft",
        )
        for ((name, label) in names) assertEquals(label, labelFor(name, "Heft"))
    }

    /**
     * From the end of a film to its beginning, from one film into the next and when the next comes before the last has arrived.
     * What only moves fast changes less the shorter the time between two frames is. A jump stays one. The edge of a page that is pulled
     * aside in a hurry needs the shortest steps to be told from it.
     */
    @Test
    fun nothingJumps() {
        var jumps = walk(1, null)
        for (parts in intArrayOf(2, 6, 32, 128)) if (jumps.isNotEmpty()) jumps = walk(parts, jumps.keys)
        assertTrue(jumps.toString(), jumps.isEmpty())
    }

    /**
     * Where a page or another surface hides the ground before and after a change, it does so all the while: from the end of every film
     * to its beginning and to the next one. Only between pages that move the ground may be seen for a moment, which is little of it all.
     */
    @Test
    fun theGroundDoesNotShineThroughAChange() {
        val scenes = Scenes.ids.map { it to Scenes.of(it)!! }
        val bare = scenes.flatMapIndexed { i, (name, scene) ->
            listOf(name to scene, scenes[(i + 1) % scenes.size]).mapNotNull { (to, other) ->
                val most = shining(scene, other)
                if (most > SHINES) "$name to $to: ${(100 * most).toInt()} %" else null
            }
        }
        assertTrue(bare.joinToString("\n"), bare.isEmpty())
    }

    /**
     * How much of the picture, 0..1, is at most the ground where that is hidden before and after the change from the end of [scene] to
     * [other]. All is drawn on a black and on a white ground, and what differs is the ground.
     */
    private fun shining(scene: Scene, other: Scene): Float {
        val stages = intArrayOf(Color.BLACK, Color.WHITE).map { FilmStrips.stage(120, 103, 1f, ground = intArrayOf(it)) }
        for ((show, _) in stages) {
            show.begin(scene, scene.seconds)
            if (other !== scene) show.turnTo(other)
        }
        val drawn = stages.map { (_, px) -> IntArray(px.width * px.height) }
        fun ground(): IntArray {
            stages.forEachIndexed { i, (show, px) ->
                show.draw(Canvas(px))
                px.getPixels(drawn[i], 0, px.width, 0, 0, px.width, px.height)
            }
            return IntArray(drawn[0].size) { (drawn[1][it] shr 8 and 255) - (drawn[0][it] shr 8 and 255) }
        }
        val seen = mutableListOf(ground())
        if (other === scene) for ((show, _) in stages) show.advance(Show.REST)
        while (stages[0].first.isTurning) {
            seen += ground()
            for ((show, _) in stages) show.advance(1 / 30f)
        }
        assertTrue("no change was seen", seen.size > 1)
        seen += ground()
        val hidden = drawn[0].indices.filter { seen.first()[it] < 5 && seen.last()[it] < 5 }
        return seen.maxOf { now -> hidden.sumOf { now[it] } } / (255f * drawn[0].size)
    }

    /** All films one after the other in steps of 1/30 s, or only [some] of the steps, in so many [parts]: in which of them a field changes by too much at once. */
    private fun walk(parts: Int, some: Set<String>?): Map<String, Float> {
        val all = some == null
        val scenes = Scenes.ids.map { it to Scenes.of(it)!! } + ("sign" to Scenes.sign(R.drawable.ms_shapes))
        // In a small picture a line is thinner than a pixel and goes from one row to the next all at once. A close look sees it move.
        val (show, px) = FilmStrips.stage(120, 103, if (all) 1f else CLOSE)
        val canvas = Canvas(px)
        show.begin(scenes[0].second)
        show.draw(canvas)
        val before = FloatArray(FIELDS * FIELDS)
        val now = FloatArray(FIELDS * FIELDS)
        brightness(px, before)
        val changes = LinkedHashMap<String, Float>()
        fun run(name: String, seconds: Float) {
            for (step in 0 until (seconds * 30).toInt()) {
                val key = "$name at ${step / 30f} s"
                if (some != null && key !in some) {
                    show.advance(1 / 30f)
                    continue
                }
                if (!all) {
                    show.draw(canvas)
                    brightness(px, before)
                }
                var most = 0f
                repeat(parts) {
                    show.advance(1 / 30f / parts)
                    show.draw(canvas)
                    brightness(px, now)
                    for (i in now.indices) most = max(most, abs(now[i] - before[i]))
                    now.copyInto(before)
                }
                if (most > MOST) changes[key] = most
            }
        }
        for ((name, scene) in scenes) {
            show.turnTo(scene)
            run(name, scene.seconds + Show.REST + 2 * Show.TURN)
        }
        for ((name, scene) in scenes.reversed()) {
            show.turnTo(scene)
            run("quickly to $name", .3f)
        }
        return changes
    }

    /**
     * What the app itself has to do for a frame of a film, everything but filling the pixels, which the graphics chip does,
     * is no more than for drawing a few written pages of a notebook.
     */
    @Test
    fun aFrameIsCheap() {
        warmUpNativeGraphics()
        val lines = List(24) { Writing("The pen writes and the page keeps it", 20f, 40f + it * 25.5f, 22f) }
        val paper = PaperPainter()
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        val page = least { canvas ->
            canvas.scale(2.7f, 2.7f)
            paper.draw(canvas, PaperTemplate.RULED, 25.5f, Color.WHITE, 400f, 800f, 0f, 0f, 400f, 800f, 2.7f)
            for (line in lines) for (stroke in line.strokes) canvas.drawPath(stroke.whole, ink)
        }
        val dear = Scenes.ids.mapNotNull { id ->
            val scene = Scenes.of(id)!!
            val (show, _) = FilmStrips.stage(density = 2.8f)
            show.begin(scene, scene.still)
            val film = least { show.draw(it) }
            if (film > 3 * page) "$id: ${film / 1000} us, a page ${page / 1000} us" else null
        }
        assertTrue(dear.toString(), dear.isEmpty())
    }

    /** The least processor time (ns) it took of some times to say what [draw] draws: what else the machine does counts as little as possible. */
    private inline fun least(draw: (Canvas) -> Unit): Long {
        val clock = ManagementFactory.getThreadMXBean()
        val said = Picture()
        var least = Long.MAX_VALUE
        repeat(40) {
            val canvas = said.beginRecording(1080, 2160)
            val from = clock.currentThreadCpuTime
            draw(canvas)
            least = min(least, clock.currentThreadCpuTime - from)
            said.endRecording()
        }
        return least
    }

    /** How bright each of [FIELDS] x [FIELDS] fields is, 0..255. */
    private fun brightness(px: Bitmap, into: FloatArray) {
        val all = IntArray(px.width * px.height)
        px.getPixels(all, 0, px.width, 0, 0, px.width, px.height)
        into.fill(0f)
        val w = px.width / FIELDS
        val h = px.height / FIELDS
        for (y in 0 until h * FIELDS) for (x in 0 until w * FIELDS) {
            val c = all[y * px.width + x]
            into[y / h * FIELDS + x / w] += ((c shr 16 and 255) + (c shr 8 and 255) + (c and 255)) / 3f
        }
        for (i in into.indices) into[i] /= w * h
    }

    private companion object {
        const val FIELDS = 10

        /** Px per dp for a close look. */
        const val CLOSE = 2.5f

        /** So much of it may be seen where pages move apart. */
        const val SHINES = .08f

        /** Nobody sees a field change by this much of 255. */
        const val MOST = 12f
    }
}
