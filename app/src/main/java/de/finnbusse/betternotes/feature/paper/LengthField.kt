package de.finnbusse.betternotes.feature.paper

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Lengths
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.repeatOnHold
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.rememberHaptics

private val FieldHeight = 48.dp

/** Corners of controls that belong together: round outside, almost straight where they meet. */
private fun joined(first: Boolean, last: Boolean): Shape {
    val start = if (first) 16.dp else 4.dp
    val end = if (last) 16.dp else 4.dp
    return RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end)
}

/** What is wrong with [text] as a length inside of [range], or null: it is one. */
@Composable
private fun problemWith(length: Float?, range: ClosedFloatingPointRange<Float>): String? {
    val locale = LocalConfiguration.current.locales[0]
    return when {
        length == null -> stringResource(R.string.paper_number_in_mm)
        length > range.endInclusive && !Lengths.same(length, range.endInclusive) -> stringResource(R.string.paper_at_most, Lengths.millimetres(range.endInclusive, locale))
        length < range.start && !Lengths.same(length, range.start) -> stringResource(R.string.paper_at_least, Lengths.millimetres(range.start, locale))
        else -> null
    }
}

/** Label above a group of controls with what is wrong with them at the end of its line. */
@Composable
internal fun ProblemLabel(text: String, problem: String?, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    FieldLabel(text, Modifier.alignByBaseline())
    if (problem != null) {
        Text(
            problem,
            Modifier.alignByBaseline().padding(start = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
    }
}

/** A length with a step less before it and one more behind it: both go on while they are held. */
@Composable
internal fun SteppedLength(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    usual: Float,
    onChange: (Float) -> Unit,
    onProblem: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current by rememberUpdatedState(value)
    val less = !Lengths.same(value, range.start) && value > range.start
    val more = !Lengths.same(value, range.endInclusive) && value < range.endInclusive
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = FieldHeight), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        StepButton(R.drawable.ms_remove, stringResource(R.string.paper_smaller), less, joined(first = true, last = false)) { onChange(LengthSteps.next(current, usual, up = false, range)) }
        LengthInput(label, value, range, onChange, onProblem, joined(first = false, last = false), Modifier.weight(1f))
        StepButton(R.drawable.ms_add, stringResource(R.string.paper_larger), more, joined(first = false, last = true)) { onChange(LengthSteps.next(current, usual, up = true, range)) }
    }
}

@Composable
private fun StepButton(@DrawableRes icon: Int, label: String, enabled: Boolean, shape: Shape, onStep: () -> Unit) {
    val haptics = rememberHaptics()
    val focus = LocalFocusManager.current
    Box(
        Modifier
            .width(56.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(BnTheme.card)
            .repeatOnHold(enabled) {
                focus.clearFocus()
                onStep()
            }
            .clickable(enabled = enabled, role = Role.Button) {
                // What was typed is said and done; else it would go on standing there.
                focus.clearFocus()
                haptics.tick()
                onStep()
            }
            .semantics { contentDescription = label },
        Alignment.Center,
    ) {
        BnIcon(icon, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
    }
}

/** Two lengths that belong together, each with its name before it. */
@Composable
internal fun SheetSize(
    width: Float,
    height: Float,
    range: ClosedFloatingPointRange<Float>,
    onWidth: (Float) -> Unit,
    onHeight: (Float) -> Unit,
    onProblem: (String?) -> Unit,
    modifier: Modifier = Modifier,
) = Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = FieldHeight), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
    LengthInput(stringResource(R.string.paper_width), width, range, onWidth, onProblem, joined(first = true, last = false), Modifier.weight(1f), named = true)
    LengthInput(stringResource(R.string.paper_height), height, range, onHeight, onProblem, joined(first = false, last = true), Modifier.weight(1f), named = true)
}

/**
 * A length to type, in millimetres unless another unit follows. What is a length inside of [range] counts at
 * once; anything else is said through [onProblem], and the last good one stays. [named]: it is the side
 * of a sheet, and its [label] is seen too.
 */
@Composable
private fun LengthInput(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    onProblem: (String?) -> Unit,
    shape: Shape,
    modifier: Modifier,
    named: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val shown = if (named) sideInMillimetres(value, locale) else Lengths.millimetres(value, locale)
    var focused by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf(TextFieldValue(shown)) }
    val problem = if (focused) problemWith(Lengths.parse(typed.text), range) else null
    val tell by rememberUpdatedState(onProblem)
    LaunchedEffect(problem) { tell(problem) }
    // One frame later than the tap, which puts the cursor where it landed.
    LaunchedEffect(focused) { if (focused) typed = TextFieldValue(shown, TextRange(0, shown.length)) }
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val style = MaterialTheme.typography.titleSmall
    Row(
        modifier
            .fillMaxHeight()
            .clip(shape)
            .background(if (focused) BnTheme.cardSelected else BnTheme.card)
            // The whole field takes the tap; the field itself is only as wide as its number.
            .pointerInput(focus) { detectTapGestures { focus.requestFocus() } }
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (named) Text(label, Modifier.padding(end = 8.dp).clearAndSetSemantics {}, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        val unit = stringResource(R.string.paper_spoken_mm, label)
        BasicTextField(
            value = if (focused) typed else TextFieldValue(shown),
            onValueChange = { next ->
                typed = next
                val length = Lengths.parse(next.text)
                // At its ends the range is met by what one reads.
                val inside = length?.takeIf { it in range || Lengths.same(it, range.start) || Lengths.same(it, range.endInclusive) }?.coerceIn(range)
                if (focused && inside != null && !Lengths.same(inside, value)) onChange(inside)
            },
            modifier = Modifier
                .width(IntrinsicSize.Min)
                .widthIn(min = 12.dp)
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = unit
                    if (problem != null) error(problem)
                },
            singleLine = true,
            textStyle = style.copy(color = scheme.onSurface),
            cursorBrush = SolidColor(scheme.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { manager.clearFocus() }),
        )
        Text(stringResource(R.string.paper_unit), Modifier.padding(start = 4.dp).clearAndSetSemantics {}, color = scheme.onSurfaceVariant, style = style, maxLines = 1)
    }
}

