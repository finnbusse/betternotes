package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.ARCHIVE_NAME
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.DOCS
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.INDEX
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.INDEX_PART
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup.Companion.LIBRARY_PREFIX
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** One copy of a library as it lies in a folder: in [dir], laid out like the folder on a server. */
internal class CopyPlace(
    val dir: String,
    /** The index in the folder, null when there is none that can be read. */
    val index: RemoteIndex?,
    files: List<SharedFile>,
) {
    /** What lies directly in the folder, by name. */
    val top: Map<String, SharedFile> = files.filter { it.dir == dir }.associateBy { it.name }

    /** The notebook archives, by name. */
    val docs: Map<String, SharedFile> = files.filter { it.dir == docsOf(dir) }.associateBy { it.name }

    fun file(version: RemoteVersion): SharedFile? = file(version.archive)

    fun file(archive: String): SharedFile? = if (archive.startsWith(LIBRARY_PREFIX)) top[archive] else docs[archive]

    /** All complete archives of this app that are there. */
    val archives: Map<String, SharedFile>
        get() = docs.filterKeys { ARCHIVE_NAME.matches(it) } + top.filterKeys { it.startsWith(LIBRARY_PREFIX) && ARCHIVE_NAME.matches(it) }

    companion object {
        fun docsOf(dir: String) = if (dir.isEmpty()) DOCS else "$dir/$DOCS"
    }
}

/** A copy that can be brought back, by this or an earlier installation. */
internal class FoundCopy(val folder: ReadableFolder, val place: CopyPlace, val backup: RemoteBackup) {
    val dir: String get() = place.dir
    val index: RemoteIndex get() = backup.index

    /** When it last changed, by the clock of the tablet. */
    val writtenAt: Long get() = index.createdAt

    /**
     * Hands out its archives. Whoever takes one reads it to its end with the checksums in it
     * ([ArchiveRestore.manifestOf]), which is what tells a whole one. The size in the index does not:
     * an archive that was made again from the same notebook can have another one, and the app may
     * have ended before the index knew.
     */
    fun source() = ArchiveSource { _, version, target ->
        val file = place.file(version) ?: throw SyncProblem(ServerProblem.DAMAGED)
        try {
            folder.open(file).use { input -> target.outputStream().use { input.copyTo(it, 64 * 1024) } }
        } catch (e: IOException) {
            // A file that cannot be read costs this version; a full tablet ends the restore.
            if (SharedFolderException.of(e).reason == SharedFolderException.Reason.FULL) throw e
            throw SyncProblem(ServerProblem.DAMAGED)
        }
    }
}

/** Finds and reads copies in a folder; never writes. */
internal class TabletCopyReader(private val archives: LibraryArchives, private val restorer: ArchiveRestore) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** Every folder among [files] that holds a copy. */
    fun places(folder: ReadableFolder, files: List<SharedFile>): List<CopyPlace> =
        files.mapNotNullTo(LinkedHashSet()) { file ->
            when {
                file.name == INDEX || file.name == INDEX_PART -> file.dir
                !ARCHIVE_NAME.matches(file.name) -> null
                file.name.startsWith(LIBRARY_PREFIX) -> file.dir
                file.dir == DOCS -> ""
                file.dir.endsWith("/$DOCS") -> file.dir.removeSuffix("/$DOCS")
                else -> null
            }
        }.map { dir -> place(folder, dir, files) }

    fun place(folder: ReadableFolder, dir: String, files: List<SharedFile>): CopyPlace {
        val bare = CopyPlace(dir, null, files)
        // While the index is exchanged there are two; the one waiting describes a complete copy, too.
        val index = listOf(INDEX, INDEX_PART).firstNotNullOfOrNull { name -> bare.top[name]?.let { parse(folder, it) } }
        return CopyPlace(dir, index, files)
    }

    private fun parse(folder: ReadableFolder, file: SharedFile): RemoteIndex? {
        val index = try {
            json.decodeFromString<RemoteIndex>(folder.open(file).use { it.readBytes() }.decodeToString())
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) { // SerializationException included
            null
        }
        return index?.takeIf { it.app == BackupManager.APP_ID && it.writeId.isNotEmpty() && it.format <= RemoteIndex.FORMAT }
    }

    /**
     * The index of [place] with the archives it does not name taken in ([ServerMerge.adopt]), but
     * not those in [own]: all of them when there is no index. [now] is when they count as kept from.
     */
    fun indexOf(folder: ReadableFolder, place: CopyPlace, own: Set<String>, now: Long?): RemoteIndex {
        val index = place.index ?: RemoteIndex()
        val strays = place.archives.values.filter { it.name !in index.archives && it.name !in own }.sortedByDescending { it.modifiedAt }
        if (strays.isEmpty()) return index
        val (libraries, notebooks) = strays.partition { it.name.startsWith(LIBRARY_PREFIX) }
        return ServerMerge.adopt(
            index,
            notebooks.mapNotNull { describe(folder, it) },
            libraries.map { RemoteArchive(archive = it.name, fingerprint = ARCHIVE_NAME.matchEntire(it.name)!!.groupValues[2], size = it.size ?: 0) },
            now,
        )
    }

    /** What the notebook archive [file] holds, read from its first few kilobytes; null when it is damaged. */
    private fun describe(folder: ReadableFolder, file: SharedFile): RemoteDocument? {
        val row = try {
            folder.open(file).use(restorer::documentRow)
        } catch (e: IOException) {
            null
        } ?: return null
        val (id, fingerprint) = ARCHIVE_NAME.matchEntire(file.name)!!.destructured
        return archives.notebookOf(row, fingerprint, size = file.size ?: 0).takeIf { it.id == id }
    }

    /** What can be brought back from [place]; null when that is nothing. */
    fun copyAt(folder: ReadableFolder, place: CopyPlace): FoundCopy? {
        val found = indexOf(folder, place, own = emptySet(), now = null)
        val index = ServerMerge.present(found) { place.file(it) != null }
        if (index.documents.isEmpty()) return null
        return FoundCopy(
            folder,
            place,
            RemoteBackup(
                if (place.index == null) index.copy(createdAt = index.documents.maxOf { it.modifiedAt }) else index,
                lost = found.liveDocuments.filter { place.file(it.archive) == null },
            ),
        )
    }

    /** All copies in [folder], the one written last first. */
    fun copiesIn(folder: ReadableFolder): List<FoundCopy> {
        val files = folder.list()
        return places(folder, files).mapNotNull { copyAt(folder, it) }.sortedByDescending { it.writtenAt }
    }
}

/** Copies [input] to [output] and returns its SHA-256; [onBytes] is called for every piece and may throw to give up. */
internal fun copyAndHash(input: java.io.InputStream, output: java.io.OutputStream?, onBytes: () -> Unit = {}): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return digest.digest().toHex()
        onBytes()
        digest.update(buffer, 0, read)
        output?.write(buffer, 0, read)
    }
}

internal fun hashOf(file: File): String = file.inputStream().use { copyAndHash(it, null) }
