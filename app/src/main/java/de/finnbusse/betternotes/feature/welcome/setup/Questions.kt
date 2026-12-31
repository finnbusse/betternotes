package de.finnbusse.betternotes.feature.welcome.setup

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnTextInputDialog
import de.finnbusse.betternotes.core.ui.components.FieldPlaceholder
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.core.ui.untouched
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.paper.EverydayPatterns
import de.finnbusse.betternotes.feature.paper.PaperPicture
import de.finnbusse.betternotes.feature.paper.chosen
import de.finnbusse.betternotes.feature.paper.commonScale
import de.finnbusse.betternotes.feature.paper.label
import de.finnbusse.betternotes.feature.paper.lineScale
import de.finnbusse.betternotes.feature.paper.with
import de.finnbusse.betternotes.feature.settings.accentIsDynamic
import de.finnbusse.betternotes.feature.welcome.BlurText
import de.finnbusse.betternotes.feature.welcome.Subject
import de.finnbusse.betternotes.feature.welcome.WelcomePlace
import de.finnbusse.betternotes.feature.welcome.WelcomeState
import kotlin.math.abs
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------------------------
// The question
// ---------------------------------------------------------------------------------------------

/** What is asked on the page of [place], and a line that says more about it. */
@Composable
internal fun Question(place: WelcomePlace, state: WelcomeState, form: SetupForm, modifier: Modifier = Modifier) {
    // On the last page everything lies on one axis, with the button.
    val align = if (form.isWide && place != WelcomePlace.READY) Alignment.Start else Alignment.CenterHorizontally
    val quiet = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading)
    val color = MaterialTheme.colorScheme.onBackground
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    if (place == WelcomePlace.READY) {
        val name = state.name.trim()
        val ready = if (name.isEmpty()) stringResource(R.string.welcome_ready_plain) else stringResource(R.string.welcome_ready, name)
        val waiting = stringResource(R.string.welcome_ready_text)
        BlurText(
            AnnotatedString(if (state.isLaidOut) ready else waiting), rememberSerif(form, ready, waiting),
            modifier.semantics(mergeDescendants = true) {
                heading()
                paneTitle = if (state.isLaidOut) ready else waiting
                liveRegion = LiveRegionMode.Polite
            },
            color, align, room = listOf(AnnotatedString(ready), AnnotatedString(waiting)),
        )
        return
    }
    val question = stringResource(
        when (place) {
            WelcomePlace.LOOK -> R.string.welcome_look
            WelcomePlace.PEN -> R.string.welcome_pen
            WelcomePlace.PAPER -> R.string.welcome_paper
            WelcomePlace.NOTEBOOKS -> R.string.welcome_notebooks
            else -> R.string.welcome_name
        },
    )
    Column(modifier, horizontalAlignment = align) {
        Text(
            question,
            Modifier.semantics {
                heading()
                paneTitle = question
            },
            color, textAlign = if (form.isWide) TextAlign.Start else TextAlign.Center, style = rememberSerif(form, question),
        )
        // With a keyboard there is no room for more than what one types.
        val isShort = form.isTyping && (form.isLow || !form.isWide)
        val more = animateFloatAsState(if (isShort) 0f else 1f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "more")
        Column(
            Modifier.layout { measurable, constraints ->
                val it = measurable.measure(constraints)
                layout(it.width, if (isShort) 0 else it.height) { it.place(0, 0) }
            }.graphicsLayer { alpha = more.value }.then(if (isShort) Modifier.clearAndSetSemantics {} else Modifier),
            horizontalAlignment = align,
        ) {
            Spacer(Modifier.height(if (form.isLow) 2.dp else 8.dp))
            if (place == WelcomePlace.PEN) {
                val hint = AnnotatedString(stringResource(R.string.welcome_pen_text))
                val pen = recognised(R.string.welcome_pen_seen, R.string.welcome_pen_seen_text)
                val finger = recognised(R.string.welcome_pen_finger, R.string.welcome_pen_finger_text)
                val now = when (state.usesPen) {
                    null -> hint
                    true -> pen
                    false -> finger
                }
                BlurText(now, quiet, Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, soft, align, room = listOf(hint, pen, finger))
            } else {
                val text = when (place) {
                    WelcomePlace.LOOK -> R.string.welcome_look_text
                    WelcomePlace.PAPER -> R.string.welcome_paper_text
                    WelcomePlace.NOTEBOOKS -> R.string.welcome_notebooks_text
                    else -> R.string.welcome_name_text
                }
                Text(stringResource(text), color = soft, textAlign = if (form.isWide) TextAlign.Start else TextAlign.Center, style = quiet)
            }
        }
    }
}

/** The letters of a question, a little smaller where its longest word would not fit into a line. */
@Composable
private fun rememberSerif(form: SetupForm, vararg said: String): TextStyle {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val serif = BnTheme.type.heroSerif
    return remember(serif, density, form.questionSize, form.column, *said) {
        fun of(size: Float) = serif.copy(fontSize = size.sp, lineHeight = (size * 1.14f).sp, letterSpacing = (-size * .014f).sp, lineBreak = LineBreak.Heading)
        val wish = form.questionSize
        val longest = said.flatMap { it.split(' ') }.maxOf { measurer.measure(it, of(wish), softWrap = false).size.width }
        of(wish * (with(density) { form.column.toPx() } / longest.coerceAtLeast(1)).coerceIn(SMALLEST_QUESTION, 1f))
    }
}

/** What the app has seen, and on the next line what follows from it. */
@Composable
private fun recognised(what: Int, text: Int): AnnotatedString {
    val first = stringResource(what)
    val second = stringResource(text)
    val color = MaterialTheme.colorScheme.onBackground
    return remember(first, second, color) {
        buildAnnotatedString {
            withStyle(SpanStyle(color, fontWeight = FontWeight(600))) { append(first) }
            append("\n")
            append(second)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The answers
// ---------------------------------------------------------------------------------------------

/** What one answers the question of [place] with. [isHere]: the page has arrived. */
@Composable
internal fun Reply(place: WelcomePlace, state: WelcomeState, form: SetupForm, spread: Spread, isHere: () -> Boolean, onNext: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        when (place) {
            WelcomePlace.NAME -> NameReply(state, form, isHere, onNext)
            WelcomePlace.LOOK -> LookReply(form, spread)
            WelcomePlace.PEN -> PenReply(state)
            WelcomePlace.PAPER -> PaperReply(form)
            WelcomePlace.NOTEBOOKS -> NotebooksReply(state, form)
            else -> Unit
        }
    }
}

@Composable
private fun NameReply(state: WelcomeState, form: SetupForm, isHere: () -> Boolean, onNext: () -> Unit) {
    val app = LocalAppContainer.current
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    // The keyboard comes by itself, but only the first time, not over a low window, and not where a voice is still reading the page.
    var isOffered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val isSpoken = (context.getSystemService(AccessibilityManager::class.java))?.isTouchExplorationEnabled == true
        if (isOffered || state.name.isNotEmpty() || form.isLow || isSpoken) return@LaunchedEffect
        while (!isHere()) withFrameNanos { }
        isOffered = true
        runCatching { focus.requestFocus() }
    }
    val style = MaterialTheme.typography.headlineSmall.copy(textAlign = if (form.isWide) TextAlign.Start else TextAlign.Center)
    val question = stringResource(R.string.welcome_name)
    val scheme = MaterialTheme.colorScheme
    val touch = remember { MutableInteractionSource() }
    val isFocused by touch.collectIsFocusedAsState()
    BasicTextField(
        value = state.name,
        onValueChange = {
            val name = it.replace('\n', ' ').upTo(LONGEST_NAME)
            if (name != state.name) {
                state.name = name
                app.write { copy(displayName = state.name.trim()) }
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).focusRequester(focus).semantics { contentDescription = question },
        singleLine = true,
        textStyle = style.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { onNext() }),
        interactionSource = touch,
    ) { field ->
        TextFieldDefaults.DecorationBox(
            value = state.name,
            innerTextField = field,
            enabled = true,
            singleLine = true,
            visualTransformation = VisualTransformation.None,
            interactionSource = touch,
            placeholder = {
                // In the middle the cursor would stand in the hint; the question over it says the same.
                if (form.isWide || !isFocused) Row(Modifier.fillMaxWidth(), if (form.isWide) Arrangement.Start else Arrangement.Center) {
                    FieldPlaceholder(stringResource(R.string.settings_name_hint), style)
                }
            },
            shape = RoundedCornerShape(28.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = answerGround,
                unfocusedContainerColor = answerGround,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun LookReply(form: SetupForm, spread: Spread) {
    val app = LocalAppContainer.current
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    // What was touched is there at once; the settings follow a moment later.
    var mode by remember { mutableStateOf<ThemeMode?>(null) }
    var wish by remember { mutableStateOf<AccentColor?>(null) }
    val answers = listOf(
        Answer(ThemeMode.LIGHT, stringResource(R.string.welcome_look_light), stringResource(R.string.welcome_look_light_text)),
        Answer(ThemeMode.DARK, stringResource(R.string.welcome_look_dark), stringResource(R.string.welcome_look_dark_text)),
        Answer(ThemeMode.SYSTEM, stringResource(R.string.welcome_look_system), stringResource(R.string.welcome_look_system_text)),
    )
    Answers(answers, mode ?: settings.themeMode, {
        mode = it
        // Read when it is written: of two quick touches the last one counts.
        spread.over { app.write { copy(themeMode = mode ?: themeMode) } }
    }, isCentred = !form.isWide, isLow = form.isLow, isTurned = { spread.before != null })
    Spacer(Modifier.height(if (form.isLow) 8.dp else if (form.isNarrow) 12.dp else 20.dp))
    InkDrops(wish ?: settings.accent.takeUnless { accentIsDynamic(settings) }, {
        wish = it
        spread.over { app.write { copy(dynamicColor = false, accent = wish ?: this.accent) } }
    }, Modifier.fillMaxWidth(), isCentred = !form.isWide)
}

@Composable
private fun PenReply(state: WelcomeState) {
    val app = LocalAppContainer.current
    LaunchedEffect(state) {
        snapshotFlow { state.usesPen }.collect { isPen ->
            val now = app.settings.loaded()
            // A pen that was seen here is not explained once more in the editor.
            when (isPen) {
                null -> Unit
                true -> if (!now.stylusSeen || now.fingersDraw) app.write { copy(stylusSeen = true).withFingersDrawing(false) }
                false -> if (!now.fingerChosen || !now.fingersDraw) app.write { withFingersDrawing(true) }
            }
        }
    }
    val haptics = rememberHaptics()
    val isSigned = state.signed.isNotEmpty()
    // Once it is there it stays, also while one signs again.
    var isKnown by remember { mutableStateOf(isSigned) }
    if (isSigned && !isKnown) isKnown = true
    val here = animateFloatAsState(if (isKnown) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "signed")
    // It has its room from the beginning: the page one signs on must not move under the pen.
    Column(
        Modifier.untouched(!isKnown).then(if (isKnown) Modifier else Modifier.clearAndSetSemantics {}).graphicsLayer {
            alpha = here.value
            translationY = (1f - here.value) * 12.dp.toPx()
        },
    ) {
        val label = stringResource(R.string.welcome_thickness)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleMedium)
            TextButton(
                onClick = {
                    haptics.tick()
                    state.signed.clear()
                },
                shapes = ButtonDefaults.shapes(),
                // its word ends where the track does
                modifier = Modifier.offset(x = 12.dp),
                enabled = isSigned,
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) { Text(stringResource(R.string.welcome_pen_again)) }
        }
        InkSlider(
            label,
            listOf(stringResource(R.string.welcome_thickness_fine), stringResource(R.string.welcome_thickness_medium), stringResource(R.string.welcome_thickness_bold)),
            { state.thickness },
            { state.thickness = it },
            { place -> app.scope.launch { app.settings.updateToolState { it.withWidth(place / 2f) } } },
        )
    }
}

/** The pen in the hand with the width that comes closest to [thickness] (0..1) among those the app offers. */
private fun ToolState.withWidth(thickness: Float): ToolState = withPen(pen.copy(width = penWidth(thickness, penWidths).let { wish -> penWidths.minByOrNull { abs(it - wish) } ?: wish }))

/** What a pen of [thickness] (0 fine … 1 bold) is in pt, between the [widths] the app offers. */
internal fun penWidth(thickness: Float, widths: List<Float> = ToolState().penWidths): Float {
    if (widths.isEmpty()) return 1.4f
    val sorted = widths.sorted()
    val at = thickness.coerceIn(0f, 1f) * sorted.lastIndex
    val before = at.toInt().coerceAtMost(sorted.lastIndex)
    val after = (before + 1).coerceAtMost(sorted.lastIndex)
    return sorted[before] + (sorted[after] - sorted[before]) * (at - before)
}

@Composable
private fun PaperReply(form: SetupForm) {
    val app = LocalAppContainer.current
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    var chosen by remember { mutableStateOf<PaperPattern?>(null) }
    val paper = settings.paper
    val density = LocalDensity.current.density
    val size = if (form.isLow) 44.dp else 56.dp
    val specs = remember(paper) { EverydayPatterns.associateWith { paper.with(it, board = false).chosen() } }
    val scale = remember(specs, size, density) { commonScale(specs.values.toList(), size, density) * 1.3f }
    val answers = EverydayPatterns.map { pattern ->
        val spec = specs.getValue(pattern)
        Answer(
            pattern, stringResource(pattern.label),
            stringResource(
                when (pattern) {
                    PaperPattern.SQUARED -> R.string.welcome_paper_squared_text
                    PaperPattern.LINED -> R.string.welcome_paper_lined_text
                    PaperPattern.DOTTED -> R.string.welcome_paper_dotted_text
                    else -> R.string.welcome_paper_blank_text
                },
            ),
        ) { modifier ->
            // Squares keep away from the edges of their sheet; here they go to them, as if it was cut out of a larger one.
            val whole = if (pattern == PaperPattern.SQUARED) size * 1.8f else size
            val shape = RoundedCornerShape(10.dp)
            Box(modifier.clip(shape).border(1.dp, Color.Black.copy(alpha = .14f), shape), Alignment.Center) {
                PaperPicture(spec, Modifier.requiredSize(whole), lineScale(spec, scale, size, size), strength = 2.2f, corner = 10.dp, piece = true)
            }
        }
    }
    Answers(answers, chosen ?: paper.pattern.takeIf { paper.own == null }, { pattern ->
        chosen = pattern
        app.write { withPaper(this.paper.with(chosen ?: pattern, board = false)) }
    }, isLow = form.isLow)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotebooksReply(state: WelcomeState, form: SetupForm) {
    val haptics = rememberHaptics()
    var isAsking by rememberSaveable { mutableStateOf(false) }
    FlowRow(
        Modifier.fillMaxWidth(),
        Arrangement.spacedBy(8.dp, if (form.isWide) Alignment.Start else Alignment.CenterHorizontally),
    ) {
        Subject.entries.forEach { subject ->
            val isChosen = state.notebooks.any { it.subject == subject }
            BnChip(stringResource(subject.title), isChosen, {
                haptics.toggle(!isChosen)
                state.toggle(subject)
            }, ground = answerGround)
        }
        state.own.forEach { own ->
            val isChosen = own in state.notebooks
            BnChip(own.title, isChosen, {
                haptics.toggle(!isChosen)
                state.toggle(own)
            }, ground = answerGround)
        }
        // It is still there for the next one, and with it what has just come before it.
        val next = remember { BringIntoViewRequester() }
        LaunchedEffect(state.notebooks.size) { if (state.notebooks.isNotEmpty() && state.notebooks.last().subject == null) next.bringIntoView() }
        BnChip(stringResource(R.string.welcome_notebooks_own), false, { isAsking = true }, Modifier.bringIntoViewRequester(next), icon = R.drawable.ms_add, ground = answerGround)
    }
    if (isAsking) {
        BnTextInputDialog(
            stringResource(R.string.welcome_notebooks_own_title), "", stringResource(R.string.action_add), { isAsking = false },
            { title ->
                isAsking = false
                haptics.toggle(true)
                state.add(title.upTo(LONGEST_NAME * 2))
            },
        )
    }
}

/** Written at once, and also when the welcome is left in the same moment. */
private fun AppContainer.write(change: AppSettings.() -> AppSettings) {
    scope.launch { settings.update(change) }
}

/** Its first [length] signs, none of them cut in two. */
private fun String.upTo(length: Int): String = take(length).dropLastWhile { it.isHighSurrogate() }

private const val LONGEST_NAME = 40
private const val SMALLEST_QUESTION = .4f
