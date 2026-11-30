package de.finnbusse.betternotes.feature.audio

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.theme.BnTheme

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
 * offered width (up to 640 dp) while playing.
 */
@Composable
fun AudioBar(docId: String, modifier: Modifier = Modifier) {
    val audio = LocalAppContainer.current.audio
    val state by audio.state.collectAsStateWithLifecycle()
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
    AudioBarContent(state, docId, actions, modifier)
}

/** Stateless audio bar. [levelSeed] pre-fills the level meter history (screenshots). */
@Composable
internal fun AudioBarContent(
    state: AudioState,
    docId: String,
    actions: AudioBarActions,
    modifier: Modifier = Modifier,
    levelSeed: List<Float>? = null,
) {
    val shown: AudioState? = when (state) {
        is AudioState.Recording -> state
        is AudioState.Playing -> state.takeIf { it.recording.docId == docId }
        AudioState.Idle -> null
    }
    // Keep the last content around so the pill can animate out instead of vanishing.
    var lastRecording by remember { mutableStateOf<AudioState.Recording?>(null) }
    var lastPlaying by remember { mutableStateOf<AudioState.Playing?>(null) }
    LaunchedEffect(shown) {
        when (shown) {
            is AudioState.Recording -> lastRecording = shown
            is AudioState.Playing -> lastPlaying = shown
            else -> Unit
        }
    }
    val recording = (shown as? AudioState.Recording) ?: lastRecording
    val playing = (shown as? AudioState.Playing) ?: lastPlaying
    val showingRecording = if (shown != null) shown is AudioState.Recording else recording != null && playing == null

    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = shown != null,
        modifier = modifier,
        enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.85f),
        exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.9f),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 6.dp,
        ) {
            AnimatedContent(
                targetState = showingRecording,
                transitionSpec = {
                    ContentTransform(
                        fadeIn(motion.defaultEffectsSpec()),
                        fadeOut(motion.fastEffectsSpec()),
                        sizeTransform = SizeTransform(clip = false) { _, _ -> motion.defaultSpatialSpec<IntSize>() },
                    )
                },
                label = "audioBarKind",
            ) { isRecording ->
                if (isRecording) {
                    recording?.let { RecordingContent(it, actions, levelSeed) }
                } else {
                    playing?.let { PlaybackContent(it, actions) }
                }
            }
        }
    }
}

// ------------------------------------------------------------------- recording

@Composable
private fun RecordingContent(state: AudioState.Recording, actions: AudioBarActions, levelSeed: List<Float>?) {
    Row(
        Modifier.heightIn(min = 64.dp).padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RecordingDot(paused = state.paused)
        Column(Modifier.widthIn(min = 56.dp)) {
            Text(formatClock(state.elapsedMs), style = timerStyle(), maxLines = 1)
            Text(
                stringResource(if (state.paused) R.string.audio_paused else R.string.audio_recording),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        LevelMeter(
            amplitude = state.amplitude,
            tick = state.elapsedMs,
            active = !state.paused,
            seed = levelSeed,
            modifier = Modifier.width(84.dp).height(32.dp),
        )
        Spacer(Modifier.width(0.dp))
        if (state.paused) {
            BarTooltip(stringResource(R.string.audio_resume_recording)) {
                FilledTonalIconButton(
                    onClick = actions.onResumeRecording,
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(IconButtonDefaults.smallContainerSize()),
                ) { BnIcon(R.drawable.ms_mic_fill, stringResource(R.string.audio_resume_recording), Modifier.size(24.dp)) }
            }
        } else {
            BarTooltip(stringResource(R.string.audio_pause_recording)) {
                FilledTonalIconButton(
                    onClick = actions.onPauseRecording,
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(IconButtonDefaults.smallContainerSize()),
                ) { BnIcon(R.drawable.ms_pause_fill, stringResource(R.string.audio_pause_recording), Modifier.size(24.dp)) }
            }
        }
        BarTooltip(stringResource(R.string.audio_stop_recording)) {
            FilledIconButton(
                onClick = actions.onStopRecording,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(IconButtonDefaults.smallContainerSize()),
            ) { BnIcon(R.drawable.ms_stop_fill, stringResource(R.string.audio_stop_recording), Modifier.size(24.dp)) }
        }
    }
}

@Composable
private fun timerStyle(): TextStyle =
    BnTheme.type.numeral.copy(fontSize = 22.sp, lineHeight = 26.sp, fontFeatureSettings = "tnum")

@Composable
private fun RecordingDot(paused: Boolean) {
    val pulse = rememberInfiniteTransition(label = "recordingDot")
    val scale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "dotScale",
    )
    val alpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    val color = if (paused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(14.dp)) {
        val s = if (paused) 1f else scale
        drawCircle(color.copy(alpha = if (paused) 0.6f else alpha), radius = size.minDimension / 2 * s)
    }
}

/**
 * Scrolling level meter: one rounded bar per 100 ms, newest on the right, the amplitude is
 * smoothed with a spring so the bars breathe instead of jitter.
 */
@Composable
private fun LevelMeter(
    amplitude: Float,
    tick: Long,
    active: Boolean,
    seed: List<Float>?,
    modifier: Modifier = Modifier,
) {
    val smooth by animateFloatAsState(
        amplitude,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "level",
    )
    val history = remember {
        mutableStateListOf<Float>().apply {
            val start = seed ?: emptyList()
            repeat(LEVEL_BARS) { add(start.getOrElse(it - (LEVEL_BARS - start.size)) { 0f }) }
        }
    }
    LaunchedEffect(tick / 100) {
        if (active) {
            history.removeAt(0)
            history.add(smooth)
        }
    }
    val color = MaterialTheme.colorScheme.primary
    val description = stringResource(R.string.audio_level)
    Canvas(modifier.semantics { contentDescription = description }) {
        val barWidth = 3.dp.toPx()
        val gap = (size.width - barWidth * LEVEL_BARS) / (LEVEL_BARS - 1)
        val minHeight = 3.dp.toPx()
        history.forEachIndexed { i, level ->
            val h = (minHeight + level.coerceIn(0f, 1f) * (size.height - minHeight))
            val fade = 0.25f + 0.75f * (i + 1f) / LEVEL_BARS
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

// -------------------------------------------------------------------- playback

@Composable
private fun PlaybackContent(state: AudioState.Playing, actions: AudioBarActions) {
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
    val time: @Composable (Long) -> Unit = { ms ->
        Text(formatClock(ms), style = smallTimeStyle(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }

    BoxWithConstraints(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
        if (maxWidth >= 560.dp) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SkipButton(R.drawable.ms_replay_10, R.string.audio_back_10) { actions.onSeek(state.positionMs - 10_000) }
                PlayPauseButton(state.playing, actions)
                SkipButton(R.drawable.ms_forward_10, R.string.audio_forward_10) { actions.onSeek(state.positionMs + 10_000) }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.width(40.dp), contentAlignment = Alignment.CenterEnd) { time(shownPosition) }
                scrubber(Modifier.weight(1f))
                Box(Modifier.width(40.dp)) { time(duration) }
                SpeedChip(state.speed, actions)
                CloseButton(actions)
            }
        } else {
            Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.width(40.dp), contentAlignment = Alignment.CenterStart) { time(shownPosition) }
                    scrubber(Modifier.weight(1f))
                    Box(Modifier.width(40.dp), contentAlignment = Alignment.CenterEnd) { time(duration) }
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

@Composable
private fun smallTimeStyle(): TextStyle =
    MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")

@Composable
private fun PlayPauseButton(playing: Boolean, actions: AudioBarActions) {
    val label = stringResource(if (playing) R.string.audio_pause else R.string.audio_play)
    BarTooltip(label) {
        FilledIconButton(
            onClick = if (playing) actions.onPause else actions.onPlay,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(IconButtonDefaults.mediumContainerSize()),
        ) {
            BnIcon(if (playing) R.drawable.ms_pause_fill else R.drawable.ms_play_arrow_fill, label, Modifier.size(28.dp))
        }
    }
}

@Composable
private fun SkipButton(@DrawableRes icon: Int, label: Int, onClick: () -> Unit) {
    val text = stringResource(label)
    BarTooltip(text) {
        IconButton(onClick = onClick, shapes = IconButtonDefaults.shapes()) {
            BnIcon(icon, text, Modifier.size(24.dp))
        }
    }
}

@Composable
private fun CloseButton(actions: AudioBarActions) {
    val label = stringResource(R.string.audio_close_player)
    BarTooltip(label) {
        IconButton(onClick = actions.onClose, shapes = IconButtonDefaults.shapes()) {
            BnIcon(R.drawable.ms_close, label, Modifier.size(24.dp))
        }
    }
}

@Composable
private fun SpeedChip(speed: Float, actions: AudioBarActions) {
    val label = stringResource(R.string.audio_speed)
    AssistChip(
        onClick = { actions.onSpeed(AudioMath.nextSpeed(speed)) },
        label = {
            Text(
                formatSpeed(speed),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                modifier = Modifier.widthIn(min = 32.dp),
            )
        },
        modifier = Modifier.semantics { contentDescription = label },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        elevation = null,
        border = null,
        shape = CircleShape,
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
