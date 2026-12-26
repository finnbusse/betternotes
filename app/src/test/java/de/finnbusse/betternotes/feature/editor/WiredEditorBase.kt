package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.editor.canvas.WindowFrames
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.WindowHand
import de.finnbusse.betternotes.testing.testContainer
import java.time.Duration
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer

/** The set square, the graph and making room in the whole editor, as a pupil uses them: touches go to the window, menus are opened. */
internal abstract class WiredEditorBase : SplitViewTestBase() {
    protected val hand = WindowHand { compose.activity }

    // ---------------------------------------------------------------- the desk

    /** The notebook "Mechanik" is open, and [second] beside it. */
    protected fun open(second: Boolean = false): CanvasEditorController {
        setUp()
        show(if (second) SplitViewState(b.id) else SplitViewState())
        rest()
        return left().controller
    }

    /**
     * "Mechanik" with [pages] ruled pages, open on the first one, which is written full; on the
     * second one there is a heading. Returns the ids of the strokes in each line of the first.
     */
    protected fun openWritten(pages: Int = 3, container: AppContainer = testContainer(), which: List<Int> = HandwrittenPage.rows): Pair<CanvasEditorController, Map<Int, LongArray>> {
        setUp(container = container)
        val rows = writtenNotebook(pages, which)
        show(SplitViewState())
        rest()
        return left().controller to rows
    }

    /** Fills "Mechanik" for [openWritten]. */
    protected fun writtenNotebook(pages: Int, which: List<Int> = HandwrittenPage.rows): Map<Int, LongArray> {
        val all = runBlocking {
            repeat(pages - 1) { app.pages.addPage(a.id, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE)) }
            app.pages.getPages(a.id)
        }
        var rows = emptyMap<Int, LongArray>()
        RealInk.fill(app, a.id, all[0].id) { rows = HandwrittenPage.write(it, which) }
        if (pages > 1) RealInk.fill(app, a.id, all[1].id) { HandwrittenPage.write(it, listOf(HandwrittenPage.NEXT_PAGE)) }
        return rows
    }

    /** Lays page [page] so that its height [y] (pt) is [below] dp under the upper edge, and a pt [scale] dp large. */
    protected fun CanvasEditorController.view(page: Int = 0, y: Float = 0f, below: Float = 92f, scale: Float = 1.69f) {
        val slot = slots[page]
        animator.stop()
        viewport.scale = scale * density
        viewport.tx = (viewport.width - 595f * viewport.scale) / 2 - pageLeft(slot) * viewport.scale
        viewport.ty = below * density - (pageTop(slot) + y) * viewport.scale
        onViewportChanged()
        onViewportSettled()
        rest()
    }

    /** Waits until nothing moves or is written any more and all of the ink is drawn. */
    protected fun rest() {
        repeat(8) {
            compose.waitForIdle()
            waitUntil(message = "the canvases rest") { canvases().all { it.controller.isRenderIdle && it.controller.makeRoom.isIdle && !it.controller.animator.isRunning } }
            for (c in canvases().map { it.controller }) draw(c)
            Thread.sleep(20)
            compose.mainClock.advanceTimeBy(200)
        }
    }

    // ------------------------------------------------------------------ frame by frame

    /**
     * One frame, for the views and the page that glides, and for Compose. On a device all of them have the same
     * clock: when Compose asks the page to glide, that begins with the next frame.
     */
    protected fun frame(count: Int = 1) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME))
        compose.mainClock.advanceTimeByFrame()
    }

    /** What [what] fits in the window as it is now: also while time stands still, when nothing may be waited for. */
    protected fun seenNow(what: SemanticsMatcher): List<SemanticsNode> {
        val roots = ArrayList<ViewRootForTest>()
        fun look(view: View) {
            if (view is ViewRootForTest) roots += view
            if (view is ViewGroup) for (i in 0 until view.childCount) look(view.getChildAt(i))
        }
        look(compose.activity.window.decorView)
        return roots.flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }.filter(what::matches)
    }

    /** What is tapped at [what] happens frame by frame from here on: time stands still in between, and nothing may wait for rest until [end]. */
    protected fun hold(what: SemanticsMatcher) {
        val tap = awaitNode(what).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.mainClock.autoAdvance = false
        // otherwise a frame that is asked for comes at once, and the page is there before the first one
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME))
        tap()
    }

    /** "Koordinatensystem" is tapped, and the clock stands at the frame in which the keyboard begins to come: see [hold]. */
    protected fun begin(c: CanvasEditorController) {
        shapes(c)
        beginFromMenu(c)
    }

    /** [begin], where the options of the shapes tool are open already. */
    protected fun beginFromMenu(c: CanvasEditorController) {
        hold(hasText("Koordinatensystem"))
        val end = System.nanoTime() + 10_000_000_000
        while (c.graphs.session == null && System.nanoTime() < end) {
            Thread.sleep(2)
            frame()
        }
        frame()
    }

    /** From here on time goes by itself again. */
    protected fun end() {
        frame(60)
        ShadowChoreographer.setPaused(false)
        compose.mainClock.autoAdvance = true
        frame()
        rest()
    }

    protected fun draw(c: CanvasEditorController): Bitmap {
        val picture = Bitmap.createBitmap(c.viewport.width, c.viewport.height, Bitmap.Config.ARGB_8888)
        c.renderer.drawPages(Canvas(picture))
        c.renderer.drawOverlay(Canvas(picture))
        return picture
    }

    /** What is seen of [area] (px of [view]) in the window: every view shows what it has drawn last. */
    protected fun seen(view: CanvasHostView, area: Rect): Bitmap {
        rest()
        val whole = WindowFrames(compose.activity).next()
        val at = IntArray(2).also(view::getLocationInWindow)
        val part = android.graphics.Rect(area.left.toInt() + at[0], area.top.toInt() + at[1], area.right.toInt() + at[0], area.bottom.toInt() + at[1])
        check(part.intersect(0, 0, whole.width, whole.height))
        return Bitmap.createBitmap(whole, part.left, part.top, part.width(), part.height())
    }

    protected fun capture(name: String) {
        rest()
        captureScreenRoboImage("build/outputs/roborazzi/wired_$name.png")
    }

    // ---------------------------------------------------------------- pen and finger

    protected fun pen(view: CanvasHostView, x0: Float, y0: Float, x1: Float, y1: Float) {
        hand.pen(view, x0, y0, x1, y1)
        compose.waitForIdle()
    }

    protected fun finger(view: CanvasHostView, x0: Float, y0: Float, x1: Float, y1: Float, lift: Boolean = true) {
        hand.finger(view, x0, y0, x1, y1, lift = lift)
        compose.waitForIdle()
    }

    /** The pen or a finger ([tool]) goes through all of [at], as contact [id] beside whatever else is on the glass. */
    protected fun draw(view: CanvasHostView, at: List<Pair<Float, Float>>, tool: Int = STYLUS, id: Int = 0, lift: Boolean = true, each: (Int) -> Unit = {}) {
        hand.touch(view, id, tool, at[0].first, at[0].second)
        for (i in 1 until at.size) {
            hand.slide(view, id to at[i])
            each(i)
        }
        if (lift) hand.lift(id)
        compose.waitForIdle()
    }

    /** The hand is away from the glass for so long that nothing it does belongs to the pen any more. */
    protected fun pause(ms: Long = 3_000) {
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + ms)
        compose.waitForIdle()
    }

    protected fun click(text: String) {
        awaitNode(hasText(text))
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    protected fun shapes(c: CanvasEditorController) {
        if (c.tools.active != Tool.SHAPE) {
            compose.onNodeWithContentDescription("Formen").performClick()
            waitUntil(message = "the shapes tool") { c.tools.active == Tool.SHAPE }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Formen").performClick()
        awaitNode(hasText("Geodreieck"))
        rest()
    }

    protected fun tool(c: CanvasEditorController, tool: Tool) {
        compose.runOnUiThread { c.updateTools { it.copy(active = tool) } }
        rest()
    }

    // ---------------------------------------------------------------- what is on the pages

    protected fun page(c: CanvasEditorController, index: Int = 0): EnginePage = c.slots[index].engine!!

    protected fun strokes(c: CanvasEditorController, page: Int = 0) = NativeEngine.pageElementCount(page(c, page).handle, NativeEngine.KIND_STROKE)

    protected fun everything(c: CanvasEditorController, page: Int = 0) = NativeEngine.pageElementCount(page(c, page).handle, NativeEngine.KIND_ALL)

    /** The ids of all that lies on [page]. */
    protected fun ids(page: Long): List<Long> {
        val out = FloatArray(NativeEngine.SPREAD_HEADER + NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL))
        return NativeEngine.spreadPlan(page, Float.NaN, Float.NEGATIVE_INFINITY, out).toList()
    }

    /** Where the elements [ids] of [page] are (left, top, right, bottom in pt), after [matrix]. Nothing of the page is touched. */
    protected fun bounds(page: Long, ids: LongArray, matrix: FloatArray = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)): FloatArray {
        val copy = NativeEngine.pageOpen("${app.context.cacheDir}/look-${System.nanoTime()}.bnp")
        try {
            val out = FloatArray(4)
            assertEquals(ids.size, NativeEngine.pageCopyElements(page, ids, copy, matrix, out).size)
            assertTrue(NativeEngine.pageContentBounds(copy, out))
            return out
        } finally {
            NativeEngine.pageClose(copy)
        }
    }

    /** Everything on [page] with its id, its place and its size. */
    protected fun picture(page: Long): List<String> = ids(page).map { "$it ${bounds(page, longArrayOf(it)).contentToString()}" }

    // ---------------------------------------------------------------- the set square

    /** Lays it on the page from the options of the shapes tool, as somebody does who has the pen in the hand. */
    protected fun laySetSquare(c: CanvasEditorController) {
        shapes(c)
        click("Geodreieck")
        waitUntil(message = "the set square") { c.setSquare.square != null && c.tools.active == Tool.PEN }
        rest()
        pause()
    }

    /** px of a place on the glass: [x] mm along its long edge from the zero mark, [up] mm towards the tip. */
    protected fun CanvasEditorController.onGlass(x: Float, up: Float): Pair<Float, Float> {
        val square = setSquare.square!!
        val (zx, zy, turned) = square.pose
        val r = Math.toRadians(turned.toDouble())
        val mm = SetSquareShape.PT_PER_MM
        return toScreenX(square.ps, zx + mm * (x * cos(r) + up * sin(r)).toFloat()) to toScreenY(square.ps, zy + mm * (x * sin(r) - up * cos(r)).toFloat())
    }

    /** The three edges: where the middle is on the glass (mm), which way they run from the left to the right, and which way is outside. */
    protected enum class Edge(val x: Float, val up: Float, val dx: Float, val dUp: Float, val outX: Float, val outUp: Float, val turn: Float) {
        LONG(0f, 0f, 1f, 0f, 0f, -1f, 0f),
        LEFT(-40f, 40f, DIAGONAL, DIAGONAL, -DIAGONAL, DIAGONAL, -45f),
        RIGHT(40f, 40f, DIAGONAL, -DIAGONAL, DIAGONAL, DIAGONAL, 45f),
    }

    /** px of the place [along] mm from the middle of [edge] and [out] mm outside of it. Both in mm of the page. */
    protected fun CanvasEditorController.beside(edge: Edge, along: Float, out: Float) =
        onGlass(edge.x + along * edge.dx + out * edge.outX, edge.up + along * edge.dUp + out * edge.outUp)

    /** A way along [edge] from [from] to [to] mm that begins [out] mm beside it and then trembles by [shake] mm to both sides. */
    protected fun CanvasEditorController.along(edge: Edge, from: Float, to: Float, out: Float = 1f, shake: Float = 1.5f, steps: Int = 40) = List(steps + 1) { i ->
        beside(edge, from + (to - from) * i / steps, out + shake * sin(i * 0.7f))
    }

    /** The ink [id] seen from [edge]: from where to where it runs along it and how far it is outside (pt from the middle of the edge). */
    protected fun CanvasEditorController.against(edge: Edge, id: Long): FloatArray {
        val square = setSquare.square!!
        val mm = SetSquareShape.PT_PER_MM
        val (x, y) = onGlass(edge.x, edge.up)
        val mx = toPageX(square.ps, x)
        val my = toPageY(square.ps, y)
        val r = Math.toRadians((square.pose[2] + edge.turn).toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        // turned back until the edge is level
        val b = bounds(square.ps.engine!!.handle, longArrayOf(id), floatArrayOf(c, -s, s, c, -(c * mx + s * my), s * mx - c * my))
        val down = if (edge == Edge.LONG) 1f else -1f
        return floatArrayOf(b[0] / mm, minOf(b[1] * down, b[3] * down), b[2] / mm, maxOf(b[1] * down, b[3] * down))
    }

    /** [id] is a straight line [width] pt wide beside [edge]: however the hand trembled, and none of it on the glass. */
    protected fun assertStraight(what: String, c: CanvasEditorController, edge: Edge, id: Long, width: Float = c.tools.pen.width) {
        val (_, near, _, far) = c.against(edge, id)
        val seen = "$what: from $near to $far pt beside the edge, $width wide"
        // the engine leaves some room around a line, for the widest it can become
        assertTrue(seen, far - near < width * 1.5f + 0.3f)
        assertEquals(seen, width / 2, (near + far) / 2, 0.2f)
    }

    // ---------------------------------------------------------------- the graph

    /** Opens the keyboard of a graph from the options of the shapes tool, with [text] typed on a keyboard. */
    protected fun openGraph(c: CanvasEditorController, text: String = "") {
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        type(text)
        rest()
    }

    /** The keys of digits, the comma and x on a keyboard, one after the other. */
    protected fun type(text: String) = press(text.map { if (it == ',') Key.Comma else if (it == 'x') Key.X else Key(KeyEvent.KEYCODE_0 + it.digitToInt()) })

    @OptIn(ExperimentalTestApi::class)
    protected fun press(keys: List<Key>) {
        compose.onRoot().performKeyInput { for (key in keys) pressKey(key) }
        compose.waitForIdle()
    }

    /** A finger taps the key [name] of the formula keyboard. */
    protected fun tapKey(name: String) {
        awaitNode(hasContentDescription(name)).performClick()
        compose.waitForIdle()
    }

    /** What is typed in the first line of the keyboard, as a term. */
    protected fun term(c: CanvasEditorController): String? = (c.graphs.session!!.lines[0] as GraphLine.Function).term

    // ---------------------------------------------------------------- making room

    /** Opens the line in the gap at the height [y] of page [page], from the menu of a long press. */
    protected fun openRoom(c: CanvasEditorController, y: Float, page: Int = 0) {
        val slot = c.slots[page]
        c.emit(EditorEvent.ContextMenu(Offset(c.toScreenX(slot, 330f), c.toScreenY(slot, y)), false))
        click("Platz schaffen")
        waitUntil(message = "the line") { c.makeRoom.grip.isShown }
        rest()
    }

    /** A finger takes the grip and pulls it by [by] pt. */
    protected fun pullRoom(c: CanvasEditorController, by: Float, lift: Boolean = true) {
        val grip = c.makeRoom.grip
        finger(c.host!!, grip.x, grip.y, grip.x, grip.y + by * c.viewport.scale, lift = lift)
    }

    protected companion object {
        const val STYLUS = MotionEvent.TOOL_TYPE_STYLUS
        const val FINGER = MotionEvent.TOOL_TYPE_FINGER
        const val FRAME = 16L
        val DIAGONAL = 1 / sqrt(2f)
    }
}

/** A disk that can be full, and one on which saving takes as long as the test wants. */
internal class TestDisk : PageStore.Engine {
    /** Nothing can be written any more on the page with this handle. */
    @Volatile var full: (Long) -> Boolean = { false }

    /** Called before a page file is read, on the thread that reads it. */
    @Volatile var beforeOpen: () -> Unit = {}

    /** Called before a page file is written, on the thread that writes it. */
    @Volatile var beforeSave: (Long) -> Unit = {}

    /** Called after something was added to the log of a page, and after its file was written, before anything else is. */
    @Volatile var logged: (Long) -> Unit = {}
    @Volatile var saved: (Long) -> Unit = {}

    /** Whoever holds it sees the pages on the disk stand still. */
    val turn = Any()

    override fun open(path: String): Long {
        beforeOpen()
        return NativeEngine.pageOpen(path)
    }
    override fun close(handle: Long) = NativeEngine.pageClose(handle)
    override fun save(handle: Long): Boolean {
        beforeSave(handle)
        return synchronized(turn) {
            // a page nothing was changed on asks nothing of the disk
            if (full(handle) && isDirty(handle)) throw IllegalStateException("No space left on device (os error 28)")
            NativeEngine.pageSave(handle).also { saved(handle) }
        }
    }
    override fun isDirty(handle: Long): Boolean = NativeEngine.pageIsDirty(handle)
    override fun saveErased(handle: Long, until: Long): Boolean = if (full(handle)) false else NativeEngine.pageSaveErased(handle, until)
    override fun revision(handle: Long): Long = NativeEngine.pageRevision(handle)
    override fun health(handle: Long): Int = NativeEngine.pageHealth(handle)
    override fun resetDamaged(handle: Long): Boolean = NativeEngine.pageResetDamaged(handle)
    override fun log(handle: Long, sync: Boolean) = synchronized(turn) {
        if (full(handle)) throw IllegalStateException("No space left on device (os error 28)")
        NativeEngine.pageLog(handle, sync)
        logged(handle)
    }
    override fun draft(handle: Long, id: Long, payload: String?, height: Float) = NativeEngine.pageDraft(handle, id, payload, height)
    override fun recovery(handle: Long): Int = NativeEngine.pageRecovery(handle)
    override fun saveOpenText(handle: Long, path: String): Boolean = NativeEngine.pageSaveOpenText(handle, path)
    override fun moveBegin(handle: Long) = NativeEngine.pageMoveBegin(handle)
    override fun moveEnd(handle: Long) = NativeEngine.pageMoveEnd(handle)
    override fun moveDone(handle: Long) = NativeEngine.pageMoveDone(handle)

    /** [app] writes on this disk; before anything has asked for its pages. */
    fun under(app: AppContainer): AppContainer {
        val store = PageStore(app.files, app.db.pageDao(), app.db.documentDao(), app.scope, engine = this, retryDelaysMs = listOf(100L), integrity = app.integrity, earlier = app.earlierStates)
        AppContainer::class.java.getDeclaredField("pageStore\$delegate").apply { isAccessible = true }.set(app, lazyOf(store))
        return app
    }
}
