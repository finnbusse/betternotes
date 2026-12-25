package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where the pen is, as far as the keyboard has to know it. */
internal enum class PenNear {
    /** It has been away for a while. */
    AWAY,

    /** It is over the glass and may write in a moment, or he holds it in the hand with which he types. */
    HOVERS,

    /** It writes, or has just written. */
    WRITES,
}

/** What a finger that comes down on the keyboard is taken for. */
internal enum class TouchSense {
    /** It writes at once. */
    KEY,

    /** Only when it was short it was meant: it writes when it is lifted. */
    PERHAPS,

    /** The side of a hand. */
    HAND,
    ;

    companion object {
        /** A contact wider than this is a palm. */
        const val PALM_MM = 22f

        /** A fingertip is 8 to 12 mm wide. */
        const val FINGERTIP_MM = 14f

        /** So long a touch may last while the pen is over the glass. */
        const val SHORT_MS = 300L

        /**
         * @param millimetres how wide the contact is, 0 when the glass does not say it
         * @param rejectsPalms the setting of the app
         */
        fun of(isFinger: Boolean, millimetres: Float, pen: PenNear, rejectsPalms: Boolean): TouchSense = when {
            !isFinger || !rejectsPalms -> KEY
            pen == PenNear.WRITES || millimetres > PALM_MM -> HAND
            pen == PenNear.HOVERS -> if (millimetres < FINGERTIP_MM) PERHAPS else HAND
            else -> KEY
        }
    }
}

/**
 * The letters over a held key.
 *
 * @property chosen the one that is written when the finger is lifted; null takes back what the touch wrote
 * @property offered those that can be written: with five in the graph only these
 * @property used those that stand in the graph already
 */
@Immutable
internal data class LettersHeld(val chosen: Char?, val offered: String, val used: String)

/** How a press shows and feels, and what is not the matter of the keys. */
internal interface KeyEcho {
    /** Cap [cap] (of [KeyBlock.caps]) is pressed, in this very frame, or it is not any more. */
    fun light(cap: Int, on: Boolean)
    fun tick()
    fun confirm()
    fun holds()
    fun done()
    fun cancel()
}

/** What is held on the keys at the moment. */
@Stable
internal class KeysHeld {
    /** The letters over their key; null when none is held. */
    var letters: LettersHeld? by mutableStateOf(null)
        internal set

    /** A held "(" that has become a bar. */
    var isBar: Boolean by mutableStateOf(false)
        internal set

    /** A finger lies on a key. */
    var isPressed: Boolean by mutableStateOf(false)
        internal set

    /** A finger lies on ‹ | ›: the cursor does not blink. */
    var isCursor: Boolean by mutableStateOf(false)
        internal set
}

/**
 * What fingers do on the keys. A key writes at the touch, so two fast fingers never swallow a sign, and
 * the curve answers in the next frame; only what ends something waits for the release. Every finger has
 * its own press, in the order in which they come down.
 *
 * All places are dp from the left edge of the window and the upper edge of the keyboard.
 *
 * @param capAt the cap a touch means
 * @param letterAt the letter in the row over its key that a finger there means, see [LetterRow.letterAt]
 * @param longPressMs how long a key is held before something else comes of it
 */
internal class KeyPresses(
    private val session: GraphSession,
    val caps: List<Cap>,
    private val held: KeysHeld,
    private val echo: KeyEcho,
    private val scope: CoroutineScope,
    var longPressMs: Long = LONG_PRESS_MS,
    private val capAt: (x: Float, y: Float) -> Int,
    private val letterAt: (x: Float, y: Float) -> Char?,
    private val middleOf: (cap: Int) -> Float,
) {
    private class Press(val cap: Int, val x: Float, val y: Float, val ms: Long) {
        var timer: Job? = null

        /** For a touch that writes only when it is lifted. */
        var waits = false

        /** The key has answered it. Before that, or when it was a hand after all, it does nothing when it is lifted. */
        var isMeant = false

        /** The last thing written came from it. */
        var hasWritten = false
        var isLit = false

        /** On ‹ | ›: it moves the cursor by its way, and how many places it has gone. */
        var slides = false
        var steps = 0

        /** Steps for which there was no place any more. */
        var lost = 0
        var repeats = false

        /** The letters or the bar over the key are there. */
        var isOpen = false
        var hasMoved = false
    }

    private val presses = LinkedHashMap<Long, Press>()

    /** A touch at ([x], [y]). */
    fun down(finger: Long, x: Float, y: Float, ms: Long, sense: TouchSense = TouchSense.KEY) {
        // while the letters are there one finger chooses, another one is a slip
        if (presses.values.any { it.isOpen }) return
        for (press in presses.values) {
            // two at once beside a pen are a hand
            press.waits = false
            press.stop()
        }
        if (sense == TouchSense.HAND) return
        val press = Press(capAt(x, y), x, y, ms)
        presses[finger] = press
        held.isPressed = true
        when {
            sense == TouchSense.KEY -> begin(press)
            presses.size == 1 -> press.waits = true
        }
    }

    private fun begin(press: Press) {
        press.isMeant = true
        when (val cap = caps[press.cap]) {
            is Cap.Write -> write(press, cap.key)
            Cap.Letter -> write(press, GraphKey.of(session.letterKey))
            Cap.Cursor -> if (!session.isHeld) {
                press.light(true)
                held.isCursor = true
                press.timer = scope.launch {
                    delay(longPressMs)
                    press.repeats = true
                    while (moveCursor(press.side())) delay(REPEAT_MS)
                }
            }
            Cap.Cancel -> press.light(true)
            Cap.Done -> if (session.canInsert) press.light(true)
        }
    }

    private fun write(press: Press, key: GraphKey) {
        for (other in presses.values) other.hasWritten = false
        if (session.type(key)) {
            press.hasWritten = true
            press.light(true)
            echo.tick()
        }
        press.timer = when {
            session.isHeld -> null
            key == GraphKey.DELETE -> if (!press.hasWritten) null else scope.launch { goOnDeleting() }
            hasLetters(press.cap) -> scope.launch {
                delay(longPressMs)
                openLetters(press, key.char!!)
            }
            key == GraphKey.OPEN && holdsBar && press.hasWritten && session.can(GraphKey.BAR) -> scope.launch {
                delay(longPressMs)
                if (session.retype(GraphKey.BAR)) {
                    press.isOpen = true
                    held.isBar = true
                    echo.holds()
                }
            }
            else -> null
        }
    }

    /** Without a key of its own the bar hides under the bracket. */
    private val holdsBar = Cap.Write(GraphKey.BAR) !in caps

    /** The key of c has the other letters, or the one key there is for all of them. */
    private fun hasLetters(cap: Int) = caps[cap] == Cap.Letter || caps[cap] == Cap.Write(GraphKey.C)

    private suspend fun goOnDeleting() {
        delay(longPressMs)
        var gone = 1
        while (session.goOnDeleting()) {
            echo.tick()
            delay(if (++gone > FAST_AFTER) FAST_MS else REPEAT_MS)
        }
    }

    private fun openLetters(press: Press, letter: Char) {
        // what can be written, and what is there already, without the letter that is being chosen
        if (press.hasWritten) session.retype(null)
        val offered = Formula.LETTERS.filter { session.can(GraphKey.of(it)) }
        if (offered.isEmpty()) return
        press.isOpen = true
        held.letters = LettersHeld(null, offered, session.usedLetters)
        choose(letter)
        press.light(true)
        echo.holds()
    }

    private fun choose(letter: Char?) {
        val row = held.letters ?: return
        val next = letter?.takeIf { it in row.offered }
        if (next == row.chosen) return
        session.retype(next?.let(GraphKey::of))
        held.letters = row.copy(chosen = next)
    }

    /** The finger has gone to ([x], [y]). */
    fun move(finger: Long, x: Float, y: Float) {
        val press = presses[finger] ?: return
        val dx = x - press.x
        if (!press.hasMoved && hypot(dx, y - press.y) >= SLOP) press.hasMoved = true
        when (caps[press.cap]) {
            Cap.Cursor -> slide(press, dx)
            Cap.Cancel, Cap.Done -> if (press.isMeant) press.light(capAt(x, y) == press.cap && (caps[press.cap] == Cap.Cancel || session.canInsert))
            else -> if (press.isOpen && held.letters != null && press.hasMoved) {
                val before = held.letters?.chosen
                choose(letterAt(x, y))
                if (held.letters?.chosen.let { it != null && it != before }) echo.tick()
            }
        }
    }

    /** One place per [STEP] once the finger has gone [SLOP]; it may leave the key. */
    private fun slide(press: Press, dx: Float) {
        if (!press.isMeant || session.isHeld) return
        if (!press.slides) {
            if (abs(dx) < SLOP) return
            press.slides = true
            press.timer?.cancel()
        }
        val to = stepsOf(dx) - press.lost
        var moved = false
        while (press.steps != to) {
            val by = if (to > press.steps) 1 else -1
            if (!session.moveCursor(by)) {
                // the line ends here, but the way back begins at once
                press.lost += to - press.steps
                break
            }
            press.steps += by
            moved = true
        }
        if (moved) echo.tick()
    }

    /** The contact of a finger has become [millimetres] wide. A palm often begins small: then what it wrote goes again. */
    fun spread(finger: Long, millimetres: Float) {
        val press = presses[finger] ?: return
        if (millimetres >= TouchSense.FINGERTIP_MM) press.waits = false
        if (millimetres <= TouchSense.PALM_MM) return
        if (press.hasWritten && !press.isOpen) session.retype(null)
        end(finger)
    }

    /** The finger is lifted at ([x], [y]). */
    fun up(finger: Long, x: Float, y: Float, ms: Long) {
        val press = presses[finger] ?: return
        val cap = caps[press.cap]
        val isThere = capAt(x, y) == press.cap
        if (press.waits) {
            if (ms - press.ms < TouchSense.SHORT_MS && isThere) begin(press)
        }
        if (press.isMeant) release(press, cap, isThere)
        end(finger)
    }

    private fun release(press: Press, cap: Cap, isThere: Boolean) {
        when (cap) {
            Cap.Cursor -> if (!press.slides && !press.repeats) moveCursor(press.side())
            Cap.Cancel -> if (isThere) echo.cancel()
            Cap.Done -> if (isThere) finish()
            Cap.Letter -> held.letters?.chosen?.let { session.letterKey = it }
            is Cap.Write -> Unit
        }
    }

    /** "Fertig". With a mistake it leads there. */
    fun finish() {
        if (session.isHeld) return
        if (session.finish()) {
            echo.confirm()
            echo.done()
        }
    }

    /** The system has taken the finger away, for a gesture of its own or as a palm: what it wrote was not meant. */
    fun cancel(finger: Long) {
        val press = presses[finger] ?: return
        if (press.hasWritten || press.isOpen) session.retype(null)
        end(finger)
    }

    /** The keys go away, or there are others now. */
    fun cancelAll() = presses.keys.toList().forEach(::end)

    private fun end(finger: Long) {
        val press = presses.remove(finger) ?: return
        press.stop()
        press.light(false)
        if (press.isOpen) {
            held.letters = null
            held.isBar = false
        }
        if (presses.isEmpty()) held.isPressed = false
        if (presses.values.none { caps[it.cap] == Cap.Cursor }) held.isCursor = false
    }

    /** What a screen reader does with a key: a press without a finger. */
    fun click(cap: Int): Boolean {
        when (val of = caps[cap]) {
            is Cap.Write -> if (!session.type(of.key)) return false
            Cap.Letter -> if (!session.type(GraphKey.of(session.letterKey))) return false
            Cap.Cursor -> if (!session.moveCursor(1)) return false
            Cap.Cancel -> echo.cancel()
            Cap.Done -> {
                finish()
                return true
            }
        }
        echo.tick()
        return true
    }

    private fun moveCursor(by: Int): Boolean {
        if (session.isHeld || !session.moveCursor(by)) return false
        echo.tick()
        return true
    }

    /** ‹ or ›, whichever half was touched. */
    private fun Press.side(): Int = if (x < middleOf(cap)) -1 else 1

    private fun Press.stop() {
        timer?.cancel()
    }

    private fun Press.light(on: Boolean) {
        if (on == isLit) return
        isLit = on
        echo.light(cap, on)
    }

    companion object {
        const val LONG_PRESS_MS = 400L
        const val REPEAT_MS = 90L

        /** Whoever deletes ten signs wants to delete more. */
        const val FAST_MS = 60L
        const val FAST_AFTER = 10

        /** So far a finger goes before it means a movement, in dp, and so far for each step of it. */
        const val SLOP = 8f
        const val STEP = 12f

        /** How many steps a finger has gone that is [dp] from where it came down. The first one is not nearer than the others. */
        fun stepsOf(dp: Float): Int = ((abs(dp) - SLOP).coerceAtLeast(0f) / STEP).toInt().let { if (dp < 0f) -it else it }
    }
}
