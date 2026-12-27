package de.finnbusse.betternotes.feature.editor.canvas

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.input.motionprediction.MotionEventPredictor
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.model.AppSettings
import kotlin.math.max
import kotlin.math.pow

/** A plain hardware-accelerated layer that draws through [painter] and counts as [what]. */
@SuppressLint("ViewConstructor")
internal class LayerView(context: Context, private val what: Count, private val painter: (Canvas) -> Unit) : View(context) {
    init {
        setWillNotDraw(false)
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        Meter.sink?.let {
            it.add(what)
            if (what == Count.DRAW_OVERLAY) it.add(Count.OVERLAY_PIXELS, (width * scaleX).toLong() * (height * scaleY).toLong())
        }
        painter(canvas)
    }
}

/**
 * Hosts the drawing surface: a pages layer (paper, tiles, boxes) and a light overlay layer
 * (selection, and wet ink, lasso and laser where they cannot be on a surface of their own, see [InkStage]), plus
 * the text editing overlay when active. Translates MotionEvents into [GestureClassifier] calls.
 */
@SuppressLint("ViewConstructor")
internal class CanvasHostView(context: Context, internal val controller: CanvasEditorController) : FrameLayout(context), ComponentCallbacks2 {
    private val pagesView = LayerView(context, Count.DRAW_PAGES) { controller.renderer.drawPages(it) }

    /** Where wet ink, the lasso and the laser are drawn: in the overlay, or on a surface beside Compose that costs less. */
    val ink = InkStage(this, controller)

    /** Where the number in the pill grows with a stroke ([MeasurePillState]). */
    private val number = InkView(this, NUMBER_W, NUMBER_H) { canvas, _ -> controller.pill.writeNumber(canvas) }
    private val overlayView = LayerView(context, Count.DRAW_OVERLAY) { controller.renderer.drawOverlay(it, ink = ink.place()) }
    private var velocity: VelocityTracker? = null
    private val maxFling = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private val velocityOut = FloatArray(2)
    private val tick = Runnable { onTick() }
    private var pointersDown = false

    init {
        addView(pagesView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlayView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        isFocusableInTouchMode = true
        contentDescription = context.getString(R.string.canvas_description)
        val cl = controller.input.classifier
        val vc = ViewConfiguration.get(context)
        cl.touchSlop = vc.scaledTouchSlop.toFloat()
        cl.decidePx = 8f * controller.density
        cl.decideDrawingPx = 14f * controller.density
        // about 3 mm: the smallest letters are written in more than the time that counts as well
        cl.writtenPx = 20f * controller.density
        cl.longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
        // contacts wider than ~22 mm are palms
        cl.palmMajorPx = 22f / 25.4f * resources.displayMetrics.xdpi
        // By id: the first finger of the window may rest on the other pane of a split view.
        controller.input.velocityProvider = { id ->
            velocity?.let {
                it.computeCurrentVelocity(1000, maxFling)
                velocityOut[0] = it.getXVelocity(id)
                velocityOut[1] = it.getYVelocity(id)
            }
            velocityOut
        }
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()).bottom
            controller.textEditor.onImeInsets(ime, max(0, ime - bars))
            insets
        }
    }

    /** False when nobody can see the canvas: the app is in the background or the display is off. */
    val isOnScreen: Boolean get() = windowVisibility == VISIBLE && isShown

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) controller.onShown()
    }

    fun invalidatePages() {
        pagesView.invalidate()
        ink.onPagesChanged()
    }

    /** The overlay is drawn again, and with it what of this canvas lies above both halves of the window. */
    fun invalidateOverlay() {
        overlayView.invalidate()
        controller.travel.above?.redraw()
    }

    /** A screen reader says [what] has happened: nothing on the page can be read for it. */
    @Suppress("DEPRECATION")
    fun say(what: String) = announceForAccessibility(what)

    fun applySettings(s: AppSettings) {
        keepScreenOn = s.keepScreenOn
        controller.input.onToolsChanged()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        velocity = VelocityTracker.obtain()
        // The predictor needs a display; without one (some embedding contexts) writing works unpredicted.
        controller.input.predictor = try {
            MotionEventPredictor.newInstance(this)
        } catch (e: RuntimeException) {
            null
        }
        context.applicationContext.registerComponentCallbacks(this)
        // Where a device reports pen and fingers in one stream, a pen that lands here while a hand
        // rests on the other pane (or on the chrome) arrives as a further pointer. View groups only
        // offer the first one to their children, so the parent hands those over.
        (parent as? View)?.setOnTouchListener { _, e -> onTouchEvent(e) }
        ink.attach()
        number.attach()
        controller.pill.beside = number
        controller.attach(this)
        ViewCompat.requestApplyInsets(this)
    }

    override fun onDetachedFromWindow() {
        // The controller may be shown by another view already (a split view on a window that got narrow).
        if (controller.host === this) controller.input.predictor = null
        if (controller.pill.beside === number) controller.pill.beside = null
        controller.detach(this)
        ink.detach()
        number.detach()
        (parent as? View)?.setOnTouchListener(null)
        context.applicationContext.unregisterComponentCallbacks(this)
        velocity?.recycle()
        velocity = null
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        controller.onSizeChanged(w, h)
    }

    private fun kindOf(e: MotionEvent, idx: Int): PointerKind = when (e.getToolType(idx)) {
        MotionEvent.TOOL_TYPE_STYLUS -> PointerKind.STYLUS
        MotionEvent.TOOL_TYPE_ERASER -> PointerKind.ERASER
        MotionEvent.TOOL_TYPE_MOUSE -> PointerKind.MOUSE
        TOOL_TYPE_PALM -> PointerKind.PALM
        else -> PointerKind.FINGER
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (isRepeated(e)) return true
        val input = controller.input
        val cl = input.classifier
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN || (action == MotionEvent.ACTION_POINTER_DOWN && !pointersDown)) {
            velocity?.clear()
        }
        if (action == MotionEvent.ACTION_DOWN) {
            val type = e.getToolType(0)
            if (Build.VERSION.SDK_INT >= 30 && (type == MotionEvent.TOOL_TYPE_STYLUS || type == MotionEvent.TOOL_TYPE_ERASER)) {
                requestUnbufferedDispatch(e)
            }
        }
        velocity?.addMovement(e)
        if (controller.settings.motionPrediction) input.predictor?.record(e)
        input.event = e
        input.setStylusButton(e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0)
        if (pointersDown) {
            // Every event names all pointers that are down. The first contact of a gesture has none before it.
            var ids = 0
            if (action != MotionEvent.ACTION_DOWN) for (i in 0 until e.pointerCount) ids = ids or (1 shl e.getPointerId(i))
            cl.keepOnly(ids, e.eventTime)
        }
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                val x = e.getX(idx)
                val y = e.getY(idx)
                // Events carry every pointer of the window: one that lands beside this view (on the
                // other pane of a split view) is not input for this canvas.
                if (action == MotionEvent.ACTION_DOWN || (x >= 0f && y >= 0f && x < width && y < height)) {
                    cl.down(e.getPointerId(idx), kindOf(e, idx), x, y, e.getTouchMajor(idx), e.eventTime)
                    pointersDown = true
                    removeCallbacks(tick)
                    postDelayed(tick, TICK_MS)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) cl.move(e.getPointerId(i), e.getX(i), e.getY(i), e.eventTime)
                cl.endMove(e.eventTime)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.actionIndex
                if (Build.VERSION.SDK_INT >= 33 && e.flags and MotionEvent.FLAG_CANCELED != 0) {
                    cl.cancelPointer(e.getPointerId(idx), e.eventTime)
                } else {
                    cl.up(e.getPointerId(idx), e.getX(idx), e.getY(idx), e.eventTime)
                }
                // Pointers of the other pane may stay down after the last one here is lifted.
                if (action == MotionEvent.ACTION_UP || cl.state == GestureClassifier.State.IDLE) {
                    pointersDown = false
                    removeCallbacks(tick)
                }
            }
            MotionEvent.ACTION_CANCEL -> cancelGesture(e.eventTime)
        }
        input.event = null
        return true
    }

    private var lastAction = -1
    private var lastTime = 0L
    private var lastPlace = 0f

    /**
     * True when [e] was here just before. Compose hands an event to a layout once for every way its
     * pointers took there: a hand on the divider, which shares its input with the page below, and a
     * pen on that page are two. The pen's second landing would look like another pen.
     */
    private fun isRepeated(e: MotionEvent): Boolean {
        var place = 0f
        for (i in 0 until e.pointerCount) place += (e.getX(i) + e.getY(i) * 3f) * (e.getPointerId(i) + 1)
        val repeated = e.action == lastAction && e.eventTime == lastTime && place == lastPlace
        lastAction = e.action
        lastTime = e.eventTime
        lastPlace = place
        return repeated
    }

    /** The gesture under way ends without effect, except for ink the pen has written (nothing happens when there is none). */
    fun cancelGesture(timeMs: Long = SystemClock.uptimeMillis()) {
        if (!pointersDown) return
        controller.input.classifier.cancel(timeMs)
        pointersDown = false
        removeCallbacks(tick)
    }

    private fun onTick() {
        if (!pointersDown) return
        controller.input.classifier.tick(SystemClock.uptimeMillis())
        postDelayed(tick, TICK_MS)
    }

    override fun onHoverEvent(e: MotionEvent): Boolean {
        val type = e.getToolType(0)
        if (type != MotionEvent.TOOL_TYPE_STYLUS && type != MotionEvent.TOOL_TYPE_ERASER) return super.onHoverEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE ->
                controller.input.hover(e.x, e.y, kindOf(e, 0), e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0)
            MotionEvent.ACTION_HOVER_EXIT -> controller.input.hoverExit()
        }
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_SCROLL && e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
            val step = 64f * resources.displayMetrics.density
            if (e.metaState and KeyEvent.META_CTRL_ON != 0) {
                controller.input.scroll(0f, 0f, 1.12f.pow(v), e.x, e.y)
            } else {
                controller.input.scroll(-h * step, v * step, 1f, e.x, e.y)
            }
            return true
        }
        return super.onGenericMotionEvent(e)
    }

    override fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION")
        when {
            // Only out of sight: what is on screen stays, so the page is there when the user comes back.
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> controller.trimMemory(critical = false)
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> controller.trimMemory(critical = true)
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> controller.trimMemory(critical = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() = controller.trimMemory(critical = true)

    private companion object {
        const val TICK_MS = 100L

        /** Holds "10,0 cm" in the size of the pill on a tablet, px. */
        const val NUMBER_W = 128
        const val NUMBER_H = 64

        /** `MotionEvent.TOOL_TYPE_PALM` (reported by some devices, not in the public SDK). */
        const val TOOL_TYPE_PALM = 5
    }
}
