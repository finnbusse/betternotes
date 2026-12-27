package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillHost
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.atan2

/**
 * The set square on real pages, with ink of the engine, in every state it can have, two px per dp.
 * The hand is played, nothing is set by the test.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-xhdpi")
class SetSquarePicturesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun graphics() {
        warmUpNativeGraphics()
        TextFonts.install(ApplicationProvider.getApplicationContext())
    }

    private fun tablet(zoom: Float, paper: Int = PaperColors.WHITE) = SetSquareDesk.tablet(folder.root, zoom, paper)

    /** The canvas of [desk] with the pill above it, as the editor lays them, and finger tips at [fingers] px. */
    private fun shoot(name: String, desk: SetSquareDesk, dark: Boolean = false, fingers: List<Pair<Float, Float>> = emptyList(), chrome: List<Rect> = SetSquareDesk.chrome(2f)) {
        val container = testContainer()
        runAndroidComposeUiTest(ComponentActivity::class.java) {
            setContent {
                TestApp(container, dark) {
                    val backdrop = BnTheme.backdrop.toArgb()
                    Box(Modifier.fillMaxSize()) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawIntoCanvas {
                                desk.draw(it.nativeCanvas, backdrop)
                                val finger = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (Color.luminance(desk.paper) < 0.5f) 0x29FFFFFF else 0x1A1C1B19 }
                                for ((x, y) in fingers) it.nativeCanvas.drawCircle(x, y, 23f * desk.density, finger)
                            }
                        }
                        MeasurePillHost(desk.pill, { chrome })
                    }
                }
            }
            waitForIdle()
            save(name, onRoot().captureToImage().asAndroidBitmap())
        }
    }

    private fun save(name: String, bitmap: Bitmap) {
        val out = File("build/outputs/roborazzi/setsquare_$name.png")
        out.parentFile!!.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun SetSquareDesk.fingers(vararg mm: Pair<Float, Float>): List<Pair<Float, Float>> {
        val p = square.pose
        return mm.map { (x, y) -> on(left + p[0] * scale, top + p[1] * scale, p[2], x, y) }
    }

    @Test
    fun itLies() = tablet(1f).use { d ->
        d.write("slope", "text")
        d.squares.set(true, SetSquareDesk.chrome(2f))
        d.settle()
        assertEquals("the place with the least ink", d.gridX(25), d.left + d.square.pose[0] * d.scale, 0.1f)
        assertEquals(d.gridY(18), d.top + d.square.pose[1] * d.scale, 0.1f)
        shoot("liegt", d)
    }

    @Test
    fun itIsTurned() {
        for ((name, paper, dark) in listOf(Look("drehen", PaperColors.WHITE, false), Look("drehen_schiefer", PaperColors.SLATE, true), Look("drehen_elfenbein", PaperColors.IVORY, false))) {
            tablet(0.8f, paper).use { d ->
                d.write("slope", "text", "base")
                d.lay(d.gridX(28), d.gridY(19))
                d.turn(37f, -57f, 12f, 58f, 11.5f)
                repeat(60) { d.frame() }
                shoot(name, d, dark, d.fingers(-57f to 12f, 58f to 11.5f))
            }
        }
    }

    private data class Look(val name: String, val paper: Int, val dark: Boolean)

    @Test
    fun aLineIsDrawn() = tablet(0.8f).use { d ->
        d.write("slope", "text", "base")
        d.lay(d.gridX(28), d.gridY(19))
        d.turn(37f, -57f, 12f, 58f, 11.5f)
        val p = d.fingers(-57f to 12f).single()
        d.letGo(p.first, p.second)
        d.settle()
        val (from, to) = d.fingers(0f to -0.25f, -63f to -0.25f)
        d.stroke(from.first, from.second, to.first, to.second) { shoot("linie", d) }
        Unit
    }

    @Test
    fun aFlatAngle() = tablet(0.8f).use { d ->
        d.write("road", "text")
        d.lay(d.gridX(25), d.gridY(19))
        d.turn(5f, -56f, 12f, 56f, 12f)
        repeat(60) { d.frame() }
        shoot("fuenf_grad", d, dark = true, fingers = d.fingers(-56f to 12f, 56f to 12f))
        shoot("fuenf_grad_hell", d, fingers = d.fingers(-56f to 12f, 56f to 12f))
    }

    @Test
    fun acrossTheLastLineOnBlackPaper() = tablet(0.8f, PaperColors.INK).use { d ->
        d.write("slope", "text", "base", "height", "angle", "block", "fg")
        // the slope is drawn along the glass, the last of all
        val a = Pair(403.77f, 272.22f)
        val b = Pair(233.99f, 144.27f)
        val turn = Math.toDegrees(atan2((a.second - b.second).toDouble(), (a.first - b.first).toDouble())).toFloat()
        d.lay(d.left + (a.first + b.first) / 2 * d.scale, d.top + (a.second + b.second) / 2 * d.scale)
        d.turn(turn, -57f, 12f, 57f, 12f)
        var p = d.fingers(-57f to 12f).single()
        d.letGo(p.first, p.second)
        d.settle()
        d.stroke(d.left + a.first * d.scale, d.top + a.second * d.scale, d.left + b.first * d.scale, d.top + b.second * d.scale)
        d.pill.hide()
        d.settle()
        // the foot of the weight
        p = d.fingers(0f to 30f).single()
        d.guests.claim(p.first, p.second, PointerKind.FINGER)
        val x = p.first + (321.7507f - d.square.pose[0]) * d.scale
        val y = p.second + (192.6585f - d.square.pose[1]) * d.scale
        d.guests.move(x, y)
        d.guests.end(x, y, 0f, 0f, tap = false, cancelled = false)
        d.settle()
        d.turn(127f - d.square.pose[2], -57f, 12f, 57f, 12f)
        repeat(60) { d.frame() }
        shoot("schwarz", d, dark = true, fingers = d.fingers(-57f to 12f, 57f to 12f))
        shoot("schwarz_hell", d, fingers = d.fingers(-57f to 12f, 57f to 12f))
    }

    @Test
    fun smallAndLarge() {
        val all = arrayOf("text", "base", "slope", "height", "angle", "block", "fg")
        val s = 1256f / 595f * 0.35f
        SetSquareDesk(folder.root, 2f, 2560, 1600, (640 - 595 * s / 2) * 2, (92 + (629 - 842 * s) / 2) * 2, s * 2).use { d ->
            d.write("slope", *all, "fh", "fn")
            d.lay(d.gridX(21), d.gridY(38))
            shoot("35", d)
        }
        val l = 1256f / 595f * 3
        SetSquareDesk(folder.root, 2f, 2560, 1600, (372 - 321.7507f * l) * 2, (330 - 192.6585f * l) * 2, l * 2).use { d ->
            d.write("slope", *all)
            d.lay(372f * 2, 330f * 2)
            d.turn(37f, 10f, 6f, 35f, 8f)
            val p = d.fingers(10f to 6f).single()
            d.letGo(p.first, p.second)
            d.settle()
            val (from, to) = d.fingers(0f to -0.25f, 24f to -0.25f)
            d.stroke(from.first, from.second, to.first, to.second, argb = 0xFFD9483B.toInt()) { shoot("300", d) }
        }
    }

    @Test
    fun onItsHead() = tablet(0.8f).use { d ->
        d.write("slope", "text", "base", "slope", "height")
        d.lay(d.gridX(27), d.gridY(8))
        d.turn(180f, -57f, 12f, 57f, 12f, moves = 200)
        val p = d.fingers(-57f to 12f).single()
        d.letGo(p.first, p.second)
        d.pill.hide()
        d.settle()
        shoot("180", d)
        // it is drawn at the edge that lies above now: the pill stands above it, where no hand lies
        val (from, to) = d.fingers(20f to -0.25f, -35f to -0.25f)
        d.stroke(from.first, from.second, to.first, to.second) { shoot("180_linie", d) }
        Unit
    }

    @Test
    fun alongTheOtherEdges() = tablet(0.8f).use { d ->
        d.write("slope", "text")
        d.lay(d.gridX(26), d.gridY(20))
        val (a, b) = d.fingers(70f to 10f, 20f to 60f)
        d.stroke(a.first, a.second, b.first, b.second) { shoot("kante_rechts", d) }
        d.pill.hide()
        val (e, f) = d.fingers(-60f to 20f, -10f to 70f)
        d.stroke(e.first, e.second, f.first, f.second) { shoot("kante_links", d) }
        Unit
    }

    @Test
    @Config(qualifiers = "de-w412dp-h915dp-port-xhdpi")
    fun onAPhone() {
        val chrome = listOf(
            Rect(8f, 8f, 199f, 64f), Rect(260f, 8f, 404f, 64f), Rect(336f, 72f, 404f, 116f), Rect(15f, 791f, 395f, 907f),
        ).map { Rect(it.left * 2, it.top * 2, it.right * 2, it.bottom * 2) }
        val s = 412f / 595f
        SetSquareDesk(folder.root, 2f, 824, 1830, 0f, 404f, s * 2).use { d ->
            d.write("slope", "text", "base", "slope", "height")
            d.lay(d.gridX(21), d.gridY(39))
            shoot("handy_liegt", d, chrome = chrome)
        }
        val l = s * 2.3f
        SetSquareDesk(folder.root, 2f, 824, 1830, (236 - 403.775f * l) * 2, (530 - 272.215f * l) * 2, l * 2).use { d ->
            d.write("slope", "text", "base")
            d.lay(472f, 1060f)
            d.turn(37f, -20f, 12f, 20f, 12f)
            val p = d.fingers(-20f to 12f).single()
            d.letGo(p.first, p.second)
            d.settle()
            val (from, to) = d.fingers(0f to -0.25f, -41f to -0.25f)
            d.stroke(from.first, from.second, to.first, to.second) { shoot("handy_linie", d, chrome = chrome) }
        }
    }

    /** What is there at which zoom: at the edge and at the ring, sharp and as it is while it moves. */
    @Test
    fun theStepsOfTheZoom() {
        for (sharp in listOf(true, false)) {
            val sheet = Bitmap.createBitmap(3088, 748, Bitmap.Config.ARGB_8888)
            val c = Canvas(sheet)
            c.drawColor(0xFFF0EEE8.toInt())
            val painter = SetSquarePainter(2f)
            listOf(0.15f, 0.35f, 0.5f, 1f, 2f, 3f).forEachIndexed { i, zoom ->
                val k = 1256f / 595f * SetSquareShape.PT_PER_MM * zoom
                val steps = PrintSteps { false }.apply { settle(k) }
                fun cell(top: Float, height: Float, y: Float) {
                    val x = 24f + i * 252f
                    c.save()
                    c.clipPath(Path().apply { addRoundRect(x * 2, top * 2, (x + 236) * 2, (top + height) * 2, 24f, 24f, Path.Direction.CW) })
                    c.drawColor(Color.WHITE)
                    val look = SetSquareLook()
                    look.x = (x + 118) * 2
                    look.y = (top + y) * 2
                    look.k = k
                    look.printK = k
                    for (n in look.steps.indices) look.steps[n] = steps[n]
                    painter.drawShadow(c, look)
                    painter.draw(c, look, sharp)
                    c.restore()
                }
                cell(68f, 150f, 132f)
                cell(230f, 120f, 16f + 50f * k)
            }
            save(if (sharp) "stufen" else "stufen_bewegt", sheet)
        }
    }

    /** On a phone that lies its tip is behind the bars: the cross is within the ring. In front, zoomed out and on dark paper. */
    @Test
    fun onAPhoneThatLies() {
        for ((name, paper, zoom) in listOf(Triple("telefon_liegt", PaperColors.WHITE, 1f), Triple("telefon_liegt_dunkel", PaperColors.INK, 1f), Triple("telefon_liegt_klein", PaperColors.WHITE, .5f))) {
            SetSquareDesk.lying(folder.root, paper = paper).use { d ->
                d.squares.set(true, SetSquareDesk.chromeLying(2f))
                d.settle()
                // two fingers make the page smaller, and its zero mark stays where it is
                val pose = d.square.pose
                d.top += pose[1] * d.scale * (1 - zoom)
                d.scale *= zoom
                d.left = (d.width - 595 * d.scale) / 2
                val part = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
                val on = Canvas(part)
                d.draw(on, 0xFF161513.toInt())
                for (bar in SetSquareDesk.chromeLying(2f)) on.drawRoundRect(bar.left, bar.top, bar.right, bar.bottom, 56f, 56f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2B2926.toInt() })
                save(name, part)
            }
        }
    }

    /** Six moments of putting it away: by the cross, and pushed off the page. */
    @Test
    fun putAway() {
        val s = 1256f / 595f * 0.35f
        val sheet = Bitmap.createBitmap(3312, 1952, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(0xFFF0EEE8.toInt())
        fun frame(column: Int, row: Int, finger: Pair<Float, Float>?, play: (SetSquareDesk) -> Unit) {
            SetSquareDesk(folder.root, 2f, 1040, 760, (260 - 595 * s / 2) * 2, 28f, s * 2).use { d ->
                d.write("slope", "text", "base", "slope", "height", "angle", "block", "fg", "fh", "fn")
                d.lay(d.gridX(21), d.gridY(33))
                play(d)
                val part = Bitmap.createBitmap(1040, 760, Bitmap.Config.ARGB_8888)
                val on = Canvas(part)
                d.draw(on, 0xFFF0EEE8.toInt())
                if (finger != null) on.drawCircle(finger.first, finger.second, 46f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1A1C1B19 })
                c.drawBitmap(part, 48f + column * 1088f, 48f + row * 936f, null)
            }
        }
        val hx = 520 + (d0(21, 595f) - 297.5f) * s * 2
        val hy = 28 + d0(33, 842f) * s * 2
        frame(0, 0, null) {}
        frame(1, 0, null) { d ->
            d.squares.putAway()
            repeat(3) { d.frame() }
        }
        frame(2, 0, null) { d ->
            d.squares.putAway()
            d.settle()
            assertTrue(d.guests.isEmpty)
        }
        fun push(d: SetSquareDesk, dx: Float, dy: Float) {
            val x = hx + (dx - 30) * 2
            val y = hy + (dy - 36) * 2
            assertTrue(d.guests.claim(hx - 60, hy - 72, PointerKind.FINGER))
            d.guests.move(x, y)
            repeat(60) { d.frame() }
        }
        frame(0, 1, Pair(hx + 20, hy - 96)) { d -> push(d, 40f, -12f) }
        frame(1, 1, Pair(hx + 412, hy - 124)) { d -> push(d, 236f, -26f) }
        frame(2, 1, null) { d ->
            push(d, 236f, -26f)
            d.guests.end(hx + 412, hy - 124, 2 * 1400f, -200f, tap = false, cancelled = false)
            repeat(3) { d.frame() }
        }
        save("weglegen", sheet)
    }

    private fun d0(n: Int, size: Float) = size % 14.17f / 2 + n * 14.17f

    /** What moves and what rests look the same: nothing jumps when it is let go. */
    @Test
    fun aPictureLooksLikeWhatWasMoved() {
        for (zoom in listOf(0.35f, 1f, 3f)) tablet(zoom).use { d ->
            d.lay(1280f, 1100f)
            d.turn(37f, -5f, 12f, 20f, 12f)
            val p = d.fingers(-5f to 12f).single()
            d.letGo(p.first, p.second)
            d.pill.hide()
            d.settle()
            fun drawn() = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888).also { d.draw(Canvas(it)) }
            val still = drawn()
            val look = SetSquareLook()
            val live = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(live)
            d.drawPages(c, Color.LTGRAY)
            d.square.look(look)
            SetSquarePainter(2f).draw(c, look)
            val different = differentPixels(still, live, limit = 60)
            println("SetSquare: $different px differ at $zoom")
            assertTrue("$different px at $zoom", different < 600)
        }
    }

    /** On the clear part there is no shadow, also not under it: the paper is the paper, a breath darker. */
    @Test
    fun theShadowIsOnlyOutside() {
        for ((paper, tint) in listOf(PaperColors.WHITE to 0.022f, PaperColors.INK to 0.055f, PaperColors.SLATE to 0.055f)) {
            SetSquareDesk.tablet(folder.root, 0.8f, paper, template = PaperTemplate.BLANK).use { d ->
                d.lay(1280f, 1000f)
                val b = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
                d.draw(Canvas(b))
                val (x, y) = d.fingers(6f to 38f).single()
                val ink = Color.red(PageGuide.color(paper))
                assertEquals(Color.red(paper) * (1 - tint) + ink * tint, Color.red(b.getPixel(x.toInt(), y.toInt())).toFloat(), 1.5f)
                // below the edge it is darkest beside it and gone after 6 dp; above the tip there is less of it
                fun below(dp: Float) = d.fingers(3f to 0f).single().let { (px, py) -> Color.red(b.getPixel(px.toInt(), (py + dp * 2).toInt())) }
                assertTrue("${below(1f)}", below(1f) < Color.red(paper))
                assertTrue(below(1f) <= below(3f) && below(3f) <= below(4.5f))
                assertEquals(Color.red(paper), below(6.5f))
            }
        }
    }
}
