package de.finnbusse.betternotes.feature.welcome.ink

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.VectorConverter
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlinx.coroutines.launch

/** The colours of the ink and of the page round it, as the shader wants them: red, green, blue in 0..1. */
@Stable
internal class InkColors {
    val paper = FloatArray(3)
    val deep = FloatArray(3)
    val royal = FloatArray(3)
    val shine = FloatArray(3)

    /** 0 on light paper … 1 on dark. */
    var dark = 0f

    var paperColor = Color.White
        internal set
    var deepColor = Color.Black
        internal set
    var royalColor = Color.Blue
        internal set

    internal fun set(paper: Color, deep: Color, royal: Color, dark: Float) {
        paperColor = paper
        deepColor = deep
        royalColor = royal
        paper.into(this.paper)
        deep.into(this.deep)
        royal.into(this.royal)
        this.dark = dark
        shine[0] = 1f - .08f * dark
        shine[1] = 1f - .06f * dark
        shine[2] = 1f
    }

    private fun Color.into(out: FloatArray) {
        out[0] = red
        out[1] = green
        out[2] = blue
    }
}

/** The ink of a pen in the hue of [accent]: nearly black where it is deep, and its colour where light comes through. Null: royal blue. */
internal fun inkOf(accent: Color?, dark: Boolean): Pair<Color, Color> {
    val hct = accent?.let { Hct.fromInt(it.toArgb()) }
    // An accent without a colour of its own is the ink of the opening, but quieter: it must not be taken for indigo.
    val hue = if (hct == null || hct.chroma < 9.0) ROYAL else hct.hue
    val chroma = if (hct == null) 78.0 else if (hct.chroma < 9.0) 36.0 else 62.0
    val royal = Hct.from(hue, chroma, if (dark) 43.0 else 34.0)
    val deep = Hct.from(hue, minOf(chroma, 24.0), 4.0)
    return Color(deep.toInt()) to Color(royal.toInt())
}

/** The ink of [accent] on the ground of the app. Goes over softly when either changes. */
@Composable
internal fun rememberInkColors(ink: InkWell, accent: Color?): InkColors {
    val dark = BnTheme.isDark
    val ground = BnTheme.backdrop
    val colors = remember { InkColors() }
    val (deep, royal) = remember(accent, dark) { inkOf(accent, dark) }
    val moving = remember {
        colors.set(ground, deep, royal, if (dark) 1f else 0f)
        listOf(ground, deep, royal).map { Animatable(it, Color.VectorConverter(ColorSpaces.Srgb)) }
    }
    val night = remember { Animatable(if (dark) 1f else 0f) }
    val spec = MaterialTheme.motionScheme.slowEffectsSpec<Color>()
    val soft = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    LaunchedEffect(ground, deep, royal, dark) {
        fun show() {
            colors.set(moving[0].value, moving[1].value, moving[2].value, night.value)
            ink.wake()
        }
        launch { night.animateTo(if (dark) 1f else 0f, soft) { show() } }
        listOf(ground, deep, royal).forEachIndexed { i, to -> launch { moving[i].animateTo(to, spec) { show() } } }
    }
    return colors
}

/** The accent that belongs to the ink of [scheme], see [inkOf]. */
internal val ColorScheme.accentOfInk: Color get() = primary

private const val ROYAL = 272.0
