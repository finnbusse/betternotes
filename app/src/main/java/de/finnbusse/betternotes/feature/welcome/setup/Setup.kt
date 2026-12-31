package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.welcome.InkButton
import de.finnbusse.betternotes.feature.welcome.WelcomeEnd
import de.finnbusse.betternotes.feature.welcome.WelcomePlace
import de.finnbusse.betternotes.feature.welcome.WelcomeState
import de.finnbusse.betternotes.feature.welcome.before
import de.finnbusse.betternotes.feature.welcome.ink.InkColors
import de.finnbusse.betternotes.feature.welcome.ink.InkWell

/** How the steps are laid out in a window. */
internal class SetupForm(val window: DpSize, val top: Dp, val bottom: Dp) {
    val isNarrow = window.width < 600.dp
    val isLow = window.height < 480.dp

    /** How high the ink stands: the button lies on it. */
    val ink = bottom + if (isLow) 84.dp else if (isNarrow) 112.dp else 128.dp
    val level = ink / (minOf(window.width, window.height) / 2)

    /** What is asked is never wider than this. */
    val width = 720.dp
}

/** What lies on the page of a step: the line that shows how far one is, the question, and what one answers it with. */
@Composable
internal fun BoxScope.SetupPage(state: WelcomeState, ink: InkWell, colors: InkColors, form: SetupForm, onGo: (WelcomePlace) -> Unit) {
    Column(Modifier.fillMaxSize().padding(top = form.top, bottom = form.ink), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(64.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ onGo(state.before()) }, IconButtonDefaults.shapes()) { BnIcon(R.drawable.ms_arrow_back, stringResource(R.string.action_back)) }
            Box(Modifier.weight(1f))
            Spacer(Modifier.size(48.dp))
        }
        StepContent(state.place, Modifier.weight(1f).fillMaxWidth(), depth = { it.ordinal }) { place ->
            Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(place.name, Modifier.semantics { heading() }, style = BnTheme.type.heroSerif)
            }
        }
    }
}

/** What lies on the ink of a step. */
@Composable
internal fun BoxScope.SetupControls(state: WelcomeState, form: SetupForm, onGo: (WelcomePlace) -> Unit, onEnd: (WelcomeEnd) -> Unit) {
    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = form.bottom + 24.dp)) {
        InkButton(stringResource(R.string.welcome_next), {
            if (state.place == WelcomePlace.READY) onEnd(WelcomeEnd.LIBRARY) else onGo(WelcomePlace.entries[state.place.ordinal + 1])
        })
    }
}
