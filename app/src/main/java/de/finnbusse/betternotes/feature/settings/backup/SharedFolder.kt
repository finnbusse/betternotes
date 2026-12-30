package de.finnbusse.betternotes.feature.settings.backup

import android.Manifest
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.RequiresApi
import de.finnbusse.betternotes.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException

/** One complete file in a [ReadableFolder]: [dir] is the folder it is in, relative ("" = the folder itself). */
internal data class SharedFile(
    val dir: String,
    val name: String,
    /** Null when the storage does not say. */
    val size: Long?,
    val modifiedAt: Long,
    /** What the folder itself needs to find the file again. */
    val key: String,
)

/** Why the shared storage did not do what it was asked. */
internal class SharedFolderException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason {
        /** The storage is not there, or this app may not use it. */
        UNAVAILABLE,

        /** No room is left. */
        FULL,

        /** There is a file of that name already, which this app may not see. */
        NAME_TAKEN,
        FAILED,
    }

    companion object {
        /** [error] of reading or writing a file. */
        fun of(error: Exception): SharedFolderException {
            if (error is SharedFolderException) return error
            var cause: Throwable? = error
            while (cause != null) {
                val noSpace = (cause as? ErrnoException)?.errno.let { it != null && (it == OsConstants.ENOSPC || it == OsConstants.EDQUOT) }
                if (noSpace || cause.message?.contains("ENOSPC") == true || cause.message?.contains("No space left") == true) {
                    return SharedFolderException(Reason.FULL, error)
                }
                cause = cause.cause.takeIf { it !== cause }
            }
            // The system answers a volume that is gone with one of the last three.
            val unavailable = error is SecurityException || error is IllegalStateException || error is IllegalArgumentException || error is UnsupportedOperationException
            return SharedFolderException(if (unavailable) Reason.UNAVAILABLE else Reason.FAILED, error)
        }
    }
}

/** A folder outside the app that copies are read from. All calls block and throw [SharedFolderException]. */
internal interface ReadableFolder {
    /** Every complete file in the folder and the folders in it, as far as this app may see them. */
    fun list(): List<SharedFile>

    fun open(file: SharedFile): InputStream
}

/**
 * The folder in the tablet's own shared storage (`Documents/BetterNotes`) that holds the copy of
 * the library ([TabletCopy]). Small on purpose: a file is made complete or not at all, and
 * nothing is ever renamed or written over.
 */
internal interface SharedFolder : ReadableFolder {
    /** False while the app may not use the folder (Android 8 and 9 without the permission). */
    val allowed: Boolean

    /**
     * Makes the file [name] in [dir] from what [write] gives. It is on the storage and complete
     * when this returns, and not in [list] (nor taken for a file of its name) before. Throws
     * [SharedFolderException.Reason.NAME_TAKEN] when there is such a file.
     */
    fun create(dir: String, name: String, write: (OutputStream) -> Unit): SharedFile

    fun delete(file: SharedFile)

    /** Deletes what a process that was killed in [create] left in [dir] and the folders in it. */
    fun clearUnfinished(dir: String)

    /** Free and total bytes of the storage. */
    fun space(): Space

    data class Space(val free: Long, val total: Long)

    companion object {
        const val NAME = BuildConfig.SHARED_FOLDER

        fun of(context: Context): SharedFolder =
            if (Build.VERSION.SDK_INT >= 29) MediaStoreFolder(context) else DocumentsFolder(context)
    }
}

private fun sharedStorageSpace(): SharedFolder.Space = try {
    StatFs(Environment.getExternalStorageDirectory().path).let { SharedFolder.Space(it.availableBytes, it.totalBytes) }
} catch (e: IllegalArgumentException) {
    throw SharedFolderException(SharedFolderException.Reason.UNAVAILABLE, e)
}

/** What the caller of [block] throws on purpose (a run that has to stop) goes through as it is. */
private inline fun <T> sharedAccess(block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: IOException) {
    throw SharedFolderException.of(e)
} catch (e: RuntimeException) {
    throw SharedFolderException.of(e)
}

/**
 * Android 10 and newer: `Documents/BetterNotes` through MediaStore, which needs no permission.
 * The system shows an app only the files it made itself. They outlive "clear storage" and an
 * uninstall, but belong to nobody then (after "clear storage" on some versions only): a new
 * installation can reach them only through the system's folder picker ([TreeFolder]).
 */
@RequiresApi(29)
internal class MediaStoreFolder(private val context: Context) : SharedFolder {
    private val resolver: ContentResolver get() = context.contentResolver
    private val files: Uri get() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    override val allowed: Boolean get() = true

    override fun list(): List<SharedFile> = sharedAccess { query("", pending = false) }

    private fun query(dir: String, pending: Boolean): List<SharedFile> {
        val columns = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )
        val below = pathOf(dir)
        // No name of ours has a character that means something to LIKE.
        val where = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = ?"
        val args = arrayOf("$below%", if (pending) "1" else "0")
        val cursor = if (pending && Build.VERSION.SDK_INT < 30) {
            @Suppress("DEPRECATION")
            resolver.query(MediaStore.setIncludePending(files), columns, where, args, null)
        } else {
            val query = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                if (pending) putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
            }
            resolver.query(files, columns, query, null)
        } ?: throw SharedFolderException(SharedFolderException.Reason.UNAVAILABLE)
        return cursor.use {
            val found = ArrayList<SharedFile>(it.count)
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                val path = it.getString(2)?.takeIf { path -> path.startsWith(below) } ?: continue
                // An entry of the folder itself has no size; what the system has not looked at yet says 0.
                found += SharedFile(path.removePrefix(ROOT).trim('/'), name, if (it.isNull(3)) null else it.getLong(3).takeIf { size -> size > 0 }, it.getLong(4) * 1000, it.getLong(0).toString())
            }
            found
        }
    }

    private fun pathOf(dir: String) = if (dir.isEmpty()) ROOT else "$ROOT$dir/"

    private fun uriOf(file: SharedFile): Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY, file.key.toLong())

    override fun open(file: SharedFile): InputStream = sharedAccess {
        resolver.openInputStream(uriOf(file)) ?: throw SharedFolderException(SharedFolderException.Reason.FAILED)
    }

    override fun create(dir: String, name: String, write: (OutputStream) -> Unit): SharedFile = sharedAccess {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, pathOf(dir))
            // Any other type could have the system add an ending to the name.
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            // Nobody else sees the file before it is complete, and the system clears it away should that never be.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(files, values) ?: throw SharedFolderException(SharedFolderException.Reason.UNAVAILABLE)
        try {
            var size = 0L
            val descriptor = resolver.openFileDescriptor(uri, "w") ?: throw SharedFolderException(SharedFolderException.Reason.FAILED)
            descriptor.use {
                FileOutputStream(it.fileDescriptor).let { output ->
                    val counting = CountingOutput(output)
                    write(counting)
                    counting.flush()
                    output.fd.sync()
                    size = counting.count
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val given = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            // "name (1)": a file this app does not see has the name.
            if (given != name) throw SharedFolderException(if (given == null) SharedFolderException.Reason.FAILED else SharedFolderException.Reason.NAME_TAKEN)
            SharedFile(dir, name, size, System.currentTimeMillis(), uri.lastPathSegment.orEmpty())
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    override fun delete(file: SharedFile): Unit = sharedAccess { resolver.delete(uriOf(file), null, null) }

    override fun clearUnfinished(dir: String): Unit = sharedAccess {
        query(dir, pending = true).forEach { resolver.delete(uriOf(it), null, null) }
    }

    override fun space(): SharedFolder.Space = sharedStorageSpace()

    companion object {
        /** `Documents/BetterNotes/` as MediaStore writes it. */
        val ROOT = Environment.DIRECTORY_DOCUMENTS + "/" + SharedFolder.NAME + "/"
    }
}

/**
 * Android 8 and 9: the same folder as plain files, once the user allowed it
 * (`WRITE_EXTERNAL_STORAGE`). [root] is replaced in tests.
 */
internal class DocumentsFolder(
    private val context: Context,
    @Suppress("DEPRECATION")
    private val root: File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), SharedFolder.NAME),
) : SharedFolder {
    override val allowed: Boolean
        get() = context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun require() {
        if (!allowed) throw SharedFolderException(SharedFolderException.Reason.UNAVAILABLE)
    }

    override fun list(): List<SharedFile> {
        require()
        return root.walkTopDown().filter { it.isFile && !it.name.endsWith(UNFINISHED) }.map { file ->
            SharedFile(file.parentFile!!.relativeTo(root).invariantSeparatorsPath, file.name, file.length(), file.lastModified(), file.path)
        }.toList()
    }

    override fun open(file: SharedFile): InputStream = sharedAccess { File(file.key).inputStream() }

    override fun create(dir: String, name: String, write: (OutputStream) -> Unit): SharedFile = sharedAccess {
        require()
        val folder = if (dir.isEmpty()) root else File(root, dir)
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw SharedFolderException(SharedFolderException.Reason.UNAVAILABLE)
        val target = File(folder, name)
        if (target.exists()) throw SharedFolderException(SharedFolderException.Reason.NAME_TAKEN)
        val part = File(folder, name + UNFINISHED)
        try {
            FileOutputStream(part).use {
                write(it)
                it.flush()
                it.fd.sync()
            }
            if (!part.renameTo(target)) throw IOException("could not rename")
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
        SharedFile(dir, name, target.length(), target.lastModified(), target.path)
    }

    override fun delete(file: SharedFile) {
        val target = File(file.key)
        if (!target.delete() && target.exists()) throw SharedFolderException(SharedFolderException.Reason.FAILED)
        // Empty folders go; one with anything in it does not let itself be deleted.
        generateSequence(target.parentFile) { it.parentFile }.takeWhile { it != root && it.startsWith(root) }.forEach { it.delete() }
    }

    override fun clearUnfinished(dir: String) {
        require()
        File(root, dir).walkTopDown().filter { it.isFile && it.name.endsWith(UNFINISHED) }.toList().forEach { it.delete() }
    }

    override fun space(): SharedFolder.Space = sharedStorageSpace()

    private companion object {
        /** Not `.part`: `index.json.part` is a complete file (see [TabletCopy]). */
        const val UNFINISHED = ".unfinished"
    }
}

/**
 * A folder the user picked with the system's folder picker, for reading: after a reinstall the
 * only way to the files of the installation before. Looks at [MAX_DEPTH] levels and [MAX_FILES]
 * files at most, should it be a folder with everything in it.
 */
internal class TreeFolder(private val context: Context, private val tree: Uri) : ReadableFolder {
    override fun list(): List<SharedFile> = sharedAccess {
        val found = ArrayList<SharedFile>()
        val folders = ArrayDeque(listOf("" to DocumentsContract.getTreeDocumentId(tree)))
        while (folders.isNotEmpty() && found.size < MAX_FILES) {
            val (dir, id) = folders.removeFirst()
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            val children = context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)
                ?: throw SharedFolderException(SharedFolderException.Reason.UNAVAILABLE)
            children.use {
                while (it.moveToNext()) {
                    val child = it.getString(0) ?: continue
                    val name = it.getString(1) ?: continue
                    if (it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val path = if (dir.isEmpty()) name else "$dir/$name"
                        if (path.count { c -> c == '/' } < MAX_DEPTH) folders += path to child
                    } else {
                        found += SharedFile(dir, name, if (it.isNull(3)) null else it.getLong(3).takeIf { size -> size > 0 }, if (it.isNull(4)) 0 else it.getLong(4), child)
                    }
                }
            }
        }
        found
    }

    override fun open(file: SharedFile): InputStream = sharedAccess {
        context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, file.key))
            ?: throw SharedFolderException(SharedFolderException.Reason.FAILED)
    }

    private companion object {
        const val MAX_DEPTH = 4
        const val MAX_FILES = 20_000
    }
}

/** Counts what goes through to [target]. */
private class CountingOutput(private val target: OutputStream) : OutputStream() {
    var count = 0L
        private set

    override fun write(b: Int) {
        target.write(b)
        count++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        target.write(b, off, len)
        count += len
    }

    override fun flush() = target.flush()
}
