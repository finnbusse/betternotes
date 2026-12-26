package de.finnbusse.betternotes.feature.editor.chrome

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.core.model.Tool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The disc of ink behind the active tool. There is one for all of them: when another tool is tapped
 * it glides there from wherever it is, and an icon it covers on its way is seen light on ink exactly
 * as far as it is covered. A tool chosen in any other way (the button of the pen, the end of read
 * mode) has it at once.
 *
 * It knows its distance to the button of the active tool, not a place: so it stays with the tools
 * when they move. Where everything is just now is only asked while drawing.
 */
@Stable
internal class InkDisc(private val scope: CoroutineScope) {
    private var pill: LayoutCoordinates? = null
    private val buttons = arrayOfNulls<LayoutCoordinates>(Tool.entries.size)

    /** How far each button is pressed in, 0..1. */
    private val pressed = arrayOfNulls<State<Float>>(Tool.entries.size)
    private var active by mutableStateOf<Tool?>(null)
    private var tapped: Tool? = null

    /** The way from the button of the [active] tool to the disc. */
    private var away by mutableStateOf(Animatable(Offset.Zero, Offset.VectorConverter))
    private var glide: Job? = null

    /** The side it came from: on the other one it only swings, and not far. */
    private var start = Offset.Zero
    private var mostSwing = 0f

    /** Half the size of a button as it is seen; what takes the touches is larger. */
    private var radius = 0f
    private val cover = Path()

    fun onTapped(tool: Tool) {
        tapped = tool
    }

    /** From now on [tool] is the active one; [mostSwing] is how far the disc may swing beyond its button. */
    fun show(tool: Tool, spring: AnimationSpec<Offset>, mostSwing: Float) {
        this.mostSwing = mostSwing
        if (tool == active) return
        val from = centre
        val to = middleOf(tool)
        val velocity = away.velocity
        glide?.cancel()
        start = if (tapped == tool && from != null && to != null) from - to else Offset.Zero
        tapped = null
        active = tool
        away = Animatable(start, Offset.VectorConverter)
        if (start != Offset.Zero) {
            glide = scope.launch(start = CoroutineStart.UNDISPATCHED) { away.animateTo(Offset.Zero, spring, velocity) }
        }
    }

    /** The middle of the button of [tool] in the pill, wherever that is just now. */
    private fun middleOf(tool: Tool): Offset? {
        val button = buttons[tool.ordinal]?.takeIf { it.isAttached } ?: return null
        val pill = pill?.takeIf { it.isAttached } ?: return null
        return pill.localPositionOf(button, Offset(button.size.width / 2f, button.size.height / 2f))
    }

    private val centre: Offset?
        get() {
            val (x, y) = away.value
            return active?.let(::middleOf)?.plus(Offset(swinging(x, start.x), swinging(y, start.y)))
        }

    private fun swinging(away: Float, start: Float) = if (away * start < 0f) away.coerceIn(-mostSwing, mostSwing) else away

    /** Draws the disc under the tools of the pill; a pressed button makes it as angular as itself. */
    fun DrawScope.drawDisc(color: Color, angular: Float) {
        val centre = centre ?: return
        val corner = lerp(radius, angular, active?.let { pressed[it.ordinal] }?.value ?: 0f).coerceIn(0f, radius)
        drawRoundRect(color, centre - Offset(radius, radius), Size(radius * 2f, radius * 2f), CornerRadius(corner))
    }

    /** From the button of the active tool to [icon], whatever the pill does with both. */
    fun apart(icon: LayoutCoordinates): Offset {
        val pill = pill?.takeIf { it.isAttached } ?: return Offset.Unspecified
        val button = active?.let(::middleOf) ?: return Offset.Unspecified
        return pill.localPositionOf(icon) - button
    }

    /** Draws an icon at the place of [icon]: [filled] and [light] where the disc covers it, [outlined] and [dark] elsewhere. */
    fun DrawScope.drawIcon(icon: LayoutCoordinates?, outlined: Painter, filled: Painter, dark: Color, light: Color) {
        val pill = pill
        val centre = centre
        val disc = if (icon?.isAttached == true && pill?.isAttached == true && centre != null) icon.localPositionOf(pill, centre) else Offset.Infinite
        val apart = (disc - size.center).getDistance()
        when {
            apart < 1f -> draw(filled, light)
            apart >= radius + size.maxDimension * 0.71f || apart.isNaN() -> draw(outlined, dark)
            else -> {
                cover.rewind()
                cover.addOval(Rect(disc, radius))
                clipPath(cover, ClipOp.Difference) { draw(outlined, dark) }
                clipPath(cover) { draw(filled, light) }
            }
        }
    }

    private fun DrawScope.draw(icon: Painter, tint: Color) = with(icon) { draw(size, colorFilter = ColorFilter.tint(tint)) }

    fun onPill(place: LayoutCoordinates) {
        pill = place
    }

    fun onButton(tool: Tool, place: LayoutCoordinates, size: Float) {
        buttons[tool.ordinal] = place
        radius = size / 2f
    }

    fun onPress(tool: Tool, press: State<Float>) {
        pressed[tool.ordinal] = press
    }
}

/** The disc of a pill of tools of which [tool] is active. */
@Composable
internal fun rememberInkDisc(tool: Tool): InkDisc {
    val scope = rememberCoroutineScope()
    val disc = remember { InkDisc(scope) }
    val spring = MaterialTheme.motionScheme.defaultSpatialSpec<Offset>()
    val mostSwing = with(LocalDensity.current) { 4.dp.toPx() }
    SideEffect { disc.show(tool, spring, mostSwing) }
    return disc
}

/** Put this on what holds the tools; [disc] lies under everything in it. */
@Composable
internal fun Modifier.inkDisc(disc: InkDisc): Modifier {
    val ink = MaterialTheme.colorScheme.primary
    val angular = MaterialTheme.shapes.small.topStart
    return onPlaced(disc::onPill).drawBehind { with(disc) { drawDisc(ink, angular.toPx(size, this@drawBehind)) } }
}

/** Button of [tool] in a pill with one [disc] for all of them; else like `BnIconButton`. [selected] is what a screen reader hears of the disc. */
@Composable
internal fun ToolButton(
    tool: Tool,
    disc: InkDisc,
    @DrawableRes icon: Int,
    @DrawableRes selectedIcon: Int,
    label: String,
    onClick: () -> Unit,
    size: Dp,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    SideEffect { disc.onPress(tool, press) }
    val seen = with(LocalDensity.current) { size.toPx() }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier.size(size).semantics { this.selected = selected }.onPlaced { disc.onButton(tool, it, seen) },
            interactionSource = interaction,
        ) {
            val outlined = painterResource(icon)
            val filled = painterResource(selectedIcon)
            val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
            // How much of the icon the disc covers changes as well when the tools move against each other (the pill unfolds).
            var apart by remember { mutableStateOf(Offset.Unspecified) }
            Spacer(
                Modifier
                    .size(22.dp)
                    .semantics {
                        contentDescription = label
                        role = Role.Image
                    }
                    .onPlaced { place[0] = it }
                    .onGloballyPositioned { apart = disc.apart(it) }
                    .drawBehind {
                        apart
                        with(disc) { drawIcon(place[0], outlined, filled, scheme.onSurface, scheme.onPrimary) }
                    },
            )
        }
    }
}
