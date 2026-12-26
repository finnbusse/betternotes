package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Crosses, tangents and gaps while the value of a letter runs, as the engine reckons them. */
@RunWith(AndroidJUnit4::class)
class PullPlacesTest {
    private fun text(vararg lines: String, let: String = "let k 3", range: String = "101.52 187.16 307.04 412.85") = """
        origin 200 300
        ticks 28.3465 28.3465
        units 1 1
        area $range
        $let
        axes ff1f1f1f 0.95
    """.trimIndent() + "\n" + lines.joinToString("\n") + "\nslider ff1f1f1f 1.9 k -3 3 1 420.0 240.0\n"

    private val cubic = arrayOf(
        "graph ff1b4fd8 1.9 solid x^(3)-k*x",
        "derivative ff1b4fd8 1.4 dashed x^(3)-k*x",
        "mark ff1b4fd8 1.1 -1; x^(3)-k*x",
        "mark ff1b4fd8 1.1 1; x^(3)-k*x",
        "mark ff1b4fd8 1.1 0.5; x^(3)-k*x",
        "name ff1b4fd8 f x^(3)-k*x",
    )

    private fun read(text: String) = PlotText.read(text, 'k', NativeEngine::plotLetters, PullPlaces.read(text, 'k'))!!
    private fun PlotText.at(value: Double) = whole(start.copy(value = Exact.of(value))).lines()
    private fun List<String>.marks() = filter { it.startsWith("mark") }.map { it.split(' ')[3].removeSuffix(";").toDouble() }
    private fun List<String>.kept() = firstOrNull { it.startsWith("keep ") }?.substringAfter(' ')

    @Test
    fun whatNobodyPulledIsHandedBackLetterByLetter() {
        for (t in listOf(text(*cubic), text(*cubic) + "without x 3\nkeep T9@0\n")) read(t).run {
            // a word for something that is there or was rubbed out is dropped
            assertEquals(t.replace("keep T9@0\n", ""), whole(start))
        }
    }

    @Test
    fun aCrossGoesWithItsPlaceAndOneOnAnOrdinaryPointStays() {
        val t = read(text(*cubic))
        for (k in listOf(2.7, 2.0, 1.2)) {
            val (high, low, plain) = t.at(k).marks()
            assertEquals(-Math.sqrt(k / 3), high, 1e-6)
            assertEquals(Math.sqrt(k / 3), low, 1e-6)
            assertEquals(0.5, plain, 0.0)
            assertEquals(null, t.at(k).kept())
        }
        val moving = t.moving(t.start.copy(value = Exact.of(2.7)))!!.lines()
        assertEquals(-Math.sqrt(0.9), moving.marks()[0], 1e-6)
        val still = t.still(t.start.copy(value = Exact.of(2.7))).lines()
        assertTrue("writing gives way to it where it is", still.any { it.startsWith("avoid-mark -0.94868") })
    }

    @Test
    fun aCrossWhosePlaceIsGoneIsAWordAndComesBackDaysLater() {
        val t = read(text(*cubic))
        t.at(1.0)
        val gone = t.at(-1.0)
        assertEquals("only the plain one", listOf(0.5), gone.marks())
        assertEquals("h1@0 t1@0", gone.kept())
        // the same pull goes on
        assertEquals(Math.sqrt(0.5 / 3), t.at(0.5).marks()[1], 1e-6)
        // another one, days later, begins with what the ink says
        val later = read(gone.joinToString("\n"))
        val back = later.at(3.0)
        assertEquals(setOf(-1.0, 1.0, 0.5), back.marks().toSet())
        assertEquals(null, back.kept())
        assertTrue("as crosses are drawn", back.contains("mark ff1b4fd8 1.1 -1; x^(3)-k*x"))
        val moving = later.moving(later.start.copy(value = Exact.of(3)))!!.lines()
        assertEquals("while it is pulled too", 3, moving.marks().size)
    }

    @Test
    fun aCrossingGoesAlongWhenOnlyTheOtherCurveMoves() {
        val t = read(text("graph ff1b4fd8 1.9 solid x^(2)-3", "graph ffc62828 1.9 solid k*x", "mark ff1b4fd8 1.1 -0.7912878474779199; x^(2)-3", let = "let k 3"))
        val x = t.at(1.0).marks().single()
        assertEquals((1 - Math.sqrt(13.0)) / 2, x, 1e-6)
        assertEquals("it is drawn with what moves", 1, t.moving(t.start)!!.lines().marks().size)
        assertEquals(0, t.still(t.start).lines().marks().size)
    }

    @Test
    fun aTangentWhereTheCurveHasNoneIsAWordAndComesBack() {
        val t = read(text("graph ff1b4fd8 1.9 solid sqrt(x+k)", "tangent ff1b4fd8 0.9 solid -1.5; sqrt(x+k)"))
        assertTrue(t.at(2.0).any { it.startsWith("tangent") })
        val gone = t.at(1.0)
        assertFalse(gone.any { it.startsWith("tangent") })
        assertEquals("T-1.5@0", gone.kept())
        val back = read(gone.joinToString("\n")).at(2.0)
        assertTrue(back.contains("tangent ff1b4fd8 0.9 solid -1.5; sqrt(x+k)"))
        assertEquals(null, back.kept())
    }

    @Test
    fun aGapWhereNoCurveIsNowIsAWordAndMissingAgainWhenTheCurveComesBack() {
        val t = read(text("graph ff1b4fd8 1.9 solid sqrt(x+k)", "gap -2.5 -1.5"))
        val gone = t.at(1.0)
        assertEquals("g-2.5,-1.5@0", gone.kept())
        // the engine finds no such gap in the ink then
        val ink = gone.filter { !it.startsWith("gap") }.joinToString("\n")
        val back = read(ink).at(3.0)
        assertTrue(back.toString(), back[back.indexOfFirst { it.startsWith("graph") } + 1] == "gap -2.5 -1.5")
        assertEquals(null, back.kept())
    }
}
