package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.feature.welcome.WelcomePlace

/**
 * How the steps are laid out in a window. Where it is wider than high the notebook lies at the left and the question with its answers
 * at the right; else the question is at the top, the notebook in the middle, and the answers are under it. [bottom] is what the
 * system takes there, with the keyboard.
 */
internal data class SetupForm(val window: DpSize, val top: Dp, val bottom: Dp, private val fontScale: Float = 1f) {
    val isNarrow = window.width < 600.dp
    val isLow = window.height < 480.dp

    /** The notebook lies beside the question, not under it. */
    val isWide = window.width > window.height && window.width >= 600.dp

    /** A tablet that lies: everything may be a little larger. */
    private val isLarge = window.width >= 1400.dp && window.height >= 900.dp

    /** The keyboard is there: what is left belongs to what one types. */
    val isTyping = bottom > 120.dp

    /** How high the ink stands: the button lies on it. */
    val ink = bottom + when {
        isTyping -> if (isLow) 72.dp else 88.dp
        isLow -> 84.dp
        isNarrow -> 112.dp
        else -> 128.dp
    }

    /** On the last page there are two ways on, one under the other; beside each other where it is low and wide enough for both, and there the ink falls away. */
    val isBeside = isLow && !isNarrow
    private val lastInk = ink + if (isBeside) 28.dp * fontScale.coerceIn(1f, 2f) else if (isLow) 36.dp else 28.dp

    /** From the edge of the ink to its button. */
    val button = bottom + if (isTyping) 12.dp else if (isLow) 14.dp else if (isNarrow) 24.dp else 32.dp

    fun ink(place: WelcomePlace): Dp = if (place == WelcomePlace.READY) lastInk else ink

    /** The same as the ink counts it. */
    fun level(place: WelcomePlace): Float = ink(place) / (minOf(window.width, window.height) / 2)

    /** The line across the top with the way back. Where there is only room for what one types it goes. */
    val hasBar = !(isLow && isTyping)
    val bar = if (!hasBar) 0.dp else if (isLow) 48.dp else 64.dp

    val side = if (isNarrow) 24.dp else if (isLow) 32.dp else 48.dp

    /** The question and its answers are never wider than this. */
    val column = (if (isWide) window.width / 2 - side else window.width - side * 2).coerceAtMost(if (isLarge) 520.dp else if (isWide) 460.dp else 480.dp)

    /** From one page to the next: the finger moves them by this, and no two lie on top of each other. */
    val stride = if (isNarrow) window.width else column + 72.dp

    /**
     * The notebook is not made smaller than this, what is under it scrolls instead. Where one signs it needs the room; where there is
     * only room for what one types it takes what is left over.
     */
    fun smallestBook(place: WelcomePlace): Dp = when {
        isTyping && isLow -> 0.dp
        isTyping || isLow && place != WelcomePlace.PEN -> 96.dp
        else -> 132.dp
    }

    /** Between the question, the notebook and the answers. */
    val gap = if (isLow || isTyping) 12.dp else if (isNarrow) 16.dp else 28.dp

    /** The button keeps its width from page to page, as far as its words fit into it. */
    val leastButton = if (isNarrow || isLow) 224.dp else 272.dp

    val questionSize = if (isLow) 28f else if (isNarrow) 34f else if (isLarge) 54f else 44f
}
