package de.finnbusse.betternotes.feature.editor.chrome

import kotlin.math.abs
import kotlin.math.roundToInt

/** A colour as hue (0..360), saturation and value (0..1). */
internal data class Hsv(val hue: Float, val saturation: Float, val value: Float)

/** Converts an ARGB colour to HSV; alpha is dropped. */
internal fun argbToHsv(argb: Int): Hsv {
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val hue = when {
        delta == 0f -> 0f
        max == r -> 60f * (((g - b) / delta).mod(6f))
        max == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    val saturation = if (max == 0f) 0f else delta / max
    return Hsv(hue.mod(360f), saturation, max)
}

/** Converts HSV to an opaque ARGB colour. */
internal fun hsvToArgb(hsv: Hsv): Int {
    val h = hsv.hue.mod(360f)
    val s = hsv.saturation.coerceIn(0f, 1f)
    val v = hsv.value.coerceIn(0f, 1f)
    val c = v * s
    val x = c * (1f - abs((h / 60f).mod(2f) - 1f))
    val m = v - c
    val (r, g, b) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    fun channel(f: Float) = ((f + m) * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}

/** `RRGGBB` (upper case, no hash) of an ARGB colour. */
internal fun colorToHex(argb: Int): String = "%06X".format(argb and 0xFFFFFF)

/** Parses `RGB`, `RRGGBB` or `AARRGGBB` with or without `#`; the result is always opaque. Null when invalid. */
internal fun parseHexColor(text: String): Int? {
    val clean = text.trim().removePrefix("#")
    if (clean.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) return null
    val rgb = when (clean.length) {
        3 -> clean.map { "$it$it" }.joinToString("")
        6 -> clean
        8 -> clean.substring(2)
        else -> return null
    }
    return (0xFF shl 24) or rgb.toInt(16)
}

/** Relative luminance (0 = black, 1 = white) of an ARGB colour, perceptual approximation. */
internal fun colorLuminance(argb: Int): Float {
    val r = (argb shr 16) and 0xFF
    val g = (argb shr 8) and 0xFF
    val b = argb and 0xFF
    return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
}

/** Black or white, whichever reads better on [argb]. */
internal fun contrastOn(argb: Int): Int = if (colorLuminance(argb) > 0.6f) 0xFF1F1F1F.toInt() else 0xFFFFFFFF.toInt()

/** Puts [color] at the front of the recently used colours (no duplicates, at most [max]). */
internal fun addRecentColor(recents: List<Int>, color: Int, max: Int = 8): List<Int> {
    val opaque = color or (0xFF shl 24)
    return (listOf(opaque) + recents.filter { it != opaque }).take(max)
}

/** Index of the preset that equals [value] (within [tolerance]), or -1. */
internal fun matchingPreset(presets: List<Float>, value: Float, tolerance: Float = 0.05f): Int =
    presets.indexOfFirst { abs(it - value) <= tolerance }

/** Rounds a stroke width to one decimal so sliders produce stable, readable values. */
internal fun roundWidth(value: Float): Float = (value * 10f).roundToInt() / 10f
