package de.finnbusse.betternotes.feature.editor.graph

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.textEntryKey
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.ChromeHaptics
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** The colours of the keyboard, as they are in the theme of now. */
@Immutable
internal data class KeyColors(
    val isDark: Boolean,
    val ground: Color,
    val key: Color,
    val digit: Color,
    val off: Color,
    val ink: Color,
    val soft: Color,
    val accent: Color,
    val onAccent: Color,
    val doneOff: Color,
    val onDoneOff: Color,

    /** Below the line with the cursor, below a number a finger can pull, and below one that is selected. */
    val field: Color,
    val held: Color,
    val selected: Color,
) {
    /** Every cap and chip is pressed in the same way: a fifth of the colour of its sign over its own. */
    fun pressed(of: Color, ink: Color = this.ink, how: Float = 1f): Color = mixed(of, ink, PRESSED * how)

    companion object {
        private const val PRESSED = 0.2f
    }
}

/** "Fertig" while it is not possible: ground and word, in the light and in the dark. */
private val OffOnLight = Color(0xFFE8E7E4) to Color(0xFFA8A6A2)
private val OffOnDark = Color(0xFF444240) to Color(0xFF8B8883)

@Composable
internal fun keyColors(): KeyColors {
    val scheme = MaterialTheme.colorScheme
    val isDark = BnTheme.isDark
    val (off, offInk) = if (isDark) OffOnDark else BnTheme.keyOff to OffOnLight.second
    return KeyColors(
        isDark, BnTheme.keyboard, BnTheme.key, BnTheme.keyDigit, BnTheme.keyOff,
        scheme.onSurface, scheme.onSurfaceVariant, scheme.primary, scheme.onPrimary, off, offInk,
        field = if (isDark) ChromeDefaults.wellColor else scheme.surfaceContainerLowest,
        held = ChromeDefaults.wellSelectedColor,
        selected = if (isDark) scheme.primary.copy(alpha = .3f) else scheme.onSurface.copy(alpha = .13f),
    )
}

/** What a screen reader says; null for a key that is said as it is written. */
@StringRes
private fun name(key: GraphKey): Int? = when (key) {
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
    else -> null
}

/** Mixes in the values of the screen, as one colour lying over the other does. */
internal fun mixed(from: Color, to: Color, part: Float): Color = if (part <= 0f) {
    from
} else {
    fun of(a: Float, b: Float) = ((a + (b - a) * part) * 255).roundToInt() / 255f
    Color(of(from.red, to.red), of(from.green, to.green), of(from.blue, to.blue), of(from.alpha, to.alpha))
}

/** Google Sans Flex as it stands on keys and chips: upright, of one shape in every size. */
@OptIn(ExperimentalTextApi::class)
internal fun keyFont(weight: Int): FontFamily = FontFamily(
    Font(
        R.font.google_sans_flex,
        FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", 24f), FontVariation.Setting("ROND", 0f)),
    ),
)

internal val KeyFont400 = keyFont(400)
internal val KeyFont500 = keyFont(500)
internal val KeyFont600 = keyFont(600)

/**
 * The base line that lies nearest to [y] on a whole pixel, the upper one of two that are as near: letters
 * always stand on one, and where that is must not depend on where their row lies.
 */
internal fun wholeLine(y: Float): Float = ceil(y - .5f - .01f)

/** One sign of a face: its place from the middle of the cap, and its base line from the upper edge. */
private class Piece(val text: TextLayoutResult, val x: Float, base: Float) {
    val base = wholeLine(base)
}

/**
 * What stands on the caps, measured once. Everything that is written stands on one base line, [below] dp
 * under the middle of the cap; signs like + stand by their ink in the middle of it.
 */
private class KeyFaces(
    private val measurer: TextMeasurer,
    private val density: Density,
    private val formulas: FormulaType,
    private val size: Float,
    private val below: Float,
    private val done: Float,
    small: Float,
    private val decimal: Char,
    private val words: Map<Cap, String>,
) {
    private val pieces = HashMap<Any, List<Piece>>()

    /** The face of [cap] on a cap [height] px high; the one letter key shows [letter]. */
    fun of(cap: Cap, height: Float, letter: Char): List<Piece> {
        if (cap == Cap.Letter) return pieces.getOrPut(letter) { italic(letter.toString(), height) }
        return pieces.getOrPut(cap) { build(cap, height) }
    }

    private fun base(height: Float) = height / 2 + px(below)

    private fun build(cap: Cap, height: Float): List<Piece> = when (cap) {
        is Cap.Write -> when (val key = cap.key) {
            GraphKey.SQUARE -> power("2", FormulaType.Face.UPRIGHT, height)
            GraphKey.POWER -> power("n", FormulaType.Face.ITALIC, height)
            GraphKey.OPEN -> serif("(", 28, height)
            GraphKey.CLOSE -> serif(")", 28, height)
            GraphKey.BAR -> bar(27 * size, base(height))
            GraphKey.ROOT -> flex("√", 25f, KeyFont400, base(height))
            GraphKey.PI -> row(base(height), formulas.glyph("π", FormulaType.Face.PI, px(28 * size)))
            GraphKey.SIN, GraphKey.COS, GraphKey.TAN, GraphKey.LN -> serif(key.opens!!, 25, height)
            GraphKey.COMMA -> flex(decimal.toString(), 30f, KeyFont500, base(height))
            GraphKey.PLUS, GraphKey.MINUS -> sign(key.char!!, 30f, KeyFont400, .31f, height)
            GraphKey.TIMES -> sign('·', 42f, KeyFont500, .312f, height)
            GraphKey.OVER -> sign('/', 27f, KeyFont400, .358f, height)
            GraphKey.DELETE, GraphKey.CLEAR -> emptyList()
            else -> if (key.char!!.isDigit()) flex(key.char.toString(), 28f, KeyFont500, base(height)) else italic(key.char.toString(), height)
        }
        Cap.Letter, Cap.Cursor -> emptyList()
        Cap.Cancel -> word(words.getValue(cap), CANCEL, KeyFont500, height)
        Cap.Done -> word(words.getValue(cap), (17f * done + 1).roundToInt().toFloat(), KeyFont600, height)
    }

    private fun px(dp: Float) = dp * density.density

    private fun italic(text: String, height: Float) = row(base(height), formulas.glyph(text, FormulaType.Face.ITALIC, px(30 * size)))
    private fun serif(text: String, dp: Int, height: Float) = row(base(height), formulas.glyph(text, FormulaType.Face.UPRIGHT, px(dp * size)))

    private fun power(raised: String, face: FormulaType.Face, height: Float): List<Piece> {
        val em = px(30 * size)
        val base = formulas.glyph("x", FormulaType.Face.ITALIC, em)
        val small = formulas.glyph(raised, face, em * .62f)
        val gap = .07f * em * .62f
        val from = -(base.advance + gap + small.advance) / 2
        return listOf(Piece(base.layout, from, base(height)), Piece(small.layout, from + base.advance + gap, base(height) - .56f * .62f * em))
    }

    /** |x|, also small in the corner of the bracket that becomes it, and over that one when it has. */
    fun bar(dp: Float, base: Float): List<Piece> {
        val line = formulas.glyph("|", FormulaType.Face.UPRIGHT, px(dp))
        return row(base, line, formulas.glyph("x", FormulaType.Face.ITALIC, px(dp)), line)
    }

    /** The small one, its base line from the upper edge of its line; smaller still on very narrow caps. */
    val corner = bar(CORNER * small, px(CORNER_BASE))

    private fun row(base: Float, vararg glyphs: FormulaType.Glyph): List<Piece> {
        var x = -glyphs.sumOf { it.advance.toDouble() }.toFloat() / 2
        return glyphs.map { glyph -> Piece(glyph.layout, x, base).also { x += glyph.advance } }
    }

    private fun flex(text: String, dp: Float, font: FontFamily, base: Float): List<Piece> = plain(text, px(dp * size), font, base)

    /** [middle]: so far above the base line the middle of its ink lies, in ems. */
    private fun sign(char: Char, dp: Float, font: FontFamily, middle: Float, height: Float) =
        plain(char.toString(), px(dp * size), font, height / 2 + middle * px(dp * size))

    private fun word(text: String, dp: Float, font: FontFamily, height: Float) = plain(text, px(dp), font, height / 2 + WORD_MIDDLE * px(dp))

    private fun plain(text: String, px: Float, font: FontFamily, base: Float): List<Piece> {
        val style = TextStyle(fontFamily = font, fontSize = with(density) { px.toSp() }, textMotion = TextMotion.Animated, fontWeight = null)
        val layout = measurer.measure(text, style, softWrap = false, maxLines = 1, skipCache = true)
        return listOf(Piece(layout, -layout.getHorizontalPosition(text.length, true) / 2, base))
    }

    private companion object {
        /** The middle of small letters above the base line, in ems. */
        const val WORD_MIDDLE = .358f
        const val CANCEL = 15f
        const val CORNER = 13f
        const val CORNER_BASE = 14f
    }
}

/** What moves on a cap; read by the draw block of the keys alone. */
private class CapMotion(isOff: Boolean) {
    val pressed = Animatable(0f)
    val corner = Animatable(0f)
    val off = Animatable(if (isOff) 1f else 0f)
}

/** Whether cap [cap] can do something now. */
private fun GraphSession.can(cap: Cap): Boolean = when (cap) {
    is Cap.Write -> can(cap.key)
    Cap.Letter -> can(GraphKey.of(letterKey))
    Cap.Cursor, Cap.Cancel -> true
    Cap.Done -> canInsert
}

/** Where a finger on the keys is, in dp from the left edge of the window and the upper edge of the keyboard. */
private class PressPlace(private val form: KeyboardForm, private val lines: Int, val keys: KeysPlace) {
    private val row = form.lettersAt(lines)

    fun capAt(x: Float, y: Float) = keys.capAt(x * keys.density, y * keys.density)
    fun letterAt(x: Float, y: Float) = form.letters.letterAt(x.dp - row.x, y.dp - row.y, form.capHeight(lines), form.letterCell, form.letterHigh)
    fun middleOf(cap: Int) = keys.caps[cap].let { (it.left + it.right) / 2f / keys.density }
}

/** From where the keys take touches, in px from the left edge of the window and the upper edge of the keyboard, and where the caps lie. */
internal class KeysPlace(form: KeyboardForm, lines: Int, density: Density) {
    val density = density.density
    val caps: List<IntRect>
    val reach: IntRect

    init {
        fun px(dp: Dp) = (dp.value * density.density).roundToInt()
        val x = px(form.blockLeft)
        val y = px(form.blockTop(lines))
        caps = form.capsIn(density.density, lines).map { it.translate(x, y) }
        val isBeside = form.shape == KeyboardShape.BESIDE
        val half = px(form.gap / 2)
        // at the edges of the surface a target goes on to the edge
        reach = IntRect(
            left = if (isBeside) x - px(12.dp) else if (form.shape == KeyboardShape.SIDE) px(form.width - form.surface) else 0,
            top = if (isBeside) 0 else y - half,
            right = px(form.width),
            bottom = max(caps.maxOf { it.bottom } + px(form.padding), 0),
        )
    }

    /** The cap nearest to a touch: to each belongs half of the gaps around it. */
    fun capAt(x: Float, y: Float): Int {
        var best = 0
        var least = Float.MAX_VALUE
        for (i in caps.indices) {
            val cap = caps[i]
            val away = max(max(cap.left - x, x - cap.right), max(cap.top - y, y - cap.bottom))
            if (away < least) {
                least = away
                best = i
            }
        }
        return best
    }
}

/**
 * All keys of the formula keyboard, as one node with one touch handler and one draw block: no key is
 * composed anew when another one is pressed, and none has a layer of its own.
 *
 * It lies at its place in a parent that begins at the left edge of the window and at the upper edge of
 * the keyboard.
 *
 * @param lines how many lines stand above: on a phone lying down the caps get lower with each
 * @param answers false while the keyboard goes: what a finger still holds then ends, and nothing comes of it
 * @param pen where the pen is, asked at every touch
 * @param rejectsPalms the setting of the app, asked at every touch
 * @param shift so far they are drawn from their place, in px. Touches count at the place itself, so the
 *   keys can be pressed while they still come
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun FormulaKeys(
    session: GraphSession,
    form: KeyboardForm,
    lines: Int,
    held: KeysHeld,
    haptics: ChromeHaptics,
    onDone: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    answers: Boolean = true,
    pen: () -> PenNear = { PenNear.AWAY },
    rejectsPalms: () -> Boolean = { true },
    shift: () -> Offset = { Offset.Zero },
) {
    val density = LocalDensity.current
    val colors = keyColors()
    val block = form.block.caps
    val cap = form.capHeight(lines)
    val place = remember(form, cap, form.blockTop(lines), density) { KeysPlace(form, lines, density) }
    val formulas = rememberFormulaType()
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val words = mapOf(Cap.Cancel to stringResource(R.string.action_cancel), Cap.Done to stringResource(R.string.action_done))
    val faces = remember(form, cap, formulas, measurer, session.decimal, words) {
        val scale = form.faces(lines)
        KeyFaces(measurer, density, formulas, scale, form.faceBase(lines).value, scale / form.words * form.done, minOf(1f, form.capWidth / 44.dp), session.decimal, words)
    }
    val corner = form.corner(lines)
    val backspace = painterResource(R.drawable.ms_backspace)

    val motion = remember(session, form.block) { Snapshot.withoutReadObservation { block.map { CapMotion(!session.can(it.cap)) } } }
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.motionScheme
    val spatial = scheme.fastSpatialSpec<Float>()
    val effects = scheme.fastEffectsSpec<Float>()
    LaunchedEffect(motion) {
        block.forEachIndexed { i, cells ->
            launch { snapshotFlow { session.can(cells.cap) }.collectLatest { motion[i].off.animateTo(if (it) 0f else 1f, effects) } }
        }
    }

    val doneNow by rememberUpdatedState(onDone)
    val cancelNow by rememberUpdatedState(onCancel)
    // with a line more or less the caps lie elsewhere, and a finger that is down goes on all the same
    val now by rememberUpdatedState(PressPlace(form, lines, place))
    val presses = remember(session, motion, haptics) {
        val echo = object : KeyEcho {
            override fun light(cap: Int, on: Boolean) {
                val of = motion[cap]
                val still = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
                scope.launch(start = CoroutineStart.UNDISPATCHED) { if (on) of.pressed.snapTo(1f) else of.pressed.animateTo(0f, effects) }
                // without animations a pressed cap changes its colour, not its shape
                if (!still || !on) scope.launch { of.corner.animateTo(if (on) 1f else 0f, spatial) }
            }

            override fun tick() = haptics.tick()
            override fun confirm() = haptics.confirm()
            override fun holds() = haptics.longPress()
            override fun done() = doneNow()
            override fun cancel() = cancelNow()
        }
        KeyPresses(
            session, block.map { it.cap }, held, echo, scope,
            capAt = { x, y -> now.capAt(x, y) },
            letterAt = { x, y -> now.letterAt(x, y) },
            middleOf = { now.middleOf(it) },
        )
    }
    val longPress = LocalViewConfiguration.current.longPressTimeoutMillis
    presses.longPressMs = max(KeyPresses.LONG_PRESS_MS, longPress)
    DisposableEffect(presses) { onDispose { presses.cancelAll() } }

    val touch = rememberContactWidth()
    val penNow by rememberUpdatedState(pen)
    val rejects by rememberUpdatedState(rejectsPalms)
    val icon = 32 * form.faces(lines)
    Layout(
        content = { for (i in block.indices) KeyNode(session, block[i].cap, presses, i, words[block[i].cap]) },
        modifier = modifier
            .absoluteOffset { place.reach.topLeft }
            .semantics { isTraversalGroup = true }
            .motionEventSpy(touch::look)
            .pointerInput(presses, answers) {
                awaitPointerEventScope {
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            for (change in event.changes) {
                                val x = (change.position.x + now.keys.reach.left) / this.density
                                val y = (change.position.y + now.keys.reach.top) / this.density
                                val id = change.id.value
                                when {
                                    change.changedToDown() -> {
                                        val sense = TouchSense.of(change.type == PointerType.Touch, touch.millimetres, penNow(), rejects())
                                        presses.down(id, x, y, change.uptimeMillis, sense)
                                    }
                                    change.changedToUp() -> presses.up(id, x, y, change.uptimeMillis)
                                    !change.pressed && change.previousPressed -> presses.cancel(id)
                                    change.pressed -> {
                                        presses.move(id, x, y)
                                        if (change.type == PointerType.Touch && rejects() && event.changes.size == 1) presses.spread(id, touch.millimetres)
                                    }
                                }
                                change.consume()
                            }
                        }
                    } finally {
                        presses.cancelAll()
                    }
                }
            }
            .graphicsLayer {
                val by = shift()
                translationX = by.x
                translationY = by.y
            }
            .drawBehind {
                translate(-place.reach.left.toFloat(), -place.reach.top.toFloat()) {
                    for (i in block.indices) {
                        drawCap(block[i].cap, place.caps[i], motion[i], colors, faces, corner.toPx(), session.letterKey, backspace, icon * density.density, form, session)
                    }
                }
            },
    ) { measurables, _ ->
        val nodes = measurables.mapIndexed { i, node -> node.measure(Constraints.fixed(place.caps[i].width, place.caps[i].height)) }
        layout(place.reach.width, place.reach.height) {
            nodes.forEachIndexed { i, node -> node.place(place.caps[i].left - place.reach.left, place.caps[i].top - place.reach.top) }
        }
    }
}

private fun DrawScope.drawCap(
    cap: Cap, at: IntRect, motion: CapMotion, colors: KeyColors, faces: KeyFaces, corner: Float,
    letter: Char, backspace: Painter, icon: Float, form: KeyboardForm, session: GraphSession,
) {
    val off = motion.off.value
    val pressed = motion.pressed.value
    val low = minOf(at.width, at.height)
    val ground = when (cap) {
        Cap.Done -> colors.pressed(mixed(colors.accent, colors.doneOff, off), colors.onAccent, pressed)
        Cap.Cancel -> colors.pressed(colors.ground, how = pressed)
        else -> {
            val key = (cap as? Cap.Write)?.key
            val on = if (key == GraphKey.COMMA || key?.char?.isDigit() == true) colors.digit else colors.key
            colors.pressed(mixed(on, colors.off, off), how = pressed)
        }
    }
    if (cap != Cap.Cancel || pressed > 0f) {
        val round = corner + (low / ROUNDER - corner) * motion.corner.value
        drawRoundRect(ground, Offset(at.left.toFloat(), at.top.toFloat()), Size(at.width.toFloat(), at.height.toFloat()), CornerRadius(round))
    }
    val ink = if (cap == Cap.Done) mixed(colors.onAccent, colors.onDoneOff, off) else colors.ink
    val seen = if (cap == Cap.Done) 1f else 1f - (1f - OFF) * off
    val middle = (at.left + at.right) / 2f
    draw(faces.of(cap, at.height.toFloat(), letter), middle, at.top.toFloat(), ink, seen)
    when (cap) {
        Cap.Cursor -> arrows(at, colors, icon / 32)
        Cap.Letter, Cap.Write(GraphKey.C) -> {
            // three dots: more under it
            val scale = icon / 32
            val y = at.top + 8 * scale + 1.dp.toPx() + DotSize.toPx() / 2
            var x = at.right - 9 * scale - 1.dp.toPx() - DotSize.toPx() / 2
            repeat(3) {
                drawCircle(colors.soft, DotSize.toPx() / 2, Offset(x, y), alpha = seen)
                x -= (DotSize + DotGap).toPx()
            }
        }
        Cap.Write(GraphKey.DELETE) -> translate(middle - icon / 2, (at.top + at.bottom - icon) / 2f) {
            with(backspace) { draw(Size(icon, icon), seen, ColorFilter.tint(colors.ink)) }
        }
        Cap.Write(GraphKey.OPEN) -> if (form.block == KeyBlock.NARROW) {
            // the first piece of a face begins half its width before the middle
            val half = -faces.corner[0].x
            val bracket = -faces.of(cap, at.height.toFloat(), letter)[0].x
            val x = maxOf(at.right - 7.dp.toPx() - half, middle + bracket + .7f.dp.toPx() + half)
            draw(faces.corner, x, at.top.toFloat(), colors.soft, if (session.can(GraphKey.BAR)) 1f else OFF)
        }
        else -> Unit
    }
}

private fun DrawScope.draw(pieces: List<Piece>, x: Float, y: Float, color: Color, alpha: Float) {
    for (piece in pieces) drawText(piece.text, color, Offset(x + piece.x, y + piece.base - piece.text.firstBaseline), alpha = alpha)
}

/** ‹ | › with [scale] px per dp of a cap 72 dp high. */
private fun DrawScope.arrows(at: IntRect, colors: KeyColors, scale: Float) {
    val y = (at.top + at.bottom) / 2f
    val out = minOf(26 * scale + 8.dp.toPx(), at.width / 4.4f)
    val high = 6.5f * scale
    val stroke = Stroke(2 * scale + .1f.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    for (side in intArrayOf(-1, 1)) {
        val x = if (side < 0) at.left + out else at.right - out
        drawPath(
            Path().apply {
                moveTo(x - side * high / 2, y - high)
                lineTo(x + side * high / 2, y)
                lineTo(x - side * high / 2, y + high)
            },
            colors.ink, style = stroke,
        )
    }
    val x = (at.left + at.right) / 2f
    drawLine(colors.accent, Offset(x, y - 11 * scale), Offset(x, y + 11 * scale), 2.2f.dp.toPx(), StrokeCap.Round)
}

/** One key for a screen reader. It draws nothing and is never composed anew: what changes is read by the semantics. */
@Composable
private fun KeyNode(session: GraphSession, cap: Cap, presses: KeyPresses, index: Int, word: String?) {
    val name = word ?: if (cap is Cap.Write) name(cap.key)?.let { stringResource(it) } else null
    val letter = stringResource(R.string.graph_key_letter, "%s")
    val left = stringResource(R.string.graph_cursor_left)
    val right = stringResource(R.string.graph_cursor_right)
    val clear = stringResource(R.string.graph_line_clear)
    val bar = stringResource(R.string.graph_key_bar)
    Spacer(
        Modifier.semantics {
            contentDescription = when {
                cap == Cap.Letter -> letter.replace("%s", session.letterKey.toString())
                cap is Cap.Write && cap.key.isLetter -> letter.replace("%s", cap.key.char.toString())
                cap == Cap.Cursor -> right
                name != null -> name
                else -> (cap as Cap.Write).key.char.toString()
            }
            if (cap == Cap.Cancel || cap == Cap.Done) role = Role.Button else textEntryKey()
            // "Fertig" leads to what is in its way, so it is not off then
            if (!session.can(cap) && (cap != Cap.Done || session.inTheWay == null)) disabled()
            onClick { presses.click(index) }
            when (cap) {
                Cap.Cursor -> {
                    customActions = listOf(
                        CustomAccessibilityAction(left) { session.moveCursor(-1) },
                        CustomAccessibilityAction(right) { session.moveCursor(1) },
                    )
                    val formula = session.current.typed
                    if (formula != null && !formula.isEmpty) {
                        val at = formula.cursor.toFloat()
                        progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..formula.signs.size.toFloat(), (formula.signs.size - 1).coerceAtLeast(0))
                        setProgress { to -> session.moveCursor((to - at).roundToInt()) }
                    }
                }
                Cap.Letter, Cap.Write(GraphKey.C) -> {
                    val own = if (cap == Cap.Letter) session.letterKey else 'c'
                    customActions = (if (cap == Cap.Letter) LetterRow.NARROW else LetterRow.WIDE).lines.joinToString("").filter { it != own && session.can(GraphKey.of(it)) }.map {
                        CustomAccessibilityAction(letter.replace("%s", it.toString())) {
                            session.type(GraphKey.of(it)).also { wrote -> if (wrote && cap == Cap.Letter) session.letterKey = it }
                        }
                    }
                }
                Cap.Write(GraphKey.DELETE) -> customActions = listOf(CustomAccessibilityAction(clear) { session.type(GraphKey.CLEAR) })
                Cap.Write(GraphKey.OPEN) -> if (session.can(GraphKey.BAR) && Cap.Write(GraphKey.BAR) !in presses.caps) {
                    customActions = listOf(CustomAccessibilityAction(bar) { session.type(GraphKey.BAR) })
                }
                else -> Unit
            }
        },
    )
}

private val DotSize = 3.dp
private val DotGap = 2.5.dp

/** A face on a cap that does nothing now. */
private const val OFF = .3f

/** A pressed cap is as round as its height divided by this. */
private const val ROUNDER = 2.4f
