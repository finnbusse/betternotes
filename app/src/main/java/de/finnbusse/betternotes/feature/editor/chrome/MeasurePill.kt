package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.FloatingShadowReach
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.canvas.InkSurface
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// The one thing on the canvas that says a measure: an angle, a length, a range, a slope, lines that
// were added. Whoever is held or drawn along says it through the MeasurePillState of its canvas and
// gives the pill a PillPlace beside itself; MeasurePillHost lies above the canvas and shows it.

/** How the measured line lies to the last one that was drawn; stands in front of the angle. */
internal enum class MeasureSign { PARALLEL, PERPENDICULAR }

/**
 * The pill itself, as [MeasurePillHost] shows it, with what [state] says. Behind it stands a second
 * half that comes and goes softly, for example "2 auf neue Seite" behind "+3 Zeilen".
 */
@Composable
internal fun MeasurePill(state: MeasurePillState, modifier: Modifier = Modifier) {
    BnFloatingSurface(modifier.height(PillHeight).widthIn(min = PillMinWidth)) {
        Row(
            Modifier.padding(horizontal = PillPadding),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            state.sign?.let {
                Sign(it)
                Spacer(Modifier.width(SignGap))
            }
            Said(state)
            StepContent(state.more, contentKey = { it != null }, sized = true) {
                if (it != null) Text(" · $it", style = pillStyle(), maxLines = 1, softWrap = false)
            }
        }
    }
}

/**
 * What [state] says, or an empty place while that is written beside Compose. It is read while the
 * pill is measured and drawn: a number that changes composes nothing.
 */
@Composable
private fun Said(state: MeasurePillState) {
    val measurer = rememberTextMeasurer()
    val color = LocalContentColor.current
    val density = LocalDensity.current
    val style = pillStyle()
    val type = remember(measurer, style, color, density) {
        PillType(PillWords(measurer, style.copy(color = color)), PillMaths(measurer, density, color))
    }
    DisposableEffect(state, type) {
        state.type = type
        onDispose { if (state.type === type) state.type = null }
    }
    Layout(
        Modifier.drawBehind { if (!state.isApart) type.of(state.form).write(drawContext.canvas, state.text, size.width) }
            .onGloballyPositioned { state.numberAt(it) },
        remember(state, type) {
            MeasurePolicy { _, _ ->
                val size = type.of(state.form).size(state.widest ?: state.text)
                layout(size.width, size.height) {}
            }
        },
    )
}

/** Writes what a pill says, inside of Compose and beside it: the same to the pixel. */
internal class PillType(private val words: PillWriter, private val maths: PillWriter) {
    fun of(form: PillForm): PillWriter = when (form) {
        PillForm.WORDS -> words
        PillForm.MATHS -> maths
    }
}

private class PillWords(private val measurer: TextMeasurer, private val style: TextStyle) : PillWriter {
    private fun line(text: String): TextLayoutResult = measurer.measure(text, style, softWrap = false, maxLines = 1)

    override fun size(text: String): IntSize = line(text).size

    override fun write(canvas: Canvas, text: String, width: Float) {
        val line = line(text)
        canvas.save()
        canvas.translate(((width - line.size.width) / 2f).roundToInt().toFloat(), 0f)
        TextPainter.paint(canvas, line)
        canvas.restore()
    }
}

@Composable
private fun pillStyle(): TextStyle {
    val numeral = BnTheme.type.numeral
    return remember(numeral) { numeral.copy(fontSize = 17.sp, lineHeight = 22.sp, fontFeatureSettings = "tnum") }
}

@Composable
private fun Sign(sign: MeasureSign) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Spacer(
        Modifier.size(if (sign == MeasureSign.PARALLEL) 14.dp else 16.dp, 16.dp).drawBehind {
            fun line(x0: Float, y0: Float, x1: Float, y1: Float) = drawLine(
                color, Offset(x0.dp.toPx(), y0.dp.toPx()), Offset(x1.dp.toPx(), y1.dp.toPx()), SignStroke.toPx(), StrokeCap.Round,
            )
            when (sign) {
                MeasureSign.PARALLEL -> {
                    line(4f, 14.4f, 6.6f, 1.6f)
                    line(8.6f, 14.4f, 11.2f, 1.6f)
                }
                MeasureSign.PERPENDICULAR -> {
                    line(1.6f, 13.4f, 14.4f, 13.4f)
                    line(8f, 13.4f, 8f, 2.2f)
                }
            }
        },
    )
}

/**
 * What the pill of one canvas says and whether it is there. There is one per canvas, so there are
 * never two pills. Main thread.
 *
 * What is held calls [show] as soon as there is something to say and whenever that changes, and
 * [letGo] when it is let go. The place follows by itself ([PillPlace]). While a stroke runs the
 * canvas sets [still]: then the pill is there from one frame to the next, or it is not. A number
 * that grows with the stroke is written on [beside], a small view of its own: a change inside of
 * Compose would draw the window again for every millimetre.
 */
@Stable
internal class MeasurePillState {
    internal enum class Phase { AWAY, COMING, HERE, GOING }

    internal var phase by mutableStateOf(Phase.AWAY)
        private set
    internal var text by mutableStateOf("")
        private set
    internal var form by mutableStateOf(PillForm.WORDS)
        private set
    internal var sign by mutableStateOf<MeasureSign?>(null)
        private set
    internal var more by mutableStateOf<String?>(null)
        private set
    internal var place by mutableStateOf<PillPlace?>(null)
        private set

    /** The pill has room for this, whatever it says. */
    internal var widest by mutableStateOf<String?>(null)
        private set

    /** Where the numbers of a stroke are written, in px of the canvas; null while there is no such place. */
    internal var beside: InkSurface? = null

    /** [text] stands on [beside], and the pill has only its place. */
    internal var isApart by mutableStateOf(false)
        private set
    internal var type: PillType? = null
    private var host: LayoutCoordinates? = null
    private val number = android.graphics.Rect()

    /** Not 0: it was let go and is only still there to be read; another number each time. */
    internal var resting by mutableIntStateOf(0)
        private set
    private var letGoes = 0

    /** The pill has been composed once and waits out of sight from then on. */
    internal var ready by mutableStateOf(false)
        private set
    private var onGoes: (() -> Unit)? = null

    /** It says something; false from the moment it begins to go. */
    val isShown: Boolean get() = phase == Phase.COMING || phase == Phase.HERE

    /** It is still seen beside [place]: also on its way out. Snapshot state. */
    fun isSeenAt(place: PillPlace): Boolean = phase != Phase.AWAY && this.place === place

    /**
     * A stroke runs. What the pill said before is taken away at once, and until it ends nothing
     * fades or grows. Set it when the stroke begins and when it has ended.
     */
    var still = false
        set(value) {
            if (field == value) return
            field = value
            if (value) hide() else together()
        }

    /** Makes the pill beforehand, so that showing it for the first time costs nothing while a stroke runs. */
    fun prepare() {
        ready = true
    }

    /**
     * Says [text] at [place], with [sign] in front and [more] behind it. If another [place] had
     * the pill until now, that one is told it is gone. With [widest] the pill has room for that from
     * the beginning: a number that grows with a stroke moves nothing.
     */
    fun show(text: String, place: PillPlace, sign: MeasureSign? = null, more: String? = null, widest: String? = null, form: PillForm = PillForm.WORDS) {
        val before = onGoes
        val other = this.place !== place
        val comes = phase != Phase.HERE
        onGoes = null
        this.text = text
        this.form = form
        this.sign = sign
        this.more = more
        this.place = place
        this.widest = widest
        resting = 0
        ready = true
        phase = when {
            still -> Phase.HERE
            isShown -> phase
            else -> Phase.COMING
        }
        // where the number stands is known when the pill has been laid out ([numberAt])
        if (still && widest != null && comes) isApart = beside != null else writeBeside()
        if (other) before?.invoke()
    }

    /** The pill lies on [layout], whose px are those of the canvas. */
    internal fun lies(layout: LayoutCoordinates) {
        host = layout
    }

    /** The place of the number in the pill is [at] now. */
    internal fun numberAt(at: LayoutCoordinates) {
        val host = host?.takeIf { it.isAttached } ?: return
        val corner = host.localPositionOf(at, Offset.Zero)
        number.set(corner.x.roundToInt(), corner.y.roundToInt(), corner.x.roundToInt() + at.size.width, corner.y.roundToInt() + at.size.height)
        writeBeside()
    }

    /** Shows the number beside Compose, if it stands there; in the pill when that is not possible. */
    private fun writeBeside() {
        if (isApart && phase == Phase.HERE && beside?.draw(number) != true) isApart = false
    }

    /** Draws the number beside Compose, in px of the canvas. */
    internal fun writeNumber(canvas: android.graphics.Canvas) {
        val type = type ?: return
        canvas.save()
        canvas.translate(number.left.toFloat(), number.top.toFloat())
        type.of(form).write(Canvas(canvas), text, number.width().toFloat())
        canvas.restore()
    }

    /** From now on the number is written in the pill again. */
    private fun together() {
        if (!isApart) return
        isApart = false
        beside?.hide()
    }

    /**
     * Nothing is held any more: the pill stays for a moment to be read, then it goes. [onGoes] is
     * called once when it begins to go, for whatever reason, so that marks which belong to it go
     * with it; not when the same place shows it again before.
     */
    fun letGo(onGoes: (() -> Unit)? = null) {
        if (!isShown) {
            onGoes?.invoke()
            return
        }
        this.onGoes = onGoes
        resting = ++letGoes
    }

    /** It goes now. */
    fun hide() {
        together()
        if (!isShown) {
            if (still) phase = Phase.AWAY
            return
        }
        val told = onGoes
        onGoes = null
        resting = 0
        phase = if (still) Phase.AWAY else Phase.GOING
        told?.invoke()
    }

    /** It is no longer seen. */
    internal fun gone() {
        if (phase == Phase.GOING) phase = Phase.AWAY
    }

    internal companion object {
        /** Time to read it after it was let go; the same without animations. */
        const val STAY_MS = 900L
    }
}

/**
 * The layer the pill lies on. It has to lie exactly over the canvas (its px are those of the
 * canvas view) and above the page, below menus. It takes no touches: pen and fingers go through
 * the pill to what is under it. For that its siblings must include the canvas; do not wrap it.
 *
 * @param obstacles what the pill must not cover: the pills at the top, the toolbar, a keyboard, in px
 *   of this layout. Read whenever the pill is placed: keep it in snapshot state.
 * @param insets the edges of the window that belong to the system
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MeasurePillHost(
    state: MeasurePillState,
    obstacles: () -> List<Rect>,
    modifier: Modifier = Modifier,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    if (!state.ready) return
    val motion = MaterialTheme.motionScheme
    val here = remember(state) { Animatable(0f) }
    val size = remember(state) { Animatable(FLOATS_FROM) }
    // nothing here is composed when the pill comes, moves or goes: that also happens while a stroke runs
    LaunchedEffect(state) {
        snapshotFlow { state.phase }.collectLatest { phase ->
            when (phase) {
                MeasurePillState.Phase.COMING -> coroutineScope {
                    launch { here.animateTo(1f, motion.defaultEffectsSpec()) }
                    size.animateTo(1f, motion.fastSpatialSpec())
                }
                MeasurePillState.Phase.GOING -> {
                    coroutineScope {
                        launch { here.animateTo(0f, motion.fastEffectsSpec()) }
                        launch { size.animateTo(FLOATS_FROM, motion.fastEffectsSpec()) }
                    }
                    state.gone()
                }
                MeasurePillState.Phase.HERE -> {
                    here.snapTo(1f)
                    size.snapTo(1f)
                }
                MeasurePillState.Phase.AWAY -> {
                    here.snapTo(0f)
                    size.snapTo(FLOATS_FROM)
                }
            }
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.resting }.collectLatest { resting ->
            if (resting == 0) return@collectLatest
            delay(MeasurePillState.STAY_MS)
            // it may have been taken up again since the last frame
            if (state.resting == resting) state.hide()
        }
    }
    Layout(
        content = {
            Box(
                Modifier.graphicsLayer {
                    // there at once, with its text: not one frame later, when the values have followed
                    val phase = state.phase
                    alpha = if (phase == MeasurePillState.Phase.HERE) 1f else here.value.coerceIn(0f, 1f)
                    scaleX = if (phase == MeasurePillState.Phase.HERE || phase == MeasurePillState.Phase.AWAY) 1f else size.value
                    scaleY = scaleX
                    // room for the shadow: while it fades, everything outside of the layer is cut off
                }.padding(FloatingShadowReach),
            ) { MeasurePill(state) }
        },
        modifier = modifier.fillMaxSize().onPlaced(state::lies).then(LetsTouchesThrough).clearAndSetSemantics { },
    ) { measurables, constraints ->
        val pill = measurables.single().measure(Constraints())
        val room = FloatingShadowReach.roundToPx()
        layout(constraints.maxWidth, constraints.maxHeight) {
            val place = state.place
            if (place == null || state.phase == MeasurePillState.Phase.AWAY) {
                // it stays composed, but nothing on the canvas lies under it
                pill.place(-2 * pill.width, -2 * pill.height)
            } else {
                val window = Rect(
                    insets.getLeft(this@Layout, layoutDirection).toFloat(),
                    insets.getTop(this@Layout).toFloat(),
                    (constraints.maxWidth - insets.getRight(this@Layout, layoutDirection)).toFloat(),
                    (constraints.maxHeight - insets.getBottom(this@Layout)).toFloat(),
                )
                val at = place.at(IntSize(pill.width - 2 * room, pill.height - 2 * room), PillRoom(window, obstacles(), this@Layout))
                pill.place(at.x.roundToInt() - room, at.y.roundToInt() - room)
            }
        }
    }
}

/**
 * Where a pill may lie: [window], and [clear] px away from its edges and from the [obstacles]. All
 * of it in px of the canvas; [density] is for places that keep a distance of their own.
 */
internal class PillRoom(val window: Rect, val obstacles: List<Rect>, val density: Density) {
    val clear: Float = with(density) { PillClearance.toPx() }

    /**
     * How far a pill of [size] with its middle at ([x], [y]) has to go along the direction
     * ([dx], [dy]) (length 1) until it is clear, the shortest way of both; 0 when it is clear
     * already, NaN when that direction does not help.
     */
    fun slide(x: Float, y: Float, dx: Float, dy: Float, size: IntSize): Float {
        val hw = size.width / 2f
        val hh = size.height / 2f
        // the way on which it is inside the window
        val fromX = cross(x, dx, window.left + clear + hw, window.right - clear - hw)
        val fromY = cross(y, dy, window.top + clear + hh, window.bottom - clear - hh)
        val lo = max(fromX.start, fromY.start)
        val hi = min(fromX.endInclusive, fromY.endInclusive)
        if (lo > hi) return Float.NaN
        var best = Float.NaN
        fun offer(t: Float) {
            if (t < lo - ROUNDING || t > hi + ROUNDING) return
            if (!best.isNaN() && abs(best) <= abs(t)) return
            for (o in obstacles) {
                val way = blocked(o, x, y, dx, dy, hw, hh)
                if (t > way.start + ROUNDING && t < way.endInclusive - ROUNDING) return
            }
            best = t
        }
        offer(0f.coerceIn(lo, hi))
        for (o in obstacles) {
            val way = blocked(o, x, y, dx, dy, hw, hh)
            if (way.start <= way.endInclusive) {
                offer(way.start)
                offer(way.endInclusive)
            }
        }
        return best
    }

    /** The part of the way on which the pill is too close to [o]. */
    private fun blocked(o: Rect, x: Float, y: Float, dx: Float, dy: Float, hw: Float, hh: Float): ClosedFloatingPointRange<Float> {
        val a = cross(x, dx, o.left - clear - hw, o.right + clear + hw)
        val b = cross(y, dy, o.top - clear - hh, o.bottom + clear + hh)
        return max(a.start, b.start)..min(a.endInclusive, b.endInclusive)
    }

    /** For which t `at + t * step` lies between [from] and [to]. */
    private fun cross(at: Float, step: Float, from: Float, to: Float): ClosedFloatingPointRange<Float> {
        if (from > to) return NOWHERE
        if (abs(step) < STANDS) return if (at >= from - ROUNDING && at <= to + ROUNDING) EVERYWHERE else NOWHERE
        val a = (from - at) / step
        val b = (to - at) / step
        return min(a, b)..max(a, b)
    }

    private companion object {
        /** px that do not count. */
        const val ROUNDING = 0.01f

        /** A direction with less than this in it does not move along that axis. */
        const val STANDS = 1e-4f
        val EVERYWHERE = -Float.MAX_VALUE..Float.MAX_VALUE
        val NOWHERE = Float.MAX_VALUE..-Float.MAX_VALUE
    }
}

/**
 * Where the pill stands. Asked while it is laid out, with its size, so the numbers in it may
 * become longer. A place keeps what it stands beside in snapshot state: when that changes, the
 * pill is placed again without anybody asking for it, and nothing happens when it does not.
 * Each thing that speaks has one place of its own and keeps it.
 */
@Stable
internal fun interface PillPlace {
    /** The top left corner of a pill of [size] (px) in [room]. */
    fun at(size: IntSize, room: PillRoom): Offset
}

/** A side of a held thing. Never below it: the hand lies there. */
internal enum class PillSide { ABOVE, RIGHT, LEFT }

/** Beside a point that is held, [distance] px from it to the nearest edge of the pill; see [pillBeside]. */
@Stable
internal class PlaceBeside(side: PillSide, distance: Float) : PillPlace {
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var side by mutableStateOf(side)
    var distance by mutableFloatStateOf(distance)

    override fun at(size: IntSize, room: PillRoom): Offset = pillBeside(x, y, side, distance, size, room)
}

/**
 * With its middle at a point; where it is not clear there it slides along a line through it, the
 * edge of the set square for instance. ([dx], [dy]) is the direction of that line, of length 1.
 */
@Stable
internal class PlaceAlong : PillPlace {
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var dx by mutableFloatStateOf(1f)
    var dy by mutableFloatStateOf(0f)

    override fun at(size: IntSize, room: PillRoom): Offset = pillAlong(x, y, dx, dy, size, room)
}

/**
 * Above something that lies on the page and is not to be covered, over the point that is held: the hand
 * lies on it or below it. The pill moves only sideways, along with the point. Where the chrome is in the
 * way up there it stands right below that; is the point too near then, it steps aside.
 *
 * Which of these it is is decided for the first [at] after [begin] and stays until the next one.
 */
@Stable
internal class PlaceAbove : PillPlace {
    /** The point that is held. */
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)

    /** The upper edge of what it stands above, and its sides. */
    var top by mutableFloatStateOf(0f)
    var left by mutableFloatStateOf(0f)
    var right by mutableFloatStateOf(0f)

    private enum class Stand { ABOVE, BELOW_CHROME, ASIDE }

    private var stand: Stand? = null

    /** Whether it steps aside to the right. */
    private var toRight = true

    /** A finger comes down: the place is looked for anew. */
    fun begin() {
        stand = null
    }

    override fun at(size: IntSize, room: PillRoom): Offset {
        val w = room.window
        val hw = size.width / 2f
        val hh = size.height / 2f
        val gap = with(room.density) { ABOVE_GAP.toPx() }
        val near = with(room.density) { ABOVE_NEAR.toPx() }
        val aside = with(room.density) { ABOVE_ASIDE.toPx() }
        // what lies at the upper edge of the window pushes the pill down, everything else to the side
        val (above, beside) = room.obstacles.partition { it.bottom < w.center.y }
        val chrome = above.filter { it.left < right + hw && it.right > left - hw }.maxOfOrNull { it.bottom } ?: w.top
        val lowest = max(chrome, w.top) + gap + hh
        val free = PillRoom(Rect(w.left, -FAR, w.right, FAR), beside, room.density)
        fun slide(x: Float, y: Float): Float = free.slide(x, y, 1f, 0f, size).let { if (it.isNaN()) insideWindow(x, y, size, room).x + hw else x + it }
        val chosen = stand ?: when {
            top - gap - hh >= lowest -> Stand.ABOVE
            abs(lowest - y) >= near -> Stand.BELOW_CHROME
            else -> Stand.ASIDE
        }.also {
            stand = it
            toRight = slide(x + aside, lowest) >= x + aside - 1f
        }
        val away = when (chosen) {
            Stand.ABOVE -> 0f
            Stand.ASIDE -> aside
            // the point has come up to it meanwhile: it gives way bit by bit
            Stand.BELOW_CHROME -> aside * ((near - abs(lowest - y)) / (near - hh)).coerceIn(0f, 1f)
        }
        val cy = if (chosen == Stand.ABOVE) top - gap - hh else lowest
        return Offset(slide(if (toRight) x + away else x - away, cy) - hw, cy - hh)
    }

    private companion object {
        /** px, farther than any window reaches: up and down it stands where it is put. */
        const val FAR = 1e6f
    }
}

/**
 * The top left corner of a pill of [size] beside the held point ([x], [y]): on [side], centred on
 * the point, its nearest edge [distance] px away. Where something is in the way it slides along
 * the point as long as the point is still beside it, otherwise it takes another side: right, left,
 * above. It never comes closer to the point and never lies below it. A pill that is wanted above
 * goes [distance] farther aside before it comes down: there are the numbers of an axis.
 */
internal fun pillBeside(x: Float, y: Float, side: PillSide, distance: Float, size: IntSize, room: PillRoom): Offset {
    var shortest = Float.MAX_VALUE
    var best = Offset.Unspecified
    // the side that was asked for first, then the others
    for (i in -1 until OTHER_SIDES.size) {
        val s = if (i < 0) side else OTHER_SIDES[i]
        if (i >= 0 && s == side) continue
        val upright = s == PillSide.ABOVE
        val cx = when (s) {
            PillSide.ABOVE -> x
            PillSide.RIGHT -> x + distance + size.width / 2f
            PillSide.LEFT -> x - distance - size.width / 2f
        }
        val cy = if (upright) y - distance - size.height / 2f else y
        val way = room.slide(cx, cy, if (upright) 1f else 0f, if (upright) 0f else 1f, size)
        if (way.isNaN()) continue
        val corner = Offset(cx + (if (upright) way else 0f) - size.width / 2f, cy + (if (upright) 0f else way) - size.height / 2f)
        if (abs(way) <= (if (upright) size.width else size.height) / 2f + (if (upright && i < 0) distance else 0f)) return corner
        if (abs(way) < shortest) {
            shortest = abs(way)
            best = corner
        }
    }
    return if (best == Offset.Unspecified) insideWindow(x, y - distance - size.height / 2f, size, room) else best
}

/** The top left corner of a pill of [size] with its middle on the line through ([x], [y]), as near to that point as it is clear. */
internal fun pillAlong(x: Float, y: Float, dx: Float, dy: Float, size: IntSize, room: PillRoom): Offset {
    val way = room.slide(x, y, dx, dy, size)
    if (!way.isNaN()) return Offset(x + way * dx - size.width / 2f, y + way * dy - size.height / 2f)
    // the whole line is out of view: at the edge of the window, beside what lies there
    val corner = insideWindow(x, y, size, room)
    val aside = room.slide(corner.x + size.width / 2f, corner.y + size.height / 2f, 1f, 0f, size)
    return if (aside.isNaN()) corner else Offset(corner.x + aside, corner.y)
}

/** The corner of a pill with its middle as near to ([x], [y]) as the window allows. */
private fun insideWindow(x: Float, y: Float, size: IntSize, room: PillRoom): Offset {
    val w = room.window
    val left = w.left + room.clear
    val top = w.top + room.clear
    return Offset(
        (x - size.width / 2f).coerceIn(left, max(left, w.right - room.clear - size.width)),
        (y - size.height / 2f).coerceIn(top, max(top, w.bottom - room.clear - size.height)),
    )
}

private val OTHER_SIDES = arrayOf(PillSide.RIGHT, PillSide.LEFT, PillSide.ABOVE)

/**
 * [value] as the pill writes it: at most [decimals] digits behind the decimal sign of [locale], at
 * least [always] of them, and a real minus. "−3", "6,0" (one, always), "0,54".
 */
internal fun measureNumber(value: Double, decimals: Int, always: Int = 0, locale: Locale = Locale.getDefault()): String {
    var ten = 1L
    repeat(decimals) { ten *= 10 }
    val n = (abs(value) * ten).roundToLong()
    val s = StringBuilder()
    if (value < 0 && n != 0L) s.append(MINUS)
    s.append(n / ten)
    val behind = (n % ten).toString().padStart(decimals, '0').take(decimals)
    val digits = max(always, behind.trimEnd('0').length)
    if (digits > 0) s.append(DecimalFormatSymbols.getInstance(locale).decimalSeparator).append(behind, 0, digits)
    return s.toString()
}

private const val MINUS = '\u2212'

/** Lets what lies under the pill receive every touch, as if it were not there. */
private data object LetsTouchesThrough : ModifierNodeElement<TouchesThroughNode>() {
    override fun create() = TouchesThroughNode()
    override fun update(node: TouchesThroughNode) = Unit
    override fun InspectorInfo.inspectableProperties() {
        name = "letsTouchesThrough"
    }
}

private class TouchesThroughNode : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
    override fun onCancelPointerInput() = Unit
    override fun sharePointerInputWithSiblings() = true
}

/** As high as the page pill. */
private val PillHeight = 44.dp
private val PillMinWidth = 64.dp
private val PillPadding = 16.dp
private val SignGap = 6.dp
private val SignStroke = 1.6.dp

/** What stays free between the pill and the edges of the window, the pills at the top, the toolbar and a keyboard. */
private val PillClearance = 12.dp

/** From the lower edge of a [PlaceAbove] to what it stands above, and from the chrome to its upper one. */
private val ABOVE_GAP = 8.dp

/** Nearer than this, middle to middle, it would lie on the point: then it stands [ABOVE_ASIDE] beside it. */
private val ABOVE_NEAR = 58.dp
private val ABOVE_ASIDE = 96.dp

/** From the middle of a held handle to the nearest edge of the pill, in dp. */
internal const val PILL_FROM_HANDLE_DP = 36f
