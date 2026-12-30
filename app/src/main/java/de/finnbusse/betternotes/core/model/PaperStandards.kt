package de.finnbusse.betternotes.core.model

import kotlinx.serialization.Serializable

/**
 * The paper of this user: what every notebook, page and whiteboard begins with that is made without
 * being asked. Each quality is remembered by itself: the distance for every pattern, the tone for
 * light and for dark paper, so choosing another pattern brings what the user is used to on it.
 */
@Serializable
data class PaperStandards(
    val pattern: PaperPattern = PaperPattern.LINED,
    val margin: Boolean = true,
    /**
     * Distances in pt that are not the pattern's own, by the name of the pattern. By name, because
     * one that only a newer version knows must not make all settings unreadable. Ask [distance].
     */
    val distances: Map<String, Float> = emptyMap(),
    val dark: Boolean = false,
    val lightTone: Int = PaperColors.WHITE,
    val darkTone: Int = PaperColors.SLATE,
    val width: Float = PaperSize.A4.width,
    val height: Float = PaperSize.A4.height,
    /** The own paper that new notebooks begin with; while it cannot be had it is the pattern. */
    val own: OwnSheet? = null,
    /** Pattern and side of new whiteboards; null = as for notebooks, as far as a whiteboard can have it. */
    val boardPattern: PaperPattern? = null,
    val boardDark: Boolean? = null,
) {
    fun distance(pattern: PaperPattern): Float = distances[pattern.name]?.takeIf { it > 0f } ?: pattern.distance

    fun withDistance(pattern: PaperPattern, distance: Float): PaperStandards =
        copy(distances = if (Lengths.same(distance, pattern.distance)) distances - pattern.name else distances + (pattern.name to distance))

    fun tone(dark: Boolean): Int = if (dark) darkTone else lightTone

    /** The paper of a new notebook; the own one only when it is there ([available], by its id). */
    fun spec(available: (String) -> Boolean): PageSpec = own?.takeIf { available(it.paper) }?.spec() ?: spec(pattern)

    /** [pattern] as this user has it. */
    fun spec(pattern: PaperPattern, dark: Boolean = this.dark): PageSpec =
        PageSpec(width, height, pattern.template(margin), tone(dark), distance(pattern))

    /** The ground of a whiteboard: no edges, so neither a size nor a margin. */
    fun board(pattern: PaperPattern = usualBoard, dark: Boolean = boardDark ?: this.dark): PageSpec =
        PageSpec(0f, 0f, pattern.template(margin = false), tone(dark), distance(pattern))

    private val usualBoard: PaperPattern get() = boardPattern ?: pattern.takeIf { it in BOARDS } ?: BOARDS.first()

    /**
     * These standards with everything [spec] says; what it does not say stays. Equal to these when
     * [spec] is what they give anyway. The ground of a whiteboard changes nothing about notebooks
     * but the qualities they share: the distance of its pattern and the tone of its side.
     */
    fun with(spec: PageSpec): PaperStandards {
        if (spec.own != null) return copy(own = spec.own)
        val pattern = spec.template.pattern
        val dark = PaperColors.isDark(spec.paperColor)
        val shared = (if (!pattern.hasDistance || Lengths.same(spec.spacing, distance(pattern))) this else withDistance(pattern, spec.spacing))
            .let { if (dark) it.copy(darkTone = spec.paperColor) else it.copy(lightTone = spec.paperColor) }
        val usual = board()
        if (spec.width <= 0f || spec.height <= 0f) return shared.copy(
            boardPattern = if (pattern == usual.template.pattern) boardPattern else pattern,
            boardDark = if (dark == PaperColors.isDark(usual.paperColor)) boardDark else dark,
        )
        val format = PaperSize.of(spec.width, spec.height)
        val sameSheet = (Lengths.same(spec.width, width) && Lengths.same(spec.height, height)) ||
            (format != null && format == PaperSize.of(width, height) && (spec.width > spec.height) == (width > height))
        return shared.copy(
            pattern = pattern,
            margin = if (pattern.hasMargin) spec.template.withMargin else margin,
            dark = dark,
            width = if (sameSheet) width else spec.width,
            height = if (sameSheet) height else spec.height,
            own = null,
        )
    }

    companion object {
        /** What a whiteboard can have on it, the usual one first. */
        val BOARDS = listOf(PaperPattern.DOTTED, PaperPattern.SQUARED, PaperPattern.BLANK)
    }
}
