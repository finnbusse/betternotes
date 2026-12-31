package de.finnbusse.betternotes.feature.news.tryout

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.clearAndSetSemantics
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.news.Backstage
import de.finnbusse.betternotes.feature.news.Feature
import de.finnbusse.betternotes.feature.news.Scene
import de.finnbusse.betternotes.feature.news.Scenes
import de.finnbusse.betternotes.feature.news.Stage

/**
 * The picture of [feature], up to every edge: what one tries oneself where the hand is the point of it ([Tryouts]), a film where not
 * ([Scenes]). There is one stage for all films and one place for all try-outs; from one to the other the picture goes over softly.
 *
 * @param ahead what probably comes next: its film is painted while one looks at [feature]
 */
@Composable
internal fun FeatureStage(
    feature: Feature, modifier: Modifier = Modifier, playing: Boolean = true, ahead: Feature? = null, backstage: Backstage = remember { Backstage() },
) = Box(modifier.clearAndSetSemantics { }) {
    // A try-out that failed is not tried again: its feature has the calm picture then.
    var broken by rememberSaveable { mutableStateOf(emptyList<String>()) }
    fun isTryout(feature: Feature) = feature.id in Tryouts.ids && feature.id !in broken
    val last = remember { Last() }
    val coming = ahead?.takeIf { !isTryout(it) }?.let(Scenes::of)
    val isTryout = isTryout(feature)
    if (isTryout) {
        last.tryout = feature.id
        if (last.film == null) last.film = coming
    } else {
        last.film = Scenes.of(feature)
    }
    // Under a try-out the film before stays, held, until the next one follows it; the first one already waits there, unseen.
    if (!isTryout) last.isSeen = true
    last.film?.let {
        Stage(it, Modifier.fillMaxSize().drawWithContent { if (last.isSeen) drawContent() }, playing && !isTryout, calm = Scenes.sign(feature.icon), ahead = coming, backstage = backstage)
    }
    val haptics by rememberUpdatedState(rememberHaptics())
    AnimatedVisibility(isTryout, Modifier.fillMaxSize(), enter = fadeIn(tween(OVER)), exit = fadeOut(tween(OVER))) {
        last.tryout?.let { id ->
            Tryout(id, Modifier.fillMaxSize(), playing && isTryout, onCatch = { haptics.tick() }, onBroken = { broken = broken + it })
        }
    }
}

/** What was shown last of each kind. */
private class Last {
    var film: Scene? = null
    var tryout: String? = null

    /** A film was already the picture. */
    var isSeen by mutableStateOf(false)
}

/** So long a film and a try-out are seen together (ms). */
private const val OVER = 500
