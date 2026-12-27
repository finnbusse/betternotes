package de.finnbusse.betternotes.feature.editor.canvas

import android.view.MotionEvent
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.testing.HandLettering
import kotlinx.coroutines.launch
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** A page with a word on it, and a hand that writes in the beat of the screen: for what the pen does by itself. */
internal abstract class PenGesturesBase : BackdropCanvas() {
    protected val word = "Kraft"
    protected val letters by lazy { HandLettering.strokes(word, 100f, 220f, SIZE).size }
    protected val events = ArrayList<EditorEvent>()

    protected fun open(document: () -> Unit = { openNotebook(PaperColors.WHITE) }) {
        document()
        h.controller.scope.launch { h.controller.events.collect { events += it } }
        tools { it.copy(active = Tool.PEN).withPen(PenConfig(black, 1.4f)) }
        beat()
        h.advance(100)
    }

    /** From now on the screen gives the beat. */
    protected fun beat() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(8))
    }

    /** A word that was written a while ago. */
    protected fun write(x: Float = 100f, y: Float = 220f) {
        PenHand.write(h.handle, word, x, y, SIZE)
        h.controller.applied(h.slot(), floatArrayOf(x - 5f, y - 40f, x + 90f, y + 20f), letters)
        h.renderPages()
    }

    /** Where the word ends that begins at 100. */
    protected val end get() = 100f + HandLettering.width(word, SIZE)

    protected val scratch get() = PenHand.scratch(96f, end, 203f, 221f, glass)
    protected val glass get() = glassMmPerPt(h.controller.viewport.scale, h.controller.density)

    /** The pen goes along [pts], 8 ms from one to the next, and stays on the glass. */
    protected fun go(pts: List<Pt>) {
        h.pen(MotionEvent.ACTION_DOWN, pts.first())
        for (p in pts.drop(1)) move(p)
    }

    protected fun move(p: Pt) {
        h.advance(8)
        h.pen(MotionEvent.ACTION_MOVE, p)
    }

    protected fun lift(at: Pt) {
        h.advance(8)
        h.pen(MotionEvent.ACTION_UP, at)
        h.idle()
    }

    protected fun felt(): Int = shadowOf(h.view).lastHapticFeedbackPerformed()

    /** Around the word, as a hand does it. */
    protected fun loop(l: Float = 88f, t: Float = 190f, r: Float = end + 12f, b: Float = 234f) = PenHand.ellipse(l, t, r, b)

    protected companion object {
        const val SIZE = 13f
    }
}
