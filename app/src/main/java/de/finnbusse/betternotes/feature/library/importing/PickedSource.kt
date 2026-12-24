package de.finnbusse.betternotes.feature.library.importing

import android.content.Context
import de.finnbusse.betternotes.feature.library.goodnotes.EntryKind
import de.finnbusse.betternotes.feature.library.goodnotes.ImportSource
import de.finnbusse.betternotes.feature.library.goodnotes.SourceEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Several files picked at once, as one import: every PDF becomes a document, the pictures among
 * them become one together, and what cannot be read is reported by name.
 */
internal class PickedSource(private val context: Context, files: List<PickedFile>) : ImportSource {
    /** They were picked one by one: a file that was imported before comes in again. */
    override val always get() = true

    private class Item(val entry: SourceEntry, val files: List<PickedFile>)

    private val items: List<Item> = buildList {
        val names = HashSet<String>()
        fun add(title: String, extension: String, kind: EntryKind, files: List<PickedFile>) {
            // Files of the same name from different folders are different files.
            val base = title.replace('/', '-')
            var name = base + extension
            var n = 2
            while (!names.add(name.lowercase())) name = "$base (${n++})$extension"
            add(Item(SourceEntry(emptyList(), name, files.sumOf { it.size.coerceAtLeast(0) }, null, kind), files))
        }
        val pictures = files.filter { it.format == FileFormat.IMAGE }
        for (file in files) {
            when (file.format) {
                FileFormat.PDF -> add(file.title, ".pdf", EntryKind.PDF, listOf(file))
                FileFormat.IMAGE -> if (file === pictures.first()) add(file.title, ".pdf", EntryKind.PDF, pictures)
                FileFormat.GOODNOTES -> add(file.name, "", EntryKind.GOODNOTES, listOf(file))
                else -> add(file.name, "", EntryKind.OTHER, listOf(file))
            }
        }
    }

    override suspend fun scan(): List<SourceEntry> = items.map { it.entry }

    override suspend fun read(wanted: Set<String>, visit: suspend (SourceEntry, InputStream) -> Unit) {
        for (item in items) {
            currentCoroutineContext().ensureActive()
            if (item.entry.key !in wanted) continue
            val first = item.files.first()
            if (first.format == FileFormat.IMAGE) {
                val work = File(context.cacheDir, "import-${UUID.randomUUID()}")
                try {
                    val pdf = File(work, "pictures.pdf").also { work.mkdirs() }
                    if (ImagePdf.write(context, item.files.map { it.uri }, pdf, work)) pdf.inputStream().use { visit(item.entry, it) } else visit(item.entry, EMPTY)
                } finally {
                    work.deleteRecursively()
                }
            } else {
                val input = try {
                    PickedFiles.open(context, first.uri)
                } catch (e: IOException) {
                    EMPTY
                } catch (e: SecurityException) {
                    EMPTY
                }
                input.use { visit(item.entry, it) }
            }
        }
    }

    private companion object {
        /** Reported as a file that cannot be read. */
        val EMPTY: InputStream get() = ByteArrayInputStream(ByteArray(0))
    }
}
