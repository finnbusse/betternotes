package de.finnbusse.betternotes.feature.welcome.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.untouched
import de.finnbusse.betternotes.feature.welcome.InkButton
import de.finnbusse.betternotes.feature.welcome.InkLink
import de.finnbusse.betternotes.feature.welcome.WelcomeEnd
import de.finnbusse.betternotes.feature.welcome.WelcomePlace
import de.finnbusse.betternotes.feature.welcome.WelcomeState
import de.finnbusse.betternotes.feature.welcome.before
import de.finnbusse.betternotes.feature.welcome.comes
import de.finnbusse.betternotes.feature.welcome.ink.InkColors
import de.finnbusse.betternotes.feature.welcome.ink.InkWell
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * What lies on the page of the steps: the way back and the line that says how far one is, the notebook, and round it the questions with
 * their answers. The pages slide past the notebook, with the finger or by themselves, and leave it the room they do not need.
 */
@Composable
internal fun BoxScope.SetupPage(state: WelcomeState, ink: InkWell, colors: InkColors, form: SetupForm, onGo: (WelcomePlace) -> Unit) {
    val walk = remember { SetupWalk(state.place) }
    val scope = rememberCoroutineScope()
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val spread = rememberSpread()
    val focus = LocalFocusManager.current
    val go by rememberUpdatedState(onGo)
    LaunchedEffect(state.place) {
        if (state.place != WelcomePlace.NAME) focus.clearFocus()
        walk.glide(state.place, scope, spec)
    }
    // Whatever the notebook does on the last page: nobody is held up by it.
    LaunchedEffect(state.place) {
        if (state.place == WelcomePlace.READY && !state.isLaidOut) {
            delay(LONGEST_LAYING)
            state.isLaidOut = true
        }
    }
    var book by remember { mutableStateOf(Rect.Zero) }
    val stride = with(LocalDensity.current) { form.stride.toPx() }
    val swiped = remember(walk, stride) {
        walk.swiped(
            { state.place }, stride,
            // What is written on the page is the signature.
            isTaken = { state.place == WelcomePlace.PEN && book.contains(it) },
            onRest = {
                if (it != state.place) go(it)
                walk.glide(state.place, scope, spec)
            },
        )
    }
    Box(Modifier.fillMaxSize().spread(spread, colors, isKept = state.place == WelcomePlace.LOOK).then(swiped)) {
        SetupRoom(walk, form, { book = it }, { WelcomeBook(state, it, isOverAnswers = !form.isWide) }) { place ->
            val scroll = rememberScrollState()
            fun next() = onGo(WelcomePlace.entries[place.ordinal + 1])
            val slides = Modifier.graphicsLayer {
                val away = place.ordinal - walk.at
                translationX = away * stride
                comes((1f - (abs(away) - .06f) / (SetupWalk.GONE - .06f)).coerceIn(0f, 1f), 9f)
            }.untouched(place != state.place)
            Question(place, state, form, slides.layoutId(Part.QUESTION))
            Reply(
                place, state, form, spread, { walk.isAt(place) && ink.height < form.level(place) * 1.2f + .05f }, ::next,
                slides.layoutId(Part.REPLY).fadesWhereItGoesOn(scroll).verticalScroll(scroll),
            )
        }
        if (form.hasBar) {
            Row(Modifier.fillMaxWidth().padding(top = form.top).padding(horizontal = if (form.isNarrow) 4.dp else 16.dp).height(form.bar), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ onGo(state.before()) }, IconButtonDefaults.shapes()) {
                    BnIcon(R.drawable.ms_arrow_back, stringResource(R.string.action_back), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.weight(1f).padding(horizontal = 8.dp), Alignment.Center) {
                    val steps = WelcomeState.STEPS
                    PenLine(
                        stringResource(R.string.welcome_progress, (steps.indexOf(state.place) + 1).takeIf { it > 0 } ?: steps.size, steps.size),
                        Modifier.widthIn(max = 520.dp).fillMaxWidth().height(24.dp),
                    ) { lerp(.09f, 1f, (walk.at - WelcomePlace.NAME.ordinal) / steps.size) }
                }
                Spacer(Modifier.size(48.dp))
            }
        }
    }
}

private enum class Part { BOOK, QUESTION, REPLY }

/**
 * Where the notebook and the questions are, see [SetupForm]. Each page has its question and its answers where it needs them; between
 * two pages the room of the notebook goes from the one to the other with the finger. [page] puts a [Part.QUESTION] and a [Part.REPLY].
 */
@Composable
private fun SetupRoom(walk: SetupWalk, form: SetupForm, onBook: (Rect) -> Unit, book: @Composable (Modifier) -> Unit, page: @Composable (WelcomePlace) -> Unit) {
    val seen = walk.seen
    Layout(
        contents = listOf<@Composable () -> Unit>({ book(Modifier) }) + seen.map { place -> { key(place) { page(place) } } },
        modifier = Modifier.fillMaxSize(),
    ) { parts, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val top = (form.top + form.bar).roundToPx()
        val gap = form.gap.roundToPx()
        val column = form.column.roundToPx()
        val rooms = HashMap<Int, Rect>()
        val pages = seen.mapIndexed { i, place ->
            val foot = height - form.ink(place).roundToPx()
            val room = max(0, foot - top)
            val side = form.side.roundToPx()
            val question = parts[i + 1].first { it.layoutId == Part.QUESTION }.measure(Constraints(maxWidth = if (place == WelcomePlace.READY) width - side * 2 else column))
            val reply = parts[i + 1].first { it.layoutId == Part.REPLY }
            // The last page has no answers: the question stands over the notebooks.
            if (form.isWide && place != WelcomePlace.READY) {
                val between = if (form.isLow) 12.dp.roundToPx() else gap
                val answers = reply.measure(Constraints(minWidth = column, maxWidth = column, maxHeight = max(0, room - question.height - between - 4.dp.roundToPx())))
                val whole = question.height + if (answers.height > 0) between + answers.height else 0
                // In the middle of the right half. The questions all begin at one height, unless there is much to answer.
                val x = width / 2 + (width / 2 - form.side.roundToPx() - column) / 2
                val y = top + min((room - whole) * .6f, room * .2f).roundToInt().coerceAtLeast(0)
                rooms[place.ordinal] = Rect(side.toFloat(), top.toFloat(), width / 2f - side / 2f, foot.toFloat())
                Triple(question to x, answers to x, y to y + question.height + between)
            } else {
                val head = top + if (form.isTyping) 0 else (gap * .75f).roundToInt()
                val under = head + question.height + gap
                val answers = reply.measure(Constraints(minWidth = column, maxWidth = column, maxHeight = max(0, foot - under - form.smallestBook.roundToPx() - gap * 2)))
                val y = foot - answers.height - if (answers.height > 0) gap else 0
                // Many beside each other keep as far from the edges as everything else.
                val aside = if (place >= WelcomePlace.NOTEBOOKS) side / 2f else 0f
                rooms[place.ordinal] = Rect(aside, under.toFloat(), width - aside, (y - gap).toFloat())
                Triple(question to (width - question.width) / 2, answers to (width - column) / 2, head to y)
            }
        }
        // As far as the pages are seen, the notebook is on its way from the room of the one to that of the other.
        val before = seen.first().ordinal
        val after = seen.last().ordinal
        val u = if (before == after) 0f else ((walk.at - before - (1f - SetupWalk.GONE)) / (2f * SetupWalk.GONE - 1f)).coerceIn(0f, 1f)
        val a = rooms.getValue(before)
        val b = rooms.getValue(after)
        val place = Rect(lerp(a.left, b.left, u), lerp(a.top, b.top, u), lerp(a.right, b.right, u), lerp(a.bottom, b.bottom, u))
        val lies = parts[0].map { it.measure(Constraints.fixed(place.width.roundToInt().coerceAtLeast(0), place.height.roundToInt().coerceAtLeast(0))) }
        layout(width, height) {
            onBook(place)
            pages.forEach { (question, answers, y) ->
                question.first.place(question.second, y.first)
                answers.first.place(answers.second, y.second)
            }
            lies.forEach { it.place(place.left.roundToInt(), place.top.roundToInt()) }
        }
    }
}

/** What scrolls fades at the edge behind which there is more of it. */
private fun Modifier.fadesWhereItGoesOn(scroll: ScrollState): Modifier = this
    .graphicsLayer { compositingStrategy = if (scroll.maxValue in 1 until Int.MAX_VALUE) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
    .drawWithContent {
        drawContent()
        val fade = 24.dp.toPx()
        val above = (scroll.value / fade).coerceIn(0f, 1f)
        val below = ((scroll.maxValue - scroll.value) / fade).coerceIn(0f, 1f)
        if (scroll.maxValue !in 1 until Int.MAX_VALUE) return@drawWithContent
        if (above > 0f) drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 1f - above), Color.Black), 0f, fade), blendMode = BlendMode.DstIn)
        if (below > 0f) drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Black.copy(alpha = 1f - below)), size.height - fade, size.height), blendMode = BlendMode.DstIn)
    }

/**
 * What lies on the ink of a step: one button, which stays where it is from page to page. On the last one it goes until everything lies
 * in its place, and comes back with a second, quiet way beside it.
 */
@Composable
internal fun BoxScope.SetupControls(state: WelcomeState, form: SetupForm, onGo: (WelcomePlace) -> Unit, onEnd: (WelcomeEnd) -> Unit) {
    val isHere = state.place != WelcomePlace.READY || state.isLaidOut
    // While it goes it says what it said.
    var place by remember { mutableStateOf(state.place) }
    if (isHere && place != state.place) place = state.place
    val isLast = place == WelcomePlace.READY && isHere
    val motion = MaterialTheme.motionScheme
    val here = remember { Animatable(0f) }
    LaunchedEffect(isHere) { here.animateTo(if (isHere) 1f else 0f, motion.defaultEffectsSpec()) }
    val second = remember { Animatable(if (isLast) 1f else 0f) }
    LaunchedEffect(isLast) { second.animateTo(if (isLast) 1f else 0f, motion.defaultSpatialSpec()) }
    val word = stringResource(
        when (place) {
            WelcomePlace.NAME -> if (state.name.isBlank()) R.string.welcome_name_none else R.string.welcome_next
            WelcomePlace.PEN -> if (state.signed.isEmpty()) R.string.welcome_pen_none else R.string.welcome_next
            WelcomePlace.NOTEBOOKS -> if (state.notebooks.isEmpty()) R.string.welcome_notebooks_none else R.string.welcome_next
            WelcomePlace.READY -> R.string.welcome_ready_tour
            else -> R.string.welcome_next
        },
    )
    val shown = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = form.button).untouched(!isHere).then(if (isHere) Modifier else Modifier.clearAndSetSemantics {}).graphicsLayer {
        comes(here.value.coerceIn(0f, 1f), 8f)
        translationY = (1f - here.value) * 18.dp.toPx()
    }
    val button: @Composable () -> Unit = {
        InkButton(word, { if (isLast) onEnd(WelcomeEnd.TOUR) else onGo(WelcomePlace.entries[state.place.ordinal + 1]) }, Modifier.widthIn(min = form.leastButton), enabled = isHere)
    }
    val link: @Composable () -> Unit = {
        // It makes itself room beside the button, or under it.
        InkLink(
            stringResource(R.string.welcome_ready_start), { onEnd(WelcomeEnd.LIBRARY) },
            Modifier.layout { measurable, constraints ->
                val it = measurable.measure(constraints)
                val u = second.value
                layout(if (form.isLow) (it.width * u).roundToInt() else it.width, if (form.isLow) it.height else (it.height * u).roundToInt()) { it.place(0, 0) }
            }.graphicsLayer { alpha = second.value.coerceIn(0f, 1f) },
            enabled = isLast,
        )
    }
    val hasSecond by remember { derivedStateOf { second.value > 0f } }
    if (form.isLow) {
        Row(shown, verticalAlignment = Alignment.CenterVertically) {
            button()
            if (isLast || hasSecond) link()
        }
    } else {
        Column(shown.offset { IntOffset(0, (14.dp.toPx() * second.value).roundToInt()) }, horizontalAlignment = Alignment.CenterHorizontally) {
            button()
            if (isLast || hasSecond) link()
        }
    }
}

/** So long the notebooks may take to lie down on the last page. */
private const val LONGEST_LAYING = 8_000L
