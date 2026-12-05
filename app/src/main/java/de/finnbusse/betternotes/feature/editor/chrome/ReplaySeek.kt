package de.finnbusse.betternotes.feature.editor.chrome

import de.finnbusse.betternotes.core.data.db.RecordingEntity

/** Where a tap on replayed ink should take audio playback. */
internal data class ReplaySeekTarget(val recording: RecordingEntity, val offsetMs: Long)

/**
 * Resolves the recording that contains [timeMs] (the creation time of tapped ink). The recording
 * that is [playing] wins when it covers the time; otherwise the document's recordings (loaded
 * lazily through [recordings]) are searched. Returns null when no recording of [docId] covers it.
 */
internal suspend fun replaySeekTarget(
    playing: RecordingEntity?,
    timeMs: Long,
    docId: String,
    recordings: suspend () -> List<RecordingEntity>,
): ReplaySeekTarget? {
    fun RecordingEntity.covers(t: Long) = t in startedAt..(startedAt + durationMs)
    if (playing != null && playing.docId == docId && playing.covers(timeMs)) {
        return ReplaySeekTarget(playing, timeMs - playing.startedAt)
    }
    val match = recordings().firstOrNull { it.docId == docId && it.covers(timeMs) } ?: return null
    return ReplaySeekTarget(match, timeMs - match.startedAt)
}
