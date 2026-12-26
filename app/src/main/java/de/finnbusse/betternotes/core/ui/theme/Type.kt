package de.finnbusse.betternotes.core.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R

/**
 * Google Sans Flex (variable: wght, opsz, wdth, slnt, ROND) is the UI typeface; Newsreader
 * (variable: wght, opsz) is the editorial serif used sparingly for hero lines and titles.
 */
@OptIn(ExperimentalTextApi::class)
private fun flex(opticalSize: Float, roundness: Float = 0f): FontFamily = FontFamily(
    listOf(300, 400, 500, 600, 700, 800).map { weight ->
        Font(
            resId = R.font.google_sans_flex,
            weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(
                FontVariation.weight(weight),
                FontVariation.Setting("opsz", opticalSize),
                FontVariation.Setting("ROND", roundness),
            ),
        )
    },
)

@OptIn(ExperimentalTextApi::class)
private fun newsreader(opticalSize: Float): FontFamily = FontFamily(
    listOf(400, 500, 600).flatMap { weight ->
        listOf(
            Font(
                resId = R.font.newsreader,
                weight = FontWeight(weight),
                variationSettings = FontVariation.Settings(
                    FontVariation.weight(weight),
                    FontVariation.Setting("opsz", opticalSize),
                ),
            ),
            Font(
                resId = R.font.newsreader_italic,
                weight = FontWeight(weight),
                style = FontStyle.Italic,
                variationSettings = FontVariation.Settings(
                    FontVariation.weight(weight),
                    FontVariation.Setting("opsz", opticalSize),
                ),
            ),
        )
    },
)

private val FlexDisplay = flex(opticalSize = 48f)
private val FlexHeadline = flex(opticalSize = 28f)
private val FlexTitle = flex(opticalSize = 18f)
private val FlexText = flex(opticalSize = 14f)

/** Rounded cut of the UI typeface for numerals and playful, expressive moments. */
val FlexRounded: FontFamily = flex(opticalSize = 24f, roundness = 100f)

private val SerifDisplay = newsreader(opticalSize = 72f)
private val SerifText = newsreader(opticalSize = 16f)

private val base = Typography()

private fun TextStyle.with(family: FontFamily, weight: Int, tracking: Float? = null): TextStyle = copy(
    fontFamily = family,
    fontWeight = FontWeight(weight),
    letterSpacing = tracking?.sp ?: letterSpacing,
)

/**
 * Material 3 Expressive type scale: baseline styles plus "emphasized" companions. Emphasis is
 * semibold (600), never bold – the interface should read as calm, not loud.
 */
val BnTypography: Typography = Typography(
    displayLarge = base.displayLarge.with(FlexDisplay, 400, -0.5f),
    displayMedium = base.displayMedium.with(FlexDisplay, 400, -0.25f),
    displaySmall = base.displaySmall.with(FlexDisplay, 400, 0f),
    headlineLarge = base.headlineLarge.with(FlexHeadline, 500, 0f),
    headlineMedium = base.headlineMedium.with(FlexHeadline, 500, 0f),
    headlineSmall = base.headlineSmall.with(FlexHeadline, 500, 0f),
    titleLarge = base.titleLarge.with(FlexTitle, 500, 0f),
    titleMedium = base.titleMedium.with(FlexTitle, 500, 0.1f),
    titleSmall = base.titleSmall.with(FlexTitle, 500, 0.1f),
    bodyLarge = base.bodyLarge.with(FlexText, 400, 0.15f),
    bodyMedium = base.bodyMedium.with(FlexText, 400, 0.15f),
    bodySmall = base.bodySmall.with(FlexText, 400, 0.2f),
    labelLarge = base.labelLarge.with(FlexText, 500, 0.1f),
    labelMedium = base.labelMedium.with(FlexText, 500, 0.3f),
    labelSmall = base.labelSmall.with(FlexText, 500, 0.3f),
    displayLargeEmphasized = base.displayLarge.with(FlexDisplay, 500, -0.5f),
    displayMediumEmphasized = base.displayMedium.with(FlexDisplay, 500, -0.25f),
    displaySmallEmphasized = base.displaySmall.with(FlexDisplay, 500, 0f),
    headlineLargeEmphasized = base.headlineLarge.with(FlexHeadline, 600, 0f),
    headlineMediumEmphasized = base.headlineMedium.with(FlexHeadline, 600, 0f),
    headlineSmallEmphasized = base.headlineSmall.with(FlexHeadline, 600, 0f),
    titleLargeEmphasized = base.titleLarge.with(FlexTitle, 600, 0f),
    titleMediumEmphasized = base.titleMedium.with(FlexTitle, 600, 0.1f),
    titleSmallEmphasized = base.titleSmall.with(FlexTitle, 600, 0.1f),
    bodyLargeEmphasized = base.bodyLarge.with(FlexText, 600, 0.15f),
    bodyMediumEmphasized = base.bodyMedium.with(FlexText, 600, 0.15f),
    bodySmallEmphasized = base.bodySmall.with(FlexText, 600, 0.2f),
    labelLargeEmphasized = base.labelLarge.with(FlexText, 600, 0.1f),
    labelMediumEmphasized = base.labelMedium.with(FlexText, 600, 0.3f),
    labelSmallEmphasized = base.labelSmall.with(FlexText, 600, 0.3f),
)

/** Styles outside the Material scale. Read through `BnTheme.type`. */
@Immutable
data class BnTypeExtras(
    /** Greeting / hero line on the home screen and in empty states. On two lines it breaks after its comma, before the name. */
    val heroSerif: TextStyle = TextStyle(
        fontFamily = SerifDisplay,
        fontWeight = FontWeight(400),
        fontSize = 44.sp,
        lineHeight = 50.sp,
        letterSpacing = (-0.6).sp,
    ),
    /** Section openers and dialog headlines that want an editorial tone. */
    val headlineSerif: TextStyle = TextStyle(
        fontFamily = SerifDisplay,
        fontWeight = FontWeight(400),
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.3).sp,
        lineBreak = LineBreak.Heading,
    ),
    /** Document titles on covers and cards. */
    val titleSerif: TextStyle = TextStyle(
        fontFamily = SerifText,
        fontWeight = FontWeight(500),
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.1).sp,
    ),
    /** Large rounded numerals (counters, page numbers, study statistics). */
    val numeral: TextStyle = TextStyle(
        fontFamily = FlexRounded,
        fontWeight = FontWeight(600),
        fontSize = 28.sp,
        lineHeight = 32.sp,
    ),
)

val LocalBnType = staticCompositionLocalOf { BnTypeExtras() }
