package de.finnbusse.betternotes.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Kind of a library entry. A PDF behaves like a notebook whose pages have PDF backgrounds. */
enum class DocumentType { NOTEBOOK, WHITEBOARD, PDF }

/** How the pages of a paged document are laid out in the editor. */
enum class ScrollMode { VERTICAL, HORIZONTAL }

/**
 * Paper rulings. All metrics are in points (1/72 inch) and derived from [PageSpec.spacing].
 * The painter lives in `feature/editor/render/PaperPainter.kt`.
 */
enum class PaperTemplate {
    BLANK,
    RULED,
    RULED_MARGIN,
    GRID,
    GRID_MARGIN,
    DOTTED,
    CORNELL,
    GRAPH_MM,
    ISOMETRIC,
    MUSIC;

    /** Default distance between rulings in pt. */
    val defaultSpacing: Float
        get() = when (this) {
            BLANK -> 0f
            RULED, RULED_MARGIN, CORNELL -> 25.5f // 9 mm
            GRID, GRID_MARGIN, DOTTED -> 14.17f // 5 mm
            GRAPH_MM -> 2.835f // 1 mm
            ISOMETRIC -> 17f
            MUSIC -> 5.67f // 2 mm staff line distance
        }
}

/** Page formats in pt, portrait. Use [landscape] to swap. */
enum class PaperSize(val width: Float, val height: Float) {
    A4(595f, 842f),
    A5(420f, 595f),
    A3(842f, 1191f),
    LETTER(612f, 792f),
    TABLET(600f, 960f), // 10:16, fills a tablet screen in portrait
    SQUARE(700f, 700f);

    fun landscape(): Pair<Float, Float> = height to width

    companion object {
        /** The format that a sheet of this size has, upright or lying; null when it has none of them. */
        fun of(width: Float, height: Float): PaperSize? = entries.firstOrNull {
            (abs(it.width - width) < 1f && abs(it.height - height) < 1f) || (abs(it.height - width) < 1f && abs(it.width - height) < 1f)
        }

        /** The format that comes closest to a sheet of this size, upright or lying. */
        fun nearest(width: Float, height: Float): PaperSize = entries.minBy {
            abs(ln(it.width / min(width, height))) + abs(ln(it.height / max(width, height)))
        }
    }
}

/** Paper tints offered by the pickers. Any ARGB value may be stored on a page. */
object PaperColors {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val IVORY = 0xFFFBF7EC.toInt()
    const val SAND = 0xFFF3EAD7.toInt()
    const val MINT = 0xFFE9F4EC.toInt()
    const val SKY = 0xFFE8F1FA.toInt()
    const val ROSE = 0xFFFAECEE.toInt()
    const val MIST = 0xFFECEDEF.toInt()
    const val SLATE = 0xFF2B2F36.toInt()
    const val INK = 0xFF16181C.toInt()
    val all = listOf(WHITE, IVORY, SAND, MINT, SKY, ROSE, MIST, SLATE, INK)

    /** The two sides of [all]. */
    val light: List<Int> = all.filterNot(::isDark)
    val dark: List<Int> = all.filter(::isDark)

    /** True when ink/rulings must be drawn light and highlighter must not use multiply. */
    fun isDark(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b) < 110
    }
}

/** The paper of one page; the persisted form is `PageEntity`. */
data class PageSpec(
    val width: Float,
    val height: Float,
    val template: PaperTemplate,
    val paperColor: Int,
    val spacing: Float = template.defaultSpacing,
    /** The own paper behind the page. It decides the size and is all there is to see ([OwnSheet.spec]). */
    val own: OwnSheet? = null,
) {
    /** The same sheet in the same colour with another pattern on it, also in place of an own paper. */
    fun with(pattern: PaperPattern, margin: Boolean = template.withMargin, distance: Float = pattern.distance): PageSpec =
        copy(template = pattern.template(margin), spacing = distance, own = null)
}

// ---------------------------------------------------------------------------------------------
// Tools
// ---------------------------------------------------------------------------------------------

@Serializable
enum class Tool { PEN, HIGHLIGHTER, ERASER, LASSO, SHAPE, TEXT, LASER, PAN }

@Serializable
enum class PenStyle {
    FOUNTAIN, BALLPOINT, FELT, PENCIL;

    /**
     * Colour and width a pen starts with, also for settings saved before the style existed: one of
     * the palette and of the width presets, so the toolbar shows what is chosen.
     */
    val defaultConfig: PenConfig
        get() = when (this) {
            FOUNTAIN -> PenConfig(0xFF1B4FD8.toInt(), 1.4f)
            BALLPOINT -> PenConfig(0xFF1F1F1F.toInt(), 1.4f)
            FELT -> PenConfig(0xFFD9483B.toInt(), 2.6f)
            // graphite: the tone comes from the pressure, so the plain ink black of the palette reads as pencil
            PENCIL -> PenConfig(0xFF1F1F1F.toInt(), 1.4f)
        }
}

@Serializable
enum class EraserMode { STROKE, PIXEL }

@Serializable
enum class LassoMode { FREEFORM, RECTANGLE }

@Serializable
enum class LaserMode { TRAIL, DOT }

/** Shape drawn by the shape tool; AUTO recognises the shape from the drawn stroke. */
@Serializable
enum class ShapeKind { AUTO, LINE, ARROW, RECTANGLE, ELLIPSE, TRIANGLE }

@Serializable
data class PenConfig(val color: Int, val width: Float)

/**
 * Complete, persisted state of the drawing tools. Colours are ARGB, widths are pt on the page
 * (independent of zoom). Owned by `SettingsRepository`, edited through `EditorController`.
 */
@Serializable
data class ToolState(
    val active: Tool = Tool.PEN,
    val penStyle: PenStyle = PenStyle.BALLPOINT,
    val pens: Map<PenStyle, PenConfig> = PenStyle.entries.associateWith { it.defaultConfig },
    /** Quick colour swatches shown in the floating toolbar for pens and shapes. */
    val penPalette: List<Int> = listOf(
        0xFF1F1F1F.toInt(), 0xFF1B4FD8.toInt(), 0xFFD9483B.toInt(), 0xFF1E8E5A.toInt(), 0xFF8A4FD3.toInt(),
    ),
    /** Quick stroke widths (pt) shown as three dots in the toolbar. */
    val penWidths: List<Float> = listOf(0.8f, 1.4f, 2.6f),
    val highlighterColor: Int = 0xFFFFE14D.toInt(),
    val highlighterWidth: Float = 14f,
    val highlighterPalette: List<Int> = listOf(
        0xFFFFE14D.toInt(), 0xFF9BF0A5.toInt(), 0xFF8FD3FF.toInt(), 0xFFFFA8D0.toInt(), 0xFFFFC078.toInt(),
    ),
    /** Highlighter strokes that are nearly straight become straight, and one along a printed line of a PDF lies exactly on it. */
    val highlighterStraighten: Boolean = true,
    val eraserMode: EraserMode = EraserMode.STROKE,
    val eraserRadius: Float = 9f,
    val eraserHighlighterOnly: Boolean = false,
    /** What a pen scribbles through goes, and the scribble with it. */
    val scratchToErase: Boolean = true,
    val lassoMode: LassoMode = LassoMode.FREEFORM,
    val shapeKind: ShapeKind = ShapeKind.AUTO,
    /** Hold the pen still at the end of a stroke to turn it into a clean shape. */
    val holdToShape: Boolean = true,
    /** Figures in the hand catch on the paper, on each other and on what is round, square or as long as something else. */
    val snapFigures: Boolean = true,
    val laserColor: Int = 0xFFFF3B30.toInt(),
    val laserMode: LaserMode = LaserMode.TRAIL,
    val recentColors: List<Int> = emptyList(),
    /**
     * New ink, shapes and text boxes in black, white or grey are shown readable on whatever lies
     * under them. False: they keep exactly the chosen colour everywhere.
     */
    val adaptInk: Boolean = true,
) {
    val pen: PenConfig get() = pens[penStyle] ?: penStyle.defaultConfig

    fun withPen(config: PenConfig): ToolState = copy(pens = pens + (penStyle to config))
}

// ---------------------------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------------------------

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Accent of the app theme when wallpaper colours are off or unavailable. [INK] is the monochrome
 * signature look (black ink on paper); the others tint the primary action with a deep tone of [seed].
 */
@Serializable
enum class AccentColor(val seed: Long) {
    INK(0xFF1C1B19),
    CLAY(0xFFC2613F),
    INDIGO(0xFF4A5BD4),
    FOREST(0xFF2F7D5B),
    PLUM(0xFF8B4A9E),
    OCEAN(0xFF1B7A99),
}

@Serializable
enum class StylusButtonAction { ERASER, LASSO, NONE }

@Serializable
enum class ToolbarAnchor { TOP, BOTTOM, START, END }

@Serializable
enum class LibrarySort { MODIFIED, CREATED, TITLE }

/** Order of the documents on Start. */
@Serializable
enum class StartSort { OPENED, TITLE }

@Serializable
enum class LibraryLayout { GRID, LIST }

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** Wallpaper-tinted accent (Android 12+). On by default (product decision). */
    val dynamicColor: Boolean = true,
    val accent: AccentColor = AccentColor.INK,
    /** When false only the stylus draws and fingers pan/zoom. What applies is [fingersDraw]. */
    val fingerDrawing: Boolean = false,
    /** The switch for [fingerDrawing] was used: it then counts also on a device without a pen. */
    val fingerChosen: Boolean = false,
    /** Set once any stylus event was received; until then fingers draw, unless [fingerChosen]. */
    val stylusSeen: Boolean = false,
    /** It was said once that scribbling through ink erases it, and where to turn that off. */
    val scratchExplained: Boolean = false,
    val palmRejection: Boolean = true,
    val stylusButtonAction: StylusButtonAction = StylusButtonAction.ERASER,
    /** 0 = pressure ignored, 1 = full pressure response. */
    val pressureSensitivity: Float = 0.7f,
    val motionPrediction: Boolean = true,
    /**
     * Black, white and grey ink and text is shown readable on its ground (`InkContrast`). False:
     * everything is shown exactly as chosen, on every page, in thumbnails and exports. Nothing
     * stored depends on it.
     */
    val adaptInk: Boolean = true,
    val hapticFeedback: Boolean = true,
    val keepScreenOn: Boolean = false,
    val toolbarAnchor: ToolbarAnchor = ToolbarAnchor.BOTTOM,
    /** The page overview side panel shows a grid instead of the narrow strip of thumbnails. */
    val pagePanelExpanded: Boolean = false,
    /** The page overview side panel is open: a notebook opens with it as it was left, on windows that have room for it. */
    val pagePanelOpen: Boolean = false,
    /** What [paper] is once something was stored; null in settings that come from a version before 1.5. */
    @SerialName("paper") val storedPaper: PaperStandards? = null,
    /**
     * The five fields a version before 1.5 has for the paper of new notebooks. [withPaper] keeps
     * them in step for such a version (a backup may come to one); read [paper] instead.
     */
    val defaultTemplate: PaperTemplate = PaperTemplate.RULED,
    val defaultPaperColor: Int = PaperColors.WHITE,
    /** In pt; null = the default spacing of [defaultTemplate]. */
    val defaultSpacing: Float? = null,
    val defaultPaperSize: PaperSize = PaperSize.A4,
    val defaultLandscape: Boolean = false,
    val defaultScrollMode: ScrollMode = ScrollMode.VERTICAL,
    val librarySort: LibrarySort = LibrarySort.MODIFIED,
    val libraryLayout: LibraryLayout = LibraryLayout.GRID,
    val startSort: StartSort = StartSort.OPENED,
    /** BCP-47 tag of the handwriting recognition model, e.g. "de-DE". */
    val handwritingLanguage: String = "de-DE",
    val handwritingIndexing: Boolean = true,
    val displayName: String = "",
    val onboardingDone: Boolean = false,
    /** The settings have the point "Debugging": the number of the version was held. */
    val showsDebugging: Boolean = false,
) {
    /** Whether a finger draws now: by default until a pen was seen, then only when switched on. */
    val fingersDraw: Boolean get() = if (stylusSeen || fingerChosen) fingerDrawing else true

    fun withFingersDrawing(on: Boolean): AppSettings = copy(fingerDrawing = on, fingerChosen = true)

    /** What new notebooks, pages and whiteboards begin with. */
    val paper: PaperStandards get() = storedPaper ?: paperOfEarlierVersion()

    /** Stores [paper], and what comes closest to it for versions before 1.5. */
    fun withPaper(paper: PaperStandards): AppSettings {
        val spec = paper.spec(paper.pattern)
        return copy(
            storedPaper = paper,
            defaultTemplate = spec.template,
            defaultPaperColor = spec.paperColor,
            defaultSpacing = spec.spacing,
            defaultPaperSize = PaperSize.nearest(spec.width, spec.height),
            defaultLandscape = spec.width > spec.height,
        )
    }

    /** Makes [spec] the paper to begin with, see [PaperStandards.with]. */
    fun withDefaultPaper(spec: PageSpec): AppSettings = withPaper(paper.with(spec))

    /** Who never touched the paper before 1.5 gets the standards of today; who did keeps exactly that. */
    private fun paperOfEarlierVersion(): PaperStandards {
        val untouched = defaultTemplate == PaperTemplate.RULED && defaultPaperColor == PaperColors.WHITE &&
            defaultSpacing == null && defaultPaperSize == PaperSize.A4 && !defaultLandscape
        if (untouched) return PaperStandards()
        val (width, height) = if (defaultLandscape) defaultPaperSize.landscape() else defaultPaperSize.width to defaultPaperSize.height
        return PaperStandards().with(PageSpec(width, height, defaultTemplate, defaultPaperColor, defaultSpacing ?: defaultTemplate.defaultSpacing))
    }
}
