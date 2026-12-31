package de.finnbusse.betternotes.feature.paper

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.Lengths
import de.finnbusse.betternotes.core.model.OwnPaper
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.core.ui.components.BnListRow
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.ColorPicker
import de.finnbusse.betternotes.feature.editor.chrome.bleed
import de.finnbusse.betternotes.feature.editor.render.PaperGeometry
import de.finnbusse.betternotes.feature.editor.render.PaperLimits
import de.finnbusse.betternotes.feature.library.components.ActionBelow
import de.finnbusse.betternotes.feature.library.components.FieldLabel
import de.finnbusse.betternotes.feature.library.components.LibraryMenu
import de.finnbusse.betternotes.feature.library.components.LibraryMenuItem
import de.finnbusse.betternotes.feature.library.components.LibrarySheetPadding
import de.finnbusse.betternotes.feature.library.components.TextInputDialog
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.library.create.ChoiceRow
import kotlin.math.max

/** From this width on the sheet stands beside its settings. */
private val BesideFrom = 480.dp

/** So much of the settings is seen below the sheet, which gets smaller for it: down to where one sees that the colour follows. */
private val SettingsInSight = 480.dp
private val BoardSettingsInSight = 360.dp

/** Less room than this for them below the smallest sheet, and that scrolls with them. */
private val RoomForSettings = 240.dp
private val SmallestSheet = 96.dp

/**
 * All settings of a paper with the sheet itself, which stays in sight while they scroll. The one place where paper
 * is set, everywhere in the app: in a sheet, and in the narrow panel beside the pages. What does not apply is not there.
 *
 * It works on [PaperStandards] and not on a single paper: so it knows which distance, which tone and which margin
 * this user has on another pattern or on the other side, and brings them back when one returns.
 */
@Composable
internal fun PaperSettings(
    paper: PaperStandards,
    onChange: (PaperStandards) -> Unit,
    /** Leads to [OwnColour]. */
    onOwnColour: () -> Unit,
    modifier: Modifier = Modifier,
    /** The ground of a whiteboard: no margin, no format, no own paper. */
    board: Boolean = false,
    /** Whether the format can be chosen; the pages keep theirs otherwise. */
    sized: Boolean = true,
    ground: Color = BnTheme.pane,
    /** Whose paper it is: a page can have an own paper that is not in the collection any more. */
    notebook: String? = null,
    /** Offered as long as it is there: the paper is not the usual one. */
    onSaveAsUsual: (() -> Unit)? = null,
    /** Something that belongs beside the paper but is none of its qualities. */
    more: (@Composable () -> Unit)? = null,
) {
    val app = LocalAppContainer.current
    val papers by app.ownPapers.papers.collectAsStateWithLifecycle()
    val spec = paper.chosen(board)
    val own = spec.own?.let { sheet -> papers.firstOrNull { it.id == sheet.paper } }
    val tools = rememberOwnPaperTools { onChange(paper.copy(own = it)) }
    val words: @Composable (Modifier) -> Unit = { SheetWords(spec, own, tools, onSaveAsUsual, it) }
    val settings: @Composable ColumnScope.(Boolean) -> Unit = { beside ->
        Patterns(paper, onChange, papers, own, tools, board, beside)
        Qualities(paper, onChange, onOwnColour, board, sized)
        Appearing(own != null && own.sheets.size > 1) { if (own != null && spec.own != null) Sheets(own, spec.own.page, tools) }
        if (!beside) more?.invoke()
        Spacer(Modifier.height(4.dp))
    }
    val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val scroll = rememberScrollState()
        if (maxWidth >= BesideFrom) {
            val side = if (maxHeight < 360.dp) 168.dp else 200.dp
            val high = min(maxHeight * 0.6f, side * 1.5f)
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.width(side).softScroll(rememberScrollState(), ground)) {
                    SheetPicture(spec, side, high, notebook)
                    words(Modifier.padding(top = 16.dp))
                    more?.invoke()
                }
                Column(Modifier.weight(1f).softScroll(scroll, ground)) { settings(true) }
            }
        } else {
            val full = min(152.dp, min(window * 0.2f, maxWidth / 2))
            // Beside a keyboard or on a phone lying down: first it gets smaller, then it scrolls with the rest.
            val stays = maxHeight - RoomForSettings - 4.dp >= SmallestSheet
            val height = min(full, max(SmallestSheet, maxHeight - (if (board) BoardSettingsInSight else SettingsInSight) - 4.dp))
            val head: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth().heightIn(min = height), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
                    SheetPicture(spec, this@BoxWithConstraints.maxWidth / 2, height, notebook)
                    words(Modifier.weight(1f))
                }
            }
            Column {
                if (stays) {
                    head()
                    Spacer(Modifier.height(4.dp))
                }
                Column(Modifier.weight(1f, fill = false).softScroll(scroll, ground)) {
                    if (!stays) head()
                    settings(false)
                }
            }
        }
    }
}

/** [content] while [visible]: it comes and goes with its height, and nothing below it jumps. */
@Composable
private fun Appearing(visible: Boolean, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible,
        enter = expandVertically(motion.defaultEffectsSpec()) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.defaultEffectsSpec()) + fadeOut(motion.fastEffectsSpec()),
    ) { Column { content() } }
}

/** Scrolls and lets its content go softly at the edges behind which there is more of it. */
private fun Modifier.softScroll(state: ScrollState, ground: Color): Modifier = drawWithContent {
    drawContent()
    val fade = 24.dp.toPx().coerceAtMost(size.height / 3f)
    val bleed = LibrarySheetPadding.toPx()
    val wide = Size(size.width + 2 * bleed, fade)
    val clear = ground.copy(alpha = 0f)
    val above = (state.value / fade).coerceIn(0f, 1f)
    val below = ((state.maxValue - state.value) / fade).coerceIn(0f, 1f)
    if (above > 0f) drawRect(Brush.verticalGradient(listOf(ground, clear), 0f, fade), Offset(-bleed, 0f), wide, alpha = above)
    if (below > 0f) drawRect(Brush.verticalGradient(listOf(clear, ground), size.height - fade, size.height), Offset(-bleed, size.height - fade), wide, alpha = below)
}.verticalScroll(state)

// ---------------------------------------------------------------------------------------------
// The sheet and its words
// ---------------------------------------------------------------------------------------------

/** The whole sheet, as large as it can be in this room. */
@Composable
private fun SheetPicture(spec: PageSpec, maxWidth: Dp, maxHeight: Dp, notebook: String?) {
    val ratio = spec.ratio
    val fitted = min(maxWidth, maxHeight / ratio)
    val motion = MaterialTheme.motionScheme
    val width by animateDpAsState(fitted, motion.defaultEffectsSpec(), label = "sheet width")
    val height by animateDpAsState(fitted * ratio, motion.defaultEffectsSpec(), label = "sheet height")
    PaperPicture(spec, Modifier.size(width, height), sheetScale(spec, fitted, LocalDensity.current.density), strength = 1.25f, notebook = notebook)
}

@Composable
private fun SheetWords(spec: PageSpec, own: OwnPaper?, tools: OwnPaperTools, onSaveAsUsual: (() -> Unit)?, modifier: Modifier) {
    val words = rememberPaperWords()
    val haptics = rememberHaptics()
    val scheme = MaterialTheme.colorScheme
    val details = when {
        spec.own == null -> words.details(spec)
        own != null && own.sheets.size > 1 -> stringResource(R.string.paper_page_of, words.format(spec.width, spec.height), spec.own.page + 1, own.sheets.size)
        else -> words.format(spec.width, spec.height)
    }
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (spec.own != null) own?.name ?: stringResource(R.string.pdf_own_paper) else words.pattern(spec.template.pattern),
                Modifier.weight(1f, fill = false),
                color = scheme.onSurface,
                style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (own != null) OwnPaperMenu(own, tools)
        }
        if (details.isNotEmpty()) Text(details, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Appearing(onSaveAsUsual != null) {
            ActionBelow(stringResource(R.string.paper_save_as_default), {
                haptics.confirm()
                onSaveAsUsual?.invoke()
            })
        }
    }
}

@Composable
private fun OwnPaperMenu(paper: OwnPaper, tools: OwnPaperTools) {
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    Box {
        BnIconButton(R.drawable.ms_more_vert, stringResource(R.string.action_more), { open = true })
        LibraryMenu(open, { open = false }, width = 200.dp) {
            LibraryMenuItem(stringResource(R.string.action_rename), R.drawable.ms_edit, {
                open = false
                naming = true
            })
            LibraryMenuItem(stringResource(R.string.paper_remove), R.drawable.ms_delete, {
                open = false
                tools.remove(paper, chosen = true)
            })
        }
    }
    if (naming) {
        TextInputDialog(
            title = stringResource(R.string.action_rename),
            initial = paper.name,
            confirmLabel = stringResource(R.string.action_save),
            onDismiss = { naming = false },
            onConfirm = {
                naming = false
                tools.rename(paper, it)
            },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Pattern
// ---------------------------------------------------------------------------------------------

@Composable
private fun Patterns(paper: PaperStandards, onChange: (PaperStandards) -> Unit, papers: List<OwnPaper>, own: OwnPaper?, tools: OwnPaperTools, board: Boolean, beside: Boolean) {
    val spec = paper.chosen(board)
    val chosen = spec.template.pattern.takeIf { spec.own == null }
    // A whiteboard of an older version may have another one: it stays there to be seen.
    val patterns = if (board) PaperStandards.BOARDS + listOfNotNull(chosen?.takeIf { it !in PaperStandards.BOARDS }) else PaperPattern.entries
    val kept = if (board) emptyList() else papers
    // Beside the sheet it begins where that does.
    if (beside) SectionLabel(stringResource(R.string.paper_pattern)) else FieldLabel(stringResource(R.string.paper_pattern))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (board) patterns.size else listOf(8, 4, 2).firstOrNull { (maxWidth - TileGap * (it - 1)) / it >= 56.dp } ?: 2
        val width = (maxWidth - TileGap * (columns - 1)) / columns
        val high = (width * BOARD_RATIO).coerceIn(40.dp, 56.dp)
        val shape = Modifier.height(high)
        val density = LocalDensity.current.density
        // One scale for all, from what the patterns are by themselves: a change of one leaves the others as they are.
        val apart = max(3f, PaperGeometry.FADE_SCREEN_SPACING / density)
        val scale = apart / PaperPattern.entries.filter { it.hasDistance }.minOf { it.distance }
        val labels = patterns.map { stringResource(it.label) }
        val style = rememberTileWords(labels, width)
        val spokenIsometric = stringResource(R.string.paper_isometric_spoken)
        Column(verticalArrangement = Arrangement.spacedBy(TileGap)) {
            (patterns + kept).chunked(columns).forEachIndexed { row, items ->
                Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
                    items.forEachIndexed { column, item ->
                        if (item is PaperPattern) {
                            val label = labels[row * columns + column]
                            val look = paper.with(item, board).copy(margin = false).chosen(board)
                            // Its columns are what it is known by: a small sheet with a dozen lines has all of them.
                            val near = if (item == PaperPattern.CORNELL) high.value / (look.spacing * 12) else max(scale, if (item.hasDistance) apart / look.spacing else 0f)
                            PaperTile(
                                label, item == chosen, { onChange(paper.with(item, board)) }, width, style,
                                spoken = if (item == PaperPattern.ISOMETRIC) spokenIsometric else label,
                            ) { PaperPicture(look, it.then(shape), near, piece = true) }
                        } else if (item is OwnPaper) {
                            val look = (spec.own?.takeIf { it.paper == item.id } ?: item.sheet).spec()
                            PaperTile(item.name, item.id == own?.id, { onChange(paper.copy(own = item.sheet)) }, width, style, ownWord = true) {
                                PaperPicture(look, it.then(shape), piece = true)
                            }
                        }
                    }
                }
            }
        }
    }
    if (!board && tools.there) OwnPaperLine(tools)
}

/** [FieldLabel] at the upper edge of what it stands in. */
@Composable
private fun SectionLabel(text: String) = Text(
    text,
    Modifier.padding(bottom = 6.dp),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.labelMedium,
)

// ---------------------------------------------------------------------------------------------
// Margin, distance, colour, format
// ---------------------------------------------------------------------------------------------

@Composable
private fun Qualities(paper: PaperStandards, onChange: (PaperStandards) -> Unit, onOwnColour: () -> Unit, board: Boolean, sized: Boolean) {
    val spec = paper.chosen(board)
    val pattern = spec.template.pattern
    val drawn = spec.own == null
    Appearing(drawn && pattern.hasMargin && !board) {
        val haptics = rememberHaptics()
        BnListGroup(Modifier.padding(top = 8.dp)) {
            BnListRow(
                headline = stringResource(R.string.paper_margin),
                modifier = Modifier.semantics { role = Role.Switch },
                onClick = {
                    haptics.toggle(!paper.margin)
                    onChange(paper.copy(margin = !paper.margin))
                },
                trailing = { Switch(checked = paper.margin, onCheckedChange = null) },
            )
        }
    }
    // Goes on showing its last one on its way out.
    val last = remember { arrayOf(pattern) }
    if (drawn && pattern.hasDistance) last[0] = pattern
    Appearing(drawn && pattern.hasDistance) {
        // What the sheet has: on a smaller one than it was set for a distance may be less.
        val distance = if (pattern == last[0]) spec.spacing else paper.distance(last[0])
        Distance(last[0], distance, PaperLimits.distance(spec), { onChange(paper.withDistance(last[0], it)) })
    }
    Appearing(drawn) { Colour(paper, onChange, onOwnColour, board) }
    Appearing(drawn && sized && !board) { Format(paper, onChange) }
}

/** One row of the usual distances; its last place leads to any other. */
@Composable
private fun Distance(pattern: PaperPattern, value: Float, limits: ClosedFloatingPointRange<Float>?, onChange: (Float) -> Unit) {
    val words = rememberPaperWords()
    val range = limits ?: (value..value)
    // Whoever is at it stays there, also when a usual one is met on the way.
    var typing by rememberSaveable(pattern) { mutableStateOf(false) }
    var problem by remember(pattern) { mutableStateOf<String?>(null) }
    val usual = pattern.suggestions.filter { it in range || Lengths.same(it, value) }
    val met = usual.firstOrNull { Lengths.same(it, value) }.takeIf { !typing }
    val ownIsSet = met == null
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val segment = (maxWidth - 2.dp * usual.size) / (usual.size + 1)
        val measurer = rememberTextMeasurer()
        val style = MaterialTheme.typography.labelLargeEmphasized
        val long = usual.map(words::millimetres)
        val room = with(LocalDensity.current) { (segment - 12.dp).toPx() }
        val fits = remember(long, room, style) { long.all { measurer.measure(it, style, softWrap = false).size.width <= room } }
        val say = { pt: Float -> if (fits) words.millimetres(pt) else words.number(pt) }
        Column {
            val label = stringResource(pattern.distanceLabel)
            ProblemLabel(if (fits) label else stringResource(R.string.paper_in_mm, label), problem.takeIf { ownIsSet })
            ChoiceRow(
                options = usual.map { Pair<Float?, String>(it, say(it)) } + Pair(null, stringResource(pattern.ownDistanceLabel)),
                selected = met,
                onSelect = {
                    typing = it == null
                    problem = null
                    if (it != null) onChange(it)
                },
            )
            Appearing(ownIsSet) {
                SteppedLength(label, value, range, pattern.distance, {
                    typing = true
                    onChange(it)
                }, { problem = it }, Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun Colour(paper: PaperStandards, onChange: (PaperStandards) -> Unit, onOwnColour: () -> Unit, board: Boolean) {
    val haptics = rememberHaptics()
    val current = paper.chosen(board).paperColor
    val dark = PaperColors.isDark(current)
    val tones = if (dark) PaperColors.dark else PaperColors.light
    val own = current !in tones
    FieldLabel(stringResource(R.string.paper_colour))
    val ownLabel = stringResource(R.string.paper_own_colour)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        SideChoice(paper, onChange, Modifier.weight(1f), board)
        if (own) ToneSwatch(current, true, ownLabel, onOwnColour, Modifier, OwnToneSize, editable = true)
        else Box(
            Modifier.size(OwnToneSize, DotReach).clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = OwnToneSize / 2), role = Role.Button, onClick = onOwnColour)
                .semantics { contentDescription = ownLabel },
            Alignment.Center,
        ) {
            Box(Modifier.size(OwnToneSize).background(BnTheme.card, CircleShape), Alignment.Center) { BnIcon(R.drawable.ms_palette, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    // The dark ones, which are fewer, stand as close as the light ones. A finger on the choice above reaches 4 dp below it.
    DotRow(tones.size, ToneSize, least = 44.dp, Modifier.padding(top = 4.dp), full = PaperColors.light.size) { index, width ->
        val tone = tones[index]
        ToneSwatch(tone, tone == current, stringResource(paperColorLabel(tone)), {
            haptics.tick()
            onChange(paper.withTone(tone, board))
        }, Modifier, width)
    }
}

/** The way to a colour of one's own, as high as the choice it stands beside. */
private val OwnToneSize = 40.dp

/** The next level of a sheet with [PaperSettings]: any colour as the tone of light or, when it is one, of dark paper. */
@Composable
internal fun OwnColour(paper: PaperStandards, onChange: (PaperStandards) -> Unit, modifier: Modifier = Modifier, board: Boolean = false, ground: Color = BnTheme.pane) {
    // On the way from a light to a dark one the other side keeps the tone it had.
    val before = remember { paper }
    Column(modifier.fillMaxWidth().softScroll(rememberScrollState(), ground)) {
        val spec = paper.chosen(board)
        PaperPicture(spec, Modifier.fillMaxWidth().height(72.dp), sheetScale(spec, 120.dp, LocalDensity.current.density), strength = 1.25f, corner = 16.dp, piece = true)
        Spacer(Modifier.height(16.dp))
        ColorPicker(spec.paperColor, { onChange(before.withTone(it, board)) }, emptyList(), Modifier.fillMaxWidth())
    }
}

@Composable
private fun Format(paper: PaperStandards, onChange: (PaperStandards) -> Unit) {
    val haptics = rememberHaptics()
    val named = PaperSize.of(paper.width, paper.height)
    var typing by rememberSaveable { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val lying = paper.width > paper.height
    val custom = typing || named == null
    val chip = Modifier.height(ButtonDefaults.MinHeight)
    ProblemLabel(stringResource(R.string.paper_format), problem.takeIf { custom })
    // As high as the other choices, and below each other as far apart as beside each other.
    FlowRow(Modifier.padding(top = 4.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        PaperSize.entries.forEach { size ->
            BnChip(stringResource(size.label), selected = !custom && size == named, onClick = {
                haptics.tick()
                typing = false
                val (width, height) = if (lying) size.landscape() else size.width to size.height
                onChange(paper.copy(width = width, height = height))
            }, chip, neutral = true)
        }
        BnChip(stringResource(R.string.paper_own_format), selected = custom, onClick = {
            haptics.tick()
            typing = true
        }, chip, neutral = true)
    }
    Appearing(custom) {
        SheetSize(
            paper.width, paper.height, PaperLimits.side,
            onWidth = {
                typing = true
                onChange(paper.copy(width = it))
            },
            onHeight = {
                typing = true
                onChange(paper.copy(height = it))
            },
            onProblem = { problem = it },
            Modifier.padding(top = 4.dp, bottom = 4.dp),
        )
    }
    Appearing(!Lengths.same(paper.width, paper.height)) {
        ChoiceRow(
            options = listOf(false to stringResource(R.string.editor_paper_portrait), true to stringResource(R.string.editor_paper_landscape)),
            selected = lying,
            onSelect = { onChange(paper.copy(width = paper.height, height = paper.width)) },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// The pages of an own paper
// ---------------------------------------------------------------------------------------------

/** Each page of the PDF can be the paper. They are drawn when they come into sight: there may be hundreds. */
@Composable
private fun Sheets(own: OwnPaper, chosen: Int, tools: OwnPaperTools) {
    val state = rememberLazyListState((chosen - 1).coerceAtLeast(0))
    val style = MaterialTheme.typography.labelMedium
    FieldLabel(stringResource(R.string.paper_page))
    LazyRow(state = state, modifier = Modifier.bleed(LibrarySheetPadding), contentPadding = PaddingValues(horizontal = LibrarySheetPadding), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
        itemsIndexed(own.sheets, key = { _, sheet -> sheet.page }) { index, sheet ->
            val number = "${index + 1}"
            PaperTile(number, sheet.page == chosen, { tools.choose(sheet) }, 84.dp, style, spoken = stringResource(R.string.paper_page_n, index + 1)) {
                PaperPicture(sheet.spec(), it.height(72.dp * sheet.spec().ratio.coerceIn(0.62f, 1.5f)))
            }
        }
    }
}
