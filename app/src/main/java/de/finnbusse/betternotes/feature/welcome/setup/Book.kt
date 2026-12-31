package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.foundation.Canvas as Drawing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import de.finnbusse.betternotes.feature.paper.chosen
import de.finnbusse.betternotes.feature.welcome.WelcomePlace
import de.finnbusse.betternotes.feature.welcome.WelcomeState
import de.finnbusse.betternotes.feature.welcome.ink.accentOfInk
import de.finnbusse.betternotes.feature.welcome.ink.inkOf
import de.finnbusse.betternotes.feature.welcome.ink.moves

/** Where the room of the notebook ends while it is on its way: px from the upper and the lower edge it is to have, downwards. */
@Stable
internal class BookEdges {
    var above by mutableFloatStateOf(0f)
    var below by mutableFloatStateOf(0f)
}

/**
 * The notebook that stays on the page while the questions go by, and answers everything one does. It fills the room it is given, and
 * goes over softly when that changes. What it does depends on [WelcomeState.place]: it lies there closed with one's name on its label,
 * takes the colour of the ink, opens to be signed, shows its paper, and lies among the other notebooks.
 *
 * An open cover reaches out of the room at the left, and what is just coming at any side: nothing round it may cut it off. Only
 * where [isOverAnswers], and where it is too large for a low room, it runs out softly at the edge of the room.
 */
@Composable
internal fun WelcomeBook(state: WelcomeState, modifier: Modifier = Modifier, isOverAnswers: Boolean = false, edges: BookEdges = remember { BookEdges() }) {
    val context = LocalContext.current
    val app = LocalAppContainer.current
    val density = LocalDensity.current
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val accent = MaterialTheme.colorScheme.accentOfInk
    val ink = remember(accent) { BookTint(inkOf(accent, false).second.toArgb(), inkOf(accent, true).second.toArgb()) }
    val play = remember(state) { BookPlay { state.isLaidOut = it } }
    val painter = remember {
        TextFonts.install(context)
        BookPainter()
    }

    val place = state.place
    val isOpen = place == WelcomePlace.PEN || place == WelcomePlace.PAPER
    val isAmongOthers = place >= WelcomePlace.NOTEBOOKS
    val first = stringResource(R.string.welcome_first_notebook)
    val notebooks = state.notebooks.toList()
    val titles = notebooks.map { it.subject?.let { subject -> stringResource(subject.title) } ?: it.title }
    val covers = remember(notebooks) { coverColors(notebooks).map(::coverOf) }
    // Among others it has to be known by something: without a name by its title.
    val name = state.name.ifBlank { if (isAmongOthers) first else "" }
    val wish = BookWish(
        place, name, notebooks.mapIndexed { i, it -> BookTitle(it.id, titles[i], covers[i]) }, ink, BnTheme.isDark,
        settings.paper.chosen().let { BookPaper(it.template, it.spacing, it.paperColor) },
    )
    val moves = moves()
    SideEffect { play.show(wish, atOnce = !moves) }

    LaunchedEffect(play) {
        snapshotFlow { state.signed.toList() }.collect { play.signed(it, signatureWidthOf(state.thickness), atOnce = !moves()) }
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(play, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                if (moves()) {
                    var last = 0L
                    var goesOn = true
                    while (goesOn) withFrameNanos { now ->
                        goesOn = play.advance(if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .05f))
                        last = now
                    }
                } else {
                    withFrameNanos { play.settle() }
                }
                play.sleep()
            }
        }
    }

    val spoken = listOfNotNull(
        name.ifBlank { first },
        if (isAmongOthers && titles.isNotEmpty()) LocalResources.current.getQuantityString(R.plurals.copy_notebooks, titles.size, titles.size) else null,
    ).plus(if (isAmongOthers) titles else emptyList()).joinToString()
    val owner = stringResource(R.string.welcome_book_owner)
    val signing = stringResource(R.string.welcome_pen_sheet)
    Box(
        modifier
            .onGloballyPositioned {
                val at = it.positionInRoot()
                play.room(at.x, at.y, it.size.width.toFloat(), it.size.height.toFloat(), density.density)
            }
            .semantics {
                contentDescription = spoken
                role = Role.Image
            },
    ) {
        Drawing(Modifier.fillMaxSize()) {
            if (play.frame < 0) return@Drawing
            drawIntoCanvas { painter.draw(it.nativeCanvas, play, signatureWidthOf(state.thickness), owner, isOverAnswers, edges) }
        }
        if (isOpen) {
            Drawing(
                Modifier.fillMaxSize().then(if (place == WelcomePlace.PEN) Modifier.signs(play, state).semantics { contentDescription = signing } else Modifier),
            ) {
                if (play.wet >= 0) drawIntoCanvas { painter.wet(it.nativeCanvas, play) }
            }
            if (place == WelcomePlace.PEN) PointsAtOnce()
        }
    }
}
