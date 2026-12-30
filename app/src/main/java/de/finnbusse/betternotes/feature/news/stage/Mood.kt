package de.finnbusse.betternotes.feature.news.stage

import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import com.materialkolor.ktx.toColor

/**
 * Colours for things that have one of their own: the spine of a notebook, a folder. Everything else in the films has the hue of the
 * app's accent, see [Light].
 */
internal enum class Mood(hue: Double) {
    NIGHT(276.0),
    DAWN(284.0),
    PLUM(312.0),
    PINE(196.0),
    CLAY(16.0),
    SEA(248.0),
    ;

    val ink: Int = Hct.from(hue, 64.0, 38.0).toColor().toArgb()
}
