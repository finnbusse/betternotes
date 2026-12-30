package de.finnbusse.betternotes.feature.news

import de.finnbusse.betternotes.feature.news.stage.Mood
import de.finnbusse.betternotes.feature.news.stage.StageScope

/** One small drawn film. It knows nothing about versions or texts. */
internal class Scene(
    /** Without a meaning now: every film has the one colour of the app, see [de.finnbusse.betternotes.feature.news.stage.Light]. */
    val mood: Mood,
    /** How long one round takes. The [Stage] rests at the end of it and lets the layers go back to the beginning by itself. */
    val seconds: Float,
    /** The moment that says most: shown where animations are off. */
    val still: Float,
    /** The picture at a time (s): a pure function of it, from the lowest layer to the highest. */
    val draw: StageScope.(t: Float) -> Unit,
)
