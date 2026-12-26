package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.offset
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.DisabledAlpha
import de.finnbusse.betternotes.core.ui.untouched
import de.finnbusse.betternotes.feature.editor.chrome.ChromeHaptics
import de.finnbusse.betternotes.feature.editor.chrome.colorToHex
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Sizes of what stands in the slot. They follow from the form alone. */
@Stable
private class SlotSizes(form: KeyboardForm) {
    /** The row is so narrow that everything comes closer. */
    private val isTight = form.isSmall || form.slotWidth < KeyboardForm.TIGHT
    val high = form.chip
    val inside = if (isTight) 10.dp else 16.dp
    val gap = if (isTight) 6.dp else 8.dp

    /** A chip with a short word is still wider than high. */
    val least = high + 8.dp

    /** In the narrowest windows words on chips stay smaller: what is wrong has to be read beside them. */
    val word = (if (isTight) 14.dp else 15.dp) * form.words.coerceAtMost(if (form.slotWidth < 340.dp) 1.1f else form.words)
    val maths = (if (form.isSmall) 17.dp else 18.dp) * form.words

    /** The middle of small letters stands in the middle of a chip. */
    val base = high / 2 + 5.4.dp * form.words
    val sentence = (if (form.isSmall) 15.dp else if (isTight) 14.dp else 16.dp) * form.words

    /** The base line of a sentence in one line, under the middle of the row. */
    val sentenceBase = 5.6.dp * form.words
    val sentenceStart = if (isTight) 10.dp else 20.dp

    /** From a sentence to the next chip. */
    val sentenceEnd = 16.dp - gap
    val equation = (if (form.isSmall) 20.dp else 24.dp) * form.formulas
    val equationStart = if (isTight) 14.dp else 20.dp
    val choice = (if (form.isRoomy) 17.dp else 14.dp) * form.words
    val choiceWidth = if (form.isRoomy) least else maxOf(44.dp, high)
    val choiceInside = if (form.isRoomy) 8.dp else 6.dp

    /** At the side of a window all six just fit. */
    val choiceGap = if (form.isRoomy) 8.dp else if (form.shape == KeyboardShape.SIDE) 4.dp else gap
}

/**
 * The row between the lines and the keys. It always has the same height, so nothing moves when its
 * content changes. At the left stands one thing at a time ([slotOf]), at the right what is about the whole
 * graph; that never changes its place.
 *
 * It lies at its place in a parent that begins at the left edge of the window and at the upper edge of
 * the keyboard.
 *
 * @param pen where the pen is, asked at every touch: a hand that writes above does nothing here
 * @param rejectsPalms the setting of the app, asked at every touch
 * @param isRested nothing has changed for [RESTS_MS]
 * @param onDone where there are no keys this row has "Fertig" too
 * @param onPressed something here was pressed; it may be gone after that
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FormulaSlot(
    session: GraphSession,
    form: KeyboardForm,
    lines: Int,
    isRested: () -> Boolean,
    haptics: ChromeHaptics,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    pen: () -> PenNear = { PenNear.AWAY },
    rejectsPalms: () -> Boolean = { true },
    onPressed: () -> Unit = {},
) {
    val colors = keyColors()
    val sizes = remember(form) { SlotSizes(form) }
    val type = rememberFormulaType(FormulaType.SMALL)
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val content by remember(session, form) {
        held(session, SlotContent.Nothing as SlotContent) { slotOf(session, form.isRoomy, isRested(), form.showsNext(session.rows.size)).still() }
    }
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

    val pressedNow by rememberUpdatedState(onPressed)
    // one and the same as long as the graph is open: so a chip that stays is not composed when another one comes
    val press: (() -> Unit) -> Unit = remember(session, haptics) {
        { what ->
            if (!session.isHeld) {
                haptics.tick()
                what()
                pressedNow()
            }
        }
    }
    // in the row of a real keyboard the lines go on at the left of it
    val isBesideLines = form.shape == KeyboardShape.BESIDE && !form.hasKeys
    val about: @Composable () -> Unit = { AboutTheGraph(session, form, sizes, colors, measurer, press, onCancel, onDone) }
    Column(modifier.absoluteOffset(form.slotLeft, form.slotMiddle(lines) - Target / 2).width(form.slotWidth).semantics { isTraversalGroup = true }.onlyMeant(pen, rejectsPalms)) {
        Row(Modifier.height(Target), verticalAlignment = Alignment.CenterVertically) {
            InTurn(content, Modifier.weight(1f).fillMaxHeight(), contentKey = { it::class }) { shown ->
                if (shown is SlotContent.Sentence) {
                    Sentence(shown, sizes, colors, measurer, atEnd = isBesideLines)
                    return@InTurn
                }
                val gap = if (shown is SlotContent.Colors) 0.dp else if (shown is SlotContent.Units) sizes.choiceGap else sizes.gap
                Left(atEnd = isBesideLines, gap = gap) {
                    when (shown) {
                        SlotContent.Nothing, is SlotContent.Sentence -> Unit
                        is SlotContent.Chips -> {
                            if (shown.next != null) {
                                val spoken = stringResource(R.string.graph_spoken_add, shown.next.toString())
                                Chip(sizes, colors, maths(type, sizes, Lead.Function(shown.next, equals = false), plus = true), spoken, onClick = { press { session.addFunction() } })
                            }
                            val name = shown.function.letter
                            if (shown.derivative) {
                                val spoken = stringResource(R.string.graph_spoken_add_derivative, name.toString())
                                Chip(sizes, colors, maths(type, sizes, Lead.Derivative(name, equals = false)), spoken, onClick = { press { session.addDerivative(shown.function) } })
                            }
                            val spoken = stringResource(R.string.graph_spoken_add_tangent, name.toString())
                            Chip(sizes, colors, word(measurer, sizes, stringResource(R.string.graph_tangent)), spoken, onClick = { press { session.addTangent(shown.function) } })
                        }
                        is SlotContent.Equation -> Equation(session, sizes, colors)
                        is SlotContent.Colors -> Choices(session, shown.line) { press { session.setColor(shown.line, it) } }
                        is SlotContent.Units -> UnitChips(session, shown.line, shown.choices, sizes, colors, measurer) { press { session.chooseUnit(shown.line.isX, it) } }
                    }
                }
            }
            Fit(session, form.isRoomy, sizes, colors, measurer, press)
            if (!form.hasTwoSlots) about()
        }
        if (form.hasTwoSlots) Row(Modifier.padding(top = form.slotPitch - Target).fillMaxWidth().height(Target), Arrangement.End, Alignment.CenterVertically) { about() }
    }
    if (form.isRoomy) {
        val open by remember(session) { derivedStateOf { (session.current as? GraphLine.Axis)?.takeIf { session.typesUnits } } }
        val row = remember(form) { form.grid(2, pale = true, isAlone = false).middle(2) }
        AnimatedVisibility(
            open != null,
            Modifier.absoluteOffset(form.linesLeft, form.padding + row - Target / 2).onlyMeant(pen, rejectsPalms),
            enter = fadeIn(effects), exit = fadeOut(effects),
        ) {
            val line = rememberLast(open)
            Row(Modifier.height(Target), Arrangement.spacedBy(sizes.choiceGap), Alignment.CenterVertically) {
                if (line != null) UnitChips(session, line, line.choices, sizes, colors, measurer) { press { session.chooseUnit(line.isX, it) } }
            }
        }
    }
}

/** "Einheiten", "Abbrechen" and, where there are no keys, "Fertig": they stay where they are. */
@Composable
private fun AboutTheGraph(
    session: GraphSession, form: KeyboardForm, sizes: SlotSizes, colors: KeyColors, measurer: TextMeasurer, press: (() -> Unit) -> Unit, onCancel: () -> Unit, onDone: () -> Unit,
) {
    val units = stringResource(R.string.graph_units)
    // axes that are ink already have the units they have
    if (!session.adding || session.asksForX || session.asksForY) {
        Chip(sizes, colors, word(measurer, sizes, units), units, Modifier.padding(start = sizes.gap), isLit = { session.typesUnits }, onClick = { press { session.openUnits() } })
    }
    val cancel = stringResource(R.string.action_cancel)
    if (!form.isSmall || !form.hasKeys) Chip(sizes, colors, word(measurer, sizes, cancel), cancel, Modifier.padding(start = sizes.gap), isBare = true, onClick = { press(onCancel) })
    if (!form.hasKeys) {
        val done = stringResource(R.string.action_done)
        DoneChip(session, sizes, colors, word(measurer, sizes, done, KeyFont600), done, Modifier.padding(start = sizes.gap), onDone)
    }
}

/**
 * "Einpassen" comes and goes while he types. It is composed once: while it is not asked for it has no
 * place, so neither a finger nor a screen reader finds it, and nothing is composed when it comes.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Fit(session: GraphSession, isRoomy: Boolean, sizes: SlotSizes, colors: KeyColors, measurer: TextMeasurer, press: (() -> Unit) -> Unit) {
    val fit = remember(session, isRoomy) { held(session, FitChip.GONE) { fitChipOf(session, isRoomy) } }
    val seen = remember(fit) { Animatable(Snapshot.withoutReadObservation { if (fit.value == FitChip.GONE) 0f else 1f }) }
    val isThere = remember(fit) { derivedStateOf { fit.value != FitChip.GONE } }
    val hasPlace = remember(isThere, seen) { derivedStateOf { isThere.value || seen.value > 0f } }
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(fit, seen) {
        snapshotFlow { isThere.value }.collectLatest { seen.animateTo(if (it) 1f else 0f, effects) }
    }
    val fits = stringResource(R.string.graph_fit)
    Layout({
        Chip(
            sizes, colors, word(measurer, sizes, fits), fits,
            Modifier.graphicsLayer {
                alpha = seen.value.coerceIn(0f, 1f)
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
            isOn = { fit.value != FitChip.OFF },
            // on its way out it is no longer meant
            onClick = { if (fit.value == FitChip.ON) press { session.fitAll() } },
        )
    }) { (measurable), constraints ->
        val gap = sizes.gap.roundToPx()
        val chip = measurable.measure(constraints.offset(-gap))
        // it gives its room away at once: what comes beside it is not set a second time when it has faded
        if (isThere.value) layout(gap + chip.width, chip.height) { chip.place(gap, 0) } else layout(0, chip.height) { if (hasPlace.value) chip.place(-chip.width, 0) }
    }
}

/**
 * Shows one thing after another as [de.finnbusse.betternotes.core.ui.StepContent] does, with the same
 * fades: the old is gone before the new comes in. But here a key brings the next thing, so only that is
 * composed, once, in the frame of the key. What it takes the place of stays composed without a place until
 * the turn after.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <S : Any> InTurn(state: S, modifier: Modifier, contentKey: (S) -> Any, content: @Composable (S) -> Unit) {
    val turns = remember { Turns<S>() }
    turns.show(state, contentKey)
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    LaunchedEffect(turns.count) {
        if (turns.count == 0) return@LaunchedEffect
        turns.part.snapTo(0f)
        turns.begun = turns.count
        turns.part.animateTo(1f, effects)
    }
    val now = turns.now
    val isSeen = remember(turns.count) { derivedStateOf { turns.seen(1 - now) > 0f } }
    Layout({
        for (at in 0..1) {
            val thing = turns.things[at] ?: continue
            key(at, contentKey(thing)) {
                Box(Modifier.layoutId(at).untouched(at != now).graphicsLayer { alpha = turns.seen(at) }) { content(thing) }
            }
        }
    }, modifier) { measurables, constraints ->
        val places = measurables.map { it.layoutId to it.measure(constraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            for ((at, place) in places) if (at == now) place.place(0, 0, zIndex = 1f) else if (isSeen.value) place.place(0, 0)
        }
    }
}

/** The two places of [InTurn]: at [now] is what is there, at the other one what was there before it. */
@Stable
private class Turns<S : Any> {
    val things = mutableListOf<S?>(null, null)
    var now = 0

    /** How much of each was to be seen when the present turn began. */
    private val before = floatArrayOf(1f, 0f)

    /** Counts the turns. [begun] follows when the movement of one begins: until then all stays as it was. */
    var count = 0
    var begun by mutableIntStateOf(0)
    val part = Animatable(1f)

    fun show(state: S, key: (S) -> Any) {
        val shown = things[now]
        if (shown == null || key(shown) == key(state)) {
            things[now] = state
            return
        }
        Snapshot.withoutReadObservation { for (at in 0..1) before[at] = seen(at) }
        now = 1 - now
        // what comes back before it was gone goes on from where it is
        if (things[now]?.let(key) != key(state)) before[now] = 0f
        things[now] = state
        count++
    }

    fun seen(at: Int): Float {
        val part = if (begun == count) part.value.coerceIn(0f, 1f) else 0f
        return if (at == now) maxOf(before[at], ((part - .25f) / .75f).coerceIn(0f, 1f)) else before[at] * (1f - part / .35f).coerceIn(0f, 1f)
    }
}

/** While a finger holds something the row stays as it is: nothing may move under a pull. */
private fun <T> held(session: GraphSession, first: T, now: () -> T) = arrayOf<Any?>(first).let { last ->
    derivedStateOf {
        @Suppress("UNCHECKED_CAST")
        if (session.isHeld) last[0] as T else now().also { last[0] = it }
    }
}

/** The equation reads its numbers while it is drawn, so a finger that pulls the place composes nothing. */
private fun SlotContent.still(): SlotContent = if (this is SlotContent.Equation) StillEquation else this
private val StillEquation = SlotContent.Equation(0.0, 0.0)

@Composable
private fun <T : Any> rememberLast(value: T?): T? {
    val holder = remember { arrayOfNulls<Any>(1) }
    if (value != null) holder[0] = value
    @Suppress("UNCHECKED_CAST")
    return holder[0] as T?
}

/** What does not fit rolls sideways and fades where it goes on. */
@Composable
private fun Left(atEnd: Boolean, gap: Dp, content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    Row(
        Modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = if (scroll.maxValue in 1 until Int.MAX_VALUE) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
            .drawWithContent {
                drawContent()
                val fade = EndFade.toPx()
                if (scroll.maxValue == Int.MAX_VALUE) return@drawWithContent
                if (scroll.value > 0) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, fade), size = Size(fade, size.height), blendMode = BlendMode.DstIn)
                if (scroll.value < scroll.maxValue) {
                    drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - fade, size.width), Offset(size.width - fade, 0f), Size(fade, size.height), blendMode = BlendMode.DstIn)
                }
            }
            .horizontalScroll(scroll),
        Arrangement.spacedBy(gap, if (atEnd) Alignment.End else Alignment.Start),
        Alignment.CenterVertically,
    ) { content() }
}

/** What stands on a chip: how wide it is, and how it is drawn from its left end and its base line. */
private class ChipFace(val width: Float, val draw: DrawScope.(x: Float, base: Float, color: Color) -> Unit)

@Composable
private fun word(measurer: TextMeasurer, sizes: SlotSizes, text: String, font: FontFamily = KeyFont500, size: Dp = sizes.word): ChipFace {
    val density = LocalDensity.current
    return remember(measurer, density, text, font, size) {
        val style = with(density) { TextStyle(fontFamily = font, fontSize = size.toSp(), letterSpacing = if (font === KeyFont500) .1.dp.toSp() else 0.dp.toSp(), textMotion = TextMotion.Animated) }
        val layout = measurer.measure(text, style, softWrap = false, maxLines = 1)
        ChipFace(layout.wide()) { x, base, color -> drawText(layout, color, Offset(x, wholeLine(base) - layout.firstBaseline)) }
    }
}

private fun TextLayoutResult.wide() = getHorizontalPosition(layoutInput.text.length, usePrimaryDirection = true)

@Composable
private fun maths(type: FormulaType, sizes: SlotSizes, lead: Lead, plus: Boolean = false): ChipFace = remember(type, sizes, lead, plus) {
    with(type.density) {
        val name = SetFormula(type, sizes.maths.toPx(), lead, null, ',', cursor = false)
        // room for the hook of an f, so that the ink stands in the middle and not the box
        val hook = when ((lead as? Lead.Function)?.letter ?: (lead as Lead.Derivative).letter) {
            'f' -> 2.9.dp
            'g' -> 1.dp
            else -> 0.dp
        }.toPx()
        val sign = if (plus) 18.dp.toPx() else 0f
        ChipFace(sign + hook + name.width) { x, base, color ->
            if (plus) {
                val half = 5.5.dp.toPx()
                val at = Offset(x + half, size.height / 2)
                drawLine(color, at - Offset(half, 0f), at + Offset(half, 0f), 1.32.dp.toPx(), StrokeCap.Round)
                drawLine(color, at - Offset(0f, half), at + Offset(0f, half), 1.32.dp.toPx(), StrokeCap.Round)
            }
            name.draw(this, x + sign + hook, base, color)
        }
    }
}

/**
 * A button on the ground of the keyboard. It acts at the release, sliding off cancels.
 *
 * @param isOn false for one that would change nothing now; read while drawing
 * @param isBare without a ground, for what ends everything
 * @param isLit it is open; read while drawing
 */
@Composable
private fun Chip(
    sizes: SlotSizes,
    colors: KeyColors,
    face: ChipFace,
    spoken: String,
    modifier: Modifier = Modifier,
    isOn: () -> Boolean = { true },
    isBare: Boolean = false,
    isLit: () -> Boolean = { false },
    least: Dp = sizes.least,
    inside: Dp = sizes.inside,
    high: Dp = sizes.high,
    onClick: () -> Unit,
) = Press(modifier, face, spoken, isOn, least, inside, onClick, isSelected = isLit) { pressed ->
    val ground = if (isBare) colors.ground else colors.key
    val how = maxOf(pressed, if (isLit()) 1f else 0f)
    if (!isBare || how > 0f) chipGround(colors.pressed(ground, how = how), high, if (isOn()) 1f else DisabledAlpha)
    face.draw(this, (size.width - face.width) / 2, size.height / 2 + (sizes.base - sizes.high / 2).toPx(), colors.ink.copy(alpha = if (isOn()) 1f else DisabledAlpha))
}

/** "Fertig" where there are no keys. It waits as the key does, and leads to a mistake. */
@Composable
private fun DoneChip(session: GraphSession, sizes: SlotSizes, colors: KeyColors, face: ChipFace, spoken: String, modifier: Modifier, onDone: () -> Unit) =
    Press(modifier, face, spoken, isOn = { true }, least = sizes.least, inside = 22.dp, onClick = onDone) { pressed ->
        val isReady = session.canInsert
        chipGround(if (isReady) colors.pressed(colors.accent, colors.onAccent, pressed) else colors.doneOff, sizes.high, 1f)
        face.draw(this, (size.width - face.width) / 2, size.height / 2 + (sizes.base - sizes.high / 2).toPx(), if (isReady) colors.onAccent else colors.onDoneOff)
    }

private fun DrawScope.chipGround(color: Color, high: Dp, alpha: Float) {
    val h = high.toPx()
    drawRoundRect(color, Offset(0f, (size.height - h) / 2), Size(size.width, h), CornerRadius(h / 2), alpha = alpha)
}

/** What all chips have in common: 48 dp to touch, the light of a press in the first frame, a frame for the focus of a real keyboard. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Press(
    modifier: Modifier, face: ChipFace, spoken: String, isOn: () -> Boolean, least: Dp, inside: Dp, onClick: () -> Unit, isSelected: () -> Boolean = { false },
    draw: DrawScope.(pressed: Float) -> Unit,
) {
    val on by rememberUpdatedState(isOn)
    val source = remember { MutableInteractionSource() }
    val focused = source.collectIsFocusedAsState()
    val pressed = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val outline = MaterialTheme.colorScheme.outline
    val width = with(LocalDensity.current) { face.width.toDp() } + inside * 2
    Spacer(
        modifier
            .size(maxOf(width, least), Target)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var isDown = false
                    while (true) {
                        // what is consumed before anything here has seen it is a hand
                        val isHand = awaitPointerEvent(PointerEventPass.Initial).changes.all { it.isConsumed }
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.first()
                        // consumed on its way: the row has begun to roll and has taken the finger
                        val isIn = change.position.x in 0f..size.width.toFloat() && change.position.y in 0f..size.height.toFloat()
                        val now = if (!on() || isHand) false else if (event.changes.any { it.changedToDown() || !it.previousPressed && it.pressed }) true else isDown && change.pressed && isIn && !change.isConsumed
                        if (now != isDown) {
                            isDown = now
                            scope.launch(start = CoroutineStart.UNDISPATCHED) { if (now) pressed.snapTo(1f) else pressed.animateTo(0f, effects) }
                        }
                    }
                }
            }
            .clickable(source, indication = null, role = Role.Button) { if (on()) onClick() }
            .semantics {
                contentDescription = spoken
                if (!on()) disabled()
                if (isSelected()) selected = true
            }
            .drawBehind {
                draw(pressed.value)
                if (focused.value) {
                    val line = 2.dp.toPx()
                    drawRoundRect(outline, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(size.height / 2), Stroke(line))
                }
            },
    )
}

/**
 * What is wrong has to be read to its end: where one line has no room for it there are two, and smaller
 * type where these have none.
 */
private class SaidIn(private val said: AnnotatedString, private val measurer: TextMeasurer, private val density: Density, private val size: Dp) {
    private var room = -1
    var layout: TextLayoutResult = set(size, Constraints())
        private set

    private fun set(size: Dp, room: Constraints): TextLayoutResult {
        val style = TextStyle(
            fontFamily = KeyFont400, fontSize = with(density) { size.toSp() }, textMotion = TextMotion.Animated,
            lineHeight = 1.16.em, lineBreak = LineBreak.Heading,
        )
        return measurer.measure(said, style, softWrap = room.hasBoundedWidth, maxLines = 2, constraints = room)
    }

    /** Sets it for [room] px. */
    fun fit(room: Int): TextLayoutResult {
        if (room == this.room) return layout
        this.room = room
        layout = set(size, Constraints())
        if (layout.size.width <= room) return layout
        var now = size
        while (true) {
            layout = set(now, Constraints(maxWidth = room))
            if (!layout.hasVisualOverflow && layout.isWhole() || now < 10.dp) return layout
            now *= .95f
        }
    }

    /** No word is broken in its middle. */
    private fun TextLayoutResult.isWhole() = (0 until lineCount - 1).all { said[getLineEnd(it) - 1].isWhitespace() || said[getLineEnd(it)].isWhitespace() }
}

/** @param atEnd it stands at the right end of its room */
@Composable
private fun Sentence(shown: SlotContent.Sentence, sizes: SlotSizes, colors: KeyColors, measurer: TextMeasurer, atEnd: Boolean) {
    val text = stringResource(shown.text, *shown.words.toTypedArray())
    val density = LocalDensity.current
    val serif = rememberFormulaType().upright
    val set = remember(text, shown.words, density, sizes, serif, colors.ink) {
        val said = buildAnnotatedString {
            append(text)
            // in Flex a minus and a dot are hard to tell apart
            var from = 0
            for (word in shown.words) {
                val at = text.indexOf(word, from).takeIf { it >= 0 } ?: continue
                from = at + word.length
                addStyle(SpanStyle(fontFamily = serif, fontSize = LARGER.em, color = colors.ink, fontFeatureSettings = "lnum"), at, from)
                addStyle(SpanStyle(letterSpacing = CLEAR.em), from - 1, from)
                if (at > 0) addStyle(SpanStyle(letterSpacing = (CLEAR * LARGER).em), at - 1, at)
            }
        }
        SaidIn(said, measurer, density, sizes.sentence)
    }
    Spacer(
        Modifier
            .padding(start = sizes.sentenceStart, end = sizes.sentenceEnd)
            .layout { measurable, constraints ->
                val room = constraints.maxWidth
                val said = set.fit(room)
                val it = measurable.measure(Constraints.fixed(said.size.width.coerceAtMost(room), Target.roundToPx()))
                layout(room, constraints.maxHeight) { it.place(if (atEnd) room - it.width else 0, (constraints.maxHeight - it.height) / 2) }
            }
            .semantics {
                contentDescription = text
                liveRegion = LiveRegionMode.Polite
                getTextLayoutResult { it.add(set.layout) }
            }
            .drawBehind {
                val said = set.layout
                // one line stands on the line of the words beside it, two around it
                val top = if (said.lineCount == 1) size.height / 2 + sizes.sentenceBase.toPx() - said.firstBaseline else (size.height - said.size.height) / 2
                drawText(said, colors.soft, Offset(0f, wholeLine(top + said.firstBaseline) - said.firstBaseline))
            },
    )
}

/** The tangent of the line with the cursor. It goes along while its place is pulled. */
@Composable
private fun Equation(session: GraphSession, sizes: SlotSizes, colors: KeyColors) {
    val type = rememberFormulaType()
    val density = LocalDensity.current
    val equation = remember(session, type, sizes) {
        var last: SetFormula? = null
        derivedStateOf {
            val line = session.current as? GraphLine.Tangent
            if (line != null && !line.slope.isNaN()) {
                val (formula, isExact) = tangentEquation(line.slope, line.intercept)
                last = SetFormula(type, with(density) { sizes.equation.toPx() }, Lead.Tangent(isExact), formula, session.decimal, cursor = false)
            }
            last
        }
    }
    val resources = LocalResources.current
    Spacer(
        Modifier.padding(start = sizes.equationStart).width(EquationRoom).height(Target).semantics {
            val line = session.current as? GraphLine.Tangent
            if (line != null && !line.slope.isNaN()) {
                val (formula, isExact) = tangentEquation(line.slope, line.intercept)
                contentDescription = resources.getString(if (isExact) R.string.graph_spoken_equation else R.string.graph_spoken_equation_about, formula.spoken(resources, session.decimal))
            }
        }.drawBehind {
            val formula = equation.value ?: return@drawBehind
            formula.draw(this, 0f, wholeLine(size.height / 2 + LineGrid.BASE * formula.size), colors.ink)
        },
    )
}

/** The colours a function can have, as ink on the paper. */
@Composable
private fun Choices(session: GraphSession, line: GraphLine, choose: (argb: Int) -> Unit) {
    val outline = MaterialTheme.colorScheme.outline
    val paper = Color(session.paper)
    session.colors.forEachIndexed { i, argb ->
        val name = stringResource(R.string.editor_color_value, colorToHex(session.shown(argb)))
        Spacer(
            Modifier
                .size(Target)
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.RadioButton) { choose(argb) }
                .semantics {
                    contentDescription = name
                    selected = session.shown(line.function.argb) == session.shown(argb)
                }
                .drawBehind {
                    fun square(side: Dp, corner: Dp, color: Color, stroke: Dp?) = side.toPx().let {
                        val at = Offset(center.x - it / 2, center.y - it / 2)
                        if (stroke == null) drawRoundRect(color, at, Size(it, it), CornerRadius(corner.toPx())) else drawRoundRect(color, at, Size(it, it), CornerRadius(corner.toPx()), Stroke(stroke.toPx()))
                    }
                    square(28.dp, 8.4.dp, paper, null)
                    drawCircle(Color(session.shown(argb)), 8.4.dp.toPx())
                    if (session.shown(line.function.argb) == session.shown(argb)) square(37.dp, 12.9.dp, outline, 2.dp)
                },
        )
    }
}

/** What 1 cm of an axis can be without typing. */
@Composable
private fun UnitChips(session: GraphSession, line: GraphLine.Axis, choices: List<TickUnit>, sizes: SlotSizes, colors: KeyColors, measurer: TextMeasurer, choose: (TickUnit) -> Unit) {
    for (unit in choices) {
        val text = unit.written(session.decimal)
        Chip(
            sizes, colors, word(measurer, sizes, text, size = sizes.choice), text,
            isLit = { (if (line.isX) session.unitX else session.unitY) == unit },
            least = sizes.choiceWidth, inside = sizes.choiceInside,
        ) { choose(unit) }
    }
}

/** What can be touched is as high as this, however high it looks. */
private val Target = 48.dp

private val EquationRoom = 320.dp
private val EndFade = 16.dp

/** A sign in a sentence is so much larger than the words, with so much room at its sides, in its own ems. */
private const val LARGER = 1.2f
private const val CLEAR = .06f
