package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.welcome.ink.InkColors
import de.finnbusse.betternotes.feature.welcome.ink.moves
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A new look comes over the page like ink over paper: from where the finger was, until it has reached the last corner. For that a
 * picture of the page is taken just before the look changes, and lies over the new one, which is seen through a growing hole.
 */
@Stable
internal class Spread(private val layer: GraphicsLayer, private val scope: CoroutineScope) {
    /** Where the page was touched last. */
    internal var from = Offset.Unspecified
    private var look: Any? = null
    private var taken: ImageBitmap? = null

    /** The page before, as long as something of it is seen. */
    internal var before: ImageBitmap? by mutableStateOf(null)
        private set
    internal var groundBefore = Color.Unspecified
        private set
    private var ground = Color.Unspecified
    internal val far = Animatable(0f)

    /** Says what is to be changed in the settings with [change], as soon as there is a picture of the page before it: a frame or two. */
    fun over(change: () -> Unit) {
        if (!moves()) return change()
        scope.launch {
            try {
                taken = withTimeoutOrNull(LONGEST_WAIT) { runCatching { layer.toImageBitmap() }.getOrNull() }
            } finally {
                change()
            }
            // What was chosen looks the same as before: then the picture is of no use.
            delay(KEPT)
            taken = null
        }
    }

    /** The page is drawn with [look] and on [ground] from now on. */
    internal fun shown(look: Any, ground: Color) {
        if (this.look != null && this.look != look) {
            before = taken
            taken = null
            groundBefore = this.ground
        }
        this.look = look
        this.ground = ground
    }

    /** Is the page being kept in mind? */
    internal fun Modifier.drawn(ground: Color, isKept: Boolean): Modifier {
        val hole = Path()
        return drawWithContent {
            val old = before
            if (old == null) {
                if (isKept) {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                } else {
                    drawContent()
                }
                return@drawWithContent
            }
            drawRect(groundBefore)
            drawImage(old)
            val at = if (from == Offset.Unspecified) center else from
            hole.around(at, reach(at, size) * far.value)
            clipPath(hole) {
                drawRect(ground)
                this@drawWithContent.drawContent()
            }
        }
    }

    internal suspend fun end() {
        before = null
        far.snapTo(0f)
    }

    private fun reach(at: Offset, size: Size): Float = 1.06f * hypot(max(at.x, size.width - at.x), max(at.y, size.height - at.y))

    /** The edge of ink that spreads: nearly a circle. */
    private fun Path.around(at: Offset, r: Float) {
        rewind()
        for (i in 0 until 96) {
            val turn = 2f * PI.toFloat() * i / 96
            val f = r * (1f + .022f * sin(3f * turn + .6f) + .016f * sin(5f * turn + 2f) + .008f * sin(9f * turn))
            val x = at.x + cos(turn) * f
            val y = at.y + sin(turn) * f
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    private companion object {
        const val LONGEST_WAIT = 300L
        const val KEPT = 900L
    }
}

@Composable
internal fun rememberSpread(): Spread {
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    return remember(layer) { Spread(layer, scope) }
}

/** The page over which [spread] comes. [isKept]: something is chosen on it that changes the look. */
@Composable
internal fun Modifier.spread(spread: Spread, colors: InkColors, isKept: Boolean): Modifier {
    val ground = BnTheme.backdrop
    val look = ground to MaterialTheme.colorScheme.primary
    // Here, not in an effect: the picture is needed in the very frame in which the look changes.
    remember(look) { spread.shown(look, ground) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(spread.before) {
        if (spread.before == null) return@LaunchedEffect
        spread.far.snapTo(0f)
        spread.far.animateTo(1f, spec)
        // The ground under the page goes over by itself, and more slowly.
        withTimeoutOrNull(1500) { while (colors.paperColor != ground) withFrameNanos { } }
        spread.end()
    }
    return this
        .pointerInput(spread) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press) event.changes.firstOrNull()?.let { spread.from = it.position }
                }
            }
        }
        .then(with(spread) { Modifier.drawn(ground, isKept) })
}
