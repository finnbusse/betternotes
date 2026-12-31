package de.finnbusse.betternotes.feature.welcome.tour

import android.animation.ValueAnimator
import android.graphics.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import de.finnbusse.betternotes.feature.news.stageColors
import kotlinx.coroutines.delay

/**
 * The hand that shows a move on the page. It has frames only while it shows something, and nothing of it is composed or laid out:
 * [scene] and the time are read while drawing. It takes no touch.
 */
@Stable
internal class Ghost {
    private var scene by mutableStateOf<GhostScene?>(null)
    private var time by mutableFloatStateOf(0f)
    private var pen: GhostPen? = null

    /** Something of it is seen. */
    val isThere: Boolean get() = scene != null

    /**
     * Shows [scene] once, for as long as [isFree] says that nobody needs the page. True when it was seen to its end. Without movement
     * the picture that says most stands there for a while.
     */
    suspend fun show(scene: GhostScene, pen: GhostPen, isFree: () -> Boolean): Boolean {
        this.pen = pen
        try {
            if (!ValueAnimator.areAnimatorsEnabled()) {
                time = scene.still
                this.scene = scene
                repeat((STILL_MS / LOOKS_MS).toInt()) {
                    delay(LOOKS_MS)
                    if (!isFree() || this.scene !== scene) return false
                }
                return true
            }
            time = 0f
            this.scene = scene
            val begun = withFrameNanos { it }
            while (true) {
                val t = withFrameNanos { (it - begun) / 1e9f }
                if (this.scene !== scene || !isFree()) return false
                if (t >= scene.seconds) return true
                scene.step(t)
                time = t
            }
        } finally {
            if (this.scene === scene) leave()
        }
    }

    /** It is gone with this call: what it held of the page as well. */
    fun leave() {
        val was = scene ?: return
        scene = null
        was.leave()
    }

    fun draw(canvas: Canvas) {
        val pen = pen ?: return
        scene?.draw(canvas, pen, time)
    }
}

/** Where the ghost of [tour] is seen: over the page and what floats there. [origin] is where the canvas begins in it. */
@Composable
internal fun TourGhost(tour: TourHost, origin: () -> Offset, modifier: Modifier = Modifier) {
    if (tour.run == null) return
    val colors = stageColors()
    SideEffect { tour.colors = colors }
    Spacer(
        modifier.fillMaxSize().drawBehind {
            if (tour.ghost.isThere) drawIntoCanvas {
                val at = origin()
                it.nativeCanvas.save()
                it.nativeCanvas.translate(at.x, at.y)
                tour.ghost.draw(it.nativeCanvas)
                it.nativeCanvas.restore()
            }
        },
    )
}

private const val STILL_MS = 2_600L
private const val LOOKS_MS = 100L
