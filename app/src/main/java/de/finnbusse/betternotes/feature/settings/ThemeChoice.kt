package de.finnbusse.betternotes.feature.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.core.ui.theme.colorSchemeOf
import de.finnbusse.betternotes.feature.library.components.rememberHaptics

internal val ThemeMode.label: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.settings_theme_system
        ThemeMode.LIGHT -> R.string.settings_theme_light
        ThemeMode.DARK -> R.string.settings_theme_dark
    }

/** Light, dark or as the system: three small pictures of the app itself, in the colours it would have. */
@Composable
internal fun ThemeChoice(settings: AppSettings, onSelect: (ThemeMode) -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val light = remember(settings.dynamicColor, settings.accent, configuration) { colorSchemeOf(context, settings.dynamicColor, settings.accent, dark = false) }
    val dark = remember(settings.dynamicColor, settings.accent, configuration) { colorSchemeOf(context, settings.dynamicColor, settings.accent, dark = true) }
    Row(Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(12.dp)) {
        ThemeCard(ThemeMode.SYSTEM, settings.themeMode, onSelect) {
            miniature(light, dark = false)
            clipRect(left = size.width / 2) { miniature(dark, dark = true) }
        }
        ThemeCard(ThemeMode.LIGHT, settings.themeMode, onSelect) { miniature(light, dark = false) }
        ThemeCard(ThemeMode.DARK, settings.themeMode, onSelect) { miniature(dark, dark = true) }
    }
}

@Composable
private fun RowScope.ThemeCard(mode: ThemeMode, chosen: ThemeMode, onSelect: (ThemeMode) -> Unit, picture: DrawScope.() -> Unit) {
    val haptics = rememberHaptics()
    val scheme = MaterialTheme.colorScheme
    val selected = mode == chosen
    val ring by animateFloatAsState(if (selected) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "theme ring")
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(CardCorner + RingRoom))
            .selectable(selected, remember { MutableInteractionSource() }, LocalIndication.current, role = Role.RadioButton) {
                if (!selected) {
                    haptics.tick()
                    onSelect(mode)
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val line = scheme.outlineVariant
        val ringColour = scheme.onSurface
        Canvas(
            Modifier
                .fillMaxWidth()
                .drawWithContent {
                    drawContent()
                    val stroke = 2.dp.toPx()
                    drawRoundRect(
                        ringColour,
                        Offset(stroke / 2, stroke / 2),
                        Size(size.width - stroke, size.height - stroke),
                        CornerRadius((CardCorner + RingRoom).toPx() - stroke / 2),
                        Stroke(stroke),
                        alpha = ring,
                    )
                }
                .padding(RingRoom)
                .aspectRatio(1.36f)
                .drawWithContent {
                    drawContent()
                    val stroke = 1.dp.toPx()
                    drawRoundRect(line, Offset(stroke / 2, stroke / 2), Size(size.width - stroke, size.height - stroke), CornerRadius(CardCorner.toPx() - stroke / 2), Stroke(stroke))
                }
                .clip(RoundedCornerShape(CardCorner)),
        ) {
            if (mirrored) drawContext.transform.scale(-1f, 1f, center)
            picture()
        }
        Text(
            stringResource(mode.label),
            Modifier.padding(top = 4.dp, bottom = 8.dp),
            style = if (selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge,
            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val CardCorner = 14.dp

/** The ring stands this far around the picture. */
private val RingRoom = 5.dp

/** The library in a few shapes: its navigation, the pane with a heading and notebooks, the button that makes a new one. */
private fun DrawScope.miniature(scheme: ColorScheme, dark: Boolean) {
    val unit = size.width / 100f
    fun box(colour: Color, x: Float, y: Float, width: Float, height: Float, corner: Float) =
        drawRoundRect(colour, Offset(x * unit, y * unit), Size(width * unit, height * unit), CornerRadius(corner * unit))
    val words = scheme.onSurface
    val card = if (dark) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh
    drawRect(scheme.background)
    for ((row, width) in listOf(13f, 10f, 12f).withIndex()) box(words.copy(alpha = 0.3f), 7f, 14f + row * 9f, width, 3f, 1.5f)
    box(BnTheme.paneOf(scheme, dark), 27f, 6f, 100f, 100f, 8f)
    box(words.copy(alpha = 0.85f), 35f, 15f, 24f, 4.5f, 2.25f)
    for (at in 0..2) box(card, 35f + at * 20.5f, 27f, 16.5f, 21f, 3.5f)
    box(scheme.primary, 73f, 55f, 20f, 11f, 5.5f)
}
