package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.chrome.MeasureSign
import de.finnbusse.betternotes.feature.editor.chrome.PlaceAlong
import com.sun.management.ThreadMXBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The set square as a guest of the page: the switch, the cross, the hand, lines along its edges, and what it costs. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de")
class SetSquareTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun start() {
        warmUpNativeGraphics()
        Locale.setDefault(Locale.GERMANY)
    }

    private fun desk(zoom: Float = 0.8f, density: Float = 2f) = SetSquareDesk.tablet(folder.root, zoom, density = density)

    private fun SetSquareDesk.zero() = Pair(left + square.pose[0] * scale, top + square.pose[1] * scale)

    /** px of a point of the glass in mm. */
    private fun SetSquareDesk.glass(x: Float, y: Float): Pair<Float, Float> = zero().let { (zx, zy) -> on(zx, zy, square.pose[2], x, y) }

    private fun SetSquareDesk.turnAndLetGo(by: Float) {
        turn(by, -57f, 12f, 57f, 12f)
        val p = glass(-57f, 12f)
        letGo(p.first, p.second)
        settle()
    }

    private fun SetSquareDesk.picture() = CallsCanvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)).also { guests.draw(it); guests.drawWithInk(it) }

    // ---------------------------------------------------------------- coming and going

    /** On a phone that lies the glass is higher than what the bars leave: its tip is behind them, and the cross is not. */
    @Test
    fun theCrossIsWhereItCanBeTouched() = SetSquareDesk.lying(folder.root).use { d ->
        val chrome = SetSquareDesk.chromeLying(2f)
        d.squares.set(true, chrome)
        d.settle()
        val usual = d.glass(0f, SetSquareShape.CROSS_MM)
        assertTrue("between the ring and the tip it would be behind a bar", chrome.any { it.contains(Offset(usual.first, usual.second)) })
        val cross = checkNotNull(d.square.spoken?.cross)
        assertTrue("$cross", chrome.none(cross::overlaps) && cross.top >= 0f && cross.bottom <= d.height)
        val (x, y) = d.glass(SetSquareShape.INNER_CROSS_X_MM, SetSquareShape.INNER_CROSS_Y_MM)
        assertEquals(x, cross.center.x, .1f)
        assertEquals(y, cross.center.y, .1f)

        // it stays there, turned and moved, and nothing is where it is not
        d.turnAndLetGo(30f)
        val (tx, ty) = d.glass(SetSquareShape.INNER_CROSS_X_MM, SetSquareShape.INNER_CROSS_Y_MM)
        assertEquals(tx, checkNotNull(d.square.spoken?.cross).center.x, .1f)
        assertEquals(ty, checkNotNull(d.square.spoken?.cross).center.y, .1f)
        val (ux, uy) = d.glass(0f, SetSquareShape.CROSS_MM)
        d.guests.claim(ux, uy, PointerKind.FINGER)
        d.guests.end(ux, uy, 0f, 0f, tap = true, cancelled = false)
        assertTrue(d.squares.isOn)
        assertTrue(d.guests.claim(tx, ty, PointerKind.FINGER))
        d.guests.end(tx, ty, 0f, 0f, tap = true, cancelled = false)
        assertFalse(d.squares.isOn)
        d.settle()

        // with nothing in its way it stands where one knows it
        d.squares.set(true)
        d.settle()
        val (cx, cy) = d.glass(0f, SetSquareShape.CROSS_MM)
        assertEquals(cx, checkNotNull(d.square.spoken?.cross).center.x, .1f)
        assertEquals(cy, checkNotNull(d.square.spoken?.cross).center.y, .1f)
    }

    @Test
    fun theSwitchLaysItWhereNothingIsWritten() = desk(1f).use { d ->
        d.write("slope", "text", "slope")
        assertFalse(d.squares.isOn)
        d.squares.set(true, SetSquareDesk.chrome(2f))
        assertTrue("the switch says so at once", d.squares.isOn)
        val frames = d.settle()
        assertTrue("$frames frames", frames in 20..120)
        assertEquals(d.gridX(25), d.zero().first, 0.1f)
        assertEquals(d.gridY(18), d.zero().second, 0.1f)
        assertEquals("the haptic belongs to the switch", 0, d.felt.size)
        assertEquals(0, d.square.spoken?.degrees)

        d.squares.set(false)
        assertFalse(d.squares.isOn)
        assertNull(d.squares.square)
        assertFalse("it still fades", d.guests.isEmpty)
        assertFalse("nobody takes hold of it any more", d.guests.claim(d.gridX(25), d.gridY(16), PointerKind.FINGER))
        d.settle()
        assertTrue(d.guests.isEmpty)
        assertEquals(0, d.felt.size)

        // off again before it has found its place
        d.squares.set(true)
        d.squares.set(false)
        d.squares.set(true)
        d.settle()
        assertNotNull(d.squares.square)
        assertTrue(d.squares.isOn)
    }

    @Test
    fun aPageThatIsGoneTakesItAlong() = desk().use { d ->
        d.squares.set(true)
        d.settle()
        d.guests.onPageGone("another")
        assertTrue(d.squares.isOn)
        d.guests.onPageGone("p")
        assertTrue(d.guests.isEmpty)
        assertFalse(d.squares.isOn)
        assertNull(d.squares.square)
        // the page goes while a place is being looked for
        d.there = false
        d.squares.set(true)
        assertFalse(d.squares.isOn)
        assertTrue(d.guests.isEmpty)
    }

    @Test
    fun theCrossPutsItAway() = desk().use { d ->
        d.lay(1280f, 900f)
        val (x, y) = d.glass(0f, SetSquareShape.CROSS_MM)
        // 20 dp beside its middle still counts
        assertTrue(d.guests.claim(x + 40f, y - 40f, PointerKind.FINGER))
        d.guests.end(x + 40f, y - 40f, 0f, 0f, tap = true, cancelled = false)
        assertEquals(listOf(Tick.OFF), d.felt)
        assertFalse(d.squares.isOn)
        d.settle()
        assertTrue(d.guests.isEmpty)

        // a tap anywhere else does nothing, and a finger that begins on the cross can move it
        d.lay(1280f, 900f)
        val (gx, gy) = d.glass(20f, 20f)
        d.guests.claim(gx, gy, PointerKind.FINGER)
        d.guests.end(gx, gy, 0f, 0f, tap = true, cancelled = false)
        d.guests.claim(x, y, PointerKind.FINGER)
        d.guests.move(x + 100f, y)
        d.guests.end(x + 100f, y, 0f, 0f, tap = false, cancelled = false)
        d.settle()
        assertTrue(d.squares.isOn)
        assertEquals(1380f, d.zero().first, 0.1f)
    }

    @Test
    fun onlyAFingerWithoutThePenTakesHoldOfIt() = desk().use { d ->
        d.lay(1280f, 900f)
        val (x, y) = d.glass(-30f, 20f)
        for (kind in listOf(PointerKind.STYLUS, PointerKind.ERASER, PointerKind.PALM, PointerKind.MOUSE)) assertFalse("$kind", d.guests.claim(x, y, kind))
        d.penNear = true
        assertFalse("the hand that writes", d.guests.claim(x, y, PointerKind.FINGER))
        d.penNear = false
        assertTrue(d.guests.claim(x, y, PointerKind.FINGER))
        d.guests.end(x, y, 0f, 0f, tap = false, cancelled = true)
        // the triangle and nothing beside it
        for ((mx, my, hit) in listOf(Triple(-79f, 0.5f, true), Triple(0f, 79f, true), Triple(-60f, 25f, false), Triple(0f, -1f, false), Triple(40f, 39f, true), Triple(40f, 41f, false))) {
            val p = d.glass(mx, my)
            assertEquals("$mx, $my", hit, d.guests.claim(p.first, p.second, PointerKind.FINGER))
            if (hit) d.guests.end(p.first, p.second, 0f, 0f, tap = true, cancelled = false)
        }
    }

    @Test
    fun whileItIsSmallItCanBeTakenBesideItsEdge() = desk(0.25f).use { d ->
        d.lay(1280f, 600f)
        val (x, y) = d.glass(0f, 0f)
        assertTrue("7 dp below", d.guests.claim(x, y + 14f, PointerKind.FINGER))
        d.guests.end(x, y, 0f, 0f, tap = true, cancelled = false)
        assertFalse("9 dp below", d.guests.claim(x, y + 18f, PointerKind.FINGER))
    }

    @Test
    fun pushingItOffThePageIsFeltOnce() = desk().use { d ->
        d.lay(1280f, 900f)
        val (x, y) = d.glass(-30f, 20f)
        d.guests.claim(x, y, PointerKind.FINGER)
        for (i in 1..110) {
            d.guests.move(x + 10f * i, y)
            d.frame()
        }
        assertEquals(1, d.felt.count { it == Tick.THRESHOLD })
        d.guests.end(x + 1100f, y, 1000f, 0f, tap = false, cancelled = false)
        assertFalse(d.squares.isOn)
        d.settle()
        assertTrue(d.guests.isEmpty)
        assertEquals("no other haptic for going", 1, d.felt.count { it == Tick.THRESHOLD || it == Tick.OFF })
    }

    // ---------------------------------------------------------------- the pill and TalkBack

    @Test
    fun thePillSaysTheAngle() = desk().use { d ->
        d.lay(1280f, 900f)
        d.turn(37.3f, -57f, 12f, 57f, 12f)
        assertTrue(d.pill.isShown)
        assertEquals("37°", d.pill.text)
        assertNull(d.pill.sign)
        assertEquals("it is not said while it is turned", 0, d.square.spoken?.degrees)
        repeat(60) { d.frame() }
        // 24 mm above the zero mark, into the glass
        val at = d.pill.place as PlaceAlong
        val (ex, ey) = d.glass(0f, 24f)
        assertEquals(ex, at.x, 0.5f)
        assertEquals(ey, at.y, 0.5f)
        assertEquals(cos(Math.toRadians(37.3)).toFloat(), abs(at.dx), 0.01f)
        val p = d.glass(-57f, 12f)
        d.letGo(p.first, p.second)
        d.settle()
        assertEquals(37, d.square.spoken?.degrees)
        assertTrue("it stays to be read", d.pill.isShown)
        assertFalse(d.square.isPlain)
        d.pill.hide()
        d.settle()
        assertTrue("the horizontal goes with it", d.square.isPlain)

        // turned again, and moved by one finger before the pill has gone: it goes along
        d.turnAndLetGo(20f)
        val before = at.x
        val q = d.glass(20f, 20f)
        d.guests.claim(q.first, q.second, PointerKind.FINGER)
        d.guests.move(q.first + 60f, q.second)
        assertEquals(before + 60f, at.x, 1f)
        d.guests.end(q.first + 60f, q.second, 0f, 0f, tap = false, cancelled = false)
    }

    @Test
    fun itKnowsHowItLiesToTheLastLine() = desk().use { d ->
        d.lay(1280f, 900f)
        d.turnAndLetGo(37f)
        val (a, b) = Pair(d.glass(-40f, -0.2f), d.glass(30f, -0.2f))
        val line = d.stroke(a.first, a.second, b.first, b.second)
        d.pill.hide()
        d.turn(89.2f, -57f, 12f, 57f, 12f)
        assertEquals("53°", d.pill.text)
        assertEquals(MeasureSign.PERPENDICULAR, d.pill.sign)
        val p = d.glass(-57f, 12f)
        d.letGo(p.first, p.second)
        assertEquals(MeasureSign.PERPENDICULAR, d.square.spoken?.sign)
        d.settle()
        d.pill.hide()
        d.turn(-89.6f, -57f, 12f, 57f, 12f)
        assertEquals(MeasureSign.PARALLEL, d.pill.sign)
        val q = d.glass(-57f, 12f)
        d.letGo(q.first, q.second)
        // the line is taken back: there is nothing any more to which it could lie
        NativeEngine.undo(d.page, FloatArray(4))
        assertEquals(0L, NativeEngine.elementTime(d.page, line))
        d.turn(90f, -57f, 12f, 57f, 12f)
        assertNull(d.pill.sign)
    }

    @Test
    fun talkBackTurnsIt() = desk().use { d ->
        d.lay(1280f, 900f)
        d.square.turnBy(15)
        assertEquals(15, d.square.spoken?.degrees)
        d.square.turnBy(1)
        d.settle()
        d.square.turnBy(-3)
        d.settle()
        assertEquals(13f, d.square.pose[2], 0f)
        assertEquals("13°", d.pill.text)
        val spoken = checkNotNull(d.square.spoken)
        val (x, y) = d.glass(0f, SetSquareShape.CROSS_MM)
        assertEquals(x, checkNotNull(spoken.cross).center.x, 0.1f)
        assertEquals(y, checkNotNull(spoken.cross).center.y, 0.1f)
        assertEquals(96f, checkNotNull(spoken.cross).width, 0.01f)
        assertEquals(d.glass(-80f, 0f).first, spoken.area.left, 0.1f)
        assertEquals(d.glass(80f, 0f).second, spoken.area.bottom, 0.1f)
        assertEquals(d.glass(0f, 80f).second, spoken.area.top, 0.1f)
    }

    // ---------------------------------------------------------------- lines along it

    @Test
    fun aLineLiesHalfItsWidthOutsideTheEdgeAndIsAsLongAsThePillSays() {
        for (zoom in listOf(0.8f, 3f)) for (turn in listOf(0f, 37f, 127f, 180f, 270f)) for (width in listOf(0.7f, 1.4f, 4f)) desk(zoom).use { d ->
            d.lay(1280f, 800f)
            if (turn != 0f) d.turnAndLetGo(turn)
            assertEquals(turn, d.square.pose[2], 0.001f)
            // by hand: it begins 2 mm of the glass beside the edge, trembles and ends 3 mm beside it
            val off = 2f / (d.scale / 2f / DP_PER_MM) / SetSquareShape.PT_PER_MM
            val (a, b) = Pair(d.glass(-12.3f, -off), d.glass(20.6f, -1.5f * off))
            var said = ""
            d.felt.clear()
            val id = d.stroke(a.first, a.second, b.first, b.second, width = width, wobble = 4f) {
                said = d.pill.text
                assertTrue(d.assists.isGuided)
                assertTrue(d.pill.isShown)
            }
            assertEquals("the pen meets the edge", listOf(Tick.SOFT), d.felt)
            assertEquals("3,3 cm", said)
            val points = strokePoints(d.page, id)
            assertTrue("${points.size}", points.size >= 2)
            val a0 = Math.toRadians(turn.toDouble())
            val along = points.map { (x, y) -> ((x - d.square.pose[0]) * cos(a0) + (y - d.square.pose[1]) * sin(a0)).toFloat() }
            for ((x, y) in points) {
                val out = ((y - d.square.pose[1]) * cos(a0) - (x - d.square.pose[0]) * sin(a0)).toFloat()
                assertEquals("$turn degrees, $width pt", width / 2, out, 0.01f)
            }
            assertEquals("its ends", 3.29f, (along.max() - along.min()) / SetSquareShape.PT_PER_MM / 10, 0.02f)
            assertEquals(-12.3f, along.min() / SetSquareShape.PT_PER_MM, 0.1f)
        }
    }

    @Test
    fun allThreeEdgesLeadThePen() = desk().use { d ->
        d.lay(1280f, 900f)
        for ((from, to, normal) in listOf(
            Triple(Pair(70f, 10.5f), Pair(20f, 60.5f), Pair(1f, 1f)),
            Triple(Pair(-60f, 20.5f), Pair(-10f, 70.5f), Pair(-1f, 1f)),
        )) {
            val (a, b) = Pair(d.glass(from.first, from.second), d.glass(to.first, to.second))
            var said = ""
            val id = d.stroke(a.first, a.second, b.first, b.second) { said = d.pill.text }
            assertEquals("7,1 cm", said)
            for ((x, y) in strokePoints(d.page, id)) {
                val mx = (x - d.square.pose[0]) / SetSquareShape.PT_PER_MM
                val my = (d.square.pose[1] - y) / SetSquareShape.PT_PER_MM
                assertEquals(0.7f / SetSquareShape.PT_PER_MM, (mx * normal.first + my * normal.second - 80f) / 1.41421f, 0.01f)
            }
            assertEquals("only the long edge has millimetres", 0, d.picture().calls.count { it == "lines" })
            assertTrue("a pen draws, no hand holds it", d.square.pose[2] == 0f)
        }
    }

    @Test
    fun onlyPenHighlighterAndShapesAreLed() = desk().use { d ->
        d.lay(1280f, 900f)
        val (a, b) = Pair(d.glass(-20f, -0.5f), d.glass(30f, -0.5f))
        for ((tool, led) in listOf(Tool.PEN to true, Tool.HIGHLIGHTER to true, Tool.SHAPE to true, Tool.LASER to false, Tool.LASSO to false)) {
            var guided = false
            d.stroke(a.first, a.second, b.first, b.second, tool = tool) { guided = d.assists.isGuided }
            assertEquals("$tool", led, guided)
        }
        // a stroke that begins anywhere else is ordinary writing, also on the glass
        for ((x, y) in listOf(Pair(-20f, 12f), Pair(10f, 40f), Pair(0f, -12f))) {
            val p = d.glass(x, y)
            var guided = true
            d.pill.hide()
            d.stroke(p.first, p.second, p.first + 100f, p.second + 40f) { guided = d.assists.isGuided; assertFalse(d.pill.isShown) }
            assertFalse("$x, $y", guided)
        }
        // what was drawn before the page was there is led as well, but nobody feels or reads it
        d.felt.clear()
        d.pill.hide()
        var guided = false
        d.stroke(a.first, a.second, b.first, b.second, replayed = true) { guided = d.assists.isGuided; assertFalse(d.pill.isShown) }
        assertTrue(guided)
        assertTrue(d.felt.isEmpty())
        assertFalse(d.pill.isShown)
        d.squares.set(false)
        guided = true
        d.stroke(a.first, a.second, b.first, b.second) { guided = d.assists.isGuided }
        assertFalse("it is going", guided)
    }

    @Test
    fun aHighlighterRunsBesideTheEdgeToo() = desk().use { d ->
        d.lay(1280f, 900f)
        val (a, b) = Pair(d.glass(-20f, -0.5f), d.glass(30f, -0.5f))
        d.stroke(a.first, a.second, b.first, b.second, tool = Tool.HIGHLIGHTER, width = 14f, argb = 0xFFFFE14D.toInt())
        val out = ByteBuffer.wrap(NativeEngine.exportOutlines(d.page, NativeEngine.LAYER_HIGHLIGHT)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, out.getInt())
        out.getInt()
        val ys = ArrayList<Float>()
        repeat(out.getInt()) { repeat(out.getInt()) { out.getFloat(); ys += out.getFloat() } }
        assertEquals("it touches the edge", d.square.pose[1], ys.min(), 0.05f)
        assertEquals(d.square.pose[1] + 14f, ys.max(), 0.05f)
    }

    @Test
    fun thePillStandsWhereNoHandLies() = desk().use { d ->
        d.lay(1280f, 800f)
        val place = { d.pill.place as PlaceAlong }
        for ((turn, x, y) in listOf(Triple(0f, 0f, 24f), Triple(180f, 0f, -24f), Triple(90f, 0f, -24f), Triple(270f, 0f, 24f), Triple(100f, 0f, -24f))) {
            d.square.turnBy((turn - d.square.pose[2]).roundToInt())
            d.settle()
            d.pill.hide()
            val (a, b) = Pair(d.glass(-20f, -0.4f), d.glass(30f, -0.4f))
            d.stroke(a.first, a.second, b.first, b.second) {
                val (ex, ey) = d.glass(x, y)
                assertEquals("$turn", ex, place().x, 0.5f)
                assertEquals("$turn", ey, place().y, 0.5f)
                val (zx, zy) = d.zero()
                assertTrue("$turn: never below the edge", place().y <= zy + 1f || place().x < zx)
            }
            d.pill.hide()
        }
    }

    @Test
    fun aLineThatIsTakenBackLeavesNothing() = desk().use { d ->
        d.lay(1280f, 900f)
        val (a, b) = Pair(d.glass(-20f, -0.5f), d.glass(30f, -0.5f))
        d.stroke(a.first, a.second, b.first, b.second, cancel = true)
        d.settle()
        assertFalse(d.pill.isShown)
        assertEquals(listOf("bitmap"), d.picture().calls)
        // kept: the millimetres stay inked as long as the pill
        d.stroke(a.first, a.second, b.first, b.second)
        d.settle()
        assertTrue(d.pill.isShown)
        assertEquals(listOf("bitmap", "lines"), d.picture().calls)
        d.pill.hide()
        d.settle()
        assertEquals(listOf("bitmap"), d.picture().calls)
        // under 2 mm the pill says nothing
        val c = d.glass(-18.5f, -0.5f)
        d.stroke(a.first, a.second, c.first, c.second) { assertFalse(d.pill.isShown) }
        Unit
    }

    @Test
    fun theDrawnMillimetresAreInked() = desk().use { d ->
        d.lay(1280f, 900f)
        val (a, b) = Pair(d.glass(-10f, -0.3f), d.glass(23.4f, -0.3f))
        d.stroke(a.first, a.second, b.first, b.second) {
            val lines = d.picture().lines.last()
            assertEquals("from -10 to 23 mm, both counted", 34, lines.size / 4)
            assertEquals(-10f, lines[0] / (d.scale * SetSquareShape.PT_PER_MM), 0.01f)
            assertEquals(23f, lines[lines.size - 4] / (d.scale * SetSquareShape.PT_PER_MM), 0.01f)
        }
        Unit
    }

    // ---------------------------------------------------------------- what it costs

    @Test
    fun atRestItIsOnePictureAndNobodyAsksForFrames() = desk(1f).use { d ->
        d.write("slope", "text")
        d.lay(1500f, 1200f)
        assertEquals(listOf("bitmap"), d.picture().calls)
        assertFalse(d.frame())
        // turned, let go, and written along at once, while the pill is still there
        d.turn(36.6f, -57f, 12f, 57f, 12f)
        val p = d.glass(-57f, 12f)
        d.letGo(p.first, p.second)
        repeat(3) { d.frame() }
        val (a, b) = Pair(d.glass(-20f, -0.4f), d.glass(30f, -0.4f))
        d.stroke(a.first, a.second, b.first, b.second) {
            d.frame()
            val pages = d.pagesDrawn
            repeat(3) {
                assertEquals("one picture and the inked millimetres", listOf("bitmap", "lines"), d.picture().calls)
                assertFalse("nothing moves while he draws", d.frame())
            }
            assertEquals(pages, d.pagesDrawn)
        }
        d.settle()
        d.pill.hide()
        d.settle()
        assertEquals(listOf("bitmap"), d.picture().calls)
        assertFalse(d.frame())
        val drawn = d.overlaysDrawn
        d.picture()
        assertEquals("drawing it asks for nothing", drawn, d.overlaysDrawn)
    }

    @Test
    fun aWideGlassIsTwoPictures() {
        SetSquareDesk(folder.root, 3f, 3840, 2400, -1000f, -200f, 12f).use { d ->
            d.lay(1900f, 2300f)
            assertEquals(listOf("bitmap", "bitmap"), d.picture().calls)
        }
    }

    @Test
    fun scrollingMovesThePictureAndAPinchScalesThePrint() = desk().use { d ->
        d.lay(1280f, 900f)
        d.top -= 100.4f
        assertEquals("all of it was in view", listOf("bitmap"), d.picture().calls)
        d.guests.onViewSettled()
        d.settle()
        assertEquals(listOf("bitmap"), d.picture().calls)
        // the pinch: live, but with the marks it had
        d.scale *= 2.2f
        val during = d.picture()
        assertTrue("bitmap" in during.calls && "path" in during.calls)
        d.guests.onViewSettled()
        d.settle()
        assertEquals(listOf("bitmap"), d.picture().calls)
    }

    /** What our own code allocates while the glass is turned, drawn and written along. */
    @Test
    fun nothingIsAllocatedPerFrame() = desk(1f).use { d ->
        d.lay(1500f, 1200f)
        d.turn(20f, -57f, 12f, 57f, 12f)
        val silent = SilentCanvas()
        val look = SetSquareLook()
        d.square.look(look)
        look.flatRight = 0.5f
        look.inked = 1f
        look.inkedFrom = -20f
        look.inkedTo = 40f
        val painter = SetSquarePainter(2f)
        fun frames(n: Int) {
            for (i in 0 until n) {
                look.turn = i * 0.37f % 360f
                look.flip = i % 3 / 2f
                painter.draw(silent, look)
                painter.drawInked(silent, look)
            }
        }
        frames(3000)
        val bytes = allocated { frames(1000) }
        assertTrue("$bytes bytes in 1000 frames", bytes < 1000 * 8)
        // the hand: a move and its frame, while the whole degree stays the same
        val (zx, zy) = d.zero()
        val hand = FloatArray(4 * 1000)
        for (i in 0 until 1000) {
            val p = d.on(zx, zy, 20f + 0.3f * sin(i * 0.1f), -57f, 12f)
            val q = d.on(zx, zy, 20f + 0.3f * sin(i * 0.1f), 57f, 12f)
            hand[4 * i] = p.first
            hand[4 * i + 1] = p.second
            hand[4 * i + 2] = q.first
            hand[4 * i + 3] = q.second
        }
        fun moves() {
            for (i in 0 until 1000) {
                d.guests.pairMove(hand[4 * i], hand[4 * i + 1], hand[4 * i + 2], hand[4 * i + 3])
                d.frame()
                d.guests.draw(silent)
                d.guests.drawWithInk(silent)
            }
        }
        repeat(3) { moves() }
        val moved = allocated { moves() }
        println("SetSquare: $bytes bytes in 1000 drawn frames, $moved bytes in 1000 moves with a frame each")
        assertTrue("$moved bytes in 1000 moves", moved < 1000 * 200)
    }

    private inline fun allocated(run: () -> Unit): Long {
        val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val before = threads.currentThreadAllocatedBytes
        run()
        return threads.currentThreadAllocatedBytes - before
    }

    /** How long a frame takes while it is turned, drawn into a bitmap by the processor. */
    @Test
    fun timeOfAFrameWhileItIsTurned() {
        for (zoom in listOf(1f, 3f)) desk(zoom).use { d ->
            d.lay(1280f, 1100f)
            val bitmap = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val (zx, zy) = d.zero()
            val a = d.on(zx, zy, 0f, -20f, 12f)
            val b = d.on(zx, zy, 0f, 20f, 12f)
            d.guests.claim(a.first, a.second, PointerKind.FINGER)
            d.guests.pairBegin(a.first, a.second, b.first, b.second)
            val input = LongArray(400)
            val draw = LongArray(400)
            for (i in 0 until 400) {
                val p = d.on(zx, zy, i * 0.4f, -20f, 12f)
                val q = d.on(zx, zy, i * 0.4f, 20f, 12f)
                val t0 = System.nanoTime()
                d.guests.pairMove(p.first, p.second, q.first, q.second)
                d.frame()
                val t1 = System.nanoTime()
                d.guests.drawUnderInk(canvas, d.ps)
                d.guests.draw(canvas)
                val t2 = System.nanoTime()
                input[i] = t1 - t0
                draw[i] = t2 - t1
            }
            fun LongArray.ms(part: Float) = drop(100).sorted().let { it[((it.size - 1) * part).toInt()] / 1e6 }
            println(
                "SetSquare at ${(zoom * 100).toInt()} %%: hand and springs %.3f ms (99 %%: %.3f), picture %.3f ms (99 %%: %.3f)"
                    .format(Locale.ROOT, input.ms(0.5f), input.ms(0.99f), draw.ms(0.5f), draw.ms(0.99f)),
            )
        }
    }

    @Test
    fun onABoardItGoesWhenItIsOutOfView() {
        SetSquareDesk(folder.root, 2f, 2560, 1600, 1280f, 800f, 2f, template = PaperTemplate.DOTTED, board = true).use { d ->
            d.lay(600f, 700f)
            assertTrue("left of where the board began", d.square.pose[0] < 0f)
            val (x, y) = d.glass(0f, 20f)
            d.guests.claim(x, y, PointerKind.FINGER)
            d.guests.move(x - 700f, y)
            d.guests.end(x - 700f, y, 0f, 0f, tap = false, cancelled = false)
            assertFalse("out of view it goes", d.squares.isOn)
        }
    }

    @Test
    fun whatThePenFindsStays() {
        // turned a little with two fingers that stay on it, then the pen comes
        for (by in listOf(1f, 2f, 2.8f, 4f)) desk().use { d ->
            d.lay(1280f, 800f)
            d.turn(35f, -57f, 12f, 57f, 12f)
            d.glass(-57f, 12f).let { (x, y) -> d.letGo(x, y) }
            d.settle()
            d.turn(by, -57f, 12f, 57f, 12f)
            val said = d.pill.text
            val (x, y) = d.glass(-57f, 12f)
            d.guests.end(x, y, 0f, 0f, tap = false, cancelled = true)
            d.guests.onStrokeStarting(d.ps)
            assertEquals("turned by $by", said, "${d.square.pose[2].toInt()}°")
            assertEquals(35f + by.roundToInt(), d.square.pose[2], 0f)
        }
        // pushed a little with one finger, which holds it on
        for (mm in listOf(0.5f, 1f, 3f)) SetSquareDesk.tablet(folder.root, 0.8f, template = PaperTemplate.BLANK).use { d ->
            d.lay(1280f, 800f)
            val x = d.square.pose[0]
            val (gx, gy) = d.glass(0f, 20f)
            d.guests.claim(gx, gy, PointerKind.FINGER)
            val way = mm * SetSquareShape.PT_PER_MM * d.scale
            for (i in 1..20) {
                d.guests.move(gx + way * i / 20, gy)
                d.frame()
            }
            repeat(40) { d.frame() }
            d.guests.end(gx + way, gy, 0f, 0f, tap = false, cancelled = true)
            d.guests.onStrokeStarting(d.ps)
            assertEquals(mm, (d.square.pose[0] - x) / SetSquareShape.PT_PER_MM, 0.01f)
        }
    }

    @Test
    fun besideItsSlantingEdgesThePaperIsFree() {
        val r = Random(3)
        for (scale in listOf(1f, 3f)) for (turn in listOf(0f, 45f, 17f, 90f, 200f)) desk(scale).use { d ->
            d.lay(1280f, 800f)
            if (turn != 0f) {
                d.turn(turn, -57f, 12f, 57f, 12f)
                d.glass(-57f, 12f).let { (x, y) -> d.letGo(x, y) }
            }
            d.settle()
            val look = SetSquareLook().also(d.square::look)
            val box = RectF().also { SetSquarePainter.bounds(look, d.density, it) }
            val picture = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
            Canvas(picture).let { c -> SetSquarePainter(d.density).run { prepare(look.printK, PaperColors.WHITE); drawShadow(c, look); draw(c, look) } }
            val pixels = IntArray(d.width * d.height).also { picture.getPixels(it, 0, d.width, 0, 0, d.width, d.height) }
            var free = 0
            repeat(300) {
                val x = box.left + r.nextFloat() * box.width()
                val y = box.top + r.nextFloat() * box.height()
                val w = 4 + r.nextFloat() * 60
                val h = 4 + r.nextFloat() * 60
                if (d.guests.covers(x, y, x + w, y + h)) return@repeat
                free++
                for (py in max(0, y.toInt())..min(d.height - 1, (y + h).toInt())) for (px in max(0, x.toInt())..min(d.width - 1, (x + w).toInt())) {
                    if (pixels[py * d.width + px] ushr 24 > 2) throw AssertionError("turned by $turn: something of it is at $px, $py")
                }
            }
            assertTrue("turned by $turn at $scale: only $free of 300 places in its box are free", free > 90)
        }
    }

    @Test
    fun itCoversWhatLiesUnderIt() = desk().use { d ->
        d.lay(1280f, 900f)
        val (x, y) = d.glass(0f, 30f)
        assertTrue(d.guests.covers(x, y, x + 1f, y + 1f))
        assertFalse(d.guests.covers(x, 1100f, x + 1f, 1200f))
    }
}

/** Writes down what is drawn, without what the framework calls for itself. */
internal class CallsCanvas(bitmap: Bitmap) : Canvas(bitmap) {
    val calls = ArrayList<String>()
    val lines = ArrayList<FloatArray>()
    private var inside = false

    private inline fun call(name: String, draw: () -> Unit) {
        if (inside) return draw()
        calls += name
        inside = true
        draw()
        inside = false
    }

    override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) = call("bitmap") { super.drawBitmap(bitmap, left, top, paint) }
    override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) = call("bitmap") { super.drawBitmap(bitmap, src, dst, paint) }
    override fun drawBitmap(bitmap: Bitmap, matrix: Matrix, paint: Paint?) = call("bitmap") { super.drawBitmap(bitmap, matrix, paint) }
    override fun drawLines(pts: FloatArray, offset: Int, count: Int, paint: Paint) {
        lines += pts.copyOfRange(offset, offset + count)
        call("lines") { super.drawLines(pts, offset, count, paint) }
    }
    override fun drawLine(startX: Float, startY: Float, stopX: Float, stopY: Float, paint: Paint) = call("line") { super.drawLine(startX, startY, stopX, stopY, paint) }
    override fun drawPath(path: Path, paint: Paint) = call("path") { super.drawPath(path, paint) }
    override fun drawText(text: String, x: Float, y: Float, paint: Paint) = call("text") { super.drawText(text, x, y, paint) }
    override fun drawRect(rect: RectF, paint: Paint) = call("rect") { super.drawRect(rect, paint) }
}

/** Draws nothing at all: what is left is the work of the one who draws. */
internal class SilentCanvas : Canvas() {
    override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) = Unit
    override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) = Unit
    override fun drawLines(pts: FloatArray, offset: Int, count: Int, paint: Paint) = Unit
    override fun drawPath(path: Path, paint: Paint) = Unit
    override fun save(): Int = 1
    override fun restore() = Unit
    override fun translate(dx: Float, dy: Float) = Unit
    override fun rotate(degrees: Float) = Unit
    override fun scale(sx: Float, sy: Float) = Unit
}
