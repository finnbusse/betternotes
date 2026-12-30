package de.finnbusse.betternotes.feature.news.stage

import androidx.annotation.DrawableRes
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.news.Scene
import kotlin.math.PI
import kotlin.math.sin

/** A page that floats, with [icon] drawn on it in ink: for a feature without a film of its own. */
internal fun signScene(@DrawableRes icon: Int): Scene {
    val mark = Picture(190f, 190f) { icon(icon, 0f, 0f, 180f, colors.light.ink) }
    val shots = arrayOf(Shot(0f, 0f, y = -20f, zoom = .98f, tilt = 44f, turn = -14f), Shot(.4f, 7f, y = -20f, zoom = 1.06f, tilt = 40f, turn = -8f))
    return Scene(Mood.NIGHT, 7.5f, 2f) { t ->
        camera(t, shots)
        sheet(PaperTemplate.GRID, z = 7f * sin(2f * PI.toFloat() * t / 7.5f), under = 3) { picture(mark, 0f, -20f) }
    }
}
