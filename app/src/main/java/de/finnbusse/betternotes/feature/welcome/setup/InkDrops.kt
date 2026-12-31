package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.core.ui.theme.brandColorScheme
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.settings.label
import de.finnbusse.betternotes.feature.welcome.ink.inkOf
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The inks one can choose, each as a drop of it that has fallen on the paper. The [chosen] one is larger, and has a line round it. */
@Composable
internal fun InkDrops(chosen: AccentColor?, onChoose: (AccentColor) -> Unit, modifier: Modifier = Modifier, isCentred: Boolean = true) {
    val haptics = rememberHaptics()
    val dark = BnTheme.isDark
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val ring = MaterialTheme.colorScheme.outline
    val spoken = stringResource(R.string.welcome_look_ink)
    // The line round the first one, not the room it has, begins where the answers do.
    Row(
        modifier.offset(x = if (isCentred) 0.dp else RING - DropRoom / 2).selectableGroup().semantics { contentDescription = spoken },
        Arrangement.spacedBy(0.dp, if (isCentred) Alignment.CenterHorizontally else Alignment.Start),
    ) {
        AccentColor.entries.forEach { accent ->
            val isChosen = accent == chosen
            val large = remember { Animatable(if (isChosen) 1f else 0f) }
            LaunchedEffect(isChosen) { large.animateTo(if (isChosen) 1f else 0f, spec) }
            val label = stringResource(accent.label)
            val (deep, royal) = remember(accent, dark) { inkOf(brandColorScheme(accent, dark).primary, dark) }
            // Where ink lies thick it is nearly black, and so is the one without a colour.
            val color = lerp(royal, deep, if (accent == AccentColor.INK && !dark) .55f else .06f)
            val shape = remember(accent) { Blot(accent.ordinal) }
            Canvas(
                Modifier.weight(1f, fill = false).widthIn(max = DropRoom).fillMaxWidth().height(DropRoom).selectable(isChosen, remember { MutableInteractionSource() }, null, role = Role.RadioButton) {
                    haptics.tick()
                    onChoose(accent)
                }.semantics { contentDescription = label },
            ) {
                val u = large.value
                val r = DROP.toPx() + 3.5.dp.toPx() * u
                blot(shape, r, color)
                if (u > .02f) drawPath(shape.path(center, r + 4.5.dp.toPx() * u), ring.copy(alpha = ring.alpha * u.coerceIn(0f, 1f)), style = Stroke(2.dp.toPx()))
            }
        }
    }
}

/** A drop of [color] on paper. It is still wet: a little of the window is seen in it. */
private fun DrawScope.blot(shape: Blot, r: Float, color: Color) {
    drawPath(shape.path(center, r), color)
    drawArc(
        Color.White.copy(alpha = .34f), 196f, 62f, false,
        center - Offset(r * .64f, r * .64f), Size(r * 1.28f, r * 1.28f),
        style = Stroke(r * .13f, cap = StrokeCap.Round),
    )
}

/** The outline of a drop that fell on paper: nearly round, and each one in its own way. */
private class Blot(private val number: Int) {
    private val path = Path()

    fun path(at: Offset, r: Float): Path {
        path.rewind()
        for (i in 0 until POINTS) {
            val turn = 2f * PI.toFloat() * i / POINTS
            val far = r * (1f + .035f * sin(2f * turn + number * 1.7f) + .03f * sin(3f * turn + number * 2.9f + 1f) + .012f * sin(5f * turn + number))
            val x = at.x + cos(turn) * far
            val y = at.y + sin(turn) * far
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    private companion object {
        const val POINTS = 72
    }
}

private val DropRoom = 56.dp
private val DROP = 14.5.dp

/** As far as the line round the chosen drop reaches from its middle. */
private val RING = 24.dp
