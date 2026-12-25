package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine

/** How long the pen has to rest before the chrome comes back and the page may move. */
internal const val PEN_HAS_RESTED_MS = 500L

/**
 * The room the chrome leaves for the page: [live] as long as nobody writes. The pen owns the page.
 * From the moment one is at work ([isDrawing], asked whenever the canvas is laid out) the page
 * keeps the room it has, whatever opens or lands beside it; once the pen has rested it glides the
 * rest of the way, in one go. Only read while laying out: nothing of this composes. And a pen that
 * comes down or goes up lays nothing out: that happens at every stroke.
 *
 * @param beyond what lies at the end of the window and is no desk for two notebooks: the page panel beside them, the keyboard below them
 * @property bar what a bar that comes and goes below the chrome takes at the top. Pages go on under it
 *   and do not move for it; what else is shown in their place begins below it.
 */
@Stable
internal class PageRoom(
    private val live: State<PaddingValues>,
    private val beyond: () -> Dp = { 0.dp },
    val bar: () -> Dp = { 0.dp },
    private val isDrawing: () -> Boolean,
) : PaddingValues {
    /** What the canvas was given last, edge by edge: left, top, right, bottom, and what was no desk. */
    private val given = Array<Dp?>(5) { null }
    private var direction = LayoutDirection.Ltr

    /** The pen is at work or has not rested yet: the page keeps what it was [given]. */
    private var isHeld = false

    /** The room the pen has kept, and how much of the way from there is left. */
    private class Glide(val from: Array<Dp?>, val left: Animatable<Float, *>)

    private var glide by mutableStateOf<Glide?>(null)

    private fun now(edge: Int): Dp = live.value.run {
        when (edge) {
            0 -> calculateLeftPadding(direction)
            1 -> calculateTopPadding()
            2 -> calculateRightPadding(direction)
            3 -> calculateBottomPadding()
            else -> beyond()
        }
    }

    private fun give(edge: Int): Dp {
        // Both are read in any case: the canvas has to hear of the next change.
        val end = now(edge)
        val glide = glide
        val before = given[edge]
        if (before != null && (isHeld || isDrawing())) return before
        val from = glide?.from?.get(edge)
        val room = if (from == null) end else lerp(end, from, glide.left.value).coerceAtLeast(0.dp)
        given[edge] = room
        return room
    }

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp {
        direction = layoutDirection
        return give(0)
    }

    override fun calculateTopPadding(): Dp = give(1)

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp {
        direction = layoutDirection
        return give(2)
    }

    override fun calculateBottomPadding(): Dp = give(3)

    /** What two notebooks leave free at the end of the window: they share the rest. */
    fun apart(): Dp = give(4)

    /** Lets the page stand still while [drawing] and brings it to where it belongs by [spring] afterwards. */
    suspend fun follow(drawing: Flow<Boolean>, spring: AnimationSpec<Float>) = drawing.collectLatest { on ->
        if (on) {
            isHeld = true
        } else if (isHeld || glide != null) {
            delay(PEN_HAS_RESTED_MS)
            isHeld = false
            if (given.indices.any { given[it] != null && given[it] != now(it) }) {
                val left = Animatable(1f)
                glide = Glide(given.copyOf(), left)
                left.animateTo(0f, spring)
            }
            glide = null
        }
    }
}

/** [live] for the canvas whose pens are at work while one of [drawing] says so. */
@Composable
internal fun rememberPageRoom(live: PaddingValues, drawing: List<StateFlow<Boolean>>, apart: () -> Dp = { 0.dp }, bar: () -> Dp = { 0.dp }): PageRoom {
    val latest = rememberUpdatedState(live)
    val pens by rememberUpdatedState(drawing)
    val beyond by rememberUpdatedState(apart)
    val below by rememberUpdatedState(bar)
    val room = remember { PageRoom(latest, { beyond() }, { below() }) { pens.any { it.value } } }
    val spring = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(room, drawing) { room.follow(combine(drawing) { pen -> pen.any { it } }, spring) }
    return room
}
