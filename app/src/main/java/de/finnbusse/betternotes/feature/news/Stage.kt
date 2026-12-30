package de.finnbusse.betternotes.feature.news

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.news.stage.Pictures
import de.finnbusse.betternotes.feature.news.stage.Show
import de.finnbusse.betternotes.feature.news.stage.StageColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shows [scene] edge to edge in whatever room it gets, again and again while it is seen and [playing]. When another scene comes the
 * layers sort themselves into it. Where animations are switched off it stands still at the moment that says most. It says nothing to
 * a screen reader: the words beside it do.
 */
@Composable
internal fun Stage(scene: Scene, modifier: Modifier = Modifier, playing: Boolean = true) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        if (width <= 0f || height <= 0f || !constraints.hasBoundedWidth || !constraints.hasBoundedHeight) return@BoxWithConstraints
        val density = LocalDensity.current.density
        val context = LocalContext.current
        val configuration = LocalConfiguration.current
        val colors = stageColors()
        val key = colors.text * 31 + colors.accent
        val show = remember(width, height, density, configuration, key) { Show(Pictures(context, colors, Show.unitOf(width / density, height / density) * density), width, height, density) }
        // Read while drawing only: a new frame composes nothing.
        var frame by remember { mutableLongStateOf(0L) }
        var there by remember(show) { mutableStateOf(false) }
        var alpha by remember(show) { mutableFloatStateOf(0f) }
        LaunchedEffect(show, scene) {
            withContext(Dispatchers.Default) { show.prepare(scene) }
            if (!moves()) show.begin(scene, scene.still) else if (there) show.turnTo(scene) else show.begin(scene)
            there = true
            if (!moves()) alpha = 1f
            frame++
        }
        val lifecycle = LocalLifecycleOwner.current
        LaunchedEffect(show, playing, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (!moves()) return@repeatOnLifecycle
                var last = 0L
                while (true) withFrameNanos { now ->
                    val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .05f)
                    last = now
                    if (there) {
                        if (alpha < 1f) alpha = (alpha + dt / COMES).coerceAtMost(1f)
                        if (playing) show.advance(dt)
                        frame = now
                    }
                }
            }
        }
        val ground = MaterialTheme.colorScheme.surface
        Canvas(Modifier.fillMaxSize()) {
            if (frame < 0L || !there) return@Canvas
            drawIntoCanvas { show.draw(it.nativeCanvas) }
            if (alpha < 1f) drawRect(ground, alpha = 1f - alpha)
        }
    }
}

/** Movements are not switched off in the system. */
private fun moves(): Boolean = ValueAnimator.areAnimatorsEnabled()

/** The first film comes out of the surface in this time (s). */
private const val COMES = .35f

@Composable
internal fun stageColors(): StageColors = StageColors(
    dark = BnTheme.isDark,
    floating = BnTheme.floating.toArgb(),
    card = BnTheme.card.toArgb(),
    chosen = BnTheme.chosen.toArgb(),
    text = MaterialTheme.colorScheme.onSurface.toArgb(),
    quiet = MaterialTheme.colorScheme.onSurfaceVariant.toArgb(),
    accent = MaterialTheme.colorScheme.primary.toArgb(),
    onAccent = MaterialTheme.colorScheme.onPrimary.toArgb(),
)
