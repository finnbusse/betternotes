package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.feature.editor.chrome.ChromeHaptics
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Where a line stands: its middle from the top of the first one, the type it has room for, and where its formula and its sign are. */
@Immutable
internal data class LinePlace(val middle: Dp, val field: Dp, val type: Dp, val least: Dp, val formula: Dp, val sign: Dp, val column: Float) {
    /** The middle in px, so that the edges of the field lie on whole ones. */
    fun middle(density: Density): Float = with(density) { field.roundToPx() / 2f + (middle - field / 2).roundToPx() }
}

/**
 * All lines of the keyboard as they stand now.
 *
 * @property pale where the next function will stand; null where there is no room for it or no letter left
 * @property height so much of them is in view; with [rolls] they go up and down in it by [pitch]
 */
@Immutable
internal data class LinesPlace(val rows: List<LinePlace>, val pale: LinePlace?, val height: Dp, val pitch: Dp, val rolls: Dp)

/**
 * Where [rows] stand in the form.
 *
 * @param next the next function stands below them
 * @param value where the units stand behind their words
 */
internal fun KeyboardForm.placeOf(rows: List<GraphLine>, next: Boolean, value: Dp = this.value): LinesPlace {
    val isAlone = rows.size == 1 && rows[0] is GraphLine.Function
    val grid = grid(rows.size, next, isAlone)
    val first = grid.first
    // below each other the "=" stand in one column
    val named = rows.filter { it !is GraphLine.Axis }
    val column = when {
        named.size < 2 -> 0f
        named.any { it is GraphLine.Derivative } -> SetFormula.COLUMN_WITH_DERIVATIVE
        else -> SetFormula.COLUMN
    }
    fun place(at: Int, line: GraphLine?) = LinePlace(
        middle = grid.middle(at),
        field = if (at == 0 && first != null) first.field else grid.field,
        type = if (at == 0 && first != null) first.type else grid.type,
        least = if (at == 0 && first != null) first.least else grid.least,
        formula = if (line is GraphLine.Axis) value else formula(isAlone),
        sign = if (isAlone && isRoomy && at == 0) LargeSign else SmallSign,
        column = if (line == null || line is GraphLine.Axis) 0f else column,
    )
    val items = rows.size + if (next && isRoomy) 1 else 0
    return LinesPlace(
        rows.mapIndexed(::place), if (next && isRoomy) place(rows.size, null) else null,
        linesHeight(items, isAlone), grid.pitch, grid.pitch * (items - linesInView).coerceAtLeast(0),
    )
}

/** What a finger holds in a line, as the pill above the keyboard shows it. */
@Stable
internal class PullShown {
    /** The middle of the finger in the window, in px. */
    var x by mutableFloatStateOf(0f)
}

/** One line on the screen, also one that is on its way out. What moves is read by layers alone. */
@Stable
private class ShownLine(val line: GraphLine?, val letter: Char?, var place: LinePlace, density: Density) {
    val middle = Animatable(place.middle(density))
    val formula = Animatable(px(place.formula, density))
    val sign = Animatable(place.sign / LargeSign)

    /** The size of the type on the screen. The formula is set once in the size it goes to, and only scaled on the way. */
    val size = Animatable(0f)

    /** So far a line that is too long is pushed to the left. */
    val roll = Animatable(0f)
    val focus = FocusRequester()

    /** How much of it was to be seen when the present change began, and whether it goes. */
    var before = 0f
    var goes = false

    /** The formula as it is set at rest. */
    lateinit var set: State<SetFormula>

    fun px(dp: Dp, density: Density) = dp.value * density.density

    /** It has no room for all of its formula, or has been pushed. Whatever is beyond its field must not be seen beside it. */
    fun isCut(room: Float): Boolean = roll.value > .5f || roll.targetValue > 0f || set.value.width > room + 1f
}

/** The lines that are there and those that go, and how far the change from the ones to the others is. */
@Stable
private class LinesStage {
    val shown = ArrayList<ShownLine>()

    /** Counts the changes. [begun] follows when the movement of one begins: until then all stays as it was. */
    var change = 0
    var begun by mutableIntStateOf(0)
    val turn = Animatable(1f)

    /** Counted up when something has gone. */
    var cleared by mutableIntStateOf(0)

    private val part: Float get() = if (begun == change) turn.value.coerceIn(0f, 1f) else 0f

    /** How much of [line] is to be seen: what goes is gone in the first third, what comes only comes in the second half. */
    fun seen(line: ShownLine): Float = if (line.goes) line.before * goes(part) else max(line.before, comes(part))

    fun set(rows: List<GraphLine>, letter: Char?, places: LinesPlace, density: Density) {
        if (shown.none { !it.goes }) shown.clear()
        val first = shown.isEmpty()
        val wanted = rows.mapIndexed { i, line -> Triple(line, null as Char?, places.rows[i]) } +
            (if (letter != null && places.pale != null) listOf(Triple(null as GraphLine?, letter, places.pale)) else emptyList())
        val stay = wanted.map { (line, pale, _) -> shown.firstOrNull { !it.goes && it.line === line && it.letter == pale } }
        if (stay.all { it != null } && shown.count { !it.goes } == stay.size) {
            stay.forEachIndexed { i, line -> line!!.place = wanted[i].third }
            return
        }
        for (line in shown) line.before = Snapshot.withoutReadObservation { seen(line) }
        for (line in shown) if (!line.goes && line !in stay) line.goes = true
        wanted.forEachIndexed { i, (line, pale, place) ->
            val old = stay[i]
            if (old != null) old.place = place else shown += ShownLine(line, pale, place, density).also { if (first) it.before = 1f }
        }
        if (!first) change++
    }

    companion object {
        /** Two texts never stand on top of each other. */
        fun goes(part: Float): Float = (1f - part / .3f).coerceIn(0f, 1f)
        fun comes(part: Float): Float = ((part - .4f) / .45f).coerceIn(0f, 1f)
    }
}

/**
 * The lines in which a graph is written, large enough to be read from the other side of the table. A key
 * composes nothing here: a formula is set and drawn anew, everything that moves is a layer.
 *
 * Fingers and pens do three things: a tap puts the cursor where it is meant, a way to the side takes the
 * cursor along or pulls the number or the letter it began on, and a tap on the sign in front of a line
 * opens its colours.
 *
 * It lies at its place in a parent that begins at the left edge of the window and at the upper edge of
 * the keyboard.
 *
 * @param rows the lines, as [GraphSession.rows]
 * @param next the letter of the next function, which stands pale below them
 * @param pull told where the finger is that holds a number
 * @param pen where the pen is, asked at every touch: a hand that writes above does nothing here
 * @param rejectsPalms the setting of the app, asked at every touch
 * @param answers false while the keyboard goes: what a finger still holds then is dropped
 * @param onTouched a finger has done something on the lines and is gone: with a real keyboard the keys come
 *   then. Not before, for the lines go to another place with that
 * @param asksForFocus when this changes the line with the cursor takes the focus
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FormulaLines(
    session: GraphSession,
    form: KeyboardForm,
    rows: List<GraphLine>,
    next: Char?,
    held: KeysHeld,
    pull: PullShown,
    haptics: ChromeHaptics,
    modifier: Modifier = Modifier,
    pen: () -> PenNear = { PenNear.AWAY },
    rejectsPalms: () -> Boolean = { true },
    answers: Boolean = true,
    onTouched: () -> Unit = {},
    asksForFocus: () -> Int = { 0 },
) {
    val density = LocalDensity.current
    val colors = keyColors()
    val type = rememberFormulaType()
    val value = valueColumn(form)
    val places = remember(form, rows, next != null, value) { form.placeOf(rows, next != null, value) }
    val stage = remember(session) { LinesStage() }
    val shown = remember(stage, places, next, density, stage.cleared) {
        stage.set(rows, next, places, density)
        stage.shown.toList()
    }

    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(stage, stage.change) {
        if (stage.change == 0) return@LaunchedEffect
        stage.turn.snapTo(0f)
        stage.begun = stage.change
        stage.turn.animateTo(1f, spatial)
        if (stage.shown.removeAll { it.goes }) stage.cleared++
    }

    val blink = remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(session) {
        snapshotFlow { Triple(session.current, session.current.typed, held.isCursor) }.collectLatest { (_, _, isPushed) ->
            blink.value = true
            // it stays while a finger pushes it, and for whoever wants nothing to move
            if (isPushed || scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f) awaitCancellation()
            // and it stands still when nobody types for a while: then the tablet can sleep between two frames
            repeat(BLINKS) {
                delay(BLINK_MS)
                blink.value = !blink.value
            }
        }
    }

    val ground = remember(session) { GroundShown() }
    LaunchedEffect(ground) {
        snapshotFlow { ground.touched != null || session.pulled != null }.collectLatest { if (it) ground.seen.snapTo(1f) else ground.seen.animateTo(0f, effects) }
    }

    val rollY = remember(session) { Animatable(0f) }
    val height = places.height
    val most = with(density) { places.rolls.toPx() }
    LaunchedEffect(session, places, most) {
        snapshotFlow { rows.indexOf(session.current) }.collectLatest { at ->
            val place = places.rows.getOrNull(at) ?: return@collectLatest
            val top = with(density) { (place.middle - place.field / 2).toPx() }
            val bottom = with(density) { (place.middle + place.field / 2 - height).toPx() }
            val to = rollY.targetValue.coerceIn(min(bottom, top), max(top, bottom)).coerceIn(0f, most)
            if (to != rollY.targetValue) rollY.animateTo(to, spatial)
        }
    }

    val touched by rememberUpdatedState(onTouched)
    // whatever changes in a line while a finger is down, the finger goes on
    val stand = rememberUpdatedState(LinesStand(form, most, with(density) { places.pitch.toPx() }))
    Box(
        modifier
            .absoluteOffset(form.linesLeft, form.padding)
            .size(form.linesWidth, height)
            .semantics { isTraversalGroup = true }
            .onlyMeant(pen, rejectsPalms)
            .pointerInput(session, answers) {
                val hand = LineHand(session, stand, stage, rollY, spatial, ground, pull, haptics, scope, this)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    if (with(hand) { follow(down) }) touched()
                }
            }
            .drawBehind { if (most > 0f) drawRolled(rollY.value, most, colors.ink) },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    clip = most > 0f
                    compositingStrategy = if (most > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                }
                .drawWithContent {
                    drawContent()
                    if (most > 0f) fadeEdges(rollY.value, most)
                },
        ) {
            CurrentField(session, form, rows, places, rollY, colors, spatial)
            for (line in shown) key(line) {
                LineView(session, line, line.place, !line.goes, form, stage, type, rollY, blink, ground, colors, spatial)
            }
        }
        val askedNow by rememberUpdatedState(asksForFocus)
        LaunchedEffect(session, places) {
            // Whoever hears the screen is where the writing goes on. It also keeps the focus from getting
            // lost with a line or a chip that goes: without one, no key of a real keyboard arrives.
            snapshotFlow { session.current to askedNow() }.collect { (line, _) ->
                stage.shown.firstOrNull { !it.goes && it.line === line }?.focus?.requestFocus()
            }
        }
    }
}

/** The field behind a number or a letter that can be pulled: it comes with the touch and fades when the finger goes. */
@Stable
private class GroundShown {
    var touched: Grip? by mutableStateOf(null)
    val seen = Animatable(0f)

    /** What it was behind, while it fades. */
    var last: Grip? = null
}

/** The ground of the line with the cursor: one thing that goes from line to line. */
@Composable
private fun CurrentField(
    session: GraphSession, form: KeyboardForm, rows: List<GraphLine>, places: LinesPlace, rollY: Animatable<Float, AnimationVector1D>, colors: KeyColors, spatial: AnimationSpec<Float>,
) {
    val density = LocalDensity.current
    fun place() = places.rows[rows.indexOf(session.current).coerceAtLeast(0)]
    val middle = remember(session) { Snapshot.withoutReadObservation { Animatable(place().middle(density)) } }
    val high = remember(session) { Snapshot.withoutReadObservation { Animatable(with(density) { place().field.roundToPx().toFloat() }) } }
    LaunchedEffect(places, density) {
        snapshotFlow { place() }.collectLatest { to ->
            launch { middle.animateTo(to.middle(density), spatial) }
            launch { high.animateTo(with(density) { to.field.roundToPx().toFloat() }, spatial) }
        }
    }
    val corner = form.corner(1)
    Spacer(
        Modifier.fillMaxSize().drawBehind {
            val h = high.value
            drawRoundRect(colors.field, Offset(0f, middle.value - h / 2 - rollY.value), Size(size.width, h), CornerRadius(min(corner.toPx(), h / 2)))
        },
    )
}

/** What stands in front of the cursor of [line] now: said after every key. It is the last thing in its line, so whoever goes through the keyboard hears the line first. */
@Composable
private fun SpokenEnd(session: GraphSession, line: GraphLine, modifier: Modifier) {
    val resources = LocalResources.current
    val spoken = remember(session, line, resources) {
        derivedStateOf { if (session.current === line) line.typed?.takeIf { !it.isEmpty }?.spokenEnd(resources, session.decimal).orEmpty() else "" }
    }
    Spacer(
        modifier.size(1.dp).semantics {
            contentDescription = spoken.value
            liveRegion = LiveRegionMode.Polite
            if (spoken.value.isEmpty()) hideFromAccessibility()
        },
    )
}

@Composable
private fun LineView(
    session: GraphSession, shown: ShownLine, place: LinePlace, isThere: Boolean, form: KeyboardForm, stage: LinesStage, type: FormulaType, rollY: Animatable<Float, AnimationVector1D>,
    blink: State<Boolean>, ground: GroundShown, colors: KeyColors, spatial: AnimationSpec<Float>,
) {
    val density = LocalDensity.current
    val line = shown.line
    val room = with(density) { (form.linesWidth - place.formula - EndRoom).toPx() }
    val set = remember(shown, place, type, room) {
        derivedStateOf {
            val formula = line?.typed ?: (line as? GraphLine.Derivative)?.formula
            val lead = line?.lead ?: Lead.Function(shown.letter!!, equals = false)
            fitted(type, lead, formula, session.decimal, hasCursor = line != null && session.current === line, place, room)
        }.also { shown.set = it }
    }
    LaunchedEffect(shown, place, density) {
        launch { shown.middle.animateTo(place.middle(density), spatial) }
        launch { shown.formula.animateTo(with(density) { place.formula.toPx() }, spatial) }
        launch { shown.sign.animateTo(place.sign / LargeSign, spatial) }
    }
    LaunchedEffect(shown, set) {
        snapshotFlow { set.value.size }.collectLatest { if (shown.size.value == 0f) shown.size.snapTo(it) else shown.size.animateTo(it, spatial) }
    }
    // a line that is too long follows the cursor
    LaunchedEffect(shown, set, room) {
        snapshotFlow { rolled(set.value, line?.typed?.cursor?.takeIf { session.current === line }, shown.roll.targetValue, room, density) }
            .collectLatest { if (it != shown.roll.targetValue) shown.roll.animateTo(it, spatial) }
    }

    val resources = LocalResources.current
    val high = place.field
    Box(
        Modifier
            .fillMaxWidth()
            .height(high)
            .graphicsLayer {
                translationY = shown.middle.value - size.height / 2 - rollY.value
                alpha = stage.seen(shown) * if (line == null) (if (colors.isDark) PaleOnDark else PaleOnLight) else 1f
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .then(
                if (!isThere) Modifier else Modifier.focusRequester(shown.focus).focusable().semantics {
                    if (line == null) {
                        contentDescription = resources.getString(R.string.graph_spoken_add, shown.letter.toString())
                        role = Role.Button
                        onClick { session.addFunction().let { true } }
                    } else {
                        contentDescription = line.spoken(resources, session.decimal)
                        selected = session.current === line
                        onClick { session.select(line).let { true } }
                    }
                },
            ),
    ) {
        if (line != null && isThere) SpokenEnd(session, line, Modifier.align(Alignment.BottomEnd))
        if (line is GraphLine.Axis) AxisLabel(line, form, place, colors) else LineSign(session, shown, place, form, colors, isThere)
        val start = Bleed
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = shown.formula.value - start.toPx()
                    val isCut = shown.isCut(room)
                    clip = isCut
                    compositingStrategy = if (isCut) CompositingStrategy.Offscreen else CompositingStrategy.ModulateAlpha
                }
                .drawWithContent {
                    drawContent()
                    val rolled = shown.roll.value
                    if (shown.isCut(room)) fadeEnds(start.toPx(), start.toPx() + room, rolled, goesOn = set.value.width - room > rolled + 1f)
                },
        ) {
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    // set in its new size, on the way in the size between; it stands on its base line and at its left edge
                    val now = shown.size.value.takeIf { it > 0f } ?: set.value.size
                    val scale = now / set.value.size
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(0f, .5f)
                    translationX = start.toPx() - shown.roll.value
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
            ) {
                FormulaText(session, line, set, ground, colors)
                if (line != null) Cursor(session, line, set, blink, colors)
                if (line != null && isThere) Grips(session, line, set, place)
            }
        }
    }
}

private val GraphLine.lead: Lead
    get() = when (this) {
        is GraphLine.Function -> Lead.Function(letter)
        is GraphLine.Derivative -> Lead.Derivative(function.letter, equals = formula != null)
        is GraphLine.Tangent -> Lead.Place
        is GraphLine.Value -> Lead.Value(slider.letter)
        is GraphLine.Axis -> Lead.None
    }

/** The formula in the largest type in which it fits into [room], in whole dp, but not smaller than its place allows. */
private fun fitted(type: FormulaType, lead: Lead, formula: Formula?, decimal: Char, hasCursor: Boolean, place: LinePlace, room: Float): SetFormula {
    val dp = type.density.density
    var size = place.type.value
    while (true) {
        val set = SetFormula(type, size * dp, lead, formula, decimal, hasCursor, place.column)
        if (set.width + CursorRoom.value * dp <= room || size <= place.least.value) return set
        size = min(floor(size * room / (set.width + CursorRoom.value * dp)), size - 1f).coerceAtLeast(place.least.value)
    }
}

/** How far a line is pushed to the left so that the cursor in gap [gap] is in view, and a little behind it. */
private fun rolled(set: SetFormula, gap: Int?, now: Float, room: Float, density: Density): Float {
    val most = (set.width + with(density) { CursorRoom.toPx() } - room).coerceAtLeast(0f)
    if (gap == null || most == 0f) return 0f
    val x = set.x(gap)
    val edge = with(density) { CursorEdge.toPx() }
    val least = (x + edge - room).coerceIn(0f, most)
    return now.coerceIn(least, max(least, (x - edge).coerceIn(0f, most)))
}

/**
 * With more lines than are in view a short bar beside them says how many there are and which are seen. Only
 * whole lines stand there, so the lines themselves do not tell.
 */
private fun DrawScope.drawRolled(rolled: Float, most: Float, ink: Color) {
    val wide = 3.dp.toPx()
    val room = size.height - RollInset.toPx() * 2
    val high = room * size.height / (size.height + most)
    val top = RollInset.toPx() + (room - high) * (rolled / most).coerceIn(0f, 1f)
    drawRoundRect(ink.copy(alpha = .3f), Offset(size.width + 2.5f.dp.toPx(), top), Size(wide, high), CornerRadius(wide / 2))
}

/** Where more lines stand than are in view, the edge they are behind fades. */
private fun DrawScope.fadeEdges(rolled: Float, most: Float) {
    val fade = EndFade.toPx()
    val low = size.height - fade
    if (rolled > .5f) drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), 0f, fade), size = Size(size.width, fade), blendMode = BlendMode.DstIn)
    if (rolled < most - .5f) drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), low, size.height), Offset(0f, low), Size(size.width, fade), blendMode = BlendMode.DstIn)
}

/** A line that is cut off fades at the end where it goes on. */
private fun DrawScope.fadeEnds(from: Float, to: Float, rolled: Float, goesOn: Boolean) {
    val fade = EndFade.toPx()
    if (rolled > .5f) {
        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), from - Bleed.toPx(), from + fade), size = Size(from + fade, size.height), blendMode = BlendMode.DstIn)
    }
    if (goesOn) {
        drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), to - fade, to + EndRoom.toPx() / 2), Offset(to - fade, 0f), Size(size.width - to + fade, size.height), blendMode = BlendMode.DstIn)
    }
}

@Composable
private fun FormulaText(session: GraphSession, line: GraphLine?, set: State<SetFormula>, ground: GroundShown, colors: KeyColors) {
    val outline = MaterialTheme.colorScheme.outline
    Spacer(
        Modifier.fillMaxSize().drawBehind {
            val formula = set.value
            val base = baseline(formula)
            val signs = line?.typed?.signs?.size ?: 0
            if (line != null) {
                val grip = session.pulled ?: ground.touched ?: ground.last
                if (grip != null) ground.last = grip
                val seen = ground.seen.value
                if (line is GraphLine.Value && line.isSelected && signs > 0) {
                    drawGround(formula, 0 until signs, base, colors.selected, 1f)
                } else if (grip != null && grip.line === line && seen > 0f && grip.signs.last < signs) {
                    drawGround(formula, grip.signs, base, colors.held, seen)
                }
            }
            val state = line?.state
            if (state is LineState.Mistake && state.signs.last < signs) {
                val thick = MarkWidth.toPx()
                val y = base - formula.markRaise(state.signs) + MARK_BELOW * formula.size - thick / 2
                drawLine(outline, Offset(formula.markFrom(state.signs) + thick / 2, y), Offset(formula.markTo(state.signs) - thick / 2, y), thick, StrokeCap.Round)
            }
            formula.draw(this, 0f, base, colors.ink)
        },
    )
}

private fun DrawScope.drawGround(formula: SetFormula, signs: IntRange, base: Float, color: Color, alpha: Float) {
    val rect = formula.ground(signs)
    drawRoundRect(color, Offset(rect.left, base + rect.top), rect.size, CornerRadius(formula.corner(signs)), alpha = alpha)
}

private fun DrawScope.baseline(formula: SetFormula) = wholeLine(size.height / 2 + LineGrid.BASE * formula.size)

@Composable
private fun Cursor(session: GraphSession, line: GraphLine, set: State<SetFormula>, blink: State<Boolean>, colors: KeyColors) {
    Spacer(
        Modifier
            .fillMaxSize()
            // a layer of its own: blinking draws nothing anew
            .graphicsLayer { alpha = if (blink.value && session.current === line && session.pulled == null) 1f else 0f }
            .drawBehind {
                val at = line.typed?.takeIf { session.current === line }?.cursor ?: return@drawBehind
                val formula = set.value
                if (at > line.typed!!.signs.size) return@drawBehind
                val thick = CursorWidth.toPx()
                val high = (LineGrid.CURSOR * formula.size / density).roundToInt().dp.toPx()
                val bottom = baseline(formula) - formula.cursorRaise(at) + CURSOR_BELOW * formula.size
                drawRoundRect(colors.accent, Offset(formula.x(at) + formula.cursorRoom(at) + thick / 2, bottom - high), Size(thick, high), CornerRadius(thick / 2))
            },
    )
}

/** The numbers and letters of a line that a screen reader can count, each at its place. */
@Composable
private fun Grips(session: GraphSession, line: GraphLine, set: State<SetFormula>, place: LinePlace) {
    val resources = LocalResources.current
    val grips = remember(session, line) { derivedStateOf { session.gripsIn(line) } }
    val count by remember(grips) { derivedStateOf { grips.value.size } }
    repeat(count) { i ->
        fun grip() = grips.value.getOrNull(i)
        Spacer(
            Modifier
                .layout { measurable, _ ->
                    val formula = set.value
                    val signs = grip()?.signs?.takeIf { it.last < (line.typed?.signs?.size ?: 0) }
                    val rect = signs?.let(formula::ground)
                    val width = rect?.width?.roundToInt() ?: 0
                    val height = place.field.roundToPx()
                    measurable.measure(Constraints.fixed(width, height)).run { layout(width, height) { place(rect?.left?.roundToInt() ?: 0, 0) } }
                }
                .semantics {
                    val of = grip()
                    if (of == null) {
                        hideFromAccessibility()
                    } else {
                        val slider = of.letter?.let { letter -> session.sliders.firstOrNull { it.letter == letter } }
                        contentDescription = of.spoken(resources, session.decimal, slider)
                        stateDescription = slider?.value?.written(session.decimal) ?: line.typed!!.text(of.signs).replace(',', session.decimal)
                        // it has no ends worth telling: one step up, one step down
                        progressBarRangeInfo = ProgressBarRangeInfo(0f, -1f..1f, 1)
                        setProgress { to -> if (to == 0f) false else session.count(of, if (to > 0f) 1 else -1) }
                    }
                },
        )
    }
}

/** Where both units stand: behind the longer of their words, but never farther than the words of the design need. */
@Composable
private fun valueColumn(form: KeyboardForm): Dp {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val words = listOf(stringResource(R.string.graph_units_x), stringResource(R.string.graph_units_y))
    return remember(measurer, density, form, words) {
        val longest = words.maxOf { measurer.label(it, with(density) { form.label.toPx() }, density).size.width }
        minOf(form.value, LabelStart + with(density) { longest.toDp() } + LabelEnd)
    }
}

private val KeyboardForm.label: Dp get() = (if (isSmall) 15.dp else 17.dp) * words

private fun TextMeasurer.label(text: String, px: Float, density: Density): TextLayoutResult =
    measure(text, TextStyle(fontFamily = KeyFont400, fontSize = with(density) { px.toSp() }, textMotion = TextMotion.Animated), softWrap = false, maxLines = 1)

/** "1 cm auf der x-Achse sind": what is typed behind it. */
@Composable
private fun AxisLabel(line: GraphLine.Axis, form: KeyboardForm, place: LinePlace, colors: KeyColors) {
    val text = stringResource(if (line.isX) R.string.graph_units_x else R.string.graph_units_y)
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val layout = remember(measurer, text, density, place, form) {
        // words that are too long for their place get smaller before they reach the number
        val room = with(density) { (place.formula - LabelStart - 6.dp).toPx() }
        val px = with(density) { form.label.toPx() }
        val wide = measurer.label(text, px, density)
        if (wide.size.width <= room) wide else measurer.label(text, px * room / wide.size.width, density)
    }
    Spacer(
        Modifier.fillMaxSize().drawBehind {
            drawText(layout, colors.soft, Offset(LabelStart.toPx(), wholeLine(this.size.height / 2 + LineGrid.BASE * place.type.toPx()) - layout.firstBaseline))
        },
    )
}

/** What a line draws, as ink on a small sheet of the paper it lies on; for the next function a plus. */
@Composable
private fun LineSign(session: GraphSession, shown: ShownLine, place: LinePlace, form: KeyboardForm, colors: KeyColors, isThere: Boolean) {
    val line = shown.line
    val paper = Color(session.paper)
    val label = line?.let {
        val of = when (it) {
            is GraphLine.Derivative -> R.string.graph_color_of_derivative
            is GraphLine.Tangent -> R.string.graph_color_of_tangent
            else -> R.string.graph_color_of
        }
        stringResource(of, it.function.letter.toString())
    }
    Spacer(
        Modifier
            .absoluteOffset(form.sign - Target / 2)
            .width(Target)
            .height(place.field)
            .graphicsLayer {
                scaleX = if (line == null) 1f else shown.sign.value
                scaleY = scaleX
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .then(
                if (line == null || line is GraphLine.Value || !isThere) Modifier else Modifier.semantics {
                    contentDescription = label!!
                    role = Role.Button
                    onClick { session.openColors(line).let { true } }
                },
            )
            .drawBehind {
                if (line == null) {
                    val half = 7.5.dp.toPx()
                    val stroke = 1.9f.dp.toPx()
                    drawLine(colors.ink, center - Offset(half, 0f), center + Offset(half, 0f), stroke, StrokeCap.Round)
                    drawLine(colors.ink, center - Offset(0f, half), center + Offset(0f, half), stroke, StrokeCap.Round)
                } else {
                    drawSign(line, paper, Color(session.shown(line.function.argb)), LargeSign.toPx() / 24f)
                }
            },
    )
}

/** On a sheet of 20 by 20 in a box of 24: a dot is a function, a dashed ring a derivative, a stroke with a point a tangent, one with ticks and a knob a value. */
private fun DrawScope.drawSign(line: GraphLine, paper: Color, ink: Color, u: Float) {
    fun at(x: Float, y: Float) = center + Offset((x - 12f) * u, (y - 12f) * u)
    drawRoundRect(paper, at(2f, 2f), Size(20f * u, 20f * u), CornerRadius(6f * u))
    when (line) {
        is GraphLine.Derivative -> drawCircle(ink, 5.2f * u, style = Stroke(1.7f * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * u, 2.445f * u))))
        is GraphLine.Tangent -> {
            drawLine(ink, at(5.4f, 15.8f), at(18.6f, 8.2f), 1.2f * u, StrokeCap.Round)
            drawCircle(ink, 2.8f * u)
        }
        is GraphLine.Value -> {
            drawLine(ink, at(4.8f, 12f), at(19.2f, 12f), 1.1f * u, StrokeCap.Round)
            drawLine(ink, at(5.3f, 9.8f), at(5.3f, 14.2f), 1.1f * u, StrokeCap.Round)
            drawLine(ink, at(18.7f, 9.8f), at(18.7f, 14.2f), 1.1f * u, StrokeCap.Round)
            drawCircle(ink, 3.6f * u)
        }
        else -> drawCircle(ink, 6f * u)
    }
}

/** How the lines stand at the moment, so far they can be rolled up and how far it is from one to the next, in px. */
private class LinesStand(val form: KeyboardForm, val mostY: Float, val pitch: Float)

/** What a finger or a pen does on the lines. */
private class LineHand(
    private val session: GraphSession,
    stand: State<LinesStand>,
    private val stage: LinesStage,
    private val rollY: Animatable<Float, AnimationVector1D>,
    private val rests: AnimationSpec<Float>,
    private val ground: GroundShown,
    private val pull: PullShown,
    private val haptics: ChromeHaptics,
    private val scope: CoroutineScope,
    density: Density,
) {
    private val now by stand
    private val dp = density.density
    private val left: Float get() = now.form.linesLeft.value * dp
    private val slop = KeyPresses.SLOP * dp

    private fun lineAt(y: Float): ShownLine? = stage.shown.filter { !it.goes }.minByOrNull { abs(it.place.middle.value * dp - rollY.value - y) }

    private fun ShownLine.formulaX(x: Float) = x - place.formula.value * dp + roll.value

    /** Above the base line of a line that is set at rest. */
    private fun ShownLine.above(y: Float) = place.middle.value * dp - rollY.value + LineGrid.BASE * set.value.size - y

    /**
     * The number or letter a touch means: it with its sign, but at least as wide as a fingertip. In front
     * of the middle between two of them it is the one. One in an exponent only above the middle of the line.
     */
    private fun gripAt(shown: ShownLine, x: Float, y: Float): Grip? {
        val line = shown.line ?: return null
        val set = shown.set.value
        val at = shown.formulaX(x)
        val isUp = y < shown.place.middle.value * dp - rollY.value
        val near = session.gripsIn(line).filter {
            val rect = set.ground(it.signs)
            val more = ((GripWidth.value * dp - rect.width) / 2).coerceAtLeast(0f)
            at in rect.left - more..rect.right + more
        }
        val fits = near.filter { isUp && set.isRaisedAt(it.signs.first) }.ifEmpty { near.filter { !set.isRaisedAt(it.signs.first) } }
        return fits.minByOrNull { abs(set.middle(it.signs) - at) }
    }

    /** Until the finger is gone. False when it was none, or something else has taken it. */
    suspend fun AwaitPointerEventScope.follow(down: PointerInputChange): Boolean {
        val shown = lineAt(down.position.y) ?: return letAllGo().let { false }
        val line = shown.line
        val isSign = line != null && line !is GraphLine.Axis && line !is GraphLine.Value && down.position.x < (now.form.sign + Target / 2).value * dp
        val grip = if (isSign || line == null) null else gripAt(shown, down.position.x, down.position.y)
        ground.touched = grip
        var way = Way.NONE
        var steps = 0
        var last = down.position
        val from = rollY.value
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: return false
                val isLost = change.isConsumed
                event.changes.forEach { it.consume() }
                if (isLost) {
                    if (way == Way.PULL) session.drop()
                    if (change.pressed) letAllGo()
                    return false
                }
                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y
                if (!change.pressed) {
                    when (way) {
                        Way.NONE -> tap(shown, isSign, down)
                        Way.PULL -> session.letGo()
                        else -> Unit
                    }
                    return true
                }
                last = change.position
                if (way == Way.NONE) way = when {
                    abs(dx) >= slop && abs(dx) > abs(dy) && line != null && !isSign -> if (grip != null) {
                        pull.x = left + last.x
                        session.grab(grip)
                        Way.PULL
                    } else {
                        Way.CURSOR
                    }
                    abs(dy) >= slop && now.mostY > 0f -> Way.ROLL
                    abs(dx) >= slop * 2 || abs(dy) >= slop * 2 -> Way.LOST
                    else -> Way.NONE
                }
                when (way) {
                    Way.PULL -> {
                        pull.x = left + last.x
                        val to = KeyPresses.stepsOf(dx / dp)
                        if (to != steps) {
                            steps = to
                            if (session.pull(to)) haptics.tick()
                        }
                    }
                    Way.CURSOR -> {
                        ground.touched = null
                        val gap = shown.set.value.gapAt(shown.formulaX(last.x), shown.above(last.y))
                        if (session.current !== line || line.typed?.cursor != gap) {
                            session.setCursor(line!!, gap)
                            haptics.tick()
                        }
                    }
                    Way.ROLL -> scope.launch { rollY.snapTo((from - dy).coerceIn(0f, now.mostY)) }
                    Way.NONE, Way.LOST -> Unit
                }
            }
        } finally {
            ground.touched = null
            // whatever has ended this, nothing stays held without a finger
            if (way == Way.PULL && session.pulled != null) session.drop()
            if (way == Way.ROLL) scope.launch { rollY.animateTo(((rollY.value / now.pitch).roundToInt() * now.pitch).coerceIn(0f, now.mostY), rests) }
        }
    }

    private fun tap(shown: ShownLine, isSign: Boolean, down: PointerInputChange) {
        val line = shown.line
        when {
            line == null -> {
                haptics.tick()
                session.addFunction()
            }
            isSign -> {
                haptics.tick()
                session.openColors(line)
            }
            else -> {
                // the letter under the finger has its slider again, whatever was rubbed out of that
                if (line is GraphLine.Function) gripAt(shown, down.position.x, down.position.y)?.letter?.let(session::makeWhole)
                session.setCursor(line, if (line.typed == null) 0 else shown.set.value.gapAt(shown.formulaX(down.position.x), shown.above(down.position.y)))
            }
        }
    }

    private enum class Way { NONE, PULL, CURSOR, ROLL, LOST }
}

/** Takes all that comes until no finger is down any more. */
internal suspend fun AwaitPointerEventScope.letAllGo() {
    do {
        val event = awaitPointerEvent()
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
}

/** The sign of a line that stands alone; the others are smaller. */
private val LargeSign = 30.dp
private val SmallSign = 24.dp

/** What can be touched around a sign, and at least around a number. */
private val Target = 48.dp
private val GripWidth = 40.dp

/** So much of a line lies before its first sign, for the hook of an f that reaches out to the left. */
private val Bleed = 8.dp

/** Between a formula and the end of its field. */
private val EndRoom = 16.dp
private val CursorWidth = 2.dp

/** The cursor takes no room in the line, but at its end it has to be seen. */
private val CursorRoom = 4.dp

/** So much of a line that is pushed sideways is seen on the other side of the cursor. */
private val CursorEdge = 24.dp
private val EndFade = 16.dp
private val LabelStart = 20.dp
private val LabelEnd = 24.dp
private val RollInset = 12.dp
private val MarkWidth = 2.dp

private const val BLINK_MS = 500L

/** Thirty seconds of them. An even number: it ends in sight. */
private const val BLINKS = 60
private const val PaleOnDark = .42f
private const val PaleOnLight = .5f

// In ems of the line.
private const val CURSOR_BELOW = .22f

/** The lower edge of the mark below a mistake. */
private const val MARK_BELOW = .285f
