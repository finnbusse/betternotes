package de.finnbusse.betternotes.feature.library.components

import android.content.res.Resources
import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.ui.HandleFootReach
import de.finnbusse.betternotes.core.ui.LeavingSheetLetsTouchesThrough
import de.finnbusse.betternotes.core.ui.LocalSheetLeave
import de.finnbusse.betternotes.core.ui.SheetHandle
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnConfirmDialog
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnTextField
import de.finnbusse.betternotes.core.ui.components.BnTextInputDialog
import de.finnbusse.betternotes.core.ui.components.EmptyState
import de.finnbusse.betternotes.core.ui.components.FieldPlaceholder
import de.finnbusse.betternotes.core.ui.heldSheet
import de.finnbusse.betternotes.core.ui.intoHandleFoot
import de.finnbusse.betternotes.core.ui.layoutBy
import de.finnbusse.betternotes.core.ui.rememberLeavingSheetState
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.ColorSwatch
import de.finnbusse.betternotes.feature.editor.chrome.MenuRow
import de.finnbusse.betternotes.feature.editor.chrome.MenuTile
import de.finnbusse.betternotes.feature.editor.chrome.withLetters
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
    /**
     * How many px the pane reaches beyond what is laid out in it; negative when it cuts that off.
     * Not 0 only while the navigation column opens or closes: read it while measuring or placing.
     */
    val paneAhead: () -> Int = { 0 },
    /** The most that [paneAhead] can be. */
    val overhang: Dp = 0.dp,
    /** How many px more there are for what is laid out in the pane than with the navigation column open. */
    val spare: () -> Int = { 0 },
) {
    val compact: Boolean get() = widthClass == WidthClass.COMPACT

    /** Horizontal padding of content inside the pane. */
    val contentPadding: Dp get() = if (compact) 16.dp else 32.dp

    /** Distance between the top of the pane and its first line. */
    val topPadding: Dp get() = if (compact) 12.dp else 24.dp

    /** Free under the first line of the pane, also when the list below it is scrolled. */
    val headerGap: Dp get() = 8.dp

    /** Height of a [PaneHeaderRow] with one line: where the list below it begins, and ends when it is scrolled. */
    val headerHeight: Dp get() = topPadding + HeaderLine + headerGap

    /** Smallest width of a card; Start and the notes lay out the same grid. */
    val cardWidth: Dp get() = if (compact) 150.dp else 200.dp
}

/** Space between the cards of the library. */
val CardGap: Dp = 12.dp

/** Height of the first line of a pane, that of its buttons. */
private val HeaderLine = 48.dp

val LocalShellChrome = staticCompositionLocalOf { ShellChrome() }

/** Lays the content of the pane out once, for where the pane's end comes to rest. */
fun Modifier.laidOutAhead(chrome: ShellChrome): Modifier = widened(Reach.CONTENT, chrome)

/**
 * Something as wide as the pane, up to where the pane ends right now, but no wider than [max]: what
 * stands at its end stays there, and what stands in the middle does not leave it.
 */
fun Modifier.toPaneEnd(chrome: ShellChrome, max: Dp = Dp.Infinity): Modifier = widened(Reach.PANE_END, chrome, max)

/**
 * A text as wide as it is with the navigation column open, but no wider than [max]: when the column
 * opens or closes, its lines stay as they are and nothing under it has to move.
 */
fun Modifier.withLinesThatStay(chrome: ShellChrome, max: Dp = Dp.Infinity): Modifier = widened(Reach.LINES, chrome, max)

/** Something that stands at the end of the pane by itself and stays there. */
fun Modifier.atPaneEnd(chrome: ShellChrome): Modifier = layoutBy("atPaneEnd", chrome) { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { placeable.placeRelativeWithLayer(chrome.paneAhead(), 0) }
}

/**
 * A list cuts off what reaches beyond its side. This one goes on by [ShellChrome.overhang] there,
 * beyond the end of the pane, so that its rows can reach [toPaneEnd]; its content padding has to
 * take that back.
 */
fun Modifier.overhanging(chrome: ShellChrome): Modifier = widened(Reach.OVERHANG, chrome)

/** How many px something is wider than its place. */
private enum class Reach(val by: Density.(ShellChrome) -> Int) {
    CONTENT({ -it.paneAhead() }),
    PANE_END({ it.paneAhead() }),
    LINES({ -it.spare() }),
    OVERHANG({ it.overhang.roundToPx() }),
}

/** Wider than its place by [reach]; the place stays what it is. */
private fun Modifier.widened(reach: Reach, chrome: ShellChrome, max: Dp = Dp.Infinity): Modifier = layoutBy(reach, chrome, max) { measurable, constraints ->
    val most = if (max == Dp.Infinity) Int.MAX_VALUE else max.roundToPx()
    val width = (constraints.maxWidth + reach.by(this, chrome)).coerceIn(0, most)
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(0, 0) }
}

// ---------------------------------------------------------------------------------------------
// Words
// ---------------------------------------------------------------------------------------------

/** "Vor 5 Min.", "Gestern", "12. Nov.", as a line begins with it – [then] relative to the shell's clock. */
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

/** Label of the filter that shows only [type]; null = everything. */
@StringRes
fun filterLabel(type: DocumentType?): Int = when (type) {
    null -> R.string.library_filter_all
    DocumentType.NOTEBOOK -> R.string.library_filter_notebooks
    DocumentType.WHITEBOARD -> R.string.library_filter_whiteboards
    DocumentType.PDF -> R.string.library_filter_pdfs
}

/** Names in the order of the user's language: umlauts where they belong, case ignored, 2 before 10. */
@Composable
fun rememberNameOrder(): Comparator<String> = ScreenNameOrder.of(LocalConfiguration.current.locales[0])

/** The one order all that is on the screen shares: making it takes longer than a shelf takes to be sorted. For the main thread. */
private object ScreenNameOrder {
    private var last: Pair<Locale, Comparator<String>>? = null

    fun of(locale: Locale): Comparator<String> =
        last?.takeIf { it.first == locale }?.second ?: nameOrder(locale).also { last = locale to it }
}

fun nameOrder(locale: Locale): Comparator<String> {
    val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    (collator as? RuleBasedCollator)?.numericCollation = true
    return Comparator { a, b -> collator.compare(a, b) }
}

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
    val settings by LocalAppContainer.current.settings.settings.collectAsStateWithLifecycle()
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
        title = if (title != null) ({ PaneTitle(title) }) else null,
    )
}

@Composable
fun PaneTitle(title: String) = Text(
    title,
    style = MaterialTheme.typography.headlineSmallEmphasized,
    color = MaterialTheme.colorScheme.onSurface,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
)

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
    Row(
        modifier
            .toPaneEnd(chrome)
            .padding(top = chrome.topPadding, bottom = chrome.headerGap)
            .padding(horizontal = chrome.contentPadding)
            .heightIn(min = HeaderLine),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (navigation != null) {
            navigation()
            Spacer(Modifier.width(12.dp))
        } else if (openDrawer != null) {
            HeaderButton(R.drawable.ic_menu_short, stringResource(R.string.library_nav_open), openDrawer)
            Spacer(Modifier.width(12.dp))
        }
        Box(Modifier.weight(1f)) { title?.invoke() }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** Text link at the end of a heading or a header: its words end where the content under it ends. */
@Composable
fun QuietLink(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = modifier.offset(x = 12.dp).heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) { Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
}

/** A quiet action under a text or a list: its icon or words, not the room around them, stand on their edge. */
@Composable
fun ActionBelow(label: String, onClick: () -> Unit, @DrawableRes icon: Int? = null, color: Color = MaterialTheme.colorScheme.primary) {
    TextButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.offset(x = -ActionInset),
        colors = ButtonDefaults.textButtonColors(contentColor = color),
        contentPadding = PaddingValues(horizontal = ActionInset),
    ) {
        if (icon != null) {
            BnIcon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label)
    }
}

private val ActionInset = 16.dp

/** The middle of what a pane has left under its header; what is said there stands at the same place on every screen. */
@Composable
fun PaneMiddle(modifier: Modifier = Modifier.fillMaxSize().padding(bottom = PaneMiddleFoot), content: @Composable BoxScope.() -> Unit) =
    Box(Modifier.toPaneEnd(LocalShellChrome.current).then(modifier), contentAlignment = Alignment.Center, content = content)

/** By how much the free room below the middle is taller than the one above it: a little higher looks centred. */
internal val PaneMiddleFoot = 64.dp

/** [EmptyState] in the [PaneMiddle]: there is nothing to show, why, and what one can do. */
@Composable
fun PaneEmptyState(
    @DrawableRes icon: Int,
    title: String,
    message: String,
    modifier: Modifier = Modifier.fillMaxSize().padding(bottom = PaneMiddleFoot),
    action: (@Composable () -> Unit)? = null,
) = PaneMiddle(modifier) { EmptyState(icon, title, message, action = action) }

/**
 * Round button of a pane's header (menu, back, search, options), 48dp on a quiet card tone, the
 * same on every screen. [joinsStart] and [joinsEnd] flatten that side so that neighbours read as
 * one control; [open] shows that its menu is open.
 */
@Composable
fun HeaderButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    joinsStart: Boolean = false,
    joinsEnd: Boolean = false,
    open: Boolean = false,
) {
    val round = 24.dp
    val flat = 6.dp
    val pressed = RoundedCornerShape(14.dp)
    val shape = if (open) {
        CircleShape
    } else {
        RoundedCornerShape(
            topStart = if (joinsStart) flat else round,
            bottomStart = if (joinsStart) flat else round,
            topEnd = if (joinsEnd) flat else round,
            bottomEnd = if (joinsEnd) flat else round,
        )
    }
    val container by animateColorAsState(
        if (open) BnTheme.cardSelected else BnTheme.card,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "headerButton",
    )
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        FilledIconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(shape, pressed),
            modifier = modifier.size(48.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = container, contentColor = MaterialTheme.colorScheme.onSurface),
        ) {
            BnIcon(icon, label, Modifier.size(22.dp))
        }
    }
}

/**
 * The top right corner of start, notes and favourites: search and, joined to it, the options of
 * what is shown. [menu] draws them, anchored to the second button.
 */
@Composable
fun SearchAndOptions(onSearch: () -> Unit, modifier: Modifier = Modifier, menu: @Composable (expanded: Boolean, dismiss: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        HeaderButton(R.drawable.ms_search, stringResource(R.string.library_nav_search), onSearch, joinsEnd = true)
        Box {
            HeaderButton(R.drawable.ms_more_vert, stringResource(R.string.library_options), { open = true }, joinsStart = true, open = open)
            menu(open) { open = false }
        }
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

/** The user-assignable colours as small dots; the selected one gets a ring. */
@Composable
fun PaletteSwatches(selected: Int?, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    FlowRow(modifier.offset(x = -SwatchInset), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

/** By how much a row of [Swatch]es begins before its label, so that the first colour, not the room around it, stands on its edge. */
internal val SwatchInset = 10.dp

/** One colour of the library in a 44dp target: the swatch of the app, a [SwatchInset] of room around its dot. */
@Composable
fun Swatch(color: Color, selected: Boolean, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, width: Dp = 44.dp, height: Dp = 44.dp) =
    ColorSwatch(color.toArgb(), selected, onClick, label, modifier, dotSize = 24.dp, width = width, height = height, enabled = enabled)

/** How far the mark of something [rememberChosen] is there: a ring around a colour, a tick in its disc. */
@Stable
class Chosen internal constructor(internal val size: State<Float>, internal val ink: State<Float>) {
    /** It hides what is under it. */
    internal val covers: Boolean get() = ink.value == 1f
}

@Composable
fun rememberChosen(chosen: Boolean): Chosen {
    val motion = MaterialTheme.motionScheme
    val size = animateFloatAsState(if (chosen) 1f else 0.4f, motion.fastSpatialSpec(), label = "chosen size")
    val ink = animateFloatAsState(if (chosen) 1f else 0f, motion.fastEffectsSpec(), label = "chosen ink")
    return remember(size, ink) { Chosen(size, ink) }
}

/** The mark springs in where the choice falls, and fades where it was. */
fun Modifier.chosen(chosen: Chosen): Modifier = graphicsLayer {
    scaleX = chosen.size.value
    scaleY = chosen.size.value
    alpha = chosen.ink.value
}

/** A 10dp mark in a user-chosen colour (tags, covers). */
@Composable
fun ColorDot(color: Color, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    Box(modifier.size(size).background(color, CircleShape))
}

// ---------------------------------------------------------------------------------------------
// Menus
// ---------------------------------------------------------------------------------------------

/**
 * Anchored menu with the look of the editor's popovers: tiles ([MenuTile]) for what one reaches
 * for often, grouped rows for the rest. Use [LibraryMenu] when rows are all there is.
 */
@Composable
fun LibraryPopover(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 312.dp,
    offset: DpOffset = DpOffset(0.dp, 4.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = modifier,
        offset = offset,
        shape = RoundedCornerShape(28.dp),
        containerColor = BnTheme.floating,
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
        // The edge of everything that floats (see [BnFloatingSurface]): without it a menu melts into the dark cards under it.
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (BnTheme.isDark) 0.7f else 0.55f)),
    ) {
        // Above and below, the menu itself brings the same 8dp.
        Column(Modifier.width(width.withLetters()).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** A [LibraryPopover] of one group of [LibraryMenuItem]s. */
@Composable
fun LibraryMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 256.dp,
    offset: DpOffset = DpOffset(0.dp, 4.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    LibraryPopover(expanded, onDismiss, modifier, width, offset) { BnListGroup(content = content) }
}

@Composable
fun LibraryMenuItem(
    label: String,
    @DrawableRes icon: Int?,
    onClick: () -> Unit,
    destructive: Boolean = false,
    enabled: Boolean = true,
) {
    MenuRow(label, icon = icon, onClick = onClick, destructive = destructive, enabled = enabled)
}

/** One of several choices of which exactly one holds, in a [BnListGroup]. */
@Composable
fun LibraryMenuChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    MenuRow(
        label,
        modifier = Modifier.semantics {
            this.selected = selected
            role = Role.RadioButton
        },
        selected = selected,
        onClick = onClick,
        trailing = { ChoiceTick(selected) },
    )
}

/** One of several choices that each hold or not, with its [mark] in the place of an icon. */
@Composable
fun LibraryMenuToggle(label: String, on: Boolean, onClick: () -> Unit, mark: @Composable () -> Unit) {
    MenuRow(
        label,
        modifier = Modifier.semantics {
            toggleableState = ToggleableState(on)
            role = Role.Checkbox
        },
        selected = on,
        onClick = onClick,
        trailing = { ChoiceTick(on) },
        leading = mark,
    )
}

/** Its room is always there: a name does not break anew for being chosen. */
@Composable
private fun ChoiceTick(there: Boolean) = Box(Modifier.size(20.dp)) {
    if (there) BnIcon(R.drawable.ms_check, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurface)
}

// ---------------------------------------------------------------------------------------------
// Sheets and dialogs
// ---------------------------------------------------------------------------------------------

/**
 * Bottom sheet in the app's look: pane-coloured, large radius, serif headline, IME aware. In a
 * [SheetHost] it slides out by itself when it is closed.
 * With [toTheEdge] the content reaches the lower edge of the screen: a list that scrolls there
 * keeps [LibrarySheetPadding] and the navigation bar free at its own end. [onBack] is the way from
 * a level of the sheet to the one above it. However much is in it, its handle stays below the
 * status bar; what has no room then scrolls (see [sheetScroll]).
 */
@Composable
fun LibrarySheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissible: Boolean = true,
    state: SheetState = rememberLeavingSheetState(dismissible, onLeave = onDismiss),
    toTheEdge: Boolean = false,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val leave = LocalSheetLeave.current
    ModalBottomSheet(
        // Material says so once the sheet is gone; in a host it was closed when it started to go.
        onDismissRequest = { if (dismissible && leave?.leaving != true) onDismiss() },
        modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(top = 8.dp).then(modifier).heldSheet(),
        sheetState = state,
        sheetGesturesEnabled = dismissible,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = BnTheme.pane,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { SheetHandle() },
        contentWindowInsets = { WindowInsets(0) },
    ) {
        LeavingSheetLetsTouchesThrough()
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(if (toTheEdge) WindowInsets.ime else WindowInsets.navigationBars.union(WindowInsets.ime))
                .intoHandleFoot()
                .animateContentSize(MaterialTheme.motionScheme.slowEffectsSpec())
                .padding(horizontal = LibrarySheetPadding)
                .padding(top = HandleFootReach, bottom = if (toTheEdge) 0.dp else 24.dp),
        ) {
            BackHandler(enabled = onBack != null && dismissible) { onBack?.invoke() }
            StepContent(SheetTitle(title, onBack != null), depth = { if (it.deeper) 1 else 0 }) { shown ->
                Row {
                    if (shown.deeper) {
                        // Its arrow stands where the content begins, level with the capitals of the first line, and the line is no higher for it.
                        val capitals = with(LocalDensity.current) { (BnTheme.type.headlineSerif.fontSize * CAPITALS).roundToPx() }
                        Box(
                            Modifier.alignBy { capitals / 2 }.layout { measurable, constraints ->
                                val button = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                                layout(button.width - 4.dp.roundToPx(), 0) { button.place(-16.dp.roundToPx(), -button.height / 2) }
                            },
                        ) {
                            BnIconButton(R.drawable.ms_arrow_back, stringResource(R.string.action_back), { onBack?.invoke() }, enabled = dismissible)
                        }
                    }
                    Text(shown.text, Modifier.alignByBaseline(), style = BnTheme.type.headlineSerif, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            Spacer(Modifier.size(16.dp))
            content()
        }
    }
}

/** How high the capitals of the serif are, as a part of its size. */
private const val CAPITALS = 0.7f

private data class SheetTitle(val text: String, val deeper: Boolean)

/** Scrolls what the sheet has no room for, and lets it go softly at its foot for as long as there is more of it. */
@Composable
fun Modifier.sheetScroll(state: ScrollState = rememberScrollState()): Modifier {
    val ground = BnTheme.pane
    return drawWithContent {
        drawContent()
        val fade = 24.dp.toPx()
        val more = ((state.maxValue - state.value) / fade).coerceIn(0f, 1f)
        if (more > 0f) {
            // What scrolls sideways in it reaches over its edges to those of the sheet.
            val bleed = LibrarySheetPadding.toPx()
            drawRect(
                Brush.verticalGradient(listOf(ground.copy(alpha = 0f), ground), startY = size.height - fade, endY = size.height),
                topLeft = Offset(-bleed, size.height - fade),
                size = Size(size.width + 2 * bleed, fade),
                alpha = more,
            )
        }
    }.verticalScroll(state)
}

/** [value] for as long as the sheet is open; one that is on its way out goes on showing what it showed last. */
@Composable
fun <T> asLongAsOpen(value: T): T {
    val last = remember { arrayOf<Any?>(value) }
    if (LocalSheetLeave.current?.leaving != true) last[0] = value
    @Suppress("UNCHECKED_CAST")
    return last[0] as T
}

/** Horizontal padding of [LibrarySheet] content. */
val LibrarySheetPadding = 24.dp

/** Quiet label above a group of controls inside a sheet. */
@Composable
fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 12.dp, bottom = 6.dp),
    )
}

/** Borderless text field on a card-toned pill (see [BnTextField]). */
@Composable
fun LibraryTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    onDone: (() -> Unit)? = null,
) = BnTextField(value, onValueChange, modifier, placeholder, onDone)

/** The field of every search. As tall as the buttons of a header (a plain `TextField` is taller), which keeps its height with it. */
@Composable
fun LibrarySearchField(query: String, onQuery: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, onSearch: () -> Unit = {}) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val style = MaterialTheme.typography.titleMedium
    BasicTextField(
        value = query,
        onValueChange = onQuery,
        modifier = modifier.height(48.dp),
        singleLine = true,
        textStyle = style.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        interactionSource = interaction,
    ) { field ->
        TextFieldDefaults.DecorationBox(
            value = query,
            innerTextField = field,
            enabled = true,
            singleLine = true,
            visualTransformation = VisualTransformation.None,
            interactionSource = interaction,
            placeholder = { FieldPlaceholder(placeholder, style) },
            leadingIcon = { BnIcon(R.drawable.ms_search, null, Modifier.padding(start = 4.dp).size(22.dp)) },
            trailingIcon = if (query.isNotEmpty()) {
                { BnIconButton(R.drawable.ms_close, stringResource(R.string.search_clear), { onQuery("") }) }
            } else {
                null
            },
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = BnTheme.card,
                unfocusedContainerColor = BnTheme.card,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                focusedLeadingIconColor = scheme.onSurface,
                unfocusedLeadingIconColor = scheme.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/**
 * The field for the name of something new, with a [suggestion] in it. Nothing opens the keyboard
 * by itself, it would cover the choices below; but whoever taps the field can type at once: the
 * suggestion is then selected as a whole.
 */
@Composable
fun SuggestedNameField(value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit, suggestion: String, onDone: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // One frame later than the tap, which puts the cursor where it landed.
    LaunchedEffect(focused) {
        if (focused && value.text == suggestion) onValueChange(value.copy(selection = TextRange(0, value.text.length)))
    }
    LibraryTextField(value, onValueChange, Modifier.onFocusChanged { focused = it.isFocused }, placeholder = suggestion, onDone = onDone)
}

/** Remembers the text of a [SuggestedNameField]. */
@Composable
fun rememberSuggestedName(suggestion: String): MutableState<TextFieldValue> =
    remember(suggestion) { mutableStateOf(TextFieldValue(suggestion, TextRange(suggestion.length))) }

/** Short text input (names, titles). The field is focused and its content selected (see [BnTextInputDialog]). */
@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    placeholder: String? = null,
    allowEmpty: Boolean = false,
    problem: @Composable (String) -> String? = { null },
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) = BnTextInputDialog(title, initial, confirmLabel, onDismiss, onConfirm, placeholder, allowEmpty, problem, extra)

/** Confirmation for something that cannot be undone (see [BnConfirmDialog]). */
@Composable
fun ConfirmDialog(
    title: String,
    message: String?,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = true,
) = BnConfirmDialog(title, message, confirmLabel, onDismiss, onConfirm, destructive)

// ---------------------------------------------------------------------------------------------
// Short lists
// ---------------------------------------------------------------------------------------------

/** A group of a few rows, not lazy. One that goes closes its gap, one that comes opens it. */
@Composable
fun <T> ShortListGroup(items: List<T>, key: (T) -> Any, modifier: Modifier = Modifier, row: @Composable (T) -> Unit) {
    val motion = MaterialTheme.motionScheme
    val rows = remember { ShortListRows<T>() }.follow(items, key)
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).layout { measurable, constraints ->
            // Every row brings the gap below it; after the last one there is none.
            val placeable = measurable.measure(constraints)
            layout(placeable.width, (placeable.height - RowGap.roundToPx()).coerceAtLeast(0)) { placeable.place(0, 0) }
        },
    ) {
        for (shown in rows) key(shown.key) {
            AnimatedVisibility(
                shown.visible,
                enter = expandVertically(motion.slowEffectsSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.slowEffectsSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Box(Modifier.padding(bottom = RowGap)) { row(shown.item) }
            }
        }
    }
}

/** Between the rows of a group, as in `BnListGroup`. */
private val RowGap = 2.dp

/** The rows of a [ShortListGroup]: those there are, and in their old places those that are going. */
internal class ShortListRows<T> {
    class Row<T>(val key: Any, item: T, there: Boolean) {
        var item by mutableStateOf(item)
        val visible = MutableTransitionState(there)
        val gone get() = visible.isIdle && !visible.currentState
    }

    private var rows: List<Row<T>>? = null

    fun follow(items: List<T>, key: (T) -> Any): List<Row<T>> {
        val before = rows.orEmpty().filterNot { it.gone && !it.visible.targetState }
        val known = before.associateBy { it.key }
        val next = items.mapTo(ArrayList()) { item ->
            (known[key(item)]?.also { if (it.item != item) it.item = item } ?: Row(key(item), item, there = rows == null)).also { it.visible.targetState = true }
        }
        val staying = next.mapTo(HashSet()) { it.key }
        before.forEachIndexed { i, row ->
            if (row.key in staying) return@forEachIndexed
            row.visible.targetState = false
            next.add(if (i == 0) 0 else next.indexOf(before[i - 1]) + 1, row)
        }
        return next.also { rows = it }
    }
}
