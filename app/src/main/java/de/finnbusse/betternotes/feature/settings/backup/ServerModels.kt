package de.finnbusse.betternotes.feature.settings.backup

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

    /** Local storage could not be read or written (full disk). */
    LOCAL_STORAGE,

    /** The server holds no backup (restore). */
    NO_BACKUP,

    /** The backup on the server is damaged or from a newer app version. */
    DAMAGED,
    SERVER_ERROR,
    ;

    /** Worth trying again later on its own (network trouble, a busy server). */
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

/** One archive on the server and the generation before it. */
@Serializable
data class RemoteArchive(
    val archive: String = "",
    val fingerprint: String = "",
    val size: Long = 0,
    val previous: String? = null,
    val previousSize: Long = 0,
)

@Serializable
data class RemoteFolder(val id: String, val parentId: String? = null, val name: String = "")

@Serializable
data class RemoteTag(val id: String, val name: String = "")

/** A document as listed in the index. */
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
)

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
    val createdAt: Long = 0,
    val appVersion: String = "",
    val dbVersion: Int = 0,
    val library: RemoteArchive = RemoteArchive(),
    val folders: List<RemoteFolder> = emptyList(),
    val tags: List<RemoteTag> = emptyList(),
    val documents: List<RemoteDocument> = emptyList(),
) {
    /** Bytes of the current generation. */
    val size: Long get() = library.size + documents.sumOf { it.size }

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
    /** Archives that reached the server completely, with their sizes (resume after interruption). */
    val uploaded: Map<String, Long> = emptyMap(),
    /** "size:modified:sha256" per library file, so unchanged files are not read again. */
    val fileHashes: Map<String, String> = emptyMap(),
    val documents: Int = 0,
    val bytes: Long = 0,
)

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
)

/** Result of "Test connection". [address] is the address that answered (IServ: the working form). */
data class ConnectionResult(val problem: ServerProblem?, val address: String)
