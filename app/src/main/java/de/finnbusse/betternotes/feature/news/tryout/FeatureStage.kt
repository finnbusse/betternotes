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
import androidx.compose.ui.semantics.clearAndSetSemantics
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.news.Feature
import de.finnbusse.betternotes.feature.news.Scene
import de.finnbusse.betternotes.feature.news.Scenes
import de.finnbusse.betternotes.feature.news.Stage

/**
 * The picture of [feature], up to every edge: what one tries oneself where the hand is the point of it ([Tryouts]), a film where not
 * ([Scenes]). There is one stage for all films and one place for all try-outs; from one to the other the picture goes over softly.
 */
@Composable
internal fun FeatureStage(feature: Feature, modifier: Modifier = Modifier, playing: Boolean = true) = Box(modifier.clearAndSetSemantics { }) {
    var broken by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val isTryout = feature.id in Tryouts.ids && feature.id !in broken
    val last = remember { Last() }
    if (isTryout) last.tryout = feature.id else last.film = Scenes.of(feature.id) ?: Scenes.sign(feature.icon)
    val haptics by rememberUpdatedState(rememberHaptics())
    // The film before stays below, held, until the next one follows it.
    last.film?.let { Stage(it, Modifier.fillMaxSize(), playing && !isTryout) }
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
}

/** So long a film and a try-out are seen together (ms). */
private const val OVER = 500
