package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolState
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.fail
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** A sample of a synthetic pointer in page coordinates (pt). */
data class Pt(val x: Float, val y: Float, val pressure: Float = 0.6f, val tilt: Float = 0f)

/** Points about [step] pt apart along the polyline through [corners]. */
fun trace(vararg corners: Float, step: Float = 3f): List<Pt> {
    val out = mutableListOf(Pt(corners[0], corners[1]))
    for (i in 0 until corners.size / 2 - 1) {
        val x0 = corners[i * 2]; val y0 = corners[i * 2 + 1]; val x1 = corners[i * 2 + 2]; val y1 = corners[i * 2 + 3]
        val n = maxOf(1, (Math.hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()) / step).toInt())
        for (s in 1..n) out += Pt(x0 + (x1 - x0) * s / n, y0 + (y1 - y0) * s / n)
    }
    return out
}

/** Waits (idling the main looper) until [condition] holds. */
fun waitUntil(timeoutMs: Long = 10_000, message: String = "condition", condition: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        shadowOf(Looper.getMainLooper()).idle()
        if (condition()) return
        if (System.currentTimeMillis() > end) fail("timed out waiting for $message")
        Thread.sleep(5)
    }
}

/**
 * Robolectric's native graphics resolve their JNI constants (NIO classes) lazily on first use and
 * abort the JVM when that first use happens on a worker thread. Call on the main thread before
 * tile workers or background rasterisation touch bitmaps.
 */
fun warmUpNativeGraphics() {
    Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
        copyPixelsFromBuffer(java.nio.ByteBuffer.allocateDirect(4))
        copyPixelsToBuffer(java.nio.ByteBuffer.allocateDirect(4))
        recycle()
    }
}

/** Sets settings/tools and waits until the hot flows show them. For a canvas that is open already: [CanvasHarness.configure]. */
fun configure(app: AppContainer, settings: (AppSettings) -> AppSettings = { it }, tools: (ToolState) -> ToolState = { it }) {
    // not blocking: a tool change still on its way to the same store needs the main thread to be done
    val stored = app.scope.async {
        app.settings.update(settings)
        app.settings.updateToolState(tools)
    }
    waitUntil(message = "settings stored") { stored.isCompleted }
    runBlocking { stored.await() }
    val wantS = settings(app.settings.settings.value)
    val wantT = tools(app.settings.toolState.value)
    waitUntil(message = "settings") { app.settings.settings.value == wantS && app.settings.toolState.value == wantT }
    shadowOf(android.os.Looper.getMainLooper()).idle()
}

/** Neutral defaults for every test (settings may leak between tests through the DataStore singleton). */
fun resetSettings(app: AppContainer, stylusSeen: Boolean = true) =
    configure(app, { AppSettings(stylusSeen = stylusSeen, dynamicColor = false, hapticFeedback = false, motionPrediction = false) }, { ToolState() })

fun newNotebook(app: AppContainer, paper: Int = 0xFFFFFFFF.toInt(), template: PaperTemplate = PaperTemplate.BLANK): DocumentEntity = runBlocking {
    app.library.createDocument(DocumentType.NOTEBOOK, "Test", spec = PageSpec(595f, 842f, template, paper))
}

/**
 * Hosts the real [CanvasHostView] + [CanvasEditorController] of a document in an activity and
 * drives it with synthetic MotionEvents. Coordinates of the helpers are page pt of the page at
 * [pageIndex]; they are converted to view px through the live viewport.
 */
internal class CanvasHarness(val app: AppContainer, val docId: String, activity: ComponentActivity? = null, waitForPage: Boolean = true) {
    val activity: ComponentActivity = activity ?: Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    val controller = CanvasEditorController(app, docId, null)
    val view = CanvasHostView(this.activity, controller)
    private var clock = SystemClock.uptimeMillis()

    init {
        warmUpNativeGraphics()
        this.activity.setContentView(view)
        // the page may be read before the notebook is, and lies where it belongs only then
        waitUntil(message = "page loaded") { view.width > 0 && controller.slots.isNotEmpty() && (controller.isOpened && controller.slots[0].engine != null || !waitForPage) }
    }

    /** Stores settings and waits until the canvas works with them (it is told a moment after they have changed). */
    fun configure(settings: (AppSettings) -> AppSettings = { it }, tools: (ToolState) -> ToolState = { it }) {
        configure(app, settings, tools)
        val s = app.settings.settings.value
        waitUntil(message = "the canvas works with the settings") {
            val classifier = controller.input.classifier
            controller.toolState.value == app.settings.toolState.value &&
                classifier.fingerDraws == s.fingersDraw && classifier.palmRejection == s.palmRejection &&
                controller.slots.all { it.ground.adapts == s.adaptInk }
        }
    }

    fun slot(index: Int = 0): PageSlot = controller.slots[index]
    val handle: Long get() = slot().engine!!.handle

    fun count(kinds: Int = NativeEngine.KIND_ALL, index: Int = 0): Int = NativeEngine.pageElementCount(slot(index).engine!!.handle, kinds)

    /** How far a pen goes (page pt) before the selection it holds comes along; it is not made up for afterwards. */
    val penSlop: Float get() = controller.input.classifier.touchSlop / 3f / controller.viewport.scale

    fun sx(px: Float, index: Int = 0) = controller.toScreenX(slot(index), px)
    fun sy(py: Float, index: Int = 0) = controller.toScreenY(slot(index), py)

    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Advances the fake clock (runs delayed callbacks such as long-press ticks). */
    fun advance(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        clock = maxOf(clock, SystemClock.uptimeMillis())
    }

    private fun toolType(kind: PointerKind) = when (kind) {
        PointerKind.STYLUS -> MotionEvent.TOOL_TYPE_STYLUS
        PointerKind.ERASER -> MotionEvent.TOOL_TYPE_ERASER
        PointerKind.MOUSE -> MotionEvent.TOOL_TYPE_MOUSE
        else -> MotionEvent.TOOL_TYPE_FINGER
    }

    private fun coords(x: Float, y: Float, pressure: Float, major: Float, tilt: Float = 0f) = MotionEvent.PointerCoords().apply {
        this.x = x; this.y = y; this.pressure = pressure; size = 0.05f; touchMajor = major; touchMinor = major
        if (tilt != 0f) setAxisValue(MotionEvent.AXIS_TILT, tilt)
    }

    private fun obtain(downTime: Long, time: Long, action: Int, ids: IntArray, kinds: Array<PointerKind>, xs: FloatArray, ys: FloatArray, p: Float, major: Float, buttons: Int = 0, tilt: Float = 0f, flags: Int = 0): MotionEvent {
        val props = Array(ids.size) { i -> MotionEvent.PointerProperties().apply { id = ids[i]; toolType = toolType(kinds[i]) } }
        val cs = Array(ids.size) { i -> coords(xs[i], ys[i], p, major, tilt) }
        val stylus = kinds.any { it == PointerKind.STYLUS || it == PointerKind.ERASER }
        val source = if (stylus) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
        return MotionEvent.obtain(downTime, time, action, ids.size, props, cs, 0, buttons, 1f, 1f, 0, 0, source, flags)
    }

    fun dispatch(e: MotionEvent) {
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    /**
     * A single-pointer gesture through page points [pts]: down, moves in batches of [batch]
     * samples (all but the last as historical samples), up. [during] runs before the up.
     */
    fun stroke(
        pts: List<Pt>,
        kind: PointerKind = PointerKind.STYLUS,
        batch: Int = 4,
        stepMs: Long = 8,
        index: Int = 0,
        major: Float = 4f,
        button: Boolean = false,
        screen: Boolean = false,
        holdMs: Long = 0,
        gapMs: Long = 1000,
        during: (() -> Unit)? = null,
    ) {
        fun sx(x: Float, i: Int) = if (screen) x else this.sx(x, i)
        fun sy(y: Float, i: Int) = if (screen) y else this.sy(y, i)
        val down = clock + 1
        var t = down
        val buttons = if (button) MotionEvent.BUTTON_STYLUS_PRIMARY else 0
        val ids = intArrayOf(0)
        val kinds = arrayOf(kind)
        val first = pts.first()
        dispatch(obtain(down, t, MotionEvent.ACTION_DOWN, ids, kinds, floatArrayOf(sx(first.x, index)), floatArrayOf(sy(first.y, index)), first.pressure, major, buttons, first.tilt))
        var i = 1
        while (i < pts.size) {
            val chunk = pts.subList(i, minOf(pts.size, i + batch))
            t += stepMs
            val e = obtain(down, t, MotionEvent.ACTION_MOVE, ids, kinds, floatArrayOf(sx(chunk[0].x, index)), floatArrayOf(sy(chunk[0].y, index)), chunk[0].pressure, major, buttons, chunk[0].tilt)
            for (k in 1 until chunk.size) {
                t += stepMs
                val c = arrayOf(coords(sx(chunk[k].x, index), sy(chunk[k].y, index), chunk[k].pressure, major, chunk[k].tilt))
                e.addBatch(t, c, 0)
            }
            dispatch(e)
            i += batch
        }
        val last = pts.last()
        if (holdMs > 0) {
            // keep the pen still: one more sample at the same place after the hold time
            t += holdMs
            dispatch(obtain(down, t, MotionEvent.ACTION_MOVE, ids, kinds, floatArrayOf(sx(last.x, index)), floatArrayOf(sy(last.y, index)), last.pressure, major, buttons))
        }
        during?.invoke()
        t += stepMs
        dispatch(obtain(down, t, MotionEvent.ACTION_UP, ids, kinds, floatArrayOf(sx(last.x, index)), floatArrayOf(sy(last.y, index)), 0f, major, buttons))
        clock = t + gapMs
        idle()
    }

    /**
     * One event of a pen at page points, now: [action] happens at the last of [pts], what comes
     * before it are its historical samples. [flags]: `MotionEvent.FLAG_*`.
     */
    fun pen(action: Int, vararg pts: Pt, flags: Int = 0, kind: PointerKind = PointerKind.STYLUS) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) penDown = now
        val (ids, kinds) = intArrayOf(0) to arrayOf(kind)
        val p = pts.first()
        val e = obtain(penDown, now - pts.size + 1, action, ids, kinds, floatArrayOf(sx(p.x)), floatArrayOf(sy(p.y)), p.pressure, 4f, 0, p.tilt, flags)
        for (i in 1 until pts.size) e.addBatch(now - pts.size + 1 + i, arrayOf(coords(sx(pts[i].x), sy(pts[i].y), pts[i].pressure, 4f, pts[i].tilt)), 0)
        dispatch(e)
        clock = maxOf(clock, now)
    }

    private var penDown = 0L

    private class Touch(val kind: PointerKind, var x: Float, var y: Float)

    /** What is on the glass, by pointer id ([press], [slide], [lift]). */
    private val touching = java.util.TreeMap<Int, Touch>()
    private var touchedAt = 0L

    /** How wide fingers lie on the glass, in px: see [press]. */
    var touchMajor = 4f

    /** Puts a pointer on the glass at screen px, now. */
    fun press(x: Float, y: Float, kind: PointerKind = PointerKind.FINGER, id: Int = 0) {
        if (touching.isEmpty()) touchedAt = SystemClock.uptimeMillis()
        touching[id] = Touch(kind, x, y)
        touch(if (touching.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, id)
    }

    /** Moves a pointer that is down to screen px, now. */
    fun slide(x: Float, y: Float, id: Int = 0) = slide(mapOf(id to Pair(x, y)))

    /** Moves several pointers at once: one event names them all. */
    fun slide(to: Map<Int, Pair<Float, Float>>) {
        for ((id, at) in to) touching.getValue(id).let { it.x = at.first; it.y = at.second }
        touch(MotionEvent.ACTION_MOVE, touching.firstKey())
    }

    /** Takes a pointer off the glass, now. */
    fun lift(id: Int = 0) {
        touch(if (touching.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, id)
        touching.remove(id)
    }

    /** The system takes everything off the glass, now. */
    fun cancel() {
        touch(MotionEvent.ACTION_CANCEL, touching.firstKey())
        touching.clear()
    }

    /** A pen is near to the glass at screen px without touching it; [isGone]: from now on no more. */
    fun hover(x: Float, y: Float, isGone: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        val e = obtain(now, now, if (isGone) MotionEvent.ACTION_HOVER_EXIT else MotionEvent.ACTION_HOVER_MOVE, intArrayOf(0), arrayOf(PointerKind.STYLUS), floatArrayOf(x), floatArrayOf(y), 0f, 0f)
        view.dispatchGenericMotionEvent(e)
        e.recycle()
        clock = maxOf(clock, now)
    }

    private fun touch(action: Int, id: Int) {
        val ids = touching.keys.toIntArray()
        val all = touching.values.toList()
        val now = SystemClock.uptimeMillis()
        val index = ids.indexOf(id) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        val whole = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) action or index else action
        dispatch(obtain(touchedAt, now, whole, ids, Array(all.size) { all[it].kind }, FloatArray(all.size) { all[it].x }, FloatArray(all.size) { all[it].y }, 0.5f, touchMajor))
        clock = maxOf(clock, now)
    }

    /** A short tap of one pointer at page point. */
    fun tap(x: Float, y: Float, kind: PointerKind = PointerKind.FINGER) {
        val down = clock + 1
        dispatch(obtain(down, down, MotionEvent.ACTION_DOWN, intArrayOf(0), arrayOf(kind), floatArrayOf(sx(x)), floatArrayOf(sy(y)), 0.5f, 4f))
        dispatch(obtain(down, down + 40, MotionEvent.ACTION_UP, intArrayOf(0), arrayOf(kind), floatArrayOf(sx(x)), floatArrayOf(sy(y)), 0f, 4f))
        clock = down + 1000
        idle()
    }

    /** Two (or three) fingers down and up quickly at screen px points. */
    fun multiTap(points: List<Pair<Float, Float>>) {
        val down = clock + 1
        var t = down
        val n = points.size
        for (k in 0 until n) {
            val ids = IntArray(k + 1) { it }
            val kinds = Array(k + 1) { PointerKind.FINGER }
            val action = if (k == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN or (k shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            dispatch(obtain(down, t, action, ids, kinds, FloatArray(k + 1) { points[it].first }, FloatArray(k + 1) { points[it].second }, 0.5f, 4f))
            t += 10
        }
        for (k in n - 1 downTo 0) {
            val ids = IntArray(k + 1) { it }
            val kinds = Array(k + 1) { PointerKind.FINGER }
            val action = if (k == 0) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP or (k shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            dispatch(obtain(down, t, action, ids, kinds, FloatArray(k + 1) { points[it].first }, FloatArray(k + 1) { points[it].second }, 0f, 4f))
            t += 10
        }
        clock = t + 1000
        idle()
    }

    /**
     * A two-finger pinch around screen point ([cx], [cy]): the fingers set out a little nearer (or
     * further apart) than [fromSpan] px on a horizontal line, so that they zoom from there on, and
     * end [toSpan] px apart (zoom factor `toSpan / fromSpan`). [afterEvent] runs after every move
     * and after the fingers are lifted.
     */
    fun pinch(cx: Float, cy: Float, fromSpan: Float, toSpan: Float, steps: Int = 12, stepMs: Long = 16, afterEvent: () -> Unit = {}) {
        val down = clock + 1
        var t = down
        val ids = intArrayOf(0, 1)
        val kinds = arrayOf(PointerKind.FINGER, PointerKind.FINGER)
        fun xs(span: Float) = floatArrayOf(cx - span / 2f, cx + span / 2f)
        val ys = floatArrayOf(cy, cy)
        val slop = controller.input.classifier.touchSlop * 2f + 2f
        val start = if (toSpan > fromSpan) fromSpan - slop else fromSpan + slop
        dispatch(obtain(down, t, MotionEvent.ACTION_DOWN, intArrayOf(0), arrayOf(PointerKind.FINGER), floatArrayOf(cx - start / 2f), floatArrayOf(cy), 0.5f, 4f))
        t += 5
        dispatch(obtain(down, t, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), ids, kinds, xs(start), ys, 0.5f, 4f))
        t += 5
        dispatch(obtain(down, t, MotionEvent.ACTION_MOVE, ids, kinds, xs(fromSpan), ys, 0.5f, 4f))
        for (k in 1..steps) {
            t += stepMs
            dispatch(obtain(down, t, MotionEvent.ACTION_MOVE, ids, kinds, xs(fromSpan + (toSpan - fromSpan) * k / steps), ys, 0.5f, 4f))
            afterEvent()
        }
        t += stepMs
        dispatch(obtain(down, t, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), ids, kinds, xs(toSpan), ys, 0f, 4f))
        t += 5
        dispatch(obtain(down, t, MotionEvent.ACTION_UP, intArrayOf(0), arrayOf(PointerKind.FINGER), floatArrayOf(cx - toSpan / 2f), floatArrayOf(cy), 0f, 4f))
        afterEvent()
        clock = maxOf(clock, t) + 1000
        idle()
    }

    /** Lets animations (fling, snap, spring back) run to their end. */
    fun settle() {
        repeat(200) {
            advance(16)
            if (!controller.animator.isRunning) return
        }
        fail("animation did not settle")
    }

    /** Changes the view size like a rotation (configuration change) does. */
    fun resize(w: Int, h: Int) {
        view.layoutParams = android.widget.FrameLayout.LayoutParams(w, h)
        view.requestLayout()
        repeat(100) {
            advance(16)
            if (view.width == w && view.height == h) return
        }
        fail("view was not resized (${view.width} x ${view.height})")
    }

    /** Presses a finger at page point and keeps it still until the long press fires, then lifts it. */
    fun longPress(x: Float, y: Float) {
        advance(1000)
        val down = SystemClock.uptimeMillis()
        dispatch(obtain(down, down, MotionEvent.ACTION_DOWN, intArrayOf(0), arrayOf(PointerKind.FINGER), floatArrayOf(sx(x)), floatArrayOf(sy(y)), 0.5f, 4f))
        advance(900)
        val up = SystemClock.uptimeMillis()
        dispatch(obtain(down, up, MotionEvent.ACTION_UP, intArrayOf(0), arrayOf(PointerKind.FINGER), floatArrayOf(sx(x)), floatArrayOf(sy(y)), 0f, 4f))
        clock = up + 1000
        idle()
    }

    /** Renders the pages layer as the screen shows it once every visible tile is rendered. */
    fun renderPages(): Bitmap {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        repeat(50) {
            controller.renderer.drawPages(canvas)
            if (controller.isRenderIdle) {
                // a second pass with no new requests means the frame is complete
                idle()
                controller.renderer.drawPages(canvas)
                if (controller.isRenderIdle) return bmp
            }
            waitUntil(message = "tiles") { controller.isRenderIdle }
        }
        return bmp
    }

    /** Renders pages and overlay (wet ink, selection) like the screen. */
    fun renderScreen(): Bitmap {
        val bmp = renderPages()
        controller.renderer.drawOverlay(Canvas(bmp))
        return bmp
    }

    /** Pages and overlay as they are at this moment, whatever is still on its way. */
    fun screenNow(): Bitmap {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        controller.renderer.drawPages(Canvas(bmp))
        controller.renderer.drawOverlay(Canvas(bmp))
        return bmp
    }

    fun renderOverlay(): Bitmap {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        controller.renderer.drawOverlay(Canvas(bmp))
        return bmp
    }

    /** Number of pixels in the page rect (pt) of [bmp] matching [predicate]. */
    fun countPixels(bmp: Bitmap, l: Float, t: Float, r: Float, b: Float, index: Int = 0, predicate: (Int) -> Boolean): Int {
        val x0 = sx(l, index).toInt().coerceIn(0, bmp.width - 1)
        val x1 = sx(r, index).toInt().coerceIn(0, bmp.width - 1)
        val y0 = sy(t, index).toInt().coerceIn(0, bmp.height - 1)
        val y1 = sy(b, index).toInt().coerceIn(0, bmp.height - 1)
        var n = 0
        for (y in y0..y1) for (x in x0..x1) if (predicate(bmp.getPixel(x, y))) n++
        return n
    }

    fun close() {
        activity.setContentView(android.view.View(activity))
        controller.dispose()
        idle()
    }
}

fun isDark(c: Int) = Color.alpha(c) > 200 && Color.red(c) < 110 && Color.green(c) < 110 && Color.blue(c) < 110
fun isVisible(c: Int) = Color.alpha(c) > 40

/** Writes [bmp] to `app/build/outputs/e2e/<name>.png` (for looking at failures). */
fun saveForInspection(bmp: Bitmap, name: String) {
    val dir = java.io.File("build/outputs/e2e").apply { mkdirs() }
    java.io.File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
