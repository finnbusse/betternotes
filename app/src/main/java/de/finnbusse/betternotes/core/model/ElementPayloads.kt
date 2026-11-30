package de.finnbusse.betternotes.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Payloads of box elements. The engine stores them as opaque strings (see
 * `NativeEngine.elementAdd`); the app encodes them as JSON with [ElementJson].
 */
val ElementJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
    coerceInputValues = true
}

/**
 * Payload of `KIND_IMAGE` elements (photos and stickers).
 *
 * [asset] is one of
 * - `"<file name>"` – a file in `docs/<docId>/assets/`
 * - `"sticker:<id>"` – built-in vector sticker, drawable resource `sticker_<id>`
 */
@Serializable
data class ImagePayload(
    val asset: String,
    /** Visible part of the source image as fractions `[left, top, right, bottom]` of its size. */
    val crop: List<Float> = listOf(0f, 0f, 1f, 1f),
    val opacity: Float = 1f,
    /** Corner radius in local units (pt). */
    val cornerRadius: Float = 0f,
) {
    val isBuiltInSticker: Boolean get() = asset.startsWith(STICKER_PREFIX)
    val stickerId: String get() = asset.removePrefix(STICKER_PREFIX)

    companion object {
        const val STICKER_PREFIX = "sticker:"
    }
}

@Serializable
enum class TextFont { SANS, SERIF, MONO, HAND }

/** Character formatting of the range `[start, end)`; null/false = inherit from the box. */
@Serializable
data class TextSpan(
    val start: Int,
    val end: Int,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val color: Int? = null,
    /** Font size in pt. */
    val size: Float? = null,
    /** Background (marker) colour behind the text. */
    val highlight: Int? = null,
)

/** Paragraph formatting of the paragraphs intersecting `[start, end)`. */
@Serializable
data class ParagraphFormat(
    val start: Int,
    val end: Int,
    /** 0 = start, 1 = centre, 2 = end. */
    val align: Int = 0,
    /** 0 = none, 1 = bullet, 2 = numbered, 3 = unchecked box, 4 = checked box. */
    val list: Int = 0,
)

/**
 * Payload of `KIND_TEXT` elements (rich text boxes, sticky notes, emoji stickers).
 * The element's local box is `width x height` pt; text wraps at `width - 2 * padding`.
 */
@Serializable
data class TextPayload(
    /** Plain text; spans and paragraphs index into it. Also what search indexes. */
    val text: String = "",
    val spans: List<TextSpan> = emptyList(),
    val paragraphs: List<ParagraphFormat> = emptyList(),
    /** Base font size in pt. */
    val fontSize: Float = 14f,
    val color: Int = 0xFF1F1F1F.toInt(),
    val font: TextFont = TextFont.SANS,
    /** Box fill (0 = none). A non-transparent fill turns the box into a sticky note. */
    val background: Int = 0,
    val cornerRadius: Float = 0f,
    val padding: Float = 6f,
)

/** One entry of `NativeEngine.elementsJson`. */
@Serializable
data class BoxElement(
    val id: Long,
    val kind: Int,
    /** `[a, b, c, d, tx, ty]`, see `NativeEngine` conventions. */
    val m: List<Float>,
    val w: Float,
    val h: Float,
    val payload: String,
    /** Creation time, epoch ms. */
    val t: Long = 0,
    val sel: Boolean = false,
    val dim: Boolean = false,
)
