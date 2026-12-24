package de.finnbusse.betternotes.feature.settings.backup

import de.finnbusse.betternotes.app.UpkeepRules
import de.finnbusse.betternotes.app.UpkeepState
import kotlinx.serialization.Serializable

/** Why the server backup did not happen, in words the settings can explain. */
enum class ServerProblem {
    /** No password stored, or it cannot be decrypted on this device (after a transfer). */
    PASSWORD_NEEDED,
    WRONG_PASSWORD,
    ADDRESS_NOT_FOUND,
    NO_CONNECTION,
    CERTIFICATE,
    INSECURE,
    NO_WEBDAV,
    NO_PERMISSION,
    QUOTA,
    LOCKED,

    /** Another device writes into the same folder; nothing was overwritten. */
    OTHER_DEVICE,

    /** The library here is empty while the server holds notebooks; the server copy is kept. */
    EMPTY_LIBRARY,

    /**
     * The folder holds archives (or this device wrote an index there), but `index.json` is
     * missing or unreadable: nothing is changed until the user has it rebuilt.
     */
    INDEX_LOST,

    /** Local storage could not be read or written (full disk). */
    LOCAL_STORAGE,

    /** The server holds no backup (restore). */
    NO_BACKUP,

    /** The backup on the server is damaged or from a newer app version. */
    DAMAGED,
    SERVER_ERROR,
    ;

    /** Worth trying again soon on its own (network trouble, a busy server). */
    val transient: Boolean get() = this == NO_CONNECTION || this == SERVER_ERROR || this == LOCKED || this == LOCAL_STORAGE

    companion object {
        fun of(failure: WebDavFailure, writing: Boolean = false): ServerProblem = when (failure) {
            WebDavFailure.INSECURE -> INSECURE
            WebDavFailure.BAD_ADDRESS, WebDavFailure.HOST_NOT_FOUND -> ADDRESS_NOT_FOUND
            WebDavFailure.NETWORK -> NO_CONNECTION
            WebDavFailure.CERTIFICATE -> CERTIFICATE
            WebDavFailure.UNAUTHORIZED -> WRONG_PASSWORD
            WebDavFailure.FORBIDDEN -> NO_PERMISSION
            WebDavFailure.NOT_FOUND -> if (writing) NO_PERMISSION else NO_WEBDAV
            WebDavFailure.LOCKED -> LOCKED
            WebDavFailure.QUOTA -> QUOTA
            WebDavFailure.NOT_WEBDAV, WebDavFailure.REDIRECT -> NO_WEBDAV
            WebDavFailure.SERVER -> SERVER_ERROR
        }
    }
}

/** Server address and switches. The password is stored encrypted ([passwordData], Base64). */
@Serializable
data class ServerConfig(
    val address: String = "",
    val user: String = "",
    /** Folder below the address, segments separated by "/". */
    val folder: String = DEFAULT_FOLDER,
    val passwordData: String? = null,
    val enabled: Boolean = false,
    val wifiOnly: Boolean = true,
) {
    val configured: Boolean get() = address.isNotBlank() && user.isNotBlank()

    /** Path segments of [folder]. */
    val folderPath: List<String> get() = folder.split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." && it != ".." }

    /** Identifies the remote folder; sync bookkeeping is reset when it changes. */
    val target: String get() = WebDavClient.runCatching { parseBase(address).toString() }.getOrDefault(address) + folderPath.joinToString("/")

    companion object {
        const val DEFAULT_FOLDER = "BetterNotes-Backup"
    }
}

/** One archive on the server and what it holds. */
@Serializable
data class RemoteVersion(
    val archive: String = "",
    val fingerprint: String = "",
    val size: Long = 0,
    /** When its content was last changed (the clock of the device that wrote it). */
    val modifiedAt: Long = 0,
    /** Server time since when it is kept ([RemoteDocument.kept]); null until a server time is known. */
    val keptSince: Long? = null,
)

/** The library part (folders, tags, stickers, settings): its archive and older ones. */
@Serializable
data class RemoteArchive(
    val archive: String = "",
    val fingerprint: String = "",
    val size: Long = 0,
    val previous: String? = null,
    val previousSize: Long = 0,
    /**
     * Library parts of other devices that this one replaced, and those with folders, tags or
     * stickers that are gone here without the user's doing (see [RemoteDocument.kept]).
     */
    val kept: List<RemoteVersion> = emptyList(),
    /** Stickers of the current version that are damaged; while there are any, nothing in [kept] expires. */
    val damaged: List<String> = emptyList(),
) {
    val current: RemoteVersion get() = RemoteVersion(archive, fingerprint, size)
    val previousVersion: RemoteVersion? get() = previous?.let { RemoteVersion(it, size = previousSize) }

    /** The current version first, then the one before, then the kept ones, latest first. */
    val versions: List<RemoteVersion>
        get() = (listOfNotNull(current, previousVersion) + kept.asReversed()).filter { it.archive.isNotEmpty() }.distinctBy { it.archive }
}

@Serializable
data class RemoteFolder(val id: String, val parentId: String? = null, val name: String = "")

@Serializable
data class RemoteTag(val id: String, val name: String = "")

/**
 * A document as listed in the index. The flat fields describe its current version, the one a
 * full restore brings. [previous] is the generation before it, pushed out by the next upload.
 * [kept] are versions no upload pushes out; how they get there and leave is in `ServerMerge.kt`.
 */
@Serializable
data class RemoteDocument(
    val id: String,
    val title: String = "",
    val type: String = "",
    val folderId: String? = null,
    val trashed: Boolean = false,
    val modifiedAt: Long = 0,
    val fingerprint: String = "",
    val size: Long = 0,
    val archive: String = "",
    val previous: String? = null,
    val previousSize: Long = 0,
    val previousModifiedAt: Long? = null,
    /** Versions that stay for [ServerMerge.RETENTION_MS] of server time whatever is uploaded. */
    val kept: List<RemoteVersion> = emptyList(),
    /**
     * Files of the current version that could not be read when it was archived (a damaged page
     * without an intact previous generation). While there are any, nothing in [kept] expires.
     */
    val damaged: List<String> = emptyList(),
    /**
     * The notebook was in this device's library and is gone from it (deleted, or lost). Its
     * archives stay on the server for [ServerMerge.RETENTION_MS] of server time, so it
     * can still be restored as a copy; a full restore leaves it out.
     */
    val deleted: Boolean = false,
    /** Server time (its Date header) when [deleted] was first seen; null while unknown. */
    val deletedAt: Long? = null,
) {
    val current: RemoteVersion get() = RemoteVersion(archive, fingerprint, size, modifiedAt)

    val previousVersion: RemoteVersion? get() = previous?.let { RemoteVersion(it, size = previousSize, modifiedAt = previousModifiedAt ?: 0) }

    /** Everything that can be restored of this notebook: the current version first, then the one before, then the kept ones. */
    val versions: List<RemoteVersion> get() = (listOfNotNull(current, previousVersion) + kept.sortedByDescending { it.modifiedAt }).distinctBy { it.archive }
}

/**
 * `index.json`: the library structure and where every archive is. Written last by each sync, so
 * whatever it names is complete on the server.
 */
@Serializable
data class RemoteIndex(
    val app: String = BackupManager.APP_ID,
    val format: Int = FORMAT,
    /** New for every index written; a second device shows up as a writeId we did not write. */
    val writeId: String = "",
    val deviceId: String = "",
    val deviceName: String = "",
    /** When it was written, by the clock of the device. */
    val createdAt: Long = 0,
    /** The same moment by the server's clock; null when unknown. See [ServerMerge.onClock]. */
    val serverTime: Long? = null,
    val appVersion: String = "",
    val dbVersion: Int = 0,
    val library: RemoteArchive = RemoteArchive(),
    val folders: List<RemoteFolder> = emptyList(),
    val tags: List<RemoteTag> = emptyList(),
    val documents: List<RemoteDocument> = emptyList(),
    /** SHA-256 of archives, by name; only the copy on this tablet fills it ([TabletCopy]). */
    val checksums: Map<String, String> = emptyMap(),
) {
    /** The notebooks a full restore brings back (not those deleted on the device that wrote it). */
    val liveDocuments: List<RemoteDocument> get() = documents.filter { !it.deleted }

    /**
     * Every notebook the server can bring back, as the restore list shows them: the library as
     * it is, newest first, then what is in the trash or was deleted.
     */
    val restorable: List<RemoteDocument> get() = documents.sortedWith(compareBy<RemoteDocument> { it.trashed || it.deleted }.thenByDescending { it.modifiedAt })

    /** Names of all archives this index refers to; the only complete files a clean-up may delete later. */
    val archives: Set<String>
        get() = (library.versions + documents.flatMap { it.versions }).mapTo(HashSet()) { it.archive }.apply { remove("") }

    /** Bytes of the current generation of what a full restore brings back. */
    val size: Long get() = library.size + liveDocuments.sumOf { it.size }

    companion object {
        const val FORMAT = 1
    }
}

/**
 * Local bookkeeping of the server backup (`no_backup/server_backup_state.json`): never copied to
 * another device, so each installation keeps its own [deviceId]. Holds no credentials.
 */
@Serializable
data class SyncState(
    val deviceId: String = "",
    val target: String? = null,
    val lastSuccessAt: Long? = null,
    val lastAttemptAt: Long? = null,
    val lastProblem: ServerProblem? = null,
    /** [AutoBackup.fingerprint] at the last successful sync: nothing to do while it matches. */
    val libraryFingerprint: String? = null,
    /** The index this device wrote (or restored) last. */
    val indexWriteId: String? = null,
    /**
     * Names of archives this device brought to the server that no index of it accounts for yet,
     * with their sizes (0 while not known to be complete): an interrupted sync goes on from
     * them, and a clean-up may delete them.
     */
    val uploaded: Map<String, Long> = emptyMap(),
    /**
     * For each notebook the archive this device last wrote or restored: the version its own copy
     * descends from. Uploading over exactly that archive is an update, over any other one a
     * conflict; and only a notebook whose server entry is that archive can be marked deleted when
     * it disappears here. Empty after the library was replaced.
     */
    val base: Map<String, String> = emptyMap(),
    /** The same for the library part. */
    val libraryBase: String? = null,
    /** Counts how often the library was replaced by a restore; a sync notices one in between. */
    val libraryGeneration: Int = 0,
    val documents: Int = 0,
    val bytes: Long = 0,
    /**
     * When the last sync began that came to its end, whatever it had to leave behind: from then on
     * the next one has its pause on battery.
     */
    val endedAt: Long? = null,
    /** When the server refused something that only the user can change ([UpkeepState.Server.refusedAt]). */
    val refusedAt: Long? = null,
    /** What had no room on the server the last time; for a while nothing as large is sent again on battery. */
    val noRoom: NoRoom? = null,
    /** When large notebooks arrived there, by id: they rest for a while on battery ([UpkeepRules.restOf]). */
    val largeAt: Map<String, Long> = emptyMap(),
    /** Notebooks the last sync left behind because they rest, or had no room. */
    val leftBehind: Set<String> = emptySet(),
    /**
     * The library without them as that sync saw it ([AutoBackup.fingerprint]): while it is the same,
     * nothing but them is to be done. Null when something else was left, too.
     */
    val libraryBeside: String? = null,
    /** When the first of them has rested. */
    val restsUntil: Long? = null,
    /** Notebooks that vanished here in large number: carried over until the user answers. */
    val missing: Set<String> = emptySet(),
    /** Those of them the user confirmed to have deleted. */
    val missingConfirmed: Set<String> = emptySet(),
    /** Notebooks that came back after the database had lost them ([ServerBackup.onNotebooksRebuilt]) and were not uploaded since. */
    val rebuilt: Set<String> = emptySet(),
    /** The user answered [ServerProblem.INDEX_LOST]: the next sync rebuilds the index. */
    val rebuildIndex: Boolean = false,
    /** Titles of notebooks whose newest ink was not on disk, or that could not be archived; tried again. */
    val waiting: List<String> = emptyList(),
    /** Titles of notebooks with a page that cannot be read (everything else of them is backed up). */
    val damaged: List<String> = emptyList(),
)

/** The [bytes] of the files of the smallest archive the server had no room for, and when it said so ([at]). */
@Serializable
data class NoRoom(val bytes: Long, val at: Long)

/** What the settings show about the server backup. */
data class ServerBackupStatus(
    val config: ServerConfig = ServerConfig(),
    /** A password is stored but cannot be decrypted here. */
    val passwordUnreadable: Boolean = false,
    val lastSuccessAt: Long? = null,
    val problem: ServerProblem? = null,
    val running: Boolean = false,
    /** 0..1 while running, or null when unknown. */
    val progress: Float? = null,
    val documents: Int = 0,
    val bytes: Long = 0,
    /** Number of notebooks the user is asked about (see [SyncState.missing]). */
    val missing: Int = 0,
    /** See [SyncState.waiting]. */
    val waiting: List<String> = emptyList(),
    /** See [SyncState.damaged]. */
    val damaged: List<String> = emptyList(),
)

/** Result of "Test connection". [address] is the address that answered (IServ: the working form). */
data class ConnectionResult(val problem: ServerProblem?, val address: String)
