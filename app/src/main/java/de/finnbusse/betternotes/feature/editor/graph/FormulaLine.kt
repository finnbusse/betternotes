package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * A line with a formula. It begins [FormulaBleed] before its first sign, for the hook of an f that
 * reaches out to the left. What does not fit into [width] behind that is set smaller, down to [least]; what does
 * not fit then either is pushed sideways, by the finger or so that the cursor stays in sight.
 *
 * It fills the height it is given and stands in its middle. It says nothing to a screen reader:
 * who shows it says what it is ([spoken]).
 *
 * @param size and
 * @param least sizes of the type in sp
 * @param cursor shows the cursor of the formula
 * @param marked signs with a line below them: something is wrong there. As long as they are pushed out of sight there is no line
 * @param ground what the line lies on; signs that are cut off fade into it
 * @param onTap the gap of the formula that was tapped
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FormulaLine(
    type: FormulaType,
    lead: Lead,
    formula: Formula?,
    decimal: Char,
    width: Dp,
    modifier: Modifier = Modifier,
    size: Int = 24,
    least: Int = 20,
    cursor: Boolean = false,
    marked: IntRange? = null,
    ground: Color = Color.Transparent,
    onTap: ((gap: Int) -> Unit)? = null,
) {
    val room = with(type.density) { width.toPx() }
    val set = remember(type, lead, formula?.signs, formula?.isNaming, decimal, room, size, least, cursor) {
        with(type.density) {
            var set = SetFormula(type, size.sp.toPx(), lead, formula, decimal, cursor)
            var sp = size
            while (set.width + CursorRoom.toPx() > room && sp > least) set = SetFormula(type, (--sp).sp.toPx(), lead, formula, decimal, cursor)
            set to sp.sp.toPx()
        }
    }
    val (line, em) = set
    val scroll = rememberScrollState()
    val gap = if (cursor) formula?.cursor else null
    val follow = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(line, gap, room) {
        if (gap == null) return@LaunchedEffect
        val edge = with(type.density) { CursorEdge.toPx() }
        val x = line.x(gap)
        val from = scroll.value.toFloat()
        val to = if (x - edge < from) x - edge else if (x + edge > from + room) x + edge - room else return@LaunchedEffect
        scroll.animateScrollTo(to.roundToInt().coerceAtLeast(0), follow)
    }
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.onSurface
    val bar = scheme.primary
    val mark = scheme.outline
    val tapped by rememberUpdatedState(onTap)
    Box(
        modifier.width(FormulaBleed + width).drawWithContent {
            drawContent()
            val fade = EdgeFade.toPx()
            if (scroll.value > 0) drawRect(Brush.horizontalGradient(listOf(ground, ground.copy(alpha = 0f)), 0f, fade), size = Size(fade, this.size.height))
            if (scroll.value < scroll.maxValue) {
                val from = this.size.width - fade
                drawRect(Brush.horizontalGradient(listOf(ground.copy(alpha = 0f), ground), from, this.size.width), Offset(from, 0f), Size(fade, this.size.height))
            }
        }.horizontalScroll(scroll, enabled = scroll.maxValue > 0),
    ) {
        val length = FormulaBleed + with(type.density) { maxOf(room, line.width + CursorRoom.toPx()).toDp() }
        Spacer(
            Modifier
                .fillMaxHeight()
                .width(length)
                .then(
                    if (onTap == null) Modifier else Modifier.pointerInput(line) {
                        detectTapGestures { at -> tapped?.invoke(line.gapAt(at.x - FormulaBleed.toPx(), this.size.height / 2f + em * BASELINE - at.y)) }
                    },
                )
                .drawBehind {
                    val start = FormulaBleed.toPx()
                    val baseline = this.size.height / 2 + em * BASELINE
                    val from = if (marked == null) 0f else start + line.x(marked.first)
                    val to = if (marked == null) 0f else start + line.x((marked.last + 1).coerceAtMost(formula?.signs?.size ?: 0))
                    val fade = EdgeFade.toPx()
                    val seenFrom = if (scroll.value > 0) scroll.value + fade else 0f
                    val seenTo = if (scroll.value < scroll.maxValue) scroll.value + start + room - fade else Float.MAX_VALUE
                    if (marked != null && from >= seenFrom && to <= seenTo) {
                        val over = em * MARK_OVER
                        val least = em * MARK_LEAST
                        val short = ((least - (to - from + 2 * over)) / 2).coerceAtLeast(0f)
                        val thick = MarkWidth.toPx()
                        val y = baseline + em * MARK_BELOW
                        drawLine(
                            mark,
                            Offset(from - over - short + thick / 2, y),
                            Offset(to + over + short - thick / 2, y),
                            thick,
                            StrokeCap.Round,
                        )
                    }
                    line.draw(this, start, baseline, ink)
                    if (gap != null) {
                        val thick = CursorWidth.toPx()
                        val bottom = baseline + em * CURSOR_BELOW - line.cursorRaise(gap)
                        drawRoundRect(
                            bar,
                            Offset(start + line.x(gap) + line.cursorRoom(gap) + thick / 2, bottom - em * CURSOR_HEIGHT),
                            Size(thick, em * CURSOR_HEIGHT),
                            CornerRadius(thick / 2),
                        )
                    }
                },
        )
    }
}

/** So much of a [FormulaLine] lies before its first sign. */
internal val FormulaBleed = 6.dp

private val CursorWidth = 2.dp

/** The cursor takes no room in the line, but at its end it has to be seen. */
private val CursorRoom = 4.dp

/** So much of a line that is pushed sideways is seen on the other side of the cursor. */
private val CursorEdge = 24.dp
private val EdgeFade = 12.dp
private val MarkWidth = 2.dp

// In ems of the line. 27 dp high in a line of 24 sp, 5 dp of it below the baseline.
private const val CURSOR_HEIGHT = 1.12f
private const val CURSOR_BELOW = 0.22f

/** The baseline lies this much below the middle of the line, so that the signs stand in it. */
private const val BASELINE = 0.235f

/** The middle of the mark, 10 dp below the baseline; it reaches a little over its signs on both sides. */
private const val MARK_BELOW = 0.42f
private const val MARK_OVER = 0.04f
private const val MARK_LEAST = 0.3f
