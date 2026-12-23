package de.finnbusse.betternotes.feature.audio

import de.finnbusse.betternotes.app.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Production [AudioController]: `MediaRecorder` / `MediaPlayer` behind the [AudioCore] state
 * machine, recordings stored through the `RecordingDao`, a foreground [RecordingService] while
 * recording. Main-thread API. The UI lives in `AudioBarUi.kt` ([AudioBar]) and
 * `RecordingsSheetUi.kt` ([RecordingsSheet]).
 */
class DefaultAudioController internal constructor(
    private val core: AudioCore,
    private val watched: MutableStateFlow<Boolean>,
) : AudioController by core {
    constructor(app: AppContainer) : this(app, MutableStateFlow(false))

    private constructor(app: AppContainer, watched: MutableStateFlow<Boolean>) : this(
        AudioCore(
            files = app.files,
            dao = app.db.recordingDao(),
            platform = AndroidAudioPlatform(app.context, Dispatchers.IO),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            io = Dispatchers.IO,
            watched = watched,
            moveToTrash = { app.trash.deleteRecording(it) },
        ),
        watched,
    )

    private var watchers = 0

    override fun watch(): AutoCloseable {
        watchers++
        watched.value = true
        var open = true
        return AutoCloseable {
            if (open) watched.value = --watchers > 0
            open = false
        }
    }

    /** True for a recording that is running or whose row is not complete yet. */
    internal fun isUnfinished(recordingId: String): Boolean = recordingId in core.unfinished.value
}
