package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * How far one is, as a line that somebody draws with a pen across the top: never quite straight, a little thicker where the hand
 * presses. [upTo] (0..1) is read while drawing. What is still to come is only a hair. [spoken]: the same in words.
 */
@Composable
internal fun PenLine(spoken: String, modifier: Modifier = Modifier, upTo: () -> Float) {
    val ink = MaterialTheme.colorScheme.primary
    val hair = MaterialTheme.colorScheme.outlineVariant
    val path = remember { Path() }
    Canvas(modifier.clearAndSetSemantics { contentDescription = spoken }) {
        val end = size.width * upTo().coerceIn(0f, 1f)
        val middle = size.height / 2f
        fun y(x: Float): Float = middle + Hand.sway(x / density) * density
        if (end < size.width) drawLine(hair, Offset(min(end + 6.dp.toPx(), size.width), middle), Offset(size.width, middle), 1.dp.toPx(), StrokeCap.Round)
        if (end <= 1f) return@Canvas
        // Both sides of the stroke, and round where the pen stands.
        val step = 3.dp.toPx()
        val count = max(2, (end / step).toInt())
        fun half(x: Float): Float {
            // It begins with a light touch, and is let go of with one.
            val begins = (x / (14.dp.toPx())).coerceIn(0f, 1f)
            return Hand.press(x / density) * density * (.45f + .55f * begins)
        }
        path.rewind()
        for (i in 0..count) {
            val x = end * i / count
            if (i == 0) path.moveTo(x, y(x) - half(x)) else path.lineTo(x, y(x) - half(x))
        }
        val r = half(end)
        for (k in 1..6) {
            val turn = -PI.toFloat() / 2f + PI.toFloat() * k / 7f
            path.lineTo(end + cos(turn) * r, y(end) + sin(turn) * r)
        }
        for (i in count downTo 0) {
            val x = end * i / count
            path.lineTo(x, y(x) + half(x))
        }
        path.close()
        drawPath(path, ink)
    }
}

/** What a hand does to a line that is meant to be straight, in dp along it. */
private object Hand {
    /** Up and down. */
    fun sway(x: Float): Float = .9f * sin(x * .021f + .4f) + .55f * sin(x * .057f + 1.9f) + .18f * sin(x * .19f)

    /** Half the width of the stroke. */
    fun press(x: Float): Float = 1.75f + .32f * sin(x * .034f + 2.2f) + .2f * sin(x * .083f) + .1f * sin(x * .31f + 1f)
}
