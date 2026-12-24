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
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What identifies a line of ink wherever it lies on the page. [timing] hashes the number of points
 * of every stroke and the moment each point was written: whole numbers that survive moving the
 * line exactly. [form] (size, centre of gravity and spread of the points, first and last height,
 * all relative to the corner of the line) notices what timing cannot: ink that was scaled, turned
 * or stretched. [starts] says where in the line every stroke begins, because a comma that went to
 * another place is lost among the thousands of points [form] speaks for. Moving the whole line
 * changes those numbers only by rounding.
 */
internal class LineKey(
    val timing: Long,
    val form: FloatArray,
    /** Two numbers per stroke, from the corner of the line, in steps of 1/[STEPS] pt. */
    val starts: ShortArray = ShortArray(0),
) {
    fun matches(other: LineKey): Boolean =
        timing == other.timing &&
            form.size == other.form.size && form.indices.all { abs(form[it] - other.form[it]) <= FORM_TOLERANCE } &&
            starts.size == other.starts.size && starts.indices.all { abs(starts[it] - other.starts[it]) <= START_TOLERANCE }

    companion object {
        const val FORM_SIZE = 9

        /** In points of the page. */
        private const val FORM_TOLERANCE = 0.1f

        /** Two bytes hold lines of up to 2000 pt this way. */
        private const val STEPS = 16

        /** A quarter of a point: less than the pen is wide. */
        private const val START_TOLERANCE = STEPS / 4

        private fun steps(value: Double): Short =
            (value * STEPS).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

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
            val starts = ShortArray(line.strokes.size * 2)
            mix(line.strokes.size.toLong())
            for ((index, stroke) in line.strokes.withIndex()) {
                mix(stroke.points.size.toLong())
                stroke.points.firstOrNull()?.let {
                    starts[index * 2] = steps((it.x - line.bounds.left).toDouble())
                    starts[index * 2 + 1] = steps((it.y - line.bounds.top).toDouble())
                }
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
                starts,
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
    private val refusals: Int = 0,
) {
    /** The recognised text of the line with [key] ("" = no words in it); null when it was not recognised yet. */
    fun textOf(key: LineKey): String? = lines[key.timing]?.firstOrNull { it.first.matches(key) }?.second

    /** How often a line of the page as it was saved at [modifiedAt] could not be read, see [indexed]. */
    fun refusalsAt(modifiedAt: Long): Int = if (indexedAt == modifiedAt) refusals else 0

    private fun describes(state: PageIndexStateEntity?): Boolean =
        state != null && state.indexedModifiedAt == indexedAt && state.language == indexedLanguage

    /** True when the index, whose state row is [state], already holds exactly this typed text. */
    fun holdsText(state: PageIndexStateEntity?, text: String): Boolean = describes(state) && textHash == hash(text)

    /** True when the index, whose state row is [state], already holds exactly this handwriting. */
    fun holdsInk(state: PageIndexStateEntity?, ink: IndexedInk): Boolean = describes(state) && inkHash == hash(ink)

    /** With these lines instead of the ones before; a page keeps at most [MAX_LINES]. */
    fun withLines(language: String, known: List<Pair<LineKey, String>>) =
        PageMemory(language, known.take(MAX_LINES).groupBy { it.first.timing }, indexedAt, indexedLanguage, textHash, inkHash, refusals)

    /** No longer claims to know the typed text in the index, which is about to be written. */
    fun withoutText() = PageMemory(language, lines, indexedAt, indexedLanguage, UNKNOWN, inkHash, refusals)

    /**
     * After the index was written: it was described by [before] and now is by [now]. [ink] is null
     * when the handwriting in the index was left as it is. [refusals]: how often some line of the
     * page as it is now could not be read.
     */
    fun indexed(before: PageIndexStateEntity?, now: PageIndexStateEntity, text: String, ink: IndexedInk?, refusals: Int = 0) = PageMemory(
        language, lines, now.indexedModifiedAt, now.language, hash(text),
        when {
            ink != null -> hash(ink)
            describes(before) -> inkHash
            else -> UNKNOWN
        },
        refusals,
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
            out.writeInt(refusals)
            val all = lines.values.flatten().filter { it.second.length <= MAX_TEXT }
            out.writeInt(all.size)
            for ((key, text) in all) {
                out.writeLong(key.timing)
                key.form.forEach(out::writeFloat)
                out.writeInt(key.starts.size)
                key.starts.forEach { out.writeShort(it.toInt()) }
                out.writeUTF(text)
            }
            out.flush()
            out.writeLong(crc(bytes.toByteArray(), bytes.size()))
        }
        return bytes.toByteArray()
    }

    companion object {
        /** Another one for every change of the format: older files are not read. */
        private const val MAGIC = 0x424E4C32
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
                    val refusals = input.readInt()
                    val lines = List(input.readInt().coerceIn(0, MAX_LINES)) {
                        val timing = input.readLong()
                        val form = FloatArray(LineKey.FORM_SIZE) { input.readFloat() }
                        LineKey(timing, form, ShortArray(input.readInt().coerceIn(0, body)) { input.readShort() }) to input.readUTF()
                    }
                    PageMemory(language, lines.groupBy { it.first.timing }, indexedAt, indexedLanguage, textHash, inkHash, refusals)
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
