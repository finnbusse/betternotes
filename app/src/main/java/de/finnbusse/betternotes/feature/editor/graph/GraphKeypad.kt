package de.finnbusse.betternotes.feature.editor.graph

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.ChromeHaptics
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics
import kotlinx.coroutines.launch

/** What a key shows: [text], for a power with [raised] behind it. [low] is how far below the middle its baseline lies, in ems. */
private class Face(val text: String, val size: Int, val raised: String? = null, val weight: FontWeight = FontWeight.Normal, val low: Float = LOW)

private fun digit(text: String) = Face(text, size = 20, weight = FontWeight.Medium)

/** The keys as they lie, and what stands on them. The last three columns but one are on a field of their own. */
private val ROWS = listOf(
    listOf(GraphKey.X, GraphKey.SQUARE, GraphKey.POWER, GraphKey.D7, GraphKey.D8, GraphKey.D9, GraphKey.OVER),
    listOf(GraphKey.ROOT, GraphKey.OPEN, GraphKey.CLOSE, GraphKey.D4, GraphKey.D5, GraphKey.D6, GraphKey.TIMES),
    listOf(GraphKey.SIN, GraphKey.COS, GraphKey.TAN, GraphKey.D1, GraphKey.D2, GraphKey.D3, GraphKey.MINUS),
    listOf(GraphKey.E, GraphKey.LN, GraphKey.PI, GraphKey.D0, GraphKey.COMMA, GraphKey.DELETE, GraphKey.PLUS),
)

private const val FIRST_FIELD_COLUMN = 3
private const val FIELD_COLUMNS = 3

private fun face(key: GraphKey, decimal: Char): Face? = when (key) {
    GraphKey.SQUARE -> Face("x", 18, raised = "2")
    GraphKey.POWER -> Face("x", 18, raised = "n")
    GraphKey.ROOT -> Face("√", 18)
    GraphKey.OPEN -> Face("(", 18)
    GraphKey.CLOSE -> Face(")", 18)
    GraphKey.SIN, GraphKey.COS, GraphKey.TAN, GraphKey.LN -> Face(key.opens!!, 15)
    GraphKey.COMMA -> digit(decimal.toString())
    GraphKey.PLUS, GraphKey.MINUS -> Face(key.char.toString(), 22, low = LOW_SIGN)
    GraphKey.OVER -> Face("/", 20)
    // so large that the dot is as heavy as its neighbours
    GraphKey.TIMES -> Face("·", 30, low = LOW_DOT)
    GraphKey.DELETE, GraphKey.BAR, GraphKey.CLEAR -> null
    else -> if (key.char!!.isDigit()) digit(key.char.toString()) else Face(key.char.toString(), 18)
}

/** What a screen reader says; null for a key that is said as it is written. */
@StringRes
internal fun name(key: GraphKey): Int? = when (key) {
    GraphKey.SQUARE -> R.string.graph_key_square
    GraphKey.POWER -> R.string.graph_key_power
    GraphKey.OVER -> R.string.graph_key_over
    GraphKey.ROOT -> R.string.graph_key_root
    GraphKey.OPEN -> R.string.graph_key_open
    GraphKey.CLOSE -> R.string.graph_key_close
    GraphKey.TIMES -> R.string.graph_key_times
    GraphKey.SIN -> R.string.graph_key_sin
    GraphKey.COS -> R.string.graph_key_cos
    GraphKey.TAN -> R.string.graph_key_tan
    GraphKey.MINUS -> R.string.graph_key_minus
    GraphKey.LN -> R.string.graph_key_ln
    GraphKey.PI -> R.string.graph_key_pi
    GraphKey.COMMA -> R.string.graph_key_comma
    GraphKey.DELETE -> R.string.graph_key_delete
    GraphKey.PLUS -> R.string.graph_key_plus
    GraphKey.BAR -> R.string.graph_key_bar
    GraphKey.CLEAR -> R.string.graph_key_clear
    else -> null
}

/** The key a held one is. */
private fun held(key: GraphKey): GraphKey? = when (key) {
    GraphKey.OPEN -> GraphKey.BAR
    GraphKey.DELETE -> GraphKey.CLEAR
    else -> null
}

/**
 * The keys of the card. Every cell is a target, without gaps. A key that is pressed composes
 * nothing here, except keys that begin or cease to have an effect.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun GraphKeypad(card: GraphCardState, keyWidth: Dp, keyHeight: Dp, modifier: Modifier = Modifier) {
    val haptics = rememberChromeHaptics()
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val field = ChromeDefaults.wellColor
    val ink = MaterialTheme.colorScheme.onSurface
    val motion = MaterialTheme.motionScheme
    val press = remember(ink, motion) { KeyPress(ink, motion.fastEffectsSpec()) }
    var bar by remember { mutableStateOf(false) }
    Box(
        modifier
            .semantics { isTraversalGroup = true }
            .drawBehind {
                val radius = FieldRadius.toPx()
                drawRoundRect(
                    field,
                    Offset(FIRST_FIELD_COLUMN * keyWidth.toPx(), 0f),
                    Size(FIELD_COLUMNS * keyWidth.toPx(), size.height),
                    CornerRadius(radius),
                )
            },
    ) {
        Column {
            for (row in ROWS) Row {
                for (key in row) Key(card, key, haptics, measurer, press, Modifier.size(keyWidth, keyHeight), if (key == GraphKey.OPEN) ({ bar = it }) else null)
            }
        }
        // As long as the finger that asked for it is down.
        AnimatedVisibility(
            bar,
            Modifier.offset(keyWidth * 1.5f - BarWidth / 2, keyHeight - BarGap - BarHeight).clearAndSetSemantics {},
            enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), COMING_SCALE, TransformOrigin(0.5f, 1f)),
            exit = fadeOut(motion.fastEffectsSpec()),
        ) {
            BnFloatingSurface(Modifier.size(BarWidth, BarHeight), RoundedCornerShape(16.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text("|x|", style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, fontWeight = FontWeight.Normal))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Key(
    card: GraphCardState,
    key: GraphKey,
    haptics: ChromeHaptics,
    measurer: TextMeasurer,
    press: KeyPress,
    modifier: Modifier,
    onHeld: ((Boolean) -> Unit)?,
) {
    val on by remember(card, key) { derivedStateOf { card.session.can(key) } }
    val shade = animateFloatAsState(if (on) 1f else OFF, MaterialTheme.motionScheme.fastEffectsSpec(), label = "key")
    val source = remember { MutableInteractionSource() }
    val held = held(key)
    val face = remember(key, card) { face(key, card.session.decimal) }
    val spoken = name(key)?.let { stringResource(it) } ?: face!!.text
    Box(
        modifier
            .semantics { contentDescription = spoken }
            .combinedClickable(
                interactionSource = source,
                indication = press,
                enabled = on,
                role = Role.Button,
                onLongClickLabel = held?.let { stringResource(name(it)!!) },
                onLongClick = held?.let {
                    {
                        if (card.type(it)) {
                            haptics.longPress()
                            onHeld?.invoke(true)
                        }
                    }
                },
                hapticFeedbackEnabled = false,
            ) { if (card.type(key)) haptics.tick() },
        contentAlignment = Alignment.Center,
    ) {
        if (face == null) {
            BnIcon(R.drawable.ms_backspace, null, Modifier.size(22.dp).graphicsLayer { alpha = shade.value }, MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Label(face, measurer, MaterialTheme.colorScheme.onSurface) { shade.value }
        }
    }
    if (onHeld != null) {
        LaunchedEffect(source, onHeld) {
            source.interactions.collect { if (it is PressInteraction.Release || it is PressInteraction.Cancel) onHeld(false) }
        }
    }
}

/** The sign on a key, drawn so that all of a row stand on one line. */
@Composable
private fun Label(face: Face, measurer: TextMeasurer, color: Color, alpha: () -> Float) {
    val family = MaterialTheme.typography.titleMedium.fontFamily
    val density = LocalDensity.current
    val set = remember(face, measurer, family, density) {
        fun set(text: String, size: Float): TextLayoutResult =
            measurer.measure(text, TextStyle(fontFamily = family, fontWeight = face.weight, fontSize = size.sp), softWrap = false, maxLines = 1, density = density)
        set(face.text, face.size.toFloat()) to face.raised?.let { set(it, face.size * RAISED_SIZE) }
    }
    val (text, raised) = set
    Box(
        Modifier.drawBehind {
            val em = face.size.sp.toPx()
            val space = if (raised == null) 0f else em * RAISED_SIZE * RAISED_SPACE
            val from = center.x - (text.size.width + space + (raised?.size?.width ?: 0)) / 2
            val baseline = center.y + em * face.low
            drawText(text, color, Offset(from, baseline - text.firstBaseline), alpha())
            if (raised != null) drawText(raised, color, Offset(from + text.size.width + space, baseline - em * RAISED_SIZE * RAISED_BY - raised.firstBaseline), alpha())
        },
    )
}

/** A pressed key lies on a disc, which goes softly when it is let go. */
private class KeyPress(private val color: Color, private val going: AnimationSpec<Float>) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Disc(interactionSource)
    override fun equals(other: Any?): Boolean = other is KeyPress && other.color == color && other.going == going
    override fun hashCode(): Int = color.hashCode() * 31 + going.hashCode()

    private inner class Disc(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode {
        private val shown = Animatable(0f)

        override fun onAttach() {
            coroutineScope.launch {
                var pressed = 0
                var focused = 0
                source.interactions.collect {
                    when (it) {
                        is PressInteraction.Press -> pressed++
                        is PressInteraction.Release, is PressInteraction.Cancel -> pressed--
                        is FocusInteraction.Focus -> focused++
                        is FocusInteraction.Unfocus -> focused--
                    }
                    launch { if (pressed + focused > 0) shown.snapTo(1f) else shown.animateTo(0f, going) { invalidateDraw() } }
                    invalidateDraw()
                }
            }
        }

        override fun ContentDrawScope.draw() {
            if (shown.value > 0f) drawCircle(color, DiscSize.toPx() / 2, alpha = PRESSED * shown.value.coerceIn(0f, 1f))
            drawContent()
        }
    }
}

private val FieldRadius = 20.dp
private val DiscSize = 42.dp
private const val PRESSED = 0.1f
private const val OFF = 0.38f

private val BarWidth = 48.dp
private val BarHeight = 44.dp

/** Between the sign that is shown and the key below it. */
private val BarGap = 8.dp
internal const val COMING_SCALE = 0.94f

// The type of the keys in ems: where the baseline lies, so that every sign stands in the middle, and a raised sign.
private const val LOW = 0.285f
private const val LOW_SIGN = 0.26f
private const val LOW_DOT = 0.34f
private const val RAISED_SIZE = 0.66f
private const val RAISED_BY = 0.52f
private const val RAISED_SPACE = 0.06f
