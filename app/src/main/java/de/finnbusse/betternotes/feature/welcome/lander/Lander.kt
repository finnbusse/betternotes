package de.finnbusse.betternotes.feature.welcome.lander

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.library.components.rememberHaptics
import de.finnbusse.betternotes.feature.news.stageColors
import de.finnbusse.betternotes.feature.welcome.InkButton
import de.finnbusse.betternotes.feature.welcome.InkLink
import de.finnbusse.betternotes.feature.welcome.ink.InkColors
import de.finnbusse.betternotes.feature.welcome.ink.InkGuest
import de.finnbusse.betternotes.feature.welcome.ink.InkWell
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How the opening is laid out in a window: all in dp, from its upper edge. */
internal class LanderForm(window: DpSize, top: Dp, bottom: Dp, fontScale: Float) {
    val isNarrow = window.width < 600.dp
    val isLow = window.height < 480.dp

    /** The two ways on stand beside each other where it is low, and wide enough for both. */
    val isBeside = isLow && !isNarrow

    /** What a dp is in the length of the ink. */
    private val unit = minOf(window.width, window.height) / 2

    val nameSize = if (isLow) 44.sp else if (isNarrow) 52.sp else 84.sp
    val textSize = if (isLow) 28.sp else if (isNarrow) 34.sp else 58.sp

    /** Letters grow with the setting of the system, but not out of the window. */
    val letters = min(fontScale, if (isNarrow || isLow) 1.2f else 1.35f) / fontScale

    /** How high the ink stands: before it is pulled, and under the button. */
    val inkFirst = bottom + if (isLow) 104.dp else if (isNarrow) 176.dp else 210.dp
    val inkAfter = bottom + if (isBeside) 84.dp + 28.dp * fontScale.coerceIn(1f, 2f) else if (isLow) 136.dp else 172.dp
    val levelFirst get() = inkFirst / unit
    val levelAfter get() = inkAfter / unit

    /** So much smaller or larger than life the things are. */
    val things = if (isLow) .62f else if (isNarrow) .82f else (window.height / 971.dp).coerceIn(.9f, 1.25f)
    val count = if (isLow) 8 else if (isNarrow) 9 else 12
    val drop = if (isLow) 40.dp else if (isNarrow) 58.dp else 92.dp
    val dropSize get() = drop / unit

    /** The words stand over the ink. */
    val wordsAbove = inkAfter + if (isLow) 8.dp else if (isNarrow) 34.dp else 46.dp
    val roomTop = top + 10.dp

    /** The things float, and keep off the words. */
    val overWords = if (isLow) 12.dp else if (isNarrow) 22.dp else 0.dp

    fun y(fromTop: Dp, window: DpSize): Float = (fromTop - window.height / 2) / unit
}

/** The film of the opening after the drop has torn off, and what is on the page before that. Read while drawing only. */
@Stable
internal class LanderPlay(private val ink: InkWell, val fountain: Fountain) : InkGuest {
    /** Seconds since the drop is free; negative before that. */
    private var clock = -1f

    /** Seconds since the opening is there. */
    private var here = 0f
    private var invited = 0f
    private var invitations = 0

    /** The button is there and can be touched. */
    var isReady by mutableStateOf(false)
        private set

    fun begin() {
        if (clock >= 0f) return
        clock = 0f
        fountain.begin()
    }

    /** It has been played before: everything is there. */
    fun showStill() {
        clock = STILL
        here = STILL
        isReady = true
        fountain.showStill()
        ink.wake()
    }

    override fun advance(dt: Float): Boolean {
        here += dt
        if (clock < 0f) {
            invited += dt
            if (ink.drop != InkWell.Drop.NONE) invitations = 0
            // Who does not come after some of them is not there.
            if (invitations == INVITATIONS) return false
            if (here > 2.6f && invited > 4.2f && ink.drop == InkWell.Drop.NONE) {
                invited = 0f
                invitations++
                ink.invite()
            }
            return true
        }
        clock += dt
        if (clock > BUTTON && !isReady) isReady = true
        fountain.advance(dt)
        // After a while without a touch it only lies there: a tablet that was put aside is not to be kept busy.
        return clock < QUIET
    }

    override fun settle() {
        here = STILL
        if (clock >= 0f) showStill()
    }

    /** Somebody is there again. */
    fun touched() {
        invitations = 0
        if (clock > LINES_FROM + 3 * EACH) clock = LINES_FROM + (clock - LINES_FROM) % (3 * EACH)
        ink.wake()
    }

    fun named(): Float = soft((here - .55f) / .9f)

    /** Word [i] of the line. */
    fun word(i: Int): Float = soft((clock - .75f - i * .09f) / .55f)

    fun strike(): Float = soft((clock - 1.75f) / .32f)
    fun written(): Float = ((clock - WRITES_FROM) / WRITES).coerceIn(0f, 1f)
    fun comma(): Float = soft((clock - WRITES_FROM - WRITES * .9f) / .35f)
    fun button(): Float = soft((clock - BUTTON) / .5f)

    /** Last line [i]: how much it is there, -1 not yet … 0 there … 1 gone again. */
    fun ending(i: Int, count: Int): Float {
        val t = clock - LINES_FROM
        if (t < 0f) return -1f
        if (clock >= STILL) return if (i == 0) 0f else 1f
        val turn = (t % (count * EACH)) - i * EACH
        val first = t < count * EACH
        return when {
            turn < 0f -> if (first) -1f else 1f
            turn < EACH -> if (turn < .5f) soft(turn / .5f) - 1f else if (turn > EACH - .3f && clock < QUIET - 1f) soft((turn - EACH + .3f) / .3f) else 0f
            else -> 1f
        }
    }

    private companion object {
        const val STILL = 1e6f
        const val INVITATIONS = 8
        const val WRITES_FROM = 2.1f
        const val WRITES = 1.45f
        const val BUTTON = 2.9f
        const val LINES_FROM = 3.6f
        const val EACH = 2.9f

        /** Three rounds of the last line, and it rests on the first one. */
        const val QUIET = LINES_FROM + 9 * EACH + .8f

        fun soft(u: Float): Float = u.coerceIn(0f, 1f).let { .5f - .5f * kotlin.math.cos(it * PI.toFloat()) }
    }
}

/** What lies on the page of the opening: the name of the app, and later the things and the line under them. */
@Composable
internal fun BoxScope.LanderPage(play: LanderPlay, ink: InkWell, colors: InkColors, form: LanderForm, window: DpSize, hasBegun: Boolean) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val stage = stageColors()
    val scale = form.things * density.density
    var wordsHeight by remember { mutableFloatStateOf(0f) }
    val unit = with(density) { minOf(window.width, window.height).toPx() / 2f }
    // How often the things were painted: anew for another light and another size of the window.
    var painted by remember(play) { mutableIntStateOf(0) }
    LaunchedEffect(play, stage.dark, scale) {
        withContext(Dispatchers.Default) { play.fountain.prepare(context, stage, scale, form.count) }
        painted++
    }
    // The places of the drop and of the things: what is left over the words.
    LaunchedEffect(play, form, window, wordsHeight, painted) {
        val words = if (wordsHeight > 0f) wordsHeight / unit else with(density) { 130.dp.toPx() } / unit
        val top = form.y(form.roomTop, window)
        val bottom = form.y(window.height - form.wordsAbove - form.overWords, window) - words
        val dropY = (top + bottom) / 2f
        ink.place(0f, dropY, form.dropSize, ink.halfWide * .46f, (bottom - top) * .20f)
        if (painted > 0) {
            play.fountain.spread(top, bottom)
            if (hasBegun) play.begin()
        }
    }
    val shade = if (stage.dark) Color.Black else Color(0xFF3A3128)
    Canvas(
        Modifier.fillMaxSize().pointerInput(play) {
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = true)
                fun x(at: Float) = (at - size.width / 2f) / ink.unit
                fun y(at: Float) = (at - size.height / 2f) / ink.unit
                play.touched()
                if (!play.fountain.down(x(first.position.x), y(first.position.y))) return@awaitEachGesture
                first.consume()
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                        change.consume()
                        play.fountain.move(x(change.position.x), y(change.position.y))
                        if (!change.pressed) break
                    }
                } finally {
                    play.fountain.up()
                }
            }
        },
    ) {
        if (ink.frame >= 0) drawIntoCanvas {
            it.save()
            it.translate(size.width / 2f, size.height / 2f)
            play.fountain.draw(it.nativeCanvas, shade.toArgb())
            it.restore()
        }
    }
    if (!hasBegun || !play.isReady) {
        Text(
            stringResource(R.string.app_name),
            Modifier.align(Alignment.Center).offset(y = -form.inkFirst / 2 + if (form.isLow) 6.dp else 0.dp)
                .semantics { heading() }
                .graphicsLayer {
                    if (ink.frame < 0) return@graphicsLayer
                    val here = play.named()
                    val away = if (ink.drop == InkWell.Drop.FREE) 1f else ink.pull * .75f
                    val gone = if (ink.drop == InkWell.Drop.FREE) play.word(-6) else 0f
                    alpha = here * (1f - gone)
                    blur((1f - here) * 22f + away * 10f + gone * 16f)
                    translationY = (1f - here) * 14.dp.toPx()
                    val s = 1f + .03f * away + .06f * gone
                    scaleX = s
                    scaleY = s
                },
            style = BnTheme.type.heroSerif.scaled(form.nameSize.value * form.letters),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
        )
    }
    if (hasBegun) {
        Claim(play, ink, colors, form, Modifier.align(Alignment.BottomCenter).padding(bottom = form.wordsAbove).padding(horizontal = 20.dp).onSizeChanged { wordsHeight = it.height.toFloat() })
    }
}

/** "Alles, was dir einfällt, von Hand geschrieben." – with the word that was wrong at first. */
@Composable
private fun Claim(play: LanderPlay, ink: InkWell, colors: InkColors, form: LanderForm, modifier: Modifier) {
    val spoken = stringResource(R.string.welcome_claim_spoken)
    val style = BnTheme.type.heroSerif.scaled(form.textSize.value * form.letters)
    val color = MaterialTheme.colorScheme.onBackground
    val pen = remember(colors) { { if (colors.dark > .5f) lighter(colors.royalColor) else colors.royalColor } }
    Column(
        modifier.widthIn(max = 1000.dp).clearAndSetSemantics {
            contentDescription = spoken
            heading()
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val space = with(LocalDensity.current) { (style.fontSize.toPx() * .24f).toDp() }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(space, Alignment.CenterHorizontally)) {
            val words = stringResource(R.string.welcome_line).split(' ')
            words.forEachIndexed { i, word -> Text(word, Modifier.alignByBaseline().comes(ink) { play.word(i) }, color, style = style) }
            Text(
                stringResource(R.string.welcome_wrong),
                Modifier.alignByBaseline().struck(ink, pen) { play.strike() }.comes(ink, { 1f - .62f * play.strike() }) { play.word(words.size) },
                color,
                style = style,
            )
            val right = stringResource(R.string.welcome_right)
            val word = right.trimEnd(',')
            Row(Modifier.alignByBaseline()) {
                HandText(word, (form.textSize.value * form.letters * 1.32f).sp, Modifier.alignByBaseline(), thick = 1.25f, color = pen) { if (ink.frame >= 0) play.written() else 0f }
                // The pen writes the word, the comma belongs to the line.
                Text(right.drop(word.length), Modifier.alignByBaseline().comes(ink) { play.comma() }, color, style = style)
            }
        }
        val ends = listOf(R.string.welcome_end_write, R.string.welcome_end_draw, R.string.welcome_end_find)
        Box(contentAlignment = Alignment.TopCenter) {
            ends.forEachIndexed { i, end ->
                Text(
                    stringResource(end),
                    Modifier.graphicsLayer {
                        if (ink.frame < 0) return@graphicsLayer
                        val u = play.ending(i, ends.size)
                        val far = kotlin.math.abs(u)
                        alpha = 1f - far
                        blur(far * 14f)
                        translationY = -u * 16.dp.toPx()
                    },
                    color, textAlign = TextAlign.Center, style = style,
                )
            }
        }
    }
}

/** Comes out of a blur, a little from below. */
private fun Modifier.comes(ink: InkWell, light: () -> Float = { 1f }, here: () -> Float): Modifier = graphicsLayer {
    if (ink.frame < 0) return@graphicsLayer
    val u = here()
    alpha = u * light()
    blur((1f - u) * 14f)
    translationY = (1f - u) * 16.dp.toPx()
}

/** A line drawn through it by hand. */
private fun Modifier.struck(ink: InkWell, color: () -> Color, upTo: () -> Float): Modifier {
    val whole = Path()
    val part = Path()
    val measure = PathMeasure()
    return drawWithContent {
        drawContent()
        val u = if (ink.frame >= 0) upTo() else 0f
        if (u <= 0f) return@drawWithContent
        val over = size.height * .10f
        whole.rewind()
        whole.moveTo(-over, size.height * .60f)
        whole.cubicTo(size.width * .30f, size.height * .50f, size.width * .62f, size.height * .66f, size.width + over, size.height * .47f)
        measure.setPath(whole, false)
        part.rewind()
        measure.getSegment(0f, measure.length * u, part, true)
        drawPath(part, color(), style = Stroke(size.height * .062f, cap = StrokeCap.Round))
    }
}

/** Soft by [px] (dp), where the system can do it. */
private fun androidx.compose.ui.graphics.GraphicsLayerScope.blur(dp: Float) {
    val px = dp * density
    renderEffect = if (px > .4f) BlurEffect(px, px, TileMode.Decal) else null
    // Letters do not lie over each other: they need no layer of their own to be paler.
    compositingStrategy = if (px > .4f) CompositingStrategy.Auto else CompositingStrategy.ModulateAlpha
}

private fun TextStyle.scaled(size: Float): TextStyle = copy(fontSize = size.sp, lineHeight = (size * 1.14f).sp, letterSpacing = (-size * .014f).sp)

private fun lighter(color: Color): Color = androidx.compose.ui.graphics.lerp(color, Color.White, .42f)

/** What stands on the ink of the opening: first the word how it goes on, then the way into the app, and [other], the quiet one. */
@Composable
internal fun BoxScope.LanderControls(play: LanderPlay, ink: InkWell, form: LanderForm, bottom: Dp, hasBegun: Boolean, other: String, onPull: () -> Unit, onStart: () -> Unit, onHave: () -> Unit) {
    if (!hasBegun) {
        val pull = stringResource(R.string.welcome_pull_action)
        // For a keyboard it is a button. A finger that begins on it pulls the ink, so it takes no touch.
        val touch = remember { MutableInteractionSource() }
        val isFocused by touch.collectIsFocusedAsState()
        Text(
            stringResource(R.string.welcome_pull),
            Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + (form.inkFirst - bottom) * .36f - 12.dp).padding(horizontal = 4.dp)
                .graphicsLayer { if (ink.frame >= 0) alpha = play.named() * (1f - ink.pull * 1.6f).coerceIn(0f, 1f) }
                .semantics {
                    role = Role.Button
                    onClick(pull) {
                        onPull()
                        true
                    }
                }
                .onKeyEvent {
                    val isMeant = it.key == Key.Enter || it.key == Key.NumPadEnter || it.key == Key.Spacebar || it.key == Key.DirectionCenter
                    if (isMeant && it.type == KeyEventType.KeyUp) onPull()
                    isMeant
                }
                .focusable(interactionSource = touch)
                .background(if (isFocused) Color.White.copy(alpha = .16f) else Color.Transparent, CircleShape)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            color = Color.White.copy(alpha = .92f),
            textAlign = TextAlign.Center,
            style = if (form.isNarrow || form.isLow) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
        )
        return
    }
    val shown = Modifier.graphicsLayer {
        if (ink.frame < 0) return@graphicsLayer
        val u = play.button()
        alpha = u
        translationY = (1f - u) * 26.dp.toPx()
    }
    if (form.isBeside) {
        Row(shown.align(Alignment.BottomCenter).padding(bottom = bottom + 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            InkButton(stringResource(R.string.welcome_start), onStart, enabled = play.isReady)
            InkLink(other, onHave, enabled = play.isReady)
        }
    } else {
        Column(shown.align(Alignment.BottomCenter).padding(bottom = bottom + if (form.isLow) 4.dp else 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            InkButton(stringResource(R.string.welcome_start), onStart, enabled = play.isReady)
            if (!form.isLow) Spacer(Modifier.height(4.dp))
            InkLink(other, onHave, enabled = play.isReady)
        }
    }
}
