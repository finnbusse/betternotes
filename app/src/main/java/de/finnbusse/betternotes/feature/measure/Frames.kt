package de.finnbusse.betternotes.feature.measure

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.Window
import android.view.animation.AnimationUtils
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicLongArray

/**
 * How long the frames take in which ink appears under the pen, and how long the ink takes from the
 * pen to the screen. For a frame nothing is allocated.
 */
internal class Frames {
    /** From the start of the frame until it is handed to the display, and the part of the graphics processor, ms. */
    val total = Histogram()
    val graphics = Histogram()

    @Volatile
    var late = 0
        private set

    /** From the sample to the time its frame is to be seen, ms: of the last one that was drawn, and of the end of the ink. */
    val behind = Histogram()
    val behindPredicted = Histogram()

    private val thread = HandlerThread("bn-measure").apply { start() }
    private val windows = HashSet<Window>()

    /** How long the display shows a picture, ms. */
    @Volatile
    private var interval = 1_000.0 / 60

    /** When the last frames with new ink began, ms of `uptimeMillis`. */
    private val withInk = AtomicLongArray(64)
    private var inked = 0

    private val timeline: Timeline? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Timeline33() else null

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        val new = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        add(
            began = metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP),
            took = metrics.getMetric(FrameMetrics.TOTAL_DURATION),
            graphics = if (new) metrics.getMetric(FrameMetrics.GPU_DURATION) else -1,
            mayTake = if (new) metrics.getMetric(FrameMetrics.DEADLINE) else (interval * 1e6).toLong(),
        )
    }

    fun watch(activity: Activity) {
        @Suppress("DEPRECATION")
        interval = 1_000.0 / activity.windowManager.defaultDisplay.refreshRate
        if (windows.add(activity.window)) activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
    }

    fun unwatch(activity: Activity) {
        if (windows.remove(activity.window)) activity.window.removeOnFrameMetricsAvailableListener(listener)
    }

    fun stop() {
        windows.forEach { it.removeOnFrameMetricsAvailableListener(listener) }
        windows.clear()
        thread.quitSafely()
    }

    /** The frame that is being drawn shows the pen where it was at [sampledAt], and guesses its way until [shownUntil]. */
    fun ink(sampledAt: Long, shownUntil: Long) {
        val frame = AnimationUtils.currentAnimationTimeMillis()
        withInk.set(inked++ and 63, frame)
        // Drawn in this interval, put together in the next one and seen from then on.
        val seen = if (timeline == null) frame + 2 * interval else timeline.seenAt(frame)
        if (!seen.isNaN()) {
            behind.add((seen - sampledAt).coerceAtLeast(0.0))
            behindPredicted.add((seen - shownUntil).coerceAtLeast(0.0))
        }
        timeline?.askForNext()
    }

    /** A frame of any window, ns; [graphics] is negative when the tablet does not tell. Only one with new ink counts. */
    fun add(began: Long, took: Long, graphics: Long, mayTake: Long) {
        if (!hadInk(began / 1_000_000)) return
        total.add(took / 1e6)
        if (graphics >= 0) this.graphics.add(graphics / 1e6)
        if (took > mayTake) late++
    }

    private fun hadInk(began: Long): Boolean {
        for (i in 0 until withInk.length()) if (withInk.get(i) == began) return true
        return false
    }

    /** Knows from the display when a frame is to be seen. */
    private interface Timeline {
        /** When the frame that began at [frame] is to be seen; not a number when nobody asked before it. */
        fun seenAt(frame: Long): Double
        fun askForNext()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class Timeline33 : Timeline, Choreographer.VsyncCallback {
        private var frame = 0L
        private var seen = 0.0
        private var asked = false

        override fun seenAt(frame: Long): Double = if (frame == this.frame) seen else Double.NaN

        override fun askForNext() {
            if (asked) return
            asked = true
            Choreographer.getInstance().postVsyncCallback(this)
        }

        override fun onVsync(data: Choreographer.FrameData) {
            asked = false
            frame = data.frameTimeNanos / 1_000_000
            seen = data.preferredFrameTimeline.expectedPresentationTimeNanos / 1e6
        }
    }
}
