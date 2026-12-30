package de.finnbusse.betternotes.feature.editor.chrome

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.DisabledAlpha
import de.finnbusse.betternotes.core.ui.components.FloatingShadowReach
import de.finnbusse.betternotes.core.ui.components.coversCanvas
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shared measurements of the editor's floating chrome (see the design specimen's tool pill). */
internal object ChromeDefaults {
    /** Distance between the window edge and floating chrome. */
    val Margin = 16.dp
    val CompactMargin = 8.dp

    /** Gap between neighbouring floating surfaces. */
    val Gap = 8.dp

    /** Inner padding of pills around their 44dp buttons. */
    val PillPadding = 6.dp
    val ButtonSize = 44.dp

    /** Height of a pill holding standard buttons. */
    val PillHeight = ButtonSize + PillPadding * 2

    /** Room above the keyboard for the text bar docked there and a little air: typed text keeps clear of it. */
    val TextBarRoom = Gap + PillHeight + 16.dp

    val PopoverShape = RoundedCornerShape(28.dp)
    val CardShape = RoundedCornerShape(20.dp)

    /**
     * Neutral fill of controls inside floating chrome and sheets. In dark mode `BnTheme.card`
     * equals the floating surface, so a slightly raised tone is used there.
     */
    val wellColor: Color
        @Composable @ReadOnlyComposable get() =
            if (BnTheme.isDark) MaterialTheme.colorScheme.surfaceContainerHighest else BnTheme.card

    /** Selected state of a well. */
    val wellSelectedColor: Color
        @Composable @ReadOnlyComposable get() = BnTheme.chosen
}

/** The one separator the design allows: a hairline between groups inside the tool pill. */
@Composable
internal fun Hairline(vertical: Boolean = false) {
    val color = MaterialTheme.colorScheme.outlineVariant
    if (vertical) {
        Box(Modifier.padding(vertical = 6.dp).size(width = 24.dp, height = 1.dp).background(color))
    } else {
        Box(Modifier.padding(horizontal = 6.dp).size(width = 1.dp, height = 24.dp).background(color))
    }
}

/**
 * Icon toggle with a neutral selected state (filled icon on a quiet disc). Used where the ink
 * colour is already taken by a more important element of the same surface, e.g. mode switches
 * next to the active tool. With [text] it says what it does next to the icon.
 */
@Composable
internal fun QuietToggleButton(
    @DrawableRes icon: Int,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes selectedIcon: Int = icon,
    width: Dp = 44.dp,
    height: Dp = 44.dp,
    enabled: Boolean = true,
    text: String? = null,
) {
    // Unseen it has its own colour as well: transparent black would darken it on the way.
    val disc = animateColorAsState(
        ChromeDefaults.wellSelectedColor.copy(alpha = if (selected) 1f else 0f),
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "quietToggle",
    )
    val onDisc = Modifier.drawBehind { drawRoundRect(disc.value, cornerRadius = CornerRadius(size.minDimension / 2f)) }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        val glyph = @Composable {
            BnIcon(
                if (selected) selectedIcon else icon, label, Modifier.size(22.dp),
                MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else DisabledAlpha),
            )
        }
        Box(
            modifier
                .then(if (text == null) Modifier.size(width, height) else Modifier.height(height))
                .clip(CircleShape)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (text == null) {
                Box(Modifier.size(36.dp).alpha(if (enabled) 1f else DisabledAlpha).then(onDisc))
                glyph()
            } else {
                Row(Modifier.height(36.dp).then(onDisc).padding(start = 10.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    glyph()
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.clearAndSetSemantics {}, // [label] says it
                    )
                }
            }
        }
    }
}

/**
 * Row of a menu inside a popover (group them with `BnListGroup`): the look of `BnListRow`, with
 * tones that stay visible on the floating surface in dark mode. [leading] stands in the place of an
 * [icon] where the mark is something else, a dot of colour for instance. One that is [checked] or not
 * is a [MenuSwitch].
 */
@Composable
internal fun MenuRow(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    @DrawableRes icon: Int? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    headlineStyle: androidx.compose.ui.text.TextStyle? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    checked: Boolean? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val dim = if (enabled) 1f else DisabledAlpha
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) ChromeDefaults.wellSelectedColor else ChromeDefaults.wellColor)
            .then(
                when {
                    onClick == null -> Modifier
                    checked == null -> Modifier.clickable(enabled = enabled, onClick = onClick)
                    else -> Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = { onClick() })
                },
            )
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            val tint = if (destructive) scheme.error else if (selected) scheme.onSurface else scheme.onSurfaceVariant
            BnIcon(icon, null, Modifier.size(22.dp), tint.copy(alpha = dim))
            Spacer(Modifier.width(16.dp))
        } else if (leading != null) {
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) { leading() }
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                headline,
                style = headlineStyle ?: if (selected) MaterialTheme.typography.titleSmallEmphasized else MaterialTheme.typography.titleSmall,
                color = (if (destructive) scheme.error else scheme.onSurface).copy(alpha = dim),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (supporting != null) {
                // What a switch does is read to its end, however large the letters are; a name or a value may be cut.
                val lines = if (checked == null) 2 else Int.MAX_VALUE
                Text(supporting, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = lines, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

/** A [MenuRow] that switches something on and off: one thing to touch, with one name and one state. */
@Composable
internal fun MenuSwitch(
    headline: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    @DrawableRes icon: Int? = null,
) {
    val haptics = rememberChromeHaptics()
    MenuRow(
        headline,
        modifier,
        supporting = supporting,
        icon = icon,
        checked = checked,
        onClick = {
            haptics.toggle(!checked)
            onCheckedChange(!checked)
        },
        trailing = { Switch(checked = checked, onCheckedChange = null) },
    )
}

/**
 * Tiles of a popover beside each other, all as high as the highest: with larger letters or in another
 * language a label may take a second line.
 */
@Composable
internal fun TileRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(TileGap), content = content)
}

/** Between the tiles of a [TileRow], and between two of them. */
internal val TileGap = 8.dp

/** How wide a popover is that is this wide with letters of normal size: it grows with them, up to a third. */
@Composable
internal fun Dp.withLetters(): Dp = this * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)

/**
 * Tile of a popover: icon over a short label, for the things one reaches for often (rows are for
 * the rest). They stand in a [TileRow] of two or three.
 *
 * @param description what a screen reader says when the short [label] alone is not clear enough
 * @param selected for tiles that switch something on and off: a neutral darker tone, never ink
 * @param state what is on behind a tile that leads on: it looks chosen, and a screen reader says it
 */
@Composable
internal fun RowScope.MenuTile(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    description: String? = null,
    selected: Boolean? = null,
    @DrawableRes selectedIcon: Int = icon,
    state: String? = null,
) {
    val on = selected == true || state != null
    val fill = animateColorAsState(
        if (on) ChromeDefaults.wellSelectedColor else ChromeDefaults.wellColor,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "menuTile",
    )
    val content = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else DisabledAlpha)
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 76.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(20.dp))
            .drawBehind { drawRect(fill.value) }
            .then(
                if (selected == null) {
                    Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                } else {
                    Modifier.toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = { onClick() })
                },
            )
            .semantics {
                if (description != null) contentDescription = description
                if (state != null) stateDescription = state
            }
            .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BnIcon(if (on) selectedIcon else icon, null, Modifier.size(22.dp), content)
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            // Set a little tighter than usual: "Umbenennen" has to fit beside two others.
            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp, hyphens = Hyphens.Auto),
            color = content,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = if (description != null) Modifier.clearAndSetSemantics {} else Modifier, // [description] says it
        )
    }
}

/** Small caption above a group of controls inside popovers. */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) trailing()
    }
}

/** A full-width row with a title, optional supporting line and a switch; the whole row toggles. */
@Composable
internal fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
) {
    val haptics = rememberChromeHaptics()
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = {
                    haptics.toggle(it)
                    onCheckedChange(it)
                },
            )
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val content = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else DisabledAlpha)
        if (icon != null) {
            BnIcon(icon, null, Modifier.size(22.dp), content)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = content)
            if (supporting != null) {
                Spacer(Modifier.height(2.dp))
                Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/**
 * Repeats [onRepeat] while the element is held down (undo / redo), each time with a tick. A short
 * tap is left to the element's own click handling; after a repeat the release is swallowed so it
 * does not click again.
 */
internal fun Modifier.repeatOnHold(enabled: Boolean, onRepeat: () -> Unit): Modifier = composed {
    val haptics = rememberChromeHaptics()
    val currentOnRepeat by rememberUpdatedState(onRepeat)
    val currentEnabled by rememberUpdatedState(enabled)
    pointerInput(Unit) {
        coroutineScope {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var repeated = false
                val job = launch {
                    delay(RepeatInitialDelayMs)
                    while (currentEnabled) {
                        repeated = true
                        haptics.tick()
                        currentOnRepeat()
                        delay(RepeatIntervalMs)
                    }
                }
                val up = waitForUpOrCancellation(PointerEventPass.Initial)
                job.cancel()
                if (repeated) up?.consume()
            }
        }
    }
}

private const val RepeatInitialDelayMs = 420L
private const val RepeatIntervalMs = 110L

/** Farther (px) than any window reaches. */
private const val OutOfReach = 10_000

/**
 * What leaves takes no touches, they go to what lies under it: for fingers and pens it lies far
 * away from now on, it is only drawn where it was.
 */
internal fun Modifier.outOfReach(): Modifier = this
    .coversCanvas(FloatingShadowReach)
    .drawWithContent { translate(left = -OutOfReach.toFloat()) { this@drawWithContent.drawContent() } }
    .layout { measurable, constraints ->
        val leaving = measurable.measure(constraints)
        layout(leaving.width, leaving.height) { leaving.place(OutOfReach, 0) }
    }

/** What has gone and is kept for coming back: nobody sees it, hears of it or touches it, and it covers nothing. */
private fun Modifier.outOfSight(): Modifier = this
    .clearAndSetSemantics {}
    .layout { measurable, constraints -> measurable.measure(constraints).run { layout(width, height) {} } }

/**
 * The layer of a floating surface that comes or goes. It is larger than the surface on every side,
 * so that a surface that is not opaque yet keeps its whole soft shadow; for everyone else it has the
 * size of the surface, and [origin] is a point of the surface. [alpha] and [scale] are read by the
 * layer alone. At rest it is opaque and costs nothing but its place.
 */
internal fun Modifier.floatingLayer(origin: () -> TransformOrigin, alpha: () -> Float, scale: () -> Float): Modifier = this
    .layout { measurable, constraints ->
        val room = FloatingShadowReach.roundToPx()
        val large = measurable.measure(constraints.offset(room * 2, room * 2))
        val width = large.width - room * 2
        val height = large.height - room * 2
        layout(width, height) {
            large.placeWithLayer(-room, -room) {
                this.alpha = alpha()
                scaleX = scale()
                scaleY = scaleX
                val (x, y) = origin().let { it.pivotFractionX to it.pivotFractionY }
                transformOrigin = TransformOrigin((room + x * width) / large.width, (room + y * height) / large.height)
            }
        }
    }
    .padding(FloatingShadowReach)

/** Whether a [FloatingVisibility] is there: two that have the same place look at each other's. */
@Composable
internal fun rememberFloatingState(visible: Boolean): MutableTransitionState<Boolean> = remember { MutableTransitionState(visible) }

/** Nothing of it is seen any more, and nothing comes. */
internal val MutableTransitionState<Boolean>.isGone: Boolean get() = !currentState && !targetState

/** So large is what floats over the page when it begins to come. */
internal const val FLOATS_FROM = 0.94f
private const val COMES_BACK_MS = 120L

/**
 * Lets something that floats over the page come and go, its shadow with it: it fades and grows the
 * last bit from [origin], the corner or the edge it belongs to. While it goes it is in nobody's way.
 *
 * @param waits it gives way to the formula keyboard and will be back while that goes, where there is no time to compose
 *   it: it stays composed out of sight, and comes when the keyboard has gone a part of its way
 */
@Composable
internal fun FloatingVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    origin: Alignment = Alignment.Center,
    from: Float = FLOATS_FROM,
    comes: FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.defaultEffectsSpec(),
    state: MutableTransitionState<Boolean> = rememberFloatingState(visible),
    waits: Boolean = false,
    content: @Composable () -> Unit,
) {
    var late by remember { mutableStateOf(waits) }
    if (waits || late) LaunchedEffect(waits) {
        if (!waits) delay(COMES_BACK_MS)
        late = waits
    }
    val shown = visible && !late
    state.targetState = shown
    // Most of what may float over the page is not there most of the time.
    if (state.isGone && state.isIdle && !waits && !late) return
    // Told first: turned round half way it goes on from there, and only then it is known whether anything is seen.
    val transition = rememberTransition(state, label = "floating")
    if (state.isGone && !waits && !late) return
    val goes = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val alpha = transition.animateFloat({ if (targetState) comes else goes }, label = "alpha") { if (it) 1f else 0f }
    // It has gone as soon as it has faded: something else may be waiting for its place.
    val scale = transition.animateFloat({ if (targetState) spatial else goes }, label = "scale") { if (it) 1f else from }
    val direction = LocalLayoutDirection.current
    val pivot = remember(origin, direction) {
        val (x, y) = origin.align(IntSize.Zero, IntSize(100, 100), direction)
        TransformOrigin(x / 100f, y / 100f)
    }
    val reach = if (shown) Modifier else if (state.isGone) Modifier.outOfSight() else Modifier.outOfReach()
    Box(modifier.then(reach).floatingLayer({ pivot }, { alpha.value }, { scale.value })) { content() }
}

/** Haptic vocabulary of the chrome; silent when the user switched haptics off. */
@Stable
internal class ChromeHaptics(private val haptic: HapticFeedback, private val enabled: () -> Boolean) {
    /** Light tick: a value crossed a detent or a swatch was chosen. */
    fun tick() = perform(HapticFeedbackType.SegmentTick)

    /** A dragged surface reached a snap target. */
    fun snap() = perform(HapticFeedbackType.GestureThresholdActivate)

    fun toggle(on: Boolean) = perform(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

    fun confirm() = perform(HapticFeedbackType.Confirm)

    fun longPress() = perform(HapticFeedbackType.LongPress)

    /** It does not go on here. */
    fun reject() = perform(HapticFeedbackType.Reject)

    private fun perform(type: HapticFeedbackType) {
        if (enabled()) haptic.performHapticFeedback(type)
    }
}

@Composable
internal fun rememberChromeHaptics(): ChromeHaptics {
    val haptic = LocalHapticFeedback.current
    val settings = LocalAppContainer.current.settings
    return remember(haptic, settings) { ChromeHaptics(haptic) { settings.settings.value.hapticFeedback } }
}
