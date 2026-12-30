package de.finnbusse.betternotes.feature.editor.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import de.finnbusse.betternotes.feature.editor.chrome.PillRoom
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the measure of a line stands beside its end. */
class PlaceOutsideTest {
    private val room = PillRoom(Rect(0f, 0f, 1000f, 800f), emptyList(), Density(1f))
    private val pill = IntSize(140, 44)

    /** The pill beside an end of a line at the middle of the window that comes from [from] (radians, 0 is above). */
    private fun PlaceOutside.beside(from: Float, begins: Boolean = false): Rect {
        x = 500f
        y = 400f
        turnTo(atan2(-sin(from), -cos(from)), begins)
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
                assertTrue("at $i it covers the line: $at", !at.contains(Offset(px, py)))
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
