package de.finnbusse.betternotes.feature.news

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.finnbusse.betternotes.app.LocalAppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shows once what is new since the version before, as soon as somebody is in the library in peace:
 * nothing else is open or on its way, and for a moment nobody has touched anything.
 *
 * @param isUsed whether there is anything in the library; null as long as that is not known
 * @param quiet whether the library itself has nothing open and nothing to say
 * @param onAll the way to everything that is new
 */
@Composable
internal fun NewsAfterUpdate(isUsed: Boolean?, quiet: Boolean, onAll: () -> Unit) {
    val app = LocalAppContainer.current
    val news = app.news
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val inPeace by rememberUpdatedState(quiet)
    val backstage = remember { Backstage() }
    val context = LocalContext.current
    val colors = stageColors()
    val density = LocalDensity.current
    val room = newsRoom()
    val rehearse by rememberUpdatedState { feature: Feature ->
        val stage = NewsForm.of(room).stage(room, density.fontScale)
        backstage.prepare(context, colors, stage.width.value, stage.height.value, density.density, Scenes.of(feature))
    }
    LaunchedEffect(news, news.turn, isUsed) {
        if (isUsed == null) return@LaunchedEffect
        // Over a notebook, behind the picker or the lock screen the library is not in front.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            fun isPeace() = inPeace && window.isWindowFocused && !app.restoreLock.isLocked
            while (!news.isOpenedForSomething && news.open.isEmpty()) {
                snapshotFlow { inPeace && window.isWindowFocused }.first { it }
                val rest = if (isPeace()) app.presence.restsIn(REST_MS) else REST_MS
                if (rest > 0) {
                    delay(rest)
                    continue
                }
                val due = news.due(isUsed)
                if (due.isEmpty()) break
                // The film of the first step is painted while nobody waits for it.
                withContext(Dispatchers.Default) { rehearse(due.first().features.first()) }
                // All that took a moment, too: whoever went on meanwhile is not interrupted.
                if (isPeace() && !news.isOpenedForSomething && app.presence.restsIn(REST_MS) <= 0) {
                    news.show(due)
                    break
                }
            }
        }
    }
    val scope = rememberCoroutineScope()
    fun close() {
        scope.launch { news.close() }
    }
    NewsWindow(
        steps = remember(news.open) { news.open.flatMap { it.steps() } },
        onAll = {
            close()
            onAll()
        },
        backstage = backstage,
        // Noted as seen before anything else: whoever goes there has seen it.
        onGo = {
            scope.launch {
                news.close()
                it.go(app)
            }
        },
        onClose = ::close,
    )
}

/** So long nobody has touched anything before something comes by itself. */
private const val REST_MS = 1_000L
