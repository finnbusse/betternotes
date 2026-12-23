package de.finnbusse.betternotes.feature.audio

import android.util.Log
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.TrashIndex
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Recordings that ended with the process or with the battery (`docs/DATA-SAFETY.md`). Their sound
 * is in the file up to the last moment, and their row is there since they began ([AudioCore]); what
 * is missing is how long they are. [settle] looks once, after the start of the app.
 */
internal class LeftoverRecordings(
    private val db: AppDatabase,
    private val files: DocumentFiles,
    /** True for a recording of this process that is not stored yet: [AudioCore] does that itself. */
    private val isUnfinished: (recordingId: String) -> Boolean,
    private val title: (index: Int, startedAt: Long) -> String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(app: AppContainer) : this(
        app.db,
        app.files,
        isUnfinished = { (app.audio as? DefaultAudioController)?.isUnfinished(it) == true },
        title = { index, startedAt -> recordingTitle(app.context, index, startedAt) },
    )

    /**
     * Completes the rows of recordings that nobody stopped, and enters those that have no row
     * because the database could not be written. Deletes nothing except a recording without a
     * single byte. Costs one look into the audio folder of every document, and reading the files
     * it completes. Returns how many recordings it brought back.
     */
    suspend fun settle(): Int = withContext(io) {
        val rows = db.safetyDao().getRecordings()
        var settled = 0
        for (row in rows) {
            if (row.durationMs > 0 || !row.fileName.endsWith(AdtsAudio.EXTENSION)) continue
            if (attempt { complete(row) }) settled++
        }
        val known = rows.groupBy({ it.docId }, { it.fileName })
        for (docId in db.safetyDao().getDocumentIds()) {
            val audio = File(files.peekDocDir(docId), "audio")
            val strangers = audio.list().orEmpty().filter { it.endsWith(AdtsAudio.EXTENSION) && it !in known[docId].orEmpty() }.sorted()
            if (strangers.isEmpty()) continue
            val trash = TrashIndex.of(files, docId)
            for (name in strangers) {
                // Deleted, only its file is not in the trash yet.
                if (trash.namesSound(File(audio, name))) continue
                if (attempt { enter(docId, name) }) settled++
            }
        }
        settled
    }

    /** One recording that makes trouble does not keep the others from it; the next start tries again. */
    private suspend fun attempt(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("LeftoverRecordings", "a recording could not be completed: ${e.javaClass.simpleName}")
        false
    }

    private suspend fun complete(row: RecordingEntity): Boolean {
        val file = audioFile(row.docId, row.fileName)
        // A file that is gone is the library check's to report.
        if (isUnfinished(row.id) || !file.isFile) return false
        val size = file.length()
        val duration = AdtsAudio.durationMs(file)
        val dao = db.recordingDao()
        val now = dao.get(row.id)?.takeIf { it.durationMs <= 0 } ?: return false
        if (size == 0L) {
            // Not a single byte: it ended before the first sound was on the disk.
            dao.delete(row.id)
            file.delete()
            return false
        }
        if (duration <= 0) return false
        dao.upsert(now.copy(durationMs = duration, sizeBytes = size))
        return true
    }

    private suspend fun enter(docId: String, name: String): Boolean {
        val id = name.removeSuffix(AdtsAudio.EXTENSION)
        val file = audioFile(docId, name)
        if (isUnfinished(id) || !file.isFile) return false
        val size = file.length()
        val duration = AdtsAudio.durationMs(file)
        val dao = db.recordingDao()
        if (duration <= 0 || dao.get(id) != null) return false
        val startedAt = file.lastModified() - duration
        val index = dao.getForDocument(docId).size + 1
        dao.upsert(RecordingEntity(id, docId, null, title(index, startedAt), name, startedAt, duration, size))
        return true
    }

    private fun audioFile(docId: String, name: String) = File(File(files.peekDocDir(docId), "audio"), name)
}
