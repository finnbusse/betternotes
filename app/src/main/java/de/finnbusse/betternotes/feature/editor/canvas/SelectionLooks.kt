package de.finnbusse.betternotes.feature.editor.canvas

import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkGround

/** What is selected as it looks on [ground]. [ink]: the pictures of its ink made for that; null where the ones it has at home are right. */
internal class SelectionLook(val ground: InkGround, val ink: LiftedInk?)

/**
 * How what is selected looks while it is pulled over other pages. Neutral ink is shown for the paper it
 * lies on ([InkContrast]): over a dark page the black ink of a white one would not be seen, and it would
 * change only when it is let go. So over a page of another tone it takes the look it will have there, and
 * on the way back its own again. The one fades into the other.
 *
 * [asks] has the look on a ground made, off the main thread, and calls back with it; until then the last
 * one stays. Wherever it hangs, the paper of the look that is seen is under it ([PaperBelow]). Main thread,
 * nothing is made per frame.
 */
internal class SelectionLooks(private val moves: () -> Boolean, private val asks: (ground: InkGround, then: (SelectionLook) -> Unit) -> Unit) {
    /** The ground it is to be seen on, and the look that was made last; null: its own. */
    private var wanted: InkGround? = null
    private var made: SelectionLook? = null

    /** What is seen, and what was seen before that; null is the look it has at home. */
    var now: SelectionLook? = null
        private set
    var before: SelectionLook? = null
        private set

    /** How far [now] has come; [before] is not seen any more at 1. */
    private val comes = CanvasSprings.defaultEffects().apply { snapTo(1f) }
    val seen: Float get() = comes.value.coerceIn(0f, 1f)

    /** What the frame is seen on: that of the look one sees more of; null at home. */
    val ground: InkGround? get() = (if (comes.value < 0.5f) before else now)?.ground

    /** Counts the selections: a look that comes too late is not for this one. */
    private var turn = 0

    /** It is to look as on [ground] from now on, or (null) as at home. */
    fun turnTo(ground: InkGround?) {
        if (if (ground == null) wanted == null else wanted?.isLike(ground) == true) return
        wanted = ground
        val ready = made
        when {
            ground == null -> show(null)
            ready != null && ready.ground.isLike(ground) -> show(ready)
            else -> make(ground)
        }
    }

    /** The ink is another one: the looks that were made are not right any more. */
    fun renew() {
        made = null
        wanted?.let(::make)
    }

    private fun make(ground: InkGround) {
        val asked = turn
        asks(ground) { look ->
            if (asked != turn) return@asks
            made = look
            if (wanted === ground) show(look)
        }
    }

    /** The look it is to have in the end, null at home; [soon] gives one on this ground that is still being made. */
    fun last(soon: (InkGround) -> SelectionLook?): SelectionLook? {
        val ground = wanted ?: return null
        return now?.takeIf { it.ground.isLike(ground) } ?: soon(ground)
    }

    /** It is seen as [look] in this moment, and turns to how it looks at home. */
    fun comeHomeFrom(look: SelectionLook) {
        forget()
        now = look
        show(null)
    }

    private fun show(look: SelectionLook?) {
        if (look === now) return
        // turned back half way: goes on from there
        val at = if (look === before) 1f - comes.value else 0f
        val speed = if (look === before) -comes.velocity else 0f
        before = now
        now = look
        comes.snapTo(1f)
        if (!moves()) return
        comes.value = at
        comes.velocity = speed
    }

    /** One look fades into the other. */
    val isTurning: Boolean get() = comes.value != comes.target || comes.velocity != 0f

    /** Goes on by [dt] seconds; false when there was nothing to do. */
    fun step(dt: Float): Boolean {
        if (!isTurning) return false
        comes.step(dt, 0.004f, 0.5f)
        if (!isTurning && made == null) before = null
        return true
    }

    /** It is let go, and looks as at home from now on: its other pictures are not kept. */
    fun rest() {
        turnTo(null)
        made = null
        if (!isTurning) before = null
    }

    fun forget() {
        turn++
        wanted = null
        made = null
        now = null
        before = null
        comes.snapTo(1f)
    }

    companion object {
        /** Whether ink looks the same on both: papers of the same band ([InkContrast.band]) show every ink alike. */
        fun InkGround.isLike(other: InkGround): Boolean = adapts == other.adapts && isAlike(overall, other.overall)

        fun isAlike(paper: Int, other: Int): Boolean = paper == other || InkContrast.band(paper) == InkContrast.band(other)
    }
}
