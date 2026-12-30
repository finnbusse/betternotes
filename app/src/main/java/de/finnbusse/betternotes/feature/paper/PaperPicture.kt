package de.finnbusse.betternotes.feature.paper

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.core.model.withMargin
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import de.finnbusse.betternotes.feature.editor.render.PaperPainter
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
 * How a sheet that is [width] wide has to be looked at: null, as a whole, or closer (dp per pt) when nothing
 * of its ruling would be seen. That does not follow the value that is set, else a change of it would not show.
 */
internal fun sheetScale(spec: PageSpec, width: Dp, density: Float): Float? {
    val pattern = spec.template.pattern
    val finest = spec.ruling?.let { min(it, pattern.suggestions.minOrNull() ?: it) } ?: return null
    val whole = width.value / if (spec.isSheet) spec.width else BOARD_WIDTH
    return (PaperGeometry.FADE_SCREEN_SPACING / density / finest).takeIf { it > whole }
}

/** What a picture shows: [scale] dp per pt, or the whole sheet; a [piece] is cut out of it where the pattern is. */
private data class PaperLook(val spec: PageSpec, val scale: Float?, val strength: Float, val piece: Boolean, val picture: ImageBitmap?)

/** A look and the one before it, while the new one comes over it. */
@Stable
private class Turning(first: PaperLook) {
    private var before by mutableStateOf<PaperLook?>(null)
    private var now by mutableStateOf(first)
    private val share = Animatable(1f)
    private val painter = PaperPainter()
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
                // From its head on: that is what a letter paper is known by.
                val seen = min(picture.height, (picture.width * size.height / size.width).roundToInt())
                canvas.drawBitmap(picture, Rect(0, 0, picture.width, seen), RectF(0f, 0f, size.width, size.height), paint)
            }
            spec.own != null -> canvas.drawColor(spec.paperColor)
            else -> {
                val at = if (look.piece) pieceOf(spec, height) else Piece()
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

    /** Its first line, the corner of its margin, its first stave or where its columns end, not the empty head of the sheet. */
    private fun pieceOf(spec: PageSpec, height: Float): Piece = when (spec.template.pattern) {
        PaperPattern.LINED -> Piece(top = PaperGeometry.ruledTop(spec.spacing) - spec.spacing, higher = 2f)
        PaperPattern.SQUARED -> if (spec.template.withMargin) Piece(wider = 2f, higher = 2f) else Piece()
        PaperPattern.CORNELL -> (spec.spacing * 3.5f).let { top -> Piece(top = top, higher = ((top + height * 0.7f) / PaperGeometry.cornellSummaryTop(1f) - top) / height) }
        PaperPattern.MUSIC -> Piece(PaperGeometry.MUSIC_SIDE / 2, PaperGeometry.MUSIC_TOP - 3.5f * spec.spacing, wider = 2f, higher = 3f)
        else -> Piece()
    }
}

/**
 * A sheet of paper as it will be, drawn by the painter of the pages: nothing has to be waited for, and a
 * change comes over what was there before. [strength] makes the lines stronger than on a page: in a small
 * picture they would be too pale. [content] lies on it.
 */
@Composable
internal fun PaperPicture(
    spec: PageSpec,
    modifier: Modifier = Modifier,
    scale: Float? = null,
    strength: Float = 1.6f,
    corner: Dp = 8.dp,
    piece: Boolean = false,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val picture = if (spec.own != null) rememberOwnPicture(spec.own) else null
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
private fun rememberOwnPicture(sheet: OwnSheet): ImageBitmap? {
    val papers = LocalAppContainer.current.ownPapers
    val width = with(LocalDensity.current) { OwnPictureWidth.roundToPx() }
    val picture by produceState<ImageBitmap?>(null, papers, sheet, width) { value = papers.picture(sheet, width)?.asImageBitmap() }
    return picture
}

/** Wide enough for the largest picture of a sheet there is. */
private val OwnPictureWidth = 200.dp
