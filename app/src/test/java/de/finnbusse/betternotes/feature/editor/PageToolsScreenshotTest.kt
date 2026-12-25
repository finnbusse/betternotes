package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.GraphSession
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.WindowHand
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.waitFor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos
import kotlin.math.sin

private const val TABLET = "de-w1280dp-h800dp-land-xhdpi"
private const val PHONE = "de-w412dp-h915dp-port-xhdpi"
private const val PHONE_LYING = "de-w915dp-h412dp-land-xhdpi"

/**
 * The set square, the graph and making room in the whole editor, in every state the design has a
 * picture of, in light and in dark: pages written by hand, opened, touched and typed on as a pupil
 * does it. Fingers and the pen that are down in a picture stay down while it is taken.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TABLET)
internal class PageToolsScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val hand = WindowHand { compose.activity }
    private lateinit var app: AppContainer
    private lateinit var c: CanvasEditorController
    private var page = 0
    private val slot get() = c.slots[page]

    @After
    fun tearDown() = c.dispose()

    // ------------------------------------------------------------------------------- the desk

    /** A notebook of 24 pages, open on page [index] ([write] has written on it), that lies [scale] dp per pt large with its upper edge at [top] dp. */
    private fun open(
        title: String, index: Int, template: PaperTemplate = PaperTemplate.GRID, paper: Int = PaperColors.WHITE, dark: Boolean = false,
        scale: Float = SMALLER, top: Float = TOP, left: Float = Float.NaN, behind: (Long) -> Unit = {}, write: (Long) -> Unit,
    ) {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        page = index
        val spec = PageSpec(595f, 842f, template, paper)
        val doc = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, title, spec = spec).also { d -> repeat(PAGES - 1) { app.pages.addPage(d.id, spec = spec) } } }
        runBlocking { app.library.openTab(doc.id) }
        val pages = runBlocking { app.pages.getPages(doc.id) }
        RealInk.fill(app, doc.id, pages[index].id, write)
        RealInk.fill(app, doc.id, pages[index + 1].id, behind)
        c = CanvasEditorController(app, doc.id, null)
        compose.setContent { TestApp(app, dark) { EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}) } }
        compose.waitForIdle()
        compose.waitFor("pages") { c.slots.size == PAGES && c.host != null && c.viewport.hasSize }
        c.scrollToPage(index, animate = false)
        compose.waitFor("the page") { slot.engine != null }
        val vp = c.viewport
        vp.scale = scale * c.density
        vp.tx = (if (left.isNaN()) (vp.width - 595f * vp.scale) / 2 else left * c.density) - c.pageLeft(slot) * vp.scale
        vp.ty = top * c.density - c.pageTop(slot) * vp.scale
        c.onViewportChanged()
        c.onViewportSettled()
        rest()
    }

    private fun rest() = repeat(8) {
        compose.waitForIdle()
        compose.waitFor("rest") { c.isRenderIdle && c.makeRoom.isIdle && !c.animator.isRunning }
        val probe = Bitmap.createBitmap(c.viewport.width, c.viewport.height, Bitmap.Config.ARGB_8888)
        c.renderer.drawPages(Canvas(probe))
        c.renderer.drawOverlay(Canvas(probe))
        Thread.sleep(20)
        compose.mainClock.advanceTimeBy(200)
    }

    private fun capture(name: String) {
        rest()
        captureScreenRoboImage("build/outputs/roborazzi/tools_$name.png")
    }

    /** A tap without the ripple of a finger: it goes on from picture to picture and would be in the next one. */
    private fun click(what: SemanticsMatcher) {
        compose.waitFor(what.description) { compose.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(what).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    /** The options of the shapes tool, opened as somebody does who has the pen in the hand. */
    private fun shapes() {
        click(hasContentDescription("Formen"))
        compose.waitFor("the shapes tool") { c.tools.active == Tool.SHAPE }
        click(hasContentDescription("Formen"))
        compose.waitFor("the rows") { compose.onAllNodes(hasText("Geodreieck")).fetchSemanticsNodes().isNotEmpty() }
        rest()
    }

    // ---------------------------------------------------------------------------- set square

    /** The [parts] of the physics notes `setsquare/[name].txt`, one after the other. */
    private fun physics(name: String, vararg parts: String): (Long) -> Unit = { handle ->
        val rows = checkNotNull(javaClass.getResource("/setsquare/$name.txt")).readText().lines().map { it.split(' ') }
        for (part in parts) for (f in rows) if (f.size >= 5 && f[0] == part) {
            stroke(handle, f[1], f[2].toFloat(), f.drop(3).flatMap { it.split(',').map(String::toFloat) })
        }
    }

    private fun stroke(handle: Long, rgb: String, width: Float, xy: List<Float>) {
        val pts = FloatArray(xy.size / 2 * 5)
        for (i in 0 until xy.size / 2) {
            pts[5 * i] = xy[2 * i]
            pts[5 * i + 1] = xy[2 * i + 1]
            pts[5 * i + 2] = 0.5f
            pts[5 * i + 4] = 4f * i
        }
        val s = NativeEngine.strokeBegin(handle, NativeEngine.BRUSH_BALLPOINT, rgb.toInt(16) or 0xFF000000.toInt(), width, 0f, 0, 1L)
        NativeEngine.strokeAdd(s, pts, pts.size / 5, null, 0)
        NativeEngine.strokeEnd(s, FloatArray(4))
    }

    /** Lays the set square on the page from the options of the shapes tool. */
    private fun setSquare() {
        shapes()
        click(hasText("Geodreieck"))
        compose.waitFor("the set square") { c.setSquare.square != null }
        rest()
        assertEquals("the hand has its pen again", Tool.PEN, c.tools.active)
    }

    /** px of a place on the glass: [x] mm along its long edge from the zero mark, [y] mm towards the tip, when it is turned by [turn]. */
    private fun onGlass(x: Float, y: Float, turn: Float = c.setSquare.square!!.pose[2]): Pair<Float, Float> {
        val (zx, zy) = c.setSquare.square!!.pose
        val a = Math.toRadians(turn.toDouble())
        val mm = SetSquareShape.PT_PER_MM
        return c.toScreenX(slot, zx + mm * (x * cos(a) + y * sin(a)).toFloat()) to c.toScreenY(slot, zy + mm * (x * sin(a) - y * cos(a)).toFloat())
    }

    /** One finger moves it until its zero mark lies at ([x], [y]) pt of the page. */
    private fun layAt(x: Float, y: Float) {
        val (zx, zy) = c.setSquare.square!!.pose
        val (fx, fy) = onGlass(0f, 20f)
        hand.finger(c.host!!, fx, fy, fx + (x - zx) * c.viewport.scale, fy + (y - zy) * c.viewport.scale)
        rest()
        assertEquals("$x", x, c.setSquare.square!!.pose[0], 0.6f)
        assertEquals("$y", y, c.setSquare.square!!.pose[1], 0.6f)
    }

    /** Two fingers on [a] and [b] mm of the glass turn it to [turn] degrees about its zero mark. They stay there. */
    private fun turnTo(turn: Float, a: Pair<Float, Float>, b: Pair<Float, Float>) {
        val finger = MotionEvent.TOOL_TYPE_FINGER
        val host = c.host!!
        fun at(p: Pair<Float, Float>, t: Float) = onGlass(p.first, p.second, t)
        val from = c.setSquare.square!!.pose[2]
        val way = (0..TURNING).map { from + (turn - from) * it / TURNING }.map { arrayOf(at(a, it), at(b, it)) }
        hand.send(host, MotionEvent.ACTION_DOWN, finger, way[0][0])
        hand.send(host, MotionEvent.ACTION_POINTER_DOWN, finger, *way[0])
        for (both in way) hand.send(host, MotionEvent.ACTION_MOVE, finger, *both)
        repeat(20) { hand.send(host, MotionEvent.ACTION_MOVE, finger, *way.last()) }
        rest()
    }

    /** Lifts the two fingers that are on [a] and [b] mm of the glass. */
    private fun letGo(a: Pair<Float, Float>, b: Pair<Float, Float>) {
        val p = onGlass(a.first, a.second)
        val q = onGlass(b.first, b.second)
        hand.send(c.host!!, MotionEvent.ACTION_POINTER_UP, MotionEvent.TOOL_TYPE_FINGER, p, q)
        repeat(20) { hand.send(c.host!!, MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_FINGER, p) }
        hand.send(c.host!!, MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, p)
        rest()
    }

    /** The pen along the long edge, [mm] from the zero mark to the left. It stays on the page. */
    private fun drawAlong(mm: Float) {
        val (x0, y0) = onGlass(0f, -0.25f)
        val (x1, y1) = onGlass(-mm, -0.25f)
        hand.pen(c.host!!, x0, y0, x1, y1, steps = 60, lift = false)
    }

    private fun gridX(n: Int) = 595f % GRID / 2 + n * GRID
    private fun gridY(n: Int) = 842f % GRID / 2 + n * GRID

    @Test
    fun shapesAndSetSquare() = shapesAndSetSquare("", PaperColors.WHITE, dark = false)

    @Test
    fun shapesAndSetSquareDark() = shapesAndSetSquare("_dark", PaperColors.INK, dark = true)

    private fun shapesAndSetSquare(look: String, paper: Int, dark: Boolean) {
        open("Physik Q2", 2, paper = paper, dark = dark, scale = WHOLE_WIDTH, write = physics("slope", "text"))
        shapes()
        capture("shapes$look")
        click(hasText("Geodreieck"))
        capture("setsquare$look")
    }

    @Test
    fun setSquareIsTurnedAndDrawnAlong() = turnedAndDrawnAlong("", PaperColors.WHITE, dark = false)

    @Test
    fun setSquareIsTurnedAndDrawnAlongDark() = turnedAndDrawnAlong("_dark", PaperColors.INK, dark = true)

    private fun turnedAndDrawnAlong(look: String, paper: Int, dark: Boolean) {
        open("Physik Q2", 2, paper = paper, dark = dark, write = physics("slope", "text", "base"))
        setSquare()
        layAt(gridX(28), gridY(19))
        turnTo(37f, LEFT, RIGHT)
        assertEquals(37f, c.setSquare.square!!.pose[2], 0.01f)
        capture("setsquare_turned$look")
        letGo(LEFT, RIGHT)
        drawAlong(63f)
        capture("setsquare_line$look")
    }

    /** What lies on the paper follows the paper, what floats above it the theme. */
    @Test
    fun aFlatAngleOnWhitePaperInTheDark() {
        open("Physik Q2", 2, dark = true, write = physics("road", "text"))
        setSquare()
        layAt(gridX(25), gridY(19))
        turnTo(5f, -56f to 12f, 56f to 12f)
        capture("setsquare_flat_dark")
    }

    /** The slope is drawn along the glass, and then it stands upright on it. */
    @Test
    fun acrossTheLastLineOnBlackPaper() {
        open("Physik Q2", 2, paper = PaperColors.INK, dark = true, write = physics("slope", "text", "base", "height", "angle", "block", "fg"))
        setSquare()
        val (ax, ay) = 403.77f to 272.22f
        val (bx, by) = 233.99f to 144.27f
        layAt((ax + bx) / 2, (ay + by) / 2)
        turnTo(37f, LEFT, RIGHT)
        letGo(LEFT, RIGHT)
        hand.pen(c.host!!, c.toScreenX(slot, ax), c.toScreenY(slot, ay), c.toScreenX(slot, bx), c.toScreenY(slot, by))
        rest()
        layAt(321.75f, 192.66f)
        turnTo(127f, LEFT, RIGHT)
        capture("setsquare_upright_dark")
    }

    // --------------------------------------------------------------------------------- graph

    private fun maths(handle: Long, name: String) = checkNotNull(javaClass.getResource("/graph/$name.txt")).readText().trim().lines().forEach { row ->
        val v = row.split(' ')
        stroke(handle, v[0], v[1].toFloat(), v.drop(2).map(String::toFloat))
    }

    /** The graph of [term]; [isMoved]: with a finger to the left and down, where he needs the right half for his calculation. */
    private fun graph(term: String, isMoved: Boolean = false): GraphSession {
        shapes()
        click(hasText("Koordinatensystem"))
        compose.waitFor("the card") { c.graphs.session != null }
        rest()
        val s = c.graphs.session!!
        if (isMoved) {
            val x = gridX(13)
            val y = gridY(16)
            hand.finger(c.host!!, s.x(3.0), s.y(2.5), s.x(3.0) + (x - s.originX) * c.viewport.scale, s.y(2.5) + (y - s.originY) * c.viewport.scale)
            rest()
            assertEquals(x, s.originX, 0.1f)
            assertEquals(y, s.originY, 0.1f)
        }
        s.type(term)
        return s
    }

    /** px of the canvas. */
    private fun GraphSession.x(units: Double) = c.toScreenX(slot, originX + (units * tickX).toFloat())
    private fun GraphSession.y(units: Double) = c.toScreenY(slot, originY - (units * tickY).toFloat())

    private fun GraphSession.type(term: String) {
        compose.runOnUiThread { press(term) }
        rest()
    }

    @Test
    fun aGraphUntilItIsInk() = graphUntilItIsInk("", PaperColors.WHITE, dark = false)

    @Test
    fun aGraphUntilItIsInkDark() = graphUntilItIsInk("_dark", PaperColors.INK, dark = true)

    private fun graphUntilItIsInk(look: String, paper: Int, dark: Boolean) {
        open("Analysis II", 6, paper = paper, dark = dark) { maths(it, "notes_head") }
        graph("x² − 3", isMoved = true)
        capture("graph$look")
        click(hasText("Einfügen"))
        rest()
        // and what he writes about it
        maths(slot.engine!!.handle, "notes_rest")
        c.applied(slot, floatArrayOf(0f, 0f, 595f, 842f), 0)
        capture("graph_done$look")
    }

    @Test
    fun aTangentIsMoved() = tangent("", PaperColors.WHITE, dark = false)

    @Test
    fun aTangentIsMovedDark() = tangent("_dark", PaperColors.INK, dark = true)

    private fun tangent(look: String, paper: Int, dark: Boolean) {
        open("Analysis II", 6, paper = paper, dark = dark) { maths(it, "notes_head") }
        val s = graph("x² − 3", isMoved = true)
        click(hasContentDescription("Tangente an f"))
        s.type("⌫ 0")
        val t = s.lines.last() as GraphLine.Tangent
        assertEquals(0.0, t.x0, 0.0)
        hand.finger(c.host!!, s.x(0.0), s.y(-3.0), s.x(1.02), s.y(-2.0), lift = false)
        capture("graph_tangent$look")
        assertEquals("caught by the tick", 1.0, t.x0, 0.0)
    }

    @Test
    fun twoFunctionsInTheDark() {
        open("Analysis II", 6, paper = PaperColors.INK, dark = true) { maths(it, "notes_head") }
        val s = graph("x² − 3", isMoved = true)
        compose.runOnUiThread { s.addFunction() }
        s.type("0 , 5 x + 1")
        capture("graph_two_dark")
    }

    // --------------------------------------------------------------------------- making room

    /** Opens the line above what stands at [y] pt from the menu of a long press and pulls it down by [by] pt. The finger stays there. */
    private fun makeRoom(y: Float, by: Float) {
        c.emit(EditorEvent.ContextMenu(Offset(c.toScreenX(slot, 330f), c.toScreenY(slot, y)), false))
        click(hasText("Platz schaffen"))
        compose.waitFor("the line") { c.makeRoom.grip.isShown }
        rest()
        val grip = c.makeRoom.grip
        hand.finger(c.host!!, grip.x, grip.y, grip.x, grip.y + by * c.viewport.scale, lift = false)
    }

    @Test
    fun roomIsMade() = room("", PaperColors.WHITE, dark = false)

    @Test
    fun roomIsMadeDark() = room("_dark", PaperColors.INK, dark = true)

    private fun room(look: String, paper: Int, dark: Boolean) {
        open("Physik Q2", 6, PaperTemplate.RULED, paper, dark) { HandwrittenPage.write(it, SHORTER) }
        makeRoom(line(6) + 7.8f, 2 * STEP)
        capture("room$look")
    }

    @Test
    fun linesGoToANewPage() = newPage("", PaperColors.WHITE, dark = false)

    @Test
    fun linesGoToANewPageDark() = newPage("_dark", PaperColors.INK, dark = true)

    private fun newPage(look: String, paper: Int, dark: Boolean) {
        open("Physik Q2", 6, PaperTemplate.RULED, paper, dark, top = END, behind = { HandwrittenPage.write(it, listOf(HandwrittenPage.NEXT_PAGE)) }) { HandwrittenPage.write(it) }
        makeRoom(line(19) - 1.5f, 3 * STEP)
        capture("room_new_page$look")
    }

    // --------------------------------------------------------------------------------- phone

    @Test
    @Config(qualifiers = PHONE)
    fun setSquareOnAPhone() {
        open("Physik Q2", 2, scale = 412f / 595f, top = 201f, write = physics("slope", "text", "base", "slope", "height"))
        setSquare()
        capture("phone_setsquare")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun setSquareOnAPhoneFromNear() {
        val near = 412f / 595f * 2.3f
        open("Physik Q2", 2, scale = near, top = 530f - gridY(19) * near, left = 236f - gridX(28) * near, write = physics("slope", "text", "base"))
        setSquare()
        layAt(gridX(28), gridY(19))
        turnTo(37f, -20f to 12f, 20f to 12f)
        letGo(-20f to 12f, 20f to 12f)
        drawAlong(41f)
        capture("phone_setsquare_line")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun graphOnAPhone() {
        open("Analysis II", 6, scale = 1.17f, top = 118f) { maths(it, "notes_head") }
        graph("x² − 3")
        capture("phone_graph")
    }

    /** Type of twice the size: the menu ends above the toolbar and scrolls, and no word is torn. */
    @Test
    @Config(qualifiers = PHONE, fontScale = 2f)
    fun shapesOnAPhoneInLargeType() = shapesInLargeType("phone_shapes_large_type", scale = 412f / 595f)

    @Test
    @Config(qualifiers = TABLET, fontScale = 2f)
    fun shapesInLargeType() = shapesInLargeType("shapes_large_type", scale = SMALLER)

    private fun shapesInLargeType(name: String, scale: Float) {
        open("Analysis II", 6, scale = scale, top = 118f) { maths(it, "notes_head") }
        shapes()
        capture(name)
    }

    @Test
    @Config(qualifiers = PHONE_LYING)
    fun graphOnAPhoneThatLies() {
        open("Analysis II", 6, scale = 1.4f, top = 80f) { maths(it, "notes_head") }
        graph("x² − 3")
        capture("phone_lying_graph")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun roomOnAPhone() {
        open("Physik Q2", 6, PaperTemplate.RULED, scale = 1.064f, top = 74.7f, left = -36f) { HandwrittenPage.write(it, SHORTER) }
        makeRoom(line(6) + 7.8f, 2 * STEP)
        capture("phone_room")
    }

    private companion object {
        const val PAGES = 24

        /** dp per pt: a page as wide as the window, and at 80 percent of that. */
        const val WHOLE_WIDTH = 1256f / 595f
        const val SMALLER = 1.69f

        /** Upper edge of the page in dp when it begins, and when its end is in view. */
        const val TOP = 92f
        const val END = -845f

        /** Squares of the paper, pt. */
        const val GRID = 14.17f

        /** Where two fingers hold the glass, mm. */
        val LEFT = -57f to 12f
        val RIGHT = 58f to 11.5f
        const val TURNING = 80

        /** Without the last two lines: two more fit on the page. */
        val SHORTER = HandwrittenPage.rows - listOf(27, 28)
    }
}
