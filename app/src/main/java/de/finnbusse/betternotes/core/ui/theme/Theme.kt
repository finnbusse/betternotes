package de.finnbusse.betternotes.core.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.hct.Hct
import com.materialkolor.ktx.toColor
import com.materialkolor.ktx.toHct
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ThemeMode

/** True when the app currently renders its dark scheme. */
val LocalIsDark = staticCompositionLocalOf { false }

// ---------------------------------------------------------------------------------------------
// "Ink & paper": hand-tuned warm neutrals. Surfaces never take a hue from the accent, so the UI
// stays as quiet as a sheet of paper; the accent only colours the primary action and active states.
// ---------------------------------------------------------------------------------------------

private val InkLight = lightColorScheme(
    primary = Color(0xFF1C1B19), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE9E5DE), onPrimaryContainer = Color(0xFF1C1B19),
    inversePrimary = Color(0xFFE9E5DE),
    secondary = Color(0xFF5F5C56), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE9E6E0), onSecondaryContainer = Color(0xFF1C1B19),
    tertiary = Color(0xFFB4532F), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF8DFD4), onTertiaryContainer = Color(0xFF5A2410),
    background = Color(0xFFF1EFEA), onBackground = Color(0xFF1C1B19),
    surface = Color(0xFFFBFAF8), onSurface = Color(0xFF1C1B19),
    surfaceVariant = Color(0xFFE9E6E0), onSurfaceVariant = Color(0xFF5F5C56),
    surfaceTint = Color(0xFF1C1B19),
    inverseSurface = Color(0xFF31302D), inverseOnSurface = Color(0xFFF4F1EC),
    error = Color(0xFFB3261E), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B),
    outline = Color(0xFF8A867E), outlineVariant = Color(0xFFD9D5CD),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF), surfaceDim = Color(0xFFDDD9D2),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF7F5F1),
    surfaceContainer = Color(0xFFF1EFEA), surfaceContainerHigh = Color(0xFFEBE8E2),
    surfaceContainerHighest = Color(0xFFE4E1DA),
)

private val InkDark = darkColorScheme(
    primary = Color(0xFFF3F0EA), onPrimary = Color(0xFF1C1B19),
    primaryContainer = Color(0xFF3A3835), onPrimaryContainer = Color(0xFFF3F0EA),
    inversePrimary = Color(0xFF1C1B19),
    secondary = Color(0xFFC9C5BD), onSecondary = Color(0xFF31302D),
    secondaryContainer = Color(0xFF383633), onSecondaryContainer = Color(0xFFEDEAE4),
    tertiary = Color(0xFFF0A688), onTertiary = Color(0xFF4A1D0A),
    tertiaryContainer = Color(0xFF6E3018), onTertiaryContainer = Color(0xFFFFDBCD),
    background = Color(0xFF121110), onBackground = Color(0xFFEDEAE4),
    surface = Color(0xFF181716), onSurface = Color(0xFFEDEAE4),
    surfaceVariant = Color(0xFF34322F), onSurfaceVariant = Color(0xFFB5B1A9),
    surfaceTint = Color(0xFFF3F0EA),
    inverseSurface = Color(0xFFEDEAE4), inverseOnSurface = Color(0xFF31302D),
    error = Color(0xFFF2B8B5), onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18), onErrorContainer = Color(0xFFF9DEDC),
    outline = Color(0xFF8F8B83), outlineVariant = Color(0xFF3F3D39),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF3B3936), surfaceDim = Color(0xFF121110),
    surfaceContainerLowest = Color(0xFF0D0C0B), surfaceContainerLow = Color(0xFF1E1D1B),
    surfaceContainer = Color(0xFF232220), surfaceContainerHigh = Color(0xFF2D2B29),
    surfaceContainerHighest = Color(0xFF383633),
)

/** The monochrome signature scheme: black ink on warm paper (white ink on charcoal in the dark). */
fun inkColorScheme(dark: Boolean): ColorScheme = if (dark) InkDark else InkLight

/**
 * Paper-neutral surfaces with an accent derived from [seed]: the primary colour is a deep, rich
 * tone of the seed's hue (a coloured ink), containers are faint tints of it. Used for wallpaper
 * colours and for the selectable accents.
 */
fun accentColorScheme(seed: Color, dark: Boolean): ColorScheme {
    val paper = inkColorScheme(dark)
    val harmony = dynamicColorScheme(
        seedColor = seed,
        isDark = dark,
        style = PaletteStyle.TonalSpot,
        specVersion = ColorSpec.SpecVersion.SPEC_2021,
    )
    val hct = seed.toHct()
    val chroma = minOf(hct.chroma, 44.0)
    fun tone(tone: Double, c: Double = chroma) = Hct.from(hct.hue, c, tone).toColor()
    val primary = if (dark) tone(86.0, minOf(chroma, 30.0)) else tone(27.0)
    return paper.copy(
        primary = primary,
        onPrimary = if (dark) tone(18.0, minOf(chroma, 30.0)) else Color.White,
        primaryContainer = if (dark) tone(28.0, minOf(chroma, 22.0)) else tone(92.0, minOf(chroma, 18.0)),
        onPrimaryContainer = if (dark) tone(92.0, minOf(chroma, 20.0)) else tone(18.0),
        inversePrimary = if (dark) tone(27.0) else tone(86.0, minOf(chroma, 30.0)),
        tertiary = harmony.tertiary,
        onTertiary = harmony.onTertiary,
        tertiaryContainer = harmony.tertiaryContainer,
        onTertiaryContainer = harmony.onTertiaryContainer,
        surfaceTint = primary,
    )
}

/** Scheme for a selectable accent; [AccentColor.INK] is the monochrome signature look. */
fun brandColorScheme(accent: AccentColor, dark: Boolean): ColorScheme =
    if (accent == AccentColor.INK) inkColorScheme(dark) else accentColorScheme(Color(accent.seed), dark)

/** The scheme of these settings, light or [dark]: the accent of the wallpaper where that decides it, else the chosen one. */
fun colorSchemeOf(context: Context, dynamicColor: Boolean, accent: AccentColor, dark: Boolean): ColorScheme =
    if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        accentColorScheme(Color(context.getColor(android.R.color.system_accent1_500)), dark)
    } else {
        brandColorScheme(accent, dark)
    }

/**
 * App theme: Material 3 Expressive (spring motion scheme, Google Sans Flex type scale) on the
 * ink & paper palette. With [dynamicColor] on Android 12+ the accent follows the wallpaper while
 * surfaces stay paper-neutral; otherwise [accent] is used.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BetterNotesTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = true,
    accent: AccentColor = AccentColor.INK,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val scheme = remember(dark, dynamicColor, accent, configuration) { colorSchemeOf(context, dynamicColor, accent, dark) }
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

/**
 * Semantic surface tokens and extras of the design system. Screens are built from these four
 * surface levels – use them instead of raw `surfaceContainer*` roles:
 *
 * [backdrop] (window) → [pane] (large rounded content area) → [card] (items inside a pane),
 * plus [floating] for chrome that hovers above content.
 */
object BnTheme {
    val type: BnTypeExtras
        @Composable @ReadOnlyComposable get() = LocalBnType.current

    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = LocalIsDark.current

    /** Window background, also behind pages in the editor. */
    val backdrop: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background

    /**
     * Ink of a mark that lies on [paper] (a chosen page, the frame of a selection): dark on light paper
     * and light on dark paper, whatever the theme.
     */
    @Composable @ReadOnlyComposable
    fun paperInk(paper: Int): Color =
        if (PaperColors.isDark(paper) == LocalIsDark.current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.inversePrimary

    /** Large rounded content panes sitting on [backdrop]. */
    val pane: Color
        @Composable @ReadOnlyComposable get() = paneOf(MaterialTheme.colorScheme, LocalIsDark.current)

    /** [pane] in a scheme that need not be the one the app has now. */
    fun paneOf(scheme: ColorScheme, dark: Boolean): Color = if (dark) scheme.surfaceContainerLow else scheme.surfaceContainerLowest

    /** Cards, rows and chips inside a [pane]. */
    val card: Color
        @Composable @ReadOnlyComposable get() =
            if (LocalIsDark.current) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow

    /** Selected/pressed state of a [card]-level element (neutral, never tinted). */
    val cardSelected: Color
        @Composable @ReadOnlyComposable get() =
            if (LocalIsDark.current) MaterialTheme.colorScheme.surfaceBright else MaterialTheme.colorScheme.surfaceContainerHighest

    /**
     * The chosen one of several equal options (neutral, never tinted). In the dark the step from
     * [card] has to be bigger than in the light to read as "chosen".
     */
    val chosen: Color
        @Composable @ReadOnlyComposable get() =
            if (LocalIsDark.current) {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f).compositeOver(MaterialTheme.colorScheme.surfaceContainerHighest)
            } else {
                cardSelected
            }

    /** Floating chrome: toolbars, pills, popovers (pair with `BnFloatingSurface`). */
    val floating: Color
        @Composable @ReadOnlyComposable get() =
            if (LocalIsDark.current) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLowest

    /**
     * Ground of a keyboard the app draws itself: as [floating], but in the light darker than that, so
     * that white keys stand out from it.
     */
    val keyboard: Color
        @Composable @ReadOnlyComposable get() =
            if (LocalIsDark.current) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceVariant

    /** Its keys, and chips on the same ground; … */
    val key: Color
        @Composable @ReadOnlyComposable get() = if (LocalIsDark.current) KeyDark else KeyLight

    /** … the keys with digits, which are the easiest to find; … */
    val keyDigit: Color
        @Composable @ReadOnlyComposable get() = if (LocalIsDark.current) KeyDigitDark else MaterialTheme.colorScheme.surfaceContainerLowest

    /** … and a key that does nothing at the moment. */
    val keyOff: Color
        @Composable @ReadOnlyComposable get() = if (LocalIsDark.current) MaterialTheme.colorScheme.surfaceContainerHighest else KeyOffLight
}

// The tones of keys lie between the levels of the schemes: from the keyboard 1.4 to 1, and 1.7 to 1 for digits.
private val KeyDark = Color(0xFF43413D)
private val KeyLight = Color(0xFFD3CFC6)
private val KeyDigitDark = Color(0xFF504E49)
private val KeyOffLight = Color(0xFFE0DCD4)
