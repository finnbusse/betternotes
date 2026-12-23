package de.finnbusse.betternotes.feature.settings

import de.finnbusse.betternotes.feature.settings.backup.SharedFile
import de.finnbusse.betternotes.feature.settings.backup.SharedFolder
import de.finnbusse.betternotes.feature.settings.backup.SharedFolderException
import de.finnbusse.betternotes.feature.settings.backup.SharedFolderException.Reason
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The shared storage of a tablet (`Documents/BetterNotes`) in memory. It outlives the app, knows
 * which files the app may see, and can run full, go away or lose the process at any operation.
 */
internal class FakeSharedFolder : SharedFolder {
    class Entry(val dir: String, val name: String, var bytes: ByteArray, var mine: Boolean, val time: Long) {
        val path get() = if (dir.isEmpty()) name else "$dir/$name"
    }

    /** The process is gone: nothing after this happens. */
    class Killed : Error("killed")

    val entries = LinkedHashMap<String, Entry>()

    /** Files that are being written: nobody sees them. */
    val unfinished = HashMap<String, ByteArray>()

    /** Every change to the storage, in order. */
    val log = ArrayList<String>()

    override var allowed = true

    /** The storage is not there. */
    var gone = false

    /** Bytes that are taken by others, and in all. */
    var used = 0L
    var total = 64L * GB

    /** The process dies at this change (counted from 0), or while the file of it is written. */
    var killAt = Int.MAX_VALUE
    private var changes = 0

    /** Writing the file of this name, or any, fails when it returns an error. */
    var failWrite: (String) -> IOException? = { null }

    /** Reading the file of this name fails when it returns an error, although it is listed. */
    var failRead: (String) -> IOException? = { null }

    /** What the storage makes of the bytes it is given (failing flash). */
    var store: (String, ByteArray) -> ByteArray = { _, bytes -> bytes }

    /** Called when a file is about to be written. */
    var onBegin: (String) -> Unit = {}

    /** Called after every file that is read or written. */
    var onAccess: (String) -> Unit = {}

    private var clock = 1_000_000L

    fun resetCount() {
        changes = 0
        killAt = Int.MAX_VALUE
    }

    val count: Int get() = changes

    private fun change(what: String) {
        if (changes >= killAt) throw Killed()
        changes++
        log += what
    }

    private fun check() {
        if (gone || !allowed) throw SharedFolderException(Reason.UNAVAILABLE)
    }

    val size: Long get() = entries.values.sumOf { it.bytes.size.toLong() }

    override fun space() = SharedFolder.Space((total - used - size).coerceAtLeast(0), total)

    override fun list(): List<SharedFile> {
        check()
        return entries.values.filter { it.mine }.map { SharedFile(it.dir, it.name, it.bytes.size.toLong(), it.time, it.path) }
    }

    override fun open(file: SharedFile): InputStream {
        check()
        val entry = entries[file.key]?.takeIf { it.mine } ?: throw SharedFolderException(Reason.FAILED)
        failRead(file.key)?.let { throw it }
        onAccess(file.key)
        return entry.bytes.inputStream()
    }

    override fun create(dir: String, name: String, write: (OutputStream) -> Unit): SharedFile {
        check()
        val path = if (dir.isEmpty()) name else "$dir/$name"
        change("begin $path")
        onBegin(path)
        failWrite(path)?.let { throw it }
        val buffer = ByteArrayOutputStream()
        unfinished[path] = ByteArray(0)
        try {
            write(object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (space().free < buffer.size() + len) throw IOException("write failed: ENOSPC (No space left on device)")
                    buffer.write(b, off, len)
                    unfinished[path] = buffer.toByteArray()
                }
            })
            // A file the app may not see has the name.
            if (path in entries) throw SharedFolderException(Reason.NAME_TAKEN)
        } catch (e: Exception) {
            unfinished.remove(path)
            throw SharedFolderException.of(e).takeIf { e is IOException } ?: e
        }
        change("create $path")
        unfinished.remove(path)
        entries[path] = Entry(dir, name, store(path, buffer.toByteArray()), mine = true, time = ++clock)
        onAccess(path)
        return SharedFile(dir, name, buffer.size().toLong(), clock, path)
    }

    override fun delete(file: SharedFile) {
        check()
        change("delete ${file.key}")
        entries.remove(file.key)
    }

    override fun clearUnfinished(dir: String) {
        unfinished.keys.removeAll { it.startsWith("$dir/") }
    }

    /** An uninstall: the files stay, and belong to nobody. */
    fun uninstallApp() = entries.values.forEach { it.mine = false }

    /** The same files as the system's folder picker shows them, whoever they belong to. */
    fun asPicked(): FakeSharedFolder = FakeSharedFolder().also { picked ->
        entries.values.forEach { picked.entries[it.path] = Entry(it.dir, it.name, it.bytes, mine = true, it.time) }
    }

    /** Somebody else's file. */
    fun put(path: String, bytes: ByteArray, mine: Boolean = false) {
        entries[path] = Entry(path.substringBeforeLast('/', ""), path.substringAfterLast('/'), bytes, mine, ++clock)
    }

    companion object {
        const val GB = 1024L * 1024 * 1024
    }
}
