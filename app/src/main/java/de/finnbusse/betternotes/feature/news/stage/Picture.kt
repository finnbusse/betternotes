package de.finnbusse.betternotes.feature.news.stage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

/** The colours of the app's own surfaces, as the theme has them now. */
internal class StageColors(
    val dark: Boolean,
    /** Bars, pills and windows, … */
    val floating: Int,
    /** … what lies in them, … */
    val card: Int,
    /** … and the chosen one of it. */
    val chosen: Int,
    val text: Int,
    val quiet: Int,
    val accent: Int,
    val onAccent: Int,
) {
    /** The colour of the films. */
    val light = Light(accent)
}

/**
 * A flat thing that does not change while a film runs (a bar, a card, a word): painted once, then only moved. The origin is its
 * middle. [corner] is the radius of its corners, for its shadow; ink without a ground of its own has none ([shadow]). [near] says how
 * much larger than at a zoom of 1 it is still sharp. What is no rectangle has an [outline] for its shadow.
 */
internal class Picture(
    val width: Float, val height: Float, val corner: Float = 0f, val near: Float = 1.5f, val shadow: Boolean = true,
    val outline: Path? = null, val paint: Painter.() -> Unit,
)

/** Something a film needs that depends on the language or the theme: made once, when it is first used. */
internal class Prop<T>(val make: Painter.() -> T)

/** What a [Picture] is painted with. */
internal class Painter(val canvas: Canvas, val colors: StageColors, val context: Context) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val box = RectF()

    fun string(@StringRes id: Int): String = context.getString(id)

    private fun fill(color: Int, alpha: Float) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.alpha = (paint.alpha * alpha).toInt()
    }

    /** A round surface with its middle at ([x], [y]). */
    fun round(x: Float, y: Float, width: Float, height: Float, corner: Float, color: Int, alpha: Float = 1f) {
        fill(color, alpha)
        box.set(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f)
        canvas.drawRoundRect(box, corner, corner, paint)
    }

    /** A piece of white paper on something that may be white itself: with a fine line round it. */
    fun paper(x: Float, y: Float, width: Float, height: Float, corner: Float) {
        round(x, y, width + 1.4f, height + 1.4f, corner + .7f, colors.text, .16f)
        round(x, y, width, height, corner, -0x1)
    }

    /** A floating surface of the app as large as the picture: its colour and the fine light edge. */
    fun surface(width: Float, height: Float, corner: Float, color: Int = colors.floating) {
        round(0f, 0f, width, height, corner, color)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = -0x1
        paint.shader = LinearGradient(0f, -height / 2f, 0f, height / 2f, if (colors.dark) 0x42FFFFFF else -0x1, if (colors.dark) 0x0CFFFFFF else 0x14000000, Shader.TileMode.CLAMP)
        box.set(-width / 2f + .5f, -height / 2f + .5f, width / 2f - .5f, height / 2f - .5f)
        canvas.drawRoundRect(box, corner - .5f, corner - .5f, paint)
        paint.shader = null
    }

    /** Words of the interface. [y] is the middle of their small letters. Returns their width. */
    fun text(
        words: String, x: Float, y: Float, size: Float, color: Int = colors.text, weight: Int = 500, align: Paint.Align = Paint.Align.LEFT,
        font: TextFont = TextFont.SANS,
    ): Float {
        fill(color, 1f)
        type(size, weight, font)
        paint.textAlign = align
        canvas.drawText(words, x, y + size * .35f, paint)
        return paint.measureText(words)
    }

    /** How wide [words] are. */
    fun width(words: String, size: Float, weight: Int = 500, font: TextFont = TextFont.SANS): Float {
        type(size, weight, font)
        return paint.measureText(words)
    }

    private fun type(size: Float, weight: Int, font: TextFont) {
        paint.typeface = TextFonts.typeface(font)
        // The paint takes the same weight twice for already set, although the typeface that was just given to it has none.
        paint.fontVariationSettings = null
        paint.fontVariationSettings = "'wght' $weight"
        paint.textSize = size
    }

    /** An icon of the app with its middle at ([x], [y]). */
    fun icon(@DrawableRes id: Int, x: Float, y: Float, size: Float, color: Int = colors.text) {
        val icon = context.getDrawable(id)?.mutate() ?: return
        icon.setTint(color)
        // drawables count in whole px
        canvas.save()
        canvas.translate(x - size / 2f, y - size / 2f)
        canvas.scale(size / ICON, size / ICON)
        icon.setBounds(0, 0, ICON, ICON)
        icon.draw(canvas)
        canvas.restore()
    }

    private companion object {
        const val ICON = 960
    }
}

/** What has been painted for the films, for one theme and one size of the stage. Safe on every thread. [tones] are those of the ground, from the dark to the light. */
internal class Pictures(val context: Context, val colors: StageColors, private val unit: Float, tones: IntArray = colors.light.ground) {
    /** A picture with what it throws on the layers below, blurred more and more ([Blurs]). */
    class Painted(val bitmap: Bitmap?, val scale: Float) {
        val shadows = arrayOfNulls<Bitmap>(Blurs.size)
        val shadowScales = FloatArray(Blurs.size)
        var used = 0
    }

    private val painted = IdentityHashMap<Picture, Painted>()
    private val props = IdentityHashMap<Prop<*>, Any>()
    private var round = 0

    private val ground by lazy { Cloth(tones) }

    /** What lies below the pages, the same for every film. */
    fun cloth(): Cloth = ground

    init {
        TextFonts.install(context)
    }

    operator fun get(picture: Picture): Painted = synchronized(this) {
        (painted[picture] ?: paint(picture).also { painted[picture] = it }).also { it.used = round }
    }

    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(prop: Prop<T>): T = synchronized(this) {
        (props[prop] ?: (prop.make(Painter(Canvas(), colors, context)) as Any).also { props[prop] = it }) as T
    }

    /** Lets go of everything no film has used since the last call but one. */
    fun tidy() = synchronized(this) {
        painted.values.removeAll { it.used < round }
        round++
    }

    private fun paint(picture: Picture): Painted {
        val wanted = unit * picture.near
        val most = sqrt(MOST_PX / (picture.width * picture.height).coerceAtLeast(1f))
        val scale = min(wanted, most)
        val bitmap = Bitmap.createBitmap(ceil(picture.width * scale).toInt() + 2 * EDGE, ceil(picture.height * scale).toInt() + 2 * EDGE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.translate(bitmap.width / 2f, bitmap.height / 2f)
        canvas.scale(scale, scale)
        picture.paint(Painter(canvas, colors, context))
        bitmap.setHasMipMap(true)
        return Painted(bitmap, scale)
    }

    /** The shadow of [of] with blur number [step] of [Blurs]: the shape of the picture, soft. */
    fun shadow(picture: Picture, of: Painted, step: Int): Bitmap = of.shadows[step] ?: synchronized(this) {
        of.shadows[step] ?: run {
            val blur = Blurs[step]
            val scale = min(unit, FINE_BLUR / blur)
            val reach = blur * 2.2f
            val bitmap = Bitmap.createBitmap(ceil((picture.width + 2 * reach) * scale).toInt(), ceil((picture.height + 2 * reach) * scale).toInt(), Bitmap.Config.ALPHA_8)
            val canvas = Canvas(bitmap)
            canvas.translate(bitmap.width / 2f, bitmap.height / 2f)
            canvas.scale(scale, scale)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(blur * 1.6f, BlurMaskFilter.Blur.NORMAL) }
            val w = picture.width / 2f
            val h = picture.height / 2f
            if (picture.outline != null) canvas.drawPath(picture.outline, paint) else canvas.drawRoundRect(-w, -h, w, h, picture.corner, picture.corner, paint)
            of.shadowScales[step] = scale
            of.shadows[step] = bitmap
            bitmap
        }
    }

    companion object {
        /** How soft shadows are painted, in lengths of the stage; what lies between is mixed. */
        val Blurs = floatArrayOf(1.5f, 4f, 10f, 24f)

        /** Free px around a picture, so that its edge stays smooth when it is turned. */
        const val EDGE = 2
        private const val MOST_PX = 1_800_000f

        /** A blur this many px wide loses nothing when it is enlarged. */
        private const val FINE_BLUR = 5f
    }
}
