package de.finnbusse.betternotes.feature.audio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.ui.components.BnPane
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.screenshot
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val DOC = "doc"
private const val T0 = 1_796_047_500_000L // 30 Nov 2026, afternoon

private val sample = listOf(
    RecordingEntity("a", DOC, null, "Recording 3 · 2:05 PM", "a.m4a", T0, 1_832_000, 1_200_000),
    RecordingEntity("b", DOC, null, "Lecture – cell division", "b.m4a", T0 - 86_400_000, 3_725_000, 2_900_000),
    RecordingEntity("c", DOC, null, "Aufnahme 1 · 9:12", "c.m4a", T0 - 3 * 86_400_000, 95_000, 80_000),
)

private val levels = listOf(0.1f, 0.2f, 0.55f, 0.7f, 0.4f, 0.25f, 0.6f, 0.85f, 0.5f, 0.3f, 0.45f, 0.75f, 0.65f, 0.35f, 0.5f, 0.8f, 0.55f, 0.6f)

private val recording = AudioState.Recording(DOC, "r", T0, 134_000, 0.6f)
private val playing = AudioState.Playing(sample[0], 612_000, playing = true, speed = 1.5f)

@Composable
private fun Page(content: @Composable () -> Unit) {
    BnPane(Modifier.fillMaxSize().padding(16.dp)) {
        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.BottomCenter) { content() }
    }
}

@Composable
private fun FakeSheet(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Surface(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) { Box(Modifier.padding(top = 24.dp)) { content() } }
    }
}

@Composable
private fun Bar(state: AudioState) = Page {
    AudioBarContent(state, DOC, AudioBarActions(), levelSeed = levels)
}

@Composable
private fun Sheet(list: List<RecordingEntity>, state: AudioState = AudioState.Idle) = FakeSheet {
    RecordingsSheetContent(list, state, DOC, RecordingsActions())
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class AudioScreenshotTabletTest {
    @Test fun barRecordingLight() = screenshot("audio_bar_recording_tablet_light") { Bar(recording) }
    @Test fun barRecordingDark() = screenshot("audio_bar_recording_tablet_dark", dark = true) { Bar(recording) }
    @Test fun barPausedLight() = screenshot("audio_bar_paused_tablet_light") { Bar(recording.copy(paused = true, amplitude = 0f)) }
    @Test fun barPlayingLight() = screenshot("audio_bar_playing_tablet_light") { Bar(playing) }
    @Test fun barPlayingDark() = screenshot("audio_bar_playing_tablet_dark", dark = true) { Bar(playing.copy(playing = false)) }
    @Test fun sheetListLight() = screenshot("audio_sheet_list_tablet_light") { Sheet(sample, AudioState.Playing(sample[1], 0, true)) }
    @Test fun sheetListDark() = screenshot("audio_sheet_list_tablet_dark", dark = true) { Sheet(sample, AudioState.Playing(sample[1], 0, true)) }
    @Test fun sheetEmptyLight() = screenshot("audio_sheet_empty_tablet_light") { Sheet(emptyList()) }
    @Test fun sheetRecordingDark() = screenshot("audio_sheet_recording_tablet_dark", dark = true) { Sheet(sample, recording) }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.PHONE)
class AudioScreenshotPhoneTest {
    @Test fun barRecordingLight() = screenshot("audio_bar_recording_phone_light") { Bar(recording) }
    @Test fun barPlayingLight() = screenshot("audio_bar_playing_phone_light") { Bar(playing) }
    @Test fun barPlayingDark() = screenshot("audio_bar_playing_phone_dark", dark = true) { Bar(playing) }
    @Test fun sheetListLight() = screenshot("audio_sheet_list_phone_light") { Sheet(sample, AudioState.Playing(sample[1], 0, true)) }
    @Test fun sheetEmptyDark() = screenshot("audio_sheet_empty_phone_dark", dark = true) { Sheet(emptyList()) }
}
