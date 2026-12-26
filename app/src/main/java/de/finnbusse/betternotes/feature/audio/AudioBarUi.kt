package de.finnbusse.betternotes.feature.audio

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.StepContent
import de.finnbusse.betternotes.core.ui.components.BnChip
import de.finnbusse.betternotes.core.ui.components.BnFloatingSurface
import de.finnbusse.betternotes.core.ui.components.BnIconButton
import de.finnbusse.betternotes.core.ui.layoutBy
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.chrome.FloatingVisibility
import de.finnbusse.betternotes.feature.editor.chrome.rememberLastNonNull

/** Everything the audio bar can do; the stateless content composables only talk to this. */
internal class AudioBarActions(
    val onPauseRecording: () -> Unit = {},
    val onResumeRecording: () -> Unit = {},
    val onStopRecording: () -> Unit = {},
    val onPlay: () -> Unit = {},
    val onPause: () -> Unit = {},
    val onSeek: (Long) -> Unit = {},
    val onSpeed: (Float) -> Unit = {},
    val onClose: () -> Unit = {},
)

/**
 * Floating audio pill for the editor: recording indicator with timer and level meter while
 * recording, transport controls (play/pause, scrubber, speed) during playback of a recording of
 * [docId]. Renders nothing while idle. Starting a recording (with the permission flow) is done in
 * [RecordingsSheet]. Place it with [modifier]; it wraps its content while recording and fills the
 * offered width (up to 640 dp) while playing. Not [visible] it goes like the chrome around it, and
 * whatever the recording does then composes nothing.
 *
 * @param title the notebook it belongs to, where more than one could be meant
 * @param isLow the window is so low that the player has one row wherever it can
 * @param onHeight how high the bar is while recording or playing: said once, not while it grows
 */
@Composable
fun AudioBar(
    docId: String,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    title: String? = null,
    isLow: Boolean = false,
    onHeight: (recording: Boolean, px: Int) -> Unit = { _, _ -> },
) {
    val audio = LocalAppContainer.current.audio
    val state = audio.state.collectAsStateWithLifecycle()
    val actions = remember(audio) {
        AudioBarActions(
            onPauseRecording = audio::pauseRecording,
            onResumeRecording = audio::resumeRecording,
            onStopRecording = audio::stopRecording,
            onPlay = audio::resume,
            onPause = audio::pause,
            onSeek = audio::seekTo,
            onSpeed = audio::setSpeed,
            onClose = audio::stopPlayback,
        )
    }
    val shown by remember(state, docId, visible) { derivedStateOf { visible && state.value.barVisibleFor(docId) } }
    LifecycleStartEffect(audio, shown) {
        val watch = if (shown) audio.watch() else null
        onStopOrDispose { watch?.close() }
    }
    AudioBarFrame(shown, state::value, docId, actions, modifier, title = title, isLow = isLow, onHeight = onHeight)
}

/**
 * Whether the audio bar of the editor for [docId] shows anything for this state: always while
 * recording, during playback only for recordings of that document.
 */
internal fun AudioState.barVisibleFor(docId: String): Boolean = when (this) {
    is AudioState.Recording -> true
    is AudioState.Playing -> recording.docId == docId
    AudioState.Idle -> false
}

/** Stateless audio bar. [levelSeed] pre-fills the level meter history (screenshots). */
@Composable
internal fun AudioBarContent(
    state: AudioState,
    docId: String,
    actions: AudioBarActions,
    modifier: Modifier = Modifier,
    levelSeed: List<Float>? = null,
    title: String? = null,
    isLow: Boolean = false,
) = AudioBarFrame(state.barVisibleFor(docId), { state }, docId, actions, modifier, levelSeed, title, isLow)

@Composable
private fun AudioBarFrame(
    shown: Boolean,
    state: () -> AudioState,
    docId: String,
    actions: AudioBarActions,
    modifier: Modifier,
    levelSeed: List<Float>? = null,
    title: String? = null,
    isLow: Boolean = false,
    onHeight: (recording: Boolean, px: Int) -> Unit = { _, _ -> },
) {
    FloatingVisibility(shown, modifier, origin = Alignment.TopCenter, from = 0.9f) {
        // What it showed last stays in it while it goes.
        val last = rememberLastNonNull(state().takeIf { it.barVisibleFor(docId) })
        BnFloatingSurface(shape = RoundedCornerShape(28.dp)) {
            StepContent(last is AudioState.Recording, sized = true) { recording ->
                Box(Modifier.onSizeChanged { onHeight(recording, it.height) }) {
                    when (val mine = rememberLastNonNull(last?.takeIf { (it is AudioState.Recording) == recording })) {
                        is AudioState.Recording -> RecordingContent(mine, title, actions, levelSeed)
                        is AudioState.Playing -> PlaybackContent(mine, title, isLow, actions)
                        else -> Unit
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------- recording

@Composable
private fun RecordingContent(state: AudioState.Recording, title: String?, actions: AudioBarActions, levelSeed: List<Float>?) {
    Row(
        Modifier.heightIn(min = 64.dp).padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RecordingDot(state.paused, state.elapsedMs)
        // Where it is narrow the words give way to the meter, the meter to the time, and nothing to the buttons.
        Column(Modifier.leaving(LEVEL_LEAST + 124.dp, least = 84.sp).widthIn(min = 56.dp, max = 168.dp)) {
            Text(formatClock(state.elapsedMs), style = timerStyle(), maxLines = 1)
            val what = stringResource(if (state.paused) R.string.audio_paused else R.string.audio_recording)
            Text(
                if (title == null) what else stringResource(R.string.audio_of, what, title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LevelMeter(
            amplitude = state.amplitude,
            tick = state.elapsedMs,
            active = !state.paused,
            seed = levelSeed,
            modifier = Modifier.weight(1f, fill = false).width(84.dp).height(32.dp),
        )
        Spacer(Modifier.width(0.dp))
        if (state.paused) {
            BnIconButton(R.drawable.ms_mic, stringResource(R.string.audio_resume_recording), actions.onResumeRecording)
        } else {
            BnIconButton(R.drawable.ms_pause, stringResource(R.string.audio_pause_recording), actions.onPauseRecording)
        }
        // The recording dot already marks the state; Stop stays neutral.
        BnIconButton(R.drawable.ms_stop_fill, stringResource(R.string.audio_stop_recording), actions.onStopRecording)
    }
}

/** Not wider than leaves [rest] of the room free, but for [least] it takes from that, too. */
private fun Modifier.leaving(rest: Dp, least: TextUnit): Modifier = layoutBy("leaving", rest, least) { measurable, constraints ->
    val most = maxOf(constraints.maxWidth - rest.roundToPx(), least.roundToPx()).coerceIn(0, constraints.maxWidth)
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = most))
    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}

@Composable
private fun timerStyle(): TextStyle =
    BnTheme.type.numeral.copy(fontSize = 22.sp, lineHeight = 26.sp, fontFeatureSettings = "tnum")

/** Breathing dot; the phase is derived from the elapsed time so no infinite animation is needed. */
@Composable
private fun RecordingDot(paused: Boolean, elapsedMs: Long) {
    val wave = (kotlin.math.cos(elapsedMs % 1600 / 1600f * 2f * Math.PI.toFloat()) + 1f) / 2f
    val color = if (paused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.tertiary
    Canvas(Modifier.size(12.dp)) {
        val s = if (paused) 1f else 0.75f + 0.25f * wave
        drawCircle(color.copy(alpha = if (paused) 0.6f else 0.55f + 0.45f * wave), radius = size.minDimension / 2 * s)
    }
}

/**
 * The level as a spring that is drawn to what the microphone hears. It is worked out when a tick
 * arrives and at no other time: an animation would wake the app for every frame of the display as
 * long as somebody speaks, and the meter takes a bar from it ten times a second.
 */
internal class LevelSpring(spec: FiniteAnimationSpec<Float>, private var target: Float, private var tick: Long) {
    private val spring = spec.vectorize(Float.VectorConverter)
    private var speed = 0f

    /** Where the spring is at the latest tick. */
    var level = target
        private set

    /** Lets the spring move until [tick] (ms of the recording), and draws it to [target] from there on. */
    fun follow(target: Float, tick: Long) {
        if (tick < this.tick) {
            // The recording goes on after a pause, in a new file: the spring has come to rest.
            level = this.target
            speed = 0f
        } else {
            val time = (tick - this.tick) * 1_000_000
            val from = AnimationVector1D(level)
            val to = AnimationVector1D(this.target)
            val with = AnimationVector1D(speed)
            level = spring.getValueFromNanos(time, from, to, with).value
            speed = spring.getVelocityFromNanos(time, from, to, with).value
        }
        this.target = target
        this.tick = tick
    }
}

/**
 * Scrolling level meter: one rounded bar per 100 ms, newest on the right, as many as there is room
 * for up to [LEVEL_BARS]; the amplitude is smoothed with a spring so the bars breathe instead of jitter.
 */
@Composable
private fun LevelMeter(
    amplitude: Float,
    tick: Long,
    active: Boolean,
    seed: List<Float>?,
    modifier: Modifier = Modifier,
) {
    // Follows the voice calmly; no overshoot right above the writing area.
    val spec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val spring = remember(spec) { LevelSpring(spec, amplitude, tick) }
    SideEffect { spring.follow(amplitude, tick) }
    val history = remember {
        mutableStateListOf<Float>().apply {
            val start = seed ?: emptyList()
            repeat(LEVEL_BARS) { add(start.getOrElse(it - (LEVEL_BARS - start.size)) { 0f }) }
        }
    }
    LaunchedEffect(tick / 100) {
        if (active) {
            history.removeAt(0)
            history.add(spring.level)
        }
    }
    val color = MaterialTheme.colorScheme.onSurface
    val description = stringResource(R.string.audio_level)
    Canvas(modifier.semantics { contentDescription = description }) {
        val barWidth = 3.dp.toPx()
        val bars = ((size.width - barWidth) / LEVEL_PITCH.toPx() + 1.01f).toInt().coerceAtMost(LEVEL_BARS)
        if (bars < 2) return@Canvas
        val gap = (size.width - barWidth * bars) / (bars - 1)
        val minHeight = 3.dp.toPx()
        for (i in 0 until bars) {
            val h = (minHeight + history[LEVEL_BARS - bars + i].coerceIn(0f, 1f) * (size.height - minHeight))
            val fade = 0.25f + 0.75f * (i + 1f) / bars
            drawRoundRect(
                color = color.copy(alpha = fade),
                topLeft = Offset(i * (barWidth + gap), (size.height - h) / 2f),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

private const val LEVEL_BARS = 18

/** From one bar to the next. */
private val LEVEL_PITCH = 4.75.dp

/** The width of a meter with ten bars: enough to see that somebody is heard. */
private val LEVEL_LEAST = 46.dp

// -------------------------------------------------------------------- playback

/** From here on the player has everything in one row. In a low window the page needs the second one more than the line of the time its length. */
private fun playerRow(isLow: Boolean, typeScale: Float): Dp = if (isLow) 460.dp + 80.dp * (typeScale - 1).coerceAtLeast(0f) else 560.dp

/** How high the bar is in so much [width], for those who have to know before it has been measured. */
@Composable
internal fun audioBarHeight(recording: Boolean, width: Dp, isLow: Boolean): Dp = if (recording || width >= playerRow(isLow, LocalDensity.current.fontScale)) 64.dp else 112.dp

@Composable
private fun PlaybackContent(state: AudioState.Playing, title: String?, isLow: Boolean, actions: AudioBarActions) {
    val duration = state.recording.durationMs.coerceAtLeast(1)
    var dragging by remember { mutableStateOf<Float?>(null) }
    val fraction = dragging ?: (state.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val shownPosition = dragging?.let { (it * duration).toLong() } ?: state.positionMs

    val scrubber: @Composable (Modifier) -> Unit = { mod ->
        val positionLabel = stringResource(R.string.audio_position)
        Slider(
            value = fraction,
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { actions.onSeek((it * duration).toLong()) }
                dragging = null
            },
            modifier = mod.semantics { contentDescription = positionLabel },
        )
    }
    val time: @Composable (Long, Alignment) -> Unit = { ms, alignment -> TimeSlot(ms, duration, alignment) }

    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
        if (title != null) {
            Text(
                title,
                Modifier.padding(start = 20.dp, top = 10.dp, end = 20.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val row = playerRow(isLow, LocalDensity.current.fontScale)
        BoxWithConstraints {
            if (maxWidth >= row) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SkipButton(R.drawable.ms_replay_10, R.string.audio_back_10) { actions.onSeek(state.positionMs - 10_000) }
                    PlayPauseButton(state.playing, actions)
                    SkipButton(R.drawable.ms_forward_10, R.string.audio_forward_10) { actions.onSeek(state.positionMs + 10_000) }
                    Spacer(Modifier.width(8.dp))
                    time(shownPosition, Alignment.CenterEnd)
                    scrubber(Modifier.weight(1f))
                    time(duration, Alignment.CenterStart)
                    SpeedChip(state.speed, actions)
                    CloseButton(actions)
                }
            } else {
                Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        time(shownPosition, Alignment.CenterStart)
                        scrubber(Modifier.weight(1f))
                        time(duration, Alignment.CenterEnd)
                        Spacer(Modifier.width(8.dp))
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        SpeedChip(state.speed, actions)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            SkipButton(R.drawable.ms_replay_10, R.string.audio_back_10) { actions.onSeek(state.positionMs - 10_000) }
                            PlayPauseButton(state.playing, actions)
                            SkipButton(R.drawable.ms_forward_10, R.string.audio_forward_10) { actions.onSeek(state.positionMs + 10_000) }
                        }
                        CloseButton(actions)
                    }
                }
            }
        }
    }
}

/**
 * A time of a recording that is so [long], at [alignment] in the room the widest one takes: whatever
 * the size of the font none is cut, and nothing beside it moves while the recording plays.
 */
@Composable
private fun TimeSlot(ms: Long, long: Long, alignment: Alignment) {
    val style = smallTimeStyle()
    Box(Modifier.widthIn(min = 40.dp), contentAlignment = alignment) {
        Text(widestClock(long), Modifier.alpha(0f).clearAndSetSemantics {}, style = style, softWrap = false, maxLines = 1)
        Text(formatClock(ms), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, softWrap = false, maxLines = 1)
    }
}

@Composable
private fun smallTimeStyle(): TextStyle =
    MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")

@Composable
private fun PlayPauseButton(playing: Boolean, actions: AudioBarActions) {
    BnIconButton(
        icon = R.drawable.ms_play_arrow,
        label = stringResource(if (playing) R.string.audio_pause else R.string.audio_play),
        onClick = if (playing) actions.onPause else actions.onPlay,
        selected = true,
        selectedIcon = if (playing) R.drawable.ms_pause_fill else R.drawable.ms_play_arrow_fill,
        size = 48.dp,
    )
}

@Composable
private fun SkipButton(@DrawableRes icon: Int, label: Int, onClick: () -> Unit) {
    BnIconButton(icon, stringResource(label), onClick)
}

@Composable
private fun CloseButton(actions: AudioBarActions) {
    BnIconButton(R.drawable.ms_close, stringResource(R.string.audio_close_player), actions.onClose)
}

@Composable
private fun SpeedChip(speed: Float, actions: AudioBarActions) {
    val label = stringResource(R.string.audio_speed)
    BnChip(
        label = formatSpeed(speed),
        selected = false,
        onClick = { actions.onSpeed(AudioMath.nextSpeed(speed)) },
        modifier = Modifier.semantics { contentDescription = label }.widthIn(min = 56.dp),
    )
}

// --------------------------------------------------------------------- shared

/** Plain tooltip for icon-only buttons (long press / hover). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BarTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}
