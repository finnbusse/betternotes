package de.finnbusse.betternotes.feature.news

import android.animation.ValueAnimator
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What has been painted for the films of one window: kept from before it opens until it is closed, so that the first film is ready
 * when somebody sees it. Holds no more than the film that is shown and the next one ([Show] lets go of the rest).
 */
internal class Backstage {
    private var pictures: Pictures? = null
    private var unit = 0f
    private var key = 0

    /** The films that are painted in [pictures]. */
    private val ready = HashSet<Scene>()

    /** The pictures for a stage where a point of a page is [unit] px. A little more or less changes nothing one could see. */
    @Synchronized
    fun pictures(context: Context, colors: StageColors, unit: Float): Pictures {
        val key = (context.resources.configuration.hashCode() * 31 + colors.text) * 31 + colors.accent
        pictures?.let { if (key == this.key && abs(unit / this.unit - 1f) < SAME) return it }
        ready.clear()
        this.key = key
        this.unit = unit
        return Pictures(context, colors, unit).also { pictures = it }
    }

    @Synchronized
    fun isReady(scene: Scene): Boolean = scene in ready

    @Synchronized
    private fun note(scene: Scene) {
        ready += scene
    }

    /** Paints [scene] for a stage of [width] x [height] dp before there is one. Not on the main thread. */
    fun prepare(context: Context, colors: StageColors, width: Float, height: Float, density: Float, scene: Scene) {
        runCatching {
            val show = Show(pictures(context, colors, Show.unitOf(width, height) * density), width * density, height * density, density)
            if (show.prepare(scene, onlyStill = !moves()) === scene) note(scene)
        }
    }

    /** The window is closed: nothing is kept for a next one. */
    @Synchronized
    fun clear() {
        pictures = null
        ready.clear()
    }

    private companion object {
        const val SAME = .12f
    }
}

/**
 * Shows [scene] edge to edge in whatever room it gets, again and again while it is seen and [playing]. When another scene comes the
 * layers sort themselves into it. The first one, when it is not painted yet, comes softly as soon as it is: until then nothing is here,
 * for what one sees before must not be darker or lighter than the film. Where animations are switched off it stands still at the moment
 * that says most. It says nothing to a screen reader: the words beside it do.
 *
 * @param calm what is shown when [scene] cannot be
 * @param ahead what probably comes next: painted while one looks at [scene]
 */
@Composable
internal fun Stage(
    scene: Scene, modifier: Modifier = Modifier, playing: Boolean = true, calm: Scene? = null, ahead: Scene? = null,
    backstage: Backstage = remember { Backstage() },
) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        if (width <= 0f || height <= 0f || !constraints.hasBoundedWidth || !constraints.hasBoundedHeight) return@BoxWithConstraints
        val density = LocalDensity.current.density
        val context = LocalContext.current
        val configuration = LocalConfiguration.current
        val colors = stageColors()
        val key = colors.text * 31 + colors.accent
        var isReady = false
        val show = remember(width, height, density, configuration, key) {
            // Without a stage the words are still there.
            runCatching {
                Show(backstage.pictures(context, colors, Show.unitOf(width / density, height / density) * density), width, height, density).also {
                    it.calm = calm
                    isReady = backstage.isReady(scene)
                    if (isReady) it.begin(scene, if (moves()) 0f else scene.still)
                }
            }.getOrNull()
        } ?: return@BoxWithConstraints
        val seen = remember(show) { Animatable(if (isReady) 1f else 0f) }
        // Read while drawing only: a new frame composes nothing.
        var frame by remember { mutableLongStateOf(0L) }
        LaunchedEffect(show, scene, calm, ahead) {
            show.calm = calm
            val moves = moves()
            val film = withContext(Dispatchers.Default) { show.prepare(scene, onlyStill = !moves) }
            if (moves) show.turnTo(film) else show.begin(film, film.still)
            frame++
            if (seen.value < 1f) launch { seen.animateTo(1f, tween(COMES)) }
            if (ahead != null) withContext(Dispatchers.Default) { show.prepare(ahead, onlyStill = !moves) }
        }
        val lifecycle = LocalLifecycleOwner.current
        LaunchedEffect(show, playing, lifecycle) {
            if (playing) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (!moves()) return@repeatOnLifecycle
                var last = 0L
                while (true) withFrameNanos { now ->
                    val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .05f)
                    last = now
                    show.advance(dt)
                    frame = now
                }
            }
        }
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = seen.value }) {
            if (frame >= 0L) drawIntoCanvas { show.draw(it.nativeCanvas) }
        }
    }
}

/** So long the first picture of a stage needs to come (ms). */
internal const val COMES = 200

/** Movements are not switched off in the system. */
private fun moves(): Boolean = ValueAnimator.areAnimatorsEnabled()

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
