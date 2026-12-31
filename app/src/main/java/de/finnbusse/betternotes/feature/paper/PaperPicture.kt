package de.finnbusse.betternotes.feature.paper

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The part of a whiteboard that a picture of it shows, in pt. */
private const val BOARD_WIDTH = 600f
internal const val BOARD_RATIO = 0.72f

/** Height of a sheet of [spec] as a part of its width. */
internal val PageSpec.ratio: Float get() = if (isSheet) height / width else BOARD_RATIO

/** The distance between lines without which this paper cannot be told from a blank one; null when it has none. */
private val PageSpec.ruling: Float?
    get() = when {
        own != null || template.pattern == PaperPattern.BLANK -> null
        template.pattern == PaperPattern.MILLIMETRE -> spacing * 5f
        else -> spacing
    }

/** Rulings closer than this on the screen are only grey. */
private fun apart(density: Float): Float = max(3f, PaperGeometry.FADE_SCREEN_SPACING / density)

/**
 * Dp per pt at which the papers [specs] stand beside each other in pictures [width] wide: the whole sheet,
 * or as much closer as the finest of their rulings needs to be seen. All have the same scale, so that wide
 * lines also look wider than small squares.
 */
internal fun commonScale(specs: List<PageSpec>, width: Dp, density: Float): Float {
    val whole = specs.maxOf { width.value / if (it.isSheet) it.width else BOARD_WIDTH }
    val finest = specs.mapNotNull { it.ruling }.minOrNull() ?: return whole
    return max(whole, min(apart(density) / finest, whole * 4f))
}

/**
 * So much of [scale] that a lined sheet shows a few of its lines in a picture of this size, however wide they
 * are: with one it cannot be told from a blank one. All others stay at it.
 */
internal fun lineScale(spec: PageSpec, scale: Float, width: Dp, height: Dp): Float {
    if (spec.template.pattern != PaperPattern.LINED || !spec.isSheet) return scale
    val few = PaperGeometry.ruledTop(spec.spacing) + (LINES_TO_KNOW - 0.5f) * spec.spacing
    return min(scale, max(width.value / spec.width, height.value / few))
}

private const val LINES_TO_KNOW = 4

/**
 * How a sheet that is [width] wide has to be looked at: null, as a whole, or closer (dp per pt) when nothing
 * of its ruling would be seen. That does not follow the value that is set, else a change of it would not show.
 * Staves stay staves however small they are: there one sees how many are on the sheet.
 */
internal fun sheetScale(spec: PageSpec, width: Dp, density: Float): Float? {
    val pattern = spec.template.pattern
    if (pattern == PaperPattern.MUSIC) return null
    val finest = spec.ruling?.let { min(it, pattern.suggestions.minOrNull() ?: it) } ?: return null
    val whole = width.value / if (spec.isSheet) spec.width else BOARD_WIDTH
    return (PaperGeometry.FADE_SCREEN_SPACING / density / finest).takeIf { it > whole }
}

/**
 * What of a picture of [width] x [height] fills [size] without being pulled out of shape. It begins at the
 * head and at the left: that is what a letter paper is known by.
 */
internal fun headOf(width: Int, height: Int, size: Size): IntSize {
    val high = (width * size.height / size.width).roundToInt()
    return if (high <= height) IntSize(width, high.coerceAtLeast(1)) else IntSize((height * size.width / size.height).roundToInt().coerceIn(1, width), height)
}

/**
 * The dots of a small picture. All of them are copies of one that is drawn once, in a square of whole pixels:
 * so every dot has the same pixels, whatever draws the picture. As points of their own they come out of the
 * hardware renderer light in one place and heavy in the next.
 */
internal class PaperDots {
    private data class Dot(val step: Int, val size: Float, val color: Int)

    private var dot: Dot? = null
    private val at = Matrix()
    private val paint = Paint().apply { isFilterBitmap = false }

    /** Fills [width] x [height] px with dots [step] px apart, as far from one edge as from the other; [density] is px per dp. */
    fun draw(canvas: Canvas, width: Float, height: Float, step: Float, size: Float, dark: Boolean, density: Float) {
        val alpha = PaperGeometry.densityAlpha(step)
        val apart = step.roundToInt()
        val across = if (apart > 0) (width / apart).toInt() else 0
        val down = if (apart > 0) (height / apart).toInt() else 0
        if (alpha <= 0f || across == 0 || down == 0) return
        val new = Dot(apart, max(size, min(SMALLEST_DOT * density, step * CLOSEST_DOT)), PaperPainter.dotColor(dark))
        if (new != dot) {
            paint.shader = BitmapShader(one(new), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            dot = new
        }
        val left = ((width - across * apart) / 2).toInt().toFloat()
        val top = ((height - down * apart) / 2).toInt().toFloat()
        at.setTranslate(left, top)
        paint.shader.setLocalMatrix(at)
        paint.alpha = (alpha * 255).roundToInt()
        canvas.drawRect(left, top, left + across * apart, top + down * apart, paint)
    }

    /** Each pixel is as strong as the dot covers it, so it is the same from all sides. */
    private fun one(dot: Dot): Bitmap {
        val middle = (dot.step - 1) / 2f
        val pixels = IntArray(dot.step * dot.step) {
            val covered = (dot.size / 2 + 0.5f - hypot(it % dot.step - middle, it / dot.step - middle)).coerceIn(0f, 1f)
            ColorUtils.setAlphaComponent(dot.color, (AndroidColor.alpha(dot.color) * covered).roundToInt())
        }
        return Bitmap.createBitmap(pixels, dot.step, dot.step, Bitmap.Config.ARGB_8888)
    }
}

/** Across, in dp: smaller ones are only a haze. But so are those that take more than this part of the distance between them. */
private const val SMALLEST_DOT = 1.2f
private const val CLOSEST_DOT = 0.3f

/** What a picture shows: [scale] dp per pt, or the whole sheet; a [piece] is cut out of it that is full of its pattern. */
private data class PaperLook(val spec: PageSpec, val scale: Float?, val strength: Float, val piece: Boolean, val picture: ImageBitmap?)

/** A look and the one before it, while the new one comes over it. */
@Stable
private class Turning(first: PaperLook) {
    private var before by mutableStateOf<PaperLook?>(null)
    private var now by mutableStateOf(first)
    private val share = Animatable(1f)
    private val painter = PaperPainter()
    private val dots = PaperDots()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    suspend fun to(look: PaperLook, spec: FiniteAnimationSpec<Float>) {
        if (look == now) return
        before = now
        now = look
        share.snapTo(0f)
        share.animateTo(1f, spec)
        before = null
    }

    fun draw(scope: DrawScope) = with(scope) {
        before?.let { draw(it, 1f) }
        draw(now, share.value.coerceIn(0f, 1f))
    }

    private fun DrawScope.draw(look: PaperLook, alpha: Float) = drawIntoCanvas {
        val canvas = it.nativeCanvas
        val saved = if (alpha < 1f) canvas.saveLayerAlpha(0f, 0f, size.width, size.height, (alpha * 255).roundToInt()) else canvas.save()
        val spec = look.spec
        val sheetWidth = if (spec.isSheet) spec.width else BOARD_WIDTH
        val scale = look.scale?.times(density) ?: (size.width / sheetWidth)
        val width = size.width / scale
        val height = size.height / scale
        when {
            look.picture != null -> look.picture.asAndroidBitmap().let { picture ->
                val head = headOf(picture.width, picture.height, size)
                canvas.drawBitmap(picture, Rect(0, 0, head.width, head.height), RectF(0f, 0f, size.width, size.height), paint)
            }
            spec.own != null -> canvas.drawColor(spec.paperColor)
            spec.template.pattern == PaperPattern.DOTTED -> {
                canvas.drawColor(spec.paperColor)
                dots.draw(canvas, size.width, size.height, spec.spacing * scale, PaperPainter.DOT * scale, PaperColors.isDark(spec.paperColor), density)
            }
            else -> {
                val at = if (look.piece) pieceOf(spec) else Piece()
                canvas.scale(scale, scale)
                canvas.translate(-at.left, -at.top)
                painter.draw(
                    canvas, spec.template, spec.spacing, spec.paperColor,
                    pageW = at.left + width * at.wider, pageH = at.top + height * at.higher,
                    visL = at.left, visT = at.top, visR = at.left + width, visB = at.top + height,
                    scale = scale, strength = look.strength,
                )
            }
        }
        canvas.restoreToCount(saved)
    }

    /** Where a piece of a sheet begins, and how much larger the sheet is than the piece. */
    private class Piece(val left: Float = 0f, val top: Float = 0f, val wider: Float = 1f, val higher: Float = 1f)

    /** Out of the middle of its lines or staves, not the empty head and edges of the sheet. */
    private fun pieceOf(spec: PageSpec): Piece = when (spec.template.pattern) {
        PaperPattern.LINED -> Piece(top = PaperGeometry.ruledTop(spec.spacing) - spec.spacing, higher = 2f)
        PaperPattern.MUSIC -> Piece(PaperGeometry.MUSIC_SIDE * 2, PaperGeometry.MUSIC_TOP - 3.5f * spec.spacing, wider = 3f, higher = 3f)
        else -> Piece()
    }
}

/**
 * A sheet of paper as it will be, drawn by the painter of the pages: nothing has to be waited for, and a
 * change comes over what was there before. [strength] makes the lines stronger than on a page: in a small
 * picture they would be too pale. [content] lies on it. An own paper that is not in the collection any more is
 * drawn from the copy that [notebook] has of it.
 */
@Composable
internal fun PaperPicture(
    spec: PageSpec,
    modifier: Modifier = Modifier,
    scale: Float? = null,
    strength: Float = 1.6f,
    corner: Dp = 8.dp,
    piece: Boolean = false,
    notebook: String? = null,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val picture = if (spec.own != null) rememberOwnPicture(spec.own, notebook) else null
    val look = PaperLook(spec, scale, strength, piece, picture)
    val turning = remember { Turning(look) }
    val motion = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(look) { turning.to(look, motion) }
    val shape = RoundedCornerShape(corner)
    val shade = Color.Black.copy(alpha = 0.08f)
    // Dark paper would melt into the dark around it, and white paper into a white sheet.
    val edge = when {
        BnTheme.isDark != PaperColors.isDark(spec.paperColor) -> Modifier
        BnTheme.isDark -> Modifier.border(1.dp, Color.White.copy(alpha = 0.13f), shape)
        else -> Modifier.border(1.dp, Color.Black.copy(alpha = 0.1f), shape)
    }
    Box(modifier.shadow(1.dp, shape, ambientColor = shade, spotColor = shade).clip(shape).drawBehind { turning.draw(this) }.then(edge), content = content)
}

/** The page of an own paper, once it is drawn; null until then. */
@Composable
private fun rememberOwnPicture(sheet: OwnSheet, notebook: String?): ImageBitmap? {
    val app = LocalAppContainer.current
    // Of a lying one a tile shows only the beginning, as high as itself.
    val lying = if (sheet.height > 0f) (sheet.width / sheet.height).coerceIn(1f, 3f) else 1f
    val width = with(LocalDensity.current) { (OwnPictureWidth * lying).roundToPx() }
    val picture by produceState<ImageBitmap?>(null, app, sheet, width, notebook) {
        value = (app.ownPapers.picture(sheet, width) ?: notebook?.let { app.pictureIn(it, sheet, width) })?.asImageBitmap()
    }
    return picture
}

/** [sheet] as the notebook [docId] has it. */
private suspend fun AppContainer.pictureIn(docId: String, sheet: OwnSheet, width: Int): Bitmap? {
    if (sheet.width <= 0f || sheet.height <= 0f) return null
    val picture = Bitmap.createBitmap(width, (width * sheet.height / sheet.width).roundToInt().coerceIn(1, width * 4), Bitmap.Config.ARGB_8888)
    val drawn = pdfSource.render(docId, OwnPaper.asset(sheet.paper), sheet.page, RectF(0f, 0f, sheet.width, sheet.height), picture)
    return picture.takeIf { drawn }
}

/** Wide enough for the largest picture of a sheet there is. */
private val OwnPictureWidth = 200.dp
