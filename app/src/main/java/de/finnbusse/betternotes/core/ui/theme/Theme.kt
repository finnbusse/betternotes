package de.finnbusse.betternotes.core.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ThemeMode

/** True when the app currently renders its dark scheme. */
val LocalIsDark = staticCompositionLocalOf { false }

/** Warm, almost neutral gray that tints every brand scheme's surfaces (calm paper-like backdrop). */
private val BrandNeutral = Color(0xFF8C8782)

/**
 * Colour scheme generated from a brand seed (used when wallpaper colours are off or unavailable):
 * the accent stays true to the seed, surfaces stay quiet warm grays.
 */
fun brandColorScheme(accent: AccentColor, dark: Boolean): ColorScheme = dynamicColorScheme(
    seedColor = Color(accent.seed),
    isDark = dark,
    neutral = BrandNeutral,
    neutralVariant = BrandNeutral,
    style = PaletteStyle.Fidelity,
    specVersion = ColorSpec.SpecVersion.SPEC_2021,
)

/**
 * App theme: Material 3 Expressive with wallpaper based dynamic colour on Android 12+ (optional),
 * the expressive motion scheme (spring physics) and the Google Sans Flex type scale.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BetterNotesTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = true,
    accent: AccentColor = AccentColor.CLAY,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val scheme = remember(dark, dynamicColor, accent, configuration) {
        if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            brandColorScheme(accent, dark)
        }
    }
    CompositionLocalProvider(LocalIsDark provides dark, LocalBnType provides BnTypeExtras()) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = MotionScheme.expressive(),
            typography = BnTypography,
            content = content,
        )
    }
}

@Composable
fun BetterNotesTheme(settings: AppSettings, content: @Composable () -> Unit) =
    BetterNotesTheme(settings.themeMode, settings.dynamicColor, settings.accent, content)

/** Accessors for the non-Material parts of the design system. */
object BnTheme {
    val type: BnTypeExtras
        @Composable @ReadOnlyComposable get() = LocalBnType.current

    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = LocalIsDark.current

    /** Window background behind content panes and behind pages in the editor. */
    val backdrop: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainer

    /** Fill of the large rounded content panes that sit on [backdrop]. */
    val pane: Color
        @Composable @ReadOnlyComposable get() =
            if (LocalIsDark.current) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerLowest
}
