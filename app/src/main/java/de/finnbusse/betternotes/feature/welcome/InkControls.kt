package de.finnbusse.betternotes.feature.welcome

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp

/**
 * The one button of a page of the welcome. It lies on the ink: paper on ink, the same in the light and in the dark. Where it stays
 * from page to page only its word goes over.
 */
@Composable
internal fun InkButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 56.dp).widthIn(min = 200.dp),
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(PaperOnInk, InkOnPaper, PaperOnInk, InkOnPaper),
        contentPadding = PaddingValues(horizontal = 32.dp, vertical = 14.dp),
    ) { BlurText(label, MaterialTheme.typography.titleMediumEmphasized.copy(lineBreak = LineBreak.Heading), maxLines = 2) }
}

/** The quiet other way, under the button. */
@Composable
internal fun InkLink(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    TextButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = Color.White.copy(alpha = .82f), disabledContentColor = Color.White.copy(alpha = .82f)),
        contentPadding = PaddingValues(horizontal = 20.dp),
    ) { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
}

private val PaperOnInk = Color(0xFFFBF9F6)
private val InkOnPaper = Color(0xFF14161F)
