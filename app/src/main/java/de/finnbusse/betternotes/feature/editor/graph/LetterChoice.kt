package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.core.ui.components.DisabledAlpha
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.floatingLayer
import kotlinx.coroutines.flow.collectLatest

/**
 * The letters over a held key, and the bar a held "(" becomes. They take no touches: the finger that
 * chooses lies on the key. They are always there and only seen while something is held, so nothing is
 * composed when a key is held or a finger goes from letter to letter.
 *
 * They lie in a parent that begins at the left edge of the window and at the upper edge of the keyboard.
 */
@Composable
internal fun LetterChoice(form: KeyboardForm, lines: Int, held: KeysHeld, modifier: Modifier = Modifier) {
    val cap = form.capHeight(lines)
    val row = form.letters
    val cell = form.letterCell
    val high = if (row == LetterRow.WIDE) cap else form.letterHigh
    val grown = form.words
    val at = form.lettersAt(lines)
    val formulas = rememberFormulaType()
    val scheme = MaterialTheme.colorScheme
    Box(modifier) {
        Above(at, row.width(cell), row.height(cap, high), row.corner, isThere = { held.letters != null }) {
            // what was chosen stays to be seen while the row goes
            val now = remember { arrayOfNulls<LettersHeld>(1) }
            Spacer(
                Modifier.size(row.width(cell), row.height(cap, high)).drawBehind {
                    held.letters?.let { now[0] = it }
                    val shown = now[0] ?: return@drawBehind
                    val top = if (row == LetterRow.WIDE) 0.dp else LetterRow.EDGE
                    row.lines.forEachIndexed { j, letters ->
                        letters.forEachIndexed { i, letter ->
                            val middle = (LetterRow.EDGE + cell * i + cell / 2).toPx()
                            val y = (top + high * j).toPx()
                            val isChosen = letter == shown.chosen
                            val seen = if (letter in shown.offered) 1f else DisabledAlpha
                            if (isChosen) drawCircle(scheme.primary, minOf(Chosen * grown, high - 4.dp, cell).toPx() / 2, Offset(middle, y + high.toPx() / 2))
                            val base = y + (high / 2 + if (row == LetterRow.WIDE) form.faceBase(lines) else 6.5f.dp * grown).toPx()
                            val glyph = formulas.glyph(letter.toString(), FormulaType.Face.ITALIC, Letter.toPx() * grown)
                            val ink = if (isChosen) scheme.onPrimary else scheme.onSurface
                            drawText(glyph.layout, ink, Offset(middle - glyph.advance / 2, base - glyph.layout.firstBaseline), alpha = seen)
                            if (letter in shown.used) {
                                val up = (if (row == LetterRow.WIDE) 11.dp else 5.dp) + Dot / 2
                                drawCircle(if (isChosen) scheme.onPrimary else scheme.onSurfaceVariant, Dot.toPx() / 2, Offset(middle, y + (high - up).toPx()), alpha = seen)
                            }
                        }
                    }
                },
            )
        }
        val open = form.block.caps.indexOfFirst { it.cap == Cap.Write(GraphKey.OPEN) }
        if (form.block == KeyBlock.NARROW) {
            val key = form.capsIn(1f, lines)[open]
            val x = form.blockLeft + ((key.left + key.right) / 2f).dp - BarWidth * grown / 2
            Above(DpOffset(x, form.blockTop(lines) + key.top.dp - 8.dp - BarHeight * grown), BarWidth * grown, BarHeight * grown, BarHeight * grown / 2, isThere = { held.isBar }) {
                Spacer(
                    Modifier.size(BarWidth * grown, BarHeight * grown).drawBehind {
                        val size = 24.dp.toPx() * grown
                        val line = formulas.glyph("|", FormulaType.Face.UPRIGHT, size)
                        val x = formulas.glyph("x", FormulaType.Face.ITALIC, size)
                        var left = (this.size.width - line.advance * 2 - x.advance) / 2
                        for (glyph in listOf(line, x, line)) {
                            drawText(glyph.layout, scheme.onSurface, Offset(left, this.size.height * .625f - glyph.layout.firstBaseline))
                            left += glyph.advance
                        }
                    },
                )
            }
        }
    }
}

/** A small surface over a held key. It comes and goes quickly, at its place. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Above(at: DpOffset, width: Dp, height: Dp, corner: Dp, isThere: () -> Boolean, content: @Composable () -> Unit) {
    val seen = remember { Animatable(0f) }
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(Unit) { snapshotFlow { isThere() }.collectLatest { seen.animateTo(if (it) 1f else 0f, effects) } }
    val isDark = BnTheme.isDark
    val ground = if (isDark) Color(0xFF605D58) else Color.White
    val edge = if (isDark) Color.White.copy(alpha = .16f) else MaterialTheme.colorScheme.onSurface.copy(alpha = .22f)
    val shape = RoundedCornerShape(corner)
    Box(
        Modifier.absoluteOffset(at.x, at.y)
            .floatingLayer({ TransformOrigin.Center }, { seen.value }, { SMALL + (1f - SMALL) * seen.value })
            .size(width, height)
            .dropShadow(shape, Shadow(radius = 24.dp, color = Color.Black.copy(alpha = .28f), offset = DpOffset(0.dp, 10.dp)))
            .dropShadow(shape, Shadow(radius = 5.dp, color = Color.Black.copy(alpha = .18f), offset = DpOffset(0.dp, 2.dp)))
            .drawBehind { surface(ground, edge, corner) },
    ) { content() }
}

/** A ground with a line of 1 dp around it, outside. */
internal fun DrawScope.surface(ground: Color, edge: Color, corner: Dp) {
    val line = 1.dp.toPx()
    drawRoundRect(ground, cornerRadius = CornerRadius(corner.toPx()))
    drawRoundRect(edge, Offset(-line / 2, -line / 2), Size(size.width + line, size.height + line), CornerRadius(corner.toPx() + line / 2), Stroke(line))
}

private val Chosen = 44.dp
private val Letter = 28.dp
private val Dot = 4.dp
private val BarWidth = 48.dp
private val BarHeight = 44.dp
private const val SMALL = .96f
