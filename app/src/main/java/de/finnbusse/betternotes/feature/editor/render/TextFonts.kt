package de.finnbusse.betternotes.feature.editor.render

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.os.Build
import android.text.TextPaint
import android.text.style.StyleSpan
import androidx.annotation.RequiresApi
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.TextFont
import java.io.File
import java.util.IdentityHashMap

/**
 * The bundled typefaces of text boxes and page text, with real weights and italics:
 * [TextFont.SANS] → Google Sans Flex, [TextFont.SERIF] → Newsreader, [TextFont.MONO] → Google
 * Sans Code, [TextFont.HAND] → Caveat. Variable fonts are instantiated through their `wght`
 * (and `opsz`/`slnt`) axes, never synthesised; Caveat has no italic and is slanted instead.
 *
 * Every place that draws text (canvas, the editing overlay, thumbnails, export) goes through
 * [typeface], so text never reflows between them. Thread-safe; typefaces are cached.
 * Until [install] was called (no context yet) the system faces are used.
 */
object TextFonts {
    /** Weight of regular and bold text. */
    const val REGULAR = 400
    const val BOLD = 700

    /** Skew applied to faces without an italic (Caveat). */
    const val FAKE_ITALIC_SKEW = -0.16f

    /** Identity of a cached typeface. */
    data class Key(val font: TextFont, val bold: Boolean, val italic: Boolean)

    @Volatile private var context: Context? = null
    private val cache = HashMap<Key, Typeface>()
    private val keys = IdentityHashMap<Typeface, Key>()

    /** Makes the bundled fonts available (idempotent; any context, the application context is kept). */
    fun install(context: Context) {
        if (this.context == null) this.context = context.applicationContext ?: context
    }

    /** The typeface of [font] in the given style. */
    fun typeface(font: TextFont, bold: Boolean = false, italic: Boolean = false): Typeface {
        val key = Key(font, bold, italic)
        synchronized(this) { cache[key]?.let { return it } }
        val ctx = context
        val tf = (if (ctx != null) runCatching { load(ctx, key) }.getOrNull() else null) ?: fallback(key)
        synchronized(this) {
            cache[key]?.let { return it }
            // only real (bundled) faces are cached: a fallback is retried once a context is known
            if (ctx != null) {
                cache[key] = tf
                keys[tf] = key
            }
        }
        return tf
    }

    /** The key of a typeface returned by [typeface], or null for any other typeface. */
    fun keyOf(tf: Typeface?): Key? = if (tf == null) null else synchronized(this) { keys[tf] }

    /** True when [key] needs a synthetic slant because the font has no italic. */
    fun needsSkew(key: Key): Boolean = key.italic && key.font == TextFont.HAND

    private fun fallback(key: Key): Typeface {
        val family = when (key.font) {
            TextFont.SANS -> Typeface.SANS_SERIF
            TextFont.SERIF -> Typeface.SERIF
            TextFont.MONO -> Typeface.MONOSPACE
            TextFont.HAND -> Typeface.create("casual", Typeface.NORMAL)
        }
        val style = (if (key.bold) Typeface.BOLD else 0) or (if (key.italic) Typeface.ITALIC else 0)
        return Typeface.create(family, style)
    }

    private fun resource(key: Key): Int = when (key.font) {
        TextFont.SANS -> R.font.google_sans_flex
        TextFont.SERIF -> if (key.italic) R.font.newsreader_italic else R.font.newsreader
        TextFont.MONO -> if (key.italic) R.font.google_sans_code_italic else R.font.google_sans_code
        TextFont.HAND -> R.font.caveat
    }

    /** Font variation settings of [key] (`'wght' 400, …`). */
    fun variations(key: Key): String {
        val weight = if (key.bold) BOLD else REGULAR
        return when (key.font) {
            TextFont.SANS -> "'wght' $weight, 'opsz' 16, 'slnt' ${if (key.italic) -10 else 0}"
            TextFont.SERIF -> "'wght' $weight, 'opsz' 16"
            TextFont.MONO, TextFont.HAND -> "'wght' $weight"
        }
    }

    private fun load(ctx: Context, key: Key): Typeface? {
        val weight = if (key.bold) BOLD else REGULAR
        val realItalic = key.italic && key.font != TextFont.HAND
        return if (Build.VERSION.SDK_INT >= 29) {
            loadModern(ctx, key, weight, realItalic)
        } else {
            val file = fontFile(ctx, resource(key)) ?: return null
            Typeface.Builder(file)
                .setFontVariationSettings(variations(key))
                .setWeight(weight)
                .setItalic(realItalic)
                .build()
        }
    }

    @RequiresApi(29)
    private fun loadModern(ctx: Context, key: Key, weight: Int, italic: Boolean): Typeface {
        val slant = if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT
        val font = Font.Builder(ctx.resources, resource(key))
            .setFontVariationSettings(variations(key))
            .setWeight(weight)
            .setSlant(slant)
            .build()
        return Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build())
            .setStyle(FontStyle(weight, slant))
            .build()
    }

    /** API < 29 cannot read a font resource with variations: copies it to a file once. */
    private fun fontFile(ctx: Context, res: Int): File? {
        val name = ctx.resources.getResourceEntryName(res)
        val dir = File(ctx.noBackupFilesDir, "fonts").apply { mkdirs() }
        val file = File(dir, "$name.ttf")
        val size = ctx.resources.openRawResourceFd(res)?.use { it.length } ?: -1L
        if (!file.isFile || (size > 0 && file.length() != size)) {
            val tmp = File(dir, "$name.tmp")
            ctx.resources.openRawResource(res).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(file)) return null
        }
        return file
    }

    /** Applies bold/italic of a style span to [paint] using the bundled faces. Returns false when the paint has no bundled face. */
    internal fun applyStyle(paint: TextPaint, style: Int): Boolean {
        val key = keyOf(paint.typeface) ?: return false
        val next = Key(key.font, key.bold || style and Typeface.BOLD != 0, key.italic || style and Typeface.ITALIC != 0)
        paint.typeface = typeface(next.font, next.bold, next.italic)
        paint.isFakeBoldText = false
        if (needsSkew(next)) paint.textSkewX = FAKE_ITALIC_SKEW
        return true
    }
}

/**
 * Bold/italic of rich text. A [StyleSpan] (so all span logic keeps working) that switches to
 * the real bold/italic cut of the bundled font instead of the platform's synthetic styles.
 */
class FontStyleSpan(style: Int) : StyleSpan(style) {
    override fun updateDrawState(ds: TextPaint) {
        if (!TextFonts.applyStyle(ds, style)) super.updateDrawState(ds)
    }

    override fun updateMeasureState(paint: TextPaint) {
        if (!TextFonts.applyStyle(paint, style)) super.updateMeasureState(paint)
    }
}
