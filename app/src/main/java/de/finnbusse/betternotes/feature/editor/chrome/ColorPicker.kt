package de.finnbusse.betternotes.feature.editor.chrome

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.DisabledAlpha
import de.finnbusse.betternotes.core.ui.theme.BnTheme

/**
 * The one colour swatch of the app: a dot with a 1dp ring (so dark inks read on dark chrome), and a
 * wider, neutral ring that springs in around the selected one. An [editable] selected swatch shows
 * a small pencil – tapping it again opens the colour picker. A row of them begins [swatchInset]
 * before its label.
 */
@Composable
internal fun ColorSwatch(
    color: Int,
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    dotSize: Dp = 22.dp,
    width: Dp = 40.dp,
    height: Dp = 44.dp,
    editable: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    /** The line around the dot; colours as light or as dark as what they lie on need another one. */
    edge: Color = MaterialTheme.colorScheme.outlineVariant,
) {
    val ring by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "swatchRing",
    )
    val selectedRingColor = MaterialTheme.colorScheme.outline
    Box(
        modifier
            .size(width, height)
            .semantics {
                role = Role.RadioButton
                this.selected = selected
                contentDescription = label
            }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = 20.dp),
                enabled = enabled,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(width, height)) {
            val radius = dotSize.toPx() / 2f
            drawCircle(if (enabled) Color(color) else Color(color).copy(alpha = DisabledAlpha), radius)
            drawCircle(edge, radius - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
            if (ring > 0.01f) {
                drawCircle(
                    color = selectedRingColor.copy(alpha = ring.coerceIn(0f, 1f)),
                    radius = radius + 1.dp.toPx() + 2.5.dp.toPx() * ring,
                    style = Stroke(2.dp.toPx()),
                )
            }
        }
        if (selected && editable) {
            BnIcon(R.drawable.ms_edit_fill, null, Modifier.size(12.dp), Color(contrastOn(color)))
        }
    }
}

/** The room around a [dot] in a target of [width]: by so much a row of swatches begins before its label, and the first dot stands on its edge. */
internal fun swatchInset(dot: Dp, width: Dp): Dp = (width - dot) / 2

/** Widens the element by [amount] on both sides, so it runs under the parent's padding to its edges; [vertical] of its height is above and below what it takes of the room. */
internal fun Modifier.bleed(amount: Dp, vertical: Dp = 0.dp): Modifier = if (amount <= 0.dp && vertical <= 0.dp) this else layout { measurable, constraints ->
    if (!constraints.hasBoundedWidth) return@layout measurable.measure(constraints).let { layout(it.width, it.height) { it.place(0, 0) } }
    val extra = amount.coerceAtLeast(0.dp).roundToPx() * 2
    val over = vertical.coerceAtLeast(0.dp).roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra))
    layout(placeable.width - extra, (placeable.height - over * 2).coerceAtLeast(0)) { placeable.place(-extra / 2, -over) }
}

/**
 * HSV colour picker: saturation/value square, hue slider, hex field and recently used colours.
 * Changes are reported live through [onColorChange] (always opaque ARGB).
 */
@Composable
internal fun ColorPicker(
    color: Int,
    onColorChange: (Int) -> Unit,
    recentColors: List<Int>,
    modifier: Modifier = Modifier,
) {
    // Keeps hue and saturation stable while the colour passes through black, white or gray.
    var hsv by remember { mutableStateOf(argbToHsv(color)) }
    if (hsvToArgb(hsv) != (color or (0xFF shl 24))) hsv = argbToHsv(color)
    val haptics = rememberChromeHaptics()

    fun update(next: Hsv) {
        hsv = next
        onColorChange(hsvToArgb(next))
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SaturationValuePanel(hsv = hsv, onChange = ::update)
        HueSlider(hue = hsv.hue, onChange = { update(hsv.copy(hue = it)) })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color(color))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            )
            Spacer(Modifier.width(12.dp))
            HexField(color = color, onColorChange = onColorChange, modifier = Modifier.weight(1f))
        }
        if (recentColors.isNotEmpty()) {
            Column(Modifier.padding(top = 8.dp)) {
                SectionLabel(stringResource(R.string.editor_color_recent))
                Spacer(Modifier.height(4.dp))
                val scroll = rememberScrollState()
                Row(Modifier.bleed(swatchInset(22.dp, 44.dp)).fadingEdges(scroll).horizontalScroll(scroll)) {
                    recentColors.take(8).forEach { recent ->
                        ColorSwatch(
                            color = recent,
                            selected = false,
                            onClick = {
                                haptics.tick()
                                onColorChange(recent)
                            },
                            label = stringResource(R.string.editor_color_value, colorToHex(recent)),
                            width = 44.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SaturationValuePanel(hsv: Hsv, onChange: (Hsv) -> Unit) {
    val current by rememberUpdatedState(hsv)
    val currentOnChange by rememberUpdatedState(onChange)
    val description = stringResource(R.string.editor_color_shade)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(168.dp)
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                fun report(position: Offset) {
                    val s = (position.x / size.width).coerceIn(0f, 1f)
                    val v = 1f - (position.y / size.height).coerceIn(0f, 1f)
                    currentOnChange(current.copy(saturation = s, value = v))
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    report(down.position)
                    drag(down.id) { change ->
                        change.consume()
                        report(change.position)
                    }
                }
            },
    ) {
        val pure = Color(hsvToArgb(Hsv(hsv.hue, 1f, 1f)))
        val corner = CornerRadius(20.dp.toPx())
        drawRoundRect(Brush.horizontalGradient(listOf(Color.White, pure)), cornerRadius = corner)
        drawRoundRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)), cornerRadius = corner)
        // At the edge it lies over it, whole, as the one of the hue does.
        val centre = Offset(hsv.saturation * size.width, (1f - hsv.value) * size.height)
        drawThumb(centre, Color(hsvToArgb(hsv)), 11.dp.toPx())
    }
}

@Composable
private fun HueSlider(hue: Float, onChange: (Float) -> Unit) {
    val currentOnChange by rememberUpdatedState(onChange)
    val description = stringResource(R.string.editor_color_hue)
    val hues = remember { (0..6).map { Color(hsvToArgb(Hsv(it * 60f, 1f, 1f))) } }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                val inset = 14.dp.toPx()
                fun report(position: Offset) {
                    val fraction = ((position.x - inset) / (size.width - 2 * inset)).coerceIn(0f, 1f)
                    currentOnChange(fraction * 359.9f)
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    report(down.position)
                    drag(down.id) { change ->
                        change.consume()
                        report(change.position)
                    }
                }
            },
    ) {
        val trackHeight = 16.dp.toPx()
        val inset = 14.dp.toPx()
        drawRoundRect(
            brush = Brush.horizontalGradient(hues, startX = inset, endX = size.width - inset),
            topLeft = Offset(inset - trackHeight / 2f, (size.height - trackHeight) / 2f),
            size = Size(size.width - 2 * inset + trackHeight, trackHeight),
            cornerRadius = CornerRadius(trackHeight / 2f),
        )
        val x = inset + (hue / 360f) * (size.width - 2 * inset)
        drawThumb(Offset(x, size.height / 2f), Color(hsvToArgb(Hsv(hue, 1f, 1f))), 12.dp.toPx())
    }
}

private fun DrawScope.drawThumb(centre: Offset, fill: Color, radius: Float) {
    drawCircle(Color.Black.copy(alpha = 0.18f), radius + 1.dp.toPx(), centre)
    drawCircle(Color.White, radius, centre)
    drawCircle(fill, radius - 3.dp.toPx(), centre)
}

@Composable
private fun HexField(color: Int, onColorChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(colorToHex(color)) }
    if (!focused && text != colorToHex(color)) text = colorToHex(color)
    val focusManager = LocalFocusManager.current
    val description = stringResource(R.string.editor_color_hex)
    Row(
        modifier
            .height(48.dp)
            .clip(CircleShape)
            .background(ChromeDefaults.wellColor)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("#", style = BnTheme.type.numeral.copy(fontSize = 16.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        BasicTextField(
            value = text,
            onValueChange = { input ->
                val clean = input.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }.take(6)
                text = clean
                if (clean.length == 6) parseHexColor(clean)?.let(onColorChange)
            },
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = description },
            singleLine = true,
            textStyle = BnTheme.type.numeral.copy(
                fontSize = 16.sp,
                letterSpacing = 1.sp,
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        )
    }
}
