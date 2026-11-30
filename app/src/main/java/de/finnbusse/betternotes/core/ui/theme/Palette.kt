package de.finnbusse.betternotes.core.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/** A harmonised colour triple for user-assigned colours (folders, tags, covers). */
@Immutable
data class BnTone(
    /** Saturated mid tone: icons, spines, dots. */
    val accent: Color,
    /** Soft fill for cards and chips. */
    val container: Color,
    /** Text/icon colour on [container]. */
    val onContainer: Color,
)

/**
 * The fixed set of user-assignable colours. Entities store an index into [seeds]
 * (`FolderEntity.colorIndex`, `TagEntity.colorIndex`, `DocumentEntity.coverColor`).
 */
object BnPalette {
    private data class Seed(val accent: Long, val container: Long, val onContainer: Long)

    private val seeds = listOf(
        Seed(0xFFC2613F, 0xFFF6E3DA, 0xFF4A1F10), // clay
        Seed(0xFFB7860B, 0xFFF8ECC8, 0xFF3D2E00), // amber
        Seed(0xFF5E7F1E, 0xFFE6F0D2, 0xFF1E2C05), // moss
        Seed(0xFF2F7D5B, 0xFFD9F1E3, 0xFF0A2E20), // forest
        Seed(0xFF1B7A82, 0xFFD5EFF0, 0xFF06292C), // teal
        Seed(0xFF2F6FB8, 0xFFDCEBFB, 0xFF0C2A4A), // sky
        Seed(0xFF4A5BD4, 0xFFE3E4FB, 0xFF151C55), // indigo
        Seed(0xFF8B4A9E, 0xFFEFE1F8, 0xFF33123E), // plum
        Seed(0xFFBF4A70, 0xFFFBE0E8, 0xFF4A1226), // rose
        Seed(0xFF5E6470, 0xFFE7E8EB, 0xFF1E2126), // graphite
    )

    val size: Int get() = seeds.size

    fun tone(index: Int, dark: Boolean): BnTone {
        val seed = seeds[Math.floorMod(index, seeds.size)]
        val accent = Color(seed.accent)
        return if (dark) {
            BnTone(
                accent = lerp(accent, Color.White, 0.35f),
                container = lerp(Color(0xFF1C1C1F), accent, 0.30f),
                onContainer = lerp(accent, Color.White, 0.80f),
            )
        } else {
            BnTone(accent, Color(seed.container), Color(seed.onContainer))
        }
    }

    @Composable
    @ReadOnlyComposable
    fun tone(index: Int): BnTone = tone(index, LocalIsDark.current)
}

/** Layout constants shared by all screens. */
object BnDimens {
    /** Corner radius of the big content panes. */
    val paneRadius = 28.dp

    /** Corner radius of cards inside panes. */
    val cardRadius = 20.dp

    /** Outer margin between window edge and panes on tablets. */
    val gutter = 16.dp

    /** Horizontal padding of content inside a pane. */
    val contentPadding = 24.dp

    /** Gap between sibling cards. */
    val cardGap = 12.dp
}
