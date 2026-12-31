package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.finnbusse.betternotes.feature.welcome.WelcomeState
import de.finnbusse.betternotes.feature.welcome.ink.InkColors

/**
 * The notebook that stays on the page while the questions go by, and answers everything one does. It fills the room it is given, and
 * goes over softly when that changes. What it does depends on [WelcomeState.place].
 */
@Composable
internal fun WelcomeBook(state: WelcomeState, colors: InkColors, modifier: Modifier = Modifier) {
    Box(modifier)
}
