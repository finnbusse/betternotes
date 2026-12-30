package de.finnbusse.betternotes.feature.news.tryout

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.news.FilmStrips
import de.finnbusse.betternotes.feature.news.stage.Pictures
import de.finnbusse.betternotes.feature.news.stage.Words
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a finger does to the things one can try, without a window. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w384dp-h832dp-port-mdpi")
class TrialsTest {
    private val glow by lazy {
        val pictures = Pictures(ApplicationProvider.getApplicationContext(), FilmStrips.dark, Glow.unitOf(384f, 316f, 1f))
        Glow(pictures, 384f, 316f, 1f)
    }

    private fun <T : Trial> T.ready(): T = apply {
        fit(glow.wide / 2f, glow.high / 2f)
        prepare(glow)
        begin()
        advance(2f)
    }

    /** A line through [n] points of something. */
    private fun line(n: Int = 90, at: (Float) -> Pair<Float, Float>) = Ink().also { ink ->
        for (i in 0 until n) at(i / (n - 1f)).let { (x, y) -> ink.add(x, y) }
    }

    /** A round as a hand draws it: neither round nor quite closed. */
    private fun round(x: Float, y: Float, r: Float) = line { u ->
        val a = -1.6f + 6.1f * u
        val far = r * (1f + .06f * sin(2f * a) - .05f * u)
        x + far * cos(a) to y + far * sin(a)
    }

    @Test
    fun aRoundBecomesTheCircleBetweenTheLines() {
        val figure = checkNotNull(Figure.of(round(6f, -5f, 91f), 32f, 96f))
        assertTrue(figure.isRound)
        assertEquals(listOf(0f, 0f, 96f, 96f), listOf(figure.x, figure.y, figure.halfWide, figure.halfHigh))
        val points = FloatArray(2 * 64)
        figure.outline(64, 0f, true, points)
        for (i in 0 until 64) assertEquals(96f, hypot(points[2 * i], points[2 * i + 1]), .01f)
    }

    @Test
    fun aSmallRoundLiesOnTheSquaresWithAllItsSides() {
        val figure = checkNotNull(Figure.of(round(-60f, 37f, 45f), 32f, 96f))
        for (side in listOf(figure.x - figure.halfWide, figure.x + figure.halfWide, figure.y - figure.halfHigh, figure.y + figure.halfHigh)) {
            assertEquals("$side lies on a line", 0f, abs(side / 32f - Math.round(side / 32f)), .001f)
        }
    }

    @Test
    fun aSquareBecomesARectangleAndAnythingElseNothing() {
        val corners = listOf(-60f to -61f, 63f to -58f, 60f to 63f, -62f to 59f, -58f to -55f)
        val square = line(120) { u ->
            val i = (u * 4).toInt().coerceAtMost(3)
            val w = u * 4 - i
            corners[i].first + (corners[i + 1].first - corners[i].first) * w to corners[i].second + (corners[i + 1].second - corners[i].second) * w
        }
        assertEquals(false, Figure.of(square, 32f, 96f)?.isRound)
        assertNull("a stroke", Figure.of(line { -90f + 180f * it to 4f * sin(9f * it) }, 32f, 96f))
        assertNull("a half round", Figure.of(line { 90f * cos(PI.toFloat() * it) to 90f * sin(PI.toFloat() * it) }, 32f, 96f))
        assertNull("an eight", Figure.of(line { 80f * sin(4f * PI.toFloat() * it) to 90f * sin(2f * PI.toFloat() * it) }, 32f, 96f))
        assertNull("a dot", Figure.of(line { it to it }, 32f, 96f))
    }

    @Test
    fun aPulledCornerTakesLengthAndAngleAlong() {
        val trial = Changing().ready()
        var caught = 0
        trial.onCatch = { caught++ }
        val before = trial.length(2, 0)
        trial.down(-90f, -30f)
        trial.move(6f + 3f, -62f + 1f)
        // it was taken a little beside the corner, and the crossing at (0, -64) catches it
        assertEquals(listOf(0f, -64f), trial.corners.drop(4))
        trial.up()
        assertEquals(90f, trial.angle(2), .01f)
        assertEquals(hypot(2f, 2f), trial.length(2, 0), .001f)
        assertTrue(before < trial.length(2, 0))
        assertEquals(1, caught)
    }

    @Test
    fun theSliderSetsTheNumberAndCatchesAtHalves() {
        val trial = Sliding().ready()
        val y = trial.halfHigh - 42f
        var caught = 0
        trial.onCatch = { caught++ }
        trial.down(2f, y)
        trial.move(500f, y)
        assertEquals(2f, trial.a, 0f)
        trial.move(41f, y)
        assertEquals("one is caught a little beside it", 1f, trial.a, 0f)
        trial.move(55f, y)
        assertTrue("${trial.a}", trial.a > 1.05f && trial.a < 1.45f)
        trial.move(-500f, y)
        assertEquals(-1f, trial.a, 0f)
        trial.up()
        assertEquals(3, caught)
    }

    @Test
    fun aTapTakesTheColourAndAPullTheDistance() {
        val trial = Papering().ready()
        trial.down(90f, trial.halfHigh - 44f)
        trial.up()
        assertEquals(4, trial.chosen)
        assertEquals(5f, trial.distance, 0f)
        // the crossing one pulls at is the fourth to the right and the third down
        val x = -trial.halfWide + 36f + 4 * 32f
        val y = -trial.halfHigh + 14f + 3 * 32f
        assertTrue(trial.isMine(x, y))
        trial.down(x, y)
        trial.move(x + 4 * 2.6f * 6.4f, y + 3 * 2.6f * 6.4f)
        trial.up()
        assertEquals("it goes in steps", 7.5f, trial.distance, 0f)
        assertEquals("the colour stays", 4, trial.chosen)
    }

    @Test
    fun onlyAScribbleErases() {
        val scribble = line(200) { u -> -110f + 220f * u to 25f * sin(40f * u) }
        assertTrue(Scribbling.isScribble(scribble, 220f))
        assertFalse("too short", Scribbling.isScribble(line(200) { u -> -110f + 60f * u to 25f * sin(40f * u) }, 220f))
        assertFalse("a stroke through it", Scribbling.isScribble(line { -110f + 220f * it to 3f }, 220f))
        assertFalse("a dot", Scribbling.isScribble(line(1) { 0f to 0f }, 220f))
    }

    /** What begins on the thing is its own; below the button that closes the window and at the rim one goes on to the next step. */
    @Test
    fun aTouchBesideTheThingIsNotTaken() {
        for (id in Tryouts.ids) {
            val trial = checkNotNull(Tryouts.of(id)).ready()
            val player = Player(trial)
            val x = trial.halfWide
            val y = trial.halfHigh
            for ((atX, atY) in listOf(-x + 40f to -y + 40f, x - 12f to -y + 12f, x - 12f to 0f, -x + 8f to y - 20f)) {
                assertFalse("$id at $atX, $atY", player.down(atX, atY))
            }
            assertTrue("$id is still shown", player.isShowing)
            var isThere = false
            for (i in -20..20) for (k in -20..20) isThere = isThere || trial.isMine(i * x / 20f, k * y / 20f)
            assertTrue("$id can be touched", isThere)
        }
    }

    /** The hand shows it, a light answers, and then nothing has to be drawn until somebody comes. */
    @Test
    fun everyOneComesToRest() {
        for (id in Tryouts.ids) {
            val place = Place(glow, Words("Jetzt du"))
            place.show(checkNotNull(Tryouts.of(id)).ready(), isStill = false)
            var t = 0f
            while (place.isMoving && t < 20f) {
                place.advance(Player.STEP)
                t += Player.STEP
            }
            assertTrue("$id moves for $t s", t in 3f..12f)
            place.showAgain()
            assertTrue(place.isMoving && place.player?.isShowing == true)
        }
    }

    /** All of them without movement in the rooms of a phone and of a tablet (`tryouts_*.png`). */
    @Test
    fun stills() {
        val script = listOf("still")
        fun all(w: Int, h: Int, light: Boolean = false) = Tryouts.ids.flatMap {
            TryoutStrips.moments(ApplicationProvider.getApplicationContext(), it, w, h, 1f, if (light) FilmStrips.light else FilmStrips.dark, script)
        }
        FilmStrips.save("tryouts_phone", all(384, 316), 3, 1f)
        FilmStrips.save("tryouts_beside", all(440, 480, light = true), 3, 1f)
        FilmStrips.save("tryouts_upright", all(560, 300), 3, 1f)
    }

    /** Everyone in the hand of the one who tries it, under the finger and after it (`tryouts_touched.png`). */
    @Test
    fun touched() {
        val scripts = mapOf(
            "einrasten" to "6 down:-60:-64 to:66:-60 to:62:66 to:-66:60 to:-58:-40 0 to:-60:-58 up 1.2",
            "aendern" to "6 down:0:-64 to:80:-104 0.1 up 0.4",
            "regler" to "6 down:39:129 to:-85:131 0 up 0.3",
            "anpassen" to "6 down:46:128 up 0.4 down:19:-14 to:58:15 0.2 up",
            "kritzeln" to "7.5 down:-85:12 to:-70:-22 to:-45:20 to:-25:-24 to:0:18 to:20:-24 to:45:20 to:65:-24 to:88:16 0 up 0.4",
        )
        assertEquals(Tryouts.ids, scripts.keys)
        val moments = scripts.flatMap { (id, script) ->
            TryoutStrips.moments(ApplicationProvider.getApplicationContext(), id, 384, 316, 1f, FilmStrips.dark, script.split(" ")).drop(1)
        }
        assertEquals(10, moments.size)
        FilmStrips.save("tryouts_touched", moments, 4, 1f)
    }
}
