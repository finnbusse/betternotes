package de.finnbusse.betternotes.feature.library.components

import android.content.res.Resources
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.LibraryLogic
import de.finnbusse.betternotes.feature.library.RelativeTime
import de.finnbusse.betternotes.feature.library.WidthClass
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Source of "now" for greetings and relative dates; replaced by a fixed clock in tests. */
val LocalLibraryClock = staticCompositionLocalOf<Clock> { Clock.systemDefaultZone() }

/** Current time in epoch ms, refreshed by the shell twice a minute so relative dates stay true. */
val LocalNow = compositionLocalOf { 0L }

/** What a screen needs to know about the shell around it. */
@Immutable
data class ShellChrome(
    val widthClass: WidthClass = WidthClass.EXPANDED,
    /** Opens the navigation drawer; non-null only on compact windows. */
    val openDrawer: (() -> Unit)? = null,
) {
    val compact: Boolean get() = widthClass == WidthClass.COMPACT

    /** Horizontal padding of content inside the pane. */
    val contentPadding: Dp get() = if (compact) 16.dp else 32.dp

    /** Distance between the top of the pane and its first line. */
    val topPadding: Dp get() = if (compact) 12.dp else 24.dp
}

val LocalShellChrome = staticCompositionLocalOf { ShellChrome() }

// ---------------------------------------------------------------------------------------------
// Words
// ---------------------------------------------------------------------------------------------

/** "vor 5 Min.", "Gestern", "12. Nov." – [then] relative to the shell's clock. */
@Composable
fun relativeTime(then: Long): String {
    val now = LocalNow.current
    val zone = LocalLibraryClock.current.zone
    val resources = LocalContext.current.resources
    return remember(then, now, zone, resources) { formatRelativeTime(resources, LibraryLogic.relativeTime(then, now, zone), zone) }
}

fun formatRelativeTime(resources: Resources, time: RelativeTime, zone: ZoneId = ZoneId.systemDefault()): String = when (time) {
    RelativeTime.JustNow -> resources.getString(R.string.library_time_now)
    is RelativeTime.Minutes -> resources.getString(R.string.library_time_minutes, time.count)
    is RelativeTime.Hours -> resources.getString(R.string.library_time_hours, time.count)
    RelativeTime.Yesterday -> resources.getString(R.string.library_time_yesterday)
    is RelativeTime.Days -> resources.getQuantityString(R.plurals.library_time_days, time.count, time.count)
    is RelativeTime.Date -> {
        val locale = resources.configuration.locales[0] ?: Locale.getDefault()
        val pattern = DateFormat.getBestDateTimePattern(locale, if (time.sameYear) "dMMM" else "dMMMy")
        DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochMilli(time.epochMillis).atZone(zone))
    }
}

@Composable
fun typeLabel(type: DocumentType): String = stringResource(
    when (type) {
        DocumentType.NOTEBOOK -> R.string.type_notebook
        DocumentType.WHITEBOARD -> R.string.type_whiteboard
        DocumentType.PDF -> R.string.type_pdf
    },
)

@DrawableRes
fun typeIcon(type: DocumentType): Int = when (type) {
    DocumentType.NOTEBOOK -> R.drawable.ms_book
    DocumentType.WHITEBOARD -> R.drawable.ms_draw_abstract
    DocumentType.PDF -> R.drawable.ms_picture_as_pdf
}

// ---------------------------------------------------------------------------------------------
// Haptics
// ---------------------------------------------------------------------------------------------

/** Haptic feedback that honours the "Haptik" setting. */
class Haptics internal constructor(private val perform: (HapticFeedbackType) -> Unit) {
    fun toggle(on: Boolean) = perform(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
    fun tick() = perform(HapticFeedbackType.SegmentTick)
    fun longPress() = perform(HapticFeedbackType.LongPress)
    fun confirm() = perform(HapticFeedbackType.Confirm)
}

@Composable
fun rememberHaptics(): Haptics {
    val feedback = LocalHapticFeedback.current
    val settings by LocalAppContainer.current.settings.settings.collectAsState()
    val enabled = settings.hapticFeedback
    return remember(feedback, enabled) { Haptics { if (enabled) feedback.performHapticFeedback(it) } }
}

// ---------------------------------------------------------------------------------------------
// Pane header
// ---------------------------------------------------------------------------------------------

/**
 * Title row at the top of a section. On compact windows it starts with the button that opens
 * the navigation drawer. [title] may be null (Start shows its greeting instead).
 */
@Composable
fun PaneHeader(
    title: String?,
    modifier: Modifier = Modifier,
    navigation: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    PaneHeaderRow(
        modifier = modifier,
        navigation = navigation,
        actions = actions,
        title = if (title != null) {
            {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            null
        },
    )
}

/** [PaneHeader] with free title content (the notes browser puts its breadcrumb there). */
@Composable
fun PaneHeaderRow(
    modifier: Modifier = Modifier,
    navigation: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    title: (@Composable () -> Unit)?,
) {
    val chrome = LocalShellChrome.current
    val openDrawer = chrome.openDrawer
    val leading = navigation != null || openDrawer != null
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = chrome.topPadding)
            .padding(start = if (leading) chrome.contentPadding - 12.dp else chrome.contentPadding, end = chrome.contentPadding - 10.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (navigation != null) {
            navigation()
            Spacer(Modifier.width(4.dp))
        } else if (openDrawer != null) {
            BnIconButton(R.drawable.ms_menu, stringResource(R.string.library_nav_open), openDrawer)
            Spacer(Modifier.width(4.dp))
        }
        Box(Modifier.weight(1f)) { title?.invoke() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp), content = actions)
    }
}

// ---------------------------------------------------------------------------------------------
// Colour swatches
// ---------------------------------------------------------------------------------------------

/**
 * Palette index of the neutral colour (graphite). New documents and folders start with it, and a
 * neutral cover shows no coloured mark at all – colour only appears once the user picks one.
 */
const val NEUTRAL_COLOR = 9

/** The user-assignable colours as small dots; the selected one gets an ink ring. */
@Composable
fun PaletteSwatches(selected: Int?, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(BnPalette.size) { index ->
            Swatch(
                color = BnPalette.tone(index).accent,
                selected = selected == index,
                label = stringResource(R.string.library_color_n, index + 1),
                onClick = {
                    haptics.tick()
                    onSelect(index)
                },
            )
        }
    }
}

/** One colour dot in a 44dp target. Always carries a hairline ring so any colour reads on any chrome. */
@Composable
fun Swatch(color: Color, selected: Boolean, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(36.dp).border(2.dp, scheme.primary, CircleShape))
        Box(
            Modifier
                .size(24.dp)
                .background(if (enabled) color else color.copy(alpha = 0.35f), CircleShape)
                .border(1.dp, scheme.outlineVariant, CircleShape),
        )
    }
}

/** A 10dp mark in a user-chosen colour (tags, covers). */
@Composable
fun ColorDot(color: Color, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    Box(modifier.size(size).background(color, CircleShape))
}

// ---------------------------------------------------------------------------------------------
// Menus
// ---------------------------------------------------------------------------------------------

/** Anchored menu in the floating style (paper-white, radius 20dp). Fill with [LibraryMenuItem]s. */
@Composable
fun LibraryMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 4.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = modifier,
        offset = offset,
        shape = RoundedCornerShape(20.dp),
        containerColor = BnTheme.floating,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
        content = content,
    )
}

@Composable
fun LibraryMenuItem(
    label: String,
    @DrawableRes icon: Int?,
    onClick: () -> Unit,
    destructive: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val color = if (destructive) scheme.error else scheme.onSurface
    DropdownMenuItem(
        text = { Text(label, style = if (selected) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge, color = color) },
        onClick = onClick,
        enabled = enabled,
        leadingIcon = if (icon != null) {
            { BnIcon(icon, null, Modifier.size(20.dp), if (destructive) scheme.error else scheme.onSurfaceVariant) }
        } else {
            null
        },
        trailingIcon = if (selected) {
            { BnIcon(R.drawable.ms_check, null, Modifier.size(18.dp), scheme.onSurface) }
        } else {
            null
        },
    )
}

// ---------------------------------------------------------------------------------------------
// Sheets and dialogs
// ---------------------------------------------------------------------------------------------

/** Bottom sheet in the app's look: pane-coloured, large radius, serif headline, IME aware. */
@Composable
fun LibrarySheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { dismissible })
    ModalBottomSheet(
        onDismissRequest = { if (dismissible) onDismiss() },
        modifier = modifier,
        sheetState = state,
        sheetGesturesEnabled = dismissible,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = BnTheme.pane,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(title, style = BnTheme.type.headlineSerif, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.size(16.dp))
            content()
        }
    }
}

/** Quiet label above a group of controls inside a sheet. */
@Composable
fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 16.dp, bottom = 6.dp),
    )
}

/** Borderless text field on a card-toned pill. */
@Composable
fun LibraryTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    onDone: (() -> Unit)? = null,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = if (placeholder != null) {
            { Text(placeholder, style = MaterialTheme.typography.bodyLarge) }
        } else {
            null
        },
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = BnTheme.card,
            unfocusedContainerColor = BnTheme.card,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
    )
}

/** Remembers a text field value with the whole [initial] text selected, ready to be replaced. */
@Composable
fun rememberSelectedText(initial: String): androidx.compose.runtime.MutableState<TextFieldValue> =
    remember(initial) { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }

/** Short text input (names, titles). The field is focused and its content selected. */
@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    placeholder: String? = null,
    allowEmpty: Boolean = false,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) {
    var value by rememberSelectedText(initial)
    val focus = remember { FocusRequester() }
    val valid = allowEmpty || value.text.isNotBlank()
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.pane,
        tonalElevation = 0.dp,
        title = { Text(title, style = BnTheme.type.headlineSerif) },
        text = {
            Column {
                LibraryTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier.focusRequester(focus),
                    placeholder = placeholder,
                    onDone = { if (valid) onConfirm(value.text.trim()) },
                )
                extra?.invoke(this)
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(value.text.trim()) }, enabled = valid, shapes = ButtonDefaults.shapes()) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Confirmation for something that cannot be undone. */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.pane,
        tonalElevation = 0.dp,
        title = { Text(title, style = BnTheme.type.headlineSerif) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shapes = ButtonDefaults.shapes(),
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_cancel)) } },
    )
}
