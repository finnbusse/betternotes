package de.finnbusse.betternotes.feature.handwriting

import android.util.Log
import de.finnbusse.betternotes.core.data.db.PageIndexStateEntity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * What identifies a line of ink wherever it lies on the page. [timing] hashes the number of points
 * of every stroke and the moment each point was written: whole numbers that survive moving the
 * line exactly. [form] (size, centre of gravity and spread of the points, first and last height,
 * all relative to the corner of the line) notices what timing cannot: ink that was scaled, turned
 * or stretched. Moving changes those numbers only by rounding.
 */
internal class LineKey(val timing: Long, val form: FloatArray) {
    fun matches(other: LineKey): Boolean =
        timing == other.timing && form.size == other.form.size && form.indices.all { abs(form[it] - other.form[it]) <= FORM_TOLERANCE }

    companion object {
        const val FORM_SIZE = 9

        /** In points of the page. */
        private const val FORM_TOLERANCE = 0.1f

        fun of(line: InkLine): LineKey {
            var hash = -0x340d631b7bdddcdbL
            fun mix(value: Long) {
                hash = (hash xor value) * 0x100000001b3L
                hash = hash xor (hash ushr 29)
            }
            var n = 0
            var sx = 0.0
            var sy = 0.0
            var sxx = 0.0
            var syy = 0.0
            var sxy = 0.0
            var first = 0f
            var last = 0f
            mix(line.strokes.size.toLong())
            for (stroke in line.strokes) {
                mix(stroke.points.size.toLong())
                for (p in stroke.points) {
                    mix(p.t)
                    val x = (p.x - line.bounds.left).toDouble()
                    val y = (p.y - line.bounds.top).toDouble()
                    last = y.toFloat()
                    if (n++ == 0) first = last
                    sx += x
                    sy += y
                    sxx += x * x
                    syy += y * y
                    sxy += x * y
                }
            }
            val count = maxOf(n, 1).toDouble()
            val mx = sx / count
            val my = sy / count
            val dx = sqrt(maxOf(sxx / count - mx * mx, 0.0))
            val dy = sqrt(maxOf(syy / count - my * my, 0.0))
            // As a length like the others: how far the ink leans to one side.
            val lean = if (dx > 0) (sxy / count - mx * my) / dx else 0.0
            return LineKey(
                hash,
                floatArrayOf(
                    line.bounds.width, line.bounds.height, mx.toFloat(), my.toFloat(), dx.toFloat(), dy.toFloat(), lean.toFloat(), first, last,
                ),
            )
        }
    }
}

/**
 * What was already found out about one page: the text of its lines in [language], and what the
 * search index holds for it. The latter only counts while the state row in the database is still
 * the one it was written with ([describes]); after a restore, for example, it is not.
 */
internal class PageMemory(
    val language: String,
    private val lines: Map<Long, List<Pair<LineKey, String>>> = emptyMap(),
    private val indexedAt: Long = NEVER,
    private val indexedLanguage: String = "",
    private val textHash: Long = UNKNOWN,
    private val inkHash: Long = UNKNOWN,
) {
    /** The recognised text of the line with [key] ("" = no words in it); null when it was not recognised yet. */
    fun textOf(key: LineKey): String? = lines[key.timing]?.firstOrNull { it.first.matches(key) }?.second

    private fun describes(state: PageIndexStateEntity?): Boolean =
        state != null && state.indexedModifiedAt == indexedAt && state.language == indexedLanguage

    /** True when the index, whose state row is [state], already holds exactly this typed text. */
    fun holdsText(state: PageIndexStateEntity?, text: String): Boolean = describes(state) && textHash == hash(text)

    /** True when the index, whose state row is [state], already holds exactly this handwriting. */
    fun holdsInk(state: PageIndexStateEntity?, ink: IndexedInk): Boolean = describes(state) && inkHash == hash(ink)

    /** With these lines instead of the ones before; a page keeps at most [MAX_LINES]. */
    fun withLines(language: String, known: List<Pair<LineKey, String>>) =
        PageMemory(language, known.take(MAX_LINES).groupBy { it.first.timing }, indexedAt, indexedLanguage, textHash, inkHash)

    /** No longer claims to know the typed text in the index, which is about to be written. */
    fun withoutText() = PageMemory(language, lines, indexedAt, indexedLanguage, UNKNOWN, inkHash)

    /**
     * After the index was written: it was described by [before] and now is by [now]. [ink] is null
     * when the handwriting in the index was left as it is.
     */
    fun indexed(before: PageIndexStateEntity?, now: PageIndexStateEntity, text: String, ink: IndexedInk?) = PageMemory(
        language, lines, now.indexedModifiedAt, now.language, hash(text),
        when {
            ink != null -> hash(ink)
            describes(before) -> inkHash
            else -> UNKNOWN
        },
    )

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeUTF(language)
            out.writeLong(indexedAt)
            out.writeUTF(indexedLanguage)
            out.writeLong(textHash)
            out.writeLong(inkHash)
            val all = lines.values.flatten().filter { it.second.length <= MAX_TEXT }
            out.writeInt(all.size)
            for ((key, text) in all) {
                out.writeLong(key.timing)
                key.form.forEach(out::writeFloat)
                out.writeUTF(text)
            }
            out.flush()
            out.writeLong(crc(bytes.toByteArray(), bytes.size()))
        }
        return bytes.toByteArray()
    }

    companion object {
        private const val MAGIC = 0x424E4C31
        private const val NEVER = Long.MIN_VALUE
        private const val UNKNOWN = 0L
        const val MAX_LINES = 2_000

        /** A longer "line" is not remembered (`writeUTF` holds 64 KB). */
        private const val MAX_TEXT = 4_000

        /** Null when [data] is not exactly what [encode] wrote. */
        fun decode(data: ByteArray): PageMemory? = try {
            val body = data.size - 8
            if (body < 8) {
                null
            } else {
                DataInputStream(ByteArrayInputStream(data)).use { input ->
                    val tail = DataInputStream(ByteArrayInputStream(data, body, 8)).readLong()
                    if (tail != crc(data, body) || input.readInt() != MAGIC) return null
                    val language = input.readUTF()
                    val indexedAt = input.readLong()
                    val indexedLanguage = input.readUTF()
                    val textHash = input.readLong()
                    val inkHash = input.readLong()
                    val lines = List(input.readInt().coerceIn(0, MAX_LINES)) {
                        LineKey(input.readLong(), FloatArray(LineKey.FORM_SIZE) { input.readFloat() }) to input.readUTF()
                    }
                    PageMemory(language, lines.groupBy { it.first.timing }, indexedAt, indexedLanguage, textHash, inkHash)
                }
            }
        } catch (_: IOException) {
            null
        }

        private fun crc(data: ByteArray, length: Int): Long = CRC32().apply { update(data, 0, length) }.value

        private fun hash(text: String): Long {
            var h = -0x340d631b7bdddcdbL
            for (c in text) h = (h xor c.code.toLong()) * 0x100000001b3L
            return if (h == UNKNOWN) 1 else h
        }

        private fun hash(ink: IndexedInk): Long = hash(ink.text + "\u0000" + ink.regions.orEmpty())
    }
}

/** The handwriting of a page as the search index stores it. */
internal data class IndexedInk(val text: String, val regions: String?)

/**
 * [PageMemory] of every page, one small file each in a folder of the cache directory. All of it
 * can be made again: a file that is missing, cut off or from another version means recognising the
 * page again, so nothing here is worth a warning or a sync to disk. A file is complete or absent
 * (written beside and renamed), the folder keeps to [maxBytes]. Blocking; call off the main thread.
 */
internal class LineMemory(private val dir: File, private val maxBytes: Long = 8L * 1024 * 1024) {
    private var writes = 0

    private fun fileOf(pageId: String): File? = if (NAME.matches(pageId)) File(dir, pageId) else null

    fun load(pageId: String): PageMemory? {
        val file = fileOf(pageId) ?: return null
        return try {
            if (file.isFile) PageMemory.decode(file.readBytes()) else null
        } catch (_: IOException) {
            null
        }
    }

    fun save(pageId: String, memory: PageMemory) {
        val file = fileOf(pageId) ?: return
        val part = File(dir, "$pageId$PART")
        try {
            dir.mkdirs()
            part.writeBytes(memory.encode())
            if (!part.renameTo(file)) part.delete()
        } catch (e: IOException) {
            part.delete()
            Log.w(LOG_TAG, "line memory not written: ${e.javaClass.simpleName}")
        }
        if (++writes % TRIM_EVERY == 0) trim()
    }

    fun forget(pageId: String) {
        fileOf(pageId)?.delete()
    }

    /** The pages there is a file for. */
    fun pages(): List<String> = dir.list().orEmpty().filter { !it.endsWith(PART) }

    /** Drops the files that were not written for longest until the folder keeps to its size. */
    fun trim() {
        val (parts, files) = dir.listFiles().orEmpty().partition { it.name.endsWith(PART) }
        parts.forEach { it.delete() }
        var total = 0L
        for (file in files.sortedByDescending { it.lastModified() }) {
            total += file.length()
            if (total > maxBytes) file.delete()
        }
    }

    private companion object {
        val NAME = Regex("[A-Za-z0-9_-]{1,100}")
        const val PART = ".part"
        const val TRIM_EVERY = 64
    }
}
