package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import kotlin.math.max
import kotlin.math.roundToInt

/** One of the answers to a question: [text] is the sentence that is seen when it is chosen, [picture] stands before the words. */
internal class Answer<T>(val value: T, val title: String, val text: String, val picture: (@Composable (Modifier) -> Unit)? = null)

/**
 * A few large answers under each other, one of which is [chosen]. It turns to ink and unfolds, its sentence comes, and the others make
 * room; all of that is one movement. There is always room for the tallest sentence, so nothing around them moves.
 *
 * @param isTurned the whole page has another look now, which is uncovered bit by bit: what is seen of it has its colours already
 */
@Composable
internal fun <T> Answers(answers: List<Answer<T>>, chosen: T?, onChoose: (T) -> Unit, modifier: Modifier = Modifier, isCentred: Boolean = true, isLow: Boolean = false, isTurned: () -> Boolean = { false }) {
    val haptics = rememberHaptics()
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val cards = remember(answers.size) { answers.map { Card(if (it.value == chosen) 1f else 0f) } }
    Layout(
        content = {
            answers.forEachIndexed { i, answer ->
                val isChosen = answer.value == chosen
                LaunchedEffect(cards, isChosen) { cards[i].open.animateTo(if (isChosen) 1f else 0f, spec) }
                key(answer.value) {
                    AnswerCard(answer, cards[i], isChosen, isCentred, isLow, isTurned) {
                        if (!isChosen) haptics.tick()
                        onChoose(answer.value)
                    }
                }
            }
        },
        modifier = modifier.selectableGroup(),
    ) { measurables, constraints ->
        val gap = GAP.roundToPx()
        val placed = measurables.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }
        layout(constraints.maxWidth, cards.sumOf { it.closed } + cards.maxOf { it.more } + gap * (cards.size - 1)) {
            var y = 0
            placed.forEach {
                it.place(0, y)
                y += it.height + gap
            }
        }
    }
}

/** How far an answer is open. [closed] and [more] are its height and what opening adds to it, as it was laid out last. */
private class Card(open: Float) {
    val open = Animatable(open)
    var closed = 0
    var more = 0
}

@Composable
private fun <T> AnswerCard(answer: Answer<T>, card: Card, isChosen: Boolean, isCentred: Boolean, isLow: Boolean, isTurned: () -> Boolean, onChoose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ground = answerGround
    val touch = remember { MutableInteractionSource() }
    val isPressed by touch.collectIsPressedAsState()
    // Pressed, the corners give way a little, as those of every button of the app.
    val press = animateFloatAsState(if (isPressed) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    fun ink() = if (!isTurned()) card.open.value.coerceIn(0f, 1f) else if (isChosen) 1f else 0f
    val align = if (isCentred && answer.picture == null) TextAlign.Center else TextAlign.Start
    Layout(
        content = {
            BasicText(
                answer.title,
                Modifier.layoutId(TITLE),
                style = MaterialTheme.typography.titleMediumEmphasized.copy(textAlign = align),
                color = { lerp(scheme.onSurface, scheme.onPrimary, ink()) },
            )
            BasicText(
                answer.text,
                Modifier.layoutId(TEXT).graphicsLayer { alpha = ((card.open.value - .35f) / .65f).coerceIn(0f, 1f) },
                style = MaterialTheme.typography.bodyMedium.copy(textAlign = align),
                color = { scheme.onPrimary.copy(alpha = .78f) },
            )
            // A small sheet that is taken nearer when it is chosen. It is drawn once, as large as it gets.
            answer.picture?.invoke(
                Modifier.layoutId(PICTURE).graphicsLayer {
                    transformOrigin = TransformOrigin(0f, .5f)
                    scaleX = lerp(AFAR, 1f, card.open.value)
                    scaleY = scaleX
                },
            )
        },
        modifier = Modifier
            .graphicsLayer {
                shape = RoundedCornerShape((CORNER - 10f * press.value).coerceAtLeast(8f).dp)
                clip = true
            }
            .drawBehind { drawRect(lerp(ground, scheme.primary, ink())) }
            .selectable(isChosen, touch, ripple(), role = Role.RadioButton, onClick = onChoose),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val open = card.open.value
        val sheetSize = (if (isLow) 44.dp else 56.dp).roundToPx()
        val sheet = measurables.firstOrNull { it.layoutId == PICTURE }?.measure(Constraints.fixed(sheetSize, sheetSize))
        val sheetAt = 12.dp.roundToPx()
        // Beside a sheet the words glide with its edge; they are broken once, for the room they have in the end.
        val side = 24.dp.roundToPx()
        val from = if (sheet == null) side else sheetAt + (sheetSize * lerp(AFAR, 1f, open)).roundToInt() + 16.dp.roundToPx()
        val room = Constraints(maxWidth = max(0, width - side - if (sheet == null) side else sheetAt + sheetSize + 16.dp.roundToPx()))
        val title = measurables.first { it.layoutId == TITLE }.measure(room)
        val text = measurables.first { it.layoutId == TEXT }.measure(room)

        val edge = (if (isLow) 12.dp else 16.dp).roundToPx()
        val between = 4.dp.roundToPx()
        val words = title.height + between + text.height
        card.closed = max((if (isLow) 48.dp else 56.dp).roundToPx(), title.height + edge * 2)
        card.more = max(words + edge * 2, if (sheet == null) 0 else sheetSize + sheetAt * 2) - card.closed
        val height = max(0, card.closed + (card.more * open).roundToInt())
        layout(width, height) {
            fun x(wide: Int) = if (isCentred && sheet == null) (width - wide) / 2 else from
            val top = lerp((card.closed - title.height) / 2f, (card.closed + card.more - words) / 2f, open).roundToInt()
            title.place(x(title.width), top)
            text.place(x(text.width), top + title.height + between)
            sheet?.place(sheetAt, (height - sheetSize) / 2)
        }
    }
}

/** What answers and fields lie on: white on paper, and in the dark a step above the ground. */
internal val answerGround: Color
    @Composable get() = if (BnTheme.isDark) BnTheme.card else BnTheme.pane

private const val TITLE = "title"
private const val TEXT = "text"
private const val PICTURE = "picture"

/** The size of the small sheet of an answer that is not chosen, as a part of what it has when it is. */
private const val AFAR = .66f
private const val CORNER = 28f
private val GAP = 8.dp
