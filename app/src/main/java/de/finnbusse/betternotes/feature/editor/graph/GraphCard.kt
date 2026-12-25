package de.finnbusse.betternotes.feature.editor.graph

import android.view.KeyCharacterMap
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.chrome.Choice
import de.finnbusse.betternotes.feature.editor.chrome.ColorSwatch
import de.finnbusse.betternotes.feature.editor.chrome.ConnectedChoice
import de.finnbusse.betternotes.feature.editor.chrome.colorToHex
import de.finnbusse.betternotes.feature.editor.chrome.rememberChromeHaptics
import de.finnbusse.betternotes.feature.editor.chrome.rememberLastNonNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * What the card shows beside its [session]: the second level with the units, or the colours of a
 * line. The editor makes one with every session and gives it to [GraphCardHost]; it asks it first
 * about keys of a real keyboard ([onKey]) and about Back ([back]). Main thread only.
 */
@Stable
internal class GraphCardState(val session: GraphSession) {
    /** The units stand where the keys are. */
    var units by mutableStateOf(false)
        private set

    /** The line whose colours can be chosen at the moment. */
    var coloring: GraphLine? by mutableStateOf(null)
        private set

    fun type(key: GraphKey): Boolean {
        toKeys()
        return session.type(key)
    }

    /** A tap into [line], next to gap [gap] of its formula. */
    fun tap(line: GraphLine, gap: Int) {
        toKeys()
        session.setCursor(line, gap)
    }

    fun openUnits() {
        coloring = null
        units = true
    }

    fun openColors(line: GraphLine) {
        units = false
        coloring = if (coloring === line) null else line
    }

    fun setColor(argb: Int) {
        coloring?.let { session.setColor(it, argb) }
        coloring = null
    }

    fun toKeys() {
        units = false
        coloring = null
    }

    /**
     * "Einfügen" while it is not possible: the cursor goes where something is missing, or the units
     * that have to be told are there. False when nothing has been typed yet.
     */
    fun lead(): Boolean {
        val line = session.lines.firstOrNull { it.state is LineState.Unfinished || it.state is LineState.Mistake }
        when {
            line != null -> (line.state as? LineState.Mistake)?.let { tap(line, it.gap) } ?: toKeys()
            session.unitX == null || session.unitY == null -> openUnits()
            else -> return false
        }
        return true
    }

    /** One step back inside the card. False when there is none: then Back means "Abbrechen". */
    fun back(): Boolean {
        val open = units || coloring != null
        toKeys()
        return open
    }

    /**
     * A key of a real keyboard; to be asked before all shortcuts of the editor. True when it was
     * meant for the card. Combinations with Ctrl are left to the editor.
     */
    fun onKey(event: KeyEvent, onInsert: () -> Unit, onCancel: () -> Unit): Boolean {
        if (event.type != KeyEventType.KeyDown || event.isMetaPressed) return false
        // the key for the third sign of a key counts as Ctrl and Alt on some keyboards
        if (event.isCtrlPressed && !event.isAltPressed) return false
        when (event.key) {
            Key.Enter, Key.NumPadEnter -> if (session.canInsert) onInsert() else lead()
            Key.Escape -> if (!back()) onCancel()
            Key.Backspace -> type(GraphKey.DELETE)
            Key.DirectionLeft -> move(-1)
            Key.DirectionRight -> move(1)
            Key.MoveHome -> move(-Int.MAX_VALUE)
            Key.MoveEnd -> move(Int.MAX_VALUE)
            Key.DirectionUp -> selectNext(-1)
            Key.DirectionDown -> selectNext(1)
            else -> {
                val code = event.utf16CodePoint
                // an accent that waits for its letter: here ^ is a sign of its own
                val char = (code and KeyCharacterMap.COMBINING_ACCENT_MASK).toChar()
                if (code == 0 || char <= ' ') return false
                toKeys()
                session.type(if (char == CIRCUMFLEX) '^' else char)
            }
        }
        return true
    }

    private fun move(by: Int) {
        val line = session.current
        val formula = line.typed ?: return
        tap(line, (formula.cursor.toLong() + by).coerceIn(0L, formula.signs.size.toLong()).toInt())
    }

    private fun selectNext(by: Int) {
        toKeys()
        session.lines.getOrNull(session.lines.indexOf(session.current) + by)?.let { session.select(it) }
    }

    private companion object {
        /** What a keyboard reports for the dead key ^. */
        const val CIRCUMFLEX = 'ˆ'
    }
}

/** Size and place of the card, from the end and the bottom edge of the area that is free of system bars. */
@Immutable
internal data class GraphCardPlace(val width: Dp, val keyHeight: Dp, val end: Dp, val bottom: Dp, val maxHeight: Dp) {
    val keyWidth: Dp get() = (width - CardPadding * 2) / KEY_COLUMNS

    /** What the lines can take before they have to be scrolled. */
    val maxLines: Dp get() = maxHeight - heightWithout(keyHeight)

    /** How high the card is with [lines] lines. */
    fun heightOf(lines: Int): Dp = heightWithout(keyHeight) + minOf(LineHeight * lines, maxLines)

    companion object {
        /** A window lower than this has no room for a card between its bars: a phone lying down. */
        val LowWindow = 480.dp

        private val Width = 360.dp
        private val KeyHeight = 46.dp
        private val KeyHeightCompact = 48.dp
        private val LeastKeyHeight = 34.dp

        /** To a toolbar beside or below. */
        private val ToToolbar = 12.dp
        private const val ROWS = 4

        private fun heightWithout(keyHeight: Dp) = CardPadding * 2 + SlotHeight + SlotGap + keyHeight * ROWS + ActionsGap + ActionsHeight

        /**
         * @param area the free area: the window without system bars, beside a panel
         * @param compact a narrow window, as the chrome means it: the card takes its width
         * @param low the window is lower than [LowWindow]
         * @param anchor where the toolbar is
         * @param top room the pills at the top take, with the gap below them and with a toolbar there
         * @param dock room a toolbar at the bottom takes, with its gap; 0 without one
         */
        fun of(area: DpSize, compact: Boolean, low: Boolean, anchor: ToolbarAnchor, top: Dp, dock: Dp): GraphCardPlace {
            val edge = ChromeDefaults.CompactMargin
            val margin = ChromeDefaults.Margin
            val place = when {
                low -> GraphCardPlace(minOf(Width, area.width - edge * 2), KeyHeight, edge, edge, area.height - edge * 2)
                compact -> GraphCardPlace(area.width - edge * 2, KeyHeightCompact, edge, edge, area.height - edge - top)
                else -> {
                    // without a toolbar at the bottom the number of the page stands there
                    val bottom = margin + maxOf(dock - ChromeDefaults.Gap, ChromeDefaults.PillHeight) + ToToolbar
                    val end = margin + if (anchor == ToolbarAnchor.END) ChromeDefaults.PillHeight + ToToolbar else 0.dp
                    GraphCardPlace(Width, KeyHeight, end, bottom, area.height - bottom - top)
                }
            }
            val missing = heightWithout(place.keyHeight) + LineHeight - place.maxHeight
            if (missing <= 0.dp) return place
            return place.copy(keyHeight = maxOf(place.keyHeight - missing / ROWS, LeastKeyHeight))
        }
    }
}

/**
 * The place of the card in the editor, to be laid into the box that holds the other chrome. The card
 * is there as long as [card] is not null, and answers Back while it is.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BoxScope.GraphCardHost(card: GraphCardState?, place: GraphCardPlace, onInsert: () -> Unit, onCancel: () -> Unit) {
    BackHandler(card != null) { if (card?.back() == false) onCancel() }
    val shown = rememberLastNonNull(card)
    val motion = MaterialTheme.motionScheme
    val edge = TransformOrigin(0.5f, 1f)
    // the first card of a notebook comes as all others do
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = card != null
    AnimatedVisibility(
        visible,
        Modifier.align(Alignment.BottomEnd).padding(end = place.end, bottom = place.bottom),
        enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), COMING_SCALE, edge),
        exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastEffectsSpec(), COMING_SCALE, edge),
    ) {
        // while it goes a second tap means nothing any more
        if (shown != null) key(shown) { GraphCard(shown, place, { if (card != null) onInsert() }, { if (card != null) onCancel() }) }
    }
}

/**
 * The card in which functions are typed. It stands on its lower edge: with every line it grows
 * upwards, its keys never move. Type larger than keys of this size can hold is not made larger still.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun GraphCard(card: GraphCardState, place: GraphCardPlace, onInsert: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val title = stringResource(R.string.graph_axes_title)
    LaunchedEffect(card) {
        snapshotFlow { card.session.typedSigns }.collectLatest {
            delay(GraphSession.NAME_RESTS_MS)
            card.session.settle()
        }
    }
    BnFloatingSurface(modifier.width(place.width).semantics { paneTitle = title }, ChromeDefaults.PopoverShape) {
        val density = LocalDensity.current
        val largest = if (place.width < RoomForLargeType) 1f else LARGEST_TYPE
        CompositionLocalProvider(LocalDensity provides if (density.fontScale > largest) Density(density.density, largest) else density) {
            Column(Modifier.padding(bottom = CardPadding)) {
                val type = rememberFormulaType()
                Lines(card, place, type)
                StepContent(
                    card.units,
                    Modifier.fillMaxWidth().height(SlotHeight + SlotGap + place.keyHeight * 4),
                    depth = { if (it) 1 else 0 },
                ) { units ->
                    if (units) {
                        Units(card)
                    } else {
                        Column {
                            Slot(card, place, type)
                            Spacer(Modifier.height(SlotGap))
                            GraphKeypad(card, place.keyWidth, place.keyHeight, Modifier.padding(start = CardPadding))
                        }
                    }
                }
                Spacer(Modifier.height(ActionsGap))
                Actions(card, place, onInsert, onCancel)
            }
        }
    }
}

// ------------------------------------------------------------------------------------- the lines

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Lines(card: GraphCardState, place: GraphCardPlace, type: FormulaType) {
    val session = card.session
    val scroll = rememberScrollState()
    val motion = MaterialTheme.motionScheme
    val lines = session.lines
    val at = lines.indexOf(session.current)
    val height = with(LocalDensity.current) { LineHeight.roundToPx() }
    val room = with(LocalDensity.current) { place.maxLines.roundToPx() }
    val follow = motion.defaultSpatialSpec<Float>()
    LaunchedEffect(at, lines.size, room) {
        val from = scroll.value
        val to = if (at * height < from) at * height else if ((at + 1) * height > from + room) (at + 1) * height - room else return@LaunchedEffect
        scroll.animateScrollTo(to, follow)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .animateContentSize(motion.defaultSpatialSpec())
            .heightIn(max = CardPadding + place.maxLines)
            .verticalScroll(scroll)
            .padding(top = CardPadding),
    ) {
        // the lines the card opens with come with it, later ones come softly
        val first = remember { lines.toSet() }
        for (line in lines) key(line) {
            val seen = remember { Animatable(if (line in first) 1f else 0f) }
            LaunchedEffect(Unit) { seen.animateTo(1f, motion.defaultEffectsSpec()) }
            Line(card, line, place, type, Modifier.graphicsLayer { alpha = seen.value })
        }
    }
}

@Composable
private fun Line(card: GraphCardState, line: GraphLine, place: GraphCardPlace, type: FormulaType, modifier: Modifier) {
    val session = card.session
    val current by remember(line) { derivedStateOf { session.current === line } }
    val name = line.function.letter
    val formula = if (line is GraphLine.Derivative) line.formula else line.typed
    val lead = remember(line, formula == null) {
        when (line) {
            is GraphLine.Function -> Lead.Function(name)
            is GraphLine.Derivative -> Lead.Derivative(name, equals = formula != null)
            else -> Lead.Place
        }
    }
    val resources = LocalContext.current.resources
    val spoken = remember(line, formula, resources) { line.spoken(resources, session.decimal) }
    Box(modifier.fillMaxWidth().height(LineHeight)) {
        FormulaLine(
            type = type,
            lead = lead,
            formula = formula,
            decimal = session.decimal,
            width = place.width - FormulaStart - FormulaEnd,
            modifier = Modifier.padding(start = FormulaStart - FormulaBleed).fillMaxHeight().semantics {
                contentDescription = spoken
                selected = current
                onClick {
                    card.toKeys()
                    session.select(line)
                    true
                }
            },
            cursor = current && line !is GraphLine.Derivative && !card.units,
            marked = (line.state as? LineState.Mistake)?.signs,
            ground = BnTheme.floating,
            onTap = { gap -> card.tap(line, gap) },
        )
        Dot(
            color = Color(session.shown(line.function.argb)),
            dashed = line !is GraphLine.Function,
            label = stringResource(R.string.graph_color_of, name.toString()),
            onClick = { card.openColors(line) },
        )
    }
}

/**
 * The colour of a line: a dot for a function, a dashed ring for what belongs to one. A colour that is
 * hard to see on the card, white ink of a black page for example, is held by a darker edge; a ring
 * that has no edge is drawn in the colour of the text.
 */
@Composable
private fun Dot(color: Color, dashed: Boolean, label: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (ring, edge) = dotColors(color, BnTheme.floating, scheme)
    Box(
        Modifier
            .padding(start = DotTargetStart)
            .size(DotTarget, LineHeight)
            .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 20.dp), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .drawWithCache {
                val line = 1.dp.toPx()
                val radius = DotSize.toPx() / 2
                val dash = Stroke(1.8.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.4.dp.toPx(), 3.1.dp.toPx())))
                onDrawBehind {
                    if (dashed) {
                        drawCircle(ring, 6.2.dp.toPx(), style = dash)
                    } else {
                        drawCircle(color, radius)
                        drawCircle(edge, radius - line / 2, style = Stroke(line))
                    }
                }
            },
    )
}

/** What the ring of a line in [color] is drawn in, and the edge of its dot, on a card of colour [ground]. */
internal fun dotColors(color: Color, ground: Color, scheme: ColorScheme): Pair<Color, Color> =
    if (contrast(color, ground) >= SEEN_CONTRAST) color to scheme.outlineVariant else scheme.onSurfaceVariant to scheme.outline

// -------------------------------------------------------------------------------------- the slot

/** What stands between the lines and the keys: never more than one of these. */
@Immutable
private sealed interface Slot {
    data object Nothing : Slot

    /** What can be added: the function [next], and what belongs to [function]. */
    data class Chips(val function: GraphLine.Function, val next: Char?, val derivative: Boolean) : Slot

    /** [of] is the beginning of the line it is about, when that is not the one that is typed in. */
    data class Sentence(@StringRes val text: Int, val words: List<String> = emptyList(), val action: Action? = null, val of: String? = null) : Slot
    data class Equation(val slope: Double, val intercept: Double) : Slot
    data class Colors(val line: GraphLine) : Slot

    enum class Action(@StringRes val label: Int) { FIT(R.string.graph_fit), UNITS(R.string.graph_units_set) }
}

private fun slot(card: GraphCardState): Slot {
    val session = card.session
    card.coloring?.let { return Slot.Colors(it) }
    val line = session.current
    val state = if (line is GraphLine.Derivative) line.function.state else line.state
    if (state is LineState.Mistake) return Slot.Sentence(state.sentence, state.words)
    if (session.unitX == null || session.unitY == null) return Slot.Sentence(R.string.graph_units_unreadable, action = Slot.Action.UNITS)
    for (other in session.lines) (other.state as? LineState.Mistake)?.let { return Slot.Sentence(it.sentence, it.words, of = other.beginning) }
    if (state == LineState.NoTangent) return Slot.Sentence(R.string.graph_no_tangent)
    if (line is GraphLine.Tangent) return if (line.isDrawn) Slot.Equation(line.slope, line.intercept) else Slot.Nothing
    return when (state) {
        LineState.Empty -> if (session.axesOnly && !session.adding) Slot.Sentence(R.string.graph_axes_only) else Slot.Nothing
        LineState.OutOfRange -> Slot.Sentence(R.string.graph_outside, action = if (session.canFit) Slot.Action.FIT else null)
        LineState.NoValues -> Slot.Sentence(R.string.graph_no_values)
        else -> line.function.let { if (it.term == null) Slot.Nothing else Slot.Chips(it, session.nextLetter, !session.hasDerivative(it)) }
    }
}

/** What a line that is typed begins with. */
private val GraphLine.beginning: String get() = if (this is GraphLine.Tangent) "x₀" else "${function.letter}(x)"

@Composable
private fun Slot(card: GraphCardState, place: GraphCardPlace, type: FormulaType) {
    val shown by remember(card) { derivedStateOf { slot(card) } }
    StepContent(
        shown,
        Modifier.fillMaxWidth().height(SlotHeight),
        contentKey = {
            when (it) {
                // what changes in them changes where it stands; what goes stays as it was
                is Slot.Chips -> Slot.Chips::class
                is Slot.Equation -> Slot.Equation::class
                else -> it
            }
        },
    ) { slot ->
        when (slot) {
            Slot.Nothing -> Unit
            is Slot.Chips -> Chips(card.session, slot)
            is Slot.Sentence -> Sentence(card, slot, isTight(place))
            is Slot.Equation -> Equation(slot, card.session.decimal, place, type)
            is Slot.Colors -> Colors(card, slot.line)
        }
    }
}

@Composable
private fun Chips(session: GraphSession, slot: Slot.Chips) {
    val function = slot.function
    val name = function.letter.toString()
    Row(Modifier.padding(start = ContentStart, top = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        slot.next?.let { next ->
            Chip("$next(x)", stringResource(R.string.graph_spoken_add, next.toString()), plus = true) { session.addFunction() }
        }
        if (slot.derivative) {
            Chip("$name'(x)", stringResource(R.string.graph_spoken_add_derivative, name)) { session.addDerivative(function) }
        }
        Chip(stringResource(R.string.graph_tangent), stringResource(R.string.graph_spoken_add_tangent, name)) { session.addTangent(function) }
    }
}

/** Where there is little room the sentence begins further to the left, and is set smaller before anything of it is cut off. */
@Composable
private fun Sentence(card: GraphCardState, slot: Slot.Sentence, tight: Boolean) {
    val haptics = rememberChromeHaptics()
    val style = MaterialTheme.typography.bodyMedium
    Row(Modifier.fillMaxWidth().height(SlotHeight).padding(start = if (tight) ContentStart else FormulaStart, end = ContentStart)) {
        @Suppress("SpreadOperator")
        Text(
            stringResource(slot.text, *slot.words.toTypedArray()).let { if (slot.of == null) it else "${slot.of}: $it" },
            // what is wrong is said once, when the reader has finished; that all is well is not said
            Modifier.weight(1f).alignByBaseline().padding(top = 9.dp)
                .semantics { if (slot.text != R.string.graph_axes_only) liveRegion = LiveRegionMode.Polite },
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = if (tight) TextAutoSize.StepBased(LeastSentence, style.fontSize, 0.5.sp) else null,
        )
        slot.action?.let { action ->
            // no higher than the line of the sentence, which stays where it is
            QuietButton(stringResource(action.label), Modifier.alignByBaseline(), inside = 10.dp, height = ChipHeight) {
                haptics.tick()
                when (action) {
                    Slot.Action.FIT -> card.session.fit()
                    Slot.Action.UNITS -> card.openUnits()
                }
            }
        }
    }
}

@Composable
private fun Equation(slot: Slot.Equation, decimal: Char, place: GraphCardPlace, type: FormulaType) {
    val (formula, exact) = remember(slot) { tangentEquation(slot.slope, slot.intercept) }
    val resources = LocalContext.current.resources
    val spoken = remember(formula, resources) { resources.getString(R.string.graph_spoken_function, "t", formula.spoken(resources, decimal)) }
    FormulaLine(
        type = type,
        lead = Lead.Tangent(exact),
        formula = formula,
        decimal = decimal,
        width = place.width - FormulaStart - FormulaEnd,
        modifier = Modifier.padding(start = FormulaStart - FormulaBleed).height(EquationHeight).semantics { contentDescription = spoken },
        size = 18,
        least = 15,
        ground = BnTheme.floating,
    )
}

@Composable
private fun Colors(card: GraphCardState, line: GraphLine) {
    val session = card.session
    val haptics = rememberChromeHaptics()
    Row(Modifier.padding(start = ContentStart)) {
        for (color in session.colors) {
            ColorSwatch(
                color = session.shown(color),
                selected = session.shown(color) == session.shown(line.function.argb),
                onClick = {
                    haptics.tick()
                    card.setColor(color)
                },
                label = stringResource(R.string.editor_color_value, colorToHex(session.shown(color))),
                dotSize = 27.dp,
                width = 44.dp,
                height = SlotHeight,
            )
        }
    }
}

// ------------------------------------------------------------------------------------- the units

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Units(card: GraphCardState) {
    val session = card.session
    val haptics = rememberChromeHaptics()
    Column {
        Box(Modifier.fillMaxWidth().height(SlotHeight)) {
            BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), card::toKeys, Modifier.padding(start = DotTargetStart))
            Text(
                stringResource(R.string.graph_units),
                Modifier.align(Alignment.CenterStart).padding(start = 52.dp),
                style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 1,
            )
            if (!session.adding) {
                QuietButton(
                    stringResource(R.string.graph_fit),
                    Modifier.align(Alignment.CenterEnd).padding(end = ContentStart),
                    inside = 10.dp,
                    enabled = session.canFit,
                ) {
                    haptics.tick()
                    session.fit()
                }
            }
        }
        Spacer(Modifier.height(SlotGap + 4.dp))
        val label = @Composable { unit: TickUnit -> unit.written(session.decimal) }
        if (!session.adding || session.asksForX) {
            UnitChoice(R.string.graph_units_x, UnitsX, session.unitX, label) { session.setUnits(it, session.unitY) }
            Spacer(Modifier.weight(6f))
        }
        if (!session.adding || session.asksForY) {
            // the row stays as it is while a unit is chosen in it, and moves on when it does not hold the unit
            var from by remember { mutableStateOf(0) }
            val unit = session.unitY
            val units = remember(from, unit) {
                val row = (0 until CHOICES).map { TickUnit(GraphSession.unitOf(from + it)) }
                if (unit == null || unit in row) row else around(unit).also { from = it.first }.second
            }
            UnitChoice(R.string.graph_units_y, units, unit, label) { session.setUnits(session.unitX, it) }
            Spacer(Modifier.weight(5f))
        }
    }
}

/** Six neighbours of the row of units with [unit] among them, and where they begin. */
private fun around(unit: TickUnit): Pair<Int, List<TickUnit>> {
    val at = (0..GraphSession.LAST_UNIT).firstOrNull { GraphSession.unitOf(it) >= unit.value } ?: GraphSession.LAST_UNIT
    val from = (at - 2).coerceIn(0, GraphSession.LAST_UNIT + 1 - CHOICES)
    return from to (0 until CHOICES).map { TickUnit(GraphSession.unitOf(from + it)) }
}

@Composable
private fun UnitChoice(@StringRes title: Int, units: List<TickUnit>, chosen: TickUnit?, label: @Composable (TickUnit) -> String, onChoose: (TickUnit) -> Unit) {
    Text(
        stringResource(title),
        Modifier.padding(start = ContentStart),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
    Spacer(Modifier.height(8.dp))
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        ConnectedChoice<TickUnit?>(units.map { Choice(it, label(it)) }, chosen, { if (it != null) onChoose(it) }, Modifier.padding(horizontal = ContentStart).fillMaxWidth())
    }
}

// ----------------------------------------------------------------------------------- the actions

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Actions(card: GraphCardState, place: GraphCardPlace, onInsert: () -> Unit, onCancel: () -> Unit) {
    val session = card.session
    val haptics = rememberChromeHaptics()
    val motion = MaterialTheme.motionScheme
    val tight = isTight(place)
    val (offGround, offInk) = if (BnTheme.isDark) OffOnDark else OffOnLight
    Box(Modifier.fillMaxWidth().height(ActionsHeight)) {
        AnimatedVisibility(
            !card.units,
            Modifier.align(Alignment.CenterStart).padding(start = ContentStart),
            enter = fadeIn(motion.defaultEffectsSpec()),
            exit = fadeOut(motion.fastEffectsSpec()),
        ) {
            val on = !session.adding || session.asksForX || session.asksForY
            Chip(stringResource(R.string.graph_units), inside = if (tight) 9.dp else 14.dp, enabled = on) { card.openUnits() }
        }
        Row(Modifier.align(Alignment.CenterEnd).padding(end = ContentStart), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            QuietButton(stringResource(R.string.action_cancel), inside = if (tight) 5.dp else 14.dp, onClick = onCancel)
            val on by remember(session) { derivedStateOf { session.canInsert } }
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                Button(
                    onClick = {
                        if (on) {
                            haptics.confirm()
                            onInsert()
                        } else if (card.lead()) {
                            haptics.tick()
                        }
                    },
                    shapes = ButtonDefaults.shapes(),
                    // grey it still leads to what is missing
                    modifier = Modifier.height(ButtonHeight).semantics { if (!on) disabled() },
                    colors = if (on) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(offGround, offInk),
                    contentPadding = PaddingValues(horizontal = if (tight) 13.dp else 20.dp),
                ) { Text(stringResource(R.string.graph_insert), maxLines = 1, softWrap = false) }
            }
        }
    }
}

/** A narrow card and large type need the room around the words for the letters. */
@Composable
private fun isTight(place: GraphCardPlace): Boolean = place.width < RoomForLargeType || LocalDensity.current.fontScale > LARGE_TYPE

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun QuietButton(label: String, modifier: Modifier = Modifier, inside: Dp, height: Dp = ButtonHeight, enabled: Boolean = true, onClick: () -> Unit) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        TextButton(
            onClick = onClick,
            shapes = ButtonDefaults.shapes(),
            modifier = modifier.height(height),
            enabled = enabled,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            contentPadding = PaddingValues(horizontal = inside),
        ) { Text(label, maxLines = 1, softWrap = false) }
    }
}

/** A quiet pill that adds or opens something. Fingers may miss it by a few dp. */
@Composable
private fun Chip(label: String, spoken: String = label, plus: Boolean = false, inside: Dp = 13.dp, enabled: Boolean = true, onClick: () -> Unit) {
    val haptics = rememberChromeHaptics()
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .alpha(if (enabled) 1f else OFF)
            .height(ChipHeight)
            .clip(CircleShape)
            .background(ChromeDefaults.wellColor)
            .clickable(enabled = enabled, role = Role.Button) {
                haptics.tick()
                onClick()
            }
            .semantics { contentDescription = spoken }
            .padding(horizontal = inside),
        Arrangement.spacedBy(6.dp),
        Alignment.CenterVertically,
    ) {
        if (plus) {
            Box(
                Modifier.padding(start = 0.dp).size(13.dp, 16.dp).drawWithCache {
                    val thick = 1.3.dp.toPx()
                    val arm = 5.dp.toPx()
                    // it stands 3 dp further out than text would
                    val middle = Offset(5.dp.toPx(), size.height / 2)
                    onDrawBehind {
                        drawLine(ink, middle - Offset(arm, 0f), middle + Offset(arm, 0f), thick, StrokeCap.Round)
                        drawLine(ink, middle - Offset(0f, arm), middle + Offset(0f, arm), thick, StrokeCap.Round)
                    }
                },
            )
        }
        Text(label, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, softWrap = false)
    }
}

// From the edges of the card.
private val CardPadding = 12.dp
private val ContentStart = 16.dp
private val FormulaStart = 45.dp
private val FormulaEnd = 15.dp
private val DotTargetStart = 4.dp

private val LineHeight = 48.dp
private val DotTarget = 44.dp
private val DotSize = 14.dp
private val SlotHeight = 44.dp
private val SlotGap = 4.dp
private val ActionsGap = 10.dp
private val ActionsHeight = 44.dp
private val ButtonHeight = 40.dp
private val ChipHeight = 36.dp

/** So high that the signs stand on the line of a sentence in the slot. */
private val EquationHeight = 41.dp
private const val KEY_COLUMNS = 7

/** From this scale on type counts as large, and beyond the largest it does not grow; not at all in a narrow card. */
private const val LARGE_TYPE = 1.15f
private const val LARGEST_TYPE = 1.3f
private val RoomForLargeType = 340.dp
private const val OFF = 0.38f
private val LeastSentence = 12.sp

/** Colours of a line that stand out less than this from the card need help. */
private const val SEEN_CONTRAST = 2f

/** "Einfügen" while it is not possible: ground and word, on a light card and on a dark one. */
internal val OffOnLight = Color(0xFFE8E7E4) to Color(0xFFA8A6A2)
internal val OffOnDark = Color(0xFF444240) to Color(0xFF8B8883)

private const val CHOICES = 6
private val UnitsX = listOf(TickUnit(0.5), TickUnit.ONE, TickUnit(2.0), TickUnit(5.0), TickUnit(10.0), TickUnit.PI_UNIT)
