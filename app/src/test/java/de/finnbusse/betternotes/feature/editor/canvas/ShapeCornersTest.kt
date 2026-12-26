package de.finnbusse.betternotes.feature.editor.canvas

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import de.finnbusse.betternotes.feature.editor.chrome.PillRoom
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShapeCornersTest {
    private val line = floatArrayOf(100f, 100f, 300f, 100f)
    private val triangle = floatArrayOf(200f, 100f, 300f, 300f, 100f, 300f)

    private fun hit(points: FloatArray, x: Float, y: Float) = ShapeCorners.hit(points, x, y, reach = 24f, body = 24f)

    @Test
    fun theNearestCornerIsHeldAndTheLineElsewhere() {
        assertEquals(0, hit(line, 95f, 110f))
        assertEquals("beyond the end as well", 1, hit(line, 320f, 95f))
        assertEquals(ShapeCorners.BODY, hit(line, 200f, 120f))
        assertEquals(ShapeCorners.NONE, hit(line, 200f, 130f))
        assertEquals(ShapeCorners.NONE, hit(line, 330f, 100f))
    }

    @Test
    fun aSlantedLineLeavesTheRestOfItsBoxAlone() {
        val slanted = floatArrayOf(100f, 100f, 400f, 400f)
        assertEquals(ShapeCorners.BODY, hit(slanted, 250f, 262f))
        assertEquals("nothing says that this is the line", ShapeCorners.NONE, hit(slanted, 350f, 150f))
    }

    @Test
    fun aClosedShapeIsAlsoHeldInside() {
        assertEquals(1, hit(triangle, 290f, 310f))
        assertEquals(ShapeCorners.BODY, hit(triangle, 200f, 230f))
        assertEquals("beside its slanted side", ShapeCorners.NONE, hit(triangle, 110f, 150f))
        // a corner that points inwards
        val arrow = floatArrayOf(100f, 100f, 200f, 300f, 300f, 100f, 200f, 180f)
        assertEquals(3, hit(arrow, 200f, 190f))
        assertEquals("outside, between its two tips", ShapeCorners.NONE, ShapeCorners.hit(arrow, 200f, 110f, 10f, 10f))
    }

    @Test
    fun aShortLineCanStillBeMoved() {
        val short = floatArrayOf(100f, 100f, 130f, 100f)
        assertEquals(ShapeCorners.BODY, hit(short, 115f, 100f))
        assertEquals(ShapeCorners.BODY, hit(short, 110f, 106f))
        assertEquals(0, hit(short, 104f, 100f))
        assertEquals(1, hit(short, 140f, 108f))
        val nothing = floatArrayOf(100f, 100f, 100f, 100f)
        assertEquals("both ends at one place can be pulled apart", 0, hit(nothing, 104f, 100f))
    }

    @Test
    fun aLineSaysHowSteepItIsAndACornerItsAngle() {
        assertEquals(200f, ShapeCorners.side(line, 1, -1), 1e-3f)
        for ((x, y, angle) in listOf(Triple(300f, 100f, 0f), Triple(200f, 0f, 45f), Triple(0f, 200f, 45f), Triple(100f, 300f, 90f), Triple(0f, 100f, 0f))) {
            assertEquals("to $x, $y", angle, ShapeCorners.angle(floatArrayOf(100f, 100f, x, y), 1), 1e-3f)
        }
        val right = floatArrayOf(0f, 0f, 40f, 0f, 0f, 30f)
        assertEquals(90f, ShapeCorners.angle(right, 0), 1e-3f)
        assertEquals(36.87f, ShapeCorners.angle(right, 1), 0.01f)
        assertEquals(53.13f, ShapeCorners.angle(right, 2), 0.01f)
        assertEquals(50f, ShapeCorners.side(right, 1), 1e-3f)
        assertEquals(40f, ShapeCorners.side(right, 1, -1), 1e-3f)
        assertEquals("an end on the other one", 0f, ShapeCorners.angle(floatArrayOf(5f, 5f, 5f, 5f), 0), 0f)
    }

    @Test
    fun theStemOfTheTurningHandleEndsAtTheLine() {
        assertEquals("at the tip", 40f, ShapeCorners.wayTo(triangle, 200f, 60f, 0f, 1f), 1e-2f)
        assertEquals("in the middle of a side", 140f, ShapeCorners.wayTo(triangle, 150f, 60f, 0f, 1f), 1e-2f)
        assertTrue(ShapeCorners.wayTo(triangle, 400f, 60f, 0f, 1f).isNaN())
        assertTrue("it is not looked for behind", ShapeCorners.wayTo(triangle, 200f, 60f, 0f, -1f).isNaN())
    }

    // ------------------------------------------------------------------ where the pill stands

    private val room = PillRoom(Rect(0f, 0f, 1000f, 800f), emptyList(), Density(1f))
    private val pill = IntSize(140, 44)

    /** The pill beside an end of a line at the middle of the window that comes from [from] (radians, 0 is above). */
    private fun PlaceOutside.beside(from: Float, begins: Boolean = false): Rect {
        x = 500f
        y = 400f
        val points = floatArrayOf(500f, 400f, 500f + 300f * sin(from), 400f - 300f * cos(from))
        turnTo(ShapeCorners.outward(points, 0), begins)
        val at = at(pill, room)
        return Rect(at.x, at.y, at.x + pill.width, at.y + pill.height)
    }

    @Test
    fun thePillNeverCoversTheLineAndNeverLiesUnderTheHand() {
        val place = PlaceOutside(36f)
        var last: Rect? = null
        var jumps = 0
        for (i in 0..720) {
            val from = (i * PI / 360).toFloat()
            val at = place.beside(from, begins = i == 0)
            assertTrue("above the corner at $i: $at", at.bottom <= 400f - 20f)
            for (step in 0..300) {
                val px = 500f + step * sin(from)
                val py = 400f - step * cos(from)
                assertTrue("at $i it covers the line: $at", !at.contains(androidx.compose.ui.geometry.Offset(px, py)))
            }
            last?.let { if (hypot(at.left - it.left, at.top - it.top) > 12f) jumps++ }
            last = at
        }
        assertTrue("it goes along, and changes sides once in each round: $jumps", jumps <= 2)
    }

    @Test
    fun aHandThatTremblesBelowTheLineDoesNotThrowThePillFromSideToSide() {
        val place = PlaceOutside(36f)
        val first = place.beside(0.02f, begins = true)
        for (i in 0..20) {
            val at = place.beside(if (i % 2 == 0) -0.05f else 0.05f)
            assertTrue("$first, $at", (at.center.x > 500f) == (first.center.x > 500f))
        }
    }

    @Test
    fun atTheUpperEdgeItStepsAside() {
        val place = PlaceOutside(36f)
        place.x = 500f
        place.y = 40f
        place.turnTo(0.2f, begins = true)
        val at = place.at(pill, room)
        assertTrue("$at", at.y >= 0f && at.x >= 536f)
    }
}
