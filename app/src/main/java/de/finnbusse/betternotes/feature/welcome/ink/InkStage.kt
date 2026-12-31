package de.finnbusse.betternotes.feature.welcome.ink

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

/**
 * The window of the welcome: a page with [page] on it, [ink] over it, and [above] on the ink. What lies on the page is bent by the
 * clear drop. A finger that begins near the ink pulls it ([isPulled]), or takes the free drop, unless something in [page] or [above]
 * wanted the touch. [onTap]: it only touched the ink.
 *
 * Frames are made only while the ink moves and the app is in front; a new one composes nothing.
 */
@Composable
internal fun InkStage(
    ink: InkWell, colors: InkColors, modifier: Modifier = Modifier, isPulled: Boolean = false, onTap: () -> Unit = {}, page: @Composable BoxScope.() -> Unit,
    above: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val shader = remember { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) InkShader.create() else null }
    val painted = remember { PaintedInk() }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(ink, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                if (moves()) {
                    var last = 0L
                    var goesOn = true
                    while (goesOn) withFrameNanos { now ->
                        goesOn = ink.advance(if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .05f))
                        last = now
                    }
                } else {
                    withFrameNanos { ink.settle() }
                }
                ink.sleep()
            }
        }
    }
    val tapped by rememberUpdatedState(onTap)
    val pulls = if (!isPulled) Modifier else Modifier.pointerInput(ink) {
        awaitEachGesture {
            val first = awaitFirstDown()
            fun x(at: Float) = (at - size.width / 2f) / ink.unit
            fun y(at: Float) = (at - size.height / 2f) / ink.unit
            val atX = x(first.position.x)
            val atY = y(first.position.y)
            val takes = ink.take(atX, atY)
            if (!takes && !ink.down(atX, atY)) {
                if (atY > ink.surface(atX)) ink.ring(atX, atY, .8f)
                return@awaitEachGesture
            }
            first.consume()
            var isTap = !takes
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                    // The system took it away: it was a hand, or a gesture that is not for the app.
                    if (change.isConsumed) isTap = false
                    if ((change.position - first.position).getDistance() > viewConfiguration.touchSlop) isTap = false
                    if (change.uptimeMillis - first.uptimeMillis > viewConfiguration.longPressTimeoutMillis) isTap = false
                    change.consume()
                    ink.move(x(change.position.x), y(change.position.y))
                    if (!change.pressed) break
                }
            } finally {
                ink.up()
            }
            if (isTap) tapped()
        }
    }
    Box(
        modifier.fillMaxSize().clipToBounds()
            .onSizeChanged { ink.fit(it.width.toFloat(), it.height.toFloat(), with(density) { TEAR.toPx() }) }
            .then(pulls),
    ) {
        val layer = if (shader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Modifier.graphicsLayer {
                // read here, so that the layer is made anew with every picture and nothing else is
                if (ink.frame >= 0 && size.width > 0f) renderEffect = shader.effect(ink, colors, size.width, size.height).asComposeRenderEffect()
            }.drawBehind { if (ink.frame >= 0) drawRect(colors.paperColor) }
        } else {
            Modifier.drawWithContent {
                if (ink.frame < 0) return@drawWithContent
                if (!ink.isOpen) {
                    drawRect(colors.paperColor)
                    drawContent()
                }
                with(painted) { draw(ink, colors) }
            }
        }
        Box(Modifier.fillMaxSize().then(layer), content = page)
        above()
    }
}

/** Movements are not switched off in the system. */
internal fun moves(): Boolean = ValueAnimator.areAnimatorsEnabled()

/** So far one pulls until the drop tears off. */
private val TEAR = 150.dp
