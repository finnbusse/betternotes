package de.finnbusse.betternotes.feature.pdf

import android.graphics.RectF
import de.finnbusse.betternotes.core.model.BoxElement
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Export plan for `NativePdf.compose` (see its KDoc). */
@Serializable
internal data class ComposePlan(
    val output: String,
    val overlay: String,
    val title: String,
    val pages: List<ComposePage>,
    val links: List<ComposeLink>,
)

@Serializable
internal data class ComposePage(val source: String?, val sourcePage: Int = 0)

@Serializable
internal data class ComposeLink(val page: Int, val rect: List<Float>, val uri: String)

/**
 * Geometry of one exported page: the area of the page (pt, page coordinates) that is exported
 * and the whole-point size of the overlay page `PdfDocument` writes for it.
 */
internal data class ExportFrame(val left: Float, val top: Float, val width: Float, val height: Float) {
    val overlayWidth: Int get() = width.roundToInt().coerceAtLeast(1)
    val overlayHeight: Int get() = height.roundToInt().coerceAtLeast(1)
    val scaleX: Float get() = overlayWidth / width
    val scaleY: Float get() = overlayHeight / height
}

/** Pure helpers of the exporter (naming, URL detection, plan building). */
internal object ExportSupport {
    /** Margin around the content of infinite pages, pt. */
    const val INFINITE_MARGIN = 24f
    const val DEFAULT_INFINITE_WIDTH = 800f
    const val DEFAULT_INFINITE_HEIGHT = 600f
    private const val MAX_NAME_LENGTH = 80

    private val urlPattern = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"'{}|\\^`]+""")
    private const val TRAILING = ".,;:!?)]}>*'\""

    /** A file name made from [title]: no path or reserved characters, never empty. */
    fun fileName(title: String, extension: String): String {
        val cleaned = title
            .map { c -> if (c.isISOControl() || c in "\\/:*?\"<>|") ' ' else c }
            .joinToString("")
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .trim('.', ' ')
            .take(MAX_NAME_LENGTH)
            .trim()
        return "${cleaned.ifEmpty { "BetterNotes" }}.$extension"
    }

    /** http(s) URLs (and `www.` addresses, completed with https) found in [text], in order. */
    fun findUrls(text: String): List<String> = urlPattern.findAll(text).mapNotNull { match ->
        var url = match.value
        while (url.isNotEmpty() && url.last() in TRAILING) {
            // Keep a closing bracket that belongs to the URL, e.g. Wikipedia links.
            if (url.last() == ')' && url.count { it == '(' } >= url.count { it == ')' }) break
            url = url.dropLast(1)
        }
        val full = if (url.startsWith("www.", ignoreCase = true)) "https://$url" else url
        full.takeIf { it.substringAfter("://").length > 3 && '.' in it.substringAfter("://") }
    }.toList()

    /** Bounding box of a box element on its page (pt). */
    fun bounds(box: BoxElement): RectF {
        val m = box.m
        if (m.size < 6) return RectF(0f, 0f, box.w, box.h)
        val xs = FloatArray(4)
        val ys = FloatArray(4)
        listOf(0f to 0f, box.w to 0f, 0f to box.h, box.w to box.h).forEachIndexed { i, (x, y) ->
            xs[i] = m[0] * x + m[2] * y + m[4]
            ys[i] = m[1] * x + m[3] * y + m[5]
        }
        return RectF(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /**
     * Export frame of a page: the whole page, or for infinite pages ([width]/[height] ≤ 0) the
     * content bounds plus a margin (a default 4:3 area when empty).
     */
    fun frame(width: Float, height: Float, contentBounds: RectF?): ExportFrame = when {
        width > 0f && height > 0f -> ExportFrame(0f, 0f, width, height)
        contentBounds != null && !contentBounds.isEmpty -> ExportFrame(
            contentBounds.left - INFINITE_MARGIN,
            contentBounds.top - INFINITE_MARGIN,
            contentBounds.width() + 2 * INFINITE_MARGIN,
            contentBounds.height() + 2 * INFINITE_MARGIN,
        )
        else -> ExportFrame(0f, 0f, DEFAULT_INFINITE_WIDTH, DEFAULT_INFINITE_HEIGHT)
    }

    /**
     * Link rectangle of a text box in display space of the output page: page coordinates shifted
     * by the frame origin, and scaled to the whole-point overlay page when the page has no PDF
     * source (otherwise the source page's display space is the page's own coordinate space).
     */
    fun linkRect(box: RectF, frame: ExportFrame, hasSource: Boolean): List<Float>? {
        val sx = if (hasSource) 1f else frame.scaleX
        val sy = if (hasSource) 1f else frame.scaleY
        val outW = if (hasSource) frame.width else frame.overlayWidth.toFloat()
        val outH = if (hasSource) frame.height else frame.overlayHeight.toFloat()
        val l = max(0f, (box.left - frame.left) * sx)
        val t = max(0f, (box.top - frame.top) * sy)
        val r = min(outW, (box.right - frame.left) * sx)
        val b = min(outH, (box.bottom - frame.top) * sy)
        return if (r > l && b > t) listOf(l, t, r, b) else null
    }

    fun planJson(plan: ComposePlan): String = PdfJson.encodeToString(ComposePlan.serializer(), plan)
}
